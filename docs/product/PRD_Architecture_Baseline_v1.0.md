# PebbleLog 产品需求与技术设计文档

> **文档类型：** PRD + 技术架构设计（Agent 实施基线）\
> **项目名称：** PebbleLog（石记）\
> **文档版本：** 1.0\
> **状态：** 需求与架构基线，待实现方案细化\
> **目标读者：** Codex、Claude Code 及其他 AI Coding Agent、Android /
> NDK 开发者\
> **实现语言：** Kotlin（Android 管理层）+ C++17（Native 核心）\
> **目标平台：** Android\
> **核心关键词：** mmap、Native
> Logger、JNI、异步写入、压缩、加密、Crash、ANR、Logcat

------------------------------------------------------------------------

## 0. 给 AI Agent 的项目说明

你正在参与开发 **PebbleLog**：一个小而精、可独立接入的 Android
本地日志与异常诊断 SDK。

本文件是产品需求和架构约束的基线。你需要先理解项目目标，再结合实际仓库状态制定可执行的实施计划。不要把本文件理解为要求一次性实现所有功能的指令。

### 0.1 Agent 工作规则

1.  **先理解，再改代码。**
    首次进入仓库时，先检查目录、构建脚本、Gradle/AGP、NDK、CMake、现有代码和测试，不要假设仓库为空。
2.  **先做垂直切片。** 优先完成"Java/Kotlin 调用 → JNI → Native 队列 → mmap
    文件 → 解码验证"的最小闭环，再增加功能。
3.  **每个阶段都必须可构建、可运行、可验证。**
    不允许先写大量代码，最后才尝试编译。
4.  **保持公共 API 稳定。** 对 `dev.pebblelog.Log`、`PebbleLog`、C
    ABI、文件格式的修改，必须说明兼容性影响。
5.  **关键设计先记录 ADR。** 涉及文件格式、并发模型、加密密钥管理、Crash
    Handler、全局 Log Hook 等不可轻易逆转的选择，先写 Architecture
    Decision Record（ADR）。
6.  **不允许自创安全算法。** 加密必须使用成熟、经过审查的 AEAD
    实现；禁止自定义 XOR、简单混淆或自行拼装密码算法。
7.  **不允许静默丢失日志。** 队列满、磁盘满、Native
    库加载失败、加密失败、文件损坏等情况必须有可查询状态和计数器。
8.  **日志失败不能拖垮业务。**
    普通日志路径不得在主线程执行压缩、加密、`msync(MS_SYNC)`、`fsync()`
    或等待磁盘 I/O。
9.  **禁止递归日志。** Native Logger、liblog Hook、Crash Handler
    内部发生错误时，不得再通过 PebbleLog 或 `android.util.Log`
    记录错误。
10. **每个功能必须有测试。**
    至少包括正常路径、边界条件、失败路径和并发路径。
11. **不要默认上传数据。**
    项目首期只做本地记录、诊断和导出，不接入远程服务。
12. **不要把系统日志权限当作普通运行时权限。** `READ_LOGS` 和整机 Logcat
    采集必须作为可选、受系统版本和设备策略约束的能力。
13. **依赖必须审查。** 新增 Native 依赖时记录版本、许可证、ABI
    体积影响、维护状态和安全更新方式。
14. **不要为了"架构完整"提前实现未排期能力。** P2 功能只保留接口或
    ADR，不得影响 P0 核心日志链路。

### 0.2 首次接手时的输出要求

Agent 首次接手后，先输出或创建：

-   在现有[实施计划](../implementation/plan.md)中维护阶段任务、文件范围、依赖、风险、验收标准，以及完成状态、未完成项和已知问题。
-   在[技术决策记录](../adr/README.md)中记录待选方案与已批准的决策。
-   一份实际构建环境检查结果：JDK、Gradle、AGP、NDK、CMake、Android
    SDK、可用 ABI。

在完成上述检查前，不要一次性实现完整 SDK。

------------------------------------------------------------------------

# 1. 产品概述

## 1.1 产品定位

PebbleLog 是一个面向 Android 开发者的轻量级本地日志与异常诊断 SDK。

它以 C++17 日志引擎和文件映射存储为核心，通过 Java/Kotlin 共用的日志门面、C/C++
API、可选 Logcat
采集和异常诊断模块，帮助应用开发者低成本地获得稳定、可导出、可分析的本地日志。

**一句话定位：**

> PebbleLog：一个接入简单、写入高效、数据可靠、方便回捞的 Android
> 本地日志与诊断 SDK。

## 1.2 产品目标

### G1：低接入成本

-   提供 Java 和 Kotlin 均可直接调用的 JVM API，保留 Android `Log` 的 Java 静态调用形式。
-   常用 `v/d/i/w/e` 调用尽可能保持同名、同参数、同使用习惯。
-   用户通过增加 Gradle 依赖、初始化 SDK、修改 `import` 即可接入。
-   提供 C/C++ API，让 JNI/NDK 模块不必回调 Java 打日志。

### G2：高性能本地写入

-   使用 Native C++ 实现核心日志引擎。
-   使用文件映射（POSIX `mmap`）作为日志数据写入路径。
-   普通日志调用采用异步、有界队列，不在调用线程执行压缩、加密和磁盘同步。
-   v0.1 每进程使用单 Writer Thread，独占 mmap 写入位置。
-   提供批量编码、批量刷盘、文件轮转、恢复和空间控制。

### G3：日志可恢复、可导出

-   进程异常退出后，尽可能恢复最后一个完整日志帧。
-   对不完整帧、长度异常、校验失败和文件损坏进行检测。
-   支持将二进制日志解码为可阅读文本或 JSON Lines。
-   支持按时间、进程和文件范围导出。
-   不依赖远程后台也能完成日志回捞。

### G4：逐步具备异常诊断能力

-   Java 未捕获异常记录。
-   主线程疑似卡死（Watchdog）记录。
-   Android 11/API 30+ 使用 `ApplicationExitInfo`
    获取历史退出原因和可用诊断 Trace。
-   Android 12/API 31+ 在系统提供时获取 Native Crash tombstone Trace。
-   不在首期自行编写复杂的 Native Signal Handler。

### G5：隐私与安全

-   日志默认保存在应用私有目录。
-   v0.1 支持级别、Tag 过滤和保留策略。宿主负责在调用前处理敏感信息，自动脱敏留待后续扩展。
-   支持压缩和 AES-GCM 加密（分阶段实现）。
-   默认不上传日志。
-   不默认读取其他应用或整个设备的系统日志。

## 1.3 非目标（明确不做）

PebbleLog 首期不是以下产品：

-   不是完整 APM 平台。
-   不是远程崩溃分析后台。
-   不是 Bugly 的服务端替代品。
-   不是 Android 系统级日志管理器。
-   不是完整的性能监控、网络监控、用户行为分析平台。
-   不承诺普通第三方应用可读取整机全部 Logcat。
-   不通过修改 Android Framework、Root 或系统签名来实现核心功能。
-   不要求用户使用 PebbleLog 替换整个 Android 日志系统。
-   不承诺"零日志丢失"；所有缓存和异步存储都必须明确数据持久化边界。

------------------------------------------------------------------------

# 2. 用户与典型使用场景

## 2.1 目标用户

-   Android App 开发者。
-   Android SDK / SDK 组件开发者。
-   JNI / NDK 开发者。
-   Android TV、智能硬件、车机和定制 Android 设备开发者。
-   需要收集客户现场问题日志、但不一定有远程调试条件的团队。

## 2.2 典型场景

### 场景 A：快速替换项目中的日志入口

开发者将：

``` java
import android.util.Log;
```

改为：

``` java
import dev.pebblelog.Log;
```

常用的 `Log.d()`、`Log.i()`、`Log.w()`、`Log.e()` 调用保持基本一致。

### 场景 B：客户现场问题回捞

客户反馈问题后，开发者通过应用内导出能力生成日志包，获取问题发生前后的日志，而不是要求客户连接
ADB 或复现问题。

### 场景 C：Android 业务层与 Native 日志统一

Java 或 Kotlin 业务层、JNI 层、C/C++ 库使用统一时间戳、进程信息、线程信息和 Tag
体系写入同一存储引擎。

### 场景 D：应用崩溃诊断

发生 Java 未捕获异常或系统记录的 ANR/Native Crash
后，下一次启动应用时，能够查看崩溃信息和崩溃前的日志上下文。

### 场景 E：OEM/系统应用诊断

在具备系统权限或设备厂商授权的环境中，额外采集更广泛的设备日志。此能力必须独立启用，不能影响普通
SDK 的合规性和可用性。

------------------------------------------------------------------------

# 3. 产品边界与核心设计原则

## 3.1 核心设计原则

1.  **Android 管理层使用 Kotlin，Native 核心使用 C++17。** `Log`、`PebbleLog`、`Config`、导出器和 Crash/ANR 采集器的 Android 逻辑都用 Kotlin 实现。[ADR-0001](../adr/0001-kotlin-android-layer.md)
2.  **JNI 只做桥接，不承载业务逻辑。**
3.  **普通日志路径异步化。**
4.  **单进程独立存储，多进程不共享写文件。**
5.  **数据格式必须版本化。**
6.  **先保证可靠性，再优化极限性能。**
7.  **日志收集、日志存储、异常诊断、日志导出模块解耦。**
8.  **系统级能力必须是可选能力。**
9.  **SDK 的错误不能导致宿主 App 崩溃。**
10. **默认最小权限、最少数据、无自动上传。**

## 3.2 接入体验原则

PebbleLog 提供 `dev.pebblelog.Log`，而不是尝试在第三方库中定义
`android.util.Log`。

普通依赖包无法覆盖 Android Framework 中的 `android.util.Log`。因此：

-   首版要求开发者修改 import。
-   不要求逐条修改日志调用。
-   不承诺只替换 Gradle 依赖就能自动拦截所有原生 Log 调用。
-   不在首版做字节码插桩、Gradle Transform 或 ASM 重写。
-   API 30+ 可选使用公开 NDK liblog Logger Hook 捕获通过 liblog
    的日志，但该 Hook 是进程级全局能力，必须显式开启。

------------------------------------------------------------------------

# 4. 功能需求

优先级定义：

-   **P0：** 核心产品成立所必需，首个可用版本必须完成。
-   **P1：** 核心体验增强，P0 稳定后实现。
-   **P2：** 高级或特定设备能力，暂不阻塞首发。
-   **Future：** 暂不承诺实现，仅记录方向。

## 4.1 Java/Kotlin 公共日志 API（P0）

### 需求

两种语言共用 `dev.pebblelog.Log`。Kotlin 使用命名的 `object Log`，在日志方法上使用 `@JvmStatic`，使 Java 可直接调用 `dev.pebblelog.Log.d(tag, msg)`。`i`、`w`、`e` 等方法沿用相同调用形式。

下列签名以 Java 调用方视角列出。显式提供各重载，特别是带 `Throwable` 的方法。Kotlin 默认参数本身不会生成 Java 重载，只有尾部默认参数生成的签名与这里的契约完全匹配时才考虑 `@JvmOverloads`。

``` java
Log.v(String tag, String msg);
Log.v(String tag, String msg, Throwable tr);

Log.d(String tag, String msg);
Log.d(String tag, String msg, Throwable tr);

Log.i(String tag, String msg);
Log.i(String tag, String msg, Throwable tr);

Log.w(String tag, String msg);
Log.w(String tag, String msg, Throwable tr);
Log.w(String tag, Throwable tr);

Log.e(String tag, String msg);
Log.e(String tag, String msg, Throwable tr);

Log.wtf(String tag, String msg);
Log.wtf(String tag, Throwable tr);
Log.wtf(String tag, String msg, Throwable tr);

Log.println(int priority, String tag, String msg);
Log.isLoggable(String tag, int priority);
Log.getStackTraceString(Throwable tr);
```

优先级沿用 Android Log 的取值，在 `Log` 中用公开的 `const val` 暴露为 JVM 静态常量，Java 可直接读取 `Log.DEBUG`。

``` java
VERBOSE = 2;
DEBUG   = 3;
INFO    = 4;
WARN    = 5;
ERROR   = 6;
ASSERT  = 7;
```

### 行为要求

-   所有方法应在 SDK
    未初始化时有明确行为，不得因未初始化而导致宿主崩溃。
-   建议未初始化时降级为 Android Logcat 输出，并通过状态 API 暴露 SDK
    未初始化状态。
-   级别过滤必须在昂贵字符串构造之前完成。
-   `Throwable` 的堆栈信息必须被记录。
-   空 Tag、空 Message、超长
    Message、中文、Emoji、换行符必须有明确处理策略。
-   Java 和 Kotlin 的普通 `Log` 在真实入队或 Logcat 输出成功时返回正数，过滤返回 0，失败返回负数。需要区分两条路径时使用 `LogAdmission`，其状态码与 C ABI 一致。`ACCEPTED` 表示入队，持久化范围由同步 Flush 确认。[状态码表](../adr/0003-v01-ingress-and-writer.md)
-   `isLoggable()` 必须根据全局级别和 Tag 规则返回。
-   Tag 过滤规则应支持精确匹配和前缀匹配；复杂正则不作为首版必需能力。

### 懒加载日志（P1）

提供 Java 可用的单抽象方法接口，避免为被过滤的日志构造字符串。以下是 Java 视角的接口和用法。

``` java
public interface LogMessageSupplier {
    String get();
}

Log.dLazy("Player", () -> buildExpensiveMessage());
```

不要依赖 API 24 才提供的 Java 标准 `Supplier`，除非构建配置和 desugaring
已验证兼容性。

## 4.2 SDK 初始化与配置（P0）

初始化和配置由 Kotlin 实现。保留 Java 可直接使用的静态 `init` 和 `PebbleLog.Config.Builder`，调用示例如下。

``` java
PebbleLog.init(
    application,
    new PebbleLog.Config.Builder()
        .setMinLevel(Log.DEBUG)
        .setLogcatEnabled(true)
        .setMaxFileSize(8 * 1024 * 1024)
        .setMaxStorageSize(64 * 1024 * 1024)
        .setRetentionDays(7)
        .build()
);
```

### 初始化要求

-   必须使用 Application Context，避免持有 Activity。
-   初始化应当幂等。
-   多次使用相同配置初始化应安全返回。
-   已初始化后使用冲突配置再次初始化，必须有明确策略（建议拒绝并返回状态，不得静默重建
    Native 引擎）。
-   Native 库加载失败时，不得让宿主应用崩溃；进入 `LOGCAT_ONLY` 或
    `DISABLED` 降级状态，并可查询错误原因。
-   每个进程独立初始化、独立文件目录。
-   初始化在后台打开存储。返回 `ENGINE_NOT_READY` 后首条日志可立即进入有界队列，队满或不可用须报告失败。磁盘扫描和历史清理在后台运行。

### 配置项

  配置                                      建议默认值 说明
  ------------------ --------------------------------- ------------------------------------
  minLevel             DEBUG（Debug）/ INFO（Release） 最低日志级别
  logcatEnabled                                   true 是否同时输出 Logcat
  storageEnabled                                  true 是否持久化到 mmap
  maxFileSize                                    8 MiB 单文件最大逻辑大小
  maxStorageSize                                64 MiB 当前进程最大日志占用
  retentionDays                                      7 最长保留天数
  queueMaxRecords                                 8192 队列最大记录数，待基准测试调整
  queueMaxBytes                                  4 MiB 队列最大总字节数
  batchMaxBytes                                 64 KiB Writer 组批目标阈值，允许较大的单记录帧
  flushIntervalMs                              1000 ms 后台刷盘周期，待实测调整
  maxMessageBytes                              256 KiB 单条 UTF-8 消息正文上限，超出时按完整字符边界截断并标记
  compression                    NONE（P0）/ LZ4（P1） 压缩模式
  encryption                               false（P0） 是否加密
  javaCrashCapture                         false（P1） 是否安装 Java Crash Handler
  anrWatchdog                              false（P1） 是否启用疑似 ANR 监测
  liblogHook                               false（P1） 是否启用进程级 liblog Hook
  systemLogCapture                         false（P2） 是否尝试设备日志授权采集

v0.1 采用 256 KiB 单条正文上限和 64 KiB 批次目标。超过批次目标的合法记录可独占一帧，v0.1 不做跨 Frame 分片。其他队列容量与时间预算为工程默认值，须通过实测校准。[记录与帧边界](../adr/0004-v01-storage-and-recovery.md)

## 4.3 Native C/C++ 日志 API（P0）

提供公共头文件：

``` cpp
#include <pebblelog/log.h>

PB_LOGD("Miracast", "RTSP connected");
PB_LOGI("AirPlay", "session created");
PB_LOGE("Renderer", "decode failed");
```

同时提供稳定 C ABI，避免把 C++ 类和 STL 类型直接暴露给第三方二进制：

``` c
typedef enum pb_log_level {
    PB_LOG_VERBOSE = 2,
    PB_LOG_DEBUG   = 3,
    PB_LOG_INFO    = 4,
    PB_LOG_WARN    = 5,
    PB_LOG_ERROR   = 6,
    PB_LOG_ASSERT  = 7
} pb_log_level_t;

int pb_log_write(
    int priority,
    const char* tag,
    const char* message
);
```

### 要求

-   Java/Kotlin 公共 API 经 JNI、Native API 经 C ABI 进入同一个日志引擎。
-   C ABI 必须包含版本信息或版本查询接口。
-   公共 C ABI 不暴露 STL 类型、内部队列、文件映射结构或私有 C++ 类。C++ 异常在边界内转换为可查询的错误。
-   宏应支持文件名、行号等可选元信息，但不得让格式化过程在调用线程执行过多工作。
-   Native API 可在 SDK 初始化后使用；未初始化时必须有明确的降级策略。
-   第三方 Native 模块不需要回调 Java。
-   P0 不要求支持跨进程共享同一个 Native Logger 实例。

## 4.4 Logcat 输出与采集（分级）

### P0：PebbleLog 自身输出到 Logcat

-   JVM 或 Native 调用方写入 PebbleLog 时，可同时输出到系统 Logcat。
-   Debug/Release 可以采用不同默认级别。
-   Logcat 输出失败不应影响 mmap 持久化。
-   需要处理超长日志的 Logcat 截断问题。

### P1：API 30+ liblog Hook

目标：捕获当前进程中通过 Android liblog 输出的日志，包括常见
`android.util.Log` 和 NDK liblog 日志。

公开 NDK API：

``` cpp
__android_log_set_logger(custom_logger);
__android_log_logd_logger(log_message);
```

关键约束：

1.  仅在 API 30 及以上启用。
2.  必须由开发者显式开启，默认关闭。
3.  这是进程级全局 Hook，不是 PebbleLog 私有 Hook。
4.  其他 SDK 也可能设置 Logger，存在覆盖和冲突风险。
5.  NDK 没有可依赖的通用"读取并恢复之前
    Logger"机制，不得假设能够无损链式代理未知 Logger。
6.  Hook 回调不得调用 Java/JNI，不得通过 PebbleLog 再次打日志。
7.  Hook 必须保留原始 Logcat 输出，调用默认
    `__android_log_logd_logger()`。
8.  PebbleLog 自己输出到 Logcat 的日志必须设置绕过标记，避免再次进入
    Hook 造成重复记录。
9.  回调只负责提取必要字段并进入有界队列，不得在回调内压缩、加密、同步刷盘。
10. 队列满时允许丢弃，并增加 Hook 专属丢弃计数器。
11. 必须在文档中说明 Hook 只捕获当前进程经 liblog
    的日志，不代表能够捕获所有文件输出、`printf`、内核日志或其他进程日志。

### P2：整机 Logcat 采集

此功能只作为可选扩展，不属于普通第三方 SDK 的默认能力。

-   Android 对设备日志访问有严格限制。
-   `READ_LOGS` 不是普通危险运行时权限。
-   Android 12
    及以上在符合条件的场景和设备上可能出现用户一次性授权流程，但具体行为受系统版本、应用资格、OEM
    策略和发行渠道影响。
-   AOSP
    文档对第三方应用读取全部设备日志存在明确限制；OEM/特权应用场景更可靠。
-   不得承诺普通 Play 分发应用可以稳定读取整机日志。
-   不得默认声明或请求 `READ_LOGS`。
-   若要实现，应单独设计 `pebblelog-system` 或 OEM
    扩展模块，并提供设备能力检测、授权状态、失败原因和隐私提示。
-   采集系统日志前必须获得有效授权；授权不存在时立即停止，不得尝试
    Root、绕过 SELinux 或利用非公开接口。
-   不允许把整机日志采集和普通 App 日志采集混为一谈。

## 4.5 mmap 日志存储引擎（P0，核心）

### 核心实现要求

-   使用 Native POSIX `open/ftruncate/mmap/munmap/msync` 等机制。
-   首版使用文件映射，不使用 Java `MappedByteBuffer` 作为核心写入路径。
-   文件放在应用私有目录。
-   每个进程拥有独立日志目录和文件。
-   文件使用固定上限的分段方式，达到上限后滚动创建新文件。
-   单写入线程负责批量编码和追加写入。
-   应用线程只负责轻量封装并将日志放入有界队列。
-   不允许多个线程无保护地修改同一个 mmap 写入偏移。
-   不允许无限增长的内存队列。
-   同时支持 4 KB 和 16 KB 系统页。用 `sysconf(_SC_PAGESIZE)` 或 `getpagesize()` 获取实际页大小，禁止把 4096 硬编码为系统页大小。
-   将 `mmap` 文件偏移向下对齐到实际页边界。映射长度须覆盖页内偏移和所需数据，检查加法溢出及文件末尾。先成功扩展文件再访问新增区域。缩短文件或切换窗口前，须确保旧映射不再被访问，防止 `SIGBUS` 和数据损坏。

### 建议写入流程

``` text
JVM Log / C API / liblog Hook
            |
            v
      参数与级别检查
            |
            v
       有界 MPSC 队列
            |
            v
      Native Writer Thread
            |
            v
       批量记录编码
            |
            v
   （P1）压缩 / （P1）加密
            |
            v
       mmap 追加写入
            |
            v
       周期性刷盘
            |
            v
       文件轮转 / 清理
```

### 并发与队列要求

-   队列必须有最大记录数和最大字节数。
-   生产者不得因队列满而无限等待。
-   首版可以采用经过测试的 Mutex + Condition Variable
    队列，不要求为了性能过早引入复杂无锁队列。
-   所有级别共用一条 FIFO，WARN、ERROR、ASSERT 共享记录数和字节数两种预留。VERBOSE、DEBUG、INFO 任一普通额度用尽即拒绝新记录，高级别也受总上限约束。已接收入队的记录保持顺序，不驱逐、不重排。[准入约定](../adr/0003-v01-ingress-and-writer.md)
-   任何优先级都不能保证在进程被强杀或设备断电时绝对不丢。
-   记录队列接收数、成功写入数、丢弃数、编码失败数、磁盘写入失败数。
-   队列满时不能通过同一个日志系统递归报告"队列满"；使用内部计数器或一次性状态标记。

### mmap 文件目录

默认目录建议：

``` text
context.getNoBackupFilesDir()/pebblelog/
    <process-name>/
        <date>_<pid>_<index>.pblog
        crash/
        metadata/
```

要求：

-   使用应用内部私有目录，不申请外部存储权限。
-   不把日志放在可能被系统备份的目录，除非开发者明确配置。
-   不将业务文件放进 PebbleLog 专属目录。
-   清理逻辑只能删除 PebbleLog 自己识别的文件。
-   清理前必须校验文件
    Magic、版本和文件名规则，禁止按目录内任意文件执行删除。
-   多进程各自独立目录，避免并发清理和写入冲突。

### 文件格式（建议 v1）

所有文件必须有 Magic、版本号和长度字段，禁止仅依赖纯文本换行分割。

#### 文件头（Header）

建议包含：

  字段             说明
  ---------------- ------------------------
  magic            固定标识，例如 `PBLOG`
  formatVersion    文件格式版本
  headerSize       文件头长度
  endian           字节序标记
  fileId           文件唯一 ID
  processName      进程名或其安全编码
  pid              创建文件时 PID
  createdAt        文件创建时间
  codec            压缩算法标记
  crypto           加密算法标记
  keyId            密钥标识
  headerChecksum   文件头校验

#### 日志记录（Record）

建议包含：

  字段            说明
  --------------- -----------------------------------------------
  recordVersion   记录版本
  recordLength    总记录长度
  sequence        本进程本次引擎会话的接收序号，轮转前后连续递增
  wallTimeMs      Unix 毫秒时间
  monotonicNs     单调时钟时间
  pid/tid         进程和线程
  priority        日志级别
  source          JAVA / NATIVE / LIBLOG / CRASH / ANR / SYSTEM
  tagLength       Tag 长度
  messageLength   消息长度
  flags           v0.1 记录正文截断标志，后续扩展按格式版本定义
  payload         Tag 和 Message 等内容

#### 批次帧（Frame）

压缩和加密启用后，建议以批次帧为单位处理，而不是对每条日志单独压缩、加密。

Frame 至少包含：

-   Frame Magic。
-   格式版本。
-   Frame 序号。
-   记录数量。
-   未压缩长度。
-   实际 Payload 长度。
-   压缩算法标记。
-   加密算法标记。
-   Nonce（加密启用时）。
-   Payload。
-   AEAD Tag 或未加密场景的校验值。
-   Commit Marker。

### 异常恢复要求

-   启动时扫描文件头和 Frame。
-   对长度越界、Magic 错误、序号异常、校验失败、AEAD Tag
    验证失败进行检测。
-   只恢复到最后一个完整且校验通过的 Frame。
-   最后一个不完整 Frame 不得被当成有效日志。
-   文件头和检查点更新应具备版本和校验；可考虑双槽 Checkpoint。
-   恢复流程必须有最大扫描范围和时间预算，避免大文件导致启动卡顿。
-   对损坏文件应保留诊断状态，不得静默覆盖或删除全部数据。

### 刷盘策略

-   普通写入通过 mmap 映射页完成。
-   后台按配置周期执行 `msync(MS_ASYNC)` 或经过验证的等效刷盘策略。
-   显式同步 Flush 才允许执行 `msync(MS_SYNC)` /
    `fdatasync()`，且应由后台线程或调用者明确选择。
-   `close()` 时执行尽可能完整的刷盘。
-   区分已入队、已写入映射、已提交完整帧和已完成同步。Flush 在同一 FIFO 插入带接收序号 N 的 Barrier。同步 Flush 须覆盖该进程在请求前接受的全部记录，包括此前轮转的文件及必要目录项。超时或任一旧段失败均不得报告同步成功。[Flush 契约](../adr/0003-v01-ingress-and-writer.md)
-   文档不得将 mmap 描述为绝对不丢数据。
-   必须测试 SIGKILL、进程崩溃、磁盘空间不足和设备重启场景。
-   `ftruncate()`、映射长度、文件扩展和映射边界必须严谨处理，避免
    `SIGBUS`。Xlog 的接入说明也特别提示了 mmap
    缓存目录和文件映射空间管理问题。

## 4.6 压缩（P1）

### 目标

降低日志文件占用，同时避免对日志调用线程造成明显影响。

### 建议方案

-   优先评估 LZ4：压缩速度快，适合日志流。
-   可评估 Zstd：压缩率较高，但需要评估 ABI 体积和 CPU 成本。
-   首版不同时引入多个压缩库。
-   压缩在 Native Writer Thread 中进行。
-   以批次 Frame 为单位压缩。
-   小于最小阈值的 Frame 可以不压缩。
-   每个 Frame 记录压缩算法和原始长度。
-   解码器必须支持按版本和算法识别。

### 验收

-   压缩前后内容一致。
-   空输入、极短输入、随机输入、中文和超长输入正确。
-   压缩失败时不得写入无法识别的半成品 Frame。
-   压缩耗时、CPU、压缩率必须纳入基准测试。

## 4.7 加密（P1）

### 目标

保护应用私有日志文件在设备存储介质上的静态数据。

### 算法要求

-   使用 AES-256-GCM 或经过安全审查的同等级 AEAD。
-   禁止自研加密算法。
-   每个加密 Frame 必须使用唯一 Nonce。
-   Nonce、密钥 ID、Frame 序号和算法信息必须能被解码器识别。
-   AEAD Tag 验证失败时，该 Frame 必须视为无效。
-   Header 中适合纳入 AAD 的不可变字段应纳入认证。

### 密钥管理建议

建议采用"Android Keystore 主密钥 + 随机数据密钥"的设计：

1.  由 Kotlin 管理层使用 Android Keystore 管理主密钥。
2.  为日志文件/密钥周期生成随机数据密钥（DEK）。
3.  使用 Keystore 中的主密钥保护 DEK。
4.  Native
    引擎在进程运行期间获得必要的数据密钥字节，并在受控内存中使用。
5.  磁盘只保存被保护的 DEK 和密钥元信息。
6.  导出时由 App 内部解密，生成可读日志包；不得要求桌面端直接访问
    Android Keystore。

注意：

-   在最低支持版本 API 23 上验证所需的 Keystore 算法、密钥生成和解密流程。
-   若无法提供安全密钥保护，应明确报告加密不可用，不得悄悄退化为明文或自制弱加密。
-   密钥丢失、Keystore 重置或密钥失效时，必须报告旧日志不可解密。
-   不得把密钥写入普通 Logcat、异常堆栈或明文配置文件。
-   需要评估 Native 内存中的密钥生命周期和清理。
-   加密功能上线前必须进行安全审查。

### 导出策略

-   默认导出为已解密的 `.txt` / `.jsonl` 或 ZIP，便于客户和开发者分析。
-   导出动作必须由宿主 App 显式触发。
-   原始加密文件可作为高级导出选项，但必须说明解密依赖。
-   不自动上传。
-   不在日志中记录密钥、Token、Cookie、密码和完整个人身份信息。

## 4.8 日志轮转、保留与空间管理（P0）

-   支持按文件大小轮转。
-   建议支持按日期分段。
-   文件达到最大大小后创建新文件。
-   只清理超过保留天数或超出空间配额的 PebbleLog 文件。
-   清理策略必须可配置。
-   清理时优先删除最旧的已关闭文件。
-   当前正在写入的文件不得被清理。
-   磁盘空间不足时停止或降级写入，并暴露错误状态。
-   不得通过删除宿主 App 其他文件腾出空间。
-   各进程独立目录和 Writer，共享 128 MiB 总预算。默认每进程日志 64 MiB、单段 8 MiB、诊断 16 MiB、导出缓存 32 MiB、损坏隔离 8 MiB。清理保护在用、待同步和本次导出选中的段。无法安全回收时停止新增持久化并报告空间状态。[轮转和导出边界](../adr/0004-v01-storage-and-recovery.md)

## 4.9 日志导出与解码（P0）

二进制日志必须有可用的解码路径，否则产品不可实际使用。

### SDK 内导出

使用异步回调获取导出结果。Java 可用时间范围构造 `ExportConfig`，默认输出 JSONL。

```java
boolean started = PebbleLog.exportLogs(context, new ExportConfig(startTime, endTime), callback);
```

客户现场可用 `SupportBundle` 直接写入宿主提供的输出流。Sample 演示系统文件选择器、分享和按需加入诊断。可选加密包由开发方公钥保护，桌面使用私钥解密。磁盘段格式沿用原版本。[加密取件](../engineering/V02_INTEGRATION.md)

导出须满足以下要求。

-   全量导出。
-   按时间范围导出。
-   按进程导出。
-   输出可阅读格式。
-   导出期间不阻塞主线程。
-   导出失败提供明确错误码。
-   导出不修改原始日志。其他进程仅纳入已封存文件，返回实际覆盖与遗漏范围、原因，无法定界的范围明确标注未知。
-   导出文件路径由调用方获取。

### 桌面端解码工具

v0.1 的 SDK 恢复器、SDK 导出器与桌面 CLI 共享可移植 C++ Parser。CLI 目标目录如下。[共享解析边界](../adr/0004-v01-storage-and-recovery.md)

``` text
tools/
    pebblelog-cli/
        README.md
```

至少支持：

-   检查文件头和格式版本。
-   解码 P0 未压缩、未加密日志。
-   将日志输出为文本或 JSONL。
-   检查文件损坏和最后一个完整 Frame。
-   后续支持 LZ4、AES-GCM。
-   对未知版本给出清晰错误，不得错误解析。

首期交付 SDK 明文导出与最小桌面 CLI。两端和恢复器对同一文件须给出一致的有效记录、最后完整偏移及诊断。

## 4.10 Java Crash 捕获（P1）

### 目标

Kotlin 采集器通过 JVM 未捕获异常机制记录 Java 或 Kotlin 代码抛出的异常，并保留崩溃前日志上下文。

### 实现约束

-   使用 `Thread.setDefaultUncaughtExceptionHandler()`。
-   安装前保存原 Handler。
-   捕获异常后必须调用原 Handler，不能吞掉异常。
-   不得在异常处理期间执行复杂压缩、加密或依赖 UI 的操作。
-   不得无限等待后台 Writer Thread。
-   Crash 记录需要有独立的紧急写入路径，避免普通队列已满或 Writer Thread
    已死锁时完全无法写入。
-   紧急路径应尽量简单，写入异常类型、线程、堆栈、时间和必要的上下文标识。
-   Crash Handler 内部禁止调用 `Log.e()` 等正常日志 API。
-   Crash Capture 必须可配置关闭。
-   SDK 不得改变宿主应用原本的崩溃终止行为。

### 记录内容

-   异常类名。
-   异常 Message。
-   完整堆栈。
-   线程名称和 ID。
-   发生时间。
-   PID / 进程名。
-   SDK 版本和文件格式版本。
-   最近可用日志的时间范围或文件索引。

## 4.11 ANR 与疑似卡死监测（P1）

### Watchdog

-   后台线程向主线程 Handler 投递心跳。
-   超过配置阈值仍未收到回执时，记录疑似卡死事件。
-   记录主线程堆栈和可选的其他线程堆栈。
-   支持恢复事件。
-   避免同一次卡死持续产生大量重复记录。
-   可配置超时阈值。
-   Debugger、应用暂停、设备严重负载等情况下可能产生误报，必须在文档中说明。
-   Watchdog 结果标记为 `SUSPECTED_ANR`，不得伪装成系统确认的 ANR。

## 4.12 ApplicationExitInfo（P1）

Android API 30+ 使用 `ActivityManager.getHistoricalProcessExitReasons()`
查询本应用历史退出记录。

至少处理：

-   `REASON_ANR`
-   `REASON_CRASH`
-   `REASON_CRASH_NATIVE`
-   其他常见进程退出原因

要求：

-   使用退出时间、PID、Reason 等信息进行去重。
-   读取 `getTraceInputStream()` 时处理 null 和 IOException。
-   系统 Trace 可能不可用或被循环缓冲区覆盖，不能保证每次都有。
-   API 30 起可读取 ANR 相关 Trace。
-   从 API 31 起，Native Crash 的 tombstone Trace
    可通过该接口提供，内容为 protobuf。
-   首期保存原始 Trace 和元信息即可，不要求完整解析所有 protobuf 字段。
-   只能读取当前应用可查询的历史退出记录，不代表可以读取其他 App 的
    Crash Trace。

## 4.13 Native Crash（P1/P2）

首期不自行实现复杂的 Native Signal Handler。

优先方案：

-   API 31+：通过 `ApplicationExitInfo` 获取系统可提供的 Native Crash
    tombstone。
-   API 30：记录可用退出原因，但不承诺获得 Native tombstone。
-   API 23--29：不承诺通过公开 API 获得完整 Native Crash 堆栈。
-   后续如需更完整能力，再评估 xCrash、Crashpad 或其他成熟方案。
-   如果集成第三方 Crash Handler，必须评估与宿主已有 Crash SDK
    的冲突、信号处理链、许可证、ABI 和符号化流程。

------------------------------------------------------------------------

# 5. 总体技术架构

## 5.1 逻辑架构

``` text
+----------------------------------------------------------+
|                       Host Application                   |
+----------------------------------------------------------+
          |                    |                    |
          v                    v                    v
  Java/Kotlin Log API    C/C++ Public API      Optional liblog
  (Kotlin facade)        (pebblelog/log.h)     Hook (API 30+)
          |                    |                    |
          v                    |                    |
  Kotlin JNI declaration       |                    |
          |                    |                    |
          v                    |                    |
  C++17 JNI method             |                    |
          |                    |                    |
          +--------------------+--------------------+
                               |
                               v
                     +--------------------+
                     |   Logger Core      |
                     | level/tag/filter   |
                     | timestamp/pid/tid  |
                     +--------------------+
                               |
                               v
                     +--------------------+
                     | Bounded MPSC Queue |
                     +--------------------+
                               |
                               v
                     +--------------------+
                     | Native Writer      |
                     | batch/encode       |
                     | compress/encrypt   |
                     +--------------------+
                               |
                               v
                     +--------------------+
                     | mmap Storage       |
                     | rotate/recover     |
                     | flush/retention    |
                     +--------------------+
                               |
                               v
                     +--------------------+
                     | Export / Decoder   |
                     | txt / JSONL / ZIP  |
                     +--------------------+

    Crash / ANR / ApplicationExitInfo
                   |
                   v
           Diagnostic Collector
                   |
                   v
        Emergency Record / Log Store
```

## 5.2 模块职责

  模块                   主要职责                           不应承担的职责
  ---------------------- ---------------------------------- ------------------------
  `Log`                  Kotlin 实现的公共 JVM API、参数检查  mmap、压缩、加密
  `PebbleLog`            初始化、配置、状态、导出入口       直接实现文件写入
  `NativeBridge`         Kotlin 声明、C++17 注册与参数转换  复杂业务、文件格式逻辑
  `LoggerCore`           级别过滤、元数据、统一入口         直接同步刷盘
  `Queue`                有界并发队列                       文件轮转
  `Writer`               批量编码、压缩、加密、写入调度     访问 Android UI
  `MmapStorage`          mmap、Frame 写入、恢复、轮转       业务 Tag 过滤
  `CrashCollector`       Java Crash / 退出信息              远程上传
  `AnrWatchdog`          主线程心跳和堆栈采集               宣称系统确认 ANR
  `LogcatHook`           API 30+ 当前进程 liblog 日志采集   整机日志读取
  `SystemLogCollector`   授权后设备日志采集                 普通第三方默认能力
  `Parser`               共享 C++ 字节解析、校验与有效前缀     Android、JNI 或文件管理
  `Exporter`             调用 Parser 导出可读文件             修改原始日志

## 5.3 推荐仓库结构

以下为目标目录示意。Android 管理层使用 Kotlin（`.kt`），Gradle 构建脚本使用 Groovy DSL（`.gradle`）。

``` text
PebbleLog/
├── README.md
├── LICENSE
├── CHANGELOG.md
├── CONTRIBUTING.md
├── settings.gradle
├── build.gradle
├── gradle/
├── docs/
│   ├── product/PRD_Architecture_Baseline_v1.0.md
│   ├── implementation/plan.md
│   └── adr/
├── pebblelog-android/
│   ├── build.gradle
│   └── src/main/
│       ├── kotlin/dev/pebblelog/
│       │   ├── Log.kt
│       │   ├── PebbleLog.kt
│       │   ├── LogConfig.kt
│       │   ├── LogStatus.kt
│       │   ├── LogExporter.kt
│       │   └── internal/
│       │       ├── NativeBridge.kt
│       │       ├── CrashCollector.kt
│       │       └── ApplicationExitCollector.kt
│       ├── cpp/
│       │   ├── CMakeLists.txt
│       │   ├── jni/
│       │   ├── include/pebblelog/
│       │   ├── core/
│       │   ├── queue/
│       │   ├── storage/
│       │   ├── codec/
│       │   └── platform/android/
│       └── AndroidManifest.xml
├── pebblelog-sample/
├── pebblelog-benchmark/
├── pebblelog-native-tests/
└── tools/
    └── pebblelog-cli/
```

不要求首个提交就创建所有目录。只在对应阶段创建实际需要的模块。

------------------------------------------------------------------------

# 6. JNI 与 Native 设计要求

## 6.1 JNI 边界

Kotlin 管理层在命名桥接类 `dev.pebblelog.internal.NativeBridge` 中声明 `external` 方法，由 C++17 实现。管理层其余模块无需了解 Native 内部类和文件格式。下列入口沿用静态 JVM 方法形态。

| 方法 | JVM 描述符 |
|---|---|
| `nativeInit` | `([B)I` |
| `nativeWrite` | `(ILjava/lang/String;Ljava/lang/String;I)I` |
| `nativeFlush` | `(Z)I` |
| `nativeSetLevel` | `(I)I` |
| `nativeGetStatus`、`nativeClose` | `()I` |

注册契约包含 JVM 声明类、方法名、描述符及静态性。首次实现时用 `javap -p -s` 核对编译产物，避免依赖文件类名、伴生对象位置或 Kotlin `internal` 成员的名称修饰。此后变更须同步评审 Kotlin 声明和 C++ 注册表。

## 6.2 JNI 实现要求

-   在 `JNI_OnLoad` 中按 JVM 类名查找桥接类，用 `RegisterNatives` 显式注册并检查返回值。表中静态方法的 C++ 实现以 `jclass` 接收声明类。注册失败须走可查询的初始化失败路径。
-   AAR 通过 `consumerProguardFiles` 提供定向 R8 保留规则，保护桥接类及其二进制名、已注册方法及其签名引用的类型，防止裁剪或混淆破坏按名查找。启用 R8 的宿主 Release 必须验证注册、初始化和日志写入回读。
-   对 Java String 的编码处理必须正确。
-   `GetStringUTFChars()` 使用的是 Modified
    UTF-8，不应未经验证就当作标准 UTF-8。
-   需要正确处理 UTF-16 surrogate pair、Emoji 和非法输入。
-   必须正确释放 JNI 获取的字符串和数组资源。
-   Native Writer Thread 不应持有不必要的 Java Global Reference。
-   P0 不需要 Native 线程回调 Java。
-   JNI 异常必须检查和处理，不得让 Native 异常跨越 JNI 边界。
-   C++ 异常不得传播到 JNI 调用方。
-   JNI 层禁止使用日志系统自身打印内部错误，避免递归。

## 6.3 Native 内部接口

Native 日志引擎采用 C++17，公共 ABI 使用 C。

内部类可按职责划分：

``` text
LoggerCore
  ├── LogFilter
  ├── LogRecord
  ├── BoundedQueue
  ├── WriterThread
  ├── FrameEncoder
  ├── CompressionCodec
  ├── CryptoProvider
  └── MmapStorage
```

上述是职责建议，不要求机械照搬类名。

------------------------------------------------------------------------

# 7. 生命周期、线程与多进程

## 7.1 生命周期

-   SDK 在 Application `onCreate()` 中初始化。
-   初始化成功后启动 Native Writer Thread。
-   普通日志调用只入队。
-   应用进入后台不要求立即关闭 Logger。
-   Android 进程通常不会执行可靠的退出回调，因此不能依赖
    `Application.onTerminate()` 保证刷盘。
-   提供 `flush()` 给宿主主动使用。
-   提供 `shutdown()` 主要用于测试、受控关闭或特殊场景，不建议宿主在每次
    Activity 销毁时调用。

## 7.2 多进程

-   每个 Android 进程单独初始化。
-   每个进程使用独立目录和独立 Writer。
-   不允许多个进程直接写同一个 mmap 文件。
-   文件名包含进程名、PID、日期和分片序号。
-   导出阶段可以聚合多个进程文件并按时间排序。
-   PID 变化后视为新进程日志文件。
-   进程名获取必须考虑低版本 Android 的兼容实现。

## 7.3 线程安全

-   面向 Java 和 Kotlin 的所有公共 JVM API 均须线程安全。
-   C API 线程安全。
-   Writer Thread 单独拥有 mmap 写入位置。
-   初始化与关闭必须有明确状态机。
-   关闭过程中到达的日志必须有明确处理：拒绝、降级 Logcat
    或等待有限时间，不能死锁。
-   队列容量必须有上限。
-   不能在持有全局锁时执行压缩、加密、文件同步或回调外部代码。

------------------------------------------------------------------------

# 8. 状态与错误处理

## 8.1 SDK 状态

建议暴露类似状态：

``` text
UNINITIALIZED
INITIALIZING
READY
LOGCAT_ONLY
STORAGE_ERROR
NATIVE_LOAD_FAILED
CLOSING
CLOSED
```

实际枚举可以调整，但需要让宿主知道 SDK 是否真正完成持久化初始化。

## 8.2 关键错误类型

至少覆盖：

-   Native 库加载失败。
-   mmap 文件创建失败。
-   文件映射失败。
-   磁盘空间不足。
-   队列满。
-   日志被级别过滤。
-   编码失败。
-   压缩失败。
-   加密失败。
-   文件校验失败。
-   日志导出失败。
-   Crash 记录失败。
-   系统日志授权不可用。
-   liblog Hook 冲突或未生效。

## 8.3 统计信息

建议提供只读统计：

``` java
LogStats stats = PebbleLog.getStats();
```

至少包括：

-   接收日志数量。
-   成功写入数量。
-   队列丢弃数量。
-   按级别过滤数量。
-   写入失败数量。
-   当前队列深度。
-   当前文件大小。
-   当前存储总大小。
-   最近一次 Flush 时间。
-   当前 SDK 状态。
-   最近错误码。

统计读取不得产生大量锁竞争。

------------------------------------------------------------------------

# 9. 隐私、安全与合规要求

1.  默认使用应用私有目录。
2.  默认不申请网络、外部存储和整机日志权限。
3.  默认不上传日志。
4.  v0.1 不实现自动脱敏。宿主须在写入前处理敏感内容，私有日志文件、Logcat 与导出均可能含原文。公共入口在入队或输出前保留后续内容处理的扩展位置。[隐私边界](../adr/0003-v01-ingress-and-writer.md)
5.  不建议记录密码、Token、Cookie、密钥、手机号、身份证号等敏感信息。
6.  日志导出由宿主显式触发。
7.  加密密钥不得明文写入文件。
8.  加密失败时必须明确报告，不得静默回退明文。
9.  系统日志采集必须显式授权和告知用户。
10. 日志文件保留策略必须可配置。
11. 日志导出文件也应提供清理机制。
12. 对第三方依赖执行许可证和漏洞检查。
13. 不使用 Root、隐藏 API、反射绕过权限或私有系统接口读取设备日志。
14. 在 README 中明确日志数据可能包含用户隐私，集成方有责任控制日志内容。

------------------------------------------------------------------------

# 10. Android 版本与 ABI 兼容策略

## 10.1 Android 构建与支持范围

-   最低支持 Android 6.0（`minSdk = 23`），API 21/22 不在支持范围内。编译平台固定为 API 37.0，`targetSdk = 37`。
-   JDK 23 运行 Gradle Wrapper 9.6.0。AGP 9.4.1 提供 Built-in Kotlin 2.2.10，Java 与 Kotlin 均生成 JVM 1.8 字节码。验证 Java 和 Kotlin 调用方可直接消费同一个 AAR。
-   使用 Build Tools 36.0.0、NDK 29.0.14206865（r29）、CMake 3.22.1 和 C++17。目标 ABI 为 `arm64-v8a`、`armeabi-v7a`、`x86_64`。[开发环境与版本配置](../engineering/DEVELOPMENT_ENVIRONMENT.md)
-   使用 Android 内部存储，不要求外部存储权限。

## 10.2 关键 API 能力矩阵

  能力                                          最低版本/限制
  --------------------------------------------- -------------------------------------------------
  mmap 文件存储                                 项目支持 API 23 起，须处理系统页大小和文件扩展边界
  `__android_log_set_logger`                    API 30 起
  `__android_log_logd_logger`                   API 30 起
  `ApplicationExitInfo`                         API 30 起
  `ApplicationExitInfo.getTraceInputStream()`   API 30 起
  Native Crash tombstone Trace                  API 31 起，且系统可能返回 null
  整机日志访问                                  受系统权限、用户授权、OEM 和应用资格限制

## 10.3 兼容性要求

-   API 23--29：基础日志、Native 写入和 mmap 必须可用。
-   API 30：增加可选 liblog Hook 和 ApplicationExitInfo。
-   API 31+：支持系统可提供的 Native Crash tombstone Trace。
-   不支持某项高级能力时，基础日志必须继续工作。
-   不能因为某个 API 不存在导致 SDK 初始化失败。

16 KB 页面兼容是发布要求。三个目标 ABI 的每个交付 `.so`（含第三方预编译库及随包运行库）的每个 ELF `PT_LOAD` 段都必须至少按 16 KB 对齐。最终宿主 APK 中未压缩 Native 库的 ZIP 数据起点也必须按 16 KB 对齐。存储引擎还须满足第 4.5 节的运行时映射要求。[构建与页面兼容决策](../adr/0002-android-build-baseline-and-page-size.md)

------------------------------------------------------------------------

# 11. 测试策略与验收标准

## 11.1 单元测试

### Kotlin 管理层及 Java/Kotlin 调用方

-   Log API 参数处理。
-   Java 与 Kotlin 调用同一组静态入口、常量和重载。
-   级别过滤。
-   Tag 过滤。
-   Throwable 堆栈格式化。
-   初始化幂等性。
-   状态机。
-   配置校验。
-   导出 API 参数。
-   Crash Handler 链式调用。

### Native

-   Record 编码和解码。
-   Frame 编码和解码。
-   长度校验。
-   Magic 和版本校验。
-   UTF-8 转换。
-   队列并发。
-   队列满策略。
-   mmap 文件创建和扩展。
-   Frame 提交和恢复。
-   文件轮转。
-   文件清理。
-   压缩/解压。
-   加密/解密及 AEAD Tag 校验。

## 11.2 Instrumentation 测试

至少覆盖：

-   Android 6.0/API 23。
-   Android 10/API 29。
-   Android 11/API 30。
-   Android 12/API 31。
-   一个当前主流 Android 版本。
-   arm64-v8a 真机。
-   armeabi-v7a 设备或模拟器。
-   x86_64 模拟器。

在 4 KB 和 16 KB 页设备上分别用 `adb shell getconf PAGE_SIZE` 确认 4096 和 16384，并运行 Native 库加载测试。存储引擎实现后，两种环境都必须验证 mmap 文件创建、写入、轮转，以及异常退出后的重开和数据恢复。验收证据须包含 ELF 段、APK 打包和设备运行结果。[页面兼容测试方法](../testing/strategy.md)

如果无法取得所有设备，必须在测试报告中说明实际覆盖范围，不能声称全部通过。

## 11.3 压力测试

至少完成：

1.  单线程连续写入 100,000 条日志。
2.  多线程并发写入 100,000 条日志。
3.  多线程持续写入 5--10 分钟。
4.  混合短消息、中文、Emoji、超长消息。
5.  队列满时的丢弃策略。
6.  文件达到大小限制后的轮转。
7.  磁盘空间不足。
8.  写入期间 `kill -9`。
9.  Writer Thread 异常退出。
10. 重启后恢复最后一个完整 Frame。
11. 多进程独立写入。
12. 导出并校验日志内容一致性。

## 11.4 性能测试

与以下项目做同设备对比：

-   Android 原生 Logcat。
-   Xlog。
-   Logan。
-   可构建时加入 Log4a 等 mmap 日志实现。

测试指标：

-   单次 API 调用耗时 p50/p95/p99。
-   每秒可接收日志条数。
-   Writer Thread 吞吐量。
-   CPU 使用率。
-   Java Heap 增量。
-   Native Heap 增量。
-   队列峰值。
-   丢弃数量。
-   文件大小。
-   压缩率。
-   Flush 耗时。
-   Crash/强杀后的可恢复日志比例。

测试必须固定设备、系统版本、日志长度、线程数、日志级别和压缩配置。不能直接拿不同设备、不同测试条件的数字比较。

首期不设置没有实测依据的绝对性能承诺。先建立可重复的基线，再设定优化目标。

## 11.5 P0 验收标准

P0 完成时必须满足：

-   Android 项目可通过 Gradle 构建。
-   AAR 能正常集成到 Sample App。
-   Java 和 Kotlin 调用方均可通过 `Log.d/i/w/e` 写入 mmap 文件，启用 R8 的宿主 Release 能完成同一链路。
-   C/C++ API 能写入同一个存储体系。
-   日志调用线程不执行同步文件写入。
-   Logcat 可按配置开启/关闭。
-   日志文件有版本化格式。
-   能解码出可阅读日志。
-   支持文件轮转和保留策略。
-   多进程不会写入同一个 mmap 文件。
-   进程异常终止后能够恢复最后一个完整 Frame。
-   队列满、磁盘满和 Native 初始化失败有可查询状态。
-   至少有基础单元测试和真机/模拟器测试。
-   README 有最小接入示例。

------------------------------------------------------------------------

# 12. 版本路线图

## v0.1.0：核心日志引擎（P0）

目标：打通完整的日志写入和回捞链路。

包含：

-   Android Library 工程。
-   Kotlin 实现的 Log 门面和 Java/Kotlin 共用的 JVM API。
-   PebbleLog 初始化和配置。
-   JNI Bridge。
-   Native C ABI。
-   Native 有界队列。
-   单 Writer Thread。
-   mmap 分段文件写入。
-   基础 Record/Frame 格式。
-   恢复、轮转、保留策略。
-   Logcat 输出。
-   基础日志导出和解码。
-   Sample App。
-   基础性能测试。

明确不包含：

-   压缩。
-   加密。
-   Java Crash Handler。
-   ANR Watchdog。
-   liblog Hook。
-   整机 Logcat 采集。
-   远程上传。

## v0.2.0：压缩与加密（P1）

包含：

-   LZ4 压缩（先完成一种）。
-   AES-GCM 加密。
-   Android Keystore 密钥管理。
-   加密 Frame 格式。
-   解码和导出适配。
-   密钥失效、损坏和解密失败处理。
-   压缩/加密性能基准。

## v0.3.0：异常诊断（P1）

包含：

-   Java UncaughtExceptionHandler。
-   Crash 紧急写入路径。
-   Handler 链式调用。
-   ANR Watchdog。
-   ApplicationExitInfo 采集。
-   API 31+ Native Crash Trace 保存。
-   Crash 与此前日志关联。
-   诊断导出。

## v0.4.0：进程级 Logcat Hook（P1/P2）

包含：

-   API 30+ `__android_log_set_logger()`。
-   默认 Logger 转发。
-   自身日志去重。
-   Hook 冲突说明。
-   Hook 开关和统计。
-   不同 Android 版本测试。

## v0.5.0 实验性系统日志扩展（P2）

系统日志保留为独立可选模块。只有设备平台授权并验证协作来源后，才允许采集限定事件。核心与扩展 AAR 均不声明 `READ_LOGS`。

-   系统日志能力检测。
-   READ_LOGS/用户授权状态处理。
-   OEM/特权应用接入说明。
-   授权后的日志采集。
-   采集范围和敏感信息过滤。
-   设备兼容性测试。

## Future

-   日志远程上传。
-   Web 日志查看器。
-   日志检索与过滤 UI。
-   自动日志打包。
-   网络请求事件关联。
-   用户行为事件关联。
-   Flutter 接入和可选的 Kotlin 便捷扩展。两种 JVM 语言共用的基础 API 属于 P0。
-   桌面端可视化分析工具。

------------------------------------------------------------------------

# 13. 发布与第三方接入

## 13.1 发布形态

首选 Android AAR：

``` gradle
dependencies {
    implementation("GROUP_ID:pebblelog-android:VERSION")
}
```

最终 Maven
坐标需要在仓库所有者和发布命名空间确定后设置，不得在代码中硬编码未经确认的
groupId。

## 13.2 Native 依赖打包

-   AAR 内包含对应 ABI 的 `.so`。
-   明确 `abiFilters`。
-   Native 库使用 `ANDROID_STL=none`，通过 Prefab 或显式 C 头文件接入。对外提供按 Build ID 匹配的符号包，第三方宿主优先支持 `compileSdk 35`。当前使用本地 Maven 验收坐标。[Native 交付决策](../adr/0005-native-delivery.md)
-   发布前检查 AAR 内容、ABI、符号和依赖树。
-   不要求普通 Java 用户手动复制 `.so`。
-   如果发布 Prefab 包，提供可工作的 CMake 示例。

管理层按功能选用依赖。采用 Kotlin 本身不构成引入协程、反射库或其他第三方库的理由。包体积以同一宿主接入 SDK 前后的 Release APK 实测为准，记录 Kotlin 标准库基线、R8 配置及各 ABI 的 Native 库大小。[测试策略](../testing/strategy.md)

## 13.3 版本管理

采用语义化版本：

-   `0.x`：API 仍可能调整。
-   `1.0.0`：核心 API 和文件格式稳定。
-   Patch：修复问题，不破坏兼容。
-   Minor：增加向后兼容能力。
-   Major：允许不兼容变化。

文件格式版本与 SDK 版本独立管理。

## 13.4 文档要求

至少提供：

-   README：项目定位、快速接入、API 示例。
-   Android 接入指南。
-   Native/C++ 接入指南。
-   配置说明。
-   日志文件格式说明。
-   解码与导出说明。
-   隐私和权限说明。
-   兼容性矩阵。
-   性能测试报告。
-   CHANGELOG。
-   License 和第三方依赖声明。

------------------------------------------------------------------------

# 14. 关键技术风险与待验证事项

以下事项必须由 Agent 在实现前或对应阶段完成技术
Spike，不允许仅凭推测直接定案。

  ----------------------------------------------------------------------------------------
  风险                    影响                    验证要求
  ----------------------- ----------------------- ----------------------------------------
  mmap 文件扩展和映射边界 可能触发 SIGBUS         在不同文件大小、磁盘空间下测试

  多线程队列              丢日志、死锁、延迟      压测和线程 Sanitizer（可用时）

  进程强杀                最后批次日志丢失        kill -9 + 重启恢复测试

  Frame 提交协议          半帧被误读              模拟任意写入位置中断

  JNI 字符串编码          Emoji/中文乱码          UTF-16 到 UTF-8 测试

  liblog Hook             与其他 SDK 冲突         多 SDK Hook 场景测试

  Logcat 自身日志重复     重复记录或递归          thread-local bypass 测试

  Keystore 算法支持       低版本无法加密          API 23/26/30 真机/模拟器验证

  加密 Nonce              GCM 安全性              验证同一密钥下绝不复用 Nonce

  Native Crash            进程立即终止            先验证 ApplicationExitInfo 可用范围

  ANR Watchdog            误报                    主线程阻塞、GC、Debugger、后台场景测试

  READ_LOGS               普通 App 无法访问       不以单台设备成功推断普遍可用

  AAR ABI                 宿主崩溃或找不到 so     检查所有目标 ABI 和真实接入

  C++ Runtime             与宿主依赖冲突          检查最终 APK 的 STL/so 依赖
  ----------------------------------------------------------------------------------------

## 14.1 特别注意：mmap 与 SIGBUS

文件映射的长度、文件实际长度和文件扩展时机必须严格一致。

Agent 必须：

-   设计明确的文件预分配策略。
-   正确处理 `ftruncate()` 失败。
-   确认映射范围内文件始终有效。
-   不在文件被截断后继续访问旧映射区域。
-   对磁盘空间耗尽和映射错误进行测试。
-   不得只在正常写入场景验证 mmap。

## 14.2 特别注意：liblog Hook

`__android_log_set_logger()` 是进程级 API。PebbleLog
不拥有整个进程，不能假设其他 SDK 不会修改它。

因此：

-   默认关闭。
-   显式 opt-in。
-   说明互相覆盖风险。
-   不承诺能自动发现并恢复之前的自定义 Logger。
-   公共 JVM API 和 Native C ABI 在 Hook 关闭或发生冲突时仍须正常工作。

## 14.3 特别注意：整机日志访问

Android
官方资料说明，设备日志可能包含用户安装的应用、设备标识和应用活动等信息；`READ_LOGS`
不应被当成普通第三方应用可自由申请的权限。

因此：

-   普通 App 的核心功能不依赖 `READ_LOGS`。
-   不以用户一次性授权流程作为所有设备都支持的保证。
-   OEM/特权应用能力单独验证。
-   没有授权就不采集。
-   不使用 Root 或绕过系统安全限制。

------------------------------------------------------------------------

# 15. Agent 的分阶段实施任务模板

每次开始一个阶段时，Agent 按下面结构执行。

## 15.1 开始阶段前

1.  阅读本文件。
2.  阅读[实施计划](../implementation/plan.md)中的当前阶段、完成状态与阻塞项。
3.  检查仓库实际状态。
4.  确认当前阶段的输入、输出和依赖。
5.  列出本阶段要新增或修改的文件。
6.  对关键技术选择先写 ADR。
7.  给出本阶段测试计划。

## 15.2 实施阶段中

-   一次完成一个小闭环。
-   先实现最小功能，再增加边界处理。
-   每完成一个模块立即构建。
-   不得在没有测试的情况下宣称功能完成。
-   不得为了通过测试而删除关键断言。
-   不得把失败吞掉。
-   不得引入无必要的第三方库。
-   不得修改与当前阶段无关的公共 API。

## 15.3 阶段完成后

输出：

``` text
阶段：
完成内容：
新增/修改文件：
构建结果：
测试结果：
性能数据：
已知问题：
未完成内容：
风险：
下一阶段建议：
```

并更新：

-   [实施计划](../implementation/plan.md)中的验收结果、未完成项与阻塞
-   `CHANGELOG.md`（如果形成用户可见变化）
-   对应 ADR（如果决策发生变化）

## 15.4 第一轮推荐实施顺序

下列模板以工程骨架为起点。H2-02 的既有工程与 Smoke 验收直接复用。V01-01 验证产品 JVM/JNI 接收契约，V01-02 验证混合 Native 宿主交付。执行次序和剩余的 16 KB Smoke 验收以[实施计划](../implementation/plan.md)为准。

**Task 1：工程骨架（H2-02）**

-   复用已提交的 Library、Sample、Gradle/CMake/NDK 配置及三 ABI 构建证据。
-   H2-02 尚待在 16 KB 页设备验证现有 Smoke。产品任务从新的 JVM/JNI 写入契约开始。[H2-02 实际覆盖](../architecture/current.md)

**Task 2：Kotlin 公共门面与 JNI 连通**

-   实现 `PebbleLog.init()`。
-   实现 `dev.pebblelog.Log.d()`，分别从 Java 和 Kotlin 编译调用。
-   JNI 能接收 Tag 和 Message。
-   通过测试队列核验入队状态。单纯的测试输出不能返回 `ACCEPTED`。
-   完成中文、Emoji 和线程测试。

**Task 3：Native 有界队列**

-   实现多生产者队列。
-   单 Writer Thread。
-   队列满策略。
-   统计接收和丢弃数量。
-   完成并发压力测试。

**Task 4：mmap 最小存储**

-   创建文件。
-   写入 Header。
-   写入一个完整 Frame。
-   实现关闭和重启后的扫描。
-   实现最后一个完整 Frame 恢复。
-   加入故障注入测试。

**Task 5：文件轮转和导出**

-   大小轮转。
-   保留策略。
-   文件解码。
-   输出文本/JSONL。
-   Sample 中实现导出按钮或文件分享示例。

**Task 6：Native C API**

-   实现公共头文件。
-   实现 C ABI。
-   Sample 增加 JNI/NDK 调用示例。
-   验证 Java、Kotlin 和 C/C++ 日志进入相同存储体系。

**Task 7：性能基准**

-   与 Android 原生 Log、Xlog、Logan 做同条件测试。
-   记录调用延迟、吞吐、CPU、内存和文件大小。
-   根据数据优化，而不是凭感觉优化。

P0 完成后，再开始压缩、加密、Crash、ANR 和 Hook。

------------------------------------------------------------------------

# 16. 参考项目与官方资料

以下资料用于设计参考和技术核对，不意味着 PebbleLog 必须照搬其实现。

## 16.1 参考日志项目

-   Tencent Mars / Xlog：<https://github.com/Tencent/mars>
-   Mars Android
    接入指南：<https://github.com/Tencent/mars/wiki/Mars-Android-接入指南>
-   Mars Xlog
    自定义扩展：<https://github.com/Tencent/mars/wiki/Mars-自定义扩展>
-   Meituan Logan：<https://github.com/Meituan-Dianping/Logan>
-   Log4a：<https://github.com/pqpo/Log4a>

重点研究：

-   mmap 缓存布局。
-   Frame/Record 结构。
-   异步写入。
-   进程隔离。
-   压缩和加密顺序。
-   文件恢复。
-   日志解码工具。
-   Android AAR 和 Native ABI 集成。

## 16.2 Android 官方资料

-   Android NDK Logging
    API：<https://developer.android.com/ndk/reference/group/logging>
-   Android Logcat 文档：<https://developer.android.com/tools/logcat>
-   ApplicationExitInfo：<https://developer.android.com/reference/android/app/ApplicationExitInfo>
-   Android
    Manifest.permission：<https://developer.android.com/reference/android/Manifest.permission>
-   Android
    日志隐私与信息泄露：<https://developer.android.com/privacy-and-security/risks/log-info-disclosure>
-   AOSP Understanding
    Logging：<https://source.android.com/docs/core/tests/debug/understanding-logging>
-   Android
    设备日志授权说明：<https://support.google.com/android/answer/12986432>

## 16.3 关键技术事实

1.  Android 官方 Logcat 文档说明，语言层日志设施（包括
    `android.util.Log`）最终会调用 liblog 的日志写入接口。
2.  `__android_log_set_logger()` 和 `__android_log_logd_logger()` 从 API
    30 起可用。
3.  `ApplicationExitInfo` 从 API 30 起可用。
4.  `ApplicationExitInfo.getTraceInputStream()` 可用于读取系统保存的诊断
    Trace；API 31 起 Native Crash 可提供 protobuf tombstone
    Trace，但可能返回 null。
5.  `READ_LOGS`
    涉及设备日志隐私和系统限制，不是普通第三方应用的通用权限。

------------------------------------------------------------------------

# 17. 最终产品验收定义

PebbleLog 不以"代码写完"作为完成标准，而以以下结果作为产品完成标准：

-   一个普通 Android 开发者能够在几分钟内完成接入。
-   Java 使用熟悉的静态 Log API，Kotlin 可以直接调用同一组方法。
-   C/C++ 层能直接写入统一日志引擎。
-   高频日志写入不会明显阻塞业务线程。
-   日志保存在应用私有目录，支持轮转和空间控制。
-   进程异常退出后，能够恢复最后一个完整日志批次。
-   开发者可以导出并阅读日志。
-   日志格式有版本，后续升级有兼容策略。
-   压缩、加密、Crash、ANR 等能力可独立启用，不影响核心日志链路。
-   普通第三方应用不需要特殊系统权限即可使用核心功能。
-   所有高级能力都有明确的平台限制和失败状态。
-   有真实设备测试和可重复的性能数据。
-   README、接入文档、Native API 文档和测试报告完整。

**项目最终目标不是堆积功能，而是让 PebbleLog 成为一个开发者愿意长期放进
Android 项目里的小型基础设施。**
