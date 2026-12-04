# PebbleLog

PebbleLog（石记）是面向 Android 的轻量级本地日志与异常诊断 SDK 项目。它的目标是让应用在设备上留存来自 Java、Kotlin 和 C/C++ 的日志，在用户报告问题时，开发者可以按时间和进程导出记录，还原异常发生前的经过。

## 项目状态与开发路线

v0.5 当前为内部验收候选。Java、Kotlin、C、C++ 的本地日志共用进程内队列和 Writer。模拟器已覆盖 API 23、29、30、31、34、35 以及 4 KB/16 KB 页面。实体 ARM64 与 OEM 现场验收待补。[新机开发环境](docs/engineering/DEVELOPMENT_ENVIRONMENT.md)

| 阶段 | 范围 | 状态 |
|---|---|---|
| H0 工程基础 | Codex 协作规则、Ruler 配置、四个工作流 Skill 和验收报告 | 已提交 |
| H2 Android 工程骨架 | Gradle Wrapper、Library AAR、Sample APK 和 Native Smoke | 设备覆盖见[当前架构](docs/architecture/current.md) |
| v0.1 核心日志引擎 | Java/Kotlin 共用的 Log API、JNI 桥接、C/C++ 日志入口、mmap 存储与恢复、基础导出 | 实现与模拟器验收已完成，见[接入与验收](docs/engineering/V01_INTEGRATION.md) |
| v0.2 压缩与加密 | 按需启用日志批次压缩和 AES-GCM 加密 | [LZ4、Android Keystore、帧加密与导出](docs/engineering/V02_INTEGRATION.md)已完成五个模拟器版本与双页性能验收 |
| v0.3 异常诊断 | 关联 Java Crash、主线程疑似卡死、系统退出与故障前的已验日志 | [采集与导出](docs/engineering/V03_DIAGNOSTICS.md)已完成模拟器验收 |
| v0.4 进程级 liblog Hook | 在 Android API 30 及以上显式启用，采集当前进程经 liblog 输出的日志 | 已验证默认转发、自身去重、背压和其他 Logger 接管。[接入与冲突](docs/adr/0008-process-liblog.md) |
| v0.5 实验性系统日志扩展 | 在设备支持且获得相应授权时采集系统日志 | 已在专用 AOSP API 31 验证跨 UID 采集、范围限制与运行中撤权。[宿主接入与 OEM 验收边界](docs/engineering/V05_SYSTEM_LOGS.md) |

## 最小接入

同仓模块添加 `implementation project(':pebblelog-android')`。仓库外宿主可使用 `compileSdk 35`，从本地 Maven 验收仓引入 `local.pebblelog.verification:pebblelog-android:0.5.0-local`。在需要记录日志的进程初始化一次。

```java
PebbleLog.init(context, new PebbleLog.Config.Builder().setLogcatEnabled(false).build());
int result = Log.i("Sync", "started");
```

普通 `Log` 受理或成功镜像返回正值，过滤返回零，失败返回负值。需要精确准入状态时使用 `LogAdmission`，确认此前记录已同步时在工作线程调用 `PebbleLog.flush(true, 5000)`。本地 Maven 发布命令、Native 接入和导出示例见[接入指南](docs/engineering/V01_INTEGRATION.md)。

## 当前核心架构

Android 管理层使用 Kotlin 实现。Java 和 Kotlin 应用共用 `dev.pebblelog.Log`，Java 用户可以沿用 `Log.d(tag, message)` 等静态调用。管理层日志经 JNI 进入 C++17 引擎，NDK 模块通过原生接口直接写入同一引擎。[语言决策](docs/adr/0001-kotlin-android-layer.md)

```mermaid
flowchart TD
    Log["Java/Kotlin 公共 Log API"] --> JNI["JNI 桥接"]
    JNI --> Queue["C++ 日志引擎的有界队列"]
    Native["C/C++ 日志接口"] --> Queue
    Queue --> Writer["单个后台写线程"]
    Writer --> Store["mmap 日志文件"]
    Store --> Export["导出与解码"]
```

每个进程由一条后台线程按队列顺序写入自己的 mmap 段，同步屏障记录已落盘的序号。进程异常退出后，恢复以最后一个完整且通过校验的日志帧为界。

日志默认保存在应用私有目录。Sample 演示客户按时间选择日志、保存到系统文件选择器指定的位置，并通过系统面板分享。可选加密取件使用开发方公钥，支持人员在桌面离线解密。宿主负责控制记录内容和诊断范围。[保存与分享](docs/engineering/V01_INTEGRATION.md) · [加密取件](docs/engineering/V02_INTEGRATION.md)

## 文档导航

| 查阅目的 | 文档 |
|---|---|
| 了解产品范围与设计依据 | [产品需求与技术设计](docs/product/PRD_Architecture_Baseline_v1.0.md) |
| 核对实际架构和技术决策 | [当前实际架构](docs/architecture/current.md) · [架构决策记录（ADR）](docs/adr/README.md) |
| 选择开发任务与验证方式 | [开发实施计划](docs/implementation/plan.md) · [测试策略](docs/testing/strategy.md) |
| 了解协作流程与规则生成 | [AI Coding Harness 设计](docs/engineering/AI_HARNESS.md) · [Ruler 工具链说明](docs/engineering/RULER_TOOLCHAIN.md) |

## 开发与贡献

项目使用 Codex 辅助开发，由 Ruler 分发规则，Skills 定义实施、验证、文档同步和提交准备的步骤。每次选取一个可独立验证的小任务，先约定验收条件，再运行相应的自动化检查、记录结果并同步受影响的文档。每个任务单独准备 Git 提交候选，由负责人审核批准。[项目协作规则](AGENTS.md)

## 许可证

项目许可证尚未确定。
