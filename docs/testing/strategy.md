# PebbleLog Testing Strategy

## 1. Principles

- Test actual behavior, not merely the presence of code.
- Prefer the narrowest test that validates the changed behavior.
- Add regression tests for fixed bugs.
- Keep deterministic tests separate from device-dependent tests.
- Do not claim device coverage from a host unit test.
- Do not commit generated test artifacts by default.

## 2. Result Status

| Status | Meaning |
|---|---|
| `PASS` | Test/command actually ran and passed |
| `FAIL` | Test/command actually ran and failed |
| `BLOCKED` | A required environment prerequisite was missing |
| `SKIPPED` | The test was intentionally not selected |

`BLOCKED` and `SKIPPED` are never equivalent to `PASS`.

## 3. Verification Levels

### fast

- Compile affected modules.
- 运行受影响的 Kotlin 管理层 JVM 单元测试。公共 API 变更须从 Java 和 Kotlin 分别编译调用。
- Run focused Native unit tests where configured.
- Run static checks relevant to the change.

### device

- All relevant fast checks.
- Install and launch the Sample app on a named emulator/device.
- Run relevant instrumentation tests.
- Capture relevant Logcat and test output.
- Report serial, Android API level and ABI.

If no suitable device is connected, device verification is `BLOCKED`.

### full

- All relevant fast and device checks.
- Regression suite.
- mmap recovery/fault-injection tests when storage exists.
- Concurrency and multi-process tests when implemented.
- Compression/encryption tests when implemented.
- Performance checks when the task changes performance-sensitive paths.

Do not report tests for unimplemented features as passing.

在 Windows 设置 `JAVA_HOME` 和 `ANDROID_HOME` 后，可执行：

```powershell
./scripts/verify.ps1 -Level fast
./scripts/verify.ps1 -Level device -Serial emulator-5554
./scripts/verify.ps1 -Level full -Serial @('emulator-5554','emulator-5556')
```

脚本先发现实际 Gradle 任务。fast 构建双语言 Sample 并测试桌面 Parser，JVM 测试按源码存在性记录。device 增加所选设备的 Debug 仪器、JNI Smoke 和 Native 用例。full 增加 R8、contract、Release AAR 三 ABI 的 ELF 和 APK ZIP 对齐。每次生成独立报告，设备缺失会产生可复查的 BLOCKED。对已有运行执行 `./scripts/collect-evidence.ps1 -RunDir <目录>` 可重建 Markdown 与 JSON 索引。

## 4. Evidence Location

Use:

```text
artifacts/
└── test-runs/
    └── <run-id>/
        ├── summary.md
        ├── summary.json
        ├── commands.log
        ├── test-results/
        ├── logcat.txt
        └── screenshots/
```

The `artifacts/` directory is ignored by Git unless the owner explicitly requests a specific artifact to be committed.

## 5. Required Report

```text
Run ID:
Timestamp:
Git state:
Verification level:
Environment:
Device:
Commands:
Build result:
JVM tests / Java and Kotlin callers:
Native tests:
Instrumentation tests:
Overall status:
Evidence paths:
Failures:
Blocked/skipped tests:
Known limitations:
```

## H2-02 的工程验证入口

用仓库 Wrapper 的 `tasks --all` 列出当前任务。分别构建 Library 和 Sample 的 Debug、Release。核对 AAR 中的 `classes.jar`、consumer rules 和三种 ABI 的 `libpebblelog.so`。对 `NativeSmoke` 执行 `javap -p -s -v`，逐项核对 C++ 注册表中的类、静态性和描述符。Java 与 Kotlin 编译结果的 class 主版本均应为 52。

Sample 的同一 Activity 在 Debug 与启用 R8 的 Release 上分别运行。它核对 C++ 报告的 ABI、`sysconf` 与 Android `Os.sysconf` 的页大小、带符号参数的 Kotlin 与 Java 运算结果。安装前确认目标设备，通过指定 Serial 的 ADB 启动 `dev.pebblelog.sample/.MainActivity`，保存本次应用 PID 下的 `PebbleLogSmoke` Logcat 结果。Release 还应核对 R8 mapping、最终合并的 JNI consumer rules 及实际注册调用。

Debug 的设备测试使用 AndroidX Test Runner 1.6.2（Apache-2.0）和 JUnit 4.13.2（EPL-1.0，维护阶段）。两者仅在 `androidTestImplementation` 中声明，测试代码和依赖进入单独的测试 APK。使用经授权的测试设备并保留用户数据，可以分别安装 Debug Sample 及其测试 APK，再按序列号运行 `adb -s <serial> shell am instrument -w dev.pebblelog.sample.test/androidx.test.runner.AndroidJUnitRunner`。[设备端断言](../../pebblelog-sample/src/androidTest/java/dev/pebblelog/sample/NativeSmokeTest.java) · [AndroidX Test 发布记录](https://developer.android.com/jetpack/androidx/releases/test)

## 6. Future PebbleLog Test Areas

As each capability is implemented, add tests for:

- 从 Java 和 Kotlin 调用同一个 `dev.pebblelog.Log`，覆盖日志级别、过滤、静态常量、含 `Throwable` 的重载，以及 Java 侧的 `PebbleLog.Config.Builder`。
- JNI string encoding, Unicode and resource handling.
- Native queue concurrency and saturation.
- mmap file creation, extension and mapping boundaries.
- Frame encoding, commit marker and recovery.
- SIGKILL and process restart recovery.
- File rotation and retention.
- Disk-full and I/O failure handling.
- Compression/decompression.
- AES-GCM authentication and nonce uniqueness.
- Java Crash Handler chaining.
- Watchdog false-positive scenarios.
- ApplicationExitInfo availability by API level.
- liblog Hook forwarding and recursion prevention.
- AAR ABI packaging and real host-app integration.

### Release 宿主验收

工程建立后，用实际 AAR 验证以下两项，并保留构建配置和结果。[语言决策与验收依据](../adr/0001-kotlin-android-layer.md)

- **JNI 与 R8。** 对 AAR 中的 `classes.jar` 执行 `javap -p -s`，按声明类、方法名、JVM 描述符及静态性核对 C++ 注册表和接收参数。宿主仅使用 AAR 随包提供的 JNI 保留规则，启用 R8 压缩和混淆。在设备上启动 Release，验证注册、初始化、写入并读回已知日志。保留 mapping 和运行结果。
- **包体积。** 对同一宿主分别构建未接入和已接入 SDK 的 Release APK。固定工具链、minSdk、ABI、功能开关和 R8 设置，记录宿主是否已使用 Kotlin 标准库。报告两份 APK 的字节数和差值，分别列出 DEX 与各 ABI 的 `.so` 大小。AAR 大小单列。

## 7. Android 页大小兼容验收

验证对象是交付给宿主的 Native 库和最终可安装 APK。记录构建版本、产物名称及 SHA-256，让静态检查和设备结果能追溯到同一构建。[构建基线与已知的 32 位运行库约束](../adr/0002-android-build-baseline-and-page-size.md)

| 检查 | 方法 | PASS 判据 |
|---|---|---|
| ELF 段对齐 | 列出并解包 AAR 与最终 APK（含拆分 APK）的 Native 库。对 `arm64-v8a`、`armeabi-v7a`、`x86_64` 的每个 `.so` 运行指定 NDK 的 `llvm-readelf -lW <so>`，包括第三方预编译库及随包 C++ 运行库 | 三个 ABI 齐全。每个 `PT_LOAD` 的 `p_align` 至少为 `0x4000`，文件偏移和虚拟地址对该对齐值同余。保存库清单及工具输出 |
| APK ZIP 对齐 | 在交付 APK 中检查 `lib/<abi>/*.so` 条目及其压缩方式，对每个含 Native 库的最终 APK 执行 Build Tools 36.0.0 的 `zipalign -c -P 16 -v 4 <apk>`。若交付 AAB，从该 AAB 生成 APK 后检查 | 预期的 Native 库存在、以未压缩方式打包，数据起点按 16 KB 对齐，且 `zipalign` 退出码为 0。缺失或被压缩的条目不能用该命令的成功结果代替验证 |
| 设备页大小及加载 | 分别选用 4 KB 和 16 KB 的真机或模拟器。执行 `adb -s <serial> shell getconf PAGE_SIZE`，安装同一构建的匹配 APK，启动 Sample 并调用 JNI Smoke | 两次分别实测到 `4096` 和 `16384`，两端均成功加载并返回预期值。16 KB 设备使用原生 16 KB 模式验收，不能依靠页大小兼容模式通过 |

静态检查覆盖全部三个 ABI。设备报告按实测组合列出设备、API、ABI、页大小、APK 和 Logcat。最低支持版本 API 23 须有安装与运行覆盖。设备和官方工具的操作依据见 [Android 16 KB 页指南](https://developer.android.com/guide/practices/page-sizes)及 [zipalign 参数](https://developer.android.com/tools/zipalign)。

### mmap 实现后的双设备用例

以下用例在 4 KB 和 16 KB 页环境分别执行。记录运行时 `sysconf(_SC_PAGESIZE)` 或 `getpagesize()` 的值，与同一设备的 `getconf` 比对。

1. 在 Sample 私有目录创建文件并写入已知序列，覆盖页边界前后、非页对齐的逻辑起点和跨窗口写入。扩展文件后读回内容，核对长度、序号和校验值。
2. 触发文件轮转并重开，验证最后一个完整帧和下一文件首帧。覆盖缩短文件及重新映射的边界，检查没有访问失效映射、`SIGBUS` 或数据损坏。
3. 在专用 Sample 写入途中制造异常退出，重启后校验已提交的完整帧和顺序，确认最后一个不完整帧未被接受，再验证能继续追加。保留退出前后的文件、校验结果与 Logcat。

设置 `ANDROID_HOME` 后，可执行 `./tests/native/run-android.ps1 -Serial @('emulator-5554','emulator-5556')`。替换为实际模拟器序列号。脚本采用项目锁定的 NDK/CMake 构建独立 C++ 用例，在选定设备上运行，按 ABI、实际页大小保存日志到 `artifacts/test-runs/native-*`。

### v0.1 已测设备

| 平台 | 已执行内容 | 运行证据编号 |
|---|---|---|
| API 23、29、30、31 的 4 KB x86_64 AVD | 普通应用存储、5 项 Debug、9 项 contract、R8、独立 Native 用例；混合 AAR 宿主以两种方式链接并回读 | `verify-20261204-214658-430-full`、`verify-20261204-215018-511-full`、`verify-20261204-215207-341-full`、`verify-20261204-213126-409-full` |
| API 34 的 4 KB、API 35 的 16 KB AVD | 上述套件及虚拟机间双向传输、回读各自产生的轮转文件 | `cross-pages-97a168d0ab26` |
| API 30 Google APIs x86 的 ARMv7 转译、API 35 的 ARM64 转译 | 分别指定安装 ABI，由实际加载库报告架构，R8 宿主的 C/C++/Java/Kotlin 共写、回读成功 | `V01-12-arm32`、`V01-12-host-20261204-214848-276` |
| 实体 ARM64、OEM 客户设备 | BLOCKED。本次设备范围为电脑模拟器 | 现场兼容性待负责人安排 |

H2 的工程 Smoke 验证库加载。V01-05 起，`full` 同时执行 mmap 跨窗、封存重开、ENOSPC 有效前缀及句柄回收，并在 Debug/R8 冷启动检查 Java/Kotlin 真实入队和同步 Flush。双环境轮转、强杀恢复和交叉读档按各自切片记录。完成 Native 测试构建后，用 `tests/native/cross-pages.ps1 -FourKb <4KB序列号> -SixteenKb <16KB序列号>` 在每端新建轮转段并传至另一端。`tests/native-delivery/verify.ps1 -Product -AllReportedAbis -Serial <模拟器序列号>` 对平台声明支持的产品 ABI 分别安装并启动 R8 宿主，使用实际加载库的 ABI 验证 Java/Kotlin/C/C++ 的共写回读。需要验收时缺少匹配设备或组件记 `BLOCKED`，实测段对齐、打包、加载或数据校验不合格记 `FAIL`。三层均有通过证据后才能将完整页面兼容性标为 `PASS`。

### Native 内存专项

`python tests/native/sanitize.py --serial emulator-5572 --serial emulator-5574` 用固定 NDK 给测试目标及 LZ4 加上 ASan/UBSan。每种页面环境运行队列、策略、mmap、轮转、预算、故障恢复和解析用例。解析器还对固定种子的 24,000 个 v1/v2 样本核对整段与增量校验的记录和停止偏移。运行目录保留每个二进制的 SHA-256 和原始输出。

### 收敛候选长稳

`python tests/soak/run.py --offline --default emulator-5572 --encrypted emulator-5574` 使用两个独立 R8 测试宿主，产品收敛默认各实写 3,600 秒。正式发布前在候选版本上显式加 `--seconds 86400`，每种配置分别实写 24 小时。同一 PID 每半小时检查一次该时段的准入、顺序、同步和回读，并记录调用 p50/p95/p99、进程 CPU、Native 堆、fd 和磁盘峰值。结束后强停并换进程回读最后一个屏障。可用 `--seconds 20 --window 10` 检查脚本，也可附加 `--restart-windows` 覆盖反复重启。以逐窗口实际时长、接收与回读计数以及强停后新进程的结果验收。标准运行结束后汇总到 `complete.json`。实体 ARM64/OEM 仍单独签收。

### v0.5 分层验证

`./scripts/verify.ps1 -Level full -Serial <serial>` 构建核心、Sample、实验系统模块、加密取件模块和桌面工具，按已有源集运行 JVM 用例，并检查三份 Release AAR 的清单。授权用例独立执行，避免为普通 Sample 添加设备日志权限。专用测试 AVD 中的两个合成应用按不同 UID 实际读写，普通模拟器仅执行拒绝路径。[复验命令与覆盖表](../engineering/V05_SYSTEM_LOGS.md)
