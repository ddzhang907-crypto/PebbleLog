---
name: implement-slice
description: >
  Implement one bounded, independently verifiable PebbleLog task.
  Use for feature work, bug fixes, internal refactors, or approved
  technical tasks. Do not use this to implement an entire release
  or to bypass the required approval for high-risk changes.
---

# Implement One Development Slice

## Goal

Complete one small task with clear scope, tests and a reviewable diff. Do not expand the task into adjacent roadmap work.

## Workflow

1. Read the task, acceptance criteria, current phase in `docs/implementation/plan.md`, relevant PRD sections and current architecture.
2. Run `git status --short`. Record pre-existing changes and do not overwrite, stage or revert them.
3. Inspect the relevant source, callers, tests and build configuration. Do not assume files or Gradle tasks exist.
4. Create or update a task plan with:
   - Task ID and objective.
   - Risk level (L0/L1/L2).
   - In scope and out of scope.
   - Expected files/modules.
   - Acceptance criteria.
   - Verification commands and required device/environment.
   - Documentation impact expected.
5. Apply risk gates:
   - L0: proceed once scope is clear.
   - L1: present the bounded plan before coding.
   - L2: present alternatives, compatibility impact, migration/recovery implications and tests; wait for explicit owner approval.
6. Implement in small steps. After each meaningful step, compile or run the narrowest relevant test when possible.
7. Do not add dependencies, change public API, change persistent file format, alter concurrency semantics or change permissions without the required approval.
8. Run the `verify-android` Skill for the changed behavior.
9. Run the `architecture-sync` Skill before task completion.
10. Report the result. If verification passes, invoke `prepare-commit` only when a commit candidate is requested or the task workflow requires it.

## Scope Control

- Do not implement future-version features.
- Do not perform unrelated cleanup.
- Do not replace a working design merely because another design is fashionable.
- If the task cannot be completed without out-of-scope changes, stop and explain the dependency.
- If the same verification failure remains after three fix-and-retest cycles, stop and report evidence.

## Completion Report

Provide:

```text
Task:
Risk:
Objective:
Implementation:
Files changed:
Acceptance criteria:
Verification:
Documentation impact:
Known issues:
Remaining risks:
Proposed next task:
Commit candidate: not prepared / prepared / awaiting owner approval
```
