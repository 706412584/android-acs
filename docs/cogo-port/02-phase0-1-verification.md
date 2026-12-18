# 02 Quick Build · 阶段 0–2 实施与实机验证记录

> 日期：2026-12-18
> 参考：[02-quick-build.md](02-quick-build.md) §4 / §5 阶段 0–2
> 设备：黑鲨 SKW-A0（`9c18cb30`，Android 10 / API 29，MIUI）
> 测试工程：`UbuntuSvcTest3`（`com.example.ubuntusvc3`，多 flavor `arm64`/`v7a`，选中变体 `arm64Debug`）

## 产物（本轮）

### 新增 Gradle 模块（`settings.gradle.kts` 注册）
- `:quickbuild:protocol` — `DaemonProtocol.kt`（CoGo 原文，改包名）+ 2 个测试 + `testFixtures`
  `OfflineGuard`；JVM 单测通过。
- `:quickbuild:runtime` — 纯 Java AAR（`quickbuild-runtime`，`minSdk 26`，AIDL，无第三方依赖）；
  AAR metadata 显式 `minCompileSdk=26`、`coreLibraryDesugaringEnabled=false`（否则注入用户工程会
  被 `checkAarMetadata` 拒绝：`compileSdk 37.2` / 要求 core library desugaring）。
  Android 10 上 3 个 POSIX-only 测试（symlink/只读目录）标 `@DisabledOnOs(OS.WINDOWS)`，其余通过。
- `:quickbuild:daemon` — `DaemonMain`/`DaemonService`/`IncrementalCompiler`/`JavaCompileStep`/
  `JavaSourceAbi`/`FinalStripper`/`DexTool`/`Aapt2Link`/`ProtocolCodec`/`RequestRouter`；
  依赖 Kotlin BTA 2.3.21、gson 2.13.1、ASM 9.9、`kotlin-reflect` 2.3.21、coroutines 1.10.2；
  `daemonJar`（`quickbuild-daemon.jar`，无版本后缀）+ `stageDaemon`（含
  `compose-compiler-plugin.jar`）；与 `tooling:plugin` 的 `ClassOpener` 的 parity 测试通过。
  测试中依赖 POSIX 权限/`/bin/sh` 的用例标 `@DisabledOnOs(OS.WINDOWS)`，其余通过。
- `:quickbuild:core` — Android 库（`namespace com.tom.rv2ide.quickbuild`，AIDL 复用
  `../runtime/src/main/aidl`）；`domain/data/service` 全量移植；`COGO_INJECTED_COMPONENTS`
  改为 ACS 的 `com.tom.rv2ide.logsender.LogSenderService` / `…LogSenderUtilsInstaller`；
  `ProjectStorageKey` 复制到 `quickbuild.data`。**新增**：`ChangeClassifier.resourcesLiveReloadable`
  与 `QuickBuildSessionManager.resourcesLiveReloadable`（见下「阶段 2 结论」）。JVM 单测通过
  （Windows 下 `/bin/sh` 脚本驱动的 `DaemonProcessClient*` 用例标 `@DisabledOnOs(OS.WINDOWS)`；
  路径/`File.path` 比较类用例改为平台无关）。

### Gradle 插件（`tooling:plugin`）
- 新增 `com.tom.rv2ide.gradle.QuickBuildPlugin` 与 `quickbuild/` 包（Manifest 变换、组件代理、
  Proxy 源生成、Payload 分流/dex、setup.json、ClassOpener 等），`tooling:plugin` 的 compileOnly
  AGP 升到仓库版本 9.2.0（`LogSenderPlugin` 改用 `finalizeDsl` 读 `isDebuggable` 以避开 AGP 9
  对 `beforeVariants.debuggable` 的错误级弃用）；新增 `quickBuildPluginJar` fat jar（插件类 +
  runtimeClasspath，含 ASM）打进 APK assets。
- **设备侧注入不走 Maven Central 的不可变 `rv2ide-gradle-plugin:1.0.0`**：`QuickBuildArtifactStager`
  暂存 `acs-quickbuild-plugin.jar` 并生成 `acs-quickbuild.init.gradle`（把 jar 加进每个工程
  `buildscript` classpath，`afterEvaluate` 按 `-Pacs.quickbuild.enabled=true` apply
  `QuickBuildPlugin`）；`GradleQuickBuildProvisioner` 把 `--init-script <路径>` 作为**按次参数**
  传给 `BuildService.executeTasks(tasks, arguments)`（不改用户工程、不影响其他构建）。
- `tooling:plugin-config` 新增 `QuickBuildConfig`（`acs.quickbuild.enabled` /
  `runtimeAar` / `baselineGeneration`）。

### `:app` 集成（`core/app/src/main/java/com/tom/rv2ide/quickbuild/`）
- `QuickBuildGate`（`DevOpsPreferences.quickBuildEnabled`，默认关；debug 构建另认
  `/sdcard/Download/AndroidCodeStudio.quickbuild` 文件旗标）。
- `QuickBuildGraph`（手工依赖图替代 Koin）：`ProxyAppConnections.INSTANCE`、`DaemonProcessClient`、
  `DeployChannel`、`AndroidInstalledPackages`、`QuickBuildClobberCheck`、`ProxyAppInstaller`
  （`QuickBuildInstallSession`：独立 `QuickBuildInstallReceiver` + `QuickBuildInstallBroadcasts`，
  与 Standard Run 的 EventBus 安装流分开；MIUI 回退 intent 安装，`lastUpdateTime` 兜底）、
  `GradleQuickBuildProvisioner`、`QuickBuildOutputNarrator`、`GenerateSourcesDeferral`、
  `QuickBuildSessionManager`（单线程 `QuickBuildSession` dispatcher；`assetsLiveReloadable` /
  `resourcesLiveReloadable` = `SDK_INT >= 30`）。
- `EnvironmentQuickBuildPaths`（`DaemonJdkResolver` 选 ≥21 的 JDK；d8/android.jar 取
  `$ANDROID_HOME/build-tools|platforms` 最新版；aapt2 走 `Aapt2Selector`）、
  `QuickBuildArtifactStager`（runtime AAR / plugin jar+init script / daemon zip，zip-slip 防护，
  install stamp 跳过重复解压）、`AndroidProxyAppLauncher`、`QuickBuildSaveHook`
  （订阅 `DocumentSaveEvent` → `onFileSaved`）、`QuickBuildClobberUi`（替换已装 App 的确认框）、
  `ApkSigningBlock`（进程内解析 APK Signing Block v2/v3 取签名证书 SHA-256 ——
  `PackageManager.getPackageArchiveInfo` 在 system_server 读不到应用私有构建目录，Android 10 返回 null）。
- 接入点：`EditorActivityActions.register`（门控开启才注册 `QuickBuildAction`）、
  `ProjectHandlerActivity.postProjectInit`（预热图 + 收集 status/messages/notices 到状态栏/flashbar）、
  `ProjectHandlerActivity.onResume`（`onHostForegrounded` 重试停靠会话）、
  `ProjectManagerImpl.resourceChangeBuild` 钩子（资源保存走 `GenerateSourcesDeferral`）。
- `core/app/build.gradle.kts`：`StageQuickBuildAssetsTask` 把 `quickbuild-runtime.aar`、
  `acs-quickbuild-plugin.jar`、`quickbuild-daemon.zip` 放进 `assets/data/common/`；
  依赖 `:quickbuild:core`；manifest 注册 `QuickBuildInstallReceiver`（不导出）。
- 资源：`core/resources` 新增 `values/quick_build_strings.xml`（CoGo 原文，67+2 条）与
  `ic_quick_build*.xml`。

### JVM 单测（`core/app/src/test/java/com/tom/rv2ide/quickbuild/`）
`DaemonJdkResolverTest`、`ApkSigningBlockTest`（合成 v2/v3 签名块）、
`QuickBuildArtifactStagerTest`（解压/时间戳/zip-slip/init script）、
`QuickBuildClobberConfirmationTest` — 全部通过。

## 阶段 0 实机验证（通过）

流程：`adb shell touch /sdcard/Download/AndroidCodeStudio.quickbuild` → 打开工程 → 点工具栏闪电按钮
（desc `Quick Build`）→（槽位有普通 App 时弹 `Replace the installed app?` 确认，确认后继续）→
Gradle 构建 proxy app → MIUI 系统安装页点「安装」→ 安装成功页点「打开应用」。

关键日志（`adb logcat`）：
```
QB-SessionManager: Idle -> Provisioning on QuickBuildTapped(wroteSomething=false)
QB-ArtifactStager: Staged quick-build runtime AAR / plugin jar + init script / 16 daemon files
ToolingApiServerImpl: Received request to run tasks: [:app:assembleArm64Debug] arguments=[-Pacs.quickbuild.enabled=true, -Pacs.quickbuild.runtimeAar=..., -Pacs.quickbuild.baselineGeneration=8, --init-script, .../acs-quickbuild.init.gradle]
QB-InstallSession: MIUI device: falling back to intent-based installer (no broadcast verdict)
QB-ProxyConnections: Quick-build session accepts proxy app com.example.ubuntusvc3 (uid 10389)
QB-DaemonClient: [quickbuild-daemon] started (pid=16687)
QB-DaemonClient: configured: project=... classpath=49 entries, snapshots in 12083ms, scratch fs=ext4
QB-ProjectWatcher: Project watcher started: 45 inotify dirs + 2000ms poll
QB-SessionManager: Provisioning -> Ready(generation=8) on ProvisioningSucceeded(generation=8)
QB-SessionManager: Ready -> Building(deployedGeneration=8, warmingCompiler=true) on WarmCompileStarted
QB-DaemonClient: compile ok: 1 changed of 1 in 36349ms (kotlin=36320ms ...)
QB-DaemonClient: dex ok: .../out/dex/classes.dex in 5371ms (strip=130ms d8=5214ms over 5 classes)
QB-Runtime: baseline payload loaded (484340 bytes, gen 8)
QB-HostService: Proxy app com.example.ubuntusvc3 connected at generation 8
QB-Runtime: connected to CoGo (running gen 8)
QB-Runtime: keep-alive bound; this process is no longer freezer-eligible
前台活动 = com.example.ubuntusvc3/.proxies.Proxy0Activity
```
- `setup.json`（schema 2）生成在重定向构建目录，含 `proxyAppId`/`entryActivity`/`components`
  （`Proxy0Activity` 代理）/`apkPath`/`classpath`/`payloadJars`/`sourceRoots`/`minApi` 等。
- 签名拒绝：已装 App 证书 `1d93b469…` 与旧构建证书不同 → `ForeignAppInstalled` 拒绝覆盖；
  卸载该测试 App 后正常安装（`ApkSigningBlock` 解析结果与 `apksigner` 一致）。
- 安全门：无会话时 proxy app 的 `connect()` 被 `QuickBuildHostService` 拒绝
  （`SecurityException: Rejected connect from uid 10389 (expected no live session)`）。
- flag 关闭：工具栏无 `Quick Build`，`QB-Gate: isEnabled=false`，无 `QB-Graph` 日志（不解压资产/不建图）。

已知 MIUI 行为：系统安装页在前台时 `switchToProxyApp` 的 launcher 启动会被 Android 10 后台启动限制
静默拦下（日志显示 answered，但未切前台）；安装成功后点「打开应用」或从桌面打开即可，回连正常。

## 阶段 1 实机验证（通过）

- 编辑器/外部原地写入 `app/src/main/kotlin/com/example/ubuntusvc3/MainActivity.kt`
  （`cat > file`）→
```
QB-SessionManager: Watcher batch: 1 modified [MainActivity.kt], 0 removed []
QB-SessionManager: Ready(generation=8) -> Building(deployedGeneration=8) on BuildStarted
QB-DaemonClient: compile ok: 1 changed of 1 in 7467ms (kotlin=7459ms) / dex ok ... in 868ms
QB-ReloadExecutor: quickbuild-e2e: gen=9 trigger=... compileDone=... deploySent=... reloadLive=...
QB-SessionManager: Building -> Deployed(generation=9, buildDurationMillis=9423, restarted=false) on BuildSucceeded
QB-Runtime: generation 9 reached the screen; keeping it as the fallback
```
  UI 文本由 `状态：已停止` 变为 `QB状态：已停止`（代码改动生效，无 Gradle、无重装）。
- 越界文件回退：`sed -i` 产生的临时文件 `MainActivity.ktSaRR0G` 被分类为
  `UNSUPPORTED_FILE_CHANGED` → `Ready -> Invalidated -> Provisioning(rebaseline)`，
  daemon 关闭（`releasing previous session's tools`/`exiting`），重跑 Gradle 重建 proxy app；
  后台无法拉起 MIUI 安装页时 `ProxyAppInstaller` 报 `ReinstallReturnToCoGo` → 会话停靠
  `Invalidated(awaitingRetry=true)`，proxy app 顶部显示 runtime 状态横幅
  `Update needs your OK in Code on the Go - switch back to approve it / This app is running the last working version`；
  回到 IDE 前台 `onHostForegrounded` 触发重试。

## 阶段 2：资源热更（部分结论）

- 资源链路本身工作：改 `res/values/strings.xml` / `themes.xml` + `colors.xml` →
  `Watcher batch` → `relink ok: .../linked-res.apk in 1637ms (aapt2compile=125ms link=1448ms)`
  （随包 aapt2 37.0.0，`--stable-ids` + libraryResources）→ `Deploy(gen=10/11)` →
  `QB-Runtime: generation N reached the screen`；重启 proxy app 也能
  `restored persisted resources for gen N`。
- **但 API 29 上 legacy 资源换表不生效**：改主题 `android:windowBackground` 与 `app_name` 后，
  运行中 Activity 重建、以及新进程从持久化恢复资源后，UI 仍显示旧值（`QB状态[UbuntuSvcTest3]`，
  非 `…-R`；背景色未变）。`LegacyResourceSwap.addAssetPath` 返回非 0 cookie 且无异常，但查表仍命中
  原始 APK 的包（先加入者优先）。与 CoGo 文档「API 28/29 资源路径从未真机验证」一致。
- 按设计 §4.8/§5 阶段 2 的约定实现保守回退：
  `ChangeClassifier(resourcesLiveReloadable = false)`（API<30）把含资源变更的批次路由到
  `FullGradleBuild(UNSUPPORTED_FILE_CHANGED)`；`QuickBuildGraph` 以 `SDK_INT >= 30` 传参；
  资产仍走既有 `assetsLiveReloadable` 回退。单测 `ChangeClassifierTest` 新增两条覆盖
  （资源变更回退、纯代码仍走 CodeOnly）。
- `GenerateSourcesDeferral` 已接 `ProjectManagerImpl.resourceChangeBuild` 钩子（图构建时替换为
  `notifyResourceSaved`）。

## 未完成（后续阶段）
- 阶段 2 剩余：在 API 30+ 设备上验证资源/资产热更（当前仅有 Android 10 测试机）；
  API 29 上资源回退后的整链路复测；`QuickBuildProjectSupport`/安装确认超时/拒绝的仪器测试。
- 阶段 3：restart deploy（含 service/provider/自定义 Application 的工程，如本测试工程自带
  `UbuntuServerService`）、`QuickBuildPrebuildStagger` 预构建、Standard Run 竞争门控（SlotBusy 已实现，
  Standard Run 侧确认未接）、长按下拉菜单/插件 API、完整 UI 状态与指标。
- 阶段 4：边界/性能/文档收尾。
