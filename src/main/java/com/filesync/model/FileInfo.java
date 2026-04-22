package com.filesync.model;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.io.Serializable;

/**
 * 文件信息模型
 * 用于描述待同步的文件元数据
 */
public class FileInfo implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 文件相对于同步目录的路径 */
    private String relativePath;

    /** 文件绝对路径 */
    private String absolutePath;

    /** 文件大小（字节） */
    private long size;

    /** 文件MD5校验值 */
    private String md5;

    /** 文件最后修改时间（epoch毫秒，UTC） */
    private long lastModified;

    /** 是否是目录 */
    private boolean isDirectory;

    /** 文件分片数（仅对大文件有效） */
    private int chunkCount;

    /** 当前分片索引（用于断点续传） */
    private int currentChunk;

    public FileInfo() {
    }

    public FileInfo(String relativePath, String absolutePath, long size, String md5, long lastModified) {
        this.relativePath = relativePath;
        this.absolutePath = absolutePath;
        this.size = size;
        this.md5 = md5;
        this.lastModified = lastModified;
        this.isDirectory = false;
    }

    // ========== Getter/Setter ==========

    public String getRelativePath() {
        return relativePath;
    }

    public void setRelativePath(String relativePath) {
        this.relativePath = relativePath;
    }

    public String getAbsolutePath() {
        return absolutePath;
    }

    public void setAbsolutePath(String absolutePath) {
        this.absolutePath = absolutePath;
    }

    public long getSize() {
        return size;
    }

    public void setSize(long size) {
        this.size = size;
    }

    public String getMd5() {
        return md5;
    }

    public void setMd5(String md5) {
        this.md5 = md5;
    }

    public long getLastModified() {
        return lastModified;
    }

    public void setLastModified(long lastModified) {
        this.lastModified = lastModified;
    }

    public boolean isDirectory() {
        return isDirectory;
    }

    public void setDirectory(boolean directory) {
        isDirectory = directory;
    }

    public int getChunkCount() {
        return chunkCount;
    }

    public void setChunkCount(int chunkCount) {
        this.chunkCount = chunkCount;
    }

    public int getCurrentChunk() {
        return currentChunk;
    }

    public void setCurrentChunk(int currentChunk) {
        this.currentChunk = currentChunk;
    }

    @Override
    public String toString() {
        return "FileInfo{" +
                "relativePath='" + relativePath + '\'' +
                ", size=" + size +
                ", md5='" + md5 + '\'' +
                ", lastModified=" + lastModified +
                '}';
    }
}
