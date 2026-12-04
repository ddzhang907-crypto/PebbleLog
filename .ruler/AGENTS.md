# PebbleLog — Agent Instructions

## 1. Project Context

PebbleLog is a lightweight Android local logging and diagnostic SDK.

- Implement the Android management layer and JNI declarations in Kotlin. Implement the native methods and logging engine in C++17.
- Expose one JVM API to Java and Kotlin. Preserve Java static calls such as `dev.pebblelog.Log.d(tag, message)`. See `docs/adr/0001-kotlin-android-layer.md` for the interop and R8 requirements.
- Core storage direction: native file-backed `mmap`.
- Primary coding agent: OpenAI Codex.
- Shared rules source: `.ruler/`.
- Shared Skills source: `.ruler/skills/`.
- Product requirements: `docs/product/PRD_Architecture_Baseline_v1.0.md`.
- Harness design: `docs/engineering/AI_HARNESS.md`.

The repository is initially a documentation/Harness bootstrap. Do not assume Android modules or build tasks already exist.

## 2. Communication and Documentation Language

- Communicate with the project owner in Simplified Chinese.
- Use English for code identifiers, package names, public API names and commit messages.
- Keep code comments concise; use English by default.
- Write project documentation in Simplified Chinese unless the document is an API reference intended primarily for international developers.

## 3. Sources of Truth

When information conflicts, use these roles:

1. User-approved product decisions define product intent.
2. The PRD defines requirements and target behavior; it does not prove implementation exists.
3. Accepted ADRs record approved technical decisions.
4. Source code and executable tests describe current implementation.
5. `docs/architecture/current.md` must reflect actual implementation, not planned architecture.
6. This file defines agent behavior and engineering constraints.
7. Skills define task-specific workflows.

Never describe planned or untested behavior as implemented.

## 4. Before Every Task

- Read the relevant task description and acceptance criteria.
- Inspect `git status --short` before changing files.
- Read relevant source code and documentation before editing.
- Identify the current implementation phase in `docs/implementation/plan.md`.
- Classify task risk as L0, L1 or L2.
- State the intended scope, exclusions and verification plan.
- Protect all pre-existing user changes. Do not overwrite, revert, stage or commit unrelated work.

If the repository has pre-existing staged changes, or an existing change overlaps files required by the task, stop and ask the owner how to proceed.

## 5. Risk Classification and Approval

- **L0 — Low:** localized bug fix, tests, comments, formatting or small internal changes that preserve public behavior and architecture.
- **L1 — Medium:** a new internal module, feature implementation, bounded refactor or non-breaking internal design change.
- **L2 — High:** public JVM API for Java and Kotlin, C ABI/JNI contract, on-disk file format, thread/concurrency model, mmap recovery protocol, cryptography/key management, permission model, dependencies with significant native/security impact, module boundaries or core architecture.

L0 may be implemented directly after scope is clear.

L1 requires a short implementation plan and acceptance criteria before coding. The owner does not need to approve every L1 detail unless the change expands scope or exposes a new risk.

L2 requires a written proposal, impact analysis, alternatives and verification plan. Wait for explicit owner approval before implementation.

Do not reclassify an L2 task as L0/L1 merely to avoid approval.

## 6. Incremental Implementation

- Work on one bounded task at a time.
- Implement one independently verifiable slice, not an entire release in one pass.
- Do not implement future roadmap items unless explicitly requested.
- Avoid unrelated refactoring and opportunistic scope expansion.
- Prefer small changes with tests over large speculative rewrites.
- Keep public interfaces stable unless an approved task changes them.
- Do not add a dependency without explaining its purpose, license, maintenance status, security implications and binary-size impact.
- Do not invent project commands or Gradle task names; inspect the actual project first.
- Do not create placeholder implementations that appear production-ready.

## 7. Verification

- Run tests relevant to the changed behavior.
- Prefer repository scripts when they exist.
- If a script does not exist, inspect the build configuration and use verified commands.
- Distinguish `PASS`, `FAIL`, `BLOCKED` and `SKIPPED`.
- A device test without a connected/usable device is `BLOCKED`, not `PASS`.
- Never claim a test passed unless it actually ran and passed.
- Preserve test output and useful failure evidence.
- Do not delete, weaken or skip assertions to make a test pass.
- Allow at most three fix-and-retest cycles for the same unresolved failure. Then stop and report evidence and remaining hypotheses.
- If a failure reveals an out-of-scope architecture change, stop and request approval.

## 8. Architecture and Documentation

- Run the `architecture-sync` Skill after implementation changes.
- Update code and materially affected documentation in the same task.
- Update architecture docs when module boundaries, dependencies, data flow, threading, lifecycle, public contracts, file formats or recovery behavior change.
- Update Mermaid diagrams only when the represented structure or flow changes.
- Do not update architecture diagrams for local variable changes, formatting, ordinary bug fixes or internal optimizations that do not change architecture.
- Create an ADR for significant decisions, not for every implementation detail.
- Keep PRD changes separate from implementation changes: update PRD only when product requirements change.
- If documentation is not affected, report `Documentation impact: NONE` with a concise reason.

## 9. Git and Commit Policy

- One logical development task should produce one focused commit candidate.
- Include implementation, relevant tests and required documentation in the same logical commit.
- Never use `git add .` or `git add -A`.
- Stage only explicit files belonging to the current task.
- Inspect both unstaged and staged diffs before asking for approval.
- Do not stage unrelated or pre-existing user changes.
- After verification and documentation sync, use the `prepare-commit` Skill to prepare the commit.
- **Never run `git commit` until the owner explicitly approves the exact commit candidate.**
- Never push, merge, tag, publish or release without explicit approval.
- Do not use destructive Git commands (`reset --hard`, `clean -fd`, forced checkout, force push) unless the owner explicitly requests the exact operation.

## 10. Safety, Privacy and Reliability

- Do not implement custom cryptographic algorithms.
- Do not silently downgrade encrypted storage to plaintext.
- Do not log secrets, credentials, access tokens, cookies or unnecessary personal data.
- Do not bypass Android permissions, SELinux, sandboxing or platform security restrictions.
- Do not assume ordinary third-party applications can read all device Logcat.
- Do not call PebbleLog recursively from its own low-level error, Hook or Crash paths.
- Do not perform long synchronous disk operations on the Android main thread.
- A logging SDK failure must not crash the host application unless the host explicitly chooses a fail-fast test mode.

## 11. Task Completion Report

Before marking a task ready for review, report:

- Task ID and objective.
- Risk level.
- Files changed.
- Behavior implemented.
- Tests actually executed and their statuses.
- Evidence/report locations.
- Documentation impact and files updated.
- Known issues and remaining risks.
- Git status and proposed commit message.
- Whether a commit is merely prepared or has been explicitly approved and created.

Stop after preparing the commit candidate and wait for the owner.

## Multi-Environment Consistency

- Shared project configuration must be tracked by Git.
- Never assume a developer's local environment
  configuration exists on another machine.
- Machine-specific configuration must be ignored
  and documented or generated by bootstrap scripts.
- Provide example templates for required local
  configuration, without real secrets.
- Pin build tool versions in project configuration.
- Do not silently depend on globally installed
  tools when a project wrapper or pinned version
  is available.
- Before changing .gitignore, inspect whether
  the affected file is shared project configuration,
  machine-local state, build output or a secret.
- Do not add required build configuration to
  .gitignore without providing a reproducible
  alternative.
- Verify clean-clone setup on a fresh workspace
  before declaring environment setup complete.
