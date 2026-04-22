package com.filesync.util;

import org.slf4j.MDC;

import java.util.UUID;

/**
 * 执行ID工具类
 *
 * 管理每次同步执行的唯一ID，用于日志文件分离
 */
public class ExecutionIdUtil {

    private static final String KEY = "executionId";

    /**
     * 生成并设置新的执行ID
     * @return 生成的执行ID
     */
    public static String generateAndSet() {
        String id = generateId();
        MDC.put(KEY, id);
        return id;
    }

    /**
     * 获取当前执行ID
     */
    public static String getCurrent() {
        return MDC.get(KEY);
    }

    /**
     * 清除执行ID
     */
    public static void clear() {
        MDC.remove(KEY);
    }

    /**
     * 生成执行ID：yyyyMMdd-HHmmss-threadName
     * 对于test-mode的第一次执行，用yyyyMMdd-HHmmss作为简化ID
     */
    private static String generateId() {
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        String ts = now.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        String thread = Thread.currentThread().getName();
        // test-mode线程名是 main，scheduler-mode是 SyncScheduler 或 ManualSync
        if (thread.equals("main") || thread.startsWith("SyncScheduler")) {
            return ts;
        }
        return ts + "-" + thread;
    }
}
