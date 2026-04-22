package com.filesync.sync;

import com.filesync.config.AppConfig;
import com.filesync.model.FileInfo;
import com.filesync.util.ChecksumUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

/**
 * 文件同步服务核心
 *
 * 功能：
 * 1. 扫描本地文件，计算MD5
 * 2. 与对端交换文件列表，确定需要同步的文件
 * 3. 分片传输文件
 * 4. 支持断点续传
 */
public class FileSyncService {

    private static final Logger logger = LoggerFactory.getLogger(FileSyncService.class);

    private final AppConfig config;
    private final FileScanner scanner;
    private final FileTransfer transfer;

    /** 已完成文件记录（MD5 + 最后修改时间），用于去重 */
    private final Map<String, FileRecord> completedFiles = new ConcurrentHashMap<>();

    /** 当前同步任务状态 */
    private volatile SyncStatus status = SyncStatus.IDLE;

    /** 同步统计 */
    private SyncStatistics statistics = new SyncStatistics();

    public FileSyncService() {
        this.config = AppConfig.getInstance();
        this.scanner = new FileScanner(config);
        this.transfer = new FileTransfer(config);
        loadCompletedFiles();
    }

    /**
     * 文件记录（用于记录已完成的同步）
     */
    private static class FileRecord {
        String md5;
        long lastModified;
        LocalDateTime completedTime;

        FileRecord(String md5, long lastModified) {
            this.md5 = md5;
            this.lastModified = lastModified;
            this.completedTime = LocalDateTime.now();
        }
    }

    /**
     * 同步状态枚举
     */
    public enum SyncStatus {
        IDLE,
        SCANNING,
        COMPARING,
        TRANSFERRING,
        COMPLETED,
        FAILED
    }

    /**
     * 同步统计信息
     */
    public static class SyncStatistics {
        public int totalFiles;
        public int skipFiles;
        public int successFiles;
        public int failedFiles;
        public long totalBytes;
        public long transferredBytes;
        public long startTime;
        public long endTime;

        public void reset() {
            totalFiles = 0;
            skipFiles = 0;
            successFiles = 0;
            failedFiles = 0;
            totalBytes = 0;
            transferredBytes = 0;
            startTime = System.currentTimeMillis();
            endTime = 0;
        }

        public void addSuccess(long bytes) {
            successFiles++;
            transferredBytes += bytes;
        }

        public void addSkip() {
            skipFiles++;
        }

        public void addFail() {
            failedFiles++;
        }

        public long getDurationSeconds() {
            long end = endTime > 0 ? endTime : System.currentTimeMillis();
            return (end - startTime) / 1000;
        }

        public String getProgress() {
            if (totalBytes == 0) return "0%";
            return String.format("%.1f%%", (double) transferredBytes / totalBytes * 100);
        }
    }

    /**
     * 执行同步
     */
    public boolean doSync() {
        logger.info("========== 开始同步 ==========");
        status = SyncStatus.SCANNING;
        statistics.reset();

        try {
            // 1. 扫描本地文件
            List<FileInfo> localFiles = scanner.scan();
            statistics.totalFiles = localFiles.size();
            statistics.totalBytes = localFiles.stream().mapToLong(FileInfo::getSize).sum();

            logger.info("本地文件数: {}, 总大小: {} bytes",
                localFiles.size(), statistics.totalBytes);

            // 2. 与对端交换文件列表，获取需要跳过的文件
            status = SyncStatus.COMPARING;
            Set<String> skipPaths = transfer.sendSyncListAndGetSkips(localFiles);

            // 3. 过滤出需要传输的文件
            List<FileInfo> filesToSync = localFiles.stream()
                .filter(f -> !skipPaths.contains(f.getRelativePath()))
                .collect(Collectors.toList());

            logger.info("需要同步的文件数: {}", filesToSync.size());

            // 4. 传输文件
            status = SyncStatus.TRANSFERRING;
            boolean allSuccess = transferFiles(filesToSync);

            status = allSuccess ? SyncStatus.COMPLETED : SyncStatus.FAILED;
            statistics.endTime = System.currentTimeMillis();

            // 5. 输出统计
            printStatistics();

            // 6. 保存完成记录
            saveCompletedFiles();

            logger.info("========== 同步完成 ==========");
            return allSuccess;

        } catch (Exception e) {
            logger.error("同步过程出错", e);
            status = SyncStatus.FAILED;
            statistics.endTime = System.currentTimeMillis();
            return false;
        } finally {
            scanner.shutdown();
        }
    }

    /**
     * 传输文件列表
     */
    private boolean transferFiles(List<FileInfo> files) {
        boolean allSuccess = true;

        for (FileInfo file : files) {
            if (file.isDirectory()) {
                // 目录创建由对端自动处理
                continue;
            }

            try {
                // 检查文件是否已存在且未变化
                if (isFileUpToDate(file)) {
                    logger.debug("文件未变化，跳过: {}", file.getRelativePath());
                    statistics.addSkip();
                    continue;
                }

                // 传输文件
                boolean success = transfer.sendFile(file);
                if (success) {
                    statistics.addSuccess(file.getSize());
                    recordCompleted(file);
                    logger.info("同步成功: {} ({} bytes)",
                        file.getRelativePath(), file.getSize());
                } else {
                    statistics.addFail();
                    allSuccess = false;
                    logger.error("同步失败: {}", file.getRelativePath());
                }

            } catch (Exception e) {
                statistics.addFail();
                allSuccess = false;
                logger.error("传输文件异常: {}", file.getRelativePath(), e);
            }
        }

        return allSuccess;
    }

    /**
     * 检查文件是否已是最新（通过MD5比较）
     */
    private boolean isFileUpToDate(FileInfo fileInfo) {
        FileRecord record = completedFiles.get(fileInfo.getRelativePath());
        if (record == null) return false;

        // MD5相同且文件未修改
        return record.md5.equals(fileInfo.getMd5()) &&
               Math.abs(record.lastModified - getFileLastModified(fileInfo)) < 1000;
    }

    /**
     * 获取文件最后修改时间
     */
    private long getFileLastModified(FileInfo fileInfo) {
        File f = new File(fileInfo.getAbsolutePath());
        return f.lastModified();
    }

    /**
     * 记录已完成同步的文件
     */
    private void recordCompleted(FileInfo fileInfo) {
        completedFiles.put(fileInfo.getRelativePath(),
            new FileRecord(fileInfo.getMd5(), getFileLastModified(fileInfo)));
    }

    /**
     * 从本地加载已完成文件记录
     */
    private void loadCompletedFiles() {
        File recordFile = new File(config.getSyncPath(), ".filesync_records");
        if (!recordFile.exists()) return;

        try (BufferedReader reader = new BufferedReader(new FileReader(recordFile))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] parts = line.split(",");
                if (parts.length >= 3) {
                    completedFiles.put(parts[0], new FileRecord(parts[1], Long.parseLong(parts[2])));
                }
            }
            logger.info("加载已完成文件记录: {} 条", completedFiles.size());
        } catch (IOException e) {
            logger.warn("加载记录文件失败", e);
        }
    }

    /**
     * 保存已完成文件记录
     */
    private void saveCompletedFiles() {
        File recordFile = new File(config.getSyncPath(), ".filesync_records");
        try (PrintWriter writer = new PrintWriter(new FileWriter(recordFile))) {
            for (Map.Entry<String, FileRecord> entry : completedFiles.entrySet()) {
                FileRecord record = entry.getValue();
                writer.println(entry.getKey() + "," + record.md5 + "," + record.lastModified);
            }
            logger.debug("保存已完成记录: {} 条", completedFiles.size());
        } catch (IOException e) {
            logger.warn("保存记录文件失败", e);
        }
    }

    /**
     * 打印同步统计
     */
    private void printStatistics() {
        logger.info("========== 同步统计 ==========");
        logger.info("总文件数: {}", statistics.totalFiles);
        logger.info("跳过文件: {}", statistics.skipFiles);
        logger.info("成功文件: {}", statistics.successFiles);
        logger.info("失败文件: {}", statistics.failedFiles);
        logger.info("总大小: {} bytes ({} MB)",
            statistics.totalBytes, statistics.totalBytes / 1024 / 1024);
        logger.info("已传输: {} bytes ({} MB)",
            statistics.transferredBytes, statistics.transferredBytes / 1024 / 1024);
        logger.info("耗时: {} 秒", statistics.getDurationSeconds());
        logger.info("进度: {}", statistics.getProgress());
        logger.info("============================");
    }

    // ========== Getter ==========

    public SyncStatus getStatus() {
        return status;
    }

    public SyncStatistics getStatistics() {
        return statistics;
    }

    /**
     * 关闭服务
     */
    public void shutdown() {
        scanner.shutdown();
        transfer.shutdown();
    }
}
