# FileSync 项目备忘录

> 本文件记录项目的关键信息，便于后续优化和新增需求时快速了解项目状态。

## 当前版本

**v1.0.1** (2026-04-17)

### 最新修改

1. **目录时间同步修复** - 文件传输过程中父目录时间被覆盖的问题
2. **跳过文件时间戳更新** - MD5相同时目标端也更新时间戳
3. **目录删除功能** - 源端删除的目录，目标端同步删除
4. **控制台日志修复** - 所有日志输出到文件，无控制台污染

### 待验证问题

- 无

## 项目结构

```
D:\AI\CFI\
├── docs/               # 文档
│   ├── FileSync介绍.html        # PPT介绍
│   ├── 需求文档-文件同步小程序.md
│   ├── SSL密钥库生成指南.md
│   ├── 项目文件清单.md          # 文件清单
│   └── MEMO.md                 # 本备忘录
├── src/                # 源代码
└── target/            # Maven打包输出（部署用）
```

## 核心模块

| 模块 | 文件 | 功能 |
|------|------|------|
| 入口 | FileSyncApp.java | 初始化配置、启动调度器和服务端 |
| 配置 | AppConfig.java | 单例模式读取config.yml |
| 同步核心 | FileSyncService.java | 协调扫描、对比、传输流程 |
| 文件扫描 | FileScanner.java | 递归扫描目录、计算MD5 |
| 传输 | FileTransfer.java | TCP连接、分片发送、断点续传 |
| 服务端 | SyncServerHandler.java | 接收文件列表、管理目录、处理文件传输 |
| 调度 | SyncScheduler.java | 定时调度，控制同步时间窗口 |
| 断点存储 | ProgressStore.java | 管理.filesync_progress文件 |
| 日志 | PerExecutionFileAppender.java | 按执行ID分离日志文件 |

## 关键设计

### 同步流程

1. 扫描源目录，收集文件列表和MD5
2. 与目标端交换文件列表，获取跳过列表
3. 创建/更新目录，设置目录时间
4. 传输文件（分片 + MD5校验）
5. 删除目标端有而源端没有的文件和空目录
6. 重新设置目录时间（防止被文件传输覆盖）

### 协议设计

- 端口：9000（默认）
- 消息类型：SYNC_LIST, FILE_INFO, CHUNK_DATA, CHUNK_ACK, FILE_COMPLETE
- 断点续传：通过 startChunkIndex 支持从指定分片继续

### 目录时间处理

1. 第一阶段：创建目录（浅→深）
2. 第二阶段：设置目录时间（深→浅）
3. 第三阶段：传输文件（可能覆盖父目录时间）
4. 第四阶段：传输完成后重新设置所有目录时间（深→浅）

### 关键文件

| 文件 | 位置 | 用途 |
|------|------|------|
| .filesync_progress | 同步目录 | 断点续传进度记录 |
| .filesync_records | 同步目录 | 已完成文件记录（避免重复传输） |
| filesync-{executionId}.log | logs/ | 执行阶段日志 |
| filesync-default.log | logs/ | 启动阶段日志 |

## 配置说明

### 源服务器（发送端）

```yaml
sync-path: /opt/data/package
remote-host: 10.0.0.2    # 目标服务器IP
remote-port: 9000        # 目标服务器端口
local-port: 9001         # 本机监听端口
scheduler-enabled: true  # 启用定时调度
test-mode: false         # 正式运行
```

### 目标服务器（接收端）

```yaml
sync-path: /opt/data/package
remote-host: 10.0.0.1    # 源服务器IP
remote-port: 9001        # 源服务器端口
local-port: 9000         # 本机监听端口
scheduler-enabled: false  # 不启用调度
test-mode: false
```

## 构建与部署

```bash
# 构建
export JAVA_HOME=/c/Program Files/Java/jdk1.8.0_251
mvn package -DskipTests

# 部署包位置（Maven打包后）
target/源服务器/filesync.jar
target/目标服务器/filesync.jar
```

## 后续优化建议

1. **目录过滤功能** - 目前有 exclude-dirs 但未完全实现
2. **文件过滤功能** - 目前有 exclude-extensions 配置但未完全实现
3. **增量MD5计算** - 大文件MD5计算耗时，可考虑支持增量模式
4. **并发传输** - 目前单文件串行传输，可改为多文件并行
5. **HTTP管理接口** - 提供状态查询、配置更新接口
6. **监控告警** - 同步失败时发送告警通知
7. **SSL双向认证** - 目前SSL已实现但测试时关闭了

## Bug记录

### v1.0.1 修复

- [x] 目录时间在文件传输后被覆盖
- [x] 跳过文件时目标端不更新时间戳
- [x] 目录删除功能不工作（NoSuchElementException）
- [x] 程序启动时控制台输出日志

### 待确认

- 无

## 联系方式

（如有需要可补充）
