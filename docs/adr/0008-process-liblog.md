# ADR-0008 显式使用进程级 liblog Logger

宿主可通过 `Config.Builder.setLiblogHookEnabled(true)` 为当前进程选择采集。存储就绪后，API 30+ 动态解析公开的 Logger 设置与默认转发函数。每条原始消息原样交给平台默认 Logger 一次。当前进程外的日志不经过此回调。API 23–29 保留原有 SDK 写入能力。

Android 只公开设置函数。宿主启用前须确认本进程的单一槽位可供使用。安装后其他 SDK 仍可接管。动态关闭仅停采集，转发函数留在原位，避免覆盖后安装的 Logger。宿主可以在同一已授权会话调用 `LogcatHook.setEnabled` 切换。

回调复制最多 128 字节标签、8192 字节正文，识别 JNI 修改版 UTF-8。超界或损坏的标签放弃采集。来源 3 经相同级别规则和队列写入，回调尝试获取锁一次，遇到竞争或队列满即放弃副本。线程标记识别 SDK 自身的镜像。加密配置保护 SDK 私有副本，源应用本来发送至系统 Logcat 的内容仍对平台可见。

`LogcatHook.probe()` 向 Android Java Log 发送固定内容 `PebbleLogProbe/availability`，探针本身不进入文件。`OBSERVED` 表示此时该线程的 Java 路径可达；`NOT_OBSERVED` 可能来自后装 Logger、运行时转译或平台过滤。API 30 x86 上 ARMv7 转译实测能捕获 Native 而无法收到 Java。此时优先使用显式门面或继续默认转发，和宿主其他 SDK 协调后再决定配置。

通过 `LogcatHook.getStatistics()` 读取当前进程累计的 accepted、filtered、dropped、skipped、invalid、truncated。truncated 是已入队条目的子集。关闭和重新打开均保留计数。采样计数期间其他线程可以继续写入。

可选方案包括仅集成显式 Java/C 门面，适合须保留已有定制 Logger 的宿主。公开接口不能读取或链接未知的既有回调。代码和测试使用 NDK 公布的接口。[Android NDK Logging](https://developer.android.com/ndk/reference/group/logging)
