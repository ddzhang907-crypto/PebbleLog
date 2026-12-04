---
name: architecture-sync
description: >
  Review code changes and synchronize PebbleLog's current architecture,
  Mermaid diagrams and ADRs only when structural or significant design
  facts change. Use after implementation and before preparing a commit.
---

# Architecture Documentation Synchronization

## Goal

Keep architecture documentation aligned with the implemented code without creating documentation churn for trivial changes.

## Sources of Truth

- `docs/product/PRD_Architecture_Baseline_v1.0.md`: product requirements and target architecture.
- `docs/architecture/current.md`: actual implemented architecture.
- `docs/adr/`: accepted technical decisions and their rationale.
- Source code and tests: actual implementation evidence.
- `docs/engineering/AI_HARNESS.md`: documentation governance.

Never copy target architecture into current architecture unless code and tests demonstrate it exists.

## Workflow

1. Inspect the task's Git diff and identify changed modules, public contracts, data structures and runtime behavior.
2. Read the relevant sections of `docs/architecture/current.md` and related ADRs.
3. Assess these dimensions:
   - Module boundaries and responsibilities.
   - Dependencies and call relationships.
   - Java/JNI/C ABI contracts.
   - Log data flow and record/frame format.
   - Threading, queue ownership and synchronization.
   - Initialization, shutdown and lifecycle.
   - mmap mapping, flush, rotation and recovery behavior.
   - Crash/ANR collection and failure paths.
   - Security, permissions and key lifecycle.
4. Classify documentation impact:
   - **NONE:** local implementation change with no architectural effect.
   - **MINOR:** update a short explanation or API note.
   - **STRUCTURAL:** update architecture sections and affected diagrams.
   - **DECISION:** create/update an ADR after the decision is approved.
5. Update only the affected documents in the same task as the code change.
6. Update Mermaid diagrams only if represented modules, edges, sequence or control flow changed.
7. Create an ADR for consequential decisions such as storage protocol, concurrency model, cryptography/key strategy, public ABI or platform permission strategy. Do not create ADRs for ordinary coding choices.
8. Check that every statement describes current, verified behavior. Mark incomplete work explicitly.
9. Report the documentation impact and exact files changed.

## Diagram Rules

- Use Mermaid source embedded in Markdown.
- Keep diagrams at module/data-flow/lifecycle level.
- Do not create a diagram for every class or function.
- Prefer a few accurate diagrams over many stale diagrams.
- A diagram must not show planned components as implemented.
- If a change does not alter the diagram's meaning, leave it unchanged.

## No-Churn Rules

Do not update architecture docs for:

- Variable or method renames that do not change public contracts.
- Formatting and comments.
- Local bug fixes that preserve module boundaries and runtime flow.
- Internal optimizations that do not change the documented performance model, threading or data flow.
- Test-only changes that do not reveal a design correction.

If no update is needed, do not touch the document merely to record that it was checked. Report:

```text
Documentation impact: NONE
Reason: <why the code change does not affect documented architecture>
```

## Important

If code and current architecture docs disagree, investigate which is stale. Do not automatically rewrite docs to match an unreviewed or accidental implementation. For L2 changes, ensure the underlying design decision has owner approval before recording it as accepted.
