# 02 Quick Build · 阶段 3–4 实施与实机验证记录

> 日期：2026-12-18
> 参考：[02-quick-build.md](02-quick-build.md) §5 阶段 3 / §5 阶段 4 / §6 / §7
> 设备：黑鲨 SKW-A0（`9c18cb30`，Android 10 / API 29，MIUI，adb root）
> 测试工程：`UbuntuSvcTest3`（`com.example.ubuntusvc3`，多模块 `:app`/`:ubuntuservice`/`:proot`，变体 `arm64Debug`）
> 本轮 APK：`android-acs-arm64-v8a-debug-1.0.0+gh.r05-local.apk`（本地 debug 签名 `acs-debug-signing.jks`，覆盖安装）

## 阶段 3 实施内容

### 竞争门控（Standard Run ↔ Quick Build）
- 新增 `core/app/.../services/builder/InternalBuildBracket.kt`、`InternalBuildOutputCapture.kt`（CoGo 移植，
  包名 `com.tom.rv2ide.services.builder`）。
- `BuildService` 新增 `isUserVisibleBuildInProgress`（默认 `= isBuildInProgress`）；
  `GradleBuildService` 覆盖为 `isBuildInProgress && !internalBuild.isHeld`，新增
  `withInternalBuild(progressListener, block)`、`internalBuildInProgress` LiveData、
  `isInternalBuildInProgress`、`takeInternalBuildOutput()`；`wrap()` 的监听器在内部构建期间被抑制，
  输出行进 `InternalBuildOutputCapture` 并转发给内部进度监听器。
- `GradleQuickBuildProvisioner.runProxyAppBuild` 用 `withInternalBuild` 包裹 `executeTasks` 的
  await；失败时取捕获输出 → `QuickBuildOutputNarrator.ProxyAppBuildNarration.failure()` +
  `quickBuildProxyAppFailureSummary()` 作为错误信息；`cancelProxyAppBuild` 在
  `isUserVisibleBuildInProgress` 时拒绝取消用户构建。
- `QuickBuildAction.standardBuildInProgress()`、`BaseBuildAction.prepare`、
  `QuickRunWithCancellationAction.ActionData.isBuildInProgress()` 改读
  `isUserVisibleBuildInProgress`。
- `EditorViewModel` 新增 `isInternalBuildInProgress`；`BaseEditorActivity.onBuildStatusChanged`
  进度条 `visible = isBuildInProgress || isInternalBuildInProgress || isInitializing`；
  `ProjectHandlerActivity.onGradleBuildServiceConnected` 观察 `internalBuildInProgress`；
  `BuildVariantsFragment` 按钮禁用也计入内部构建。

### restart deploy（service/provider/自定义 Application）
- 组件代理 / `DeployPolicy` / `RestartHandoff` / `BootProbation` / `FirstFrameGate` /
  `QuickBuildKeepAliveService` / `QuickBuildRuntime` restart 路径 / `RetainedPayloadStore` 等
  已在 `:quickbuild:core`、`:quickbuild:runtime`、`tooling:plugin` 中移植完毕（本轮核对并实机验证）。
- 实测：测试工程 `:app` 模块新增自定义 `Application`（`com.example.ubuntusvc3.TestApp`，
  `AndroidManifest.xml` `android:name=".TestApp"`），重新 basline 后 `setup.json`（schema 2）
  `components` 记录 `activity MainActivity(Proxy0Activity)` + `application TestApp`；
  代码编辑触发 restart deploy。

### 预构建 / 暖编译 / 生命周期接线（`:app` 层）
- `ProjectHandlerActivity`：
  - `prebuildStagger = QuickBuildPrebuildStagger(editorActivityScope)`；`postProjectInit` 末尾
    `scheduleQuickBuildPrebuild()`（`sessionIsLive` 判定 + `QuickBuildGraphWarmUp.INSTANCE.await()
    ?.onProjectSynced(selectedVariantName())`）。
  - `onTrimMemory(level)` 转发 `quickBuildSessionManager()?.onTrimMemory(level)`。
  - `onExternalGradleBuildFinished()`：`GenerateSourcesDeferral.finishedBuildWasOwn()` 为真时跳过，
    否则 `quickBuildSessionManager()?.onStandardRunCompleted()`；由
    `EditorBuildEventListener.onBuildSuccessful/onBuildFailed` 调用。
  - `onPause`（`isDestroying`）与 `BaseEditorActivity.applyProjectSwitch`/`closeProjectTab` 调
    `restartSession()` teardown。
  - `bindQuickBuildOutput(manager.narrator)`：Build Output 面板绑定会话级叙述器，`onDestroy`
    unbind；项目关闭时 `narrator.reset(untilQuiet = { closing?.awaitTeardown() })`。
  - `PROXY_APP_WONT_STAY_UP` 从 flashbar 改为对话框（`QuickBuildWontStayUpRestart`，
    点击时实时读标准构建门控）。
  - `quickBuildFlashes` 改由 `EditorViewModel.quickBuildFlashes` 持有（配置变更保留失败历史）。
- `SaveFileAction` 与 `EditorHandlerActivity.saveAll`（`processResources`）的
  `generateSources` 改走 `GenerateSourcesDeferral.notifyResourceSaved()`。
- `EditorHandlerActivity`：闪电按钮长按下拉菜单（`res/menu/menu_quick_build.xml`，项：
  Quick Build / Restart session / Help），按 menu item id 找到 `ActionMenuItemView` 设长按；
  「Quick Build」走 `ActionsRegistry.executeAction` 与工具栏点击同一路径；「Restart session」
  受 `QuickBuildAction.isBlockedByStandardBuild()` 门控；「Help」打开 `HelpActivity`。
  新增字符串 `quick_build_help`。

### 测试（`:core:app` JVM 单测）
新增/移植 11 个测试类 84 条用例全部通过（`./gradlew :core:app:testDebugUnitTest --tests
"com.tom.rv2ide.quickbuild.*" --tests "com.tom.rv2ide.services.builder.InternalBuild*" --tests
"com.tom.rv2ide.actions.build.QuickBuild*"`）：
`InternalBuildBracketTest`（19）、`InternalBuildOutputCaptureTest`（6）、
`QuickBuildPrebuildStaggerTest`（10）、`QuickBuildWontStayUpRestartTest`（4）、
`QuickBuildFlashesTest`（17）、`QuickBuildActionPresentationTest`（15）、
`QuickBuildActionSaveOrderTest`（3）以及既有 `DaemonJdkResolverTest`/`ApkSigningBlockTest`/
`QuickBuildArtifactStagerTest`/`QuickBuildClobberConfirmationTest`。

## 阶段 3 实机验证（通过）

日志 tag 均为 `QB-*`（logcat 中为 `I/QB-SessionManager` 等）。

### 1. 预构建 stagger + 内部构建抑制
```
19:05:43.001 I/QB-PrebuildStagger: Deferring the eager Quick Build prebuild by 30000 ms to stay off the project-open spike
19:05:43.052 I/QB-Graph: Quick Build graph built
19:06:13.014 I/QB-SessionManager: Idle(lastStartFailed=false) -> Prebuilding(tapQueued=false, lastStartFailed=false) on PrebuildRequested
19:06:16.721 ToolingApiServerImpl: Received request to run tasks: [:app:assembleArm64Debug] arguments=[-Pacs.quickbuild.enabled=true, -Pacs.quickbuild.runtimeAar=..., --init-script, .../acs-quickbuild.init.gradle]
19:07:45.149 I/QB-SessionManager: Prebuilding -> Idle on PrebuildFinished
```
- 预构建期间（19:06:16–19:07:45）uiautomator 读工具栏：Run 按钮仍是「快速运行」，未变成
  「取消构建」；编辑器输出面板/首次构建提示未被内部构建驱动 → 内部构建监听器抑制生效。
- 用户 tap 不经过 stagger：`Idle -> Provisioning on QuickBuildTapped`（19:08:20）立即触发。

### 2. 完整 provisioning（prebuild 后 tap）
```
19:08:20.902 Idle -> Provisioning on QuickBuildTapped(wroteSomething=false)
19:08:20.981 executeTasks [:app:assembleArm64Debug] ... -Pacs.quickbuild.baselineGeneration=13
19:08:56.423 QB-InstallSession: MIUI device: falling back to intent-based installer (no broadcast verdict)
（MIUI 安装页点「安装」→「打开应用」）
19:10:35.571 QB-Runtime: baseline payload loaded (484624 bytes, gen 13)
19:10:36.336 QB-DaemonClient: configured: ... classpath=49 entries, snapshots in 10080ms, scratch fs=ext4
19:10:36.586 QB-SessionManager: Provisioning -> Ready(generation=13) on ProvisioningSucceeded
19:10:36.602 Ready -> Building(warmingCompiler=true) on WarmCompileStarted
19:11:08.526 daemon: compile ok: 1 changed of 1 in 31919ms (kotlin=31898ms ... ktToCompile=1 ordinal=1)
19:11:13.349 Building -> Ready on WarmCompileFinished
19:11:13.353 daemon: dex ok: .../out/dex/classes.dex in 4815ms (strip=97ms d8=4694ms over 5 classes)
```
- 暖编译期间（19:10:36–19:11:13）Run 按钮保持「快速运行」，不显示取消态。

### 3. 代码热更（Activity-only，无重启）
编辑 `app/src/main/kotlin/.../TestApp.kt`（新增文件）：
```
19:12:45.435 Watcher batch: 1 modified [TestApp.kt]
19:12:48.254 daemon: compile ok: 1 changed of 2 in 2804ms (ktToCompile=1 ordinal=2)
19:12:48.872 daemon: dex ok: ... in 586ms (strip=13ms d8=571ms over 6 classes)
19:12:48.926 QB-ReloadExecutor: quickbuild-e2e: gen=14 trigger=754252886 compileDone=754256306 deploySent=754256313 reloadLive=754256361 compileOrdinal=2
19:12:48.929 Building -> Deployed(generation=14, buildDurationMillis=3475, restarted=false, diagnostics=[])
```
（暖保存 3.5s；`E2eTimeline` 日志含 `compileOrdinal`、`scratchFsType` 在 daemon configure 日志。）

### 4. Manifest 修改 → FullGradleBuild 回退
改写 `app/src/main/AndroidManifest.xml` 加入 `android:name=".TestApp"`：
```
19:13:10.423 Watcher batch: 1 modified [AndroidManifest.xml]
19:13:10.428 Deployed -> Invalidated(reason=MANIFEST_CHANGED, deployedGeneration=14, awaitingRetry=false) on InvalidationDetected
19:13:10.430 Invalidated -> Provisioning(installAutoRetries=0, rebaselineReason=MANIFEST_CHANGED) on ProxyAppRebuildStarted
19:13:10.833 executeTasks ... -Pacs.quickbuild.baselineGeneration=15
19:13:50.937 QB-InstallSession: MIUI device: falling back to intent-based installer
19:14:36.030 QB-ProxyInstaller: no install verdict for com.example.ubuntusvc3 in 45000ms; re-issuing the prompt
（第二次 MIUI 安装页点「安装」→「打开应用」）
19:15:14.809 QB-Runtime: baseline payload loaded (484992 bytes, gen 15)
19:15:15.648 QB-HostService: Proxy app connected at generation 15
19:15:22.199 Provisioning -> Ready(generation=15)
```
- 生成的 `setup.json`（schema 2）`components`：`activity MainActivity`（`proxyClass
  Proxy0Activity`, `launcher: true`）+ `application TestApp`（无 proxyClass，保留真实类名）。
- 转换后的 `AndroidManifest.xml` 核对：`<activity android:name="...proxies.Proxy0Activity">` +
  `<activity-alias android:name="com.example.ubuntusvc3.MainActivity"
  android:targetActivity="...Proxy0Activity" android:exported="true">`；
  `<service android:name="com.tom.rv2ide.ubuntuservice.UbuntuServerService">` 保留真实名（未改名）；
  `<application android:appComponentFactory="com.tom.rv2ide.quickbuild.runtime.QuickBuildAppComponentFactory">`；
  `QuickBuildKeepAliveService` 保留。`:ubuntuservice` 模块的 service 属库模块（不在 app payload 内），
  按设计不进入 restart 敏感集合（`setup.json` 未记录）。
- MIUI 安装页首次启动在 100ms 内被系统拉回 ACS（19:13:50.966 START → 19:13:51.067 前台回
  dev.acs.ide），45s 无 verdict 后 `ProxyAppInstaller` 重发提示并正常显示（符合
  `ReinstallTimedOut` 重试语义）。

### 5. restart deploy（自定义 Application）与重启恢复
编辑 `MainActivity.kt`（`statusView` 文本与 `STOPPED` 状态标签）：
```
19:16:36.065 Watcher batch: 1 modified [MainActivity.kt]
19:16:47.695 QB-PayloadDeployer: Restart deploy of generation 16: APPLICATION com.example.ubuntusvc3.TestApp changed
19:16:47.772 QB-Runtime(25841): restart deploy gen 16 persisted; exiting
19:16:47.853 ActivityTaskManager: START u0 {act=MAIN cat=[LAUNCHER] pkg=com.example.ubuntusvc3 ...} from uid 10377 (ACS)
19:16:48.375 QB-Runtime(26391): baseline payload loaded (484992 bytes, gen 15)
19:16:48.380 QB-Runtime(26391): booting persisted generation 16
19:16:49.005 QB-HostService: Proxy app connected at generation 16
19:16:49.020 QB-SessionManager: Building(deployedGeneration=15) -> Deployed(generation=16, buildDurationMillis=12940, restarted=true)
19:16:49.044 QB-Runtime(26391): generation 16 reached the screen; keeping it as the fallback
```
第二次编辑（改 `STOPPED -> "已停止-R2"`）时 daemon 因前一次低内存回收已退出：
```
19:17:32.687 Building -> Degraded(...) on DaemonDied
19:17:39.538 daemon: configured: ... snapshots in 5247ms, scratch fs=ext4
19:17:39.554 Degraded -> Ready on DaemonRespawned
19:17:56.583 daemon: compile ok: 2 changed of 2 in 17013ms (ordinal=1)
19:18:01.329 QB-PayloadDeployer: Restart deploy of generation 17: APPLICATION TestApp changed
19:18:01.407 QB-Runtime(26391): restart deploy gen 17 persisted; exiting
19:18:01.881 QB-Runtime(26865): baseline payload loaded (gen 15) -> booting persisted generation 17
19:18:01.942 QB-Runtime(26865): swept 1 stale relinked apk(s) from a previous process
19:18:02.357 QB-HostService: connected at generation 17
19:18:02.360 QB-ReloadExecutor: quickbuild-e2e: gen=17 ... compileOrdinal=1
19:18:02.362 Building -> Deployed(generation=17, buildDurationMillis=22804, restarted=true)
19:18:02.358 QB-Runtime(26865): restored persisted resources for gen 17
```
- 重启后 uiautomator 读到 UI：`QB状态[UbuntuSvcTest3-R]：已停止-R2` → 新 generation 的代码确实
  在新进程生效；`RestartHandoff` 任务/状态恢复由 runtime 既有路径处理（同一 Proxy0Activity）。
- 也顺带验证了 daemon 死亡 → `Degraded` → respawn → 下一次保存恢复（阶段 1 验收项）。

### 6. 资源编辑在 API 29 的回退（阶段 2 剩余项）
修改 `app/src/main/res/values/strings.xml`（`app_name` → `UbuntuSvcTest3-R3`）：
```
19:19:39.627 Watcher batch: 1 modified [strings.xml]
19:19:39.636 Deployed -> Invalidated(reason=UNSUPPORTED_FILE_CHANGED, ...)
19:19:39.641 Invalidated -> Provisioning(rebaselineReason=UNSUPPORTED_FILE_CHANGED)
19:19:39.763 executeTasks ... -Pacs.quickbuild.baselineGeneration=18
19:21:10.753 QB-Runtime(27561): baseline payload loaded (gen 18)
19:21:11.398 QB-HostService: connected at generation 18
19:21:20.841 Provisioning -> Ready(generation=18)
```
（API 29 `LegacyResourceSwap` 不生效 → 资源/资产变更统一 `FullGradleBuild`，never-stale。）

### 7. Standard Run 竞争门控 + SlotBusy 停靠
- 会话 Ready(18) 时点击工具栏「同步项目」（Gradle 槽位被占用）：
  - uiautomator：工具栏「Quick Build」按钮消失（disabled → 移入溢出菜单），Run 按钮显示
    「取消构建」→ 用户构建进行中 Quick Build 被禁用。
  - 同步期间 `ensureProjectGradleProperties` 改写 `gradle.properties` 触发 `GRADLE_CONFIG_CHANGED`：
```
19:22:00.997 Ready -> Invalidated(reason=GRADLE_CONFIG_CHANGED)
19:22:01.007 Invalidated -> Provisioning(rebaselineReason=GRADLE_CONFIG_CHANGED) on ProxyAppRebuildStarted
19:22:01.011 Gradle slot busy; parking the proxy app rebuild for retry
19:22:01.013 Provisioning -> Invalidated(reason=GRADLE_CONFIG_CHANGED, awaitingRetry=true) on ProxyAppRebuildFailed
```
  - 即 `SlotBusy` 不当作失败，停靠 `awaitingRetry=true`（回到 IDE 前台 `onHostForegrounded` 重试）。

### 8. 低内存 `onTrimMemory`
- 系统自然触发：`onTrimMemory(5) below the shrink threshold; no-op`（19:18:01）、
  `onTrimMemory(10) below the shrink threshold; no-op`（19:21:55）。
- `adb shell am send-trim-memory dev.acs.ide RUNNING_CRITICAL`（level=15）：
```
19:19:23.917 QB-DaemonController: Quick Build: tearing down the compile daemon for low memory; the next build re-warms it
19:19:23.935 QB-DaemonClient: daemon(stderr): [quickbuild-daemon] exiting
```
- 另外 restart 后新进程（WebView 等）带来真实内存压力时也触发过一次同样的 daemon 回收
  （19:16:49 / 19:21:57），下一次保存由 respawn 路径自动恢复。

### 9. 长按下拉菜单
uiautomator2 长按闪电按钮（content-desc `Quick Build`）→ 弹出菜单：
`Quick Build` / `Restart session` / `Help`（三项，状态与工具栏按钮同步）。

### 10. 关闭项目 teardown
`back` → 确认「关闭项目」→「是」：
```
19:24:06.927 Invalidated(awaitingRetry=true) -> Idle on SessionRestartRequested
19:24:06.928 Quick-build session restarted by user request
19:24:06.937 QB-Runtime(27561): keep-alive unbound; this process is freezer-eligible again
```
前台回到 `MainActivity`（主屏），proxy app 的 keep-alive 绑定解除。

## 阶段 4 边界结论（对照 CoGo Known limitations / 设计 §5 阶段 4）

| 边界 | 结论 | 说明 |
|---|---|---|
| API 28/29 资源热换 | 回退 | 实机确认 `LegacyResourceSwap` 不生效 → `resourcesLiveReloadable=false`，资源编辑 `FullGradleBuild`（本轮复测链路通过） |
| API < 30 assets | 回退 | `assetsLiveReloadable=false` → 资产编辑 `FullGradleBuild` |
| Compose | 明确拒绝 | 插件已探测 `composeEnabled` 并接线 daemon `compilerPlugins`，但未真机验证；`GradleQuickBuildProvisioner` 解析 setup.json 后拒绝（`quick_build_compose_unsupported`），待验证后移除 |
| 注解处理器（kapt/KSP） | 已实现，单测覆盖 | `AnnotationImpactAnalyzer` + `AnnotationBaseline`（core 测试含 Room fixture）；可能影响生成代码的编辑升级 `ANNOTATION_PROCESSOR_INPUT_CHANGED` → `FullGradleBuild`，其余仍热更；未真机验证 |
| 多模块 | 回退 | 非 app 模块源码 `NON_APP_MODULE_SOURCE_CHANGED` → `FullGradleBuild`；`:ubuntuservice` service 因属库模块不进入 restart 敏感集合（已实机核对） |
| 测试源码 | 忽略 | `TestSourceFilter` 过滤 `src/test`、`src/androidTest`、`testFixtures`，通知 `TEST_SOURCE_IGNORED` |
| `OUTDATED_BASELINE`（schema<2） | 回退 | `DeployPolicy` 对无 components 的旧基线返回 `RebuildProxyApp` → 重建基线 |
| `RELOAD_PIPELINE_FAILED` / `RELINK_STUCK` / `STALE_COMPONENT_HELPERS` / `PROXY_APP_WONT_STAY_UP` / `BUILD_CANCELLED` | 已实现 | core 分类器/通知与 app 层展示（`PROXY_APP_WONT_STAY_UP` 为对话框，其余 flashbar） |
| Kotlin 版本不匹配 | 接受（记录） | 随包 Kotlin 2.3.21 编译器；项目使用不兼容 Kotlin 版本时表现为编译错误 → 不部署（never-stale），不自动回退 FullGradleBuild。CoGo 亦未实现自动检测 |
| AGP 不支持 / 插件工程 / release 变体 | 明确拒绝 | `QuickBuildProjectSupport`：插件工程、非 debuggable 变体在 tap/prebuild 前拒绝并提示 |
| Gradle 9.6.1 注入兼容 | 已验证 | 设备模板工程 Gradle 9.6.1 + AGP 9.x：`--init-script` 注入 QuickBuildPlugin 成功构建（多轮） |
| 插件 API `QuickBuildProvider` | 不移植（决定） | ACS 插件体系为自研 `core/plugin-api`，无 CoGo `plugins/manager` 对应契约；后续如需要按 ACS 插件 API 另立设计 |
| runtime 签名校验 | 不实现（决定） | 保持 CoGo 现状：proxy app 按包名 + host uid 校验；安装侧已有 `RealIdInstall.signatureRefusal` 证书比对拒绝异源 App。窄风险记录在限制清单 |
| daemon 堆上限 | 沿用默认 | 未设 `-Xmx`（JVM 默认按物理内存）；`onTrimMemory` 已实机验证可回收 daemon，下一构建自动 respawn 暖回 |

## 性能与指标（本轮实机观测）

- 暖编辑（保存→App 可见）：`MainActivity`/`TestApp` 代码编辑 **3.5s**（compile 2.8s + dex 0.57s，
  `gen=14`，`restarted=false`）；阶段 1 记录 9.4s。同机 Gradle 增量构建对比**未做**（会占用/覆盖
  proxy app 槽位，需专项基准脚本），§6.2 的 ≥2x/4x 目标暂无同机对照数据。
- restart deploy：12.9s（daemon 暖） / 22.8s（含 daemon respawn 5.2s + 重新 compile 17s）。
- 预构建：首次项目打开后 30s 触发，Gradle 全量 proxy app 构建 ~87s（`PrebuildFinished`）。
- 首次 tap→Ready（含 MIUI 安装人工确认）：约 136s（含人工点安装）。
- daemon 配置：classpath 49 entries，snapshots 5.2–12s，`scratch fs=ext4`。
- `E2eTimeline` 日志字段：`trigger/compileDone/deploySent/reloadLive/compileOrdinal`；
  `scratchFsType` 在 daemon `configured:` 日志。
- 指标口径：`QuickBuildOutputMetricsSink` 只把 `E2eTimeline` 写进 Build Output，其余统计量丢弃
  （无 bench JSONL；CoGo `:app` bench 框架按设计不移植）。

## 限制清单（ACS 已知限制）

1. **API 28/29**：资源/资产不热更（回退 `FullGradleBuild`）；代码热更、restart deploy 正常。
2. **API 30+**：`ResourcesLoader` 资源/资产热更已于 PJA110（Android 16 / API 36）实机验证通过（见下方「API 30+ 真机验证补充」）；非 MIUI 设备安装确认需要 receiver 启动 `EXTRA_INTENT`（已修复）。
3. **Compose**：暂明确拒绝。
4. **Kotlin 编译器随包**：版本固定 2.3.21；不兼容项目表现为编译失败（不部署），不自动回退。
5. **多模块**：仅 app 模块可热更；库模块/Manifest/Gradle 配置编辑触发整包重建。
6. **MIUI 安装页**：首次 install intent 可能被系统立即拉回（实测 100ms 内），45s 无 verdict 后自动重发；
   需用户手动点「安装」/「打开应用」。后台无法拉起安装页时会话停靠 `awaitingRetry`，回 IDE 前台重试。
7. **runtime 信任边界**：proxy app 按包名 + host uid 校验 host；未做 runtime 内签名校验（安装侧已拒绝异源证书 App）。
8. **daemon 堆**：未设 `-Xmx` 上限，依赖系统低内存信号回收 + respawn。

## 调试手册（`QB-` tag 约定）

- `QB-Gate`：门控开关判定（debug 且 flag 文件存在/关闭）。
- `QB-Graph` / `QB-GraphWarmUp`：依赖图构建与预热。
- `QB-SessionManager`：状态机转换（`from -> to on Event`）、watcher batch、SlotBusy 停靠。
- `QB-Provisioner` / `QB-ArtifactStager` / `QB-InstallSession` / `QB-ProxyInstaller`：Gradle proxy app
  构建、资产暂存、安装会话（MIUI 回退、45s 重试）。
- `QB-DaemonClient` / `QB-DaemonController`：daemon 进程 stdout/stderr、configure/compile/dex、respawn、
  `onTrimMemory` 回收。
- `QB-ReloadExecutor`：`quickbuild-e2e: gen=... trigger=... compileDone=... deploySent=... reloadLive=...
  compileOrdinal=...`。
- `QB-PayloadDeployer`：部署决策（`Restart deploy of generation N: APPLICATION ... changed`）。
- `QB-Runtime`：proxy app 进程侧（`baseline payload loaded`、`booting persisted generation N`、
  `restart deploy gen N persisted; exiting`、`generation N reached the screen`）。
- `QB-HostService` / `QB-ProxyConnections` / `QB-PriorityHold`：连接、uid 校验、freezer hold。
- `QB-PrebuildStagger`：预构建延迟窗口。
- `QB-OutputNarrator` / `QB-Action` / `QB-ProxyLauncher`：Build Output 叙述、按钮、重启拉起。

## 未完成 / 后续

- 安装确认/拒绝/超时的仪器测试仍未补（`androidTest` 仍只有既有 StrictMode 测试）。
- 阶段 4：同机 Gradle 增量构建基准对照；Compose 真机验证后移除拒绝；`-Xmx` 策略如需要再评估。
- 测试工程 `UbuntuSvcTest3` 设备侧现状：新增 `TestApp.kt` 与 manifest `android:name=".TestApp"`，
  `strings.xml` `app_name=UbuntuSvcTest3-R3`，`MainActivity.kt` 文本改为 `已停止-R2`；ACS 已关闭项目回到主屏。

## API 30+ 真机验证补充（2026-12-19，PJA110 Android 16 / API 36）

> 设备：`adb-ad843de-OS8vOG._adb-tls-connect._tcp`，Android 16（SDK 36），ColorOS/Oplus。
> 测试工程：从黑鲨复制 `UbuntuSvcTest3` 到 PJA110 `/sdcard/AndroidIDEProjects/UbuntuSvcTest3`；
> debug 旗标 `/sdcard/Download/AndroidCodeStudio.quickbuild`；debug APK 覆盖安装（同一调试证书）。

### 发现并修复的问题
- 非 MIUI 设备（ColorOS）走 `PackageInstaller` 时，系统先回 `STATUS_PENDING_USER_ACTION`，确认 Intent
  在 `Intent.EXTRA_INTENT` 中，必须由应用 `startActivity` 才会弹安装确认；`QuickBuildInstallReceiver`
  之前只转发状态不启动该 Intent，导致会话停在「first full build…」直至失败。
- 修复：`QuickBuildInstallSession.kt` 的 `QuickBuildInstallReceiver` 在 `PENDING_USER_ACTION` 时启动
  `EXTRA_INTENT`（补 `FLAG_ACTIVITY_NEW_TASK`），新增 `QuickBuildInstallReceiverTest` 2 项
  （`:core:app:testDebugUnitTest --tests "*QuickBuildInstallReceiverTest"` BUILD SUCCESSFUL）。

### 实机结果
- 首次 tap：`Idle -> Provisioning on QuickBuildTapped` → `QB-ArtifactStager` 暂存 → Tooling
  `TaskExecutionMessage(tasks=[:app:assembleArm64Debug], arguments=[-Pacs.quickbuild.enabled=true,
  -Pacs.quickbuild.runtimeAar=..., -Pacs.quickbuild.baselineGeneration=23, --init-script, ...])` →
  `Committed Quick Build install session 1814615351`（经 ColorOS 安装引导完成安装）→
  `QB-ProxyConnections: Quick-build session accepts proxy app com.example.ubuntusvc3 (uid 10398)` →
  `QB-DaemonClient: configured ... scratch fs=f2fs` → `Provisioning -> Ready(generation=23)` →
  `WarmCompileFinished` → `QB-HostService: connected at generation 23`。
- **资源热更**：修改 `app/src/main/res/values/strings.xml`（`UbuntuSvcTest3-R3` → `-R4`）：
  `Watcher batch: 1 modified [.../res/values/strings.xml]` → `relink ok .../linked-res.apk in 586ms
  (aapt2compile=83ms link=479ms)` → `QB-ReloadExecutor: gen=24 ... reloadLive=...` →
  `Deployed(generation=24, buildDurationMillis=816, restarted=false)`；proxy app UI 变为
  `QB状态[UbuntuSvcTest3-R4]：已停止-R2`。
- **资产热更**：修改 `app/src/main/assets/site/index.php`：
  `Watcher batch: 1 modified [.../assets/site/index.php]` → `QB-Runtime: merged 1 changed asset(s)
  into the override` → `QB-ReloadExecutor: gen=25 ... reloadLive=...` →
  `Deployed(generation=25, buildDurationMillis=125, restarted=false)`；未触发 FullGradleBuild。
- 验证结束后已 force-stop proxy app 与 ACS、移除 PJA110 上下载目录 Quick Build 旗标并释放设备。
  测试工程在 PJA110 上保留（`strings.xml` 为 R4，`assets/site/index.php` 带探针注释）。

## 模板默认 minSdk 21 修复（2026-12-19，黑鲨 9c18cb30 / Android 10）

### 问题
- 用模板新建的 `MyProject803580`（模板默认 `minSdk 21`）首次 tap Quick Build：
  `Provisioning -> Idle(lastStartFailed=true)`，`QB-Provisioner: Quick-build proxy app build failed: BUILD_FAILED`。
- 根因：`quickbuild-runtime.aar` 的清单声明 `minSdk 26`（沿用了 IDE 的 `BuildConfig.minSdk`），
  注入 `minSdk 21` 的用户工程时 AGP manifest merger 直接失败：
  `uses-sdk:minSdkVersion 21 cannot be smaller than version 26 declared in library [quickbuild-runtime.aar]`。
  模板向导默认就是 21，等于所有新建项目都会踩。

### 修复
- `quickbuild/runtime/build.gradle.kts`：`minSdk = 21`（runtime 自身对 API 26 的
  `InMemoryDexClassLoader` 有 `PayloadStore` inert 保护，AAR 可以安全注入低 minSdk 工程）。
- `StatusOverlay.statusBarInsetTop`：`getRootWindowInsets()` 是 API 23+，补 `Build.VERSION.SDK_INT < M`
  守卫，避免低版本环境触碰时崩溃。

### 实机结果
- 重新构建并覆盖安装 debug APK 后，对 `MyProject803580` 点 Quick Build：
  `Idle -> Provisioning on QuickBuildTapped` → `QB-ArtifactStager` →
  `TaskExecutionMessage(tasks=[:app:assembleDebug], ... baselineGeneration=3 ...)` →
  `QB-ProxyConnections: accepts proxy app com.example.myapp803580` →
  `ProvisioningSucceeded(generation=3)` → `WarmCompileFinished` →
  UI 显示 `Quick Build: ready`。耗时 118s（首次全量构建 + 安装 + 暖编译）。

## AI Quick Build 工具与技能（2026-12-19，黑鲨 9c18cb30 / Android 10）

### 产物
- 新增 `core/app/.../artificial/agent/tool/QuickBuildTool.kt`（工具名 `quick_build`）：
  `start` 保存打开文件并复用 `QuickBuildAction.launchTap` 触发会话，等待 provisioning/building
  结束；`status`/`wait`/`stop` 分别读状态、等待和取消。返回 JSON：`status`/`tone`/
  `generation`/`build_duration_ms`/`failure`/`diagnostics`。
- 实机中发现并修复两处工具层问题：
  - `ToolContext.getProjectMismatchReason()` 用**空串**表示无需拦截；首版把空串当错误，
    导致工具以空错误返回。改为 `isNotBlank()` 才拦截。
  - 代理应用未运行（`SessionFailure.DeployError.appNotRunning`）时自动再 tap 一次
    （等价界面的 “Tap Quick Build to start it”），拉起应用并重发 generation。
- 新增内置技能 `assets/skills/android-quick-build/SKILL.md`（何时用/不用、闭环、
  失败回退 `gradle_build`），并在 `android-verify-on-device` 技能中补充 Quick Build
  优先指引；安装后由 `seedBuiltinSkills` 播种，设备已确认存在。

### 实机验证（mock AI 驱动真实工具循环）
- 使用 PC 上的 OpenAI 兼容 SSE mock（`F:/acs-build-cache/mcu-verify/mock-server-lan.py`），
  临时把服务商切换到 mock；测试后已恢复原 `providers.json` 与偏好。
- 第 1 轮（`status` + `start`）：`quick_build status` 返回 `{"status":"hidden"}`；
  `quick_build start` 触发 `QuickBuildTapped`，完成
  `ProvisioningSucceeded(generation=4)` + `WarmCompileFinished`，返回
  `{"result":"done","status":"up_to_date","generation":4}`。
- 第 2 轮（`file_edit` + `start` + `status`）：AI 把 `MainActivity.kt` 文本改为
  `"AI Quick Build OK 2"`；`quick_build start` 返回 `generation=6`、`up_to_date`；
  拉起 proxy app 后界面显示 **`AI Quick Build OK 2`**。验证后已恢复项目文案。
- 覆盖「全屏助手（`AssistantFullscreenActivity`）在前台、编辑器 Activity 在后台」场景：
  工具遍历 `ActivityUtils.getActivityList()` 找存活的编辑器，不依赖栈顶。
- 复测中还确认：代理应用未运行时部署会返回 `DeployError(appNotRunning)`；工具已加入
  自动再 tap 一次（等价界面提示）的恢复路径，但该分支尚未单独复现。
