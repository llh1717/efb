package com.filesync.sync;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 断点续传进度管理器
 *
 * 将传输进度持久化到 syncPath/.filesync_progress 文件，
 * 格式：relativePath|lastChunkIndex|md5|lastModified
 *
 * 每次分片传输完成后更新进度，中断后可从断点继续。
 */
public class ProgressStore {

    private static final Logger logger = LoggerFactory.getLogger(ProgressStore.class);

    /** 进度文件名 */
    private static final String PROGRESS_FILE = ".filesync_progress";

    /** 进度记录分隔符 */
    private static final String DELIMITER = "|";

    private final String syncPath;
    private final Path progressFilePath;

    /** 内存缓存：relativePath -> ProgressRecord */
    private final Map<String, ProgressRecord> records = new ConcurrentHashMap<>();

    /**
     * 进度记录
     */
    public static class ProgressRecord {
        public String relativePath;
        public int lastChunkIndex;    // 已完成的最后一个分片索引
        public String md5;
        public long lastModified;
        public long lastUpdateTime;

        public ProgressRecord() {}

        public ProgressRecord(String relativePath, int lastChunkIndex, String md5, long lastModified) {
            this.relativePath = relativePath;
            this.lastChunkIndex = lastChunkIndex;
            this.md5 = md5;
            this.lastModified = lastModified;
            this.lastUpdateTime = System.currentTimeMillis();
        }

        /** 序列化为字符串 */
        public String serialize() {
            return relativePath + DELIMITER + lastChunkIndex + DELIMITER +
                   (md5 != null ? md5 : "") + DELIMITER + lastModified;
        }

        /** 从字符串反序列化 */
        public static ProgressRecord deserialize(String line) {
            if (line == null || line.isEmpty()) return null;
            String[] parts = line.split("\\" + DELIMITER);
            if (parts.length < 4) return null;

            ProgressRecord record = new ProgressRecord();
            record.relativePath = parts[0];
            record.lastChunkIndex = Integer.parseInt(parts[1]);
            record.md5 = parts[2].isEmpty() ? null : parts[2];
            record.lastModified = Long.parseLong(parts[3]);
            record.lastUpdateTime = System.currentTimeMillis();
            return record;
        }
    }

    public ProgressStore(String syncPath) {
        this.syncPath = syncPath;
        this.progressFilePath = Paths.get(syncPath, PROGRESS_FILE);
        load();
    }

    /**
     * 从文件加载进度记录
     */
    public synchronized void load() {
        records.clear();
        File file = progressFilePath.toFile();
        if (!file.exists()) {
            return;
        }

        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                ProgressRecord record = ProgressRecord.deserialize(line);
                if (record != null) {
                    records.put(record.relativePath, record);
                }
            }
            logger.info("加载断点进度记录: {} 条", records.size());
        } catch (IOException e) {
            logger.warn("加载进度文件失败", e);
        }
    }

    /**
     * 保存所有记录到文件
     */
    public synchronized void save() {
        try (PrintWriter writer = new PrintWriter(new FileWriter(progressFilePath.toFile()))) {
            for (ProgressRecord record : records.values()) {
                writer.println(record.serialize());
            }
            logger.debug("保存断点进度: {} 条记录", records.size());
        } catch (IOException e) {
            logger.error("保存进度文件失败", e);
        }
    }

    /**
     * 获取文件的传输进度
     *
     * @param relativePath 文件相对路径
     * @param md5 文件MD5（用于校验）
     * @param lastModified 文件最后修改时间
     * @return 已完成的分片索引，-1表示无进度或记录已失效
     */
    public int getProgress(String relativePath, String md5, long lastModified) {
        ProgressRecord record = records.get(relativePath);
        if (record == null) {
            return -1;
        }

        // MD5或文件修改时间不匹配，说明文件已变化，需要重新传输
        if (!md5.equals(record.md5) || lastModified != record.lastModified) {
            logger.info("进度记录已失效（MD5或修改时间不匹配），删除记录: {}", relativePath);
            records.remove(relativePath);
            return -1;
        }

        return record.lastChunkIndex;
    }

    /**
     * 更新传输进度
     *
     * @param relativePath 文件相对路径
     * @param chunkIndex 已完成的分片索引
     * @param md5 文件MD5
     * @param lastModified 文件最后修改时间
     */
    public void updateProgress(String relativePath, int chunkIndex, String md5, long lastModified) {
        records.put(relativePath, new ProgressRecord(relativePath, chunkIndex, md5, lastModified));
        // 每10个分片或每分钟保存一次，避免频繁IO
        if (chunkIndex % 10 == 0) {
            save();
        }
    }

    /**
     * 标记文件传输完成，删除进度记录
     *
     * @param relativePath 文件相对路径
     */
    public void markComplete(String relativePath) {
        if (records.remove(relativePath) != null) {
            save();
            logger.debug("传输完成，删除进度记录: {}", relativePath);
        }
    }

    /**
     * 删除指定文件的进度记录
     *
     * @param relativePath 文件相对路径
     */
    public void removeProgress(String relativePath) {
        if (records.remove(relativePath) != null) {
            save();
        }
    }

    /**
     * 清空所有进度记录
     */
    public synchronized void clear() {
        records.clear();
        File file = progressFilePath.toFile();
        if (file.exists()) {
            file.delete();
        }
    }

    /**
     * 获取当前进度记录数
     */
    public int size() {
        return records.size();
    }
}
