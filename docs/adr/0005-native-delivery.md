# ADR-0005 Native AAR 的运行库与 CMake 消费方式

- 状态：Accepted
- 日期：2026-12-04
- 决策依据：V01-02 混合宿主实验，依 v0.5 任务授权裁决。

## 决策

产品 Native 库使用 `ANDROID_STL=none`。只通过 C 类型传递数据，分配与释放由同一侧完成。为 V01-08 的正式 C 入口选择 Prefab 分发头文件和库；显式 CMake 接入可从同一 AAR 提取公开头文件及对应 ABI 的 JNI 库。已有 Java/Kotlin 调用方只依赖 AAR。

## 对照实验

在仓库根目录激活项目 JDK/SDK 后运行 `.\tests\native-delivery\verify.ps1 -Serial <测试模拟器序列号>`。测试工程仅在 `-PpebblelogDeliveryEvaluation` 下加入构建。候选 AAR 编译实际 Kotlin/JNI 产品源码，另外导出一个测试 C 函数。独立 Release/R8 宿主有自己的 C++ 共享库，在该库内分配长字符串，由 C 翻译单元调用 AAR，再回到 Java 校验结果。宿主从二进制 AAR 构建。测试符号只存在于候选包。

| SDK 运行库 | Prefab | 显式 CMake | 三 ABI 最终 APK |
|---|---|---|---|
| 无 STL | 成功 | 成功 | 库无重复。ELF 与未压缩 ZIP 条目均达到 16 KB 对齐。SDK 依赖系统 libc、libm、libdl。 |
| 静态 libc++ | Prefab 明确拒绝已静态链接 STL 的共享库配合使用 STL 的宿主 | 成功 | 显式接入的 ELF、ZIP 对齐通过，SDK 将使用的运行库代码带入 AAR。 |
| 共享 libc++ | 成功 | 成功 | 宿主匹配同一 NDK 共享运行库时，三个 ABI 均只打包一份。r29 的 32 位 ARM `libc++_shared.so` 的 LOAD 对齐小于 16 KB，ZIP 对齐通过。 |

同一套 Kotlin 依赖与 R8 开关下，无 STL 方案相对静态 STL 宿主空包约增 **45 KiB**。显式链接静态 STL 候选约增 **577 KiB**。共享方案在已经携带同一份运行库的宿主上约增 **43 KiB**，该宿主空包自身约 **3.63 MiB**。数值含实验探针和 ZIP 对齐填充。最终产品接入体积由 V01-13 重测。

## 产品 C ABI v1

宿主启用 Prefab 后调用 `find_package(pebblelog-android REQUIRED CONFIG)`，链接 `pebblelog-android::pebblelog`，包含 `<pebblelog/log.h>`。也可从同一 AAR 取公开头文件与当前 ABI 的 `jni/<abi>/libpebblelog.so`。`pb_log_abi_version()` 返回 1。字符串入口接收 UTF-8，`pb_log_write_bytes` 支持内嵌 NUL；入队后宿主可立即复用缓冲区。`PB_LOGI` 等宏默认只记录 Tag 和正文，定义 `PEBBLELOG_INCLUDE_LOCATION` 时附加源文件基名和行号。整数接收码与 JVM 高级门面 `LogAdmission` 一致。

`tests/native-delivery/verify.ps1 -Product -Serial <模拟器序列号>` 从正式 Release AAR 构建独立 R8 宿主，分别验证两种导入方式、Java/Kotlin/C/C++ 共写回读、三 ABI 符号表和打包对齐。

## 边界与复验

x86_64 模拟器实际共加载，无 STL 胜出方案在 4 KB 和 16 KB 上均执行过跨库调用。32 位与 64 位 ARM 此片取得三 ABI 的编译、链接、符号和打包证据。运行库类型、公开 C 接口或交付依赖变化时重跑矩阵。若未来必须引入 STL，重新评估 ABI 隔离、宿主冲突与包体代价。[运行库限制](0002-android-build-baseline-and-page-size.md) · [执行台账](../../artifacts/v0.5/execution.md)
