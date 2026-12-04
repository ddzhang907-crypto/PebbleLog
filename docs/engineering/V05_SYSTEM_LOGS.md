# v0.5 实验性授权系统日志接入

需要采集协作来源的设备宿主可按接入指南引入本地 Maven 的 `pebblelog-system`，它会传递核心依赖。同工程可使用 `implementation project(':pebblelog-system')`。两份 AAR 清单均不声明 `READ_LOGS`。[本地 Maven 接入](V01_INTEGRATION.md)

## 设备和来源

OEM 或受管测试部署方确认设备策略、应用签名、分发渠道及用户告知方式，再决定是否在宿主清单声明权限。最终授权由设备平台决定。前台宿主可能还须完成系统授权流程。普通应用可继续使用显式 Java/C 日志或 v0.4 的进程级 Logger。[Android 权限参考](https://developer.android.com/reference/android/Manifest.permission#READ_LOGS) · [AOSP 日志访问](https://source.android.com/docs/core/tests/debug/understanding-logging)

来源须提供宿主有权绑定的 `Messenger`。推荐以签名权限限制绑定，并在服务端核实调用方。设备侧宿主声明必要的包可见性，从已绑定服务获得当前进程 PID。来源收到 `SystemCapture.WHAT_CHALLENGE` 后，向约定缓冲区及标签写入 `PB_CHALLENGE <nonce>`。后续写入形如 `PB_EVENT READY` 的稳定事件代码。普通应用使用 `MAIN`。选择 `SYSTEM` 需要确有资格向该缓冲区写入的协作来源。[NDK 日志接口](https://developer.android.com/ndk/reference/group/logging)

## 单次采集

在核心返回 `READY` 后，从当前前台 Activity 的主线程请求采集。以下示例中的 `sourcePid` 与 `sourceMessenger` 来自同一个已绑定的独立来源进程。

```kotlin
if (SystemLogs.inspect(activity) == SystemLogs.Access.GRANTED_UNCONFIRMED) {
    val scope = SystemLogScope("com.example.provision", sourcePid, SystemLogBuffer.MAIN,
        "Provision", setOf("READY", "TIMEOUT"), durationMillis = 15000, maxEvents = 20)
    val session = SystemCapture.request(activity, scope, sourceMessenger)
    // Retain the session with the Activity to inspect state or call stop().
}
```

同意框列出来源、范围、时长与条数。仅当本次挑战从已授权 UID、PID 和标签返回时才进入 `CAPTURING`。宿主可读 `state`、`accepted`、`filtered`、`dropped`，或随时调用 `stop()`。取消、离开 Activity、来源死亡、撤权、到期或达到上限都会结束本次会话。

私有文件中的 `source=6` 保存级别、标签、受限事件代码、来源 UID/PID/TID、原始时间及缓冲区。未知或附加正文被丢弃。文件沿用核心级别、保留、加密与显式导出配置，这一入口关闭 Logcat 镜像。宿主应将事件代码选为产品状态名称。

## 设备验收

| 环境 | 验收范围 |
|---|---|
| API 23 | 扩展报告版本不支持，普通宿主可打开核心存储 |
| API 30/34/35 普通模拟器 | 清单未声明与声明但未授予分别报告。未授予时真实来源发出标记，宿主文件中为零条 |
| 专用 AOSP API 31 | 平台授权后两个独立普通应用 UID 以 `MAIN` 完成挑战及回读。错误 PID、UID、标签、缓冲区和附加敏感正文不能形成有效记录 |
| 合作 OEM、实体 ARM | 部署方在目标系统镜像和真实签名上补验实际授权界面、来源生命周期、`SYSTEM` 缓冲区与设备性能 |

从仓库根目录运行以下命令，替换为本机选定的模拟器序列号。第二条只接受名为 `PebbleLog_SystemSynthetic_API31` 的专用 AVD，会对其测试宿主临时授权并在结束时撤销。

```powershell
python tests/system/verify.py --offline --capture --serial emulator-5572
python tests/system/verify.py --offline --capture --authorized --serial emulator-5596
```

在专用镜像上直接用普通 Release Activity 启动验证前台入口。运行中撤权另以可观测测试宿主核验，撤权后的同一来源 PID 确实发出下一条事件，再以新宿主进程核对文件。原始本机运行编号以及商业部署待复核事项见[执行台账](../../artifacts/v0.5/execution.md)。
