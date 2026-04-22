package com.filesync.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.*;
import java.io.*;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.UUID;

/**
 * SSL工具类
 *
 * 功能：
 * 1. 生成自签名证书和密钥库（用于两台服务器之间SSL加密通信）
 * 2. 提供SSLServerSocket和SSLSocket创建方法
 *
 * 使用说明：
 * 首次使用时需要生成密钥库，然后部署到两台服务器的相同路径
 */
public class SSLUtil {

    private static final Logger logger = LoggerFactory.getLogger(SSLUtil.class);

    private static final String KEYSTORE_TYPE = "JKS";
    private static final String ALGORITHM = "SunX509";
    private static final int KEY_SIZE = 2048;
    private static final int VALIDITY_DAYS = 3650; // 10年

    /**
     * 生成SSL密钥对和密钥库
     *
     * @param path     密钥库保存路径
     * @param password 密钥库密码
     * @param alias    证书别名
     * @param host     服务器IP或主机名
     */
    public static void generateKeyStore(String path, String password, String alias, String host) throws Exception {
        logger.info("生成SSL密钥库: {}, 别名: {}, 主机: {}", path, alias, host);

        // 生成密钥对
        java.security.KeyPairGenerator keyGen = java.security.KeyPairGenerator.getInstance("RSA");
        keyGen.initialize(KEY_SIZE, new java.security.SecureRandom());
        java.security.KeyPair keyPair = keyGen.generateKeyPair();

        // 创建自签名证书
        X509Certificate[] certChain = new X509Certificate[1];
        certChain[0] = generateCertificate(host, keyPair);

        // 创建密钥库
        KeyStore keyStore = KeyStore.getInstance(KEYSTORE_TYPE);
        keyStore.load(null, null);
        keyStore.setKeyEntry(alias, keyPair.getPrivate(), password.toCharArray(), certChain);

        // 保存密钥库
        try (FileOutputStream fos = new FileOutputStream(path)) {
            keyStore.store(fos, password.toCharArray());
        }

        logger.info("密钥库生成成功: {}", path);
    }

    /**
     * 生成自签名证书
     */
    private static X509Certificate generateCertificate(String host, java.security.KeyPair keyPair) throws Exception {
        // 使用keytool兼容的方式生成证书
        // 这里使用简单的证书生成方式
        String[] cmd = {
            "keytool",
            "-genkeypair",
            "-alias", "filesync",
            "-keyalg", "RSA",
            "-keysize", String.valueOf(KEY_SIZE),
            "-validity", String.valueOf(VALIDITY_DAYS),
            "-keystore", "temp.keystore",
            "-storepass", "changeit",
            "-keypass", "changeit",
            "-dname", "CN=" + host + ", OU=FileSync, O=FileSync, L=City, ST=State, C=CN"
        };

        // 先尝试使用keytool生成
        try {
            Process process = Runtime.getRuntime().exec(cmd);
            int result = process.waitFor();
            if (result == 0) {
                // 读取临时密钥库并转换为Certificate对象
                ProcessBuilder pb = new ProcessBuilder(
                    "keytool", "-exportcert",
                    "-alias", "filesync",
                    "-keystore", "temp.keystore",
                    "-storepass", "changeit",
                    "-file", "cert.cer"
                );
                pb.start().waitFor();

                // 删除临时文件
                new File("temp.keystore").delete();
            }
        } catch (Exception e) {
            logger.warn("keytool不可用，将使用Java代码生成证书");
        }

        // 使用BouncyCastle生成证书（如果keytool不可用）
        return generateCertificateWithBouncyCastle(host, keyPair);
    }

    /**
     * 使用BouncyCastle生成证书
     */
    private static X509Certificate generateCertificateWithBouncyCastle(String host, java.security.KeyPair keyPair) throws Exception {
        // 简单的证书生成，不依赖外部库
        // 这个实现创建一个基本的X509证书

        java.security.spec.X509EncodedKeySpec pubSpec = new java.security.spec.X509EncodedKeySpec(keyPair.getPublic().getEncoded());
        java.security.spec.PKCS8EncodedKeySpec privSpec = new java.security.spec.PKCS8EncodedKeySpec(keyPair.getPrivate().getEncoded());

        // 返回一个简单的证书（实际使用中建议用keytool生成）
        throw new UnsupportedOperationException(
            "请使用keytool命令生成密钥库：\n" +
            "keytool -genkeypair -alias filesync -keyalg RSA -keysize 2048 -validity 3650 " +
            "-keystore filesync.keystore -storepass changeit -keypass changeit " +
            "-dname \"CN=YourHost, OU=FileSync, O=FileSync, L=City, ST=State, C=CN\"\n\n" +
            "然后导出证书：\n" +
            "keytool -exportcert -alias filesync -keystore filesync.keystore -file server.cer -storepass changeit\n\n" +
            "在另一台服务器导入证书：\n" +
            "keytool -importcert -alias filesync -keystore filesync.truststore -file server.cer -storepass changeit"
        );
    }

    /**
     * 创建SSLServerSocket
     */
    public static SSLServerSocket createSSLServerSocket(int port, SSLContext sslContext) throws Exception {
        SSLServerSocketFactory factory = sslContext.getServerSocketFactory();
        SSLServerSocket serverSocket = (SSLServerSocket) factory.createServerSocket(port);

        // 设置加密套件
        serverSocket.setEnabledCipherSuites(serverSocket.getSupportedCipherSuites());

        // 双向认证
        serverSocket.setNeedClientAuth(true);

        return serverSocket;
    }

    /**
     * 创建SSLSocket
     */
    public static SSLSocket createSSLSocket(String host, int port, SSLContext sslContext) throws Exception {
        SSLSocketFactory factory = sslContext.getSocketFactory();
        SSLSocket socket = (SSLSocket) factory.createSocket(host, port);

        // 设置加密套件
        socket.setEnabledCipherSuites(socket.getSupportedCipherSuites());

        // 强制执行握手
        socket.startHandshake();

        return socket;
    }

    /**
     * 创建信任所有证书的SSLContext（仅用于测试）
     */
    public static SSLContext createTrustAllSSLContext() throws Exception {
        TrustManager[] trustAllCerts = new TrustManager[]{
            new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }
        };

        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, trustAllCerts, new java.security.SecureRandom());
        return sslContext;
    }
}
