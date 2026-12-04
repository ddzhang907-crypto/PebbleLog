# Architecture Decision Records

ADRs record consequential technical decisions, their context and trade-offs.

**已采纳的决策**

- [ADR-0001 Android 管理层采用 Kotlin](0001-kotlin-android-layer.md)
- [ADR-0002 Android 构建基线、最低 API 与页面兼容性](0002-android-build-baseline-and-page-size.md)
- [ADR-0003 v0.1 接收状态码、WARN 双配额预留与 Flush Barrier](0003-v01-ingress-and-writer.md)
- [ADR-0004 v0.1 记录大小、异常恢复、多进程导出与共享 C++ Parser](0004-v01-storage-and-recovery.md)
- [ADR-0005 无 STL 与 Prefab 的 Native 交付方案](0005-native-delivery.md)
- [ADR-0006 可选压缩与认证加密](0006-frame-codecs-and-keys.md)
- [ADR-0007 应用进程异常诊断](0007-process-diagnostics.md)
- [ADR-0008 进程级 liblog Hook](0008-process-liblog.md)
- [ADR-0009 实验性系统日志扩展](0009-scoped-system-logs.md)
- [ADR-0010 开发方公钥支持包](0010-recipient-support-export.md)

Create an ADR when a decision materially affects one or more of:

- Public JVM API for Java and Kotlin, or C ABI/JNI contract.
- Module boundaries or dependency direction.
- Threading/concurrency model.
- mmap file format, commit protocol or recovery.
- Compression or cryptographic design.
- Key management.
- Android permission/platform strategy.
- Compatibility or migration guarantees.

Do not create ADRs for ordinary implementation details.

## Naming

Use a monotonically increasing number and concise kebab-case title:

```text
0001-native-writer-thread.md
0002-mmap-frame-format.md
```

## Status

- `Proposed`: awaiting review.
- `Accepted`: approved and current.
- `Superseded`: replaced by a later ADR.
- `Rejected`: considered but not selected.

## Template

Copy the following into a new ADR file:

```markdown
# ADR-NNNN: <Decision title>

- Status: Proposed
- Date: YYYY-MM-DD
- Owners: PebbleLog maintainers

## Context

What problem or constraint requires a decision?

## Decision Drivers

- ...

## Options Considered

### Option A

Advantages:
Disadvantages:

### Option B

Advantages:
Disadvantages:

## Decision

What was selected? Be precise.

## Consequences

### Positive

- ...

### Negative / Trade-offs

- ...

## Verification / Migration

How will the decision be validated? Is migration required?

## References

- ...
```

An ADR is not accepted merely because an Agent wrote it. L2 decisions require explicit owner approval.
