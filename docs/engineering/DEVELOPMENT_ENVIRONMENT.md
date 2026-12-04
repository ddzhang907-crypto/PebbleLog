# PebbleLog Android 开发环境

本基线适用于开发机和 CI。仓库已提供 Gradle Wrapper、Android Library 和 Sample。命令行构建使用 JDK、Android SDK 命令行工具和 Wrapper，Android Studio 可选。环境检查与设备自动化脚本按 [H2 实施计划](../implementation/plan.md) 分步交付。

## 版本基线

| 项目 | 固定值 | 工程配置与检查点 |
|---|---|---|
| JDK | 23 | 用 `java -version`、`javac -version` 和 Wrapper 的 `--version` 核对命令行及 Gradle Daemon 使用的 JDK |
| Java / Kotlin 字节码 | JVM 1.8 | Java 的 `sourceCompatibility`、`targetCompatibility` 均为 1.8，Kotlin 的 `jvmTarget` 为 1.8。抽查两种语言的 class 文件，主版本应为 52 |
| Gradle Wrapper | 9.6.0 | 使用 `gradle-9.6.0-bin.zip`，将官方 SHA-256 固定到 `distributionSha256Sum` |
| Android Gradle Plugin | 9.4.1 | 在项目公共构建配置中统一声明 Android Library 和 Application 插件版本 |
| Kotlin | AGP Built-in Kotlin 2.2.10 | 由 AGP 提供。模块不额外应用 `org.jetbrains.kotlin.android`，也不覆盖其编译器版本 |
| Gradle DSL | Groovy | 使用 `settings.gradle` 和 `build.gradle`。Android 管理层和 JNI 声明使用 Kotlin |
| compileSdk | 37.0 | SDK 包 `platforms;android-37.0`。在 AGP 的 `compileSdk` 中选择 `release(37)` 和 `minorApiLevel = 0` |
| targetSdk | 37 | Sample 宿主以 API 37 为目标 |
| minSdk | 23 | Library、Sample 和 Native 的最低 Android API 对齐到 23 |
| SDK Build Tools | 36.0.0 | `buildToolsVersion` 固定版本，使用该目录中的 `zipalign` |
| NDK | 29.0.14206865（r29） | `android.ndkVersion` 固定完整修订号，使用 SDK 中并行安装的 NDK |
| CMake | 3.22.1 | 固定 `android.externalNativeBuild.cmake.version`，使用 SDK 对应版本的 CMake 和 Ninja |
| C++ | C++17 | CMake 目标要求 C++17，JNI Native 方法由 C++ 实现 |
| 目标 ABI | `arm64-v8a`、`armeabi-v7a`、`x86_64` | 三者均须产出并检查交付的 Native 库，含第三方预编译库 |

**兼容依据。** Gradle 从 8.10 起支持在 Java 23 上运行。AGP 9.4 系列列出的 Gradle 最低及默认版本均为 9.6.0，JDK 最低要求为 17，Build Tools 为 36.0.0。项目指定 JDK 23 运行构建，并单独固定 NDK r29。工程共用[Android 模块配置](../../gradle/android-common.gradle)。[Gradle 9.6.0 的 Java 兼容矩阵](https://docs.gradle.org/9.6.0/userguide/compatibility.html) · [AGP 9.4 兼容表](https://developer.android.com/build/releases/agp-9-4-0-release-notes)

AGP 9.4.1 的发布 POM 声明 `kotlin-gradle-plugin:2.2.10`。Android 官方列出的 API 37.0 最低 AGP 为 9.1.1，编译用次版本 0，目标 API 为 37。[AGP 9.4.1 发布 POM](https://dl.google.com/dl/android/maven2/com/android/tools/build/gradle/9.4.1/gradle-9.4.1.pom) · [Built-in Kotlin 配置](https://developer.android.com/build/migrate-to-built-in-kotlin) · [API 与 AGP 对照](https://developer.android.com/build/releases/about-agp) · [Android 17 SDK 配置](https://developer.android.com/about/versions/17/setup-sdk)

`gradle/wrapper/gradle-wrapper.jar` 随仓库提交。更新 Wrapper 时核对 JAR 与分发包各自的官方校验值。9.6.0 的 Wrapper JAR SHA-256 为 `497c8c2a7e5031f6aa847f88104aa80a93532ec32ee17bdb8d1d2f67a194a9c7`，分发包校验值记录在 [Wrapper 配置](../../gradle/wrapper/gradle-wrapper.properties)。[官方 Wrapper JAR SHA-256](https://services.gradle.org/distributions/gradle-9.6.0-wrapper.jar.sha256)

## Git 管理边界

| 类别 | 内容 | 在另一台电脑上恢复 |
|---|---|---|
| 公共配置，提交 Git | `gradlew`、`gradlew.bat`、`gradle/wrapper/` 中的 JAR 和 properties、公共 `gradle.properties`、Groovy 工程配置、CMake 配置、Ruler 规则与 Skills、验证脚本和本文。工程文件及脚本在各自 H2 任务中提交 | 从同一提交检出。Wrapper 校验分发包，构建脚本固定插件和 SDK 组件版本。[Ruler 工具链](RULER_TOOLCHAIN.md) |
| 本机配置，留在 Git 外 | `local.properties` 的 SDK 路径、JDK 安装路径、Gradle 缓存、IDE 个人配置、AVD、设备序列号、`build/`、`.cxx/`、`artifacts/` | 重新选择本机目录、安装组件、创建设备。缓存和构建产物可重新生成 |
| 敏感配置，留在 Git 外 | 签名库、密码、令牌及设备私钥。只共享变量名或占位模板 | 从项目认可的凭据管理渠道单独取得，按需注入本机或 CI。H2 的 Debug 验证无需发布凭据 |

仓库根目录的 `local.properties` 由每台电脑自行创建。将占位符替换为本机 SDK **绝对**路径，Windows 路径使用正斜杠。

```properties
sdk.dir=<本机 Android SDK 根目录>
```

如后续任务需要签名，可共享下列模板。实际值保存在个人凭据管理器或 Git 忽略的本地文件中。

```dotenv
SIGNING_STORE_FILE=<本机受保护的签名库路径>
SIGNING_STORE_PASSWORD=<由凭据管理器注入>
```

## 新电脑恢复顺序

1. Clone 仓库，进入仓库根目录，用 `git status --short --branch` 确认检出版本。先对照实施计划，确认本次检出的提交已包含要运行的工具。
2. 从 JDK 发行方取得适合本机的 **完整 JDK 23**，核对发行方校验信息后安装或解压。将当前终端的 `JAVA_HOME` 指向该 JDK，并将其 `bin` 放在该终端 `PATH` 首位。核对 `java -version`、`javac -version` 均为 23。如使用 IDE，将其 Gradle JDK 指向同一 JDK。[JDK 23 发行档案](https://jdk.java.net/archive/)
3. 从 Android SDK 下载页取得 **Command line tools only**，按 `cmdline-tools/latest/bin` 布局解压到自行选择的 SDK 根目录。以下 PowerShell 命令供新机配置使用，`ANDROID_HOME` 仅在当前进程中设置。先阅读并接受所需组件的许可证，再安装。[命令行工具下载](https://developer.android.com/studio#command-line-tools-only) · [sdkmanager 用法](https://developer.android.com/tools/sdkmanager)

   ```powershell
   $env:ANDROID_HOME = Read-Host '本机 Android SDK 根目录'
   $sdkManager = Join-Path $env:ANDROID_HOME 'cmdline-tools/latest/bin/sdkmanager.bat'
   & $sdkManager "--sdk_root=$env:ANDROID_HOME" --licenses
   & $sdkManager "--sdk_root=$env:ANDROID_HOME" 'platform-tools' 'platforms;android-37.0' 'build-tools;36.0.0' 'ndk;29.0.14206865' 'cmake;3.22.1'
   & $sdkManager "--sdk_root=$env:ANDROID_HOME" --list_installed
   ```

4. 按上面的模板填写 `local.properties`。核对组件列表及 `ndk/29.0.14206865/source.properties` 的 `Pkg.Revision`。缺少精确版本时记录缺项，补齐后重查。[NDK 与 CMake 并行安装](https://developer.android.com/studio/projects/install-ndk)
5. 将所选 SDK 的 `platform-tools` 加入当前终端的 `PATH`，运行 `adb version` 和 `adb devices -l`。真机须启用 USB 调试并接受本机授权。使用模拟器时，通过 SDK Manager 安装 `emulator` 和所需系统镜像，用 `avdmanager` 创建 AVD，再用 `emulator -avd <AVD名称>` 启动。分别准备可运行的 4 KB 与 16 KB 设备或镜像，按序列号执行 `adb -s <serial> shell getconf PAGE_SIZE`，应分别返回 4096 和 16384。[16 KB 模拟器镜像和设备检查](https://developer.android.com/guide/practices/page-sizes)
6. 运行 `.\gradlew.bat --version` 和 `.\gradlew.bat tasks --all` 核对 Gradle 9.6.0、JVM 23 和实际任务。构建 Release 可执行 `.\gradlew.bat :pebblelog-android:assembleRelease :pebblelog-sample:assembleRelease`，Debug 对应任务为 `assembleDebug`。执行 `./scripts/doctor.ps1` 可核对版本、SDK 组件及在线模拟器的实测页大小。用 `-Serial @('emulator-5554','emulator-5556')` 可指定本次检查的设备。缺组件或指定目标不可用时命令返回错误。首次运行须能访问固定分发包及依赖仓库。`gradle-9.6.0-bin.zip` 的校验值为 `bbaeb2fef8710818cf0e261201dab964c572f92b942812df0c3620d62a529a01`。[Gradle 官方 SHA-256](https://services.gradle.org/distributions/gradle-9.6.0-bin.zip.sha256)
7. 执行 `./scripts/run-sample.ps1 -Serial emulator-5554 -Variant Release` 可构建、安装并冷启动 Sample，也可用 `-Apk <path>` 指定现有产物。脚本按本次进程和 SDK 标签读取 Logcat，保存 APK 校验值、安装、启动及 JNI 实测结果。运行 `./scripts/verify.ps1 -Level fast` 检查主机，再用 `-Level device -Serial <serial>` 或 `-Level full -Serial <serial>` 验证指定设备。缓存完整时可传 `-Offline`。Windows 桌面格式测试默认使用 Visual Studio 2022 C++ Build Tools，也可指定有效的 `CMAKE_GENERATOR`。报告归入 `artifacts/test-runs/<run-id>/`，分别记录 ELF、APK ZIP 和设备实测结果。三项判据和覆盖范围见[测试策略](../testing/strategy.md)及[基线决策](../adr/0002-android-build-baseline-and-page-size.md)。
