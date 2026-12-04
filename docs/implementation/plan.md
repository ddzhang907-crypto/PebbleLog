# PebbleLog Implementation Plan

> v0.5 功能切片已在 `delivery/v0.5` 交付至 `bbf203b`。产品收敛在 `delivery/v0.5-convergence` 逐项验证和提交，负责人已批准收敛完成后将两个分支的工作合入 `main`。正式发布单独验收。[执行台账](../../artifacts/v0.5/execution.md)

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
- [x] H2-02 建立 Android 工程并验证双页大小设备上的 JNI 加载。[当前架构与实测覆盖](../architecture/current.md)
  - [x] Gradle Wrapper、Kotlin Library、Sample 与 C++17 JNI Smoke 已落地，Debug/Release AAR 和 APK 构建通过。按批准的 API 37.0 编译，minSdk 23、targetSdk 37。
  - [x] Java/Kotlin 字节码、静态 JNI 签名、三个 ABI 的 ELF 与最终 APK ZIP 对齐均已核实。4 KB 真机通过 Debug、R8 Release 和两条 Instrumentation 用例。
  - [x] 在 API 35 的 16 KB AVD 和 API 34 的 4 KB AVD 安装同一套 Debug、R8 Release 产物。实测页大小、JNI 加载、运算及 Debug 设备用例均已通过。
- [x] H2-03 创建 `scripts/doctor.ps1`，核对指定版本、SDK 组件、ADB 设备和实际页大小，报告缺项。
- [x] H2-04 创建 `scripts/run-sample.ps1`，按设备序列号安装、启动 Sample，保留运行结果和 Logcat。
- [x] H2-05 创建 `scripts/verify.ps1` 和 `scripts/collect-evidence.ps1`，从工程发现真实任务，支持 fast/device/full，将构建、测试和设备证据归档到 `artifacts/test-runs/<run-id>/`。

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

## 产品开发 — v0.1 核心日志引擎

目标是让 Java、Kotlin、C/C++ 宿主写出的本地日志在异常重开后可读、可导出。接收、背压、Flush 和存储读取契约已获批准。14 个产品切片中，V01-01 与 V01-02 已完成 JVM/JNI 入口和 Native 交付选型验收。每次只执行一个可独立验收的切片。v0.2 的压缩和加密另行立项。[目标架构](../architecture/v0.1-design.md) · [ADR-0003](../adr/0003-v01-ingress-and-writer.md) · [ADR-0004](../adr/0004-v01-storage-and-recovery.md) · [PRD 第 11、12、15 节](../product/PRD_Architecture_Baseline_v1.0.md)

### H2-02 与首批产品任务的分工

| 任务 | 验证对象与边界 |
|---|---|
| H2-02 工程 Smoke | `38a44e8` 已交付 Wrapper、Library、Sample、CMake 与 `NativeSmoke`。构建、三 ABI 产物对齐及 4 KB 设备均有证据。4 KB、16 KB 模拟器已运行同一 Smoke 构建。[当前架构](../architecture/current.md) |
| V01-01 产品 JVM/JNI 契约 | 在已有模块中验证新的 `PebbleLog.init`、`Log.d`、产品 `NativeBridge` 及接收结果。直接复用工程和 Smoke 基线，三项已有 Smoke 方法不重复实现。 |
| V01-02 Native 交付评估 | 在已有 AAR 基础上引入含其他独立 Native 库的测试宿主，收集运行库共存和包消费证据。H2-02 的单库加载不能替代该项评估。 |

### 第一条可回读的日志

| 任务 | 前置条件 | 交付与验收 |
|---|---|---|
| [x] V01-01　Kotlin 门面到产品 JNI | H2-02 已归档的工程骨架、ADR-0003 | 已用 `javap`、4 KB 真机及 R8 Release 验证双语言入口、实际注册表和错误返回。契约测试逐字节回读 Tag、正文和来源，覆盖 Unicode、无效参数、截断、并发和满队列拒绝。普通构建报告未就绪或不可用。正式产品 FIFO 归 V01-03。[实际调用链与验收](../architecture/current.md#v01-01-产品入口) |
| [x] V01-02　混合 Native 宿主交付评估 | H2-02 已归档的 AAR 和 ABI 基线、ADR-0002 | 共加载宿主已有 C++ 共享库和候选 AAR。分别比较无 STL、静态、共享运行库，以及 Prefab 和显式头文件/CMake 接入。核对实际编译、链接、调用、三 ABI 的 `DT_NEEDED` 与导出符号、重复打包、ELF/APK 对齐和 Release 体积差。已据矩阵选择无 STL 与 Prefab，保留显式接入方法。[ADR-0005](../adr/0005-native-delivery.md) |
| [x] V01-03　单 FIFO、Writer 与背压 | V01-02 的运行库评估、ADR-0003 | 多生产者和单 Writer 下分别耗尽普通记录数和字节数额度。交错投递 INFO、WARN、DEBUG、ERROR，验证 WARN 及以上能使用预留、绝对满载返回 `QUEUE_FULL`，所有 `ACCEPTED` 序号保持 FIFO。覆盖 Writer 异常，并按下表验证并发入队和控制槽饱和。 |
| [x] V01-04　版本化 Frame 和可移植 C++ Parser | ADR-0004，定稿 v1 字段与校验字节样本 | Writer 使用 64 KiB 批次目标。测试 64 KiB 两侧、128 KiB、256 KiB 及超限 Emoji，核对单记录大帧、UTF-8 字符边界和截断标志。桌面与 Android 使用同一 Parser 读固定样本，校验未知版本、伪造长度、半帧、中段损坏及最后完整偏移。 |
| [x] V01-05　单进程写入、重开和回读 | V01-01、03、04，验证空间预留及映射方案 | 将真实 Writer 接到应用私有目录的 mmap 段。Java、Kotlin 各写一条已知日志，关闭重开后以共享 Parser 逐字段比对。验证跨窗、大记录、扩展失败和资源释放，调用线程无磁盘写入。 |

V01-05 是首个产品垂直切片的验收点。此前的 JNI 测试接收端、内存 Writer 测试和格式样本各有独立用途，产品持久化以真实文件回读为证据。

### 完成写入与回捞链路

| 任务 | 前置条件 | 交付与验收 |
|---|---|---|
| [x] V01-06　队列 Barrier、受控关闭与故障恢复（跨段已在 V01-09 联验） | V01-05、ADR-0003/0004 | 在同一 FIFO 插入 `Barrier(N)`，区分已入队、已写入映射、已提交完整帧和已完成同步。按下表验证跨段同步、超时和 Writer 自调用。覆盖并发关闭、逐字节截断、ENOSPC、强杀及重启后的有效前缀。 |
| [x] V01-07　完整 JVM 门面、级别/Tag 过滤与 Logcat | V01-05、ADR-0003 | 补齐 PRD 静态重载、级别常量、状态统计和配置。覆盖双语言、Throwable、前缀与精确匹配、Logcat 开关和降级状态。用合成标记核对宿主处理的输入与输出，记录 v0.1 的隐私限制。Logcat 输出失败不能阻止持久化。 |
| [x] V01-08　外部宿主 C ABI | V01-05、07，V01-02 的交付方案获批 | 独立 C、C++ 消费方从交付物编译链接，经 `<pebblelog/log.h>` 写入，与 JVM 使用同一接收码表并回读同一文件。核对三 ABI 的符号、版本查询、输入寿命及错误转换。公共接口不含 STL，C++ 异常不越过 C ABI。 |
| [x] V01-09　轮转、保留与多进程隔离 | V01-06、ADR-0004 | 两个进程在各自目录中由独立 Writer 轮转，覆盖重启/PID 复用、超配额及过期清理。在真实轮转前后各写一条，验证同进程同步 Flush 覆盖旧段，旧段同步失败时返回失败。待同步段、活跃段、其他进程及宿主文件均受保护。 |
| [x] V01-10　SDK 只读导出与 Sample | V01-07、09、共享 C++ Parser | 后台全量或按时间、进程、文件导出。并发写两进程，确认其他进程仅封存段进入结果，活跃、损坏或消失的段有遗漏原因和已知范围，未知范围如实记录。比对原文件、解析结果和输出，核对主线程响应及导出文件清理。 |
| [x] V01-11　桌面 CLI | V01-04 的可移植 C++ Parser | 桌面命令行调用与恢复器、SDK 导出器同源的 Parser，输出文本或 JSONL。共用正常、大帧、截断、未知版本与损坏样本，比对有效 Record、偏移、诊断，V01-10 完成后进行三端交叉验证。 |

<a name="flush-barrier-tests"></a>

### V01-03、V01-06 的 Flush Barrier 验收

在 Native 测试夹具中用闩锁控制线程交错，用可控时钟推进截止时间。用已知记录标记核对 FIFO 顺序、屏障目标 N、调用结果和 Writer 的实际同步进度。

| 场景 | 操作与通过条件 |
|---|---|
| 多生产者的接收顺序 | A 先在锁外备好记录，B 已入队但延迟返回 `ACCEPTED`。插入 Barrier 后再允许 A 入队。B 必须被覆盖，A 的序号大于 N。暂停 A 的后续处理也不能拖延此次 Flush。另在持锁选号与发布之间暂停生产者并发起 Flush，屏障不能穿插。注入追加失败后不得为该记录确认序号或留下空洞。 |
| 数据容量已满 | 暂停 Writer 消费，分别耗尽数据条数、字节数，再同时耗尽两者（含 WARN 预留），保留一个空闲控制槽。恢复 Writer 之前 Barrier 就应插到队尾，原日志条数、字节用量和顺序不变。恢复后之前接收的记录都被覆盖。 |
| 控制槽与超时 | 用未完成请求占满 C 个控制槽（包含正在执行的请求）。再调用 Flush 须立即返回忙，且没有新 Barrier 或等待对象。在另一个用例中，发布前到期须超时且不入队。发布后到期仅结束调用者等待。暂停 Writer 时控制槽不能提前复用，放行后 Writer 能完成原请求，引用释放后槽可再次使用。 |
| Writer 自调用 | 在该 Writer 上用测试钩子发起同步 Flush，分别覆盖控制槽空闲和占满。应在等待和入队之前立即返回忙，队列及占槽数不变。异步请求在槽满时也须立即返回忙。随后从其他线程发起的正常屏障仍能完成。依靠超时退出自等待视为失败。 |
| 跨轮转的有效前缀 | 旧段有未同步记录，当前段有已出队、未封帧的记录。插入 Barrier 后继续投递。同步成功时核对旧段、当前段和必要目录项的同步结果，用 Parser 回读全部已知序号 ≤ N 的记录。注入旧段同步失败应返回失败，确认进度不得越过缺口。 |

### 发布前验收

| 任务 | 前置条件 | 交付与验收 |
|---|---|---|
| [~] V01-12　宿主、ABI 和双页设备矩阵（模拟器通过，实体 ARM64 待验证） | V01-06 至 11，按实际设备逐项记录 | 用交付 AAR 在 Java/Kotlin 的 R8 Release 宿主和 Native 调用方写入并回读。三 ABI 逐库检查 `PT_LOAD` 与最终 APK 的 16 KB ZIP 对齐。按 PRD 第 11.2 节记录 API 23、29、30、31、当前主流系统、ARM64 真机、32 位 ARM 和 x86_64。4 KB、16 KB 设备分别核实页大小，测加载、跨页写入、轮转、异常重开、恢复和交叉读档。 |
| [x] V01-13　压力、性能和包体积基线 | V01-09 至 11，固定设备、版本、消息长度与配置 | 执行单线程和多线程各 100,000 条、持续并发 5–10 分钟，核对接收、写入、丢弃、恢复数量。记录 p50/p95/p99、Writer 吞吐、CPU、JVM/Native 内存、队列峰值、文件和 flush 耗时。同条件比较系统 Logcat、Xlog、Logan，记录对照实际可用性。用同一 Release 宿主测接入前后 APK 及逐 ABI 增量。 |
| [x] V01-14　接入文档与 v0.1 验收 | V01-12、13 的证据与阻塞清单齐备 | 复验 JVM 与 C 接入、接收码表、保留/Flush 语义、格式、导出缺口、兼容性和性能报告。隐私说明列明宿主对输入负责及文件、Logcat、导出可能含原文。按 PRD 第 11.5 节给出 PASS / FAIL / BLOCKED / SKIPPED，缺少双页运行或恢复证据时保留未完成。发布坐标和许可证由负责人另行确认。 |

H2-02 归档的是 Smoke 证据。双页模拟器的工程加载已覆盖，H2-03 至 05 已提供环境、Sample、分层验证与证据脚本。主机格式、队列和其他不依赖设备的测试可先开展。各产品切片从实际工程发现构建任务，用 `verify-android` 留存命令、输入、产物和结果至 `artifacts/test-runs/<run-id>/`，用 `architecture-sync` 同步已经落地的结构，再用 `prepare-commit` 准备独立候选。[当前实现与实测](../architecture/current.md) · [测试策略](../testing/strategy.md) · [Harness 工作流](../engineering/AI_HARNESS.md)

## v0.2 压缩、加密与可读导出

V02-01 至 V02-05 已实现。固定版本 LZ4、Android Keystore 会话密钥、认证帧、宿主解密及密文原件导出分别提交。API 23/26/30/34/35 与 4/16 KB 实测通过，安全故障和性能数据见[接入及验收](../engineering/V02_INTEGRATION.md)。

## v0.3 应用诊断

V03-01 至 V03-05 已实现并逐片验证。涉及 JVM 异常链、主线程心跳、平台退出历史与 Trace，以及带上下文的诊断导出。Android 12、14、15 提供的实际 Native tombstone 已逐字节核对，低版本按能力返回。[接入说明](../engineering/V03_DIAGNOSTICS.md)

## v0.4 进程级 liblog Hook

V04-01 至 V04-03 已实现。原生架构 API 30/31/34/35 已验证 Java 与独立 NDK 双入口。API 23 核心写入可用。API 30 ARM 转译的 Java 路径由显式探针识别。冲突时保留后装 Logger 和宿主原有写入。[接入与统计](../adr/0008-process-liblog.md)

## v0.5 授权设备日志

V05-01 至 V05-04 实现可选模块、能力检测、受限事件解析、前台逐次允许、实际跨 UID 挑战与撤权。专用 API 31 验收 `MAIN` 正向路径，其他四组普通模拟器验收拒绝或低版本。目标 OEM 镜像和实体硬件留在发布前复核。[宿主接入与验收](../engineering/V05_SYSTEM_LOGS.md)

## v0.5 产品收敛

从 `bbf203b` 单独交付。按依赖依次验收 R1 导出保全、R2 整应用磁盘预算、R3 JVM 门面与启动、R4 第三方制品、R5 客户取件、S1 可选公钥导出和 R6 稳定性。S2 以实测为依据，实体设备单列。每个切片以提交和[执行台账](../../artifacts/v0.5/execution.md)留证。
