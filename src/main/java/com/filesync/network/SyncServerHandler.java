package com.filesync.network;

import com.filesync.config.AppConfig;
import com.filesync.model.FileInfo;
import com.filesync.util.ChecksumUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.*;
import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.KeyStore;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;
import java.util.concurrent.*;

/**
 * TCP服务端
 *
 * 功能：
 * 1. 监听本地端口，接收对端的文件同步请求
 * 2. 处理文件列表交换（告诉对端哪些文件需要跳过）
 * 3. 接收对端传输的文件
 * 4. 维护本地文件索引，加速列表交换
 */
public class SyncServerHandler {

    private static final Logger logger = LoggerFactory.getLogger(SyncServerHandler.class);

    /** 协议魔数 */
    private static final int MAGIC = 0x46494C45; // "FILE"

    /** 消息类型 */
    private static final int MSG_FILE_INFO = 1;
    private static final int MSG_CHUNK_DATA = 2;
    private static final int MSG_CHUNK_ACK = 3;
    private static final int MSG_FILE_COMPLETE = 4;
    private static final int MSG_SYNC_LIST = 5;

    private final AppConfig config;
    private final String syncPath;

    /** 本地文件索引：relativePath -> FileInfo */
    private Map<String, FileInfo> localFileIndex = new ConcurrentHashMap<>();

    /** 待设置时间的目录列表（文件传输完成后再次设置） */
    private List<FileInfo> pendingRemoteDirs = new ArrayList<>();

    /** 剩余待接收文件计数（减到0时重新设置目录时间） */
    private int remainingFileCount = 0;

    /** 服务端Socket */
    private ServerSocket serverSocket;

    /** SSL上下文 */
    private SSLContext sslContext;

    /** 是否运行中 */
    private volatile boolean running = true;

    /** 线程池 */
    private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "SyncServer-Worker");
        t.setDaemon(true);
        return t;
    });

    public SyncServerHandler(AppConfig config) {
        this.config = config;
        this.syncPath = config.getSyncPath();
    }

    /**
     * 启动服务端
     */
    public void start() {
        try {
            // 构建本地文件索引
            buildLocalIndex();

            // 初始化SSL
            if (config.isSslEnabled()) {
                sslContext = config.createSSLContext();
                SSLServerSocketFactory factory = sslContext.getServerSocketFactory();
                serverSocket = factory.createServerSocket(config.getLocalPort());
                ((SSLServerSocket) serverSocket).setNeedClientAuth(true);
                logger.info("SSL服务端启动，监听端口: {}", config.getLocalPort());
            } else {
                serverSocket = new ServerSocket(config.getLocalPort());
                logger.info("TCP服务端启动，监听端口: {} (无加密)", config.getLocalPort());
            }

            // 启动定时刷新索引的线程
            startIndexRefresher();

            // 接受连接
            acceptConnections();

        } catch (Exception e) {
            logger.error("服务端启动失败", e);
            throw new RuntimeException("服务端启动失败", e);
        }
    }

    /**
     * 停止服务端
     */
    public void stop() {
        running = false;
        try {
            if (serverSocket != null) {
                serverSocket.close();
            }
            executor.shutdown();
        } catch (Exception e) {
            logger.warn("关闭服务端异常", e);
        }
    }

    /**
     * 接受连接并处理
     */
    private void acceptConnections() {
        while (running) {
            try {
                Socket client = serverSocket.accept();
                client.setSoTimeout(300000); // 5分钟超时
                executor.submit(() -> handleClient(client));
            } catch (IOException e) {
                if (running) {
                    logger.error("接受连接失败", e);
                }
            }
        }
    }

    /**
     * 处理客户端连接
     */
    private void handleClient(Socket client) {
        String clientAddr = client.getRemoteSocketAddress().toString();
        String protocol = client instanceof SSLSocket ? "SSL" : "TCP";
        logger.info("收到对端连接: {} ({})", clientAddr, protocol);

        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(client.getInputStream()));
             DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(client.getOutputStream()))) {

            // 读取并验证魔数
            int magic = in.readInt();
            if (magic != MAGIC) {
                logger.warn("无效的协议魔数: {}", magic);
                return;
            }

            // 读取消息类型
            int msgType = in.readInt();

            switch (msgType) {
                case MSG_SYNC_LIST:
                    handleSyncList(in, out);
                    break;
                case MSG_FILE_INFO:
                    handleFileReceive(in, out);
                    break;
                default:
                    logger.warn("未知消息类型: {}", msgType);
            }

        } catch (Exception e) {
            logger.error("处理客户端异常: {}", clientAddr, e);
        } finally {
            try {
                client.close();
            } catch (IOException e) {
                // ignore
            }
        }
    }

    /**
     * 处理同步列表交换
     */
    private void handleSyncList(DataInputStream in, DataOutputStream out) throws IOException {
        int fileCount = in.readInt();
        logger.info("收到对端文件列表: {} 个文件", fileCount);

        List<FileInfo> remoteFiles = new ArrayList<>();
        List<FileInfo> remoteDirs = new ArrayList<>();

        // 分离文件和目录，读取所有元数据
        for (int i = 0; i < fileCount; i++) {
            FileInfo info = new FileInfo();
            info.setRelativePath(in.readUTF());
            info.setSize(in.readLong());
            info.setMd5(in.readUTF());
            boolean isDir = in.readBoolean();
            long lastModified = in.readLong();
            info.setDirectory(isDir);
            info.setLastModified(lastModified);

            if (isDir) {
                remoteDirs.add(info);
            } else {
                remoteFiles.add(info);
            }
        }

        // 比较文件列表，找出需要跳过的文件（仅文件，目录不参与跳过判断）
        List<String> skipFiles = new ArrayList<>();
        int skipCount = 0;

        for (FileInfo remote : remoteFiles) {
            FileInfo local = localFileIndex.get(remote.getRelativePath());
            if (local != null &&
                local.getSize() == remote.getSize() &&
                Objects.equals(local.getMd5(), remote.getMd5())) {
                // 文件已存在且完全相同，跳过
                skipFiles.add(remote.getRelativePath());
                skipCount++;
            }
        }

        logger.info("需要跳过的文件: {}/{}", skipCount, remoteFiles.size());

        // 保存目录列表和待接收文件计数，用于文件传输完成后重新设置目录时间
        pendingRemoteDirs = new ArrayList<>(remoteDirs);
        remainingFileCount = remoteFiles.size() - skipFiles.size();
        logger.info("[目录] 待传输文件数: {}, 将在传输完成后重新设置 {} 个目录的时间",
            remainingFileCount, pendingRemoteDirs.size());

        // ========== Part 1: 创建缺失目录并设置时间 ==========
        logger.info("[目录处理] 收到源端目录: {} 个, 文件: {} 个", remoteDirs.size(), remoteFiles.size());

        // 按深度分类：
        // - shallowToDeep: 从浅到深，用于创建目录（先创建父目录）
        // - deepToShallow: 从深到浅，用于设置时间（先设置子目录时间，避免被父目录覆盖）
        List<FileInfo> shallowToDeep = remoteDirs.stream()
            .sorted((a, b) -> {
                int depthA = (int) a.getRelativePath().chars().filter(c -> c == '/').count();
                int depthB = (int) b.getRelativePath().chars().filter(c -> c == '/').count();
                return Integer.compare(depthA, depthB); // 浅的在前
            })
            .collect(Collectors.toList());

        List<FileInfo> deepToShallow = remoteDirs.stream()
            .sorted((a, b) -> {
                int depthA = (int) a.getRelativePath().chars().filter(c -> c == '/').count();
                int depthB = (int) b.getRelativePath().chars().filter(c -> c == '/').count();
                return Integer.compare(depthB, depthA); // 深的在前
            })
            .collect(Collectors.toList());

        logger.info("[目录处理] 共 {} 个目录", remoteDirs.size());

        // 第一步：先创建所有缺失的目录（按深度从浅到深，确保父目录先创建）
        for (FileInfo dirInfo : shallowToDeep) {
            Path targetPath = Paths.get(syncPath, dirInfo.getRelativePath());
            if (!Files.exists(targetPath)) {
                try {
                    Files.createDirectories(targetPath);
                    logger.info("[目录创建] 新建: {}", dirInfo.getRelativePath());
                } catch (IOException e) {
                    logger.warn("创建目录失败: {}", dirInfo.getRelativePath(), e);
                }
            }
        }

        // 第二步：设置目录时间（按深度从深到浅，确保子目录时间不被父目录覆盖）
        for (FileInfo dirInfo : deepToShallow) {
            Path targetPath = Paths.get(syncPath, dirInfo.getRelativePath());
            long dirTime = dirInfo.getLastModified();
            String dirTimeStr = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new java.util.Date(dirTime));

            try {
                Files.setLastModifiedTime(targetPath, java.nio.file.attribute.FileTime.fromMillis(dirTime));
                long actualTime = Files.getLastModifiedTime(targetPath).toMillis();
                if (Math.abs(actualTime - dirTime) > 1000) {
                    logger.warn("[目录时间] 时间不一致! path={}, expected={}, actual={}",
                        dirInfo.getRelativePath(), dirTime, actualTime);
                } else {
                    logger.info("[目录时间] 设置成功: {} -> {}", dirInfo.getRelativePath(), dirTimeStr);
                }
            } catch (IOException e) {
                logger.warn("[目录时间] 设置失败: {}", dirInfo.getRelativePath(), e);
            }
        }

        logger.info("[目录处理] 完成");

        // ========== Part 2: 删除目标端多余的文件 ==========
        Set<String> remotePaths = remoteFiles.stream()
            .map(FileInfo::getRelativePath)
            .collect(Collectors.toSet());
        Set<String> remoteDirPaths = remoteDirs.stream()
            .map(FileInfo::getRelativePath)
            .collect(Collectors.toSet());

        int deletedCount = 0;
        for (String localPath : new ArrayList<>(localFileIndex.keySet())) {
            if (!remotePaths.contains(localPath)) {
                Path targetPath = Paths.get(syncPath, localPath);
                try {
                    Files.delete(targetPath);
                    localFileIndex.remove(localPath);
                    deletedCount++;
                    logger.info("删除目标端多余文件: {}", localPath);

                    // 清理变空的父目录
                    Path syncRoot = Paths.get(syncPath);
                    Path parent = targetPath.getParent();
                    while (parent != null && !parent.equals(syncRoot)) {
                        try {
                            if (isDirectoryEmpty(parent)) {
                                Files.delete(parent);
                                logger.info("删除空目录: {}", syncRoot.relativize(parent));
                            } else {
                                break;
                            }
                        } catch (IOException e) {
                            // 无法删除，跳过
                        }
                        parent = parent.getParent();
                    }
                } catch (IOException e) {
                    logger.warn("删除文件失败: {}", localPath, e);
                }
            }
        }
        if (deletedCount > 0) {
            logger.info("共删除目标端多余文件: {} 个", deletedCount);
        }

        // ========== Part 3: 删除目标端多余的空目录 ==========
        // 收集目标同步目录下所有存在的子目录
        Set<String> existingSubDirs = new HashSet<>();
        Path syncRootPath = Paths.get(syncPath);
        try {
            Files.walkFileTree(syncRootPath, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(syncRootPath)) {
                        try {
                            String rel = syncRootPath.relativize(dir).toString();
                            existingSubDirs.add(rel);
                        } catch (Exception e) {
                            logger.warn("[目录清理] 处理目录时出错: {}", dir, e);
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            logger.warn("[目录清理] 遍历目录树失败", e);
        }

        logger.info("[目录清理] 遍历完成，现有目录数: {}", existingSubDirs.size());

        // 找出目标有但源没有的目录
        List<String> dirsToDelete;
        try {
            dirsToDelete = existingSubDirs.stream()
                .filter(d -> !remoteDirPaths.contains(d))
                .sorted((a, b) -> {
                    // 按深度从深到浅排序，先删深的
                    int depthA = (int) a.chars().filter(c -> c == '/').count();
                    int depthB = (int) b.chars().filter(c -> c == '/').count();
                    return Integer.compare(depthB, depthA);
                })
                .collect(Collectors.toList());
        } catch (Exception e) {
            logger.error("[目录清理] 筛选/排序目录时出错", e);
            dirsToDelete = new ArrayList<>();
        }

        logger.info("[目录清理] 目标端目录数: {}, 源端目录数: {}, 应删除数: {}",
            existingSubDirs.size(), remoteDirPaths.size(), dirsToDelete.size());
        if (!dirsToDelete.isEmpty()) {
            logger.info("[目录清理] 待删除目录列表: {}", dirsToDelete);
        }

        // 执行目录删除
        try {
            int dirDeletedCount = 0;
            for (String dirRelPath : dirsToDelete) {
                logger.info("[目录清理] 开始处理目录: {}", dirRelPath);
                Path dirPath = Paths.get(syncPath, dirRelPath);
                try {
                    boolean exists = Files.exists(dirPath);
                    boolean empty = exists && isDirectoryEmpty(dirPath);
                    logger.info("[目录清理] 检查目录: {}, exists={}, empty={}", dirRelPath, exists, empty);
                    if (exists && empty) {
                        Files.delete(dirPath);
                        dirDeletedCount++;
                        logger.info("删除目标端多余目录: {}", dirRelPath);
                    }
                } catch (IOException e) {
                    logger.warn("删除目录(I/O)失败: {}, ex={}", dirRelPath, e.getMessage());
                } catch (Exception e) {
                    logger.warn("删除目录(其他)失败: {}, ex={}, class={}", dirRelPath, e.getMessage(), e.getClass().getName());
                }
            }
            if (dirDeletedCount > 0) {
                logger.info("共删除目标端多余目录: {} 个", dirDeletedCount);
            }
        } catch (Exception e) {
            logger.error("[目录清理] 删除目录时发生异常: {}", e.getMessage(), e);
        }

        logger.info("[目录清理] 删除阶段完成，准备返回跳过列表");

        // 返回跳过列表
        out.writeInt(skipFiles.size());
        for (String path : skipFiles) {
            out.writeUTF(path);
        }
        out.flush();
    }

    /**
     * 处理文件接收（支持断点续传）
     */
    private void handleFileReceive(DataInputStream in, DataOutputStream out) throws IOException {
        // 读取文件信息
        String relativePath = in.readUTF();
        long fileSize = in.readLong();
        int chunkCount = in.readInt();
        String md5 = in.readUTF();
        long lastModified = in.readLong();

        logger.info("准备接收文件: {} ({} bytes, {} chunks)",
            relativePath, fileSize, chunkCount);

        // 检查本地是否已存在
        FileInfo localInfo = localFileIndex.get(relativePath);
        if (localInfo != null &&
            localInfo.getSize() == fileSize &&
            Objects.equals(localInfo.getMd5(), md5)) {
            // MD5相同但时间戳可能不同，跳过内容传输但更新时间戳
            Path targetPath = Paths.get(syncPath, relativePath);
            try {
                Files.setLastModifiedTime(targetPath,
                    java.nio.file.attribute.FileTime.fromMillis(lastModified));
                logger.info("文件已存在且相同，跳过（时间戳已更新）: {}", relativePath);
            } catch (IOException e) {
                logger.warn("更新时间戳失败: {}", relativePath, e);
            }
            out.writeInt(-1); // 发送跳过信号
            out.flush();
            // 文件跳过时也要递减计数（sender也没发送此文件）
            onFileSkipped();
            return;
        }

        // 确认开始接收
        out.writeInt(0);
        out.flush();

        // 读取发送端传来的起始分片索引（断点续传用）
        int startChunkIndex = in.readInt();
        if (startChunkIndex > 0) {
            logger.info("断点续传：从分片 {} 开始接收", startChunkIndex);
        }

        // 确保目录存在
        Path targetPath = Paths.get(syncPath, relativePath);
        Files.createDirectories(targetPath.getParent());

        // 创建临时文件用于完整性校验
        Path tempFile = Files.createTempFile(Paths.get(syncPath), ".filesync_", ".tmp");

        try {
            // 如果是断点续传，先将已存在的部分文件复制到临时文件
            if (startChunkIndex > 0 && Files.exists(targetPath)) {
                long existingSize = Files.size(targetPath);
                long expectedSize = (long) startChunkIndex * config.getChunkSize();
                if (existingSize >= expectedSize) {
                    // 目标文件包含完整的 startChunkIndex 个分片，复制到临时文件
                    logger.info("断点续传：复制已接收的 {} bytes 到临时文件", existingSize);
                    Files.copy(targetPath, tempFile, StandardCopyOption.REPLACE_EXISTING);
                } else {
                    // 文件不完整或损坏，删除后重新开始
                    logger.warn("目标文件损坏（大小 {} < 预期 {}），删除并重新开始",
                        existingSize, expectedSize);
                    Files.deleteIfExists(targetPath);
                    startChunkIndex = 0;
                }
            }

            // 以追加模式打开临时文件，接收剩余分片
            try (FileOutputStream fos = new FileOutputStream(tempFile.toFile(),
                    true)) { // true = append mode

                // 接收分片（从 startChunkIndex 开始）
                for (int i = startChunkIndex; i < chunkCount; i++) {
                    int msgType = in.readInt();
                    if (msgType != MSG_CHUNK_DATA) {
                        throw new IOException("期望分片数据，收到: " + msgType);
                    }

                    int chunkIndex = in.readInt();
                    int chunkLen = in.readInt();
                    byte[] chunkData = new byte[chunkLen];
                    in.readFully(chunkData);

                    fos.write(chunkData);

                    // 发送确认
                    out.writeInt(MSG_CHUNK_ACK);
                    out.flush();

                    if (chunkIndex % 100 == 0 || chunkIndex == chunkCount - 1) {
                        logger.debug("接收进度: {} - {}/{}", relativePath, chunkIndex, chunkCount);
                    }
                }
            }

            // 检查最后一条消息
            int finalMsg = in.readInt();
            if (finalMsg != MSG_FILE_COMPLETE) {
                logger.warn("收到非完成信号: {}", finalMsg);
            }

            // 校验文件完整性
            String receivedMd5 = ChecksumUtil.calculateFileMD5(tempFile.toFile());
            if (!receivedMd5.equals(md5)) {
                Files.delete(tempFile);
                throw new IOException("MD5校验失败: " + relativePath);
            }

            // 文件完整，移动到目标位置（覆盖原文件）
            Files.move(tempFile, targetPath, StandardCopyOption.REPLACE_EXISTING);

            // 设置最后修改时间
            Files.setLastModifiedTime(targetPath,
                java.nio.file.attribute.FileTime.fromMillis(lastModified));

            logger.info("文件接收完成: {}", relativePath);

        } catch (IOException e) {
            // 清理临时文件
            if (Files.exists(tempFile)) {
                try { Files.delete(tempFile); } catch (IOException ignored) {}
            }
            throw e;
        }

        // 更新本地索引
        FileInfo newInfo = new FileInfo();
        newInfo.setRelativePath(relativePath);
        newInfo.setAbsolutePath(targetPath.toString());
        newInfo.setSize(fileSize);
        newInfo.setMd5(md5);
        newInfo.setLastModified(lastModified);
        localFileIndex.put(relativePath, newInfo);

        // 文件接收完成，递减计数
        onFileProcessed();
    }

    /**
     * 文件处理完成（接收或跳过）后调用，检查是否需要重新设置目录时间
     */
    private synchronized void onFileProcessed() {
        remainingFileCount--;
        if (remainingFileCount <= 0) {
            logger.info("[目录] 所有文件传输完成，重新设置目录时间");
            resetDirectoryTimestamps();
        }
    }

    /**
     * 文件被跳过时调用（sender也没发送此文件）
     */
    private synchronized void onFileSkipped() {
        remainingFileCount--;
        if (remainingFileCount <= 0) {
            logger.info("[目录] 文件传输（跳过）完成，重新设置目录时间");
            resetDirectoryTimestamps();
        }
    }

    /**
     * 重新设置所有目录时间（在文件传输完成后调用）
     */
    private void resetDirectoryTimestamps() {
        if (pendingRemoteDirs == null || pendingRemoteDirs.isEmpty()) {
            return;
        }

        logger.info("[目录] 开始重新设置 {} 个目录的时间", pendingRemoteDirs.size());

        // 按深度从深到浅排序，确保先设置子目录时间
        List<FileInfo> deepToShallow = pendingRemoteDirs.stream()
            .sorted((a, b) -> {
                int depthA = (int) a.getRelativePath().chars().filter(c -> c == '/').count();
                int depthB = (int) b.getRelativePath().chars().filter(c -> c == '/').count();
                return Integer.compare(depthB, depthA);
            })
            .collect(Collectors.toList());

        for (FileInfo dirInfo : deepToShallow) {
            Path targetPath = Paths.get(syncPath, dirInfo.getRelativePath());
            long dirTime = dirInfo.getLastModified();

            try {
                Files.setLastModifiedTime(targetPath, java.nio.file.attribute.FileTime.fromMillis(dirTime));
                long actualTime = Files.getLastModifiedTime(targetPath).toMillis();
                if (Math.abs(actualTime - dirTime) > 1000) {
                    logger.warn("[目录时间] 时间不一致! path={}, expected={}, actual={}",
                        dirInfo.getRelativePath(), dirTime, actualTime);
                }
            } catch (IOException e) {
                logger.warn("[目录时间] 设置失败: {}", dirInfo.getRelativePath(), e);
            }
        }

        logger.info("[目录] 目录时间重新设置完成");
        pendingRemoteDirs.clear();
    }

    /**
     * 判断目录是否为空
     */
    private boolean isDirectoryEmpty(Path dir) {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            return !stream.iterator().hasNext();
        } catch (IOException | DirectoryIteratorException e) {
            return false;
        } catch (NoSuchElementException e) {
            // 空目录时 iterator().hasNext() 返回 false，不会抛异常
            // 这里实际不会走到，但为了安全保留
            return true;
        }
    }

    /**
     * 构建本地文件索引
     */
    private void buildLocalIndex() {
        localFileIndex.clear();
        Path syncDir = Paths.get(syncPath);

        if (!Files.exists(syncDir)) {
            logger.warn("同步目录不存在: {}", syncPath);
            return;
        }

        try {
            Files.walkFileTree(syncDir, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    String relativePath = syncDir.relativize(file).toString().replace("\\", "/");

                    // 跳过隐藏文件和临时文件
                    if (file.getFileName().toString().startsWith(".")) {
                        return FileVisitResult.CONTINUE;
                    }

                    try {
                        String md5 = ChecksumUtil.calculateFileMD5(file.toFile());
                        FileInfo info = new FileInfo();
                        info.setRelativePath(relativePath);
                        info.setAbsolutePath(file.toString());
                        info.setSize(attrs.size());
                        info.setMd5(md5);
                        info.setLastModified(attrs.lastModifiedTime().toMillis());

                        int chunkSize = config.getChunkSize();
                        info.setChunkCount((int) Math.ceil((double) attrs.size() / chunkSize));

                        localFileIndex.put(relativePath, info);
                    } catch (Exception e) {
                        logger.warn("跳过无法处理的文件: {} - {}", file, e.getMessage());
                    }

                    return FileVisitResult.CONTINUE;
                }
            });

            logger.info("本地文件索引构建完成: {} 个文件", localFileIndex.size());

        } catch (Exception e) {
            logger.error("构建本地索引失败", e);
        }
    }

    /**
     * 启动定时刷新索引的线程
     */
    private void startIndexRefresher() {
        Thread refresher = new Thread(() -> {
            while (running) {
                try {
                    Thread.sleep(3600000); // 每小时刷新一次
                    logger.info("定时刷新本地文件索引");
                    buildLocalIndex();
                } catch (InterruptedException e) {
                    break;
                }
            }
        }, "IndexRefresher");
        refresher.setDaemon(true);
        refresher.start();
    }

    /**
     * 手动刷新索引
     */
    public void refreshIndex() {
        buildLocalIndex();
    }
}
