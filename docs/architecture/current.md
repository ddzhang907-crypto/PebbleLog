# PebbleLog 当前架构

Java 和 Kotlin 共用 `PebbleLog.init` 和 `Log.d`。正式构建通过 JNI、进程内队列和专属 Writer 将 v1 帧写入应用私有 mmap 文件。关闭封存的段可由共享 Parser 重新打开。[落盘调用链](#单进程持久化)

## 模块与构建产物

| 模块 | 职责 | 入口 |
|---|---|---|
| `pebblelog-android` | AGP 编译 Kotlin，调用 CMake/NDK 生成各个 ABI 的 `libpebblelog.so`，把 JVM 类、Native 库及 JNI consumer rules 一起交付到 AAR | [Library 配置](../../pebblelog-android/build.gradle) · [CMake 目标](../../pebblelog-android/src/main/cpp/CMakeLists.txt) |
| `pebblelog-support` / `support-cli` | 客户端流式公钥加密，只在桌面认证并解密 PBSE 支持包 | [密钥与封装](../adr/0010-recipient-support-export.md) |
| `pebblelog-system` | 独立可选 AAR，检查当前安装包的系统日志权限与平台版本 | [权限边界](../adr/0009-scoped-system-logs.md) |
| `pebblelog-sample` | Kotlin Activity 和 Java 调用方分别验证产品入口与工程 Smoke，以 `PebbleLogIngress` 和 `PebbleLogSmoke` 输出合成测试结果。Release 启用 R8，使用本机调试签名供设备验收 | [Sample 配置](../../pebblelog-sample/build.gradle) · [Activity](../../pebblelog-sample/src/main/kotlin/dev/pebblelog/sample/MainActivity.kt) |

```mermaid
flowchart LR
    Host["Sample · Kotlin 和 Java"] --> API["PebbleLog.init / Log.d"]
    API -->|"NativeBridge / JNI"| Native["libpebblelog.so"]
    Client["宿主 C / C++"] -->|"Prefab 或显式链接"| CAPI["pb_log_write / pb_log_write_bytes"]
    CAPI --> Filter
    Native --> Encode["标准 UTF-8"]
    Encode -->|"正式构建"| Filter["级别和 Tag 过滤"]
    Filter --> Queue["有界 FIFO"]
    Filter -->|"配置允许"| Logcat["系统 Logcat"]
    ProcessLog["当前进程 Java / NDK liblog"] --> Hook["可选进程 Logger · API 30+"]
    Hook -->|"默认转发"| Logcat
    Hook -->|"通过规则 · 来源 3 · 尝试入队"| Queue
    Authorized["可选系统扩展 · 同意及平台授权"] -->|"限制 UID、PID、缓冲区、标签"| Verify["活来源挑战与事件白名单"]
    Verify -->|"来源 6 · 仅归一事件"| Queue
    Queue --> Writer["Writer · v1 帧"]
    Writer -->|"默认 v1"| Store["私有 mmap 段"]
    Writer -->|"启用编解码"| Codec["v2 · 可选 LZ4 / AES-GCM"] --> Store
    Codec -->|"加密帧"| JCA["平台 Cipher 与 Android Keystore"]
    Crash["可选 JVM Crash Handler"] --> Emergency["独立应急线程"] --> Journal["私有诊断文件"]
    Crash --> Previous["宿主原 Handler"]
    Watchdog["可选主线程心跳"] --> Journal
    Exits["可选 · API 30+ 本包退出历史"] --> Journal
    Journal --> DiagExport["诊断 JSONL 与已验日志上下文"]
    Store -->|"本进程固定前缀 / 其他进程封存段"| Parser["共享 C++ Parser"]
    Parser --> Export["私有缓存 · 文本或 JSONL"]
    Parser --> Bundle["支持 ZIP · 日志、可选诊断、范围与遗漏"]
    Journal --> Bundle
    Bundle -->|"可选 · 受信公钥"| Sealed["Tink HPKE 与 Streaming AEAD · PBSE"]
    Sealed --> Offline["桌面私钥认证后生成 ZIP"]
    Bundle --> Destination["宿主指定的输出流"]
    Parser --> Desktop["桌面 CLI · 文本、JSONL 或校验"]
    Encode -->|"contract 构建"| Capture["有界测试队列"]
    Host --> Smoke["NativeSmoke"]
    Smoke -->|"同一共享库"| Probe["ABI、系统页大小、整数运算"]
```

同一个 `JNI_OnLoad` 注册产品的配置、打开、写入、Flush、关闭及只读遍历方法和 `NativeSmoke` 的三个静态方法。Smoke 可以独立加载共享库，读取编译时 ABI 和 `sysconf(_SC_PAGESIZE)`，并做 64 位整数减法。两个桥接类的 R8 保留规则均随 AAR 分发。[产品注册表](../../pebblelog-android/src/main/cpp/native_bridge.cpp) · [Smoke 实现](../../pebblelog-android/src/main/cpp/native_smoke.cpp) · [Consumer rules](../../pebblelog-android/consumer-rules.pro)

Smoke 仅依赖 JNI 和系统 C 接口，CMake 使用 `ANDROID_STL=none` 且关闭 C++ 异常与 RTTI。`c++_shared` 会把共享运行库及其 ABI 兼容责任带入宿主，r29 随附的 32 位 ARM 版本也未达到项目对齐要求。`c++_static` 会把所用运行库代码链接进每个使用它的共享库，多个库间传递 STL 对象、异常或内存所有权需要额外约束。本切片无需两者。V01-02 的独立测试工程通过真实 AAR 对比三种运行库及两种导入方式。正式 AAR 沿用无 STL，并通过 Prefab 包 `pebblelog-android` 的 `pebblelog` 模块交付 `<pebblelog/log.h>`。C、C++ 写入和 JVM 使用同一筛选、队列和 Writer，Native 来源在文件中记为 2。[混合宿主实测与裁决](../adr/0005-native-delivery.md)[构建基线与运行库约束](../adr/0002-android-build-baseline-and-page-size.md)

本地 Maven 验收仓交付核心及可选系统 AAR、POM 和 Gradle 模块元数据。生产工程使用固定的 AGP 9.4.1 和 JDK 23，AAR 声明最低编译 SDK 35，Kotlin 公共元数据面向 1.9。三 ABI 的 JNI 和 Prefab 库均已剥离调试段，完整映像随同版本 `native-symbols` ZIP 交付。[独立宿主接入](../engineering/V01_INTEGRATION.md)

## V01-01 产品入口

`PebbleLog.init` 使用 Application Context 校验调用环境，将默认配置交给 Native，同一进程重复或并发初始化可复用结果。正式构建首次返回 `ENGINE_NOT_READY`，后台打开私有存储后可用 `getInitializationResult()` 查询 `READY` 或 `STORAGE_FAILED`。加载或链接失败返回 `NATIVE_LOAD_FAILED`。初始化前高级入口返回 `NOT_READY`，存储模式初始化返回后，入队成功返回 `ACCEPTED`。[初始化](../../pebblelog-android/src/main/kotlin/dev/pebblelog/PebbleLog.kt) · [日志入口和状态码](../../pebblelog-android/src/main/kotlin/dev/pebblelog/Log.kt)

只有 `contract` 构建把同一写入路径连接到内存测试队列。JNI 按长度转换 Tag 和正文，保留内嵌 NUL，用 U+FFFD 替换孤立代理项并标记，正文超过 256 KiB 时按完整字符截断。队列在同一把锁内接管字节并分配序号，设备测试按序取出记录核对。Sample 默认测试普通 Debug，使用 `-PpebblelogContractTests` 选择契约测试。两种变体均可用 Wrapper 的 `tasks --all` 查询。[转换实现](../../pebblelog-android/src/main/cpp/utf8.cpp) · [契约测试](../../pebblelog-sample/src/androidTestContract/kotlin/dev/pebblelog/sample/IngressContractTest.kt)

V01-01 历史基线中，在实测页大小为 4096 的 API 34 真机上，普通 Debug 通过 3 项设备测试，`contract` 通过 9 项，冷进程并发初始化另作独立复验。R8 Release 的 Java 与 Kotlin 调用均得到 `UNAVAILABLE`。缺少共享库、混用旧注册表和缺少写入方法分别触发了可识别的链接失败。三个 ABI 的产物通过 ELF 与 APK ZIP 对齐检查。该轮 16 KB 设备运行记录为空，后续工程复验见下表。证据编号为 `V01-01-20261204-172546`。

## 有界写入队列

`WriterQueue` 接管输入的 Tag 和正文。生产者在同一把锁内复核条数和字节数配额、分配会话序号并入队。WARN 及以上可以使用预留。每个队列只有一个 pthread 消费数据并调用 Sink。控制槽贯穿排队、执行和等待者取结果的全过程。异步 Flush 返回受理结果，同步 Flush 等待指定序号之前的 Sink 同步。Writer 自身请求同步 Flush 立即返回忙。Sink 出错后停止确认后续进度。[队列实现](../../pebblelog-android/src/main/cpp/writer_queue.cpp)

```mermaid
flowchart LR
    Producers["多个生产者"] --> FIFO["单 FIFO · 数据与 Barrier(N)"]
    Flush["Flush 调用者"] --> FIFO
    FIFO --> Writer["专属 Writer 线程"]
    Writer --> Sink["write / flush 回调"]
```

4 KB 与 16 KB 模拟器已验证队列的交错、满载、错误和同步语义。并发测试使用可控制的内存 Sink。正式构建将同一队列连接到 SegmentStore。[并发测试](../../tests/native/writer_queue_test.cpp)

## v1 文件格式与解析

`FrameBatch` 将完整记录编码为小端帧，按 64 KiB 目标组批。`format::scan` 从有界输入中回读同一格式。校验覆盖帧头和载荷，只有整帧的记录、序号和提交标记均有效才调用访问器。恢复调用方可以复用游标，区分预算耗尽、预分配空尾及损坏。该组件不依赖 Android 或文件系统，Windows 与两种 Android 页大小已通过同一套逐字节样本验证。[已定稿格式](../adr/0004-v01-storage-and-recovery.md#v1-二进制布局v01-04)

## 应用进程诊断

显式启用 Java Crash 后，JVM 未捕获异常处理器将事件交给独立应急线程，限时等待后调用安装前保存的 Handler。工作线程将包含进程、时间和会话上下文的诊断保存到 noBackup 下各进程独立的 `.pdiag` 文件。加密配置同样保护诊断文件。可选 Watchdog 独立投递单个主线程心跳，按同一事件标识保存疑似卡死和恢复。主进程可选地在后台查询本包系统退出原因，按退出身份去重。显式启用 Trace 时，另外保留系统提供的有界原始字节，通过同一事件标识关联。诊断导出复用现有日志快照及 Parser，按进程、PID、会话起点和事件时间选择已验证记录。[异常处理和文件格式](../adr/0007-process-diagnostics.md)

## Android 密钥管理

`Config.Builder.setEncryptionEnabled(true)` 强制使用认证帧并关闭 SDK 的 Logcat 镜像，可与压缩组合。Native 先确定轮转后的文件头，再由 `FrameCrypto` 在后台用平台 Cipher 加密。宿主导出逐帧认证，通过后才向读者交付记录。显式请求单个封存加密原件时，对同一已打开 fd 校验头部身份、复制固定长度密文，在缓存中原子发布 `.pblog` 副本。[加密导出](../engineering/V02_INTEGRATION.md)

`internal.FrameKeys` 在应用私有目录锁内建立 Android Keystore 主密钥，每个写会话独立包裹随机 DEK。用现有主密钥打开描述符，失败时区分缺失、拒绝和提供方不可用。专用 R8 测试宿主跨进程重启检查包裹、解包和失钥行为。[密钥生命周期](../adr/0006-frame-codecs-and-keys.md)

## v2 可选压缩

`Config.Builder.setCompressionEnabled(true)` 使 Writer 生成 v2 文件。每帧含独立算法标记、原始长度与存储长度。小于 1 KiB 或试压后没有变小的载荷直接封装。SDK 恢复、导出和桌面 CLI 共享有界解压与原有记录校验。关闭压缩时继续生成 v1。会话统计分别累计实际 LZ4 调用的墙钟时间和认证加密阶段的墙钟时间。静态链接的 LZ4 来自上游 v1.11.1，许可证随源码保留。[格式决策](../adr/0006-frame-codecs-and-keys.md)

## 单进程持久化

初始化线程打开 `noBackupFilesDir/pebblelog/p-<进程名>/`。系统随机 ID、创建时刻和 PID 组成段名，创建使用独占标志和私有权限。Writer 写满窗口前按实际页大小对齐，新窗口先以 `posix_fallocate` 落实空间，再映射及复制字节。接收序号、进入映射的记录前缀、已封帧和已同步进度独立统计。`flush(true, timeoutMillis)` 等待指定前缀的帧和文件、目录同步。关闭在 Writer 线程排空、解除映射、裁去预留尾并封存为 `.pblog`，下一次初始化创建新会话。宿主主线程只发起异步 Flush，关闭使用零等待。[引擎生命周期](../../pebblelog-android/src/main/cpp/engine.cpp) · [映射与封存](../../pebblelog-android/src/main/cpp/segment_store.cpp)

4 KB、16 KB 模拟器均已回读 Java、Kotlin 及跨窗口大记录，核对双时钟、PID/TID、级别、来源、标志和 UTF-8 正文。Native 故障用例在扩窗时注入 ENOSPC，原件保留此前已同步帧，资源关闭后文件描述符计数回到基线。旧活跃段恢复见下节，跨段轮转见下节。[主机调用验收](../../pebblelog-sample/src/androidTestDebug/kotlin/dev/pebblelog/sample/ProductionIngressTest.kt) · [Native 故障用例](../../tests/native/segment_store_test.cpp)

## 退出恢复与同步进度

后台线程在新会话就绪后扫描同一进程目录。只有能取得独占写锁，且文件名、进程名、随机 ID 与有效头相符的 `.active` 段可恢复。扫描按帧或 64 KiB 零尾分步进行，每 5 毫秒检查让出 CPU 的时机。完整段裁去已验证的空尾后封存。坏尾以 `.partial.pblog` 保存原字节，Parser 可返回有效前缀及确切停止原因。各版本都在进程目录的 `.pebblelog.lock` 普通文件上协调目录条目，API 23 的普通应用可取得该锁。封存时在这把锁内核对文件身份与目标名称，以 `renameat` 改名并同步目录。[恢复实现](../../pebblelog-android/src/main/cpp/recovery.cpp)

Writer 默认每秒异步封帧。同步 Flush 和最终关闭分别以实际系统同步结果推进水位。关闭超时会保留句柄，在后台完成剩余工作。`getStatistics()` 可查询四个序号水位、队列条数/字节历史峰值、分级满载、恢复及关闭状态。峰值在成功入队的临界区更新，出队后仍保留至会话结束。两种页大小均已验证同步后强杀、帧内强杀、目标文件冲突、未知文件和占用写锁的段。[强杀测试](../../tests/native/recovery_test.cpp)

## 桌面解码

`tools/pebblelog-cli` 用 CMake 编译同一 `format.cpp`，按文件的只读映射解析。UTF-8 记录写入标准输出，诊断、已验证偏移和条数写入标准错误。Windows 使用宽字符路径。正常、大帧、截断、未知版本和错误校验的五个样本在 Windows CLI、Android 宿主导出和重启恢复三条入口联验。[构建和用法](../../tools/pebblelog-cli/README.md)

## 只读导出

调用 `PebbleLog.exportLogs(context, ExportConfig(...), callback)` 后，工作线程筛选墙钟时间闭区间、完整进程名及 32 位十六进制文件 ID。每个进程同时受理一次导出。回调返回请求、完成状态、文件路径和逐段覆盖；返回值为 false 表示请求未受理。JSONL 保留时间、进线程、来源、序号、Tag 和正文，TEXT 以单行展示一条记录。

普通及诊断导出在同步前取得应用私有目录的跨进程共享留存锁，覆盖清点和读取。留存清理只尝试独占锁，遇到导出会推迟，不阻塞轮转。目录清单在段名共享锁内取得，本进程另在存储锁内复制当前 fd、固定已写字节边界。解析和输出在段名锁和存储锁外执行。对其他进程按枚举时可见的封存文件逐段取固定范围；活跃段仅报告身份和未知范围。坏尾返回已验前缀、观察到的文件大小和实际原因，枚举后消失的文件记为 `vanished`。时间筛选以各条记录的墙钟值为准，各进程独立取样。输出先写私有临时文件，成功后在 `cacheDir/pebblelog-exports/` 原子改名。宿主可立即删除产物，下次打开存储或开始导出时清理已超过 24 小时的 SDK 导出缓存。[导出实现](../../pebblelog-android/src/main/kotlin/dev/pebblelog/Export.kt)

## 整应用磁盘预算

跨进程预算锁串行化空间核对和实际文件扩展。默认总量 128 MiB，诊断、导出、损坏段分别受 16、32、8 MiB 分类上限约束。缓存最多 128 个产物和待发布文件。预算统计 SDK 目录内的逻辑字节及 mmap 预留窗口。损坏且身份不能核对的段保留并计费，宿主文件不作为回收候选。工作线程可用 `PebbleLog.setStorageBudget` 原子更新全应用策略，用 `getStorageUsage` 查询占用和本进程的空间状态。没有安全回收空间时拒绝扩展，导出失败清理临时文件。存储故障后宿主可在释放空间后关闭并重新初始化。

## 初始化期间的准入

存储模式的 `init` 在返回前建立现有有界 FIFO。数据与屏障使用相同的会话序号，后台准备文件和密钥期间 Writer 等待。成功打开后按接收顺序写出。打开失败会结束待写队列，并保留已接收、已同步水位和 `writerFailed` 供宿主核对。只有实际打开存储才报告 `READY`。

## 轮转与保留

Writer 在整帧将超出段大小前轮转。新段头记录实际首条接收序号和帧号。封存旧段保留独占写锁、fd 和末序号，显式同步 Flush 须同步全部待处理旧段、当前映射与 fd，并确认目录同步。积累 8 个旧 fd 或旧段占用达到存储配额时，Writer 会提前同步旧段并释放句柄。任一旧段同步失败，已确认水位停在上次成功位置。

`Config.Builder` 可设置 `setMaxFileSize`、`setMaxStorageSize`、`setRetentionDays`，默认分别为 8 MiB、64 MiB、7 天。清理分批考虑最旧 128 个候选，使用进程目录、文件头、名字、inode 和独占锁核对所有权。活跃段、带锁旧段、部分段及无法核对身份的文件保留。受保护字节暂时超过配额时，后续同步会再尝试。两个实际进程在独立目录中轮转，双页模拟器验证了旧段 I/O 故障、按额与按期清理，以及同 PID 新会话的文件身份。[清理实现](../../pebblelog-android/src/main/cpp/retention.cpp) · [轮转故障用例](../../tests/native/rotation_test.cpp)

## JVM 门面、过滤与 Logcat

`Log` 提供 VERBOSE 至 ASSERT 的静态方法、Throwable 重载、`println`、`isLoggable`、`getStackTraceString` 与具名惰性入口 `dLazy`。普通门面将已入队或实际镜像成功映射为正值，过滤为零，失败为负值。`LogAdmission` 暴露与 C 相同的逐次准入状态。默认最低级别对可调试宿主为 DEBUG，其他宿主为 INFO。不可变 Config 支持最多 64 个规则，每个规则名最多 128 个 UTF-8 字节。精确匹配优先，其次取最长前缀，最后取全局阈值；阈值 8 可关闭某一规则。JVM 在构造堆栈或调用 Supplier 前先筛选，Native 入队前再核对同一配置。队列条数、字节数和异步封帧周期可配置。已打开会话拒绝冲突配置。

Logcat 镜像默认开启，可通过 `setLogcatEnabled(false)` 关闭。不开存储时会报告 `LOGCAT_ONLY` 或 `DISABLED`；存储或桥接故障时可走平台回退。正常入队后，平台输出失败只增加故障计数。镜像按 UTF-8 边界分块、显示内嵌 NUL，原始私有记录保持精确字节。Native 使用系统提供的 NDK `liblog`，AAR 无需携带额外共享库。Tag、正文和堆栈均须由宿主在调用前处理敏感内容。Java 可直接传递 `Log.d(tag, null)`，该调用返回参数错误。[门面与常量](../../pebblelog-android/src/main/kotlin/dev/pebblelog/Log.kt) · [原生输出策略](../../pebblelog-android/src/main/cpp/policy.cpp)

API 30+ 可显式安装进程级 Logger。平台接收原始条目，私有副本遵循级别和标签规则及队列限制。宿主须协调当前进程的槽位和其他 Logger。[接入与边界](../adr/0008-process-liblog.md)

## H2-02 实测覆盖

| 对象 | 结果 | 实际证据 |
|---|---|---|
| Debug / Release AAR 和 Sample APK | PASS | 四份产物均包含 `arm64-v8a`、`armeabi-v7a`、`x86_64` 的 `libpebblelog.so`。全部 12 个库条目的 `PT_LOAD` 对齐值均为 `0x4000`，动态依赖为系统 `libc.so`、`libm.so`、`libdl.so` |
| APK ZIP 对齐 | PASS | Debug、Release 中的三个库均未压缩，ZIP 数据起点均为 16 KB 的倍数。两个最终 APK 均通过 Build Tools 36.0.0 的 `zipalign -c -P 16 -v 4` |
| 4 KB 真机 | PASS | Android 14 / API 34 的 32 位 ARM 设备上，`getconf PAGE_SIZE` 与 JNI 均返回 4096。Debug 和 R8 Release 均成功注册、加载并返回预期结果，两条 Debug Instrumentation 断言用例通过 |
| 4 KB / 16 KB 模拟器 | PASS | 同一套 Debug、R8 Release APK 在 API 34 和 API 35 的 x86_64 AVD 上成功加载。`getconf PAGE_SIZE` 和 JNI 分别得到 4096、16384，两端 Kotlin 运算均返回 −5，Java 运算均返回 2147483648。两端各通过三条 Debug 仪器用例。补验证据编号 `H2-pages`。 |
| mmap 双页运行测试 | PASS（模拟器） | V01-05 已在两种页大小上验证写入、同步、封存重开、跨窗口和扩展失败。V01-06、V01-09 已验证强杀恢复与轮转，V01-12 在 4 KB、16 KB AVD 上各新写两个轮转段并双向交换，接收端四条记录的完整字节和元数据均吻合。 |

本次运行编号为 `H2-02-20261204-145511`。复验步骤见[测试策略](../testing/strategy.md)。
