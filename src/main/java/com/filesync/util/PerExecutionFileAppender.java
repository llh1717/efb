package com.filesync.util;

import ch.qos.logback.core.Appender;
import ch.qos.logback.core.AppenderBase;
import ch.qos.logback.core.spi.DeferredProcessingAware;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按执行ID分离日志的Appender
 *
 * 每次同步执行有独立的日志文件 logs/filesync-{executionId}.log
 * 执行完成后自动关闭文件
 */
public class PerExecutionFileAppender extends AppenderBase<DeferredProcessingAware> {

    private static final String LOG_DIR = "logs";
    private static final String LOG_PREFIX = "filesync-";
    private static final String LOG_SUFFIX = ".log";

    /** 执行ID -> 当前活跃的写入器 */
    private static final ConcurrentHashMap<String, Writer> activeWriters = new ConcurrentHashMap<>();

    /** 当前执行ID（线程绑定） */
    private String currentExecutionId;

    /** 默认写入器（无执行ID时使用） */
    private Writer defaultWriter;

    public PerExecutionFileAppender() {
        super();
    }

    @Override
    public void start() {
        super.start();
        // 创建默认日志文件（无执行ID时使用）
        try {
            File dir = new File(LOG_DIR);
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File defaultLogFile = new File(LOG_DIR, LOG_PREFIX + "default" + LOG_SUFFIX);
            OutputStream fos = new FileOutputStream(defaultLogFile, true);
            defaultWriter = new OutputStreamWriter(fos, StandardCharsets.UTF_8);
        } catch (IOException e) {
            addError("无法创建默认日志文件", e);
            // 回退到空写入器
            defaultWriter = new OutputStreamWriter(new ByteArrayOutputStream(), StandardCharsets.UTF_8);
        }
    }

    @Override
    protected void append(DeferredProcessingAware event) {
        // 获取当前执行ID
        String executionId = ExecutionIdUtil.getCurrent();
        if (executionId == null || executionId.isEmpty()) {
            // 无执行ID，写入默认日志文件
            writeToDefault(event);
            return;
        }

        // 检查是否切换了执行（从有ID变成无ID，需要关闭旧文件）
        if (currentExecutionId != null && !currentExecutionId.equals(executionId)) {
            // 执行切换，关闭前一个执行的文件
            closeExecution(currentExecutionId);
        }
        currentExecutionId = executionId;

        // 获取或创建该执行ID的写入器
        Writer writer = activeWriters.get(executionId);
        if (writer == null) {
            writer = createWriterForExecution(executionId);
            activeWriters.put(executionId, writer);
        }

        // 写入日志
        writeEvent(writer, event);
    }

    /**
     * 关闭指定执行的写入器
     */
    private synchronized void closeExecution(String executionId) {
        Writer writer = activeWriters.remove(executionId);
        if (writer != null) {
            try {
                writer.flush();
                writer.close();
            } catch (IOException ignored) {}
        }
        if (executionId.equals(currentExecutionId)) {
            currentExecutionId = null;
        }
    }

    /**
     * 为指定执行ID创建写入器
     */
    private Writer createWriterForExecution(String executionId) {
        try {
            // 确保目录存在
            File dir = new File(LOG_DIR);
            if (!dir.exists()) {
                dir.mkdirs();
            }

            // 日志文件路径
            File logFile = new File(LOG_DIR, LOG_PREFIX + executionId + LOG_SUFFIX);

            // 如果文件已存在（同名执行ID的旧残留），追加写入
            OutputStream fos = new FileOutputStream(logFile, true);
            return new OutputStreamWriter(fos, StandardCharsets.UTF_8);
        } catch (IOException e) {
            addError("无法创建日志文件: " + executionId, e);
            // 回退到默认输出
            return defaultWriter;
        }
    }

    private void writeToDefault(DeferredProcessingAware event) {
        // 顺便关闭当前执行的文件
        if (currentExecutionId != null) {
            closeExecution(currentExecutionId);
            currentExecutionId = null;
        }
        // 格式化并写入默认日志文件
        String line = event.toString() + "\n";
        try {
            defaultWriter.write(line);
            defaultWriter.flush();
        } catch (IOException ignored) {}
    }

    private void writeEvent(Writer writer, DeferredProcessingAware event) {
        try {
            String line = event.toString() + "\n";
            writer.write(line);
            writer.flush();
        } catch (IOException e) {
            addError("写入日志失败", e);
        }
    }

    /**
     * 强制关闭所有写入器（应用关闭时调用）
     */
    public static void closeAll() {
        for (String executionId : activeWriters.keySet()) {
            Writer writer = activeWriters.remove(executionId);
            if (writer != null) {
                try {
                    writer.flush();
                    writer.close();
                } catch (IOException ignored) {}
            }
        }
    }

    @Override
    public void stop() {
        closeAll();
        super.stop();
    }
}
