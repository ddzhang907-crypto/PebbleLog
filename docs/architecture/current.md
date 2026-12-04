# PebbleLog 当前架构

当前工程包含 Android Library 与 Sample。可执行的 Native 链路只提供构建信息、运行时系统页大小和整数运算，用于验证工具链。正式日志 API、队列、mmap 存储、诊断与导出仍在[产品规划](../product/PRD_Architecture_Baseline_v1.0.md)中。

## 模块与构建产物

| 模块 | 职责 | 入口 |
|---|---|---|
| `pebblelog-android` | AGP 编译 Kotlin，调用 CMake/NDK 生成各个 ABI 的 `libpebblelog.so`，把 JVM 类、Native 库及 JNI consumer rules 一起交付到 AAR | [Library 配置](../../pebblelog-android/build.gradle) · [CMake 目标](../../pebblelog-android/src/main/cpp/CMakeLists.txt) |
| `pebblelog-sample` | Kotlin Activity 和 Java 调用方依赖本地 Library，将结果显示在屏幕上并写到 `PebbleLogSmoke` Logcat 标签。Release 启用 R8，使用本机调试签名供设备验收 | [Sample 配置](../../pebblelog-sample/build.gradle) · [Activity](../../pebblelog-sample/src/main/kotlin/dev/pebblelog/sample/MainActivity.kt) |

```mermaid
flowchart LR
    Activity["Sample · Kotlin Activity"] --> Smoke["Library · NativeSmoke 静态方法"]
    Activity --> Java["Sample · JavaInteropProbe"]
    Java --> Smoke
    Smoke -->|"loadLibrary / JNI"| Native["libpebblelog.so · C++17"]
    Native -->|"sysconf"| Kernel["系统页大小"]
```

首次访问 `NativeSmoke` 时，Kotlin 加载 `pebblelog`。`JNI_OnLoad` 通过固定类名找到桥接类，并用 `RegisterNatives` 注册三个静态方法。`buildInfo()` 返回编译时 ABI，`pageSize()` 读取 `sysconf(_SC_PAGESIZE)`，`subtract(int, int)` 在 64 位有符号范围内返回差值。Java 和 Kotlin 访问相同的 JVM 入口。JNI consumer rules 随 Library 分发。[Kotlin 声明](../../pebblelog-android/src/main/kotlin/dev/pebblelog/internal/NativeSmoke.kt) · [C++ 注册表](../../pebblelog-android/src/main/cpp/native_smoke.cpp) · [Consumer rules](../../pebblelog-android/consumer-rules.pro)

Smoke 仅依赖 JNI 和系统 C 接口，CMake 使用 `ANDROID_STL=none` 且关闭 C++ 异常与 RTTI。`c++_shared` 会把共享运行库及其 ABI 兼容责任带入宿主，r29 随附的 32 位 ARM 版本也未达到项目对齐要求。`c++_static` 会把所用运行库代码链接进每个使用它的共享库，多个库间传递 STL 对象、异常或内存所有权需要额外约束。本切片无需两者。引擎未来开始使用 STL 时再按实际宿主依赖和体积复核。[构建基线与运行库约束](../adr/0002-android-build-baseline-and-page-size.md)

## H2-02 实测覆盖

| 对象 | 结果 | 实际证据 |
|---|---|---|
| Debug / Release AAR 和 Sample APK | PASS | 四份产物均包含 `arm64-v8a`、`armeabi-v7a`、`x86_64` 的 `libpebblelog.so`。全部 12 个库条目的 `PT_LOAD` 对齐值均为 `0x4000`，动态依赖为系统 `libc.so`、`libm.so`、`libdl.so` |
| APK ZIP 对齐 | PASS | Debug、Release 中的三个库均未压缩，ZIP 数据起点均为 16 KB 的倍数。两个最终 APK 均通过 Build Tools 36.0.0 的 `zipalign -c -P 16 -v 4` |
| 4 KB 真机 | PASS | Android 14 / API 34 的 32 位 ARM 设备上，`getconf PAGE_SIZE` 与 JNI 均返回 4096。Debug 和 R8 Release 均成功注册、加载并返回预期结果，两条 Debug Instrumentation 断言用例通过 |
| 16 KB 设备 | BLOCKED | 本次没有 16 KB 真机或 AVD。64 位 ARM 和 x86_64 本次覆盖到产物检查，两者均无设备运行记录 |
| mmap 运行测试 | SKIPPED | 待存储引擎实现后，在 4 KB 和 16 KB 设备执行写入、轮转及恢复测试 |

本次运行编号为 `H2-02-20261204-145511`。复验步骤见[测试策略](../testing/strategy.md)。
