# SSL密钥库生成指南

本文档说明如何为两台服务器生成SSL密钥和证书，实现加密传输。

---

## 方案一：使用keytool命令生成（推荐）

### 步骤1：在服务器A生成密钥库

在服务器A上执行以下命令生成密钥库和证书：

```bash
# 生成密钥库（服务器A的标识）
keytool -genkeypair \
  -alias filesync \
  -keyalg RSA \
  -keysize 2048 \
  -validity 3650 \
  -keystore filesync.keystore \
  -storepass changeit \
  -keypass changeit \
  -dname "CN=ServerA_IP, OU=FileSync, O=YourOrg, L=City, ST=State, C=CN"
```

### 步骤2：从服务器A导出证书

```bash
# 导出服务器A的证书
keytool -exportcert \
  -alias filesync \
  -keystore filesync.keystore \
  -file server_a.cer \
  -storepass changeit
```

### 步骤3：在服务器B生成密钥库

```bash
# 生成密钥库（服务器B的标识）
keytool -genkeypair \
  -alias filesync \
  -keyalg RSA \
  -keysize 2048 \
  -validity 3650 \
  -keystore filesync.keystore \
  -storepass changeit \
  -keypass changeit \
  -dname "CN=ServerB_IP, OU=FileSync, O=YourOrg, L=City, ST=State, C=CN"
```

### 步骤4：从服务器B导出证书

```bash
# 导出服务器B的证书
keytool -exportcert \
  -alias filesync \
  -keystore filesync.keystore \
  -file server_b.cer \
  -storepass changeit
```

### 步骤5：在服务器A导入服务器B的证书

```bash
# 创建信任库并导入服务器B的证书
keytool -importcert \
  -alias filesync_b \
  -file server_b.cer \
  -keystore filesync.truststore \
  -storepass changeit
```

### 步骤6：在服务器B导入服务器A的证书

```bash
# 创建信任库并导入服务器A的证书
keytool -importcert \
  -alias filesync_a \
  -file server_a.cer \
  -keystore filesync.truststore \
  -storepass changeit
```

### 步骤7：部署文件

将生成的密钥库部署到两台服务器：

| 文件 | 服务器A | 服务器B |
|------|---------|---------|
| filesync.keystore | ✅自己的 | ✅导入的A的 |
| filesync.truststore | ✅导入的B的 | ✅自己的 |

---

## 方案二：使用脚本快速生成

```bash
#!/bin/bash
# generate-ssl.sh

# 服务器A IP
SERVER_A_IP="192.168.1.10"
# 服务器B IP
SERVER_B_IP="192.168.1.11"
# 密码（请修改）
PASSWORD="changeit"

# ========== 服务器A操作 ==========
# 生成密钥库
keytool -genkeypair -alias filesync -keyalg RSA -keysize 2048 -validity 3650 \
  -keystore filesync_a.keystore -storepass $PASSWORD -keypass $PASSWORD \
  -dname "CN=$SERVER_A_IP, OU=FileSync, O=YourOrg, L=City, ST=State, C=CN"

# 导出证书
keytool -exportcert -alias filesync -file server_a.cer -keystore filesync_a.keystore -storepass $PASSWORD

echo "服务器A密钥库生成完成: filesync_a.keystore"
echo "请将 server_a.cer 复制到服务器B，然后继续..."
```

---

## 验证SSL配置

生成密钥库后，可以通过以下命令验证：

```bash
# 查看密钥库内容
keytool -list -v -keystore filesync.keystore -storepass changeit

# 查看证书详情
keytool -printcert -file server_a.cer
```

---

## 常见问题

### Q: keytool命令找不到？

确保JDK/bin目录在PATH中，或使用完整路径：
```bash
$JAVA_HOME/bin/keytool
```

### Q: 双向认证失败？

1. 检查两台服务器的时钟是否同步
2. 检查CN是否与实际IP/主机名匹配
3. 检查密码是否一致

### Q: 性能影响？

SSL握手会有轻微延迟，但传输性能不受影响。10Mbps带宽下，加密开销可忽略。

---

## 配置文件中启用SSL

```yaml
ssl-enabled: true
key-store-path: filesync.keystore
key-store-password: changeit
trust-store-path: filesync.truststore
trust-store-password: changeit
```

如果暂时不想使用SSL（测试阶段）：
```yaml
ssl-enabled: false
```
