# ADR-0009 设备授权与受限系统日志

`pebblelog-system` 是单独的 Android AAR。核心 SDK 和扩展的清单均不声明 `READ_LOGS`。部署方决定宿主是否具备设备资格，并在自己的清单中作出声明。核心日志与 v0.4 的进程级 Logger 独立运行。

`SystemLogs.inspect(context)` 查询当前安装包及其自身 UID 的权限。API 26 以下返回 `UNSUPPORTED_PLATFORM`，其他情况区分未声明、被拒绝、平台已授予但有效范围待确认，以及查询失败。检测不会启动采集。用户告知以及来源、范围与生命周期约束另行验证。

`SystemLogScope` 固定一个来源包、PID、缓冲区、标签和事件代码集合。读取器向平台逐项传入 UID、PID、起时、单缓冲区及标签过滤，再复核每行的时间、PID 和标签。接受精确匹配的 `PB_EVENT CODE`，未知正文、附加字段和超过 320 字符的整行直接丢弃。宿主选用非敏感稳定代码，最多 32 项。每次最多 60 秒、256 条。

排除默认启用整机采集或由 SDK 发起普通运行时授权请求的设计。设备策略、发行渠道与 Android 版本都会影响实际结果。[Android 权限参考](https://developer.android.com/reference/android/Manifest.permission#READ_LOGS) · [AOSP 日志访问](https://source.android.com/docs/core/tests/debug/understanding-logging)
