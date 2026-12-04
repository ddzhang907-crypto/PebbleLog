# v0.2 压缩、加密和导出

宿主可以单独或组合启用两项配置。默认继续生成 v1。打开加密时，SDK 将 Logcat 镜像关闭，并在后台建立密钥和文件。首次调用返回 `ENGINE_NOT_READY`，等初始化结果变为 `READY` 后写入。密钥准备失败返回 `ENCRYPTION_UNAVAILABLE`。运行中若 Writer 失败，可查看统计中的 `writerFailed` 和 `lastEncryptionError`。

```kotlin
val config = PebbleLog.Config.Builder()
    .setCompressionEnabled(true)
    .setEncryptionEnabled(true)
    .build()
PebbleLog.init(applicationContext, config)
```

## 导出

`exportLogs` 的默认 JSONL 与文本选项在原应用内逐帧认证解密。混合目录中的 v1、压缩、加密及组合格式共用同一入口。宿主显式触发导出，并负责处理私有缓存中生成的明文。检查每段的 `SegmentCoverage`。受损帧前已经验证的记录可以读回。

需要归档原件时，指定进程和文件 ID，选择 `ENCRYPTED_ORIGINAL`。只接受单个已封存的加密段，时间筛选不适用于原件。成功返回的文件逐字节保留原内容，覆盖结果中的 `copied_encrypted` 表示复制成功。密钥不可用时也能复制。桌面解码加密原件返回 `key_required`，可读报告由仍有原主密钥的应用生成。

```kotlin
val request = ExportConfig(
    process = processName,
    fileId = segmentId,
    format = ExportFormat.ENCRYPTED_ORIGINAL
)
PebbleLog.exportLogs(applicationContext, request) { result ->
    // Inspect result.status, result.file and result.segments before sharing.
}
```

| 诊断 | 处理方式 |
|---|---|
| `key_missing` | 当前应用的 Keystore 中缺少原主密钥。保留密文与现场说明 |
| `key_rejected` | 原主密钥已失效、已替换，或包裹描述符校验失败 |
| `key_unavailable` | 平台暂时无法完成密码操作，可在恢复后重试 |
| `authentication_failed` | 本帧认证失败，采用覆盖报告内的已验前缀 |
| `not_sealed`、`not_encrypted` | 请求原件时选用了活跃段或未加密段 |

普通卸载、清除应用数据、不同用户或迁移设备都可能让旧段无法再解密。备份密文不等于备份密钥。段头仍含进程名、PID、创建时间、文件标识与首序号。[格式与密钥决策](../adr/0006-frame-codecs-and-keys.md)
