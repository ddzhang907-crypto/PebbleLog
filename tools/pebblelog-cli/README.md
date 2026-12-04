# PebbleLog 桌面解码器

用 CMake 3.22.1 或更高版本及 C++17 编译器构建。以下命令从仓库根目录运行，示例为 Windows 的 Visual Studio 生成器。

```powershell
cmake -S tools/pebblelog-cli -B artifacts/cli
cmake --build artifacts/cli --config Release
.\artifacts\cli\Release\pebblelog-cli.exe --jsonl tests/fixtures/v1.pblog
```

输入应为封存段、恢复产生的部分段或停止变动的现场副本。`--jsonl` 是默认输出，`--text` 每行展示一条记录，`--check` 仅校验。标准输出使用 UTF-8；标准错误报告格式版本、诊断、最后一个已验边界、文件字节数和有效记录数。退出码 0 表示全部通过，2 表示仅验证了前缀，1 表示参数、读写或资源错误。部分段仍能导出此前所有完整帧。

`tests/fixtures/v1.pblog` 含三条记录、两个帧和 348 字节。将最后一个字节截去后应返回 `truncated`、`verified=240`、`records=2`。工具与设备导出和恢复共用 C++ Parser，支持默认 v1 和可选 LZ4 的 v2。对于 AES-GCM 原件，工具返回退出码 2、`key_required` 和零条记录。可在持有原密钥的应用中显式导出 JSONL 或文本。[加密导出](../../docs/engineering/V02_INTEGRATION.md)

三端复验需要 Python 3、已构建的 CLI、Debug Sample APK。在配置了 `ANDROID_HOME` 的终端运行 `python tools/pebblelog-cli/verify.py --cli artifacts/cli/Release/pebblelog-cli.exe --serial <测试模拟器>`。脚本向指定模拟器安装 Debug 测试宿主，逐字段比较相同五个 v1 合成文件及由设备 Writer 生成的 v2 压缩段的 SDK 和 CLI 输出，并通过真正的初始化恢复流程核对原件与处置。结果写入 `artifacts/test-runs/pb-corpus-*/`。
