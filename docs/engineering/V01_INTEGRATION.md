# v0.1 接入与验收

## 初始化与写入

同一工程使用 `implementation project(':pebblelog-android')`。仓库外宿主从本地 Maven 引入 Release，Gradle 会解析 Kotlin 标准库和 consumer R8 规则。先在 SDK 根目录运行：

```powershell
.\gradlew.bat :pebblelog-android:publishReleasePublicationToVerificationRepository :pebblelog-system:publishReleasePublicationToVerificationRepository
```

宿主在 `settings.gradle` 的 `dependencyResolutionManagement.repositories` 增加 `maven { url = uri("<SDK 根目录>/build/verification-maven") }`，并保留 `mavenCentral()`。应用添加 `implementation("local.pebblelog.verification:pebblelog-android:0.5.0-local")`。需要实验性系统模块的宿主可改引同版本 `pebblelog-system`，它会传递核心依赖。直接分发裸核心 AAR 时，宿主添加 `implementation(files("libs/pebblelog-android.aar"))` 和 `implementation("org.jetbrains.kotlin:kotlin-stdlib:1.9.25")`。两套 `compileSdk 35` Java/R8 宿主均在关闭自动 Kotlin 依赖后完成安装、写入和回读。

当前独立宿主实测使用 `compileSdk 35`、R8 和两套工具链：Gradle 8.7 / AGP 8.6.1 / JDK 17（混合宿主 Kotlin 1.9.25），以及 Gradle 9.6 / AGP 9.4.1 / JDK 23。两套均构建并运行了 Java 宿主和 Kotlin/Java/C++ 混合宿主。可通过 `PebbleLog.getVersion()` 记录版本，按 GNU Build ID 匹配同坐标分类器 `native-symbols` 的 ZIP。三 ABI 的 JNI、Prefab 与该 ZIP 已逐一核对。LZ4 许可随 AAR 进入 APK 的 `assets/pebblelog/notices/LZ4.txt`。坐标仅用于本地验收。

每个需要记录日志的应用进程分别初始化。

```java
PebbleLog.Config config = new PebbleLog.Config.Builder()
    .setMinLevel(Log.INFO).setLogcatEnabled(false).build();
PebbleLog.InitResult state = PebbleLog.init(context, config);
```

首次打开私有存储在后台进行。`init` 返回 `ENGINE_NOT_READY` 后可立即调用 `Log.i("Sync", "started")`。记录进入同一条有界 FIFO，队满会立即返回负值。查询 `getInitializationResult()` 可获知实际落盘条件，工作线程的 `flush(true)` 可确认已同步范围。Kotlin 支持 `Log.dLazy("Sync") { buildMessage() }`，过滤后才构造消息。同配置重复初始化可复用结果，配置冲突返回 `CONFIG_CONFLICT`。默认 INFO，debuggable 宿主默认 DEBUG；精确 Tag 规则优先于最长前缀。

普通 `Log` 在实际入队或镜像成功时返回正值，过滤返回 0，失败返回负值。原来用 `Log.i(...) > 0` 的业务判断可以保留。要区分入队和仅 Logcat，请用 `LogAdmission.i(tag, message)` 并与 `LogResult` 比较，入队后的持久性由同步屏障确认。Java 的 `Log.d(tag, null)` 会返回参数错误。`wtf` 记录 ASSERT。

| 高级 JVM 和 C 接收码 | 宿主含义 |
|---|---|
| 0 / ACCEPTED | Writer 队列已接管输入并分配序号 |
| 1 / FILTERED | 级别或 Tag 未通过 |
| 2 / LOGCAT_ONLY | 仅系统 Logcat 收到了消息 |
| −1 / NOT_READY，−2 / QUEUE_FULL | 尚未就绪，或队列已满。通过统计核对分优先级丢弃 |
| −3 / INVALID_ARGUMENT，−4 / CLOSED，−5 / UNAVAILABLE | 参数无效、引擎正在关闭或已关闭、输出不可用 |

启用 Prefab 的 Native 宿主包含 `<pebblelog/log.h>`，通过 `find_package(pebblelog-android REQUIRED CONFIG)` 导入并链接 `pebblelog-android::pebblelog`。进程内 JVM 初始化完成后可调用 `PB_LOGI("Sync", "completed")`。带长 C 接口保留内嵌 NUL；返回后可复用输入缓冲。[交付方式和 ABI](../adr/0005-native-delivery.md)

## 持久性与回捞

段文件位于应用的 `noBackupFilesDir/pebblelog/p-*`。默认每段 8 MiB，每进程保留七天、总配额 64 MiB。同步 Flush 必须在工作线程执行，`COMPLETED` 表示屏障及此前需要的轮转段已经同步。超时只结束等待。统计中的 `lastAccepted`、`lastCommitted`、`lastSynced` 可用于排查积压。关闭会封存当前段，异常退出后下次初始化按完整帧恢复。

```kotlin
val accepted = PebbleLog.exportLogs(context, ExportConfig(process = context.packageName)) { result ->
    // Handle the private file and segment coverage on this worker thread.
    onExportReady(result.file, result.segments)
}
```

`accepted == false` 表示请求未受理。导出支持时间闭区间、进程、文件 ID，以及 JSONL 或文本。其他进程的活跃段列为范围未知，损坏段提供最后已验偏移。宿主决定何时分享、删除导出文件。v0.1 段、可选 Logcat 和可读导出都可能保留输入原文，宿主应先剔除凭据与个人信息。[桌面解码与诊断](../../tools/pebblelog-cli/README.md)

在工作线程调用 `PebbleLog.getStorageUsage(context)` 可查总量、五类占用和最近空间状态。可用 `PebbleLog.setStorageBudget(context, StorageBudget())` 设置或恢复跨进程默认值。一个进程的单段 8 MiB、日志留存 64 MiB 仍由 `Config.Builder` 调整。用户正在导出或未知原件占满预算时，查看 `TOTAL_LIMIT`、`DAMAGED_LIMIT`、`EXPORT_LIMIT` 等原因，释放空间后重试。

## 现场保存与分享

Sample 中选择最近 1 小时、24 小时或 7 天，按需加入故障诊断及原始 Trace，点击“选择位置并保存”。系统文件选择器返回文件后，点击“分享已保存的文件”选择接收应用。ZIP 可直接在桌面打开；`logs.jsonl` 是记录，`diagnostics.jsonl` 保存选中的事件，`coverage.json` 给出请求及实际时间、进程、段、记录数和遗漏原因。

第三方 UI 在工作线程调用 `SupportBundle.write(context, request, outputStream)`。流由宿主关闭，可以直接使用系统文件提供方的目标流。返回 `PARTIAL` 时仍交付已验证数据和覆盖清单，目标写入异常时提示用户重试。默认只包含日志。核心 AAR 无界面与存储权限要求。

## 验收范围

| 结果 | 项目 |
|---|---|
| PASS | Debug/Release AAR、R8 JVM/C/C++ 混合宿主、入队与过滤、轮转/保留、强杀恢复、故障注入、后台导出、桌面解码、4 KB/16 KB 双向读档 |
| PASS | API 23/29/30/31/34/35 模拟器，以及 ARMv7、ARM64 的系统转译；单/多线程、持续写入与同条件性能对照 |
| BLOCKED | 实体 ARM64、OEM 客户硬件和现场性能。此次设备范围为电脑模拟器 |
| SKIPPED | 主线合并、标签、对外发布，交由负责人终审 |

版本验收的提交、实测数据、决策与问题在执行台账中。发布坐标和项目对外许可证待负责人确认。[设备矩阵](../testing/strategy.md) · [执行台账](../../artifacts/v0.5/execution.md)
