package com.filesync.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.Yaml;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Map;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 应用配置管理
 *
 * 配置文件位于 jar 同目录下的 config.yml
 */
public class AppConfig {

    private static final Logger logger = LoggerFactory.getLogger(AppConfig.class);
    private static AppConfig instance;

    /** 本地同步目录路径 */
    private String syncPath;

    /** 对端服务器IP */
    private String remoteHost;

    /** 对端服务器端口 */
    private int remotePort;

    /** 本机监听端口（用于接收对端连接） */
    private int localPort;

    /** 同步时间窗口-开始小时 */
    private int syncStartHour;

    /** 同步时间窗口-结束小时 */
    private int syncEndHour;

    /** 测试模式：设置为true则立即执行一次同步（不等待时间窗口） */
    private boolean testMode = false;

    /** 单个分片大小（字节），默认2MB */
    private int chunkSize = 2 * 1024 * 1024;

    /** 带宽限制（字节/秒），默认10Mbps = 1.25MB/s */
    private long bandwidthLimit = 1250000L;

    /** 文件扩展名过滤（逗号分隔），为空则全部同步 */
    private String excludeExtensions;

    /** 目录名过滤（逗号分隔），为空则全部同步 */
    private String excludeDirs;

    /** 启用SSL加密传输 */
    private boolean sslEnabled = true;

    /** SSL密钥库路径 */
    private String keyStorePath;

    /** SSL密钥库密码 */
    private String keyStorePassword;

    /** SSL信任库路径 */
    private String trustStorePath;

    /** SSL信任库密码 */
    private String trustStorePassword;

    /** 启用定时调度器（发送端），默认true */
    private boolean schedulerEnabled = true;

    private AppConfig() {
        loadConfig();
    }

    public static synchronized AppConfig getInstance() {
        if (instance == null) {
            instance = new AppConfig();
        }
        return instance;
    }

    /**
     * 从config.yml加载配置
     */
    @SuppressWarnings("unchecked")
    private void loadConfig() {
        try {
            // 查找config.yml：先查当前目录，再查jar所在目录
            File configFile = findConfigFile();
            if (configFile == null) {
                throw new RuntimeException("未找到配置文件 config.yml");
            }

            logger.info("加载配置文件: {}", configFile.getAbsolutePath());

            Yaml yaml = new Yaml();
            try (InputStream is = new FileInputStream(configFile)) {
                Map<String, Object> config = yaml.load(is);

                // 必需配置
                this.syncPath = getString(config, "sync-path", "/data/sync");
                this.remoteHost = getString(config, "remote-host", "127.0.0.1");
                this.remotePort = getInt(config, "remote-port", 9000);
                this.localPort = getInt(config, "local-port", 9001);

                // 可选配置
                this.syncStartHour = getInt(config, "sync-start-hour", 1);
                this.syncEndHour = getInt(config, "sync-end-hour", 5);
                this.chunkSize = getInt(config, "chunk-size", 2 * 1024 * 1024);
                this.bandwidthLimit = getLong(config, "bandwidth-limit", 1250000L);
                this.excludeExtensions = getString(config, "exclude-extensions", "");
                this.excludeDirs = getString(config, "exclude-dirs", "");
                this.sslEnabled = getBoolean(config, "ssl-enabled", true);
                this.keyStorePath = getString(config, "key-store-path", "");
                this.keyStorePassword = getString(config, "key-store-password", "changeit");
                this.trustStorePath = getString(config, "trust-store-path", "");
                this.trustStorePassword = getString(config, "trust-store-password", "changeit");
                this.schedulerEnabled = getBoolean(config, "scheduler-enabled", true);
                this.testMode = getBoolean(config, "test-mode", false);

                // 校验同步时间窗口
                if (syncStartHour < 0 || syncStartHour > 23 || syncEndHour < 0 || syncEndHour > 23) {
                    throw new RuntimeException("同步时间小时值必须在0-23之间");
                }
                if (syncStartHour >= syncEndHour) {
                    throw new RuntimeException("sync-start-hour 必须小于 sync-end-hour");
                }
            }

        } catch (Exception e) {
            logger.error("加载配置失败", e);
            throw new RuntimeException("配置加载失败: " + e.getMessage(), e);
        }
    }

    /**
     * 查找配置文件：先当前目录，再jar同目录
     */
    private File findConfigFile() {
        String[] searchPaths = {
            "config.yml",
            System.getProperty("user.dir") + "/config.yml",
            getJarDir() + "/config.yml"
        };

        for (String path : searchPaths) {
            File f = new File(path);
            if (f.exists() && f.isFile()) {
                return f;
            }
        }
        return null;
    }

    /**
     * 获取jar所在的目录
     */
    private String getJarDir() {
        String jarPath = System.getProperty("java.class.path");
        int idx = jarPath.indexOf('!');
        if (idx > 0) {
            jarPath = jarPath.substring(0, idx);
        }
        idx = jarPath.lastIndexOf(File.separator);
        if (idx > 0) {
            return jarPath.substring(0, idx);
        }
        return ".";
    }

    private String getString(Map<String, Object> config, String key, String defaultValue) {
        Object val = config.get(key);
        return val != null ? val.toString() : defaultValue;
    }

    private int getInt(Map<String, Object> config, String key, int defaultValue) {
        Object val = config.get(key);
        if (val == null) return defaultValue;
        if (val instanceof Number) return ((Number) val).intValue();
        return Integer.parseInt(val.toString());
    }

    private long getLong(Map<String, Object> config, String key, long defaultValue) {
        Object val = config.get(key);
        if (val == null) return defaultValue;
        if (val instanceof Number) return ((Number) val).longValue();
        return Long.parseLong(val.toString());
    }

    private boolean getBoolean(Map<String, Object> config, String key, boolean defaultValue) {
        Object val = config.get(key);
        if (val == null) return defaultValue;
        if (val instanceof Boolean) return (Boolean) val;
        return Boolean.parseBoolean(val.toString());
    }

    // ========== Getter ==========

    public String getSyncPath() {
        return syncPath;
    }

    public String getRemoteHost() {
        return remoteHost;
    }

    public int getRemotePort() {
        return remotePort;
    }

    public int getLocalPort() {
        return localPort;
    }

    public int getSyncStartHour() {
        return syncStartHour;
    }

    public int getSyncEndHour() {
        return syncEndHour;
    }

    public int getChunkSize() {
        return chunkSize;
    }

    public long getBandwidthLimit() {
        return bandwidthLimit;
    }

    public String getExcludeExtensions() {
        return excludeExtensions;
    }

    public String getExcludeDirs() {
        return excludeDirs;
    }

    public boolean isSslEnabled() {
        return sslEnabled;
    }

    public String getKeyStorePath() {
        return keyStorePath;
    }

    public String getKeyStorePassword() {
        return keyStorePassword;
    }

    public String getTrustStorePath() {
        return trustStorePath;
    }

    public String getTrustStorePassword() {
        return trustStorePassword;
    }

    public boolean isSchedulerEnabled() {
        return schedulerEnabled;
    }

    public boolean isTestMode() {
        return testMode;
    }

    /**
     * 创建SSL上下文
     */
    public javax.net.ssl.SSLContext createSSLContext() throws Exception {
        if (!sslEnabled) {
            throw new IllegalStateException("SSL未启用");
        }

        String keyStore = keyStorePath;
        String trustStore = trustStorePath;

        // 如果路径为空，使用classpath默认路径
        if (keyStore == null || keyStore.isEmpty()) {
            keyStore = findKeystoreFile("filesync.keystore");
        }
        if (trustStore == null || trustStore.isEmpty()) {
            trustStore = findKeystoreFile("filesync.truststore");
        }

        KeyStore keyStoreInstance = KeyStore.getInstance("JKS");
        KeyStore trustStoreInstance = KeyStore.getInstance("JKS");

        // 加载密钥库
        try (FileInputStream fis = new FileInputStream(keyStore)) {
            keyStoreInstance.load(fis, keyStorePassword.toCharArray());
        }

        // 加载信任库
        try (FileInputStream fis = new FileInputStream(trustStore)) {
            trustStoreInstance.load(fis, trustStorePassword.toCharArray());
        }

        KeyManagerFactory kmf = KeyManagerFactory.getInstance("SunX509");
        kmf.init(keyStoreInstance, keyStorePassword.toCharArray());

        TrustManagerFactory tmf = TrustManagerFactory.getInstance("SunX509");
        tmf.init(trustStoreInstance);

        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);

        return sslContext;
    }

    /**
     * 查找密钥库文件
     */
    private String findKeystoreFile(String filename) {
        String[] searchPaths = {
            filename,
            System.getProperty("user.dir") + "/" + filename,
            getJarDir() + "/" + filename
        };

        for (String path : searchPaths) {
            File f = new File(path);
            if (f.exists()) {
                return path;
            }
        }
        return filename;
    }

    /**
     * 判断当前时间是否在同步时间窗口内
     */
    public boolean isInSyncTimeWindow() {
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        int hour = now.getHour();
        return hour >= syncStartHour && hour < syncEndHour;
    }
}
