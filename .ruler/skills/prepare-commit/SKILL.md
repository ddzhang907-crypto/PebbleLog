---
name: prepare-commit
description: >
  Review and stage a verified PebbleLog task as one focused Git commit
  candidate. Use when a task is complete and the owner wants a commit
  prepared. Always wait for explicit owner approval before git commit.
---

# Prepare a Focused Commit Candidate

## Goal

Prepare one reviewable commit for one completed task. The owner has chosen a human approval gate: preparation is allowed, but the actual `git commit` must wait for explicit approval.

## Preconditions

Do not prepare a commit unless:

- The task's acceptance criteria have been reviewed.
- Required verification has actually run and passed.
- Required documentation synchronization has completed.
- No unresolved blocker invalidates the task.
- The task's intended files are known.

## Workflow

1. Run `git status --short` and inspect both staged and unstaged changes.
2. Compare with the Git status recorded before the task.
3. Protect pre-existing user changes:
   - Never reset, revert, clean or overwrite them.
   - Never stage them as part of the current task.
   - If pre-existing staged changes exist, stop and ask the owner to resolve them before preparing a commit.
   - If a task file contains overlapping pre-existing edits that cannot be separated confidently, stop and ask.
4. Review `git diff` and `git diff --check`.
5. Confirm the task's source, tests and necessary docs form one logically complete unit.
6. Propose one Conventional Commit message, for example:
   - `feat(storage): add mmap frame writer`
   - `test(storage): cover incomplete frame recovery`
   - `docs(architecture): describe native writer lifecycle`
7. Stage only explicit paths belonging to this task. Never use `git add .` or `git add -A`.
8. Inspect `git diff --cached --check`, `git diff --cached --stat` and the full staged diff.
9. Present:
   - Exact staged paths.
   - Staged diff summary.
   - Verification evidence.
   - Documentation impact.
   - Proposed commit message.
10. Ask the owner to approve the exact commit candidate.
11. Stop. Do not run `git commit` until the owner explicitly approves.
12. After approval, create exactly the approved commit and inspect `git status --short` and `git log -1 --oneline`.

## Prohibited Actions

- No automatic `git commit`.
- No `git push`, merge, tag, release or publish.
- No `git add .` / `git add -A`.
- No staging unrelated files.
- No amending an existing commit unless explicitly requested.
- No destructive Git cleanup.
- No splitting one task into arbitrary commits merely to make the history look busy.

## Completion Report

```text
Task:
Verification evidence:
Documentation impact:
Pre-existing changes protected:
Staged paths:
Staged diff summary:
Proposed commit message:
Commit status: PREPARED — AWAITING OWNER APPROVAL
```

The final line must make clear that no commit has been created yet.
