package com.filesync.sync;

import com.filesync.config.AppConfig;
import com.filesync.model.FileInfo;
import com.filesync.util.ChecksumUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.*;

/**
 * 文件扫描器
 *
 * 功能：
 * 1. 递归扫描同步目录下的所有文件
 * 2. 过滤指定扩展名和目录
 * 3. 计算文件MD5（支持大文件）
 * 4. 构建文件清单
 */
public class FileScanner {

    private static final Logger logger = LoggerFactory.getLogger(FileScanner.class);

    private final AppConfig config;
    private final Set<String> excludeExtensions;
    private final Set<String> excludeDirs;

    /** 线程池，用于并行计算MD5 */
    private final ExecutorService executor;

    public FileScanner(AppConfig config) {
        this.config = config;
        this.executor = Executors.newFixedThreadPool(
            Math.min(Runtime.getRuntime().availableProcessors(), 4),
            r -> {
                Thread t = new Thread(r, "FileScanner-MD5");
                t.setDaemon(true);
                return t;
            }
        );

        // 初始化过滤规则
        this.excludeExtensions = parseFilter(config.getExcludeExtensions());
        this.excludeDirs = parseFilter(config.getExcludeDirs());
    }

    /**
     * 解析过滤规则（逗号分隔的字符串转为Set）
     */
    private Set<String> parseFilter(String filter) {
        Set<String> result = new HashSet<>();
        if (filter != null && !filter.trim().isEmpty()) {
            for (String item : filter.split(",")) {
                String trimmed = item.trim().toLowerCase();
                if (!trimmed.isEmpty()) {
                    // 确保以.开头
                    if (!trimmed.startsWith(".")) {
                        trimmed = "." + trimmed;
                    }
                    result.add(trimmed);
                }
            }
        }
        return result;
    }

    /**
     * 扫描同步目录，返回文件清单
     *
     * @return 文件信息列表
     */
    public List<FileInfo> scan() throws IOException {
        File syncDir = new File(config.getSyncPath());
        if (!syncDir.exists() || !syncDir.isDirectory()) {
            throw new IOException("同步目录不存在或不是目录: " + config.getSyncPath());
        }

        logger.info("开始扫描同步目录: {}", syncDir.getAbsolutePath());

        // 第一步：收集所有文件
        List<File> allFiles = new ArrayList<>();
        collectFiles(syncDir, allFiles);

        logger.info("扫描到 {} 个文件/目录", allFiles.size());

        // 第二步：过滤并转换为FileInfo
        List<FileInfo> fileInfos = new ArrayList<>();
        List<File> dirsToCreate = new ArrayList<>();

        for (File file : allFiles) {
            String relativePath = getRelativePath(syncDir, file);

            if (file.isDirectory()) {
                if (!shouldExcludeDir(relativePath)) {
                    dirsToCreate.add(file);
                    FileInfo info = new FileInfo();
                    info.setRelativePath(relativePath);
                    info.setAbsolutePath(file.getAbsolutePath());
                    info.setDirectory(true);
                    // 目录最后修改时间（epoch毫秒）
                    info.setLastModified(file.lastModified());
                    fileInfos.add(info);
                }
            } else {
                if (shouldExcludeFile(file.getName())) {
                    logger.debug("跳过过滤文件: {}", relativePath);
                    continue;
                }

                FileInfo info = createFileInfo(file, relativePath);
                if (info != null) {
                    fileInfos.add(info);
                }
            }
        }

        // 第三步：并行计算MD5
        calculateMD5InParallel(fileInfos);

        logger.info("扫描完成，待同步文件: {} 个", fileInfos.size());

        return fileInfos;
    }

    /**
     * 递归收集所有文件
     */
    private void collectFiles(File dir, List<File> result) {
        File[] files = dir.listFiles();
        if (files == null) return;

        for (File file : files) {
            // 跳过隐藏文件（如 .filesync_progress, .filesync_records）
            if (file.getName().startsWith(".")) {
                continue;
            }
            result.add(file);
            if (file.isDirectory()) {
                collectFiles(file, result);
            }
        }
    }

    /**
     * 获取相对路径
     */
    private String getRelativePath(File baseDir, File file) {
        Path basePath = baseDir.toPath();
        Path filePath = file.toPath();
        return basePath.relativize(filePath).toString().replace("\\", "/");
    }

    /**
     * 判断文件是否应被排除（扩展名过滤）
     */
    private boolean shouldExcludeFile(String fileName) {
        if (excludeExtensions.isEmpty()) return false;
        int dotIndex = fileName.lastIndexOf('.');
        if (dotIndex < 0) return false;
        String ext = fileName.substring(dotIndex).toLowerCase();
        return excludeExtensions.contains(ext);
    }

    /**
     * 判断目录是否应被排除
     */
    private boolean shouldExcludeDir(String relativePath) {
        if (excludeDirs.isEmpty()) return false;
        for (String excludeDir : excludeDirs) {
            // 匹配目录名（简单前缀匹配）
            if (relativePath.startsWith(excludeDir + "/") || relativePath.equals(excludeDir)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 创建FileInfo对象
     */
    private FileInfo createFileInfo(File file, String relativePath) {
        FileInfo info = new FileInfo();
        info.setRelativePath(relativePath);
        info.setAbsolutePath(file.getAbsolutePath());
        info.setSize(file.length());

        // 最后修改时间（epoch毫秒）
        info.setLastModified(file.lastModified());
        info.setDirectory(false);

        // 计算分片数
        int chunkSize = config.getChunkSize();
        int chunkCount = (int) Math.ceil((double) file.length() / chunkSize);
        info.setChunkCount(chunkCount);

        return info;
    }

    /**
     * 并行计算所有文件的MD5（失败重试）
     */
    private void calculateMD5InParallel(List<FileInfo> fileInfos) {
        // 过滤出需要计算MD5的文件（非目录）
        List<FileInfo> regularFiles = new ArrayList<>();
        for (FileInfo info : fileInfos) {
            if (!info.isDirectory()) {
                regularFiles.add(info);
            }
        }

        if (regularFiles.isEmpty()) {
            return;
        }

        logger.info("开始并行计算 {} 个文件的MD5...", regularFiles.size());

        // 第一轮并行计算
        List<Future<Map.Entry<FileInfo, String>>> futures = new ArrayList<>();

        for (FileInfo info : regularFiles) {
            Future<Map.Entry<FileInfo, String>> future = executor.submit(() -> {
                String md5 = calculateFileMD5WithRetry(info.getAbsolutePath());
                return new AbstractMap.SimpleEntry<>(info, md5);
            });
            futures.add(future);
        }

        // 收集第一轮结果
        int completed = 0;
        int failed = 0;
        for (Future<Map.Entry<FileInfo, String>> future : futures) {
            try {
                Map.Entry<FileInfo, String> entry = future.get();
                entry.getKey().setMd5(entry.getValue());
                completed++;
                if (completed % 100 == 0) {
                    logger.info("MD5计算进度: {}/{}", completed, regularFiles.size());
                }
            } catch (Exception e) {
                failed++;
                logger.error("计算文件MD5失败", e);
            }
        }

        // 重试失败的文件（最多3次，每次间隔2秒）
        for (int retry = 1; retry <= 3 && failed > 0; retry++) {
            logger.info("MD5计算失败 {} 个文件，等待重试 ({}/3)...", failed, retry);
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                break;
            }

            // 找出MD5为null的文件重试
            int retryFailed = 0;
            for (FileInfo info : regularFiles) {
                if (info.getMd5() == null) {
                    try {
                        String md5 = calculateFileMD5WithRetry(info.getAbsolutePath());
                        info.setMd5(md5);
                        completed++;
                        failed--;
                    } catch (Exception e) {
                        retryFailed++;
                        logger.warn("MD5重试失败: {}", info.getAbsolutePath());
                    }
                }
            }
            failed = retryFailed;
        }

        if (failed > 0) {
            logger.error("MD5计算最终失败 {} 个文件，这些文件将被跳过同步", failed);
        }

        logger.info("MD5计算完成：成功 {}，失败 {}", completed - failed, failed);
    }

    /**
     * 带重试的文件MD5计算
     */
    private String calculateFileMD5WithRetry(String filePath) throws IOException {
        IOException lastException = null;
        for (int i = 0; i < 3; i++) {
            try {
                return ChecksumUtil.calculateFileMD5(filePath);
            } catch (IOException e) {
                lastException = e;
                if (i < 2) {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException ie) {
                        throw new IOException("MD5计算被中断", ie);
                    }
                }
            }
        }
        throw new IOException("MD5计算失败，已重试3次", lastException);
    }

    /**
     * 关闭扫描器，释放资源
     */
    public void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
