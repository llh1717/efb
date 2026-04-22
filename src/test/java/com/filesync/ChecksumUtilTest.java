package com.filesync;

import com.filesync.util.ChecksumUtil;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

/**
 * ChecksumUtil 单元测试
 */
public class ChecksumUtilTest {

    @Test
    public void testCalculateFileMD5() throws IOException {
        // 创建临时文件
        Path tempFile = Files.createTempFile("test", ".txt");
        Files.write(tempFile, "Hello World".getBytes());

        try {
            String md5 = ChecksumUtil.calculateFileMD5(tempFile.toFile());
            assertNotNull(md5);
            assertEquals(32, md5.length()); // MD5是32位十六进制
            // Hello World 的 MD5
            assertEquals("b10a8db164e0754105b7a99be72e3fe5", md5);
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    public void testCalculateChunkMD5() throws IOException {
        // 创建临时文件
        Path tempFile = Files.createTempFile("test", ".txt");
        Files.write(tempFile, "0123456789".getBytes());

        try {
            // 计算前5个字节的MD5
            String md5 = ChecksumUtil.calculateChunkMD5(tempFile.toFile().getAbsolutePath(), 0, 5);
            assertNotNull(md5);
            assertEquals(32, md5.length()); // MD5是32位十六进制
            // 验证是有效的十六进制
            assertTrue(md5.matches("[0-9a-f]{32}"));
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test(expected = IOException.class)
    public void testCalculateMD5FileNotFound() throws IOException {
        ChecksumUtil.calculateFileMD5("/nonexistent/file.txt");
    }
}
