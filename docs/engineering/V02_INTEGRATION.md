# v0.2 压缩、加密和导出

宿主可以单独或组合启用两项配置。默认继续生成 v1。打开加密时，SDK 将 Logcat 镜像关闭，并在后台建立密钥和文件。首次调用返回 `ENGINE_NOT_READY` 后可立即入队，后台取得密钥后才开始持久化。密钥准备失败返回 `ENCRYPTION_UNAVAILABLE`。运行中若 Writer 失败，可查看统计中的 `writerFailed` 和 `lastEncryptionError`。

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

## 交给离线支持方

先执行 `.\\gradlew.bat :support-cli:installDist :pebblelog-android:publishReleasePublicationToVerificationRepository :pebblelog-support:publishReleasePublicationToVerificationRepository`。在受控桌面用 `tools/support-cli/build/install/support-cli/bin/support-cli.bat keygen recipient.public recipient.private` 生成一对新文件，仅将 `recipient.public` 随受信宿主发布。

要演示完整的手机取件流程，执行 `.\\gradlew.bat :pebblelog-sample:assembleRelease -PpebblelogRecipientFile=<受信公钥文件>` 并安装 Sample。此构建通过系统文件选择器保存 `.pbse`，使用系统分享面板交给支持方。构建任务解析并重新序列化公开密钥，输入私钥将使构建失败。普通 Sample 使用可读 ZIP。

需要加密交付的宿主引入 `local.pebblelog.verification:pebblelog-support:0.5.0-local`，工作线程把选定的目标输出流交给 `EncryptedSupport.write(context, request, publicBytes, destination)`。成功关闭目标流后交付 `.pbse`。支持方在 JDK 17 或更高版本上运行 `support-cli decrypt recipient.private case.pbse case.zip`，打开其中的 `coverage.json` 核对范围和遗漏。Windows 使用 `support-cli.bat`。私钥和最终明文留在受控位置。[封装格式与轮换](../adr/0010-recipient-support-export.md)

## 实测与安全复核

API 23、26、30、34、35 的独立 R8 测试包均完成跨进程重启、混合旧档回读、密钥丢失、替换及保留密文。改变 GCM 标签后重算外层 CRC，SDK 只导出前一完整帧。将密文换到身份不同但 CRC 有效的段头、重放旧帧、阻断测试包密钥文件的创建，分别触发认证、序号、初始化失败。检查 Logcat 对照标记和不可用状态，未发现加密输入通过 SDK 镜像输出。内部复核覆盖密码提供方、认证边界、Nonce 分配、JNI 长度、异常和密钥生命周期。量产设备的硬件 Keystore、独立安全评估及上线批准留待负责人复核。

下表来自同一 R8 包，每组 12,000 条 384 字节合成消息，一半重复，一半为确定性伪随机 Base64。每组已同步并全部回读。墙钟时间从首条写入计至同步完成，CPU 为进程时间。不同设备上的首轮 JIT 与系统负载会影响数值。

| 4 KB / API 34 配置 | 文件字节 | 墙钟 ms | CPU ms | LZ4 ms | 认证加密 ms |
|---|---:|---:|---:|---:|---:|
| 默认 | 5,380,083 | 459 | 689 | 0 | 0 |
| LZ4 | 2,500,057 | 422 | 645 | 5 | 0 |
| AES-GCM | 5,386,467 | 524 | 777 | 0 | 91 |
| LZ4 + AES-GCM | 2,502,389 | 477 | 696 | 11 | 54 |

16 KB / API 35 相同四组分别为 593、398、608、473 ms，压缩加密段为 2,502,278 字节。用 `python tests/validation/run.py --offline --suite bench --serial <模拟器>` 复测，逐组 JSON 在本机证据目录。会话统计提供 `compressionNanos` 与 `encryptionNanos`。[执行台账](../../artifacts/v0.5/execution.md)
