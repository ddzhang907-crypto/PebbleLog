# PebbleLog 当前架构

Java 和 Kotlin 宿主现在可以调用 `PebbleLog.init` 和 `Log.d` 进入 C++17。普通构建能报告桥接和接收状态。内部单 FIFO 与 Writer 已通过模拟器测试。JVM 写入接入文件存储的进度见[实施计划](../implementation/plan.md)。

## 模块与构建产物

| 模块 | 职责 | 入口 |
|---|---|---|
| `pebblelog-android` | AGP 编译 Kotlin，调用 CMake/NDK 生成各个 ABI 的 `libpebblelog.so`，把 JVM 类、Native 库及 JNI consumer rules 一起交付到 AAR | [Library 配置](../../pebblelog-android/build.gradle) · [CMake 目标](../../pebblelog-android/src/main/cpp/CMakeLists.txt) |
| `pebblelog-sample` | Kotlin Activity 和 Java 调用方分别验证产品入口与工程 Smoke，以 `PebbleLogIngress` 和 `PebbleLogSmoke` 输出合成测试结果。Release 启用 R8，使用本机调试签名供设备验收 | [Sample 配置](../../pebblelog-sample/build.gradle) · [Activity](../../pebblelog-sample/src/main/kotlin/dev/pebblelog/sample/MainActivity.kt) |

```mermaid
flowchart LR
    Host["Sample · Kotlin 和 Java"] --> API["PebbleLog.init / Log.d"]
    API -->|"NativeBridge / JNI"| Native["libpebblelog.so"]
    Native -->|"普通构建的有效写入"| Unavailable["UNAVAILABLE"]
    Native -->|"contract 构建的有效写入"| Encode["标准 UTF-8"]
    Encode --> Capture["有界测试队列"]
    Host --> Smoke["NativeSmoke"]
    Smoke -->|"同一共享库"| Probe["ABI、系统页大小、整数运算"]
```

同一个 `JNI_OnLoad` 注册产品的两个静态方法和 `NativeSmoke` 的三个静态方法。Smoke 可以独立加载共享库，读取编译时 ABI 和 `sysconf(_SC_PAGESIZE)`，并做 64 位整数减法。两个桥接类的 R8 保留规则均随 AAR 分发。[产品注册表](../../pebblelog-android/src/main/cpp/native_bridge.cpp) · [Smoke 实现](../../pebblelog-android/src/main/cpp/native_smoke.cpp) · [Consumer rules](../../pebblelog-android/consumer-rules.pro)

Smoke 仅依赖 JNI 和系统 C 接口，CMake 使用 `ANDROID_STL=none` 且关闭 C++ 异常与 RTTI。`c++_shared` 会把共享运行库及其 ABI 兼容责任带入宿主，r29 随附的 32 位 ARM 版本也未达到项目对齐要求。`c++_static` 会把所用运行库代码链接进每个使用它的共享库，多个库间传递 STL 对象、异常或内存所有权需要额外约束。本切片无需两者。V01-02 的独立测试工程通过真实 AAR 对比三种运行库及两种导入方式。推荐产品引擎沿用无 STL；公开 C 入口交付时采用 Prefab。当前正式产品仍只发布现有 JVM/JNI 接口。[混合宿主实测与裁决](../adr/0005-native-delivery.md)[构建基线与运行库约束](../adr/0002-android-build-baseline-and-page-size.md)

## V01-01 产品入口

`PebbleLog.init` 使用 Application Context 校验调用环境，将默认配置交给 Native，同一进程重复或并发初始化可复用结果。当前初始化返回 `ENGINE_NOT_READY`。加载或链接失败返回 `NATIVE_LOAD_FAILED`。普通构建中，有效的 `Log.d` 在初始化前返回 `NOT_READY`，桥接配置完成后返回 `UNAVAILABLE`。[初始化](../../pebblelog-android/src/main/kotlin/dev/pebblelog/PebbleLog.kt) · [日志入口和状态码](../../pebblelog-android/src/main/kotlin/dev/pebblelog/Log.kt)

只有 `contract` 构建把同一写入路径连接到内存测试队列。JNI 按长度转换 Tag 和正文，保留内嵌 NUL，用 U+FFFD 替换孤立代理项并标记，正文超过 256 KiB 时按完整字符截断。队列在同一把锁内接管字节并分配序号，设备测试按序取出记录核对。Sample 默认测试普通 Debug，使用 `-PpebblelogContractTests` 选择契约测试。两种变体均可用 Wrapper 的 `tasks --all` 查询。[转换实现](../../pebblelog-android/src/main/cpp/utf8.cpp) · [契约测试](../../pebblelog-sample/src/androidTestContract/kotlin/dev/pebblelog/sample/IngressContractTest.kt)

在实测页大小为 4096 的 API 34 真机上，普通 Debug 通过 3 项设备测试，`contract` 通过 9 项，冷进程并发初始化另作独立复验。R8 Release 的 Java 与 Kotlin 调用均得到 `UNAVAILABLE`。缺少共享库、混用旧注册表和缺少写入方法分别触发了可识别的链接失败。三个 ABI 的产物通过 ELF 与 APK ZIP 对齐检查。该轮 16 KB 设备运行记录为空，后续工程复验见下表。证据编号为 `V01-01-20261204-172546`。

## 有界写入队列

`WriterQueue` 接管输入的 Tag 和正文。生产者在同一把锁内复核条数和字节数配额、分配会话序号并入队。WARN 及以上可以使用预留。每个队列只有一个 pthread 消费数据并调用 Sink。控制槽贯穿排队、执行和等待者取结果的全过程。异步 Flush 返回受理结果，同步 Flush 等待指定序号之前的 Sink 同步。Writer 自身请求同步 Flush 立即返回忙。Sink 出错后停止确认后续进度。[队列实现](../../pebblelog-android/src/main/cpp/writer_queue.cpp)

```mermaid
flowchart LR
    Producers["多个生产者"] --> FIFO["单 FIFO · 数据与 Barrier(N)"]
    Flush["Flush 调用者"] --> FIFO
    FIFO --> Writer["专属 Writer 线程"]
    Writer --> Sink["write / flush 回调"]
```

4 KB 与 16 KB 模拟器已验证队列的交错、满载、错误和同步语义。此处的 Sink 为内存验收端，文件系统持久化将在 V01-05 接入。[并发测试](../../tests/native/writer_queue_test.cpp)

## v1 文件格式与解析

`FrameBatch` 将完整记录编码为小端帧，按 64 KiB 目标组批。`format::scan` 从有界输入中回读同一格式。校验覆盖帧头和载荷，只有整帧的记录、序号和提交标记均有效才调用访问器。恢复调用方可以复用游标，区分预算耗尽、预分配空尾及损坏。该组件不依赖 Android 或文件系统，Windows 与两种 Android 页大小已通过同一套逐字节样本验证。[已定稿格式](../adr/0004-v01-storage-and-recovery.md#v1-二进制布局v01-04)

## H2-02 实测覆盖

| 对象 | 结果 | 实际证据 |
|---|---|---|
| Debug / Release AAR 和 Sample APK | PASS | 四份产物均包含 `arm64-v8a`、`armeabi-v7a`、`x86_64` 的 `libpebblelog.so`。全部 12 个库条目的 `PT_LOAD` 对齐值均为 `0x4000`，动态依赖为系统 `libc.so`、`libm.so`、`libdl.so` |
| APK ZIP 对齐 | PASS | Debug、Release 中的三个库均未压缩，ZIP 数据起点均为 16 KB 的倍数。两个最终 APK 均通过 Build Tools 36.0.0 的 `zipalign -c -P 16 -v 4` |
| 4 KB 真机 | PASS | Android 14 / API 34 的 32 位 ARM 设备上，`getconf PAGE_SIZE` 与 JNI 均返回 4096。Debug 和 R8 Release 均成功注册、加载并返回预期结果，两条 Debug Instrumentation 断言用例通过 |
| 4 KB / 16 KB 模拟器 | PASS | 同一套 Debug、R8 Release APK 在 API 34 和 API 35 的 x86_64 AVD 上成功加载。`getconf PAGE_SIZE` 和 JNI 分别得到 4096、16384，两端 Kotlin 运算均返回 −5，Java 运算均返回 2147483648。两端各通过三条 Debug 仪器用例。补验证据编号 `H2-pages`。 |
| mmap 运行测试 | SKIPPED | 待存储引擎实现后，在 4 KB 和 16 KB 设备执行写入、轮转及恢复测试 |

本次运行编号为 `H2-02-20261204-145511`。复验步骤见[测试策略](../testing/strategy.md)。
