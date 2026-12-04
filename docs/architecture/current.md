# PebbleLog Current Architecture

> Status: **Not Implemented**
>
> Last reviewed: 2026-12-04

## 1. Current State

The repository is currently at the product and Harness bootstrap stage.

No Android runtime modules, Java logging facade, JNI bridge, Native logger core, mmap storage engine, crash collector or exporter are considered implemented by this document.

## 2. Target Architecture Reference

See:

- `docs/product/PRD_Architecture_Baseline_v1.0.md`

The PRD describes intended/target architecture. It must not be interpreted as proof that those modules exist in the source tree.

## 3. Implemented Components

| Component | Status | Evidence |
|---|---|---|
| Product requirements baseline | Documented | `docs/product/PRD_Architecture_Baseline_v1.0.md` |
| AI Coding Harness design | Documented | `docs/engineering/AI_HARNESS.md` |
| Ruler rule source | Drafted | `.ruler/` |
| Codex Skills source | Drafted | `.ruler/skills/` |
| Android Library | Not implemented | — |
| Java Log facade | Not implemented | — |
| JNI bridge | Not implemented | — |
| Native logger core | Not implemented | — |
| mmap storage | Not implemented | — |
| Exporter/decoder | Not implemented | — |
| Crash/ANR collection | Not implemented | — |

## 4. Current Diagrams

No runtime architecture diagram is included yet because no runtime implementation exists.

Add a Mermaid diagram only when the corresponding flow is implemented and verified. Keep target diagrams in the PRD and current diagrams here.

## 5. Update Policy

Update this document in the same task when implementation changes affect module boundaries, dependencies, public contracts, data flow, threading, lifecycle, storage format, recovery, diagnostics or security.

For changes without architectural impact, leave this document unchanged and report `Documentation impact: NONE`.
