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
- Run focused Java unit tests.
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
Java tests:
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

- Java Log API compatibility and filtering.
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
