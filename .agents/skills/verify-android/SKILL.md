---
name: verify-android
description: >
  Build, test and validate PebbleLog Android, Java, JNI and Native C++
  changes. Use after implementation, when diagnosing build/test failures,
  or when the owner explicitly requests project verification.
---

# Verify Android and Native Changes

## Goal

Produce truthful, reproducible evidence that the changed behavior builds and works in the available environment. This Skill verifies; it does not independently expand implementation scope.

## 1. Inspect the Environment

- Inspect repository structure and actual Gradle wrapper/build files.
- Check Java/JDK, Gradle Wrapper, Android SDK, NDK, CMake and ADB availability as relevant.
- Check connected devices with `adb devices -l` when device tests are required.
- Record device serial, Android API level and ABI for device runs.
- Do not assume the repository has an Android project until it exists.

## 2. Select Verification Level

Use the narrowest level that provides meaningful coverage:

- **fast:** compile affected modules and run focused unit/native tests.
- **device:** fast checks plus install/sample/instrumentation checks on a named device.
- **full:** all relevant unit, native, instrumentation, recovery, concurrency and regression tests available for the current implementation phase.

The exact Gradle tasks must be discovered from the actual project. Do not invent task names.

Prefer repository scripts such as `scripts/verify.ps1` when they exist. If they do not exist, inspect the build files and run the verified underlying commands. Do not create a large test framework merely to run one task.

## 3. Run Checks

As applicable:

1. Java/Kotlin compilation.
2. Android library/AAR build.
3. Java unit tests.
4. Native C++ unit tests.
5. Android Lint/static checks.
6. Sample app build and installation.
7. Instrumentation/device tests.
8. mmap persistence/recovery tests.
9. Multi-thread and multi-process tests.
10. Compression/encryption tests when those features exist.
11. Regression tests relevant to changed modules.

Do not run tests for features that have not been implemented and report them as passed.

## 4. Device Rules

- A device test requires a connected and usable device/emulator.
- If no device is available, report `BLOCKED` and state the missing prerequisite.
- Do not silently substitute a unit test for an instrumentation test.
- Do not claim real-device behavior from emulator-only evidence.
- Do not kill, clear data from, or modify a user's device/app unless the test plan explicitly authorizes it.
- Use a dedicated sample/test application and test data where possible.

## 5. Result Classification

Every check must be classified:

- `PASS`: command/test ran and passed.
- `FAIL`: command/test ran and failed.
- `BLOCKED`: could not run because an environment prerequisite was missing.
- `SKIPPED`: deliberately not selected by the verification level.

Never use PASS for BLOCKED or SKIPPED checks.

## 6. Failure Handling

- Capture the exact command, exit code and relevant output.
- Read the failure rather than guessing from the final Gradle summary.
- Separate environment failures from product-code failures.
- Provide the smallest reproducible failure and likely affected module.
- Do not edit production code as part of verification unless the owner explicitly asks for a fix; return the evidence to `implement-slice`.
- Do not delete or weaken assertions.
- Stop after three fix-and-retest cycles for the same unresolved issue.

## 7. Evidence

When test infrastructure exists, save reports under `artifacts/test-runs/<run-id>/` (this directory is ignored by Git).

A report should include:

- Run ID and timestamp.
- Git commit or working-tree state.
- Verification level.
- Device details, if applicable.
- Commands and exit codes.
- PASS/FAIL/BLOCKED/SKIPPED summary.
- Test report paths.
- Relevant Logcat excerpt or screenshot paths.
- Known limitations.

Do not commit generated test artifacts unless the owner explicitly asks.

## 8. Final Report

```text
Verification level:
Environment:
Build:
Java tests:
Native tests:
Device/instrumentation tests:
Regression tests:
Overall result:
Evidence:
Failures/blockers:
Tests not run:
```

A device or full verification level is not complete if required checks are BLOCKED.
