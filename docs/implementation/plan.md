# PebbleLog Implementation Plan

> H0 已完成，初始化提交为 `7c5a1dc`。[验收记录](../engineering/H0_ACCEPTANCE.md)\
> This plan is intentionally incremental. Do not implement all phases in one task.

## H0 — Repository and Ruler Bootstrap

**Goal:** Make the empty repository ready for Codex-guided development.

Tasks:

- [x] Add `.ruler/AGENTS.md`.
- [x] Add `.ruler/ruler.toml`.
- [x] Add the four source Skills under `.ruler/skills/`.
- [x] Add `docs/engineering/AI_HARNESS.md`.
- [x] Add current-architecture placeholder.
- [x] Add ADR and testing conventions.
- [x] Install/use the pinned Ruler version.
- [x] Run Ruler dry-run and inspect planned output.
- [x] Apply Ruler for Codex.
- [x] Verify root `AGENTS.md` and all four `.agents/skills/*/SKILL.md`.
- [x] Run Ruler a second time and check for unexpected drift.
- [x] Review Git diff and prepare one Harness bootstrap commit.

**Acceptance:**

- Codex reads the generated root `AGENTS.md`.
- Codex discovers the four Skills.
- Generated files are tracked by Git.
- Existing README is preserved.
- No Android product module has been created prematurely.

## H1 — Validate the Human-in-the-Loop Workflow

**Goal:** Prove the task lifecycle before building the Android SDK.

Tasks:

- [x] Ask Codex to inspect the repository and summarize its current state.
- [x] Ask Codex to prepare a small documentation-only task plan.
- [x] Verify that it checks Git status before edits.
- [x] Verify that it reports documentation impact.
- [x] Verify that `prepare-commit` stages only explicit task files.
- [x] Verify that it waits for explicit approval before `git commit`.

**Acceptance:**

A task can move from READY through REVIEW_READY and COMMIT_PREPARED without an unapproved commit.

H1 已通过验收，README 任务提交为 `c9f948d`。[H1 验收报告](../engineering/H1_ACCEPTANCE.md)

## H2 — Android Build and Device Environment

**Goal:** Establish a reproducible Android/NDK test environment.

Do not implement scripts until the actual project structure and build tasks exist.

Tasks:

- [x] H2-01 确定 Android 工具链、最低 API 23、Groovy DSL 和三个目标 ABI，制定多电脑恢复步骤及 4 KB / 16 KB 页验收规范。[开发环境](../engineering/DEVELOPMENT_ENVIRONMENT.md) · [ADR-0002](../adr/0002-android-build-baseline-and-page-size.md)
- [ ] H2-02 建立 Android 工程并验证双页大小设备上的 JNI 加载。[当前架构与实测覆盖](../architecture/current.md)
  - [x] Gradle Wrapper、Kotlin Library、Sample 与 C++17 JNI Smoke 已落地，Debug/Release AAR 和 APK 构建通过。按批准的 API 37.0 编译，minSdk 23、targetSdk 37。
  - [x] Java/Kotlin 字节码、静态 JNI 签名、三个 ABI 的 ELF 与最终 APK ZIP 对齐均已核实。4 KB 真机通过 Debug、R8 Release 和两条 Instrumentation 用例。
  - [ ] 在实测 `getconf PAGE_SIZE` 为 16384 的设备上运行相同构建，留存 JNI 加载和运算结果。当前状态为 `BLOCKED`。
- [ ] H2-03 创建 `scripts/doctor.ps1`，核对指定版本、SDK 组件、ADB 设备和实际页大小，报告缺项。
- [ ] H2-04 创建 `scripts/run-sample.ps1`，按设备序列号安装、启动 Sample，保留运行结果和 Logcat。
- [ ] H2-05 创建 `scripts/verify.ps1` 和 `scripts/collect-evidence.ps1`，从工程发现真实任务，支持 fast/device/full，将构建、测试和设备证据归档到 `artifacts/test-runs/<run-id>/`。

H2 的 Native Smoke 验证库加载。mmap 创建、写入、轮转和异常恢复在存储引擎实现后分别用 4 KB 和 16 KB 设备验收。[页面兼容测试方法](../testing/strategy.md)

## H3 — Architecture Documentation Loop

**Goal:** Validate that current architecture docs evolve with implementation, not with every line change.

Tasks:

- [ ] Implement the first real module.
- [ ] Update `docs/architecture/current.md` in the same task.
- [ ] Add/update a Mermaid diagram only if the implemented structure warrants it.
- [ ] Add an ADR only for an approved consequential decision.
- [ ] Test a local bug fix that should produce `Documentation impact: NONE`.

## H4 — Optional CI

**Goal:** Reuse proven local checks in CI.

Only after local scripts are stable:

- [ ] Add Ruler generated-file drift check.
- [ ] Add Android build/test workflow.
- [ ] Add artifact upload for test reports.
- [ ] Keep secrets and signing credentials out of the repository.
- [ ] Do not add automatic release/publish.

## Product Development

After H0/H1, use the product roadmap in:

`docs/product/PRD_Architecture_Baseline_v1.0.md`

Start with the v0.1 vertical slice. Do not implement v0.2+ features until the current phase is accepted.

v0.1 首条日志链路采用 Kotlin 管理层和 JNI 声明、C++17 Native 引擎。验收时分别编译 Java 与 Kotlin 调用方，在启用 R8 的 Release 宿主中验证 JNI 注册和写入回读，并测量接入前后的 APK 体积。[语言决策](../adr/0001-kotlin-android-layer.md) · [测试策略](../testing/strategy.md)
