# ADR-0002 Android 构建基线、最低 API 与页面兼容性

- 状态：Accepted
- 日期：2026-12-04
- 决策人：PebbleLog 项目负责人（TASK-H2-01）

## 决策

从首个 Android 工程起，开发机和 CI 使用同一套构建配置。JDK 23 运行 Gradle Wrapper 9.6.0，AGP 9.4.1 提供 Built-in Kotlin 2.2.10，Java 与 Kotlin 均输出 JVM 1.8 字节码。构建脚本采用 Groovy DSL。Kotlin 管理层、Java/Kotlin 共用 API 及 C++17 引擎沿用已有语言决策。[版本矩阵与恢复步骤](../engineering/DEVELOPMENT_ENVIRONMENT.md) · [ADR-0001](0001-kotlin-android-layer.md)

Android 最低支持 API 23，使用 API 37.0 编译，目标 API 为 37。固定 Build Tools 36.0.0、NDK 29.0.14206865 和 CMake 3.22.1，交付 ABI 为 `arm64-v8a`、`armeabi-v7a`、`x86_64`。

4 KB 与 16 KB 系统页都在支持范围内。三个 ABI 的所有交付 `.so` 必须通过 16 KB ELF 段对齐检查，最终 APK 还须通过 Native 库的 ZIP 对齐检查。mmap 使用实际页大小，存储验收必须在两种页大小上覆盖写入、轮转及异常恢复。[产品要求](../product/PRD_Architecture_Baseline_v1.0.md) · [测试策略](../testing/strategy.md)

H2-02 开始时，项目负责人批准将 H2-01 选定的编译平台 37.2 调整为本机已装的 37.0（API 37，minor 0）。Platform Tools 37.0.1 提供 ADB，该组件独立于编译平台。

## 取舍

- 逐机跟随本地 Gradle、插件或默认 NDK 会使开发机与 CI 选到不同的编译器和链接器。仓库固定版本，代价是每次升级都要重新验证宿主构建和设备矩阵。
- 将最低版本从 API 21 提升到 23 缩小了必须维护的 Android 平台范围。API 21/22 宿主无法接入此基线。保留 32 位 ARM 以覆盖 `armeabi-v7a` 宿主，同时承担该 ABI 的产物和设备测试成本。
- 单看编译成功无法发现第三方库的段对齐、APK 内的偏移或运行时映射越界。三项分别留证，任何一项缺失都不能宣告端到端兼容。

## 已知约束与验证

在指定的 r29 包中，用 `llvm-readelf -lW` 检查 `sysroot/usr/lib/<triple>/libc++_shared.so`，读到的三个 `PT_LOAD` 段如下。这次 H2-01 检查的对象是 NDK 随附文件。

| ABI | NDK 目标目录 `<triple>` | 各 LOAD 段的 `p_align` |
|---|---|---|
| `arm64-v8a` | `aarch64-linux-android` | `0x4000`、`0x4000`、`0x4000` |
| `armeabi-v7a` | `arm-linux-androideabi` | `0x1000`、`0x1000`、`0x1000` |
| `x86_64` | `x86_64-linux-android` | `0x4000`、`0x4000`、`0x4000` |

`armeabi-v7a` 的该共享运行库原样交付会违反本项目的 16 KB 要求。H2-02 应检查最终 APK 的随包库清单及各库的 `DT_NEEDED`。若最小 JNI Smoke 无需共享 C++ 运行库，可避免引入该依赖。若确需动态运行库，应评估由同版工具链重建、兼容宿主且经验证的 16 KB 版本。变更运行库分发策略前提交影响分析并取得批准。[Android NDK 的 C++ 运行库与分发约束](https://developer.android.com/ndk/guides/cpp-support)

自建 `.so` 同样逐段复验。若其默认对齐不足，可在对应链接目标上评估 `-Wl,-z,max-page-size=16384` 并复查最终 ELF。重新链接消费方无法改变已编译依赖自身的段布局。三个 ABI 适用同一验收标准。[Android 页大小与链接设置](https://developer.android.com/guide/practices/page-sizes)
