# PebbleLog AI Coding Harness 设计说明

> 版本：0.1\
> 状态：初始设计，随真实开发经验迭代\
> 主执行 Agent：Codex\
> 规则管理：Ruler\
> 工作流封装：Skills\
> 确定性验证：项目脚本与测试框架

## 1. 设计目标

PebbleLog 不仅是一个 Android 日志 SDK，也是实践轻量级 AI Coding Harness 的真实项目。

Harness 的目标不是让 AI 无限制地自动写代码，而是建立一套可重复、可验证、可审查的工程闭环：

1. 任务有边界。
2. 方案有风险分级。
3. 代码按小切片实施。
4. 测试在真实环境执行。
5. 文档按架构影响同步。
6. Git 变更按任务组织。
7. 每个任务的 Commit 必须由项目负责人明确批准。

## 2. 已确认的运行决策

| 项目 | 决策 |
|---|---|
| Agent 模式 | 单 Codex 主 Agent + Skills |
| 规则源 | `.ruler/` |
| 常驻规则 | `.ruler/AGENTS.md` |
| Skills 源 | `.ruler/skills/*/SKILL.md` |
| Codex 规则文件 | Ruler 生成根目录 `AGENTS.md` |
| Codex Skills 目录 | Ruler 生成 `.agents/skills/` |
| 生成文件 | 提交到 Git |
| Ruler Git Ignore 自动管理 | 关闭 |
| 任务粒度 | 一个有边界、可独立验证的开发切片 |
| 文档同步 | 在代码任务完成的同一任务内进行 |
| Git 提交 | 每个任务准备一个 Commit Candidate，等待负责人批准 |
| Push / Merge / Release | 不自动执行 |
| 多 Agent | 当前不引入 |
| CI | 本地流程稳定后再建设 |

Android 管理层采用 Kotlin，JNI 的 Native 方法与日志引擎采用 C++17。涉及公共 API 的任务须验证 Java 和 Kotlin 调用方。涉及 JNI 的任务还须验证经 R8 优化的宿主 Release 构建。[Android 管理层语言决策](../adr/0001-kotlin-android-layer.md)

## 3. 组件职责

```mermaid
flowchart TD
    OWNER["项目负责人<br/>需求、环境、决策、审核"]
    CODEX["Codex 主 Agent<br/>分析、实现、测试、交付"]
    RULER["Ruler<br/>规则源分发"]
    RULES[".ruler/AGENTS.md<br/>常驻规则"]
    SKILLS[".ruler/skills/<br/>任务型 Skills"]
    SCRIPTS["Scripts / Tests<br/>确定性执行与验证"]
    DOCS["PRD / Current Architecture / ADR"]
    GIT["Git<br/>任务级提交候选"]

    OWNER --> CODEX
    RULER --> RULES
    RULER --> SKILLS
    RULES --> CODEX
    SKILLS --> CODEX
    CODEX --> SCRIPTS
    CODEX --> DOCS
    CODEX --> GIT
    GIT --> OWNER
```

### 3.1 Codex

负责：

- 理解任务和仓库。
- 分析实现方案。
- 修改代码。
- 调用 Skills。
- 执行构建和测试。
- 分析失败证据。
- 同步受影响的文档。
- 准备 Commit Candidate。

Codex 不得自行批准 L2 设计，不得自行创建最终 Commit，不得 Push/Merge/Release。

### 3.2 Ruler

负责将 `.ruler/` 中的规则分发到 Codex 可识别的位置。

Ruler 不负责执行 Gradle、设备测试或 Git 审核。

本项目固定使用 `@intellectronica/ruler@0.3.46`，并通过 `scripts/apply-ruler.ps1` 预览或应用。升级 Ruler 版本属于 Harness 变更，必须检查生成结果和 Skills 分发行为。

Ruler 的 Skills 分发目前属于实验性能力。每次升级后都必须验证：

- 根目录 `AGENTS.md` 生成正确。
- `.agents/skills/` 下四个 Skills 均存在。
- Skill 文件内容与 `.ruler/skills/` 源文件一致。
- 生成文件没有意外漂移。

### 3.3 Skills

Skills 封装按需调用的工作流程：

- `implement-slice`：实施一个开发切片。
- `verify-android`：构建、测试和收集证据。
- `architecture-sync`：判断和同步架构文档。
- `prepare-commit`：准备任务级 Commit 并等待批准。

Skills 是流程指南，不是不可变的硬编码脚本。确定性要求应逐步下沉到 Scripts 和 Tests。

### 3.4 Scripts / Tests

负责可重复执行的工作，例如：

- 环境检查。
- Gradle 构建。
- Kotlin 管理层的 JVM 单元测试，以及 Java、Kotlin 调用示例的编译检查。
- Native 测试。
- ADB 安装与设备测试。
- 测试报告收集。
- Ruler 生成文件同步检查。

脚本尚未存在时，Codex 必须先检查项目真实配置，不得假设任务名。

## 4. 任务风险分级

| 等级 | 范围 | 规则 |
|---|---|---|
| L0 | 局部 Bug、测试、格式、非结构性小改动 | 范围明确后可自主执行 |
| L1 | 新增内部模块、功能切片、有限重构 | 先给出计划和验收标准 |
| L2 | 公共 API、C ABI/JNI、文件格式、线程模型、mmap 恢复、加密、权限、依赖重大变化、核心架构 | 先给出方案和影响分析，等待负责人批准 |

风险等级由实际影响决定，不以代码行数决定。

## 5. 标准任务生命周期

```mermaid
stateDiagram-v2
    [*] --> READY
    READY --> PLANNED
    PLANNED --> APPROVAL_REQUIRED: L2
    APPROVAL_REQUIRED --> PLANNED: 需要修改方案
    APPROVAL_REQUIRED --> IMPLEMENTING: 获得批准
    PLANNED --> IMPLEMENTING: L0/L1
    IMPLEMENTING --> VERIFYING
    VERIFYING --> IMPLEMENTING: 失败且仍在修复预算内
    VERIFYING --> BLOCKED: 环境/设计阻塞
    VERIFYING --> DOC_SYNC: 验证通过
    DOC_SYNC --> REVIEW_READY
    REVIEW_READY --> COMMIT_PREPARED
    COMMIT_PREPARED --> COMMITTED: 负责人明确批准
    BLOCKED --> [*]
    COMMITTED --> [*]
```

每次只推进一个任务。完成后停下来汇报，不得擅自扩大范围或自动领取下一项任务。

## 6. 验证策略

每个任务按风险和改动选择最小充分验证：

- 快速构建/单元测试。
- Native 单元测试。
- Android Sample 安装运行。
- Instrumentation 测试。
- mmap 恢复和异常退出测试。
- 多线程/多进程压力测试。
- 完整回归测试。

状态统一为：

- `PASS`：已实际执行并通过。
- `FAIL`：已实际执行但失败。
- `BLOCKED`：环境或前置条件不足。
- `SKIPPED`：按本次验证范围未执行。

设备测试没有设备时必须是 `BLOCKED`，不能用模拟器以外的结果冒充真机测试。

同一失败最多进行三轮修复与重测。超过后停止，报告命令、日志、已尝试修复和剩余假设。

## 7. 文档治理

### 7.1 文档职责

| 文档 | 记录内容 | 变更触发条件 |
|---|---|---|
| 产品 PRD | 产品目标、范围、验收要求 | 产品需求变化 |
| `AI_HARNESS.md` | Harness 设计和流程 | Harness 机制变化 |
| `.ruler/AGENTS.md` | Agent 常驻规则 | 强制规则变化 |
| Skills | 任务执行流程 | 工作流程变化 |
| `architecture/current.md` | 已实现架构 | 实际架构变化 |
| ADR | 重要技术决策 | 产生/修改重要决策 |
| `testing/strategy.md` | 测试策略和证据标准 | 测试能力/策略变化 |
| `implementation/plan.md` | 开发阶段和任务状态 | 计划或进度变化 |

### 7.2 代码与文档同任务同步

代码任务完成时必须调用 `architecture-sync`。它可以判定无需更新，不要求每次都产生文档 Diff。

需要更新架构文档的典型情况：

- 模块新增、删除、合并或职责变化。
- 依赖关系或调用链变化。
- 线程模型、并发边界或生命周期变化。
- JNI/C ABI 或公共 API 变化。
- mmap 文件格式、刷盘、轮转或恢复机制变化。
- Crash/ANR 采集流程变化。
- 安全、权限和密钥策略变化。

通常不需要更新架构文档的情况：

- 局部变量或内部方法重命名。
- 普通 Bug 修复且架构不变。
- 格式、注释、局部实现优化。
- 仅新增测试且没有改变设计认知。

### 7.3 当前架构与目标架构必须分离

PRD 中的架构是目标设计，不代表已经实现。

`docs/architecture/current.md` 必须从 `Not Implemented` 状态开始，随着实际代码落地逐步更新。不能提前把所有计划模块画成当前系统。

### 7.4 Mermaid 图治理

初期只维护少量有价值的图：

- 模块关系图。
- 核心日志数据流图。
- 初始化/关闭生命周期图。

只有图所表达的结构或流程发生变化才更新。不要为每个类、函数或小改动画图。

## 8. Git 与提交治理

每个逻辑任务对应一个 Commit Candidate。实现、相关测试和必要文档应在同一个逻辑提交中。

准备提交前：

1. 检查任务开始时记录的 Git 状态。
2. 确认没有混入用户已有修改。
3. 验证通过。
4. 文档同步完成。
5. 检查完整 Diff 和 `git diff --check`。
6. 只暂存本任务明确文件。
7. 检查 staged diff。
8. 给出提交文件清单和 Conventional Commit 建议。

**负责人明确批准之前，不得执行 `git commit`。**

不自动 Push、Merge、Tag、Release。禁止 `git add .`、`git add -A` 和未经批准的破坏性 Git 操作。

### 8.1 指令约束与技术强制的区别

`AGENTS.md` 和 Skills 是给 Agent 的行为指导，不是操作系统级安全边界。仅靠自然语言规则，不能从技术上保证 Agent 绝不会执行未经批准的命令。

因此，初始版本将“Commit 前等待负责人批准”作为强制工作流程约定，但暂不声称它已经被工具权限硬性拦截。

本包刻意不生成 `.codex/config.toml`，避免在不了解用户当前 Codex 版本、个人配置和审批偏好的情况下覆盖或改变其运行策略。后续应先检查已安装 Codex 的配置能力，再考虑项目级审批策略、Hooks 或其他可验证的命令门禁。

当前控制强度：

| 控制项 | 初始实现方式 | 状态 |
|---|---|---|
| L2 设计先审批 | AGENTS + implement-slice Skill | 流程约束 |
| 测试必须真实执行 | verify Skill + 测试工具 | 部分可机械验证 |
| 文档影响必须检查 | architecture-sync Skill | 流程约束 |
| Commit 前等待批准 | prepare-commit Skill | 流程约束，尚非硬门禁 |
| 不自动 Push/Merge/Release | AGENTS + Skill | 流程约束 |
| Ruler 生成文件同步 | Ruler apply + Git Diff | 本地可检查，CI 尚未建设 |

在门禁真正落地并验证之前，不得把“Agent 被规则要求不要做”描述成“系统技术上不允许做”。

## 9. 规则与生成文件治理

规则唯一源：

```text
.ruler/AGENTS.md
.ruler/ruler.toml
.ruler/skills/*/SKILL.md
```

生成文件：

```text
AGENTS.md
.agents/skills/*
```

生成文件提交到 Git，便于新克隆仓库和 Worktree 立即使用。不要手工编辑生成副本。

更新规则或 Skills 后运行：

```powershell
.\scripts\apply-ruler.ps1
.\scripts\apply-ruler.ps1 -Apply
```

预览后再应用。应用后检查生成结果和 Git Diff。未来可以增加 CI 漂移检查。

## 10. 规则演进原则

- 规则应该来自真实开发问题，不是对所有想象风险的预防性堆积。
- 同一种错误反复出现时，评估是否值得固化成规则、Skill、脚本或测试。
- 只有确定性、可机械验证的要求才优先变成脚本/测试。
- 流程性指导放在 Skills。
- 所有任务都必须遵守的底线放在 `.ruler/AGENTS.md`。
- 不要在多个文件重复维护同一条规则。
- 修改规则后运行 Ruler 并检查生成结果。

## 11. 当前不做的事

- 不引入多 Agent 自动分工。
- 不引入复杂 Agent 编排框架。
- 不自动 Push、Merge、Release。
- 不在 Android 工程尚未建立时虚构 Gradle/NDK 验证脚本。
- 不为每个小改动更新架构图。
- 不追求无限自动修复。

## 12. 初始完成定义

Harness 初始阶段完成时，应满足：

- Ruler 能从 `.ruler/` 生成 Codex 根规则。
- Codex 能发现四个 Skills。
- 生成文件可提交并在新工作区使用。
- `AI_HARNESS.md`、当前架构占位文档和测试策略已存在。
- Codex 能按任务边界工作、运行实际可用的验证，并报告真实结果。
- 每个任务完成后能准备独立 Commit Candidate 并等待负责人批准。
