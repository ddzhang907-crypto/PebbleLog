# v0.3 异常诊断接入

各采集器均由宿主显式启用。以下配置保存未捕获 JVM 异常、阈值为五秒的主线程心跳，以及系统可提供的本包历史退出和 Trace。加密配置同时适用于诊断文件。

```kotlin
val config = PebbleLog.Config.Builder()
    .setEncryptionEnabled(true)
    .setCrashCaptureEnabled(true)
    .setWatchdogTimeoutMillis(5000)
    .setExitHistoryEnabled(true)
    .setExitTraceEnabled(true)
    .build()
PebbleLog.init(applicationContext, config)
```

通过 `Diagnostics.getCrashStatus()`、`getWatchdogStatus()`、`getExitHistoryStatus()` 查看实际状态。Crash 处理器交给独立应急线程，最多等待 250 ms 后链式调用原 Handler。工作线程没有运行机会时可能缺失记录。Watchdog 对同一卡顿只产生一条 `SUSPECTED_ANR` 和一条恢复事件。Android 11 起可取得系统记录的原因，Android 12 起系统可能为 Native Crash 提供 protobuf。测试应用在 API 30/34/35 真实触发了系统确认的 ANR，三个系统的 Trace 均按原字节读回。

## 导出及上下文

```kotlin
val request = DiagnosticExportConfig(
    process = processName,
    maxEvents = 16,
    precedingMillis = 60000,
    maxContextRecords = 16
)
Diagnostics.export(applicationContext, request) { result ->
    // Inspect status, issues and omittedEvents before reading the private JSONL.
}
```

每行包含一个事件。上下文按进程、PID 和时间范围从已验证日志中选取，并按墙钟时间、接收序号排序。超过数量上限的较早记录计入 `contextOmitted`，正文最多 1024 个 UTF-16 单元，截断时带 `contextTruncated`。其他进程未封存的文件在 `contextGaps` 中报告。该进程重启并完成恢复后可以再次导出。将 `maxContextRecords` 设为零可只读诊断。按上限省略的事件数和不可读原件分别在结果中报告。

退出元信息与 Trace 共享 `eventId`。同次导出的相邻事件如进程、PID、会话起点和事件时间均相同，会复用上一项已核验的上下文。在独立 Release 宿主的 1,024 条加密日志和四对退出事件上，三次导出的中位数在 API 34 从 2,562 ms 降至 1,254 ms，API 35 从 3,552 ms 降至 2,015 ms。每个事件的记录、顺序、窗口与省略数量均逐项验证。默认只导出 Trace 状态和字节数，宿主显式设置 `includeTraceData = true` 后，`dataBase64` 提供最多 1 MiB 的原始字节。可读导出保存在应用私有缓存，宿主决定何时分享或删除。系统 Trace 和异常文本可能包含敏感业务内容。系统原件可用性、权限和现场设备表现以实际结果为准。[设计和格式](../adr/0007-process-diagnostics.md)
