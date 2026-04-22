package com.filesync.scheduler;

import com.filesync.config.AppConfig;
import com.filesync.sync.FileSyncService;
import com.filesync.util.ExecutionIdUtil;
import com.filesync.util.PerExecutionFileAppender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 同步调度器
 *
 * 功能：
 * 1. 检查是否在同步时间窗口内（凌晨1:00-5:00）
 * 2. 每分钟检查一次，满足条件则启动同步
 * 3. 同步完成后等待下一个周期
 */
public class SyncScheduler {

    private static final Logger logger = LoggerFactory.getLogger(SyncScheduler.class);

    private final FileSyncService syncService;
    private final AppConfig config;

    /** 调度线程 */
    private Thread schedulerThread;

    /** 是否运行中 */
    private volatile boolean running = true;

    public SyncScheduler(FileSyncService syncService, AppConfig config) {
        this.syncService = syncService;
        this.config = config;
    }

    /**
     * 启动调度器
     */
    public void start() {
        schedulerThread = new Thread(this::run, "SyncScheduler");
        schedulerThread.setDaemon(true);
        schedulerThread.start();
        logger.info("调度器已启动，等待同步时间窗口...");
    }

    /**
     * 停止调度器
     */
    public void stop() {
        running = false;
        if (schedulerThread != null) {
            schedulerThread.interrupt();
        }
    }

    /**
     * 执行一次同步（带执行ID追踪）
     */
    private void doSyncOnce() {
        String executionId = ExecutionIdUtil.generateAndSet();
        logger.info("同步执行开始，executionId: {}", executionId);
        try {
            syncService.doSync();
        } catch (Exception e) {
            logger.error("同步失败", e);
        } finally {
            ExecutionIdUtil.clear();
            PerExecutionFileAppender.closeAll();
            logger.info("同步执行结束，executionId: {}", executionId);
        }
    }

    /**
     * 调度主循环
     */
    private void run() {
        // 测试模式：立即执行一次同步然后退出
        if (config.isTestMode()) {
            logger.info("测试模式：立即执行同步");
            doSyncOnce();
            return;
        }

        while (running) {
            try {
                // 检查是否在同步时间窗口
                if (isInSyncWindow()) {
                    logger.info("进入同步时间窗口，当前时间: {}", LocalDateTime.now());

                    // 执行同步
                    doSyncOnce();

                    // 同步完成后等待
                    logger.info("30分钟后再次检查...");
                    Thread.sleep(1800000); // 30分钟后再次检查
                } else {
                    // 不在时间窗口内，等待1分钟后再次检查
                    LocalDateTime now = LocalDateTime.now();
                    int hour = now.getHour();

                    // 计算距离下一个同步窗口的秒数
                    long secondsToNextWindow;

                    if (hour < config.getSyncStartHour()) {
                        // 还没到今天的时间窗口
                        LocalDateTime next = now.truncatedTo(ChronoUnit.HOURS)
                            .plusHours(config.getSyncStartHour() - hour);
                        secondsToNextWindow = ChronoUnit.SECONDS.between(now, next);
                    } else if (hour >= config.getSyncEndHour()) {
                        // 已超过今天的时间窗口，等明天
                        LocalDateTime tomorrow = now.truncatedTo(ChronoUnit.HOURS)
                            .plusHours(24 + config.getSyncStartHour() - hour);
                        secondsToNextWindow = ChronoUnit.SECONDS.between(now, tomorrow);
                    } else {
                        // 在时间窗口内但刚检查完，等待1分钟
                        secondsToNextWindow = 60;
                    }

                    logger.debug("不在同步窗口内，下一次检查在 {} 秒后", secondsToNextWindow);
                    Thread.sleep(Math.min(secondsToNextWindow * 1000, 60000));
                }

            } catch (InterruptedException e) {
                logger.info("调度器被中断");
                break;
            } catch (Exception e) {
                logger.error("调度器异常", e);
                try {
                    Thread.sleep(60000); // 发生异常时等待1分钟
                } catch (InterruptedException ie) {
                    break;
                }
            }
        }

        logger.info("调度器已停止");
    }

    /**
     * 判断当前是否在同步时间窗口内
     */
    private boolean isInSyncWindow() {
        return config.isInSyncTimeWindow();
    }

    /**
     * 手动触发一次同步（立即执行，不检查时间窗口）
     */
    public void triggerSync() {
        logger.info("手动触发同步任务");
        Thread syncThread = new Thread(() -> doSyncOnce(), "ManualSync");
        syncThread.start();
    }
}
