package com.filesync;

import com.filesync.config.AppConfig;
import com.filesync.network.SyncServerStarter;
import com.filesync.scheduler.SyncScheduler;
import com.filesync.sync.FileSyncService;
import com.filesync.util.ExecutionIdUtil;
import com.filesync.util.PerExecutionFileAppender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 文件同步小程序主入口
 *
 * 功能：定时将本地目录文件同步到对端服务器
 * 特性：分片传输、断点续传、MD5校验、带宽限制
 */
public class FileSyncApp {

    private static final Logger logger = LoggerFactory.getLogger(FileSyncApp.class);

    private static SyncServerStarter serverStarter;
    private static SyncScheduler scheduler;

    public static void main(String[] args) {
        // 为test-mode设置执行ID（覆盖整个会话）
        ExecutionIdUtil.generateAndSet();

        logger.info("========== FileSync 文件同步小程序启动 ==========");

        try {
            // 加载配置
            AppConfig config = AppConfig.getInstance();
            logger.info("配置加载完成");
            logger.info("同步目录: {}", config.getSyncPath());
            logger.info("对端地址: {}:{}", config.getRemoteHost(), config.getRemotePort());
            logger.info("本机监听端口: {}", config.getLocalPort());
            logger.info("同步时间窗口: {}:00 - {}:00",
                config.getSyncStartHour(), config.getSyncEndHour());

            // 初始化同步服务
            FileSyncService syncService = new FileSyncService();

            // 启动TCP服务端（接收对端文件）
            serverStarter = new SyncServerStarter(syncService);
            serverStarter.start();

            // 启动定时调度器（仅发送端启用）
            if (config.isSchedulerEnabled()) {
                scheduler = new SyncScheduler(syncService, config);
                scheduler.start();
                logger.info("定时调度器已启动");
            } else {
                logger.info("定时调度器已禁用（接收模式）");
            }

            logger.info("========== FileSync 启动成功 ==========");

            // 添加关闭钩子
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                logger.info("收到关闭信号，正在停止...");
                if (scheduler != null) scheduler.stop();
                if (serverStarter != null) serverStarter.stop();
                syncService.shutdown();
                ExecutionIdUtil.clear();
                PerExecutionFileAppender.closeAll();
                logger.info("FileSync 已停止");
            }));

            // 主线程等待，保持进程运行
            Thread.currentThread().join();

        } catch (Exception e) {
            logger.error("FileSync 启动失败", e);
            ExecutionIdUtil.clear();
            PerExecutionFileAppender.closeAll();
            System.exit(1);
        }
    }
}
