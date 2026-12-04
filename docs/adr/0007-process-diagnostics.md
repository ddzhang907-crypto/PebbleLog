# ADR-0007 · 应用进程异常诊断

## V03-01 紧急异常记录

宿主显式调用 `setCrashCaptureEnabled(true)`。后台建立私有目录及独立应急线程后安装 JVM 默认异常处理器，并保存此前的 Handler。异常线程递交时间、线程和 Throwable，最多等待 250 ms。工作线程截取最多 32 Ki 个字符的堆栈（包含原因和 suppressed 异常）、4 Ki 个字符的消息、线程名、进程、PID、SDK 标识与会话起点。对常见凭据字段做遮盖。宿主 Handler 始终接收异常，关闭时仅在 SDK 仍持有默认位置时恢复原处理器。可通过 `Diagnostics.getCrashStatus()` 查询状态。

异常线程依靠独立写入路径，普通队列饱和或阻塞时仍可工作。设备低内存、工作线程不可调度或进程被系统立即终止，都可能使本次记录缺失。宿主原 Handler 和 Android 自己的终止、报告行为仍由各自控制。

## 文件与密钥

文件位于应用 noBackup 的 `pebblelog-diagnostics/p-<进程>/`。每条使用独立临时文件，写入、同步后改名为 `.pdiag`。进程目录保留最近七天、最多 32 条和 8 MiB。PBD1 封装含版本标记、模式、UTF-8 JSON 或密文和 CRC32。启用存储加密时，为诊断会话单独创建包裹 DEK。Nonce 使用密钥标识前四字节与八字节大端单调计数，AES-GCM 认证完整头和最终文件名。读取时先限制大小和检查 CRC，再解包和认证。密钥准备失败时报告不可用。

引入独立文件使堆栈采集和普通 Writer 的终止顺序解耦。单纯在默认 Handler 里调用普通日志门面可能遇到满队列或 Writer 锁，不能满足紧急记录要求。开关关闭后可继续读取历史记录。

## V03-02 主线程心跳

`setWatchdogTimeoutMillis(0)` 关闭监测，也是默认值。启用时阈值接受 500–60000 ms，建议按设备和业务交互选择。后台 Watchdog 每次仅向主 Looper 投递一个待回执心跳。超时后保存主线程堆栈和 `SUSPECTED_ANR`，同一心跳恢复后生成共享 `episode` 标识的 `MAIN_RESPONSIVE`。记录经同一私有诊断日志和加密策略写入，关闭时移除待执行心跳。

耗时使用设备 uptime。检测到调试器已连接或挂起等待时抑制该次事件。后台调度延迟、设备严重负载和宿主主动暂停都可能产生相似表现，系统确认的 ANR 需要平台退出记录等证据。

## V03-03 进程退出历史

`setExitHistoryEnabled(true)` 在 Android 11 及以上使用独立后台任务查询本包最多 16 条七天内的系统历史。主进程负责本包各进程的退出事件，次进程报告 `SECONDARY_PROCESS`。低版本报告 `UNSUPPORTED`，查询状态通过 `Diagnostics.getExitHistoryStatus()` 获取。按包 UID 核对每项，保存实际进程、PID、退出时间、系统原因码、状态、重要性和有界说明。

退出事件按 UID、PID、时间、原因和进程名派生稳定标识，多次启动共用同一诊断原件。系统确认的 ANR 和 Native Crash 保留各自的 reason，Watchdog 事件独立。历史数量及保存时长受系统控制。[ApplicationExitInfo](https://developer.android.com/reference/android/app/ApplicationExitInfo)

## V03-04 平台 Trace

同时开启 `setExitHistoryEnabled(true)` 和 `setExitTraceEnabled(true)` 后，可读取系统为本包保留的 ANR Trace（API 30+）和 Native tombstone（API 31+）。通过 `getTraceInputStream()` 分块读取最多 1 MiB，在关联的 `EXIT_TRACE` 事件中用 Base64 保留原字节。诊断加密同样适用。可用、截断、空、未提供、读取错误、拒绝访问、平台不支持使用不同状态。

`eventId` 与原 `PROCESS_EXIT` 记录相同。成功数据有稳定文件标识，重复查询不会改写原件。系统暂未保留的观察单独记录，后续查询能补充新出现的数据。系统环形缓冲区可能覆盖旧 Trace。Native Trace 为平台 protobuf，测试使用本包真实退出记录逐字节比对。[平台 Trace 接口](https://developer.android.com/reference/android/app/ApplicationExitInfo#getTraceInputStream())

## V03-05 事件与日志关联

诊断导出显式生成私有缓存 JSONL。先筛选诊断事件，再由原有共享 Parser 为每项读取指定进程、PID 和时间窗口内的已验记录。保留最新的有限条数，单条正文截断时标记。损坏原件、丢失密钥、不可见的活跃范围和因配置上限省略的事件分别报告。仅在开启 `includeTraceData` 时附上 Trace 原始字节。[宿主接入](../engineering/V03_DIAGNOSTICS.md)
