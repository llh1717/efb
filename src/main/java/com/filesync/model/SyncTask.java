package com.filesync.model;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 同步任务记录
 * 用于记录每次同步任务的执行状态
 */
public class SyncTask implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 任务ID */
    private String taskId;

    /** 文件信息 */
    private FileInfo fileInfo;

    /** 任务状态：PENDING, IN_PROGRESS, COMPLETED, FAILED */
    private String status;

    /** 已传输字节数 */
    private long transferredBytes;

    /** 已传输分片数 */
    private int transferredChunks;

    /** 错误信息 */
    private String errorMessage;

    /** 任务开始时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime startTime;

    /** 任务结束时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime endTime;

    public SyncTask() {
    }

    public SyncTask(String taskId, FileInfo fileInfo) {
        this.taskId = taskId;
        this.fileInfo = fileInfo;
        this.status = "PENDING";
        this.startTime = LocalDateTime.now();
    }

    public void markInProgress() {
        this.status = "IN_PROGRESS";
    }

    public void markCompleted() {
        this.status = "COMPLETED";
        this.endTime = LocalDateTime.now();
    }

    public void markFailed(String errorMessage) {
        this.status = "FAILED";
        this.errorMessage = errorMessage;
        this.endTime = LocalDateTime.now();
    }

    // ========== Getter/Setter ==========

    public String getTaskId() {
        return taskId;
    }

    public void setTaskId(String taskId) {
        this.taskId = taskId;
    }

    public FileInfo getFileInfo() {
        return fileInfo;
    }

    public void setFileInfo(FileInfo fileInfo) {
        this.fileInfo = fileInfo;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public long getTransferredBytes() {
        return transferredBytes;
    }

    public void setTransferredBytes(long transferredBytes) {
        this.transferredBytes = transferredBytes;
    }

    public int getTransferredChunks() {
        return transferredChunks;
    }

    public void setTransferredChunks(int transferredChunks) {
        this.transferredChunks = transferredChunks;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public LocalDateTime getStartTime() {
        return startTime;
    }

    public void setStartTime(LocalDateTime startTime) {
        this.startTime = startTime;
    }

    public LocalDateTime getEndTime() {
        return endTime;
    }

    public void setEndTime(LocalDateTime endTime) {
        this.endTime = endTime;
    }

    /**
     * 获取执行耗时（秒）
     */
    public long getDurationSeconds() {
        if (startTime == null) return 0;
        LocalDateTime end = endTime != null ? endTime : LocalDateTime.now();
        return java.time.Duration.between(startTime, end).getSeconds();
    }
}
