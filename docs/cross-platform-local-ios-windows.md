# 跨平台模板本地出 iOS / Windows 包可行性调研（2026-12-15）

**结论：iOS 有开源路线但仅 Flutter 在手机 arm64 上现实（中等概率，受 Xcode.xip 合规与签名链限制）；Windows 仅 Compose Multiplatform 可做非官方自研打包（中高概率），Flutter / React Native 基本不可行。**

现状：ACS 的 Compose Multiplatform、React Native、Flutter 三个跨平台模板本地只出 Android APK；
iOS / 桌面 / Web 由模板自带 GitHub Actions workflow 在 macOS / Windows / Linux runner 云端出包。

## iOS

### 关键项目：arxdeus/xcross

- 仓库：<https://github.com/arxdeus/xcross>（AGPL-3.0，2026-07 创建，2026-12-14 v2.3.1，约 234★）
- 在 Windows / Linux 本地完成 iOS 编译、签名、装真机（iOS 17+）、热重载与 TestFlight 上传；
  不调用 `xcodebuild`：官方 Swift 6.4+ 与 LLVM（clang 20+、ld64.lld 19+）交叉编译
  `arm64-apple-ios`，用纯 Dart 从用户自备的 `Xcode.xip` 提取 Darwin SDK，
  `pymobiledevice3` / CoreDevice RSD 隧道安装与调试。
- 支持框架：Flutter、Compose Multiplatform、Swift/Xcode/XCUITest 工程；**React Native 未支持**
  （open issue #21）。
- 主机架构矩阵（docs/requirements.md）：
  - Linux aarch64：Flutter 支持，Compose **不支持**（Kotlin/Native 只发布 x64 Linux/Windows 编译器）。
  - Windows ARM64：Flutter 支持，Compose 不支持。
- 发布 `xcross-linux-arm64.tar.gz`（约 31MB）；ELF 解释器
  `/lib/ld-linux-aarch64.so.1`，是 glibc 二进制，**不能直接跑 Termux bionic**，
  需在 ACS 的 Ubuntu proot 内运行；CI 实测覆盖 `ubuntu-24.04-arm`。
- 本地构建版本缺口：Linux/Windows 的 iOS AOT `gen_snapshot` 由
  `arxdeus/xcross_gen_snapshot` 发布，目前最新只到 **Flutter 3.50.3**；
  ACS 本地 Flutter 镜像是 3.51.0-0.2.pre，云端 workflow 用 3.47.7 →
  **release AOT 当前不可用**（debug JIT 不需要 gen_snapshot；可等待/自编 3.51 AOT，
  或把模板钉到 3.50.x）。
- 其他门槛：
  - 需要用户自备完整 `Xcode.xip`（数 GB，Apple 许可，文档要求提取的 SDK 私有保存、
    不得再分发；Apple 许可通常限定 Apple 硬件，产品化有合规风险）。
  - Ubuntu proot 内需另装 glibc 版 Flutter SDK、Swift 6.4 aarch64 工具链、clang/lld；
    磁盘需求 10GB 级，手机内存/耗时未验证。
  - 分发：`xcross flutter build --release --ipa` 可产未签名 `.ipa`；App Store Connect API key
    无设备上传流程文档自标 **unreleased**（测试为模拟 Apple 响应）；真机安装需要
    iPhone 且 USB/Wi-Fi 隧道（proot 下的 USB 访问与 `xcross tunnel` 提权待实测）。
- 官方 Flutter 立场：issue #160175 / #22771 标记 not planned（iOS 必须 Xcode）。

### 其他开源方案

- **Theos**：Linux 可交叉编译 iOS 越狱/rootless 包，依赖从 Xcode 提取 SDK，产出 deb 等，
  不适合作为可上架普通 IPA 路径。
- **zhlynn/zsign**（MIT，约 2k★）：跨平台 IPA 重签（macOS/Linux/Windows/Android/FreeBSD），
  只签名不编译，可配合外部产物签名。

### 概率判断

- Flutter 模板：**中等**。技术上可用 Ubuntu proot + xcross 做 PoC；产品化需解决
  Xcode.xip 合规、3.51 gen_snapshot、签名/上传验证与资源占用。
- Compose Multiplatform：**低**（arm64 Linux 无 Kotlin/Native 编译器；x86_64 仿真不现实）。
- React Native：**低**（xcross 无 RN 支持）。

## Windows

| 模板 | 本地出 Windows 可行性 | 依据 |
|---|---|---|
| Compose Multiplatform | **中高，需自研打包** | JVM 产物跨平台可编译；但官方 `packageMsi/packageExe`（jpackage + WiX）文档明确**不支持交叉编译**，非 Windows 任务直接跳过。替代：Windows JRE + Skiko windows-x64 依赖 + **Launch4j**（跨平台，BSD-3，Linux 需 MinGW binutils 生成 exe）/ zip；JetBrains 文档提及第三方 **Conveyor** 支持在 Linux 交叉构建 Windows 安装包（开源项目免费/商业收费）。本地无法运行验证，安装器/签名需自研。 |
| Flutter | **低** | `flutter build windows` 依赖 Visual Studio/MSVC + Windows SDK（runner 为 C++/CMake）；官方无 Linux→Windows 交叉路径（issue #106992、#77638 仍 open）。Termux 上的 [AmanoTeam/mingw-gcc-cross](https://github.com/AmanoTeam/mingw-gcc-cross) 可出 x86/x86_64 PE，但只适合普通 C/C++，接不了 Flutter Windows 构建链。 |
| React Native | **很低** | [React Native Windows 官方要求](https://microsoft.github.io/react-native-windows/docs/rnw-dependencies)：只能在 Windows 开发（VS2022 + Windows SDK + C++/UWP 工作负载）；维护者在 issue #7527 明确无 Linux 支持计划。 |

## 建议

1. 默认继续走云端 workflow 出 iOS / Windows（已有 macOS / Windows runner job）。
2. 若做本地出包实验：先做 CMP Windows 自定义打包 PoC；再考虑 Flutter iOS + xcross
   的 Ubuntu proot PoC（用户自备 Xcode.xip、明确许可提示、先解决 Flutter 3.51 gen_snapshot）。
3. RN 的 iOS / Windows 本地出包不建议投入。
