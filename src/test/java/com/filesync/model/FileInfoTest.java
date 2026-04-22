package com.filesync.model;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * FileInfo 模型单元测试
 */
public class FileInfoTest {

    @Test
    public void testFileInfo_Creation() {
        long now = System.currentTimeMillis();
        FileInfo info = new FileInfo("test.txt", "/data/test.txt", 1024L, "abc123", now);

        assertEquals("test.txt", info.getRelativePath());
        assertEquals("/data/test.txt", info.getAbsolutePath());
        assertEquals(1024L, info.getSize());
        assertEquals("abc123", info.getMd5());
        assertEquals(now, info.getLastModified());
        assertFalse(info.isDirectory());
    }

    @Test
    public void testChunkCount_Calculation() {
        FileInfo info = new FileInfo();
        info.setSize(5 * 1024 * 1024); // 5MB
        info.setChunkCount((int) Math.ceil((double) info.getSize() / (2 * 1024 * 1024)));

        // 5MB / 2MB = 2.5, 向上取整 = 3 chunks
        assertEquals(3, info.getChunkCount());
    }

    @Test
    public void testChunkCount_SingleChunk() {
        FileInfo info = new FileInfo();
        info.setSize(1024); // 1KB
        info.setChunkCount((int) Math.ceil((double) info.getSize() / (2 * 1024 * 1024)));

        assertEquals(1, info.getChunkCount());
    }

    @Test
    public void testChunkCount_ExactlyMultiple() {
        FileInfo info = new FileInfo();
        info.setSize(4 * 1024 * 1024); // 4MB = 2 chunks exactly
        info.setChunkCount((int) Math.ceil((double) info.getSize() / (2 * 1024 * 1024)));

        assertEquals(2, info.getChunkCount());
    }

    @Test
    public void testChunkCount_LargeFile() {
        FileInfo info = new FileInfo();
        info.setSize(4L * 1024 * 1024 * 1024); // 4GB
        info.setChunkCount((int) Math.ceil((double) info.getSize() / (2 * 1024 * 1024)));

        // 4GB / 2MB = 2048 chunks
        assertEquals(2048, info.getChunkCount());
    }

    @Test
    public void testSetterGetter() {
        FileInfo info = new FileInfo();

        info.setRelativePath("dir/file.txt");
        info.setAbsolutePath("/sync/dir/file.txt");
        info.setSize(2048L);
        info.setMd5("def456");
        info.setLastModified(System.currentTimeMillis());
        info.setDirectory(true);
        info.setChunkCount(1);
        info.setCurrentChunk(0);

        assertEquals("dir/file.txt", info.getRelativePath());
        assertEquals("/sync/dir/file.txt", info.getAbsolutePath());
        assertEquals(2048L, info.getSize());
        assertEquals("def456", info.getMd5());
        assertTrue(info.isDirectory());
        assertEquals(1, info.getChunkCount());
        assertEquals(0, info.getCurrentChunk());
    }

    @Test
    public void testToString() {
        long now = System.currentTimeMillis();
        FileInfo info = new FileInfo("test.txt", "/data/test.txt", 1024L, "abc123", now);
        String str = info.toString();

        assertTrue(str.contains("test.txt"));
        assertTrue(str.contains("1024"));
        assertTrue(str.contains("abc123"));
    }
}
