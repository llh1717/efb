package com.filesync.network;

import com.filesync.config.AppConfig;
import com.filesync.sync.FileSyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 同步服务端启动器
 *
 * 在主进程中同时启动：
 * 1. TCP服务端（监听对端连接，接收文件）
 * 2. 同步调度器（定时执行同步任务）
 */
public class SyncServerStarter {

    private static final Logger logger = LoggerFactory.getLogger(SyncServerStarter.class);

    private final SyncServerHandler server;
    private final Thread serverThread;

    public SyncServerStarter(FileSyncService syncService) {
        this.server = new SyncServerHandler(AppConfig.getInstance());

        this.serverThread = new Thread(() -> {
            try {
                server.start();
            } catch (Exception e) {
                logger.error("服务端异常退出", e);
                System.exit(1);
            }
        }, "SyncServer");
        this.serverThread.setDaemon(true);
    }

    /**
     * 启动服务端
     */
    public void start() {
        serverThread.start();
        logger.info("同步服务端已启动");
    }

    /**
     * 停止服务端
     */
    public void stop() {
        server.stop();
        try {
            serverThread.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 刷新本地文件索引
     */
    public void refreshIndex() {
        server.refreshIndex();
    }
}
