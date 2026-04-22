package com.filesync.sync;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

/**
 * ProgressStore 断点续传进度管理器单元测试
 */
public class ProgressStoreTest {

    private Path testDir;
    private ProgressStore progressStore;

    @Before
    public void setUp() throws IOException {
        // 创建临时测试目录
        testDir = Files.createTempDirectory("filesync_progress_test");
        progressStore = new ProgressStore(testDir.toString());
    }

    @After
    public void tearDown() throws IOException {
        // 清理测试目录
        if (testDir != null && Files.exists(testDir)) {
            // 删除进度文件
            File progressFile = new File(testDir.toFile(), ".filesync_progress");
            if (progressFile.exists()) {
                progressFile.delete();
            }
            // 删除临时目录
            Files.deleteIfExists(testDir);
        }
    }

    @Test
    public void testGetProgress_NoRecord() {
        // 无记录时返回 -1
        int progress = progressStore.getProgress("test.txt", "abc123", System.currentTimeMillis());
        assertEquals(-1, progress);
    }

    @Test
    public void testUpdateAndGetProgress() {
        String path = "test.txt";
        String md5 = "abc123";
        long lastModified = System.currentTimeMillis();

        // 更新进度
        progressStore.updateProgress(path, 5, md5, lastModified);
        progressStore.save();

        // 读取进度
        int progress = progressStore.getProgress(path, md5, lastModified);
        assertEquals(5, progress);
    }

    @Test
    public void testGetProgress_Md5Mismatch() {
        String path = "test.txt";
        String md5 = "abc123";
        long lastModified = System.currentTimeMillis();

        // 更新进度
        progressStore.updateProgress(path, 5, md5, lastModified);
        progressStore.save();

        // MD5 不匹配时返回 -1
        int progress = progressStore.getProgress(path, "wrong_md5", lastModified);
        assertEquals(-1, progress);
    }

    @Test
    public void testGetProgress_LastModifiedMismatch() {
        String path = "test.txt";
        String md5 = "abc123";
        long lastModified = System.currentTimeMillis();

        // 更新进度
        progressStore.updateProgress(path, 5, md5, lastModified);
        progressStore.save();

        // 修改时间不匹配时返回 -1
        int progress = progressStore.getProgress(path, md5, lastModified + 1000);
        assertEquals(-1, progress);
    }

    @Test
    public void testMarkComplete() {
        String path = "test.txt";
        String md5 = "abc123";
        long lastModified = System.currentTimeMillis();

        // 更新进度
        progressStore.updateProgress(path, 5, md5, lastModified);
        progressStore.save();

        // 标记完成
        progressStore.markComplete(path);
        progressStore.save();

        // 完成后记录被删除
        int progress = progressStore.getProgress(path, md5, lastModified);
        assertEquals(-1, progress);
    }

    @Test
    public void testProgressRecord_Serialization() {
        ProgressStore.ProgressRecord record = new ProgressStore.ProgressRecord(
            "dir/test.txt", 10, "md5hash123", 1234567890L
        );

        // 序列化
        String serialized = record.serialize();
        assertNotNull(serialized);
        assertTrue(serialized.contains("dir/test.txt"));
        assertTrue(serialized.contains("10"));
        assertTrue(serialized.contains("md5hash123"));
        assertTrue(serialized.contains("1234567890"));

        // 反序列化
        ProgressStore.ProgressRecord deserialized = ProgressStore.ProgressRecord.deserialize(serialized);
        assertEquals("dir/test.txt", deserialized.relativePath);
        assertEquals(10, deserialized.lastChunkIndex);
        assertEquals("md5hash123", deserialized.md5);
        assertEquals(1234567890L, deserialized.lastModified);
    }

    @Test
    public void testProgressRecord_NullMd5() {
        ProgressStore.ProgressRecord record = new ProgressStore.ProgressRecord(
            "test.txt", 0, null, System.currentTimeMillis()
        );

        String serialized = record.serialize();
        assertNotNull(serialized);

        ProgressStore.ProgressRecord deserialized = ProgressStore.ProgressRecord.deserialize(serialized);
        assertNull(deserialized.md5);
    }

    @Test
    public void testRemoveProgress() {
        String path = "test.txt";
        String md5 = "abc123";
        long lastModified = System.currentTimeMillis();

        progressStore.updateProgress(path, 5, md5, lastModified);
        progressStore.save();

        progressStore.removeProgress(path);
        progressStore.save();

        int progress = progressStore.getProgress(path, md5, lastModified);
        assertEquals(-1, progress);
    }

    @Test
    public void testClear() {
        progressStore.updateProgress("test1.txt", 1, "md5_1", System.currentTimeMillis());
        progressStore.updateProgress("test2.txt", 2, "md5_2", System.currentTimeMillis());
        progressStore.save();

        assertEquals(2, progressStore.size());

        progressStore.clear();

        assertEquals(0, progressStore.size());
        assertFalse(new File(testDir.toFile(), ".filesync_progress").exists());
    }
}
