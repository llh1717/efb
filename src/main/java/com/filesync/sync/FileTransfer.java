package com.filesync.sync;

import com.filesync.config.AppConfig;
import com.filesync.model.FileInfo;
import com.filesync.util.ChecksumUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLContext;
import java.io.*;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.*;

/**
 * 文件传输器
 *
 * 功能：
 * 1. 建立TCP连接到对端
 * 2. 分片传输文件（默认2MB/片）
 * 3. 断点续传（记录已传输分片）
 * 4. MD5校验完整性
 * 5. 带宽限制
 */
public class FileTransfer {

    private static final Logger logger = LoggerFactory.getLogger(FileTransfer.class);

    /** 传输协议魔数 */
    private static final int MAGIC = 0x46494C45; // "FILE"

    /** 消息类型 */
    private static final int MSG_FILE_INFO = 1;
    private static final int MSG_CHUNK_DATA = 2;
    private static final int MSG_CHUNK_ACK = 3;
    private static final int MSG_FILE_COMPLETE = 4;
    private static final int MSG_SYNC_LIST = 5;
    private static final int MSG_SYNC_LIST_RESPONSE = 6;

    /** 压缩阈值：超过此大小的文件启用压缩传输 */
    private static final long COMPRESS_THRESHOLD = 100 * 1024 * 1024; // 100MB

    private final AppConfig config;
    private final int chunkSize;
    private final long bandwidthLimit;

    /** 令牌桶，用于带宽限制 */
    private final TokenBucket tokenBucket;

    /** 线程池，用于并行传输分片 */
    private final ExecutorService executor;

    /** SSL上下文 */
    private SSLContext sslContext;

    /** 断点续传进度管理器 */
    private final ProgressStore progressStore;

    public FileTransfer(AppConfig config) {
        this.config = config;
        this.chunkSize = config.getChunkSize();
        this.bandwidthLimit = config.getBandwidthLimit();

        // 令牌桶：每秒补充 bandwidthLimit 个令牌
        this.tokenBucket = new TokenBucket(bandwidthLimit);

        // 初始化断点续传进度管理器
        this.progressStore = new ProgressStore(config.getSyncPath());

        this.executor = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "FileTransfer-Worker");
            t.setDaemon(true);
            return t;
        });

        // 初始化SSL上下文
        try {
            if (config.isSslEnabled()) {
                this.sslContext = config.createSSLContext();
                logger.info("SSL加密传输已启用");
            } else {
                this.sslContext = null;
                logger.warn("SSL加密传输已禁用");
            }
        } catch (Exception e) {
            logger.error("SSL初始化失败，将使用非加密传输", e);
            this.sslContext = null;
        }
    }

    /**
     * 创建SSL或普通Socket
     */
    private Socket createSocket(String host, int port) throws IOException {
        if (sslContext != null) {
            try {
                SSLSocket socket = (SSLSocket) sslContext.getSocketFactory().createSocket(host, port);
                socket.startHandshake();
                return socket;
            } catch (Exception e) {
                logger.error("SSL连接失败，回退到普通连接", e);
            }
        }
        return new Socket(host, port);
    }

    /**
     * 令牌桶实现，用于带宽限制
     */
    private static class TokenBucket {
        private final long capacity;
        private long tokens;
        private long lastRefillTime;

        TokenBucket(long capacity) {
            this.capacity = capacity;
            this.tokens = capacity;
            this.lastRefillTime = System.currentTimeMillis();
        }

        /**
         * 获取指定数量的令牌，阻塞直到获取成功
         */
        public synchronized void acquire(long bytes) throws InterruptedException {
            // bandwidthLimit <= 0 表示不限速
            if (capacity <= 0) {
                return;
            }
            while (tokens < bytes) {
                refill();
                if (tokens < bytes) {
                    wait(100); // 等待令牌补充
                }
            }
            tokens -= bytes;
        }

        /**
         * 补充令牌
         */
        private void refill() {
            long now = System.currentTimeMillis();
            long elapsed = now - lastRefillTime;
            if (elapsed > 0) {
                // 每秒补充 capacity 个令牌
                long refill = (elapsed * capacity) / 1000;
                tokens = Math.min(capacity, tokens + refill);
                lastRefillTime = now;
            }
        }
    }

    /**
     * 发送文件到对端（支持断点续传）
     *
     * @param fileInfo 文件信息
     * @return 是否发送成功
     */
    public boolean sendFile(FileInfo fileInfo) {
        File file = new File(fileInfo.getAbsolutePath());
        if (!file.exists() || !file.isFile()) {
            logger.error("文件不存在: {}", fileInfo.getAbsolutePath());
            return false;
        }

        // 获取文件修改时间（毫秒）
        long fileLastModified = file.lastModified();

        // 检查断点进度
        int startChunkIndex = progressStore.getProgress(
            fileInfo.getRelativePath(),
            fileInfo.getMd5(),
            fileLastModified
        );

        int chunkCount = fileInfo.getChunkCount();
        if (startChunkIndex >= 0) {
            if (startChunkIndex >= chunkCount - 1) {
                // 所有分片已完成，直接标记完成
                logger.info("文件已传输完成（进度记录），标记完成: {}", fileInfo.getRelativePath());
                progressStore.markComplete(fileInfo.getRelativePath());
                return true;
            }
            logger.info("检测到断点进度，从分片 {} 继续传输: {}",
                startChunkIndex + 1, fileInfo.getRelativePath());
        } else {
            logger.info("开始传输文件: {} ({} bytes, {} chunks)",
                fileInfo.getRelativePath(), fileInfo.getSize(), chunkCount);
        }

        try (Socket socket = createSocket(config.getRemoteHost(), config.getRemotePort())) {
            socket.setSoTimeout(300000); // 5分钟超时

            DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(socket.getOutputStream()));
            DataInputStream in = new DataInputStream(
                new BufferedInputStream(socket.getInputStream()));

            // 发送文件信息
            sendFileInfo(out, fileInfo);

            // 等待对端确认
            int response = in.readInt();
            if (response == -1) {
                logger.warn("对端跳过此文件: {}", fileInfo.getRelativePath());
                progressStore.markComplete(fileInfo.getRelativePath());
                return true;
            }

            // 如果有断点进度，通知对端从哪个分片开始接收
            out.writeInt(startChunkIndex >= 0 ? startChunkIndex : 0);
            out.flush();

            // 分片发送
            int startIndex = startChunkIndex >= 0 ? startChunkIndex : 0;
            long offset = (long) startIndex * chunkSize;

            for (int i = startIndex; i < chunkCount; i++) {
                long chunkLen = Math.min(chunkSize, fileInfo.getSize() - offset);

                // 读取并发送分片数据
                byte[] chunkData = readChunk(file, offset, chunkLen);
                sendChunk(out, i, chunkData);

                // 带宽限制：等待令牌
                tokenBucket.acquire(chunkLen);

                // 等待对端确认
                int ack = in.readInt();
                if (ack != MSG_CHUNK_ACK) {
                    logger.error("分片 {} 确认失败", i);
                    return false;
                }

                // 更新断点进度
                progressStore.updateProgress(
                    fileInfo.getRelativePath(),
                    i,
                    fileInfo.getMd5(),
                    fileLastModified
                );

                offset += chunkLen;

                // 进度日志
                if (i % 10 == 0 || i == chunkCount - 1) {
                    double progress = (double) offset / fileInfo.getSize() * 100;
                    logger.debug("传输进度: {} - {:.1f}%", fileInfo.getRelativePath(), progress);
                }
            }

            // 发送完成信号
            out.writeInt(MSG_FILE_COMPLETE);
            out.flush();

            // 标记传输完成，删除进度记录
            progressStore.markComplete(fileInfo.getRelativePath());

            logger.info("文件传输完成: {}", fileInfo.getRelativePath());
            return true;

        } catch (Exception e) {
            logger.error("文件传输失败: {}", fileInfo.getRelativePath(), e);
            return false;
        }
    }

    /**
     * 发送文件信息头
     */
    private void sendFileInfo(DataOutputStream out, FileInfo fileInfo) throws IOException {
        out.writeInt(MAGIC);
        out.writeInt(MSG_FILE_INFO);
        out.writeUTF(fileInfo.getRelativePath());
        out.writeLong(fileInfo.getSize());
        out.writeInt(fileInfo.getChunkCount());
        out.writeUTF(fileInfo.getMd5() != null ? fileInfo.getMd5() : "");
        out.writeLong(fileInfo.getLastModified());
        out.flush();
    }

    /**
     * 读取文件分片数据
     */
    private byte[] readChunk(File file, long offset, long length) throws IOException {
        byte[] buffer = new byte[(int) length];
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(offset);
            int read = raf.read(buffer);
            if (read != length) {
                throw new IOException("读取分片数据不完整");
            }
        }
        return buffer;
    }

    /**
     * 发送分片数据
     */
    private void sendChunk(DataOutputStream out, int chunkIndex, byte[] data) throws IOException {
        out.writeInt(MSG_CHUNK_DATA);
        out.writeInt(chunkIndex);
        out.writeInt(data.length);
        out.write(data);
        out.flush();
    }

    /**
     * 发送同步文件列表到对端
     *
     * @param fileInfos 文件信息列表
     * @return 需要跳过的文件相对路径集合
     */
    public java.util.Set<String> sendSyncListAndGetSkips(java.util.List<FileInfo> fileInfos) {
        java.util.Set<String> skipFiles = new java.util.HashSet<>();

        try (Socket socket = createSocket(config.getRemoteHost(), config.getRemotePort())) {
            socket.setSoTimeout(120000);

            DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(socket.getOutputStream()));
            DataInputStream in = new DataInputStream(
                new BufferedInputStream(socket.getInputStream()));

            // 发送列表
            out.writeInt(MAGIC);
            out.writeInt(MSG_SYNC_LIST);
            out.writeInt(fileInfos.size());

            for (FileInfo info : fileInfos) {
                out.writeUTF(info.getRelativePath());
                out.writeLong(info.getSize());
                out.writeUTF(info.getMd5() != null ? info.getMd5() : "");
                out.writeBoolean(info.isDirectory());
                out.writeLong(info.getLastModified());
            }
            out.flush();

            // 读取对端返回的跳过列表
            int skipCount = in.readInt();
            for (int i = 0; i < skipCount; i++) {
                skipFiles.add(in.readUTF());
            }

            logger.info("对端返回跳过文件 {} 个", skipCount);

        } catch (Exception e) {
            logger.error("获取跳过列表失败", e);
        }

        return skipFiles;
    }

    /**
     * 关闭传输器
     */
    public void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
        }
    }
}
