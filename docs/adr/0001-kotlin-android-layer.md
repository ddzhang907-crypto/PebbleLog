# ADR-0001 Android 管理层采用 Kotlin

- 状态：Accepted
- 日期：2026-12-04
- 决策人：PebbleLog 项目负责人（TASK-ARCH-001）

## 背景与选择

PebbleLog 需要同时服务已有 Java 应用和 Kotlin 应用。Android 工程尚未建立，可以在首次发布前确定管理层实现语言。日志入口是否便于 Java 调用、公共签名能否长期维护，是本次选择的主要依据。

| 备选方案 | 取舍 |
|---|---|
| Java 管理层 | Java 静态 API 易于表达，管理层无需 Kotlin 编译器。选择此方案意味着配置、导出和异常采集仍由 Java 实现。 |
| Java 管理层加 Kotlin Wrapper | 可为 Kotlin 调用方增加便捷写法，但要同时维护 Java 实现与包装层的签名、默认值和测试。 |
| Kotlin 管理层，共用 JVM API（采用） | 配置、生命周期、导出和诊断各有一份实现，可在 Kotlin 类型中表达空值约束。代价是需要分别验证两种语言看到的 API，并评估 Kotlin 标准库对宿主的影响。 |

## 决策与边界

`Log`、`PebbleLog`、`Config`、`Exporter` 和 Crash/ANR Collector 的 Android 逻辑使用 Kotlin。JNI 入口也由 Kotlin 声明，C++17 实现 Native 方法与日志引擎。NDK 调用方继续走公共 C ABI。Java 和 Kotlin 调用公共门面时，记录均沿用 `JAVA` 来源值。队列、写线程、mmap 格式和恢复协议沿用既有设计。[产品需求与技术设计](../product/PRD_Architecture_Baseline_v1.0.md)

两种语言共用 `dev.pebblelog.Log`。用命名 `object` 和 `@JvmStatic` 暴露 `d/i/w/e` 等静态方法，以 `const val` 暴露 `Log.DEBUG` 等优先级。显式保留常用重载、`Throwable` 重载、Java Builder 和单抽象方法回调。Java 用户可以继续写 `Log.e(tag, message, error)`。评审以 Java 可见的签名为准，逐项核对默认参数或 `@JvmOverloads` 产生的重载。[Kotlin 与 Java 互操作](https://kotlinlang.org/docs/java-to-kotlin-interop.html)

Gradle 脚本可使用 Groovy DSL 或 Kotlin DSL。基础 API 使用普通 JVM 类型，采用 Kotlin 本身不构成引入协程、反射库或第三方依赖的理由。

## 验证与迁移

1. **调用兼容性。** 首个 AAR 须由 Java 与 Kotlin 调用方分别编译、运行，覆盖静态日志方法、常量、带异常的重载及初始化。仓库目前没有需要迁移的 Android 实现。
2. **JNI 与 R8。** 在命名桥接类中声明 `external` 方法。用 `javap -p -s` 核对类名、方法名、描述符和静态性，再对照 C++ 在 `JNI_OnLoad` 中使用的 `RegisterNatives` 注册表。AAR 内附定向 consumer rules，保留按名查找的桥接类、方法及签名类型。在启用 R8 的宿主 Release 中验证加载、初始化、写入和回读。[Android JNI 指南](https://developer.android.com/ndk/guides/jni-tips) · [Android 库的 R8 规则](https://developer.android.com/topic/performance/app-optimization/library-optimization)
3. **包体积。** APK 增量取决于宿主已有依赖、R8 裁剪结果和各 ABI 的 Native 库，目前没有测量值。使用相同工具链、ABI 和优化配置，对比同一宿主接入前后的 Release APK，注明宿主是否已有 Kotlin 标准库，分别记录 APK 总增量、DEX 和 `.so` 大小。[测试策略](../testing/strategy.md) · [APK Analyzer](https://developer.android.com/studio/debug/apk-analyzer)
