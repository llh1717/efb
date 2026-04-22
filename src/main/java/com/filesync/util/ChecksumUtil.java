package com.filesync.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 文件校验工具
 * 提供MD5计算功能，支持文件整体和分片校验
 */
public class ChecksumUtil {

    private static final Logger logger = LoggerFactory.getLogger(ChecksumUtil.class);
    private static final int BUFFER_SIZE = 8192;

    /**
     * 计算整个文件的MD5值
     */
    public static String calculateFileMD5(String filePath) throws IOException {
        return calculateFileMD5(new File(filePath));
    }

    /**
     * 计算整个文件的MD5值
     */
    public static String calculateFileMD5(File file) throws IOException {
        if (!file.exists() || !file.isFile()) {
            throw new FileNotFoundException("文件不存在: " + file.getAbsolutePath());
        }

        try (FileInputStream fis = new FileInputStream(file)) {
            return calculateMD5(fis);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("MD5算法不可用", e);
        }
    }

    /**
     * 计算文件指定分片的MD5值
     *
     * @param filePath 文件路径
     * @param offset   分片起始偏移
     * @param length   分片长度
     * @return 分片的MD5值
     */
    public static String calculateChunkMD5(String filePath, long offset, long length) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(filePath, "r");
             InputStream is = new FileInputStream(raf.getFD())) {

            raf.seek(offset);

            // 限制读取长度
            InputStream limitedStream = new LimitedInputStream(is, length);
            return calculateMD5(limitedStream);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("MD5算法不可用", e);
        }
    }

    /**
     * 计算分片MD5（带偏移量的输入流）
     */
    private static String calculateMD5(InputStream is) throws IOException, NoSuchAlgorithmException {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] buffer = new byte[BUFFER_SIZE];
        int bytesRead;

        while ((bytesRead = is.read(buffer)) != -1) {
            md.update(buffer, 0, bytesRead);
        }

        byte[] digest = md.digest();
        return bytesToHex(digest);
    }

    /**
     * 字节数组转十六进制字符串
     */
    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    /**
     * 快速检查文件是否变化（仅比较文件大小和最后修改时间）
     */
    public static boolean isFileChangedQuick(File localFile, long remoteSize, long remoteLastModified) {
        if (!localFile.exists()) return true;
        if (localFile.length() != remoteSize) return true;
        // 允许1秒的时间误差
        return Math.abs(localFile.lastModified() - remoteLastModified) > 1000;
    }

    /**
     * 限制输入流读取长度
     */
    private static class LimitedInputStream extends InputStream {
        private final InputStream source;
        private long remaining;

        LimitedInputStream(InputStream source, long limit) {
            this.source = source;
            this.remaining = limit;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) return -1;
            int b = source.read();
            if (b != -1) remaining--;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) return -1;
            int toRead = (int) Math.min(len, remaining);
            int bytesRead = source.read(b, off, toRead);
            if (bytesRead != -1) remaining -= bytesRead;
            return bytesRead;
        }

        @Override
        public int available() throws IOException {
            return (int) Math.min(source.available(), remaining);
        }
    }
}
