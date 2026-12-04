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
