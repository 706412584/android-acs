# 开发环境（DEVELOPMENT）

> 操作规则总览在 `CLAUDE.md`；本文给出本地（Windows）与 CI 的完整命令。环境即文档，避免两处漂移。

## 本地构建（Windows + Git Bash）

```bash
# JDK 21 用于构建（不是设备上的 JDK）
export JAVA_HOME="C:/Users/70641/.gradle/jdks/eclipse_adoptium-21-amd64-windows.2"

# 依赖已缓存时加 --offline；中文 Windows 控制台是 GBK，输出过 iconv
./gradlew :core:app:assembleDebug --offline 2>&1 | iconv -f GBK -t UTF-8 -c

# 每次编译完释放 Gradle daemon（内存紧张时也清理 KotlinCompileDaemon/GradleDaemon）
./gradlew --stop
```

- 本机 `GRADLE_USER_HOME=D:\android\gradle-home`（所有会话共用）。
- 构建/测试任务与模块见 `ARCHITECTURE.md`；测试约定见 `docs/testing.md`。
- 长命令（>60s）先说明在跑什么与预计耗时；状态行可观测；只把只读命令放后台。

## 签名（本地实机测试密钥）

`core/app/build.gradle.kts` 从环境变量读签名密码。本地覆盖安装黑鲨上的包必须用 `D:/android/keys/acs-debug-signing.jks`：

```bash
JAVA_HOME="C:/Users/70641/.gradle/jdks/eclipse_adoptium-21-amd64-windows.2" \
SIGNING_STORE_FILE="D:/android/keys/acs-debug-signing.jks" \
SIGNING_STORE_PASSWORD=android SIGNING_KEY_PASSWORD=android SIGNING_KEY_ALIAS=AndroidCS \
./gradlew :core:app:assembleDebug --offline
```

- 仓库内 `signing/signing-key.jks` 是 upstream 密钥（密码只在 GitHub secret），本机无法还原。
- Release 构建额外 `-x lintVitalRelease`，并补 `core/app/build/intermediates/l8_art_profile/release/l8DexDesugarLibRelease/baseline-prof.txt`（见 `CLAUDE.md`）。
- **不要卸载设备上的 ACS**（会丢 3.7G 数据）；覆盖安装前用 `apksigner verify --print-certs` 比对证书，不看 `dumpsys package` 的内部哈希。

## 设备

| 设备 | adb serial | 系统 | 用途 |
|---|---|---|---|
| 黑鲨 SKW-A0 | `9c18cb30` | Android 10 / API 29 | 实机测试主设备 |
| PJA110 | `adb-ad843de-OS8vOG._adb-tls-connect._tcp` | Android 16 / API 36 | 日常手机（`run-as` 被拒） |

- `minSdk=26`、`targetSdk=28`、`compileSdk=37`（minor 2，平台目录 `android-37.2`）。
- UI 自动化用 `android-ui-test` 技能（uiautomator2，venv `D:/android/u2-venv`）；不要手写坐标点击。
- 实机验收：功能以日志触发为准；安装/开关类功能关闭时也要证明不触发。

## CI

- `.github/workflows/asm_build.yml`：构建 APK（debug/release、常规/CN）、打包检查（`tools/verify-apk-packaging.py`）、发布与更新清单。
- `.github/workflows/checks.yml`：单测 + build-logic 测试 + 零测试守卫 + Python 工具自检
  （`tools/cgt-export`、`tools/test_plugin_sdk_package.py`）与 plugin-api 源码/ABI 快照（见 `docs/testing.md`）。
- 组件源发布必须三源同步（GitHub + Gitee；资产名与内容一致，>100MB 按 95MB 分卷）——见 `CLAUDE.md`。

## 工具链版本

- AGP 9.2.0 / Gradle 9.6.1 / Kotlin 2.3.21 / KSP 2.3.14 / JDK 21（构建机）。
- AGP 9 兼容开关：`android.builtInKotlin=false` + `android.newDsl=false`（保留 `kotlin-android` + `kapt`）。
- `external/logwire` 钉 `compileSdk 36` / `languageVersion 2.1`（勿动，见 ADR 0005）。

## flox 决策

不引入 flox：其 manifest 系统列表不含 Windows，本仓库构建在 Windows 上（Git Bash + JDK 21 + `--offline`）。若未来有 Linux/macOS 贡献者，可另行补充。

## Git 钩子

- 安装脚本：`scripts/install-git-hooks.sh`（Git Bash）/ `scripts/install-git-hooks.bat`（cmd）。
- 钩子：`pre-push` 运行 `spotlessCheck`（若已启用 Spotless）并给出架构评审提示（见 `REVIEW.md`）。
- 提交规范见 `.commitlintrc.js` 与 `CONTRIBUTING.md`。
