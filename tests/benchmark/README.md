# 性能复验

在已配置项目 JDK/SDK 的主机运行 `python tests/benchmark/run.py --serial <测试模拟器> --abi armeabi-v7a --compare --sustain --size`。工具生成独立 R8 Release 宿主。输入均为合成的 128 字节 ASCII 正文，单、四生产者各发起十万次写入。持续测试为四线程，每线程间隔约 10 毫秒，运行五分钟。SDK 同步及关闭后通过产品 Parser 逐段核对记录条数。

报告给出调用延迟的 p50/p95/p99、到屏障完成的总耗时、屏障耗时、进程 CPU 毫秒、20 毫秒采样的 JVM/Native 堆峰值、队列条数/字节峰值和文件字节数。基准统计由 `am instrument` 返回，路径为 `artifacts/test-runs/bench-*/`。测试 APK 的缓存均在自身沙箱中。体积对照使用相同的 R8 宿主、Kotlin 运行库和签名，分别构建空入口与 SDK 入口。

运行 `python tests/benchmark/size.py` 可单独复验签名 Release APK 的实际增量。收敛候选的同签名 Java 最小宿主与空入口对照，三 ABI 通用包增加 312,207 B，ARM64 增加 128,100 B，ARMv7 增加 104,102 B，x86_64 增加 131,646 B。每个 APK 都核对了实际入包的 ABI。单项结果与 SHA-256 见 `size-dc7aa1e9150d/size.json`。

## v0.1 实测

API 30、4 KB、ARMv7 转译，同一 Release 基准宿主和 128 字节输入。延迟为微秒，单次运行。PebbleLog 关闭 Logcat，使用默认有界队列；同步关闭后逐条回读。下表中其他库的数字为入口调用返回数。CPU、堆峰值、文件大小和屏障耗时的原始 JSON 位于 `bench-b7f6ef71ea64`。

| 后端 | 生产者 | 返回成功 / 100,000 | p50 / p95 / p99（µs） |
|---|---:|---:|---|
| PebbleLog | 1 | 100,000 | 41.1 / 89.7 / 242.5 |
| PebbleLog | 4 | 61,493 | 31.9 / 51.5 / 217.4 |
| Android Logcat | 1 | 100,000 | 25.4 / 68.9 / 92.9 |
| Android Logcat | 4 | 100,000 | 23.9 / 65.4 / 817.7 |
| Xlog 1.2.5 | 1 | 100,000 | 54.0 / 72.2 / 173.3 |
| Xlog 1.2.5 | 4 | 100,000 | 55.1 / 107.6 / 6,399.5 |
| Logan 1.2.4 | 1 | 100,000 | 20.9 / 31.7 / 53.5 |
| Logan 1.2.4 | 4 | 100,000 | 19.9 / 29.9 / 52.6 |

四线程突发时 PebbleLog 报告 38,507 次 QUEUE_FULL，队列峰值为 7,936 条和 1,063,424 字节。同步到关闭后回读数与 61,493 次 ACCEPTED 相符。五分钟定速测试中，77,426 次请求全部入队并读回，CPU 20,958 ms，Flush 11.8 ms，两个文件共 14,416,058 字节。API 34 x86_64 上另行测得四线程 98,310 条已同步、1,690 次队满、25,719 条/秒有效落盘吞吐。该模拟器的运行编号为 `bench-e226e0ff426d`。

相同签名和 Kotlin 运行库的 R8 小宿主，空包 22,325 字节，接入后 214,223 字节，三 ABI 通用 APK 增加 191,898 字节。AAR 中的 ARMv7、ARM64、x86_64 原生库在最终 APK 内分别占 46,252、60,280、61,152 字节。结果随宿主已有依赖、对齐和 R8 保留范围变化。

对照库仅随测量 APK 构建，脚本按 SHA-256 校验固定的 Maven AAR。腾讯 Mars Xlog 1.2.5 使用 MIT 许可，包含自己的 Native 引擎和共享 C++ 运行库；该 AAR 仅有两个 ARM ABI。美团 Logan 1.2.4 使用 MIT 许可，自带 Native 库和其内部编解码，测试为合成数据生成临时测试参数。两种旧版 AAR 用于复现上游公开接入方式。对照库的异步入口无逐条持久化确认，报告记录返回次数和实际产生的文件大小。系统 Logcat 记录调用返回。各宿主仅在同一设备、ABI 和负载下比较，正式 SDK 的二进制增量单独测量。[Mars](https://github.com/Tencent/mars) · [Logan](https://github.com/Meituan-Dianping/Logan)
