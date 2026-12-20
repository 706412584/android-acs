# 02 — CoGo Quick Build 完整体系移植设计

> 路径约定：**CoGo** = `d:\android\projecet_iade\CodeOnTheGo`（branch `stage`），**ACS** = `d:\android\projecet_iade\android-acs`。
> 文中 `path:line` 均相对各自仓库根。
> 标注约定：**无标注 = 源码事实**（带 `file:line`）；`[设计]` = 设计建议；`[推断]` = 基于源码的推断；`[未验证]` = 尚未在设备/本机确认。

---

## 0. 摘要

Quick Build 是 CoGo 的「保存即热重载」闭环（`quickbuild/README.md:3`）：点一次闪电按钮生成并安装 **proxy app**（用项目真实 `applicationId` 的 Gradle 构建产物），之后每次可兼容的保存都在设备上完成 编辑 → 监视 → 增量编译 → dex/资源重链 → AIDL 投递 → 运行中 App 换类/重建 Activity，**不经过 Gradle、不重装**（`quickbuild/README.md:3,40-46`）。官方实测暖编辑相对 Gradle 增量构建 **4–6x**（A56 1.1s vs 4.7s，A06 2.8s vs 18.4s，`docs/adr/0016-quick-build-compiles-outside-gradle.md:11,34`），代价是首次开项目要多付一次 proxy app Gradle 构建、Java-heavy 项目的 ABI 变更可能更慢、常驻编译 daemon 占内存（`quickbuild/README.md:5-11,231`）。

体系由 **6 个部分组成**：`quickbuild/protocol`（daemon 线协议）、`quickbuild/core`（纯 JVM 域逻辑 + Android 适配 + 会话/部署）、`quickbuild/daemon`（独立 JVM 子进程：Kotlin Build Tools API + javac + d8 + aapt2）、`quickbuild/runtime`（编进用户 App 的纯 Java AAR：AIDL 双向通道 + 换类/换资源/持久化/重启）、`gradle-plugin`（改 merged manifest、生成 Proxy 源与 gen-0 dex、写 `setup.json`）、以及 `:app` 集成（闪电按钮、会话管理、安装/启动、实验门控、指标）。完整设计文档与实测见 `quickbuild/README.md`、`quickbuild/docs/pipeline.md`（8 步流程）、`quickbuild/docs/component-proxying-design.md`、`quickbuild/docs/concurrency.md`、`quickbuild/docs/perf-roadmap.md`、`quickbuild/docs/reliability-gaps.md`、`quickbuild/docs/low-spec-devices.md`。

**ACS 现状**：ACS 只有标准 Run（Gradle Tooling API 构建 → APK → 安装 → 启动，`core/app/src/main/java/com/tom/rv2ide/actions/build/QuickRunWithCancellationAction.kt:71,131-205,372`），已有 `BuildService.executeTasks(tasks, arguments)` 的**按次构建参数**（`core/projects/.../BuildService.kt:88`；`tooling/api/.../TaskExecutionMessage.kt:29`；`tooling/impl/.../ToolingApiServerImpl.kt:367`）、四份可注入 init script（`core/app/.../GradleBuildService.kt:229`、`core/app/.../ToolingConnection.kt:304`）、`Aapt2Selector`、JDK/SDK 管理、`ApkInstaller`/`InstallationResultReceiver`/EventBus 安装链路——这些是移植的**可复用底座**；Quick Build 四个模块、Gradle 插件、runtime AAR、daemon 打包与 JDK 解析、项目文件监视、AIDL host service、会话状态机、proxy app 安装编排**全部缺失**，必须新增。

**关键移植风险**：(1) ACS 默认 JDK 为 17（`core/common/.../Environment.java:98-106`），而 CoGo daemon 以 Java 21 构建（`quickbuild/daemon/build.gradle.kts:12,17`）且依赖 Kotlin 2.3.21 BTA——必须显式选择 ≥21 的 JDK 或把 daemon 降到 17 并验证 BTA；(2) CoGo 的「从设备上 Gradle 发行版链接 9 个 Kotlin jar（省 57.6MB APK）」依赖随包 Gradle 发行版（`docs/adr/0016:28`、`quickbuild/daemon/README.md` Traps），ACS 模板的 Gradle wrapper 是按项目下载到 `GRADLE_USER_HOME/wrapper/dists`（`core/app/src/main/assets/BasicActivity/gradle/wrapper/gradle-wrapper.properties`），**没有单一随包发行版**，需改为随包或按需组件下载（走 ACS 三源同步）；(3) ACS `minSdk=26`（`composite-builds/build-logic/common/.../BuildConfig.kt:67`），而 runtime 资源热换要求 API 30+（`ResourcesLoader`），API 28/29 走 `LegacyResourceSwap` 且资产不可热换（`quickbuild/docs/pipeline.md:782-783`）——ACS 的测试机黑鲨是 Android 10/API 29，资源走 legacy 路径、资产编辑必须回退 Gradle；(4) ACS 无 Koin（用 `Lookup`/单例/`@AutoService`/EventBus），`QuickBuildModule` 的 Koin 装配要改写成 ACS 风格；(5) 安装确认链路在 ACS 是 EventBus + Activity 生命周期绑定（`core/app/.../BaseEditorActivity.kt:746`、`core/app/.../InstallationResultReceiver.kt:31`），需要改成会话可 await 的广播/回调通道并处理 `PENDING_USER_ACTION` 前台条件。

**分阶段**：阶段 0 骨架闭环（proxy app 构建→安装→启动→回连）；阶段 1 **端到端 live reload 闭环**（Kotlin/Java `CodeOnly`：watch→classify→daemon compile+dex→AIDL 投递→`InMemoryDexClassLoader` 换类+recreate；不可处理编辑回退 FullGradleBuild）；阶段 2 资源/资产热更 + scratch/代际/会话恢复/真实 id 与签名；阶段 3 完整组件代理与 restart（service/provider/Application）、预构建与暖编译、Standard Run 竞争与回写、实验 UI 与指标；阶段 4 边界（注解处理器分类、Compose、多模块、诊断上限、性能优化）。每阶段都有「完成态」与「禁止半成品」检查清单（见 §5）。

---

## 1. 系统边界与目标

### 1.1 完整体系包含的组件（源码事实）

| # | 组件 | CoGo 位置 | 职责 |
|---|---|---|---|
| 1 | 线协议 | `quickbuild/protocol` | daemon 的 stdin/stdout 行 JSON 类型、op/字段常量、`PROTOCOL_VERSION`、统计结构（`quickbuild/protocol/src/main/kotlin/org/appdevforall/cotg/quickbuild/protocol/DaemonProtocol.kt:13-528`） |
| 2 | IDE 侧核心 | `quickbuild/core` | `domain/`（纯 JVM：watch/classify/session/reload/telemetry/annotations）、`data/`（端口：文件监视、daemon 进程、路径、scratch、generation store、资产打包、项目布局、setup.json 解析）、`service/`（provision/deploy/session/telemetry） |
| 3 | 编译 daemon | `quickbuild/daemon` | 独立 JVM 子进程：Kotlin BTA 增量编译、javac、d8（反射调用）、aapt2 资源重链；`DaemonMain`/`DaemonService`/`IncrementalCompiler`/`JavaCompileStep`/`JavaSourceAbi`/`DexTool`/`FinalStripper`/`Aapt2Link`/`ProtocolCodec`/`RequestRouter` |
| 4 | 运行中 App 的 runtime | `quickbuild/runtime` | 纯 Java AAR（无 androidx、无 CoGo 依赖，`quickbuild/runtime/build.gradle.kts:25`）：AIDL 双向通道、`AppComponentFactory`、`PayloadStore`/`PayloadPersistence`、`ResourceStore`、`StatusOverlay`、`RestartHandoff`、`QuickBuildKeepAliveService` 等 |
| 5 | Gradle 插件 | `gradle-plugin`（`QuickBuildPlugin.kt` 与 `quickbuild/` 包） | 在项目自己的 AGP 构建里改 merged manifest（proxy 组件/activity-alias）、生成 Proxy 源、把 PROJECT 类分流进 `gen-0.dex`、写 `baseline-generation.txt`、写 `build/quickbuild/<variant>/setup.json` |
| 6 | IDE App 集成 | `:app`（`QuickBuildAction`、`QuickBuildModule`、`GradleQuickBuildProvisioner`、`QuickBuildArtifactStager`、`EnvironmentQuickBuildPaths`、`PluginQuickBuildCoordinator`、指标/输出/状态栏等） | 闪电按钮与长按菜单、Koin 图、Gradle 构建代理 app、资产 staging、安装/启动、插件 API、实验门控、指标/bench |

**四个进程**（`quickbuild/docs/pipeline.md:22-75`）：CoGo（IDE）、compile daemon（子 JVM，行 JSON over stdin/stdout）、proxy app（AIDL + fd）、Gradle（Tooling API）。跨进程边界各有传输：Gradle Tooling API；daemon 行 JSON；proxy app 用 uid 校验的 binder AIDL + `ParcelFileDescriptor`。

### 1.2 目标（来自 `quickbuild/README.md:13-22`）

1. 保存到可见足够快（<1s 为理想，尚未达到）。
2. **never-stale**：每次编辑要么热重载，要么显式回退 Gradle 全量 proxy app 重建；proxy app 的 `applicationId`/权限/组件/资源与真实 App 一致。
3. 不修改用户代码（用 Gradle 插件包装）。
4. 不追求 100% 与 Gradle 兼容；边界与限制写清楚并告知用户。
5. 可接受首次开项目的额外构建时间与常驻 daemon 的内存，但尽量降低。
6. 离线、全在设备上完成。

### 1.3 非目标（v1 明确不做，源码事实）

- 非 app 模块源码（多模块库模块）的 live reload（`quickbuild/README.md:46`、`BuildRoute.kt:93`）。
- Manifest 变更（`BuildRoute.kt:76`）、Gradle 配置变更（`BuildRoute.kt:79`）、原生 `.so`、注解处理器输入（`BuildRoute.kt:104`）——全部回退 FullGradleBuild。
- 注解处理器（kapt/KSP）在 daemon 内运行（`docs/adr/0016:45`、`docs/ksp-kapt-feasibility.md`）。
- `android:process` 多进程组件（构建期直接失败，`component-proxying-design.md:273-300`）。
- 用户安装/发布产物由 daemon 产出（daemon 从不产出可安装 APK，`quickbuild/README.md:253-255`、`docs/adr/0016:26`）。
- 替换 `android.jar`、ART 热替换/JVMTI（`docs/why-not-android-jar.md`、`docs/live-reload-alternatives.md`）。
- 增量 dexing / 增量 javac（列为未完成杠杆，`docs/perf-roadmap.md:5-12`、`docs/incremental-javac-design.md`）。
- release/不可调试变体（插件只对 `variant.debuggable` 生效，`gradle-plugin/.../QuickBuildPlugin.kt:167-176`）。
- 无启动 Activity 的项目（No-Activity 模板）、插件工程（`.cgp`）、release 变体——`app/.../QuickBuildProjectSupport.kt:22-63`。

---

## 2. CoGo 现状架构

### 2.1 术语（`quickbuild/README.md:26-38`）

- **Standard Run**：普通 Run 按钮——完整 Gradle 构建，安装并启动真实 App；Quick Build 的回退路径，与 Quick Build 共享一个 Gradle 槽位和设备的单一安装槽位。
- **Proxy app**：Quick Build 生成并安装的 App：`quickbuild:runtime` AAR + 用户库与资源，使用项目真实 `applicationId`，manifest 里用生成的 **proxy 组件**（`Proxy0Activity`…）代替用户组件。
- **Baseline**：最近一次完整 proxy app 构建的输出；每次 live reload 都相对它计算：内置于已安装 APK 的 `gen-0.dex`（按旁侧 stamp 的 generation 启动）、其指纹、以及 orchestrator 的匹配状态。
- **Live reload**：`ChangeClassifier` 之后的快路径：daemon 编译 → 部署 payload → 运行中的 proxy app 更新。
- **Payload**：一次 reload 发送给运行中 proxy app 的已编译用户代码（资源编辑时还有重链后的资源 apk），不重装。
- **Generation**：单调计数器，每次 payload 一个；proxy app 同时只运行一个 generation。
- **Proxy app rebuild**：当 live reload 状态不可信时回退到新的完整 proxy app 构建（刷新 baseline，期间关闭 daemon 释放内存）。
- **Warm compile**：`BuildRoute.WarmCompile`——仅编译+dex 整个模块以预热编译器缓存，不部署，最低优先级。
- **Scratch tree**：CoGo 的每会话私有工作目录（`no_backup/quickbuild-scratch/...`），teardown 时删除。

### 2.2 模块图与依赖（源码事实）

```
quickbuild/protocol (Kotlin JVM)  ←  core (Android lib) / daemon (Kotlin JVM)
quickbuild/runtime  (Android lib, Java-only, AIDL)  ← 被 gradle-plugin 打进 proxy app；AIDL 源被 core 用 aidl.srcDir 复用
gradle-plugin (Kotlin JVM gradle plugin)  ← 由 AndroidIDEGradlePlugin 在 -Pcotg.quickbuild.enabled=true 时 apply
:app  ← 所有模块 + Koin（QuickBuildModule.kt）
```

- `settings.gradle.kts:145-148` 包含 `:quickbuild:core`、`:quickbuild:daemon`、`:quickbuild:protocol`、`:quickbuild:runtime`。
- `quickbuild/core/README.md`：**domain 层必须 Android-free**（不得 import `android.*`/`androidx.*`，不得接 `Context`），所有 Android 能力以端口接口声明、在 `:app` 实现并在一个 Koin 模块里装配（`app/src/main/java/org/appdevforall/codeonthego/di/QuickBuildModule.kt:55`）。
- `quickbuild/core/build.gradle.kts`：`aidl.srcDir("../runtime/src/main/aidl")` 复用同一份 `.aidl`（不依赖 runtime 模块，避免 runtime 的 `appComponentFactory` manifest 合并进 CoGo 自己的 APK）。
- `quickbuild/runtime/build.gradle.kts:12-31`：archivesName `quickbuild-runtime`，Java 8，`aidl=true`，`buildConfig=false`；纯 Java、无 kotlin-stdlib。

### 2.3 Gradle 插件：proxy app 生成（源码事实）

**应用条件与注入**（`gradle-plugin/.../AndroidIDEGradlePlugin.kt` 的 `applyApplicationPlugins`；`QuickBuildPlugin.kt:123-177`）：

- `AndroidIDEGradlePlugin` 读 `-Pcotg.quickbuild.enabled=true` 时按类名反射 apply `QuickBuildPlugin`（`gradle-plugin-config/.../GradlePluginConfig.java:40,45,50`：`cotg.quickbuild.enabled` / `cotg.quickbuild.runtimeAar` / `cotg.quickbuild.baselineGeneration`）。
- `QuickBuildPlugin.apply`：必须有 `com.android.application`；必须 `-Pcotg.quickbuild.runtimeAar` 指向存在的文件，否则立即失败（`QuickBuildPlugin.kt:133-146`）；runtime AAR **只加到 variant 的 runtime 配置**，不进 compile classpath（`:192-194`，`docs/pipeline.md:176`）。
- 只对 `variant.debuggable` 的变体生效（`QuickBuildPlugin.kt:167-176`）。
- Compose 检测在 `finalizeDsl`（`buildFeatures.compose == true` 或应用 `org.jetbrains.kotlin.plugin.compose` 插件，`QuickBuildPlugin.kt:154-157`），通过 `setup.json` 告知 daemon。

**五个任务**（`QuickBuildTasks.kt:47,159,257,532,553`；`docs/pipeline.md:179-187`）：

| 任务 | 产物 |
|---|---|
| `QuickBuildGenerateSourcesTask` | 就地变换 AGP `MERGED_MANIFEST`；输出 proxy `.java` 源与 `manifest-info.json` 中间件（不入 APK） |
| `QuickBuildPayloadTransformTask` | 把 **PROJECT 作用域**的类从 APK classes 管线分流到 `payload-classes/`，交回管线一个只含 R 类的 jar（`QuickBuildPlugin.kt:219-234`） |
| `QuickBuildPayloadDexTask` | javac 编译 proxy 源，再把 proxies + 分流出的用户类 dex 成 `assets/quickbuild/gen-0.dex`（`QuickBuildPlugin.kt:243-260`） |
| `QuickBuildBaselineGenerationTask` | 写 `assets/quickbuild/baseline-generation.txt`（`-Pcotg.quickbuild.baselineGeneration`，未设写 0；独立任务以免每次 stamp 使 dex 失效，`QuickBuildPlugin.kt:263-278`） |
| `QuickBuildProxyAppReportTask` | 写 `build/quickbuild/<variant>/setup.json`，挂在 `assemble<Variant>` 的 `finalizedBy`（`QuickBuildPlugin.kt:280-333`） |

**Manifest 变换**（`gradle-plugin/.../quickbuild/QuickBuildManifestTransformer.kt`）：

- 代理命名 `Proxy<N><Type>`（`proxySimpleName`，:126）；`<activity>` 与 `<provider>` 的 `android:name` 改为代理 FQN；对每个被代理的 Activity 合成一个真实类名的 `<activity-alias>` 指向代理，alias 原样复制 `exported`/`permission`/`enabled`（`component-proxying-design.md:60-80`）。
- `<service>`/`<receiver>` **保留真实类名**（显式 intent 靠真实名解析，Android 无 service/receiver alias）；`<application android:name>` 保留用户 FQN（`component-proxying-design.md:43-49`）。service/receiver 只在“项目自有且 resolver 接受”时记入 setup.json `components`。
- 任何组件或 `<application>` 上的非空 `android:process`、service 的 `android:isolatedProcess`、provider 的 `android:multiprocess="true"` **直接使构建失败**（`QuickBuildManifestTransformer.kt:478-515`、`component-proxying-design.md:288-296`）。
- 中和 `android:backupAgent` 等（`QuickBuildManifestTransformer.kt:411-420`）；给 `<application>` 设置 `android:appComponentFactory = org.appdevforall.codeonthego.quickbuild.runtime.QuickBuildAppComponentFactory`（`QuickBuildPlugin.kt:43-44`）。

**组件可代理判定**（`gradle-plugin/.../quickbuild/ComponentProxiabilityResolver.kt:46,95,113`）：先查 `UNPROXIABLE_BY_NAME`（如 androidx `InitializationProvider`、`ProfileInstallReceiver`、Firebase `ComponentDiscoveryService`、`QuickBuildKeepAliveService`），再读 variant 依赖 artifacts 里类文件的 `ACC_FINAL`（final 库组件跳过、保留真名）；找不到类视为项目自有、可代理。仅扫描依赖 artifacts，不用 `variant.compileClasspath`（会引入 `processResources` 循环依赖，`component-proxying-design.md:301-307`）。

**Proxy 源生成**（`gradle-plugin/.../quickbuild/ProxySourceGenerator.kt:11,106`）：生成 `extends` 用户类的子类（不是委托）；Activity 代理重写 `getClassLoader()` 返回 `QuickBuildClassLoaders` 选出的当前 generation loader（`quickbuild/README.md:120`、`ProxySourceGenerator.kt:17`）；service/receiver/provider 是空子类；Application 不生成 proxy。校验 Java 保留字段（`ProxySourceGenerator.kt:26-95`）。

**Payload dex 的 min API**：用 variant 真实 `minSdk`，d8 用 compile classpath（`docs/pipeline.md:194`）。低于 API 24 时库接口默认方法的 desugar 会导致 payload 类需要转发方法，用错 level 会 `AbstractMethodError`（ADFA-5425）。

**setup.json（schema 2）**（`QuickBuildJson.kt:29,38,94`；`ProxyAppInfo.kt:19-197`）：字段包括 `schema`(2)、`proxyAppId`、`entryActivity`、`activities`、`components[{type,userClass,proxyClass,launcher,supertypes}]`、`apkPath`、`classpath`、`proxyClassesDir`、`manifestPath`、`payloadJars`（R.jar 等）、`composeEnabled`、`annotationProcessors`、`sourceRoots`（含生成源根）、`stableIdsPath`、`libraryResourcePaths`（`.flat`）、`minApi`。读取端 `ProxyAppInfo.parse` 兼容别名（`proxyAppId/testAppId/...`、`apk/apkPath/apkFile` 等），相对路径以项目根为基准（`ProxyAppInfo.kt:131-197`）。

### 2.4 协议与契约（源码事实）

**三种格式，只有 daemon 协议在 `quickbuild/protocol`**（`quickbuild/protocol/README.md`）：

1. **Daemon 协议**（`DaemonProtocol.kt`）：stdin/stdout 每行一个 JSON 对象，一请求一响应。
   - 6 个 op（`DaemonOps`，:147）：`configure`（:33）、`compile`（:60）、`dex`（:74）、`relink`（:93）、`ping`（:106）、`shutdown`（:115）。
   - `ConfigureRequest` 字段：`projectRoot`、`classpath`、`outDir`、`aapt2`、`d8Jar`、`androidJar`、`minApi`、`compilerPlugins`（:33-58）。`CompileRequest`：`allSources`、`changedFiles`、`removedFiles`（:60-73）。`DexRequest`：`classesDirs`（:74-82）。`RelinkRequest`：`resDirs`、`manifest`、`stableIds`、`libraryResources`（:93-105）。
   - 响应 `DaemonResponse`：`id`、`ok`、`values`（**扁平**，标量；只有 `classesChanged` 是字符串数组）、`diagnostics`（可出现在成功响应上，携带 warning）（:475-527）。`PROTOCOL_VERSION = 1`（:486），在 `ping`/`configure` 成功响应里以 `protocolVersion` 字段返回（`ResponseKeys.PROTOCOL_VERSION`，:250）。
   - **输出路径键是强制的**：`classesDir`/`dexFile`/`resourcesArsc` 缺失即 op 失败，不做“outDir 下的惯例回退”，避免部署上一次构建的陈旧产物（`protocol/README.md` "An absent output path fails the op"）。
   - **`classesChanged` 缺席 = 未知，空数组 = 什么都没变**（`protocol/README.md`；`DaemonProcessClient.kt:304-309`）。
   - 统计结构 `CompileStats`（:338）与 `DexStats`（:423）；`fromValues` 在**组内所有键都缺失**时返回 null（区分“旧 daemon”与“测得为 0”）；新增统计键不改 `PROTOCOL_VERSION`（`protocol/README.md`）。
   - `ParseResult.Parsed/Malformed`（:528）；malformed 行回 `ok:false` 且循环继续。
2. **Deploy metadata JSON**（`PayloadDeployer.kt` 写，`runtime/.../DeployMetadata.java` 读）：`entryActivity`、`restart`（字符串精确等于 `"true"` 才是重启，`DeployMetadata.java` `parse`；`protocol/README.md`）；`generation` 作为 AIDL 参数而非 JSON 字段。
3. **Build status JSON**（`service/deploy/BuildStatusJson.kt` 写，`runtime/.../BuildStatus.java` 读）：kind 为 `build_failed`/`build_ok`/`building`/`reinstall_pending`；**所有值都是字符串**（runtime 的 `MiniJson` 只保留字符串与字符串数组，数字/布尔/嵌套对象被丢弃），不带文件/行/列（`protocol/README.md`）。

**AIDL 契约**（`quickbuild/runtime/src/main/aidl/.../IQuickBuildHost.aidl:10-24`、`IQuickBuildTarget.aidl:39-70`）：

- `IQuickBuildHost`（CoGo 侧，被 proxy app 调用）：`connect(target, packageName, runningGeneration)`、`oneway reportReloaded(generation, reloadMillis)`、`oneway reportCrash(generation, stackSummary)`。
- `IQuickBuildTarget`（proxy app 侧，`oneway`）：`onPayload(generation, dexFd?, resourcesFd?, assetsFd?, metadataJson)`、`onBuildStatus(statusJson)`。
- **版本偏移规则**：只能**在末尾追加**方法，不能重排/删除；runtime AAR 是编译进 proxy app 的，所以新增方法只在 proxy app 重建重装后存在（`protocol/README.md`、`IQuickBuildTarget.aidl:33-38`）。

### 2.5 `quickbuild:core`（源码事实）

#### 2.5.1 domain/watch（`quickbuild/core/.../domain/watch/`）

- `WatchFilter.isRelevant`（`WatchFilter.kt:32`）：丢弃 build 目录、`.` 开头、`~`/`.tmp`/`.swp`/`.bak`/`.orig`/`.rej` 等临时文件。
- `ChangeCoalescing`（`ChangeCoalescing.kt:23,136,139`）：`WatchEvent.Modified/Removed`；防抖 **150ms**（`QUIET_MILLIS`），从首个事件起上限 **1s**（`MAX_MILLIS`），同一路径后到者胜。
- `WatcherBatchReconciler`：按文件存在性重分 modified/removed；消失且无已知形态的路径作为 rename 噪声丢弃。
- `ChangedFiles`（`ChangedFiles.kt:12,37,65`）：`Known(files, removed)` 与 `Unknown`；`plus` 按路径合并、新批次胜；`Unknown` 吸收一切（“不知道”会使下一次构建把所有源当 dirty）。
- `TestSourceFilter`（`TestSourceFilter.kt:20,42,59`）：`test*`/`androidTest*` 源集被忽略（不触发构建，给一次提示），`src/debug`/flavor 源集**仍走 FullGradleBuild**。

#### 2.5.2 domain/classify（`classify/`）

- `ChangeClassifier`（`ChangeClassifier.kt:25,42`）：按**路径形态**分类，不看内容。`kindOf`（:145）识别：Gradle 配置文件名（`build.gradle[.kts]`/`settings.gradle[.kts]`/`gradle.properties`/`local.properties`/`gradle/libs.versions.toml`/`gradle/wrapper/gradle-wrapper.properties`）、`AndroidManifest.xml`、`src/<sourceSet>/res/...`、`src/<sourceSet>/assets/...`、`.kt`/`.java`，其余 `UNSUPPORTED`。
- 构造参数：`annotationImpact`（`AnnotationImpact`，默认 `Inactive`）、`fastPathRoots`（app 模块 `src`；其他模块源码 → `NON_APP_MODULE_SOURCE_CHANGED`）、`assetsLiveReloadable`（API 30+ 才有资产 overlay；否则含资产变更 → FullGradleBuild）。
- 仅 `src/main` 走快路径；非 main 源集（debug/flavor）→ `UNSUPPORTED_FILE_CHANGED`（`ChangeClassifier.kt:75-90`）。
- `BuildRoute`（`BuildRoute.kt:9-56`）：`FullGradleBuild(reason)`、`ResourcesOnly`、`AssetsOnly`、`CodeOnly`、`CodeAndResources`、`NoOp`、`WarmCompile`（后者只由 orchestrator 的暖编译构造，分类器不产出）。
- `InvalidationReason` 9 值（`BuildRoute.kt:74-131`）：`MANIFEST_CHANGED`、`GRADLE_CONFIG_CHANGED`、`UNSUPPORTED_FILE_CHANGED`、`NON_APP_MODULE_SOURCE_CHANGED`、`EXTERNAL_FULL_BUILD`、`ANNOTATION_PROCESSOR_INPUT_CHANGED`、`OUTDATED_BASELINE`、`RELOAD_PIPELINE_FAILED`、`INSTALL_NOT_CONFIRMED`。
- `AnnotationImpact`（`domain/annotations/`）：setup.json 报告了 kapt/KSP/annotationProcessor 时，对改动源码做内容扫描（`SourceAnnotationScanner` + `AnnotationProcessorProfile`），可能影响处理器输入才升级为 FullGradleBuild；无处理器项目完全不受影响。

#### 2.5.3 domain/session（`session/`）

- 8 个状态（`QuickBuildSessionState.kt:13-152`）：`Idle`（:23）、`Prebuilding`（:37）、`Provisioning`（:55）、`Ready`（:67）、`Building`（:84）、`Deployed`（:103）、`Invalidated`（:125）、`Degraded`（:147）。`SessionFailure`（:155）：`CompileError`/`DeployError`/`ProxyAppCrash`。
- `SessionReducer.reduce`（`SessionReducer.kt:26`）：**全函数**——未处理的 `(state,event)` 保持状态且无副作用；`MAX_INSTALL_AUTO_RETRIES = 2`（:1026）。状态机图见 `quickbuild/README.md:166-195`、`docs/pipeline.md:202-254`。
- 关键语义：编译错误不是状态变化（`Building → Ready` 同一 generation，记 `lastFailure`）；`Ready/Deployed → Invalidated` 走 proxy app rebuild；`DaemonDied` → `Degraded` → respawn + 背景暖编译；`Invalidated` 带 `awaitingRetry`/`installAutoRetries`；`SessionRestartRequested` 从任意非 Idle 状态回 Idle 并 teardown。

#### 2.5.4 domain/reload（`reload/`）

- `LiveReloadOrchestrator`（`LiveReloadOrchestrator.kt:23`）：只跑 live-reload 路径，`FullGradleBuild` 以 `OrchestratorEvent.InvalidationRequired` 上抛给会话控制。
  - 入口：`onFilesChanged`（:160）、`onLiveReloadRequested`（:194）、`onCancelRequested`（:316）、`onWarmCompileRequested`（:346）、`onDaemonReplaced`（:362）、`onBaselineUntrusted`（:381）、`onProxyAppRebuildStarted`（:400）、`onBaselineReset`（:437）、`onProxyAppRebuildFailed`（:468）。
  - 单飞（at most one build in flight）：开始构建时把 pending **移入**构建；仅成功清空；失败批次 union 回 pending（`maybeStartBuildLocked` :603、`launchBuild` :699）。每个结果带 buildId，被取代则丢弃。
  - 连续两次**完全相同**的非编译错误 `InfrastructureFailure` 升级为 `InvalidationRequired(RELOAD_PIPELINE_FAILED)`，latch 每 baseline 只触发一次（`recordFailureLocked` :835、`ESCALATE_AFTER_IDENTICAL_FAILURES = 2` :879；`docs/reliability-gaps.md:110-141`）。
  - 重复 aapt2 拒绝 → `QuickBuildNotice.RELINK_STUCK`（每 streak 一次，不自动升级）。
  - 事件 `OrchestratorEvent`（:905）：`BuildSucceeded`（:926）、`BuildFailed`（:946）、`InvalidationRequired`（:961）等。
- `DeployPolicy`（`DeployPolicy.kt:61,87`）：**按 App 声明的组件**（setup.json `components`）而非本次重编译集合决定 `Recreate`/`Restart`；`RESTART_SENSITIVE_KINDS = {SERVICE, PROVIDER, APPLICATION}`（`ComponentInfo.kt:38`），排除 CoGo 注入的 `LogSenderService`/`LogSenderInstaller`（`COGO_INJECTED_COMPONENTS`，:58）；schema<2 的旧 baseline 返回 `RebuildProxyApp`（:95-97）。
- `GenerationTracker`（`GenerationTracker.kt:44,58,78,92`）：`next()` **先持久化再返回**（崩溃烧号不复用）；`adoptAtLeast(stamp)` 采纳 proxy app 构建 stamp 的 baseline generation；`GenerationStore` 端口（:10）。
- `RealIdInstall`（`RealIdInstall.kt:13-102`）：用已安装包的 `android:appComponentFactory` 判定是否 Quick Build proxy app（`QUICK_BUILD_APP_COMPONENT_FACTORY`，:21）；双向 clobber 确认（:45,61）；签名证书不一致拒绝安装（`signatureRefusal`，:79）。
- `LiveReloadExecutor` 接口与结果模型（`LiveReloadExecutor.kt:14-188`）：`BuildRequest`（:55）、`BuildOutcome`（:65）——`Success(generation, durationMillis, restarted, diagnostics)`、`RequiresProxyAppRebuild`、`CompileError(diagnostics, ...)`、`DeployFailure(message, proxyAppNotConnected, appNotRunning)`、`InfrastructureFailure(message, daemonDied)`；`BuildDiagnostic`（:179）。

#### 2.5.5 domain/telemetry（`telemetry/`）

- `E2eTimeline`（`E2eTimeline.kt:24,73,121,161,229`）：一次编辑一条时间线（queue、compile/dex/relink、deploy、restart 等 span、counts、residual = 未计时的剩余）；`format()` 单行日志供 benchmark 解析。
- `QuickBuildMetricsSink`（`QuickBuildMetricsSink.kt:16-118`）：`onSessionStarted`/`onBuildStarted`/`onBuildFinished`/`onInvalidation`/`onReloadTimeline`/`onProxyAppRebuild`；app 侧 `CompositeQuickBuildMetricsSink` 分发给 analytics/输出/bench 多个 sink（各自 guard，指标失败不得影响构建）。

#### 2.5.6 data 层（端口与适配，`quickbuild/core/.../data/`）

- `ProjectWatcher` 端口（`ProjectWatcher.kt:28`）与 `AndroidProjectWatcher`（`AndroidProjectWatcher.kt:48`）：
  - `FileObserver`（低延迟）+ 每 `DEFAULT_POLL_MILLIS=2000ms` 的 mtime xor size 轮询兜底（FUSE 会丢 inotify，:228-269,348）。
  - 监听根：每个模块的 `src`；外部文件（Gradle 配置）只靠轮询（:339-344）。`CREATE/MOVED_TO` 新目录递归注册（:174-219）；删除走 `reportDeletion` 且只对已跟踪路径发一次（:321-325）。
  - 批到达后 `restampSettled` 重记指纹避免重复构建（:281-287）；`onBatch` 异常只记日志不终止收集（:113-123）。
- `DaemonProcessClient`（`DaemonProcessClient.kt:52`）：
  - 用 `paths.javaBinary -jar paths.daemonJar` 启动子 JVM，cwd 为 daemon jar 所在目录，**清空环境**后只注入 `paths.daemonEnvironment()`（避免 Android 运行时 classpath 变量让 OEM 上的 OpenJDK 崩，:160-178）。
  - 单飞：`requestMutex`（:57）；请求/响应 id 对应（`CompletableDeferred` 表，:74-79）；每阶段 300s 超时（`DEFAULT_REQUEST_TIMEOUT_MILLIS = 300_000`，:726；写与等响应各一次，共可达 600s）。
  - stdout 泵（响应）、stderr 抽干并 re-log（`daemon(stderr): ...`）、死亡监视（非 `shutdown` 的退出触发 `deathListener`，:528-593）；`Spawn` 整体替换，晚到的 watcher 只影响自己的 child（:74-114）。
  - `configure` 成功后校验 `protocolVersion`（缺失也算不匹配），记录 `scratchFsType`（:207-278,233-252）。`compile`/`dex`/`relink` 解析统计与诊断（:291-377）；输出路径键缺失 → `Failed`（:658-681）。
  - `shutdown`：先礼貌 `shutdown` op（3s），关闭 stdin，2s 后 `destroyForcibly`，全部 `NonCancellable`（:394-418）。
- `AssetPackager`（`AssetPackager.kt:13-88`）：把改动资产打成 zip，条目名为资产根相对路径（`/` 分隔），归一化防 `..` 逃逸（:27-40）；删除的资产在 zip 中无条目但出现在 `relativePaths`（:65-72）。
- `FileGenerationStore`（`FileGenerationStore.kt:28-101`）：generation 计数器存于 **`<project>/.androidide/quickbuild/generation`**（**故意在 scratch 外**，跨会话存活，:12-18,97-100）；原子写（临时文件+rename，:60-84）；损坏/不可读 load 为 null。
- `QuickBuildScratch`（`QuickBuildScratch.kt:29-190`）：`<root>/<projectKey>/{work,out}`（`outDirFor` 传给 daemon 的 `outDir`，:87）；根为 app 私有存储（`noBackupFilesDir/quickbuild-scratch`，`EnvironmentQuickBuildPaths.kt:58-59`），避开 FUSE（同路径每文件 ~50x 开销，ADFA-4930）；**100MB 可用空间下限**（`DEFAULT_MIN_FREE_BYTES = 100MB`，:187）；`prepare`/`remove`/`sweep`（:127,146,168）。
- `QuickBuildPaths`（`QuickBuildPaths.kt:13-60`）：`javaBinary`、`daemonJar`、`runtimeAar`、`aapt2`、`d8Jar`、`composeCompilerPlugin`、`androidJar`、`projectScratchRoot`、`daemonEnvironment()`。
- `QuickBuildProjectLayout`（`QuickBuildProjectLayout.kt:33-163`）：约定式布局（默认 app 模块 `app/`，`src/main/{java,kotlin}`、`src/main/res`、`src/main/assets`、`src/main/AndroidManifest.xml`）；`allSources` 含 setup.json 的 `extraSourceRoots`（KSP/kapt 生成源）；`watchedRoots` = 所有发现模块的 `src`（深度≤4 扫 `build.gradle[.kts]`）；`watchedFiles` = 根 `settings.gradle[.kts]`/`gradle.properties`/`gradle/libs.versions.toml` + 各模块 `build.gradle[.kts]`；`liveReloadScope` = app 模块 `src`（:50,65,73,81,105,113,131,142）。
- `ProxyAppInfo`（`ProxyAppInfo.kt:19-197`）：解析 setup.json；`COMPONENT_SCHEMA_VERSION = 2`（:120）；`launcherProxyClass`（:109）。
- `QuickBuildDaemon` 端口（`QuickBuildDaemon.kt:17-99`）与 `DaemonConfig`（:205）、`CompileOutput`（:119）、`DexOutput`（:139）、`RelinkInputs`（:164）、`RelinkOutput`（:181）、`DaemonReply`（:222-257）。

#### 2.5.7 service 层（`quickbuild/core/.../service/`）

- **provision**：
  - `QuickBuildProvisioner` 接口（`QuickBuildProvisioner.kt:14-56`）：`provision()`、`rebuildProxyApp()`、`prebuildProxyApp()`、`cancelProxyAppBuild()`。
  - `ProxyAppBuildRunner`（`ProxyAppBuildRunner.kt:30,119,322`）：无状态 runner。`provision` 先查磁盘空间，再 `provisioner.provision()`，失败回退；`scratch.prepare`；`connections.beginSession(pkg, uid)`；`daemonController.markIntentionalTransition()` + `daemonController.start(layout, proxyApp)`；成功返回 `LiveSession`。rebuild 路径先 `shutdown` daemon 再跑 Gradle（释放内存），重新 install/configure/启动/重连。
  - `ProxyAppInstaller`（`ProxyAppInstaller.kt:196-807`）：`InstalledPackages` 端口（:30）；`ensureInstalled(apk, packageName)`（:266）——**先 sha256 比对已安装 APK 内容相同则跳过安装**（:270-280），否则走 `PackageInstaller` session + 广播判定（SUCCESS/PENDING_USER_ACTION/ABORTED/FAILURE），支持重新弹确认、超时 fail-fast、清理 stale session（`sweepStaleSessions`）、`confirmationNotGivenAtTimeout`（:630）。
  - `QuickBuildClobberCheck`（`QuickBuildClobberCheck.kt:25-70`）：无状态读已安装包的 `appComponentFactory` 判断双向占用确认，读失败 fail-closed（:62）。
  - `ProxyAppLauncher`（`ProxyAppLauncher.kt`）：`fun interface launch(packageName, activityClass?)`；app 实现 `AndroidProxyAppLauncher` 用 launcher 的 `getLaunchIntentForPackage`（`ACTION_MAIN`+`CATEGORY_LAUNCHER`，恢复任务），无 launcher 才用显式组件兜底（`app/.../AndroidProxyAppLauncher.kt`）。
- **deploy**：
  - `ProxyAppConnections`（`ProxyAppConnections.kt:16-204`）：**进程级单例 `INSTANCE`**（:154），因为 `QuickBuildHostService` 由系统实例化。`expectedUid`/`expectedPackage` 由 `beginSession(pkg, uid)` 设置（:84），`endSession`（:94）；`target: StateFlow<ConnectedTarget?>`（:167）；`reports: SharedFlow<TargetReport>`（:174，buffer 64，DROP_OLDEST）。
  - `QuickBuildHostService`（`QuickBuildHostService.kt:19-174`）：**exported** service，action `org.appdevforall.codeonthego.QUICK_BUILD_ACTION`（:171）；每个入站调用 `enforceCaller` 校验 `Binder.getCallingUid()` == `connections.expectedUid`，无会话一律 `SecurityException`（:154-168）；`connect` 注册 `ConnectedTarget` 并挂 `linkToDeath`；`onCreate` 安装 `ProxyAppPriorityHold`（防 freezer，:26-33）。
  - `DeployChannel`（`DeployChannel.kt:144-273`）：`DeploySender` 接口（:20）；`deploy(gen, dex?, arsc?, assets?, meta)` 先以 `CoroutineStart.UNDISPATCHED` 订阅 reports **再**做 `oneway` 调用（:159-178），按 generation 匹配；payload 以只读 `ParcelFileDescriptor` 传递（`openReadOnly`，:264）；默认 15s 超时（`DEFAULT_TIMEOUT_MILLIS = 15_000`，:271）；`DeployResult`（:78）含 Reloaded/Crashed/Disconnected/TimedOut/NotConnected 等。
  - `PayloadDeployer`（`PayloadDeployer.kt:23-423`）：在 compile+dex 成功后才分配 generation（`deploy` :78）；`deployPayload`（:116）在 `NotConnected` 时启动一次 proxy app 并重试一次（`deployRecovering` 定义在 :298）；restart 路径（`deployRestart` :170-235）发 `metadata(restart=true)`，等待断开（`restartDisconnectTimeoutMillis`）再 `launcher` 重启并等重连（`restartReconnectTimeoutMillis`）；`RetainedPayloadStore`（:65,137）保留最后一次 payload 供重连时重发；`metadata()`（:357）。
  - `BuildStatusJson`（`BuildStatusJson.kt`）、`RetainedPayloadStore`（`RetainedPayloadStore.kt`）、`ProxyAppPriorityHold`（`ProxyAppPriorityHold.kt`，bind `QuickBuildKeepAliveService`，:95-98）。
- **session**：
  - `QuickBuildSessionManager`（`QuickBuildSessionManager.kt:88-1659`）：持有 reducer + live session；**所有有状态逻辑跑在单线程 dispatcher**（构造参数 `dispatcher`，app 注入 `Executors.newSingleThreadExecutor`，`QuickBuildModule.kt:205-209`）；effect 用 `launch` 而非内联执行（`runEffect` :768）。入口：`onQuickBuildTapped(wroteSomething)`（:505）、`onCancelRequested`（:529）、`onFileSaved`（:541）、`onHostForegrounded`（:553）、`prebuild`（:565）、`onProjectSynced`（:581）、`onStandardRunCompleted`（:610）、`restartSession`（:622）、`awaitTeardown`（:639）、`onTrimMemory`（:669）、`onWatcherBatch`（:688）、`switchToProxyApp`（:982）、`teardown`（:1526）。
  - `LiveSessionFactory`（`LiveSessionFactory.kt:39,85`）组装 `LiveSession`（`LiveSession.kt:26,96,145,172`）：`SwitchableExecutor`（可换 delegate，重建 baseline 时保留 pending）与 `SessionWatch`。
  - `LiveReloadExecutorImpl`（`LiveReloadExecutorImpl.kt:40,105,198`）：按 `BuildRoute` 走：`WarmCompile`（compile+dex，不部署，:209-217）；`NoOp` 强制 tap 时重编译+relink+部署（:234-265）；`CodeOnly`（compileAndDex → deploy，:267-280）；`ResourcesOnly`（relink → deploy，:282+）；`CodeAndResources`；`AssetsOnly`；打包资产在 `ioDispatcher`（:224-231）；`decideDeploy`（:491）；`notifyProxyApp` 只在非暖编译时发 build status（:114,145-168）；`reportTimeline` 记 `QB-ReloadExecutor` 日志与指标（:180-189）。
  - `QuickBuildDaemonController`（`QuickBuildDaemonController.kt:21-332`）：`start`（:109）、`shutdown`（:119）、`noteDeath`（:140，带 epoch 的 exactly-one-transition）、`respawn`（:182）、`onTrimMemory`（:241，延迟 teardown）、`shrinkIfPending`（:270）、`configFor`（:300-320，`outDir = scratch.outDirFor(projectRoot)`、`compilerPlugins` 仅当 `proxyApp.composeEnabled`、`minApi = proxyApp.minApi`）。
  - `OrchestratorEventRouter`（`OrchestratorEventRouter.kt:22,58,143`）把 orchestrator 事件转成 session 事件/失败；`QuickBuildHistoryStore`（`QuickBuildHistoryStore.kt:8`）记录首次 tap。

### 2.6 `quickbuild:daemon`（源码事实）

- 入口 `DaemonMain.main`（`DaemonMain.kt:33-52`）：**保留真实 stdout 给协议**，把 `System.out` 重定向到 stderr（Kotlin 编译器会往 stdout 打东西，:34-36）；`serve`（:66-107）单线程循环，读一行→parse→route→encode→写回并 flush；`RequestRouter.Routed.ReplyThenExit`（shutdown）或 EOF 退出 0；读/parse/encode 都在 try 内，`isRequestFailure` 的异常（`Exception`/`OutOfMemoryError`/`StackOverflowError`）转为 `ok:false` 响应，其余致命错误重抛（:87-99；`RequestRouter.kt:168`）。
- `RequestRouter.route`（`RequestRouter.kt:92-105`）：`configure`/`compile`/`dex`/`relink`/`ping`/`shutdown` 分发；ping/configure 成功带 `protocolVersion`（:100）。
- `DaemonService`（`DaemonService.kt:27-349`）：
  - `configure`（:59-152）：校验每个工具路径（aapt2/d8Jar/androidJar 必填且非空；classpath 与 plugin 存在性检查，classpath 可为 jar 或目录）；**先构建新 Session 再释放旧 Session**（构造可能抛，先释放会让旧 session 持有已关闭的 r8 loader）；随后 swap 并 close 旧 compiler/dexTool；报告 `scratchFsType`（`scratchFilesystemType` :184）。
  - `compile`（:200-259）：`IncrementalCompiler.compile` + `JavaCompileStep.compile`，返回 `classesDir`/`classesChanged`/timings/`CompileStats`。
  - `dex`（:267-305）：`FinalStripper` + `DexTool.dex`，返回 `dexFile`/`stripMillis`/`d8Millis`/`DexStats`。
  - `relink`（:306-346）：`Aapt2Link.relink`，返回资源 apk（线键 `resourcesArsc`）/timings。
  - `shutdown`（:169）释放 session 工具。
- `IncrementalCompiler`（`IncrementalCompiler.kt:61,307,791`）：驱动 Kotlin Build Tools API（BTA）；`JVM_TARGET = "17"`（:791，与 javac `--release` 共用）；四条隐性约束（`docs/pipeline.md:629`）：必须 `SourcesChanges.Known`；shrunk snapshot 路径由 `setRootProjectDir` 推导且必须恰为 `<rootProjectDir>/shrunk-classpath-snapshot.bin`；首次编译必须把全部源当 changed 以 seed 缓存；`assureNoClasspathSnapshotsChanges(true)` 仅在 snapshot 存在后安全。classpath/plugin 以 **path+内容指纹**（文件 size+CRC；目录按排序的相对路径/size/CRC 遍历）校验，不匹配或缺失则清 IC 缓存与 snapshot；指纹**最后写**（`quickbuild/daemon/README.md` "Warm state, and the guard that keeps it honest"）。
- `JavaCompileStep`（`JavaCompileStep.kt:17,40,75`）：javac 进程内编译**全部** `.java`（非增量）；`javacOptions` 注释说明 `--release` 只钉字节码级别不钉平台 API（:75-116）；删除的 `.java` 的旧 `.class` 与嵌套类残留被显式清扫，删不掉则编译失败。
- `JavaSourceAbi`（`JavaSourceAbi.kt:36,60,108`）：对每个 `.java` 的 import 与声明（排除方法体，保留常量初值与注解）做指纹；类型名变化强制全量 Kotlin 重编译；无法解析/首次/无 javac 一律视为“ABI 变了”。
- `FinalStripper`（`FinalStripper.kt:15,25`）：清除 `ACC_FINAL`（Kotlin 类默认 final，否则生成的 proxy 无法 extends）；与 `gradle-plugin` 的 `ClassOpener` 必须逐字节一致（daemon 测试含 parity 测试，`quickbuild/daemon/build.gradle.kts:147-152`）。
- `DexTool`（`DexTool.kt:31,84`）：用 `URLClassLoader` 反射加载设备上的 r8/d8（优先 `<build-tools>/lib/d8.jar`，否则 staged `d8.jar`）；每次 dex 前清输出目录（多 dex 会被 deploy 路径拒绝，唯一信号是 dex 个数）；所有反射失败映射为 dex 失败并指明工具链。
- `Aapt2Link`（`Aapt2Link.kt:48,217,357`）：aapt2 以子进程运行并带 watchdog（避免单线程循环被卡死）；每次全量 compile+link 整个 `res/`；`--stable-ids` 必须（否则资源类型 id 漂移）；同时带 AGP 两种库资源机制（`libraryResourcePaths` `.flat` 与 `stableIds`）；项目 res 作为最后一个 `-R`；输出完整资源 apk 而非裸 arsc（:217）。
- `ProtocolCodec`（`ProtocolCodec.kt:24,33,127`）纯字符串函数；`KotlincDiagnosticsParser` 宽松解析 kotlinc 文本，未识别降级为无位置诊断；诊断有上限（kotlinc/javac/aapt2 各 50 条 + “+K more”，d8 截断 4000 字符，`quickbuild/daemon/README.md` Traps）。
- 构建与打包（`quickbuild/daemon/build.gradle.kts`）：Java 21 / `jvmToolchain(21)`（:11-18）；Kotlin 依赖取 `GRADLE_DISTRIBUTION_KOTLIN_VERSION`（:1,107-138，值 `"2.3.21"`，`composite-builds/build-deps-common/constants/.../constants.kt:26`）；`daemonJar`（:159-175）写 `Main-Class` 与 manifest `Class-Path`（按文件名列 runtime jars）；`stageDaemon`（:181-185）产出可运行 `build/daemon/`。**`kotlin-daemon-embeddable`/`kotlin-reflect` 不可排除**（排除会 `NoClassDefFoundError`），`kotlin-compiler-runner` 可排除。

### 2.7 `quickbuild:runtime`（源码事实）

**启动链**（`docs/pipeline.md:687-717`）：

1. proxy app manifest 声明 `android:appComponentFactory = ...QuickBuildAppComponentFactory`（由插件写入）；`QuickBuildAppComponentFactory`（`QuickBuildAppComponentFactory.java:18`）在 `instantiateApplication`/`instantiateActivity`/`instantiateProvider`/`instantiateReceiver`/`instantiateService` 中按 `LoaderRouter`/`PayloadStore` 选当前 generation loader（`pickLoader`，:85；Activity 等用当前 payload loader，失败回退默认 loader 并重抛真正的 payload 错误，:37-51）。
2. `QuickBuildRuntime.install(Application)`（`QuickBuildRuntime.java:89`）在 Application 实例化时安装：`ActivityTracker`、崩溃守卫等，无 Context 工作。
3. `PayloadStore.ensureBaseline(apkLoader)`（`PayloadStore.java:177-226`）：先加载内置于 APK 的 `assets/quickbuild/gen-0.dex`，其 generation 读 `assets/quickbuild/baseline-generation.txt`（`BaselineGeneration`，缺失/损坏读 0，`PayloadStore.java:29`）；再用 `InMemoryDexClassLoader`（以 APK loader 为 parent，`PayloadStore.java:115,201`）加载持久化的、**严格更新**的 generation（`PayloadPersistence`）。
4. 首个 Activity 创建时 `QuickBuildClient.bind(context)`（`QuickBuildClient.java:199-216`，`BIND_AUTO_CREATE`）并 `attachPersistence`；`onServiceConnected` 调 `IQuickBuildHost.connect(target, packageName, runningGeneration)`（`QuickBuildClient.java:149,309`）。断线/空绑定/死亡有 1s→30s 退避重绑（:31-34,349-374）。`SERVICE_ACTION = "org.appdevforall.codeonthego.QUICK_BUILD_ACTION"`、`IDE_PACKAGE = "org.appdevforall.codeonthego"`（:25,28）。

**一次 deploy（`IQuickBuildTarget.onPayload` → `QuickBuildRuntime.handlePayload`，`QuickBuildRuntime.java:338-520`）**：

- 接受条件：`Generations.accepts(runningGeneration, incomingGeneration)` 即**严格更新**（`Generations.java` `accepts`）；不满足则静默丢弃不回报（`:338` 附近，`docs/pipeline.md:698-716`）。
- 持久化：`PayloadPersistence` 以 `payload.dex`/`resources.arsc`/`assets.zip` 按 generation 命名写入，**最后原子 rename `meta.json`** 发布（`PayloadPersistence.java:20,28,90,362-403`）；store 以 baseline fingerprint 绑定，不匹配则丢弃（`docs/pipeline.md:780`）；失败 generation 记入 `quarantine.json`，`good.json` 保存最近一次上屏的 generation 作为回退（`PayloadPersistence.java:31-36,251-325,427-447`）。
- `metadata.restart == "true"`（`DeployMetadata.parse`）：持久化后 ack 并 `exitForRestart()`（`QuickBuildRuntime.java:780`）——`RestartHandoff`（`RestartHandoff.java`）把任务移到后台并等 Android 捕获顶层 Activity 状态（stop 全部 Activity + 主 looper drain）后杀进程；新进程 boot 持久化的 generation；CoGo 用 launcher intent 重启恢复任务（`component-proxying-design.md:232-255`）。
- 热换：`PayloadStore.apply` 用**新的** `InMemoryDexClassLoader` 加载整份 payload dex（用户类 + proxies；用户类只在 payload，父优先不可能命中旧副本）；`ResourceStore.applyTable`/`applyAssets`（`ResourceStore.java:181,226`）：
  - API 30+：一个长生命 `ResourcesLoader`，按 payload 换 provider（`ResourcesProvider.loadFromApk`；`ResourceStore.java:26,443`）；`applyTableWithLoader` 同时给 application Resources 挂 loader（:497）。
  - API 28/29：`LegacyResourceSwap` 反射 `AssetManager.addAssetPath` 并 flush 缓存（`LegacyResourceSwap.java`）；不能服务资产。
  - API 30+ 资产：`AssetExtractor.extractCumulative` 累积解压 + `DirectoryAssetsProvider` 挂到同一 `ResourcesLoader`（`ResourceStore.java:166,181`；`docs/pipeline.md:783`）。
- 主线程：`ActivityTracker.topActivity().recreate()`（`ActivityTracker.java`）；前台在 `onActivityResumed`（过 `FirstFrameGate`）后 `reportReloaded(generation, reloadMillis)`（`QuickBuildRuntime.java:542-560`）；后台在 apply 时 ack（:596）。
- 失败：`failReload` → 回滚到上一个 generation（`PayloadStore.restoreIfCurrent`，:254）并 `reportCrash`（:797-850）；`Generations.leavesMixedState` 处理资源已提交无法回滚的混合态（`Generations.java`）。
- 崩溃守卫/启动宽限：`BootProbation` + `FirstFrameGate`（`QuickBuildRuntime.java:40,229,854`；`docs/pipeline.md:708`）；有机崩溃在两次构建之间目前不上报（`docs/reliability-gaps.md:69-80`，v1.1）。
- 状态横幅：`StatusOverlay`（`StatusOverlay.java`，渲染状态化、可重复 render 不叠加）显示 `build_failed`/`reinstall_pending` 等（`BuildStatus.java` 解析，`QuickBuildRuntime.java:294`）。
- 保活：`QuickBuildKeepAliveService`（`QuickBuildKeepAliveService.java`）由 CoGo `ProxyAppPriorityHold` 绑定，防 cached-app freezer 冻结（否则 binder 线程不跑，每次保存都 deploy 超时）；必须在 `UNPROXIABLE_BY_NAME` 中保留原名（`component-proxying-design.md:225-231`）。
- 纯 Java、无 androidx、无 CoGo 依赖（`quickbuild/README.md:307`、`runtime/build.gradle.kts:25`）；`MiniJson` 手写解析器（只保留字符串/字符串数组）；`QuickBuildClassLoaders`/`LoaderRouter` 给 Activity proxy 的 `getClassLoader()` 用；`RuntimeLog` 统一 tag `QB-Runtime`。

### 2.8 `:app` 集成与 UI（源码事实）

- **闪电按钮** `QuickBuildAction`（`app/.../actions/build/QuickBuildAction.kt:52-116`）：`EditorActivityAction`，id `ide.editor.build.quickBuild`（:121）；图标/标签/描述/行为都由一个 `QuickBuildTone` 派生（`QuickBuildTone.kt:13-70`：READY/BUILDING/SLOW/RECONNECTING/ERROR，形状+颜色双编码）；`prepare` 时若标准构建占槽则禁用（:92-98）；`execAction` 在 BUILDING tone 时变停止按钮（:63-72）；长按下拉在 `EditorHandlerActivity.prepareOptionsMenu` 接线（:48-50）。
  - `launchTap`（:163-236）：同一时刻只允许一个 tap（`tapInFlight`，:150）；**先在 Activity 的 `lifecycleScope` 里 `sampleDirtyThenSaveAll`（先采样是否 dirty 再 saveAll，顺序是契约，:252-259）**；再确认 clobber（`awaitQuickBuildClobberConfirmed`，:221）；`trackFeatureUsed("quick_build")`；`sessionManager.onQuickBuildTapped(wroteSomething)`（:234）。
- **插件 API**：`PluginQuickBuildCoordinator`（`app/.../app/PluginQuickBuildCoordinator.kt:51-120`）实现 `QuickBuildProvider`（`availability()`/`status()`/`cancel()`/`start()`），复用 `QuickBuildAction.launchTap`；在 `CredentialProtectedApplicationLoader.kt:469` 绑定进 `buildServiceImpl.setQuickBuildProvider(...)`。
- **DI 图** `QuickBuildModule.kt:55-250`（Koin）：`ProxyAppConnections.INSTANCE`（:59）、`EnvironmentQuickBuildPaths`（:61）、`DaemonProcessClient`（:63-68）、`DeployChannel`（:70）、`InstalledPackages`（:72）、`QuickBuildHistoryStore`（:74）、`QuickBuildClobberCheck`（:83）、`ProxyAppInstaller`（:85-134，`launchInstallSession` 调 `ApkInstaller.installApkSession(... suppressPostInstallLaunch=true)`，`canShowConfirmDialog` 用 `ProcessLifecycleOwner` ≥ STARTED，:99-104）、`GradleQuickBuildProvisioner`（:136-148）、`QuickBuildOutputNarrator`（:153）、`GenerateSourcesDeferral`（:161-166）、`QuickBuildMetricsSink` 组合（:168-192）、`QuickBuildSessionManager`（:194-250，单线程 `QuickBuildSession` 线程，:205-209；`assetsLiveReloadable = SDK_INT >= R`，:224；`warmCompileEnabled` 由 bench hooks 控制，:220；`sweepInstallSessions`，:225-231；attach narrator/GenerateSourcesDeferral/bench state recorder，:236-248）。
- **启动与预构建**：`QuickBuildGraphWarmUp`（`app/.../quickbuild/QuickBuildGraphWarmUp.kt:27,45`）保证 Koin 图在 IO 线程首次构建（`ProjectHandlerActivity` 在 editor 启动时调用），主线程只读 `sessionManagerOrNull`；`QuickBuildPrebuildStagger`（`QuickBuildPrebuildStagger.kt:40`）把项目打开时的 eager prebuild 推迟固定窗口，避开同步/LSP/索引争用；`prebuild` 只 build 不安装不启 daemon（`QuickBuildProvisioner.kt:42`，`GradleQuickBuildProvisioner.kt:173`）。
- **Gradle 侧 provisioner** `GradleQuickBuildProvisioner`（`app/.../quickbuild/GradleQuickBuildProvisioner.kt:66-570`）：
  - `ProxyAppBuildPurpose`（:45-57）：`PROVISION(true)`/`PREBUILD(false)`/`REBASELINE(true)` 决定是否 stamp baseline generation。
  - `provision()`（:103-171）：不支持的工程类型直接失败；`runProxyAppBuild(PROVISION)`（:330，`SlotBusy` 作为独立结果，:341）；无 launchable activity/签名拒绝检查；`installer.ensureInstalled`；返回 `ProvisionOutcome.Success(proxyApp, uid, layout, variantName, baselineGeneration)`。
  - 构建参数（:393-397）：`-Pcotg.quickbuild.enabled=true`、`-Pcotg.quickbuild.runtimeAar=...`、`-Pcotg.quickbuild.baselineGeneration=<n>`；通过 ACS 的 `BuildService.executeTasks(tasks, arguments)` 执行 `assemble<Variant>`；`nextBaselineGeneration` 从同一 per-project 计数器 `GenerationTracker.open(FileGenerationStore.forProject(root)).next()`（:85-87）；`cancelProxyAppBuild` 只取消非用户可见构建（:509）。
  - 签名检查：安装前比较已安装包与候选 APK 的签名证书 SHA-256，不同直接拒绝（`RealIdInstall.signatureRefusal`）。
- **资产 staging** `QuickBuildArtifactStager`（`app/.../quickbuild/QuickBuildArtifactStager.kt`）：从 APK assets 解出 `data/common/quickbuild-runtime.aar` 与 `data/common/acs-quickbuild-plugin.jar` 到 `<ANDROIDIDE_HOME>/quickbuild/`；`data/common/quickbuild-daemon.zip` 不再随包（约 62MB，主要是 Kotlin 编译器），首次使用 Quick Build 时通过 `ReleaseAssets.QUICKBUILD_DAEMON` 按需下载并校验 sha256，缓存到 `quickbuild-daemon.zip`；后台预构建不触发下载（首次 tap 再取）；daemon 解压按安装 stamp（versionCode:lastUpdateTime）跳过；zip-slip 防护；发布产物由 `:quickbuild:daemon:quickBuildDaemonZip` 生成。
- **路径** `EnvironmentQuickBuildPaths`（`app/.../quickbuild/EnvironmentQuickBuildPaths.kt:13-68`）：`javaBinary = Environment.JAVA`（:27-28）、`daemonJar = <home>/quickbuild/daemon/quickbuild-daemon.jar`（:30-31）、`runtimeAar`（:33-34）、`aapt2 = Environment.AAPT2`（:36-37）、`d8Jar = <BUILD_TOOLS_DIR>/lib/d8.jar` 否则 `daemon/d8.jar`（:39-44）、`composeCompilerPlugin = daemon/compose-compiler-plugin.jar`（:46-47）、`androidJar = Environment.ANDROID_JAR`（:49-50）、`projectScratchRoot = context.noBackupFilesDir/quickbuild-scratch`（:58-59）、`daemonEnvironment()` 用 `Environment.putEnvironment(env, false)` 从零构建（:61-67）。
- **打包**（`app/build.gradle.kts`）：`quickBuildDistLinkedJars` 9 个 jar 名（:538-552）；`quickBuildDistJarCheck`（:559-650）校验 daemon runtimeClasspath 有这些名字、且 debug/release 的 Gradle 发行版 zip 的 `lib/` 里确实存在；`quickBuildBundledDistGate`（:651-666）；`quickBuildDistLinkedJarList`（:668-678）写 `dist-linked-jars.txt`；`quickBuildDaemonZip`（:679-700）打 `daemonJar` + 排除 linked jars 的 runtimeClasspath + 列表 + `compose-compiler-plugin.jar`；每个 variant 的 `copy<Variant>QuickBuildRuntimeAar`（:706）与 `copy<Variant>QuickBuildDaemonZip`（:731）加入 `data/common` assets。
- **状态/输出 UI**：`QuickBuildStatusBar`（`QuickBuildStatusBar.kt:54,71`）、`QuickBuildOutputNarrator`（`QuickBuildOutputNarrator.kt:24,123`，把 build 输出叙述进 Build Output，存活于 activity 之外）、`QuickBuildOutputLines`、`QuickBuildOutputMetricsSink`、`QuickBuildMessages`/`QuickBuildFlashes`/`QuickBuildTransitions`；`GenerateSourcesDeferral`（资源保存触发的 `generateSources()` 在会话活跃时延后合并执行，`docs/resource-updates.md`）。
- **门控**：`Experiment.QUICK_BUILD`（`common/.../utils/Experiment.kt:17`），由 `Experiments.isOn` 控制（`Experiment.kt` 的 `Experiments` 对象）；总开关是 `Download/CodeOnTheGo.exp` 文件（`EXPERIMENTS.md`）；`FeatureFlags.kt:37-38,172-173` 还有 `CodeOnTheGo.qbbench`（debug only，bench 入口 + `bench-events.jsonl`）与 `CodeOnTheGo.qbnoseed`（关闭 post-provisioning 暖编译）；flag 文件每进程只读一次（`quickbuild/README.md:276`）。`ProjectHandlerActivity.kt:504,965` 在实验关闭时不显示按钮/不 warm up；`EditorActivityActions` 类似。
- **指标**：`QuickBuildMetrics` 的 `MAX_EVENT_PARAMS = 25`（Firebase 上限，单测钉住，`app/.../analytics/quickbuild/QuickBuildMetrics.kt:180`）；`AnalyticsQuickBuildMetricsSink`、`BenchQuickBuildMetricsSink`（debug）、`CompositeQuickBuildMetricsSink`。
- **测试**：`quickbuild/core/src/test`（大量纯 JVM 域测试 + data/service 测试）、`quickbuild/daemon/src/test`（真实 BTA/kotlinc 编译、javac、aapt2/d8 由设备工具链 gating，`REQUIRE_BUILD_TOOLCHAIN=1` 失败而非跳过，`daemon/build.gradle.kts:73-85`）、`quickbuild/runtime/src/test`（JVM 单测）、`gradle-plugin/src/test`（TestKit）、`app/src/test`（provisioner/action/stager 等）、`app/src/androidTest`（QuickBuildFlagOffTest/SmokeTest/PipelineTest）；外部 `CodeOnTheGo-build-benchmark` 语料库与 E2E harness（`quickbuild/README.md:270-272`）。

### 2.9 关键数据流（源码事实，详见 `docs/pipeline.md`）

**首次 provisioning（一次 per baseline）**：

```
tap (QuickBuildAction.launchTap: saveAll → clobber 确认 → onQuickBuildTapped)
 → SessionReducer: Idle→Provisioning
 → QuickBuildSessionManager 执行 effect: ProxyAppBuildRunner.provision
 → QuickBuildScratch.freeSpaceShortfall / prepare
 → GradleQuickBuildProvisioner.provision → BuildService.executeTasks(assemble<Variant>, -P quickbuild...)
 → Gradle: QuickBuildPlugin 生成 proxy app APK + setup.json
 → ProxyAppInstaller.ensureInstalled (sha256 相同跳过；否则 PackageInstaller 广播)
 → connections.beginSession(pkg, uid) → daemonController.start (DaemonProcessClient.configure)
 → LiveSessionFactory 组装 LiveSession（watcher + orchestrator + executor）
 → ProxyAppLauncher 启动 proxy app → runtime QuickBuildClient bind → connect(target, pkg, runningGen)
 → SessionReducer: Provisioning→Ready；启动后台 WarmCompile；tap 则 switchToProxyApp
```

**每次保存（暖循环）**：

```
file write → AndroidProjectWatcher (FileObserver + 2s poll) → WatchFilter → coalesce(150ms/1s)
 → WatcherBatchReconciler → ChangedFiles.Known → QuickBuildSessionManager.onWatcherBatch
 → Orchestrator.onFilesChanged（pending union；单飞）
 → ChangeClassifier.classify → BuildRoute
   ├─ FullGradleBuild → OrchestratorEvent.InvalidationRequired → 会话 Invalidated → ProxyAppBuildRunner.rebuildProxyApp
   └─ live route → LiveReloadExecutorImpl.execute
        → DaemonProcessClient.compile(allSources, changed, removed) → IncrementalCompiler + JavaCompileStep
        → DaemonProcessClient.dex(classesDirs) → FinalStripper + DexTool
        → (资源) DaemonProcessClient.relink(resDirs, manifest, stableIds, libraryResources) → Aapt2Link
        → (资产) AssetPackager.packageAssets → assets-payload.zip
        → DeployPolicy.decide → Recreate / Restart / RebuildProxyApp
        → PayloadDeployer.deploy: GenerationTracker.next()（先落盘）→ DeployChannel.deploy
             → 打开只读 fd → IQuickBuildTarget.onPayload(gen, dexFd, arscFd, assetsFd, meta)
             → runtime: 接受（严格更新）→ 持久化 → 换 dex/资源 → recreate（或 restart）
             → IQuickBuildHost.reportReloaded(gen, ms)
        → BuildOutcome.Success → OrchestratorEvent.BuildSucceeded → session Deployed / Ready
        → 失败: CompileError（不部署，不烧 generation，发 build_failed status）/ DeployFailure / InfrastructureFailure
```

**Daemon 死亡**：`DaemonProcessClient` death listener → `SessionEvent.DaemonDied` → `Degraded` → `QuickBuildDaemonController.respawn`（epoch 守卫）→ `DaemonRespawned` → `Ready` + 背景暖编译。**低内存**：`onTrimMemory` 延迟 teardown daemon。

**Standard Run 竞争**：Gradle 槽位 `buildService.isBuildInProgress` 晚检查 → `SlotBusy` 独立结果（不当作构建失败）；取消检查 `isUserVisibleBuildInProgress`（Quick Build 的 stop tap 不能取消用户的 Standard Run）；安装槽位 `QuickBuildClobberCheck` 无状态确认；任意外部 Gradle 构建完成 → `refreshBaseline` 标记 live baseline 不可信或强制 proxy app rebuild（`docs/concurrency.md:58-100`）。

### 2.10 性能数据与 ADR 0016 / 设计取舍（源码事实）

- **4–6x**：2026-09-05..07 benchmark run，相对初始实验版（`quickbuild/README.md:5`）；A56 1.1s vs 4.7s，A06 2.8s vs 18.4s（`docs/adr/0016:11`）；条件：只统计成功 live-reload 的保存、Gradle 侧不含安装/启动、Java-heavy 的 ABI 变更可能输、首次开项目更慢（`quickbuild/README.md:7-11`）。
- A06 一行 Kotlin 增量构建 7.8s 分解：launch+config 3.9s、packaging+install 1.1s、dex+resource link 1.4s、kotlinc 1.2s；前三项无法加速或跳过（`docs/adr/0016:13-20`）。
- **ADR 0016 决策**（`docs/adr/0016:22-28`）：live reload 不用 Gradle；daemon 用 Kotlin BTA + javac + d8 + aapt2（无 AGP、无 r8）；Gradle 仍负责 proxy app provisioning 和分类器拒绝的编辑；**一个编译器而非两个（ADFA-4931）**：daemon zip 不带 `kotlin-compiler-embeddable` 等 9 个 jar，`QuickBuildArtifactStager` 在 provision 时链接设备 Gradle 发行版的副本，省 57.6MB（debug v8 APK）；代价是 daemon 的 Kotlin 版本必须等于发行版（`GRADLE_DISTRIBUTION_KOTLIN_VERSION`），`:app:quickBuildDistJarCheck` 构建期校验。
- ADR 0016 的负面：输出不与 Gradle 完全相同（有意）；第二条构建管线需要持续测试；无注解处理；live reload 覆盖窄；内存未调优（`docs/adr/0016:38-47`）。替代方案（更少任务的 Gradle、进程内编译、连 proxy app 也自建、ART hot-swap、patch android.jar）均被否（`docs/adr/0016:49-55`）。
- 其它已测数据：daemon 28 分钟 soak **537MB RSS**（中端机，`quickbuild/README.md:231`）；Gradle 侧 Metaspace 上限从 192 提到 384MB + 每档 daemon idle timeout（`quickbuild/README.md:235`）；scratch 移出 FUSE 带来暖编辑 **-36%** 子集中位（`docs/perf-roadmap.md:7`）；daemon IPC 20–60ms（`docs/perf-roadmap.md:84`）；暖编译使首次保存快（`docs/perf-roadmap.md:88-90`）；sora-editor-full（214 java + 74 kt）暖编辑 14.7s/14.9s/28.1s 细分（`docs/perf-roadmap.md:47-54`）；低配：4GB 档可跑，1.9GB 档卡在每次会话开头的 Gradle provisioning（`docs/low-spec-devices.md:21-27,62-83`）。
- 设计取舍：触发在**文件写入**而非编辑器保存事件（覆盖 git pull/termux/插件写）；AIDL + fd 而非 socket/共享存储；Gradle 插件建 proxy app 而非后处理 APK；**使用真实 applicationId**（共享安装槽位，牺牲共存换 `${applicationId}` 占位符/包绑定集成）；编译独立进程；只使用公开 API 的 classloader 热换（不 patch 代码）；scratch 放私有快存储（`quickbuild/README.md:211-259`）。

### 2.11 限制与回退（源码事实，`quickbuild/README.md:321-339`）

- API 28/29 资源热换路径从未在真机跑过（只有 JVM 测失败分支）`[unverified on device]`；API 28/29 资产不可热换（分类器直接回退）。
- 删除的资产在下次 proxy app 重建前仍可读（API 30+ overlay 只能加/替换不能隐藏）。
- Gradle 9 启动失败（`UnknownPluginException` from init-script plugin injection）未再验证；sora-editor/KISS 等新项目开始钉 Gradle 9。
- 库模块编辑需完整重建 + 安装 tap（~25s）；每次越界编辑都提示而非每会话一次。
- Kotlin/Java 语料失败与单测矛盾（未复跑）。
- Quick Build 比 CoGo 本身更吃 RAM；1.9GB 设备 provision 不了（卡在 Gradle）。
- Room 模板离线不能构建（bundle 依赖缺口，非 Quick Build 问题）。
- Compose 模板编辑循环未测。
- 证书固定服务（Maps/Sign-In）需要用户登记 debug 证书 SHA。
- aapt2 拒绝某个资源会阻塞后续所有保存（包括纯代码），直到修复或 Restart session；有 `RELINK_STUCK` 提示（不自愈升级）。
- 重载崩溃无自愈；两次构建之间的有机崩溃不报（v1.1）。
- 活的 service/provider 直到下次重启前仍调旧 helper 类；`STALE_COMPONENT_HELPERS` 提示一次。
- 强制 tap/daemon-respawn 的重建过度重启组件 App。
- `final` 库组件跳过代理（无可见代价）。
- 任一 `android:process` 使整个工程失去 Quick Build（构建期失败，只有构建日志解释）。

### 2.12 测试（源码事实）

- 单测（JVM）：core（domain 纯逻辑、data/service 用 fake）；daemon（真实 BTA/kotlinc/javac，aapt2/d8 按设备工具链 gating，`REQUIRE_BUILD_TOOLCHAIN=1` 强制失败）；runtime（JVM 单测 `Generations`/`PayloadPersistence`/`BuildStatus`/`DeployMetadata`/`LegacyResourceSwap` 文件半等，UI/Android 胶水排除在覆盖率门禁外，`runtime/build.gradle.kts:48-105`）；gradle-plugin（TestKit 真实构建）；app（provisioner/action/stager/安装/指标）。
- 设备/仪器测试：`QuickBuildFlagOffTest`、`QuickBuildSmokeTest`、`QuickBuildPipelineTest`；bench 入口 `QuickBuildBenchActivity`（debug + 双门控）。
- 语料库：外部 `CodeOnTheGo-build-benchmark`（两个 oracle：重编译类上界、输出等价性；不靠计时判正确性）。
- 已知测试缺口：没有测试跑真实 daemon jar 对真实 client（`DaemonProcessClientTest` 用脚本化 fake），协议回归只在设备上暴露（`quickbuild/README.md:272`）。

---

## 3. ACS 现状对照

### 3.1 ACS 现有构建/运行链路（源码事实）

| 关注点 | ACS 现状（file:line） |
|---|---|
| 安装身份 / namespace | `applicationId = dev.acs.ide`、`packageName/namespace = com.tom.rv2ide`（`composite-builds/build-logic/common/src/main/java/com/tom/rv2ide/build/config/BuildConfig.kt:28,31`；`core/app/build.gradle.kts:99,108`） |
| SDK/工具链版本 | AGP 9.2.0 / Gradle 9.6.1 / Kotlin 2.3.21（模板常量 `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/constants.kt:37-40`）；IDE 自身 compileSdk 37.2 / minSdk 26 / targetSdk 28（`BuildConfig.kt:49-70`） |
| 构建入口 | `QuickRunWithCancellationAction`（`core/app/src/main/java/com/tom/rv2ide/actions/build/QuickRunWithCancellationAction.kt:71`）：`quickRun`(:131) → `onModuleSelected`(:152) → `runBuild`(:205) → `saveAllResult()` + `buildService.executeTasks(taskName)`(:241) → `handleResult`(:321) → `install`(:372，`ApkInstaller.installApk` + `InstallationResultHandler.createEditorActivitySender` + `installationSessionCallback`，Shizuku 分支、`whenEditorResumed`)。 |
| Action 注册 | `EditorActivityActions.register`（`core/app/src/main/java/com/tom/rv2ide/utils/EditorActivityActions.kt:70,78`）；`ActionsRegistry`/`EditorActivityAction`；工具栏在 `EditorHandlerActivity`（`prepareOptionsMenu` 等） |
| BuildService 契约 | `core/projects/src/main/java/com/tom/rv2ide/projects/builder/BuildService.kt:36`：`isBuildInProgress`(:51)、`executeTasks(vararg)`(:76)、**`executeTasks(tasks: List<String>, arguments: List<String>)`**(:88，按次参数)、`buildOutput`(:101)、`lastBuildOutcome`(:112)、`cancelCurrentBuild`(:128) |
| Tooling 实现 | `GradleBuildService`（`core/app/src/main/java/com/tom/rv2ide/services/builder/GradleBuildService.kt:76`）：前台服务单例；`executeTasks(tasks, arguments)`(:205) 每次先 `syncInitScripts`(:229)；`getBuildArguments`(:275)；`ensureToolingServerStarted`(:679)；`cancelCurrentBuild`(:289)；`isBuildInProgress`(:120)。`ToolingConnection.getBuildArguments`（`ToolingConnection.kt:275`）拼 aapt2 override、logsender 开关、四份 init script（:304-316）与偏好；`ToolingApiServerImpl.executeTasks`（`tooling/impl/.../ToolingApiServerImpl.kt:330`）把 `message.arguments` 追加到连接级参数之后（:367）。 |
| 按次 init script 先例 | `SlimBuildRequest`（`core/app/src/main/java/com/tom/rv2ide/services/builder/SlimBuildRequest.kt:33,59`）：`--no-configuration-cache`、`--project-cache-dir`、`--init-script`、`-Pacs.slim.*`；`assets/acs-slim/acs-slim.init.gradle`；说明 ACS 已有“单次构建专用参数 + init script，不改工程文件”的成熟模式 |
| Gradle 插件注入 | `assets/androidide.init.gradle`（由 `GenerateInitScriptTask` 生成，`composite-builds/build-logic/plugins/.../GenerateInitScriptTask.kt:28,40`）把 `io.github.mohammed-baqer-null:rv2ide-gradle-plugin` 加入 buildscript classpath 并 apply `AndroidIDEInitScriptPlugin`（`tooling/plugin/.../AndroidIDEInitScriptPlugin.kt:38`），后者给每个子项目 afterEvaluate apply `BuildInfo.PACKAGE_NAME` 插件（`AndroidIDEGradlePlugin.kt:29`），其下再按 `PROPERTY_LOGSENDER_ENABLED` apply `LogSenderPlugin`（`LogSenderPlugin.kt:35`） |
| aapt2 | `Aapt2Selector.effective()`（`core/app/src/main/java/com/tom/rv2ide/services/builder/Aapt2Selector.kt:47,84`）：随包 37.0.0 自检可用则用，否则回退 `Environment.AAPT2`（34.0.4）；传给 Gradle `-Pandroid.aapt2FromMavenOverride=...`（`ToolingConnection.kt:287-291`） |
| JDK | `JdkDistributionProviderImpl`（`core/app/.../app/configuration/JdkDistributionProviderImpl.kt:30`）扫描 `JdkUtils.findJavaInstallations()`，写 `BuildPreferences.javaHome`，更新 `Environment.JAVA_HOME`/`Environment.JAVA`；`Environment` 默认 17 → 21 → 25 兜底（`core/common/.../Environment.java:98-106`）；`Environment.JAVA` 是 `$JAVA_HOME/bin/java`（:112） |
| 路径/环境 | `Environment`（`core/common/src/main/java/com/tom/rv2ide/utils/Environment.java`）：`JAVA_HOME`(:44)、`ANDROID_HOME = $HOME/android-sdk`(:45,93)、`ANDROID_JAR = $ANDROIDIDE_HOME/android.jar`(:54,89，assets 解出的 jar，给 LSP 用)、`INIT_SCRIPT`(:58)、`GRADLE_USER_HOME`(:59)、`AAPT2`(:60)、`JAVA`(:61)；`putEnvironment`(:156) 构造子进程环境（HOME/ANDROID_HOME/JAVA_HOME/GRADLE_USER_HOME/SYSROOT/LD_LIBRARY_PATH/TMPDIR） |
| SDK 组件 | `SdkManagerInstaller`（`core/app/.../handlers/system/installer/SdkManagerInstaller.kt`）：`$ANDROID_HOME/platforms/<ver>/android.jar`、`$ANDROID_HOME/build-tools/<ver>/`（d8 在 `lib/d8.jar`）、platforms 目录名带 minor（如 `android-37.2`） |
| 安装链路 | `ApkInstaller.installApk(context, sender, apk, callback)`（`core/common/src/main/java/com/tom/rv2ide/utils/ApkInstaller.kt:39,53`，MIUI 走 intent 兜底）；`InstallationResultHandler.createEditorActivitySender`/`onResult`（`core/app/.../utils/InstallationResultHandler.kt:33,41,54`）；`InstallationResultReceiver`（`core/app/.../services/InstallationResultReceiver.kt:31`）post `InstallationResultEvent`；`BaseEditorActivity.onInstallationResult`（`core/app/.../activities/editor/BaseEditorActivity.kt:746`）弹 Snackbar 或按 `BuildPreferences.launchAppAfterInstall` 启动；`installationSessionCallback`（:2156）；`ApkSignature.ensureInstallable`（`core/app/.../utils/ApkSignature.kt:33`）；`IntentUtils.launchApp`（`core/app/.../utils/IntentUtils.kt:95`） |
| 项目模型 | `AndroidModule.getSelectedVariant()`（`core/projects/src/main/java/com/tom/rv2ide/projects/android/AndroidModule.kt:492`）；`variant.mainArtifact.applicationId`/`assembleTaskName`/`assembleTaskOutputListingFile`（`QuickRunWithCancellationAction.kt:335,431`）；`ProjectManagerImpl`（`core/projects/.../internal/ProjectManagerImpl.kt:75`）`projectDirPath`、`generateSources`(:281)；资源保存通过 EventBus `DocumentSaveEvent` → `generateSourcesIfNecessary`(:407) |
| 工程模板 | 单 `:app` 模块（`core/app/src/main/assets/BasicActivity` 等，wrapper 从 assets 拷贝）；QuickDevelop 有额外 `:ticode` 库模块；模板 AGP 9.2.0/Kotlin 2.3.21/Gradle 9.6.1 |
| 并发/DI/事件 | kotlinx-coroutines 1.10.2（`gradle/libs.versions.toml:28,139-140`），StateFlow 已用；`Lookup` 服务定位；`@AutoService`；EventBus；无 Koin/Hilt；`BackgroundBuildManager`/`BuildConnectionRegistry` 支持多项目后台构建与并发 permit（`core/app/.../services/builder/BackgroundBuildManager.kt:66`、`BuildConnectionRegistry.kt:37,79`） |
| 实验开关 | 无 `Experiments` 机制；已有 `DevOpsPreferences`（`utilities/preferences/.../DevOpsPreferences.kt`）与 `BuildPreferences`（`utilities/preferences/.../BuildPreferences.kt`）可扩展；`BuildPreferences` 已有 `javaHome`、aapt2 版本、slim build 等偏好 |
| 监视 | 无 FileObserver 项目文件监视；仅编辑保存事件（EventBus）与 `ProjectManagerImpl` 的文件事件 |

### 3.2 对照表（组件 × 状态）

| 组件 | ACS | 说明 |
|---|---|---|
| 线协议 `quickbuild:protocol` | **缺** | 需新建纯 Kotlin 模块（或放 `core/` 下），协议可直接照搬 |
| `quickbuild:core` domain | **缺** | 需新建 Android 库模块；纯 JVM 部分可几乎原样移植（改包名） |
| `quickbuild:core` data/service | **缺** | 需新建；Android 适配改 ACS 的 `Environment`/`Lookup`/`EventBus` |
| `quickbuild:daemon` | **缺** | 需新建 Kotlin JVM 模块 + 打包进 APK assets（或按需组件） |
| `quickbuild:runtime` | **缺** | 需新建 Android 库（纯 Java AAR，minSdk 需 28/30 分级） |
| Gradle 插件（QuickBuildPlugin + 5 tasks + manifest transform + proxy gen + payload transform + setup.json） | **缺** | 需加到 `tooling:plugin`（或独立模块）并由 `AndroidIDEGradlePlugin` 按属性 apply；需对齐 AGP 9.2.0 API |
| `:app` 集成（action/DI/provisioner/stager/install/launcher/status/metrics） | **部分可复用** | `BuildService.executeTasks(tasks, arguments)`、init script、安装广播、`Environment`、`IntentUtils.launchApp`、`ApkSignature` 可复用；其余需新增 |
| 安装确认/占用/签名 | **部分** | `ApkSignature.ensureInstallable`、`ApkInstaller` 可复用；需新增可 await 的 install 结果流 + `PENDING_USER_ACTION` 前台门控 + 真实 applicationId 占用检查 |
| 文件监视 | **缺** | 需新增 `AndroidProjectWatcher`（FileObserver + poll） |
| 实验门控 | **缺** | 需新增开关（偏好项或文件 flag，见 §4.13） |
| 指标/输出叙述 | **部分** | ACS 有 Build Output/EventBus/日志；需新增 `QuickBuildMetricsSink` 实现与输出叙述 |

### 3.3 ACS 可复用的具体接口

1. **按次构建参数 + init script**：`BuildService.executeTasks(tasks, arguments)`（`BuildService.kt:88`）与 `ToolingApiServerImpl` 的 `message.arguments` 追加（`ToolingApiServerImpl.kt:367`）可直接用于 proxy app 构建（`-Pacs.quickbuild.enabled=true` 等），无需改 Tooling 协议；`ToolingConnection` 的 init script 列表（`ToolingConnection.kt:304`）可再加一份 `acs-quickbuild.init.gradle`（或复用 `AndroidIDEGradlePlugin` 内的属性门控）。
2. **Gradle 插件注入**：`AndroidIDEInitScriptPlugin` 已把 `rv2ide-gradle-plugin` 放到 buildscript classpath 并对每个子项目 apply `AndroidIDEGradlePlugin`（`AndroidIDEInitScriptPlugin.kt:38-75`），在 `AndroidIDEGradlePlugin` 里按 `-Pacs.quickbuild.enabled=true` apply `QuickBuildPlugin` 即可（与 CoGo `AndroidIDEGradlePlugin` 模式相同，`gradle-plugin/.../AndroidIDEGradlePlugin.kt:89-96`）。需把 `tooling:plugin` 的 AGP 编译依赖提到 AGP 9.2.0 或至少覆盖 `ScopedArtifacts` API。
3. **aapt2**：`Aapt2Selector.effective()` 直接作为 `DaemonConfig.aapt2`（必须验证 37.0.0 支持 `--stable-ids` 与 `aapt2 compile/link`；34.0.4 亦需验证）。
4. **JDK**：`Environment.JAVA` / `BuildPreferences.javaHome` / `JdkDistributionProviderImpl`；需新增「选一个 ≥21 的 JDK 给 daemon」的解析（见 §4.4）。
5. **d8 / android.jar**：`Environment.ANDROID_HOME` 下 `build-tools/<ver>/lib/d8.jar` 与 `platforms/<compileSdk>/android.jar`；需按项目 variant 的 compileSdk/minSdk 解析，而不是用 `Environment.ANDROID_JAR`（那是给 LSP 的固定 assets jar）。
6. **安装**：`ApkInstaller.installApk` 的 session 实现、`ApkSignature.ensureInstallable`、`IntentUtils.launchApp`、`InstallationResultReceiver` 的广播模式；需要新增会话可等待的 verdict 通道（见 §4.9）。
7. **事件/DI**：EventBus（`InstallationResultEvent`、`DocumentSaveEvent`）、`Lookup`、`@AutoService`、单例 `object`、`CoroutineScope`/`StateFlow`/`SharedFlow`（coroutines 1.10.2）。
8. **多项目/并发门控**：`BackgroundBuildManager`/`BuildConnectionRegistry` 的 permit 模型可参考用于「Gradle 槽位」检查；`GradleBuildService.isBuildInProgress`、`cancelCurrentBuild`。
9. **资源保存的 `generateSources` 延后**：CoGo 的 `GenerateSourcesDeferral` 对应 ACS `ProjectManagerImpl.generateSources`（`ProjectManagerImpl.kt:281`）与 `DocumentSaveEvent`（:407）——可做同样的会话期延后合并。

### 3.4 ACS 必须新增的清单（按 CoGo 组件映射）

- `quickbuild/protocol`：`DaemonProtocol.kt`（类型/常量/统计）＋单测。
- `quickbuild/core`：`domain/{watch,classify,session,reload,telemetry,annotations}`（可高度照搬，改包名 `com.tom.rv2ide.quickbuild.*`）；`data/{AndroidProjectWatcher,DaemonProcessClient,AssetPackager,FileGenerationStore,QuickBuildScratch,QuickBuildPaths,QuickBuildProjectLayout,ProxyAppInfo,QuickBuildDaemon,ProjectWatcher}`；`service/{provision,deploy,session,telemetry}`；AIDL 源放 runtime 模块、core 用 `aidl.srcDir` 复用。
- `quickbuild/daemon`：`DaemonMain`/`DaemonService`/`compile/*`/`dex/*`/`res/*`/`protocol/*`；`daemonJar` + `stageDaemon`；依赖解析与版本策略（§4.5）。
- `quickbuild/runtime`：全部 Java 类与 AIDL；manifest 的 `<queries><package android:name="dev.acs.ide"/></queries>` 与 `QuickBuildKeepAliveService`；`appComponentFactory` 由插件写 merged manifest（不要在 runtime manifest 里声明，避免与 androidx.core 的 `CoreComponentFactory` 合并冲突，`runtime/src/main/AndroidManifest.xml` 注释）。
- `gradle-plugin` 侧：`QuickBuildPlugin`、`QuickBuildManifestTransformer`、`ComponentProxiabilityResolver`、`ProxySourceGenerator`、`ClassOpener`、`SupertypeResolver`、`QuickBuildJson`、`QuickBuildTasks`、`BaselineGenerationAsset`、`RuntimeClassesExtractor`；属性常量（`acs.quickbuild.enabled/runtimeAar/baselineGeneration`）加到 `tooling:plugin-config` 或 `tooling:api`。
- `:app`：`QuickBuildAction`（或复用/改造现有 toolbar 位置）、`QuickBuildModule`→ACS 手动图/`Lookup` 装配、`QuickBuildSessionManager` 宿主、`GradleQuickBuildProvisioner`（调 `BuildService.executeTasks(tasks, arguments)`）、`QuickBuildArtifactStager`、`EnvironmentQuickBuildPaths`（基于 `Environment` 与 `Context.noBackupFilesDir`）、`ProxyAppInstaller` 的 ACS 广播适配、`AndroidProxyAppLauncher`、`QuickBuildClobberCheck`/`RealIdInstall` 的 PackageManager 适配、状态栏/输出叙述/指标、实验开关。
- Manifest：exported `QuickBuildHostService`（action 用 `dev.acs.ide.QUICK_BUILD_ACTION`，`runtime/.../QuickBuildClient.java` 的 `SERVICE_ACTION`/`IDE_PACKAGE` 同步改成 ACS 的 applicationId）、安装结果 receiver。
- 资产：runtime AAR 与 daemon zip（或按需组件）打入 APK assets；构建任务参照 `app/build.gradle.kts:538-744` 移植并适配 ACS 的 `AddFileToAssetsTask`/`AndroidIDEAssetsPlugin`。

### 3.5 关键差异与适配点

| 差异 | 影响 | 处理（[设计]） |
|---|---|---|
| **无 Koin** | `QuickBuildModule` 的 `single{}` 装配不能照搬 | 新增 `QuickBuildGraph` 单例（`object`/`Lookup` 注册）手工装配；`ProxyAppConnections` 仍需进程级单例（系统实例化 `QuickBuildHostService`） |
| **无随包 Gradle 发行版** | ADR 0016 的「链接 9 个 Kotlin jar」不成立 | 见 §4.5：随包或按需组件（走 ACS 三源同步）；不要从 `wrapper/dists` 链接（版本/存在性不可靠） |
| **默认 JDK 17** | daemon 以 Java 21 编译；BTA 需匹配 | 新增 `DaemonJdkResolver`：优先 `BuildPreferences.javaHome` 若 ≥21，其次扫描 `$PREFIX/lib/jvm/java-2x-openjdk`（ACS 已有 21/25 安装位，`Environment.java:98-106`），无则提示安装/回退 FullGradleBuild |
| **minSdk 26 / 测试机 API 29** | API 30+ `ResourcesLoader` 不可用；资产不可热换 | 分类器 `assetsLiveReloadable = SDK_INT >= 30`（与 CoGo 相同）；API 29 走 `LegacyResourceSwap` 且必须真机验证（CoGo 未验证过，风险高）；阶段 2 前资源编辑可先保守回退 Gradle |
| **targetSdk 28 / Android 10 后台限制** | 安装确认、启动 proxy app 受后台限制 | 复用 ACS 已有的 `whenEditorResumed`（`QuickRunWithCancellationAction.kt:479`）与 CoGo 的「确认对话框仅前台可显示」探测（`QuickBuildModule.kt:99-104`） |
| **安装广播是 EventBus + Activity 生命周期绑定** | 会话不能 await 安装 verdict | 新增会话级 `QuickBuildInstallReceiver`（或 `ApkInstaller` 返回 `CompletableDeferred`/Flow 的变体）；`PENDING_USER_ACTION` 需前台时弹确认 Intent；处理超时/放弃 session |
| **无 `noBackupFilesDir` 的 quickbuild 目录** | scratch 需要 app 私有存储 | `context.noBackupFilesDir/quickbuild-scratch`（`EnvironmentQuickBuildPaths` 已同样可行） |
| **无 `Experiments` 文件门控** | 需可关闭的 feature flag | 见 §4.13：`DevOpsPreferences` 布尔 + 可选 debug 文件 flag；默认关 |
| **无 `GenerateSourcesDeferral`** | 资源保存触发 `generateSources` 与 live reload 争 CPU/槽位 | 新增会话期 deferral 包装 `ProjectManagerImpl.generateSources`（对应 CoGo 方案，`docs/resource-updates.md`） |
| **ACS 模板多模块（QuickDevelop `:ticode`）** | 库模块编辑不能热更 | 与 CoGo 相同：非 app 模块 → `NON_APP_MODULE_SOURCE_CHANGED` → FullGradleBuild |
| **ACS 有 `LogSenderPlugin`（logwire）注入组件** | 重启规则会误判 | `COGO_INJECTED_COMPONENTS` 需换成 ACS 注入的组件类名（`logging/logsende` 的 service/provider 实际类名，需从 `tooling/plugin/.../LogSenderPlugin.kt` 确认）；否则每个 App 每次保存都重启 |
| **无 `QuickBuildProvider` 插件 API** | 插件侧集成缺失 | 阶段 3 可加；不影响核心闭环 |
| **运行身份** | runtime 的 `IDE_PACKAGE`/`SERVICE_ACTION`/`appComponentFactory`/manifest `queries` 要写 ACS 的 applicationId | 统一改为 `dev.acs.ide`（安装身份）而非 namespace `com.tom.rv2ide`；`RealIdInstall.QUICK_BUILD_APP_COMPONENT_FACTORY` 与插件写入值保持单一常量 |

---

## 4. 移植设计

> 以下未特别标注的均为 `[设计]`。目标是**完整体系闭环**，允许阶段化，但每阶段都必须是可运行、可验证、可回退的闭环。

### 4.1 ACS 侧模块与包划分

目录与 Gradle 模块（沿用 CoGo 结构，便于逐文件移植与审查）：

```
quickbuild/
  protocol/     -> :quickbuild:protocol   (Kotlin JVM, 无 Android)
  core/         -> :quickbuild:core       (Android library, AIDL, 依赖 protocol)
  daemon/       -> :quickbuild:daemon     (Kotlin JVM, 依赖 protocol)
  runtime/      -> :quickbuild:runtime    (Android library, 纯 Java, AIDL)
```

- 包名：`com.tom.rv2ide.quickbuild.*`（domain/data/service/protocol/daemon/runtime），AIDL 包 `com.tom.rv2ide.quickbuild`（`IQuickBuildHost.aidl`/`IQuickBuildTarget.aidl`），runtime Java 包 `com.tom.rv2ide.quickbuild.runtime`。**GPL-3.0 版权头保留**（CoGo 与 ACS 同为 GPL-3.0；逐文件保留 CoGo 原作者版权头并加移植说明）。
- `settings.gradle.kts` 增加 `:quickbuild:protocol`、`:quickbuild:core`、`:quickbuild:daemon`、`:quickbuild:runtime`。
- 依赖方向保持 `domain -> 无`、`data -> domain`、`service -> domain/data`（`quickbuild/core/README.md` 的单向规则）；`core` 不依赖 `runtime`（`aidl.srcDir("../runtime/src/main/aidl")`）。
- Gradle 插件放 `tooling:plugin` 的新包 `com.tom.rv2ide.gradle.quickbuild`（`QuickBuildPlugin` 等），属性常量放 `tooling:plugin-config`（如 `PROPERTY_QUICK_BUILD_ENABLED = "acs.quickbuild.enabled"` 等，与 CoGo 的 `cotg.quickbuild.*` 对应）。
- `:app` 集成放 `core/app/src/main/java/com/tom/rv2ide/quickbuild/`（或 `quickbuild/` 下与现有 `services/builder` 对齐），新增 `QuickBuildGraph` 手工装配（替代 Koin）。

### 4.2 协议与数据模型签名草案

**可直接照搬（改包名）**：`DaemonProtocol.kt` 全部类型与常量、`DaemonOps`/`RequestKeys`/`ResponseKeys`、`CompileStats`/`DexStats`、`DaemonResponse.PROTOCOL_VERSION = 1`、`ParseResult`；`quickbuild/protocol/README.md` 的版本偏移规则原样保留。AIDL 两个文件原样保留，只改 package 声明（方法顺序**不得**改动，只能末尾追加）。

**ACS 侧新增/改名常量**：

```kotlin
// tooling/plugin-config 或 tooling/api
object QuickBuildConfig {
  const val PROPERTY_ENABLED = "acs.quickbuild.enabled"
  const val PROPERTY_RUNTIME_AAR = "acs.quickbuild.runtimeAar"
  const val PROPERTY_BASELINE_GENERATION = "acs.quickbuild.baselineGeneration"
}
```

```kotlin
// runtime 与 app 共享的单一真源（app 侧读、插件写、runtime 用）
const val QUICK_BUILD_APP_COMPONENT_FACTORY = "com.tom.rv2ide.quickbuild.runtime.QuickBuildAppComponentFactory"
const val QUICK_BUILD_ACTION = "dev.acs.ide.QUICK_BUILD_ACTION"   // 用 applicationId，不用 namespace
const val QUICK_BUILD_HOST_PACKAGE = "dev.acs.ide"               // runtime bind 的显式包名
```

**建议的端口签名（与 CoGo 一致，ACS 包名）**：

```kotlin
// core/data
interface QuickBuildPaths { val javaBinary: File; val daemonJar: File; val runtimeAar: File
  val aapt2: File; val d8Jar: File; val composeCompilerPlugin: File; val androidJar: File
  val projectScratchRoot: File; fun daemonEnvironment(): Map<String, String> }
interface QuickBuildDaemon { val isRunning: Boolean; val scratchFsType: String?
  suspend fun start(config: DaemonConfig): DaemonReply<Unit>
  suspend fun compile(allSources: List<File>, changedFiles: List<File>, removedFiles: List<File>): DaemonReply<CompileOutput>
  suspend fun dex(classesDirs: List<File>): DaemonReply<DexOutput>
  suspend fun relink(inputs: RelinkInputs): DaemonReply<RelinkOutput>
  suspend fun ping(): Boolean; suspend fun shutdown(); fun setDeathListener(listener: ((Int) -> Unit)?) }
interface ProjectWatcher { fun start(onBatch: (ChangedFiles.Known) -> Unit); fun stop() }
interface GenerationStore { suspend fun load(): Long?; suspend fun save(generation: Long) }
interface QuickBuildProvisioner { suspend fun provision(): ProvisionOutcome
  suspend fun rebuildProxyApp(): ProxyAppRebuildOutcome; suspend fun prebuildProxyApp() {}
  fun cancelProxyAppBuild(): Boolean = false }
interface DeploySender { suspend fun deploy(...): DeployResult; fun notifyBuildStatus(statusJson: String)
  suspend fun awaitDisconnect(timeoutMillis: Long): Boolean; suspend fun awaitReconnect(timeoutMillis: Long): Long? }
fun interface ProxyAppLauncher { fun launch(packageName: String, activityClass: String?): Boolean }
```

**ACS 独有的新增端口**：

```kotlin
// 会话可 await 的安装结果（替代 CoGo 的 Flow<InstallBroadcast> + PackageInstaller 广播）
interface QuickBuildInstallSession {
  suspend fun ensureInstalled(apk: File, packageName: String): InstallOutcome
}
sealed interface InstallOutcome { data class Installed(val uid: Int): InstallOutcome
  data class ConfirmationNotGiven(val message: QuickBuildMessage): InstallOutcome
  data class Failed(val message: QuickBuildMessage): InstallOutcome }
// 安装适配器内部：registerReceiver → CompletableDeferred<Verdict>；PENDING_USER_ACTION 仅当前台时弹确认
```

**setup.json schema**：保留 `schema = 2`（与 CoGo 的组件元数据语义一致），字段名不改（`proxyAppId` 等），ACS 侧 `ProxyAppInfo` 解析兼容旧别名。若 ACS 需要新增字段（如 `kotlinVersion`/`agpVersion`/`compileSdk`），按 CoGo 规则**不 bump schema**（新增字段可选、旧端忽略），但 `schema` 仍作为重启契约门槛（<2 → `RebuildProxyApp`）。

### 4.3 Gradle 插件侧（proxy app 生成）

**接入点**：`AndroidIDEGradlePlugin.apply`（`tooling/plugin/src/main/java/com/tom/rv2ide/gradle/AndroidIDEGradlePlugin.kt:29`）在 `plugins.hasPlugin(APP_PLUGIN)` 且 `findProperty(PROPERTY_QUICK_BUILD_ENABLED) == "true"` 时按类名反射 apply `QuickBuildPlugin`（与 CoGo `gradle-plugin/.../AndroidIDEGradlePlugin.kt:89-96` 相同）。属性由 `GradleQuickBuildProvisioner` 通过 `BuildService.executeTasks(listOf(assembleTask), args)` 传入（`BuildService.kt:88`、`ToolingApiServerImpl.kt:367`）。

**移植任务与类**（几乎逐文件，改包名与 AGP 兼容点）：

- `QuickBuildPlugin`：`variant.debuggable` 才配置；强制 `-Pacs.quickbuild.runtimeAar` 存在；runtime AAR 只加 runtime 配置（`variant.runtimeConfiguration` 等价物：ACS 的 `tooling:plugin` 需确认 AGP 9.2 的 `ApplicationVariant`/`VariantDependencies` 访问方式——CoGo 用 `ApplicationVariantImpl.variantDependencies.runtimeClasspath`，AGP 9.2 下需验证，`[未验证]`）；Compose 检测 `finalizeDsl`；五个任务按 `QuickBuildTasks.kt` 移植。
- `QuickBuildManifestTransformer`：`android:process`/`isolatedProcess`/`multiprocess` 失败；activity/provider 代理；activity-alias 合成（复制 `exported`/`permission`/`enabled`）；service/receiver 保留名并记录；中和 `backupAgent`；写 `appComponentFactory`（常量用 ACS 的）。
- `ComponentProxiabilityResolver`：`UNPROXIABLE_BY_NAME` 加入 ACS 的注入组件（logsender 实际类名 + `QuickBuildKeepAliveService` + androidx/Firebase 同名项）；`ACC_FINAL` 读取依赖 artifacts。
- `ProxySourceGenerator`：`extends` 子类；activity 覆盖 `getClassLoader()` 调 ACS runtime 的 `QuickBuildClassLoaders`；Java 保留字校验。
- `ClassOpener`：与 daemon `FinalStripper` 逐字节一致（保留 parity 测试）。
- `QuickBuildPayloadTransformTask`：`ScopedArtifacts.Scope.PROJECT` 分流到 `payload-classes/`，交回只含 R 的 jar。
- `QuickBuildPayloadDexTask`：javac proxies + dex（用 AGP 自带 D8 API 或复用构建内 d8）生成 `assets/quickbuild/gen-0.dex`，min API 用 variant 的 `minSdk`；输出到 `generatedAssets`（`QuickBuildPlugin.kt:243-260`）。
- `QuickBuildBaselineGenerationTask`：写 `assets/quickbuild/baseline-generation.txt`。
- `QuickBuildProxyAppReportTask`：写 `build/quickbuild/<variant>/setup.json`（含 `classpath`、`payloadJars`、`proxyClassesDir`、`manifestPath`、`sourceRoots`、`stableIdsPath`、`libraryResourcePaths`、`minApi`、`composeEnabled`、`annotationProcessors`、`components`、`schema=2`）。
- **AGP 9.2 兼容注意**：ACS 自身是 AGP 9.2.0；`tooling:plugin` 当前以 `AGP_VERSION_MINIMUM` 编译（`tooling/plugin/build.gradle.kts`），需为 QuickBuild 类引入 AGP 9.2 的 Variant/ScopedArtifacts API（CoGo 为 QuickBuild 用仓库 AGP 编译，`gradle-plugin/build.gradle.kts` 注释）。若 `AndroidIDEGradlePlugin` 加载 QuickBuild 类会触碰新 API，按 CoGo 的做法**按类名反射 apply**，避免旧 AGP 工程加载失败。
- **AGP 8.x 老项目兼容**：AGP 8.x 的 `ApplicationExtension` 继承 `CommonExtension.getBuildFeatures()` 的擦除返回类型 `BuildFeatures`，而 AGP 9.2 收窄为 `ApplicationBuildFeatures`；插件直接调用 `extension.buildFeatures.compose` 在 AGP 8.13 工程上会抛 `NoSuchMethodError`（PJA110 老项目实测，表现为 `Failed to notify project evaluation listener.`）。`QuickBuildPlugin.composeFeatureEnabled` 改为反射走 `CommonExtension.getBuildFeatures()` + `BuildFeatures.getCompose()`，兼容两代 AGP。
- **插件分发**：ACS 通过 `rv2ide-gradle-plugin` maven 构件（init script 注入）分发；`tooling:plugin` 的 jar 需包含新包并发布到同坐标（本地测试可用 `buildMavenLocal` 或 `tooling:plugin` 的测试夹具，参照 `gradle-plugin/build.gradle.kts` 的 TestKit staging）。

### 4.4 daemon 启动、JDK、内存与进程管理

- **进程形态**：与 CoGo 相同——`ProcessBuilder(javaBinary, "-jar", daemonJar)`，cwd = daemonJar 父目录，**清空环境**后注入 `daemonEnvironment()`（`DaemonProcessClient.kt:160-178`）；stdout 协议、stderr 日志；单飞 `requestMutex`；每阶段 300s 超时；`shutdown` 礼貌→关闭 stdin→2s→`destroyForcibly`；死亡监听 → `DaemonDied` → `Degraded`/respawn。
- **JDK 解析（ACS 新增 `DaemonJdkResolver`）**：
  1. 若 `BuildPreferences.javaHome` 对应 JDK ≥ 21 → 用它（与 Gradle 工具链一致，便于复用）。
  2. 否则扫描 `$PREFIX/lib/jvm/java-21-openjdk`、`java-25-openjdk`（ACS 安装位，`Environment.java:98-106`）与 `JdkUtils.findJavaInstallations()` 中 ≥21 的版本。
  3. 都没有 → 不启动 daemon；会话直接提示「安装 JDK 21」或回退 FullGradleBuild（never-stale）。
  - 备选：把 daemon 编译目标降到 Java 17（CoGo 的 `JVM_TARGET` 已用 17 作为编译字节码级别，`IncrementalCompiler.kt:791`，但 daemon 自身以 21 构建，`daemon/build.gradle.kts:12,17`）；Kotlin 2.3.21 BTA 在 JDK 17 上能否运行 `[未验证]`，若验证通过可大幅降低门槛（ACS 默认 17）。**阶段 1 前必须做一个 spike 验证**。
- **内存**：
  - CoGo daemon 无 JVM 参数（`java -jar`），实测 537MB RSS（`quickbuild/README.md:231`）。ACS 应在 `DaemonProcessClient` 启动命令加 `-Xmx` 上限（按设备 RAM 档，如 512m–1g），并在 `onTrimMemory` 时 `shutdown`（`QuickBuildDaemonController.onTrimMemory`，CoGo 有延迟 teardown）。
  - ACS 的 Gradle 侧已有策略（Metaspace/堆按设备档）；Quick Build 与 Gradle 共享内存：**proxy app 构建/重建前先 shutdown daemon**（`ProxyAppBuildRunner` 的既有语义），并在 `GradleBuildService` 的 build 参数/策略中考虑两 daemon 并存（对应 CoGo README 的 Metaspace 384MB + idle timeout，`quickbuild/README.md:235`；ACS 的 `BuildPreferences`/构建策略需评估，`[设计]` 阶段 2 处理）。
- **进程/生命周期**：会话状态存活在服务级 `QuickBuildSessionManager`（不是 ViewModel；ACS 可放在 `QuickBuildGraph` 单例 + `EditorHandlerActivity` 生命周期之外，对应 CoGo `quickbuild/README.md:237-239`）；`QuickBuildSession` 单线程 dispatcher（ACS 新建 `Executors.newSingleThreadExecutor`）；effect 用 `launch` 不内联。

### 4.5 工具链：Kotlin、aapt2、d8、android.jar、Compose

| 工具 | ACS 来源 | 说明 |
|---|---|---|
| `aapt2` | `Aapt2Selector.effective()`（`Aapt2Selector.kt:84`） | 需验证所选 aapt2 支持 `compile`/`link --stable-ids`/`-R`/`--auto-add-overlay` 等 `Aapt2Link` 用到的参数；34.0.4 与 37.0.0 都要测 `[未验证]` |
| `d8Jar` | `$ANDROID_HOME/build-tools/<ver>/lib/d8.jar`（`Environment.BUILD_TOOLS_DIR` 需新增；按项目 build-tools 版本选择），回退 staged `d8.jar` | `DexTool` 反射加载，需确认 `com.android.tools.r8.D8` 存在且 API 匹配（CoGo 用 build-tools 自带 r8/d8，AGP 9.2 的 build-tools 36+ 应满足） |
| `androidJar` | `$ANDROID_HOME/platforms/<compileSdk>/android.jar`（如 `android-37.2`，注意 minor 目录名，`BuildConfig.kt:49-61`），**不要**用 `Environment.ANDROID_JAR`（LSP 用固定 assets jar） | 从 `setup.json`/variant 模型拿 compileSdk；`android.jar` 必须与项目编译一致，否则 API 解析错误 |
| Kotlin 编译器（BTA） | **方案 A（推荐，阶段 1）**：随 daemon zip 打 `kotlin-build-tools-api/impl`、`kotlin-compiler-embeddable`、`kotlin-stdlib`、`kotlin-daemon-embeddable`、`kotlin-script-runtime`、`kotlin-reflect`、`kotlinx-coroutines-core-jvm`、`gson`、`asm`（即 CoGo ADFA-4931 之前的形态），版本固定为与 ACS 模板 Kotlin 2.3.21 一致（`GRADLE_DISTRIBUTION_KOTLIN_VERSION` 可沿用该值）。**方案 B（后续）**：把 Kotlin 编译器包作为 ACS 按需组件（走 `MirrorSources`/Gitee/GitHub 三源同步，参考 JDK/Node 组件），避免 APK 增大约 50–60MB。**不要**从 `GRADLE_USER_HOME/wrapper/dists` 链接（ACS 没有随包发行版，且项目 Gradle/Kotlin 版本各异）。 | 版本漂移风险：用户项目可能用其他 Kotlin 版本；`setup.json` 可加 `kotlinVersion`，daemon 版本不匹配时回退 FullGradleBuild（`[设计]`）；Compose 编译器插件必须与 daemon Kotlin 匹配（CoGo 用 `GRADLE_DISTRIBUTION_KOTLIN_VERSION`，`daemon/build.gradle.kts:138`），不能取项目自己的 Compose 版本 |
| Compose | `setup.json.composeEnabled` → `DaemonConfig.compilerPlugins = listOf(composeCompilerPlugin)`（`QuickBuildDaemonController.configFor`，`QuickBuildDaemonController.kt:300-320`） | 随 daemon 打包 `compose-compiler-plugin.jar` |
| 终端/工具链一致性 | daemon 与 Gradle 工具链共用 `Environment.JAVA`/`ANDROID_HOME`/`Aapt2Selector`；用户在终端里跑 `gradlew` 写的文件也被 watcher 捕获 | 无需额外适配；但 JDK 选择必须与 Gradle 工具链一致（否则同一工程两种编译结果） |

### 4.6 分类器与路由

- **原样移植** `ChangeClassifier`/`BuildRoute`/`InvalidationReason`/`TestSourceFilter`/`WatchFilter`/`ChangeCoalescing`/`WatcherBatchReconciler`/`ChangedFiles`/`AnnotationImpact`（domain 无 Android 依赖，`[设计]` 直接复制并改包名）。
- ACS 特定参数：
  - `fastPathRoots = listOf(appModuleDir/src)`（来自 `QuickBuildProjectLayout.liveReloadScope`，`QuickBuildProjectLayout.kt:131`）。
  - `assetsLiveReloadable = Build.VERSION.SDK_INT >= 30`（`Build.VERSION_CODES.R`），与 CoGo 相同（`QuickBuildModule.kt:224`）。
  - `annotationImpact` 由 setup.json 的 `annotationProcessors` 构造；ACS 模板默认无处理器 → `Inactive`。
- **布局适配**：ACS 单模块模板的 app 模块在根目录（非 `app/` 子目录）——`QuickBuildProjectLayout` 默认 `appModuleDir = File(projectRoot, "app")`（`QuickBuildProjectLayout.kt:35`）需要从 ACS 项目模型 `AndroidModule`（`AndroidModule.kt:90,492`）推导 app 模块目录、variant 源集（`src/main`、`sourceRoots`）、`res`、`assets`、`AndroidManifest.xml`，而不是写死 `app/`。`allSources` 应包含 `setup.json.sourceRoots`（生成源）。**注意**：QuickDevelop 的 `:ticode` 库模块不在 `fastPathRoots`，其编辑走 FullGradleBuild。
- **仅 `src/main`**：与 CoGo 一致；`src/debug` 等 → FullGradleBuild。

### 4.7 会话控制与编排

- 原样移植 `SessionReducer`（总函数）、`QuickBuildSessionState`/`SessionEvent`/`SessionEffect`、`LiveReloadOrchestrator`、`LiveReloadExecutorImpl`、`LiveSessionFactory`/`LiveSession`/`SwitchableExecutor`、`OrchestratorEventRouter`、`QuickBuildDaemonController`。
- ACS 装配（无 Koin）：新增 `QuickBuildGraph`（进程单例）持有：`ProxyAppConnections`（进程单例，必须）、`EnvironmentQuickBuildPaths`、`DaemonProcessClient`、`DeployChannel`、`QuickBuildInstallSession`、`QuickBuildClobberCheck`、`GradleQuickBuildProvisioner`、`QuickBuildSessionManager`（单线程 dispatcher）、`QuickBuildOutputNarrator`、`QuickBuildMetricsSink`（组合：ACS 日志/Build Output；可选 debug bench 文件）。`QuickBuildGraph.warmUp()` 在 `ProjectHandlerActivity`/`EditorHandlerActivity` 的 IO 线程首次调用（对应 `QuickBuildGraphWarmUp`，`QuickBuildGraphWarmUp.kt:27,45`）。
- 预构建：`QuickBuildPrebuildStagger`（`QuickBuildPrebuildStagger.kt:40`）推迟项目打开后的 eager prebuild；`prebuildProxyApp()` 只构建不安装、不启 daemon。
- 资源保存的 `generateSources` 延后：新增 `GenerateSourcesDeferral` 等价物，挂在会话 state flow 上，包 `ProjectManagerImpl.generateSources()`（`ProjectManagerImpl.kt:281`），并在 `DocumentSaveEvent`（:407）路径通知；资源保存只对 XML/res 生效（CoGo 的 `resourceXmlSaved` 语义，`docs/resource-updates.md`）。
- 会话持久化：`FileGenerationStore` 在 `<project>/.androidide/quickbuild/generation`（ACS 可沿用 `.androidide` 或 `Environment.getProjectCacheDir`——`Environment.java` 有 `.acside` 缓存目录；`[设计]` 建议用 `.androidide/quickbuild/generation` 保持与 CoGo 文档一致，或统一为 `.acside/quickbuild/generation`；**必须**在 scratch 之外，跨会话存活）。scratch 在 `context.noBackupFilesDir/quickbuild-scratch`。

### 4.8 部署通道与 runtime AAR

- 原样移植 `QuickBuildHostService`（exported，action 用 `dev.acs.ide.QUICK_BUILD_ACTION`，uid 校验 `enforceCaller`，`linkToDeath`，`ProxyAppPriorityHold` 绑 `QuickBuildKeepAliveService`）、`ProxyAppConnections`（进程级 `INSTANCE`）、`DeployChannel`（UNDISPATCHED 先订阅再 oneway、只读 fd、15s 超时）、`PayloadDeployer`（`deployRecovering`、restart 路径、`RetainedPayloadStore`）、`BuildStatusJson`。
- runtime 全部 Java 类照搬，改包名与常量（`SERVICE_ACTION`、`IDE_PACKAGE`、`appComponentFactory`、`QUICK_BUILD_APP_COMPONENT_FACTORY`、`queries` package = `dev.acs.ide`）。`QuickBuildKeepAliveService` 必须在插件 `UNPROXIABLE_BY_NAME` 中。
- **运行中更新机制**（CoGo 源码事实，ACS 继承）：`PayloadStore` 用 `InMemoryDexClassLoader(apkLoader)` 加载整份 payload dex；`ResourceStore` API 30+ `ResourcesLoader` / API 28/29 `LegacyResourceSwap`；资产 API 30+ `DirectoryAssetsProvider`；主线程 `ActivityTracker` 重建 top Activity；`QuickBuildRuntime` 持久化（temp→rename，`meta.json` 最后）、`quarantine.json`/`good.json`、严格 generation 接受、失败回滚 + `reportCrash`、`BootProbation`/`FirstFrameGate`、`RestartHandoff` 重启、`StatusOverlay` 横幅。
- **API 29 风险**：CoGo 的 `LegacyResourceSwap` 成功路径从未真机验证（`quickbuild/README.md:325`）。ACS 测试机黑鲨是 Android 10/API 29：阶段 2 必须安排专门的设备验证；若不通过，在 API 29 上把资源编辑直接分类为 FullGradleBuild（`assetsLiveReloadable=false` 同理），保持 never-stale。
- `runtime` 构建：`minSdk = 26`（ACS 的 minSdk）但代码对 API<28 的 `ResourceSwapStrategy.UNSUPPORTED` 已有分支；`compileOptions` Java 8；`aidl=true`；无 androidx/kotlin-stdlib 依赖（必须保持，`runtime/build.gradle.kts:25`）。

### 4.9 安装、启动、真实 applicationId 槽位与签名

- **共享槽位**：proxy app 用项目真实 `applicationId` 安装，与 Standard Run 共享一个安装槽位。ACS 的 `QuickRunWithCancellationAction` 安装/启动真实 App，必须加双向确认：
  - Quick Build tap 前：`QuickBuildClobberCheck.quickBuildNeedsConfirm(applicationId)`（读已安装包 `appComponentFactory`，非 proxy app 则确认）；
  - Standard Run 前：`standardRunNeedsConfirm(applicationId)`（若已装 proxy app 则确认，确认后结束 Quick Build 会话）；
  - 签名不同（已装包证书 ≠ 候选 APK 证书）→ 拒绝（`RealIdInstall.signatureRefusal`），与 CoGo 一致；ACS 可复用 `ApkSignature`/签名信息读取。
- **安装适配器**（ACS 新增）：
  - 复用 `ApkInstaller` 的 `PackageInstaller` session 逻辑（`ApkInstaller.kt:53`），但需要：a) 传入专用 `IntentSender`（新 `QuickBuildInstallReceiver` 或 `BroadcastReceiver` 动态注册）把 verdict 投递给等待中的协程（`CompletableDeferred`）；b) `suppressPostInstallLaunch`（CoGo 的 `ApkInstaller.installApkSession` 参数，ACS 的 `installApk` 无此参数，需加或包一层）；c) 处理 `STATUS_PENDING_USER_ACTION`（前台才弹确认，用 `ProcessLifecycleOwner` ≥ STARTED 或 activity resumed 探测；后台时 fail-fast 停靠等待重试，对应 CoGo 的 `INSTALL_NOT_CONFIRMED`/`awaitingRetry`）；d) 超时与 `sweepStaleSessions`（复用 `ApkInstaller.abandonMySessions` 类逻辑，若有）；e) MIUI fallback（`ApkInstaller.isMiui()` 走 intent，无 verdict → 视为 `ConfirmationNotGiven`/`Failed` 明确处理）；f) 已安装 APK sha256 相同则跳过安装（CoGo `ProxyAppInstaller.ensureInstalled`，:270-280）。
  - 安装完成后的 uid：`PackageManager` 读 `applicationInfo.uid`，交给 `connections.beginSession(packageName, uid)`。
- **启动/重启**：`AndroidProxyAppLauncher`（`ACTION_MAIN`+`CATEGORY_LAUNCHER`，恢复任务；显式组件仅兜底）原样移植；`IntentUtils.launchApp`（`IntentUtils.kt:95`）可用于普通启动，但 restart 路径需 launcher intent 语义。
- **proxy app 进程内的启动**：`QuickBuildRuntime` 的 `QuickBuildClient` 绑定 `dev.acs.ide` 的 `QuickBuildHostService`；`<queries><package android:name="dev.acs.ide"/></queries>` 必须在 runtime manifest（会合并进 proxy app）。

### 4.10 与 ACS 构建服务/安装流程/终端工具链的集成

1. **Gradle 构建**：`GradleQuickBuildProvisioner` 调用 `Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)` → `executeTasks(listOf(assembleTask), arguments)`（`BuildService.kt:88`）；`arguments` 含 `-Pacs.quickbuild.enabled=true`、`-Pacs.quickbuild.runtimeAar=<staged>`、`-Pacs.quickbuild.baselineGeneration=<n>`（PROVISION/REBASELINE 才 stamp；PREBUILD 不 stamp），以及 `--project-cache-dir`（避免与普通构建缓存互相顶掉，参照 `SlimBuildRequest.kt:76-83`）与 `--no-configuration-cache`（若必要）。`SlotBusy` 检测：`buildService.isBuildInProgress`（`BuildService.kt:51`），作为独立结果而非构建失败；取消 Quick Build 不得取消用户可见构建（对应 CoGo 的 `isUserVisibleBuildInProgress`，ACS 需新增该判断或保守地仅取消自己发起的 build——ACS 的 `BuildService` 目前没有「按次取消」语义，`cancelCurrentBuild` 是全局的，需在 `GradleBuildService` 增加 owner/内部构建标记，`[设计]`）。
2. **init script 注入**：无需修改现有四份 init script；`QuickBuildPlugin` 由 `AndroidIDEGradlePlugin` 按 `-Pacs.quickbuild.enabled=true` apply。若希望完全隔离（不改 `AndroidIDEGradlePlugin`），可加一份 `assets/acs-quickbuild/acs-quickbuild.init.gradle` 并在 `ToolingConnection` 的 initScripts 列表增加路径，仅对 Quick Build 构建设置（`setQuickBuildInitScriptPath`），参照 `setSlim...`/`setCompat...` 模式（`ToolingConnection.kt:335-350`）。推荐前者（与 CoGo 结构一致，改动更小）。
3. **安装**：见 §4.9；`BaseEditorActivity.onInstallationResult`（`BaseEditorActivity.kt:746`）的全局 Snackbar/自动启动行为会与 Quick Build 的「安装后由会话启动 proxy app」冲突——Quick Build 安装使用独立 `IntentSender`/receiver，不走 `InstallationResultHandler.createEditorActivitySender`，避免双启动。
4. **终端工具链**：用户/终端在工程目录写文件也会被 `AndroidProjectWatcher` 捕获（与 CoGo 相同）；daemon 的 JDK/aapt2/d8/android.jar 来自同一 `Environment`/`Aapt2Selector`；无需改 termux。
5. **多项目/后台**：`BackgroundBuildManager`/`BuildConnectionRegistry` 的构建 permit（`BuildConnectionRegistry.kt:79`）可用来判断 Gradle 槽位是否被后台项目占用，避免 Quick Build 与后台构建互撞（`[设计]` 阶段 3）。
6. **编辑器保存**：`QuickBuildAction` 的 tap 需要先 flush 编辑器脏缓冲（对应 CoGo `sampleDirtyThenSaveAll`，`QuickBuildAction.kt:252`；ACS 有 `activity.saveAllResult()`/`areFilesModified`，可复用）。
7. **实验门控**：见 §4.13。

### 4.11 UI 与入口

- **入口位置**：ACS 工具栏已有 `QuickRunWithCancellationAction`（标准 Run，`EditorActivityActions.kt:78`）。Quick Build 应为**独立闪电按钮**（对应 CoGo `QuickBuildAction`），注册在 `EditorActivityActions.register`（在 QuickRun 之后或附近），默认隐藏/禁用直到实验开关打开。图标/标签/描述/行为由 `QuickBuildTone`（READY/BUILDING/SLOW/RECONNECTING/ERROR）派生，形状+颜色双编码（无障碍）。长按下拉（Restart session / 说明）需在 `EditorHandlerActivity.prepareOptionsMenu` 接线（ACS 的菜单构建点）。
- **tap 行为**（移植 `QuickBuildAction.launchTap`）：单飞 tap 锁；先 `areFilesModified()` 采样再 `saveAllResult()`（顺序是契约）；`QuickBuildClobberCheck` 确认；`trackFeatureUsed`（ACS 有 analytics？可接 `IAnalyticsManager` 或跳过）；`sessionManager.onQuickBuildTapped(wroteSomething)`；在 BUILDING tone 下点击 = 停止（`onCancelRequested`）。
- **状态呈现**：`QuickBuildStatusBar`/`QuickBuildOutputNarrator` 等价物——ACS 有 Build Output 面板与状态栏；可先实现最小状态（按钮 tone + toast/flash + Build Output 行），再补状态栏与叙述（对应 `QuickBuildStatusBar.kt:54,71`、`QuickBuildOutputNarrator.kt:24,123`）。错误诊断带 file:line（`BuildDiagnostic`）应显示在 Build Output（ACS 有 `BuildOutputBuffer`/`buildOutput`，`BuildService.kt:101`）。
- **通知**：proxy app 构建/安装是长任务（首次 ~分钟级）；可复用 ACS 的 `BuildNotificationSink`/前台服务通知或 `QuickBuildFlashes` 风格。
- **插件 API**（可选，阶段 3）：ACS 有插件体系（`tooling`/`plugins`）；`QuickBuildProvider` 等价物可在阶段 3 再加。

### 4.12 存储与迁移

- `noBackupFilesDir/quickbuild-scratch/<projectKey>/{work,out}`（app 私有、非 FUSE，100MB 可用空间下限）；teardown 删除，启动时 `sweep` 清理遗留。
- `<project>/.androidide/quickbuild/generation`（或 `.acside/quickbuild/generation`）：单调计数器，跨会话存活；**不可**随 scratch 删除；proxy app 的 `assets/quickbuild/baseline-generation.txt` 与之对应（rebaseline stamp）。
- 已安装 proxy app 的持久化 payload 在 proxy app 自己的私有目录（`files/quickbuild/payload/`，runtime 管理；`PayloadPersistence` 的 layout 2、`meta.json`/`quarantine.json`/`good.json`）；CoGo 侧不清理，由 runtime 按 baseline fingerprint 自行丢弃（`docs/pipeline.md:840`）。
- 迁移：ACS 是首次引入，无旧数据；若后续改 `setup.json` 形状，bump `schema` 并在 `ProxyAppInfo` 兼容旧字段；AIDL 只追加方法。

### 4.13 Feature flag 与实验门控

- **默认关闭**。ACS 没有 `Experiments` 机制，建议两级：
  1. 用户/开发者偏好项 `DevOpsPreferences` 新键（如 `ide.prefs.developerOptions.quickBuild`，参照 `DevOpsPreferences.kt` 现有 `logsenderEnabled` 模式），默认 `false`；设置页开关（开发者选项）。
  2. 可选：debug 构建支持文件 flag（类似 CoGo 的 `Download/CodeOnTheGo.exp`），便于自动化/bench；release 不读文件。
- 门控点（对应 CoGo）：按钮可见性/启用（`ProjectHandlerActivity`/`EditorActivityActions`/`QuickBuildAction.prepare`）；会话图不初始化（`QuickBuildGraph.warmUp` 检查开关）；prebuild 不触发；插件 API（若有）返回 unavailable。**不要**在核心逻辑内散落开关；一个 `QuickBuildGate.isEnabled()` 集中读取并在入口判断（参照 `QuickBuildGraphWarmUp.kt:70` 的 `isEnabled`）。
- 关闭时不得影响现有 Run/构建/安装路径（验收项，见 §6）。

### 4.14 安全与权限

- **trust boundary**：`QuickBuildHostService` exported；每次入站调用 `Binder.getCallingUid()` == 会话开始时从 `PackageManager` 读到的 proxy app uid（`QuickBuildHostService.kt:154-168`）；无会话一律拒绝。proxy app 侧不暴露接收端点，只向外 bind 并交出 kernel 产生的 Binder 回调（`quickbuild/README.md:149`）。
- **payload 传输**：只读 `ParcelFileDescriptor`（dex/资源 apk/资产 zip）经 binder 传递，文件留在 CoGo 私有 scratch；无 socket/端口/共享存储（`quickbuild/README.md:150`）。
- **已知缺口（CoGo 也标注）**：runtime 按**包名**信任 CoGo，未校验签名证书；proxy app 在 CoGo 卸载后可能绑到同名新应用。`[设计]` ACS 阶段 3 可在 `QuickBuildClient` 绑定后校验 `PackageManager.getPackageInfo(IDE_PACKAGE, GET_SIGNING_CERTIFICATES)` 的签名与构建时注入的期望签名一致（proxy app 构建时由插件把 CoGo 证书哈希写入资源或 BuildConfig 常量），或接受该窄风险并在文档记录。
- **真实 applicationId 槽位**：安装前签名校验（拒绝异源签名）；占用确认（双向）；`QuickBuildClobberCheck` 读失败 fail-closed。
- **runtime 隔离**：runtime 无 androidx、无 kotlin-stdlib，避免把依赖带进用户 APK（`quickbuild/README.md:307`）。
- **文件路径**：`AssetPackager` 归一化防 zip 路径逃逸（`AssetPackager.kt:27-40`）；`QuickBuildArtifactStager.extractDaemonZip` 防 zip-slip（`QuickBuildArtifactStager.kt:110-139`）；`readLinkedJarNames` 只接受裸文件名（:206-227）。移植时保留这些防护。
- **安装权限**：`PackageInstaller` 需要 `REQUEST_INSTALL_PACKAGES`（ACS 已有，因为已有 Run 安装流程）。

### 4.15 兼容/迁移策略

- **版本偏移**：daemon `protocolVersion` 是硬门（`configure` 不匹配即中止会话）；新增响应键不 bump；AIDL 末尾追加；`setup.json` 用 `schema` 门控（<2 → rebuild）；deploy metadata/build status 新字段必须字符串。
- **多 AGP/Gradle/Kotlin 项目**：`QuickBuildPlugin` 只在 `-Pacs.quickbuild.enabled=true` 时由 init script 反射 apply；若项目 AGP 不支持（如旧 AGP 缺 `ScopedArtifacts`），构建失败应在 `GradleQuickBuildProvisioner` 映射为友好消息并回退/放弃（不破坏普通 Run）。Kotlin 版本不匹配（项目 Kotlin ≠ daemon Kotlin）→ 分类器/入口可检测（`setup.json.kotlinVersion`）并回退 FullGradleBuild。
- **不修改用户工程**：插件由 init script/属性注入，不改用户 `build.gradle`（与 ACS 现有 acs-compat/acs-signing/acs-slim 同一原则）。
- **默认关闭与回退**：flag 关闭、JDK 不满足、API 29 资源路径未验证、多进程 manifest、无 launchable activity、插件工程、release 变体——全部明确拒绝并回退 Standard Run，不半启用。

---

## 5. 分阶段实施计划

> 每个阶段都必须形成**可运行闭环**（能在黑鲨/真机走通并看到结果或明确回退），并满足「禁止半成品」清单。阶段依赖：0 → 1 → 2 → 3 → 4（2 与 3 的部分工作可并行，但 3 依赖 2 的会话/持久化/安装健壮性）。

### 阶段 0 — 骨架闭环（proxy app 可构建、安装、启动并回连）

**范围**
- 新建 4 个模块骨架：`quickbuild/protocol`（完整 `DaemonProtocol`）、`quickbuild/core`（空壳 domain/data/service + `QuickBuildSessionState`/`SessionReducer` 最小子集）、`quickbuild/daemon`（`DaemonMain` + `ping`/`configure`/`shutdown` + 打包）、`quickbuild/runtime`（AIDL + `QuickBuildAppComponentFactory` + `QuickBuildRuntime.install` + `QuickBuildClient` bind/connect + `QuickBuildKeepAliveService`）。
- `tooling:plugin` 新包：`QuickBuildPlugin` 最小集（runtime AAR 注入、manifest 写 `appComponentFactory`、`QuickBuildProxyAppReportTask` 写 setup.json、`QuickBuildBaselineGenerationTask`、最小 `QuickBuildPayloadDexTask` 产 `gen-0.dex`；不代理组件）。
- `:app`：`QuickBuildGraph`/`EnvironmentQuickBuildPaths`/`QuickBuildArtifactStager`（runtime AAR + daemon zip 进 assets）/`GradleQuickBuildProvisioner`（`BuildService.executeTasks(tasks, args)`）/ACS 安装适配器（可 await verdict）/`AndroidProxyAppLauncher`/`QuickBuildHostService`（exported + uid 校验）/最小 `QuickBuildAction`（闪电按钮，受 flag 门控）/`QuickBuildClobberCheck`+签名拒绝。
- 实验开关（`DevOpsPreferences` 默认关）。

**完成态（验收）**
- 打开测试工程（单 `:app`，Kotlin/Java 模板），tap 闪电按钮：Gradle 构建出 proxy app APK 并写 setup.json → 安装（或 sha256 相同跳过）→ 启动 proxy app → `QuickBuildHostService` 收到 `connect(target, pkg, runningGeneration)`（日志可证）→ 会话 `Ready`。
- 关闭 flag 后按钮不出现，Run/构建/安装行为不变。
- 无 daemon 编译、无 payload 投递（此阶段不做 live reload），但 `ping`/`configure` 能走通（daemon 进程可启动/关闭）。

**禁止半成品检查清单**
- [ ] proxy app 未安装成功/未回连时，UI 必须显示明确失败与重试路径，不能假装 Ready。
- [ ] 不得修改用户工程文件（所有注入走 per-build `-P` / init script）。
- [ ] 不得在 flag 关闭时初始化任何 Quick Build 图/服务/资产解压。
- [ ] 安装确认未给出（后台/拒绝/超时）必须停在明确状态并可重试，不能吞掉或误报成功。
- [ ] 已安装包签名不同必须拒绝，不得覆盖。
- [ ] daemon 进程必须可 `shutdown` 且异常退出不会留下孤儿进程。

### 阶段 1 — 端到端 live reload 闭环（CodeOnly）

**范围**
- `AndroidProjectWatcher`（FileObserver + 2s poll）→ `WatchFilter` → `ChangeCoalescing` → `WatcherBatchReconciler` → `ChangedFiles`。
- `ChangeClassifier`（最小：Gradle 配置/Manifest/非 app 模块/非 main 源集/未知形态 → `FullGradleBuild`；`.kt`/`.java` → `CodeOnly`；空 → `NoOp`）；`InvalidationReason` 子集。
- daemon：`IncrementalCompiler`（BTA 增量 + classpath 指纹）、`JavaCompileStep`、`JavaSourceAbi`、`FinalStripper`、`DexTool`（反射 d8）、`ProtocolCodec`/`RequestRouter`、`DaemonService.compile/dex`、`daemonJar` 打包（含 Kotlin BTA 依赖方案 A）。
- `DaemonProcessClient`（spawn/单飞/超时/死亡监听/协议版本门控）；`QuickBuildDaemonController`（start/shutdown/epoch/respawn）。
- `LiveReloadOrchestrator`（单飞、pending union、buildId、FullGradleBuild 上抛、失败不部署）；`LiveReloadExecutorImpl`（`CodeOnly`：compile+dex → `PayloadDeployer`）；`GenerationTracker`/`FileGenerationStore`；`QuickBuildScratch`（noBackupFilesDir）。
- deploy：`DeployChannel`（fd + 先订阅 + 15s 超时）、`PayloadDeployer`（hot-swap，暂不做 restart）、`ProxyAppConnections`。
- runtime：`PayloadStore`（`InMemoryDexClassLoader` + gen-0 baseline + 持久化 `PayloadPersistence`）、`QuickBuildAppComponentFactory`（Activity/Application/Service/Provider/Receiver 按当前 loader 实例化）、`ActivityTracker` recreate、`reportReloaded`、`failReload` 回滚 + `reportCrash`、`Generations` 严格更新。
- `QuickBuildSessionManager` 最小状态机：`Idle/Provisioning/Ready/Building/Deployed/Invalidated` + 编译错误保持旧 generation + `FullGradleBuild` 回退触发 proxy app rebuild（daemon 先关）→ 重新安装/configure。
- 错误诊断进 Build Output（带 file:line）。

**完成态（验收）**
- 在测试工程（单 Activity、Kotlin 或 Java，无 service/provider/自定义 Application）上：tap 闪电按钮完成 provisioning 后，修改一行 Kotlin/Java 方法体并保存（编辑器保存、`adb shell` 写文件、`git` 写文件均算）→ 运行中的 proxy app 在数秒内显示新行为，**无 Gradle 构建、无重装**；日志 `QB-` 可追（`QB-SessionManager`、`QB-ReloadExecutor`、`QB-Runtime`）。
- 修改 `AndroidManifest.xml`、`build.gradle.kts`、库模块文件、`src/debug` 文件、或发生编译错误：分别触发 FullGradleBuild 回退（重建+重装+重连）或保持旧 generation 并显示错误，**不会运行陈旧代码**。
- daemon 被杀后：`Degraded` → respawn → 下一次保存恢复正常（且不会部署陈旧结果）。
- 首次 tap→Ready 时间、暖保存→可见时间有日志/指标记录；暖保存相对同机 Gradle 增量构建有可量化加速（目标 ≥2x，参见 §6）。

**禁止半成品检查清单**
- [ ] 不能只有 daemon 编译没有 deploy（必须走完 watcher→classifier→compile→dex→AIDL→recreate 全链路）。
- [ ] 不能只有热路径没有 FullGradleBuild 回退（分类器拒绝的编辑必须真的重建 proxy app 并重装）。
- [ ] 不能跳过严格 generation 接受（旧 payload 不得覆盖新 payload）。
- [ ] 编译错误不得分配 generation、不得部署、不得让 App 停在无提示的旧代码（必须有 build_failed 状态或 CoGo 侧错误展示）。
- [ ] 失败批次必须回到 pending 或明确丢弃，不得静默丢失保存。
- [ ] 不得在会话线程上做阻塞 I/O（watcher 轮询/文件 I/O 必须在 IO dispatcher）。
- [ ] 不得用 `Dispatchers.IO` 替换会话单线程 dispatcher。
- [ ] daemon 子进程必须在 `FullGradleBuild` 前关闭、在 teardown 时关闭；不得留孤儿 JVM。
- [ ] 不得把 `classesChanged` 缺席当空列表；缺失输出路径键必须判失败。

### 阶段 2 — 资源/资产热更 + 存储/代际/会话恢复/安装健壮性

**范围**
- `Aapt2Link`（`relink` op、`--stable-ids`、`libraryResources` `.flat`、watchdog、诊断）；`LiveReloadExecutorImpl` 的 `ResourcesOnly`/`CodeAndResources`/`AssetsOnly`/`NoOp(forced)`；`AssetPackager` + 资产 zip；`RelinkInputs`/`RelinkOutput`。
- runtime：`ResourceStore`（API 30+ `ResourcesLoader`；API 28/29 `LegacyResourceSwap`）、`AssetExtractor`/`DirectoryAssetsProvider`（API 30+）、`StatusOverlay`/`BuildStatus`/`BuildStatusJson`、`RestartHandoff` 之前先不做 restart（服务/提供者/Application 仍走 FullGradleBuild 或简单拒绝）。
- `DeployPolicy` 的最小版本：setup.json 无 components（schema 1 或空）→ 遇到 restart-sensitive 组件回退 FullGradleBuild；先只支持 activity-only App。
- 会话健壮性：`Invalidated`（含 `awaitingRetry`、`installAutoRetries`）、`Degraded`（respawn + 背景暖编译）、`QuickBuildDaemonController.onTrimMemory`、`QuickBuildScratch` 空间检查/sweep、`ProxyAppInstaller` 的 sha256 跳过/确认超时/重试、`RealIdInstall` 双向占用、`QuickBuildClobberCheck`、`GenerateSourcesDeferral`。
- `setup.json` 扩展字段（`stableIdsPath`、`libraryResourcePaths`、`sourceRoots`、`minApi`、`composeEnabled`、`annotationProcessors`）；`QuickBuildProjectLayout` 的 `extraSourceRoots`/`stableIdsFile`/`libraryResourceFlats`；`QuickBuildDaemonController.configFor` 的 `compilerPlugins`/`minApi`。
- `AssetPackager`/资产删除策略（删除资产在下次重建前仍可读的文档化限制）；API<30 的 `assetsLiveReloadable=false` 分类。
- `QuickBuildProjectSupport`（无 Activity/插件工程/release 变体拒绝）。

**完成态（验收）**
- 修改 `res/values/strings.xml`、布局、drawable、`assets/` 文件并保存：运行中的 proxy app 热更新（API 30+ 用真机；API 29 黑鲨按 `LegacyResourceSwap` 验证，若不通过则资源编辑回退 Gradle 并记录为已知限制）；删除资产/资源的行为符合文档化限制；资源编辑后编辑器符号仍可用（`generateSources` 延后执行）。
- 一次保存同时改代码+资源：`CodeAndResources` 同时 relink+compile+dex，App 同时得到新代码与新资源。
- 修改 `AndroidManifest.xml` / 加 service/provider / 自定义 `Application`：回退 FullGradleBuild（重建 proxy app 并重装）。
- 杀掉 daemon、触发低内存、断连重连、后台安装确认超时：会话进入明确状态并可恢复/重试；无静默陈旧。
- API 29 与 API 30+ 的行为差异有明确日志/提示，不出现「ack 了但 App 看不到」的假成功。

**禁止半成品检查清单**
- [ ] 资源重链不得省略 `--stable-ids`（或等价 id 钉定），否则资源 id 漂移会导致崩溃。
- [ ] 不得在 `assetsLiveReloadable=false` 的设备上 ack 资产 payload。
- [ ] 不得只处理资源不处理代码（混合保存必须同时）。
- [ ] 不得让 `generateSources` 与 live reload 并发抢 Gradle 槽位/CPU 而不延后。
- [ ] 安装确认未给出不得无限等待或误报；必须可重试/停靠并告知用户。
- [ ] 不得让 scratch 与项目树混放（必须 app 私有存储）；不得把 generation 文件放进 scratch。
- [ ] 不得在 manifest 变化时走热路径（必须 rebuild）。

### 阶段 3 — 完整组件代理与 restart、预构建/暖编译、竞争门控、实验 UI 与指标

**范围**
- 插件完整化：`QuickBuildManifestTransformer`（activity/provider 代理、activity-alias、service/receiver 记录、`android:process` 等失败、`backupAgent` 中和）；`ComponentProxiabilityResolver`（`UNPROXIABLE_BY_NAME` 含 ACS 注入组件与 `QuickBuildKeepAliveService`、`ACC_FINAL`）；`ProxySourceGenerator`（activity `getClassLoader()`）；`ClassOpener`（parity 测试）；`SupertypeResolver`；`QuickBuildPayloadTransformTask` 完整（PROJECT 分流 + R-only jar）；`setup.json schema=2` + `components`。
- runtime：`DeployPolicy` 完整（`Restart` for service/provider/Application）、`QuickBuildRuntime` restart 路径（持久化→ack→`exitForRestart`）、`RestartHandoff`、`BootProbation`/`FirstFrameGate`、`quarantine.json`/`good.json`、`RetainedPayloadStore` 重发、`ProxyAppPriorityHold` + `QuickBuildKeepAliveService`、`StatusOverlay` 全部 kind、`QuickBuildClient` 重连退避、`MiniJson`。
- 会话：`LiveSessionFactory`/`LiveSession` 可换 delegate、`onBaselineReset`/`onProxyAppRebuildStarted/Failed`、`OrchestratorEventRouter`、`QuickBuildPrebuildStagger`、`prebuildProxyApp`、`WarmCompile`（`onWarmCompileRequested` + `WarmCompile` route）、`onStandardRunCompleted` 回写、`SlotBusy` 门控、取消边界（不能取消用户可见构建）、`onTrimMemory`、`restartSession`、`awaitTeardown`。
- `:app` UI：`QuickBuildTone`/`QuickBuildStatus`/`QuickBuildStatusBar`/`QuickBuildOutputNarrator`/`QuickBuildOutputLines`/`QuickBuildMessages`/`QuickBuildFlashes`/`QuickBuildTransitions`；插件 API（可选）；`QuickBuildMetricsSink`（日志/输出；debug bench JSONL 可选）；`QuickBuildHistoryStore`。
- 测试：flag-off 测试、smoke/pipeline 仪器测试（对应 CoGo 的 `QuickBuildFlagOffTest`/`SmokeTest`/`PipelineTest`）、bench 入口（可选）。

**完成态（验收）**
- 带 service/provider/自定义 Application 的 App：代码编辑触发 restart deploy（持久化→退出→CoGo 用 launcher intent 重启→新进程 boot 新 generation→恢复任务）；restart 后 UI 状态与任务栈保持（`RestartHandoff` 语义）；普通 Activity-only App 仍走 recreate。
- 项目打开时后台预构建（stagger 后）不阻塞编辑；tap 立即 provisioning；provision 后背景暖编译让首次保存更快。
- Standard Run 与 Quick Build 互斥与回写：标准构建进行中 tap 被拒（SlotBusy）；Standard Run 完成后 Quick Build 会话刷新/失效；Quick Build 停止 tap 不会取消用户的构建；已装真实 App 与 proxy app 互相确认占用；签名不同拒绝。
- 完整 UI 状态（tone/状态栏/输出/错误位置）与指标日志可验证。
- 对应 CoGo 的 `docs/reliability-gaps.md` 的已修项（`#88`、`#90`、relink stuck、重复 pipeline 失败升级、daemon respawn 失败提示）均有覆盖。

**禁止半成品检查清单**
- [ ] 组件代理不得把 service/receiver 改名（显式 intent 会失效）；activity-alias 必须保留 `exported`/`permission`/`enabled`。
- [ ] `android:process` 等不支持属性必须让构建失败并告知，不得静默降级。
- [ ] restart 必须真正杀进程并由新进程 boot 持久化 generation；不得在活进程上热换 service/provider/Application。
- [ ] 不得按「本次重编译集合」决定 restart（CoGo 已验证会 `ClassCastException`）；必须按 setup.json 声明的组件。
- [ ] 注入组件（logsender 等）必须从 restart 敏感集合豁免，否则每个 App 每次保存都重启。
- [ ] 预构建/暖编译不得阻塞编辑或 tap；暖编译不得部署、不得移动 generation。
- [ ] Standard Run 竞争必须有独立 `SlotBusy` 结果，不能当构建失败；取消边界必须正确。
- [ ] 无 `RestartHandoff` 就不得启用 restart 路径（否则任务丢失）。

### 阶段 4 — 边界、性能与收尾

**范围**
- 分类器边界：`AnnotationImpact`（kapt/KSP/annotationProcessor）、`TestSourceFilter`、多模块 `NON_APP_MODULE_SOURCE_CHANGED`、Compose 编译插件、`OUTDATED_BASELINE`（schema<2）、`RELOAD_PIPELINE_FAILED` 升级、`RELINK_STUCK` 提示、`STALE_COMPONENT_HELPERS` 提示、`PROXY_APP_WONT_STAY_UP`、`BUILD_CANCELLED`。
- 性能：评估 `perf-roadmap.md` 的杠杆（javac file manager 复用、增量 javac、增量 dexing、Kotlin/Java ABI 收窄、aapt2/d8 并行）；scratch 文件系统校验（`scratchFsType` 日志）；`E2eTimeline` 残差统计。
- 文档：`docs/cogo-port` 后续/用户文档/限制清单/调试手册（`QB-` tag 约定、`debugging.md` 等价物）。
- 兼容：Kotlin 版本不匹配检测、AGP 不支持回退、API 28/29 资源路径结论、Gradle 9 注入兼容性（CoGo 的已知未验证项，ACS 自身模板是 Gradle 9.6.1，**必须**在阶段 1 就验证，不能拖到阶段 4）。

**完成态（验收）**
- 对 CoGo `Known limitations` 中与 ACS 相关的每一条给出结论（修复/接受/回退），并写入文档。
- 暖保存性能指标达成或记录未达成原因；无性能回归。
- 全量单测/仪器测试/设备走查清单通过；bench 记录可重复。

**禁止半成品检查清单**
- [ ] 未验证的边界（如 API 28/29、Compose、注解处理器）不得默认启用；必须分类器回退或明确拒绝。
- [ ] 不得把 CoGo 文档里的「未验证」当作「已实现」写进 ACS 文档。
- [ ] 性能优化不得破坏 never-stale（任何优化都要有正确性 guard）。

---

## 6. 测试与验收标准

### 6.1 测试层次

1. **纯 JVM 单测（照搬 CoGo）**：`quickbuild:protocol`（DTO/编解码）、`quickbuild:core` domain（`ChangeClassifier`、`BuildRoute`、`SessionReducer`、`LiveReloadOrchestrator`、`DeployPolicy`、`GenerationTracker`、`RealIdInstall`、`WatchFilter`/`ChangeCoalescing`/`WatcherBatchReconciler`、`AnnotationImpact`）、`quickbuild:daemon`（真实 BTA/kotlinc 编译、javac、`JavaSourceAbi`、`FinalStripper`、`DexTool`（工具链 gating）、`Aapt2Link`（gating）、`ProtocolCodec`/`RequestRouter`）、`quickbuild:runtime`（`Generations`、`PayloadPersistence`、`DeployMetadata`、`BuildStatus`、`LegacyResourceSwap` 文件半、`OverlayState`）、`tooling:plugin`（TestKit 真实 Gradle 构建：`QuickBuildPlugin`、manifest transform、proxy gen、payload dex、setup.json）、`:app`（provisioner/action/stager/install/clobber/launcher 单测）。
2. **ACS 特有单测**：`DaemonJdkResolver`、`QuickBuildInstallSession`（fake PackageManager/broadcast）、`QuickBuildProjectLayout` 对 ACS 模板布局（单模块、QuickDevelop 双模块、跨平台模板）的解析、`QuickBuildGraph` flag 关闭不初始化。
3. **仪器/设备测试**（黑鲨 Android 10/API 29，必要时另一台 Android 16/API 36）：flag 关闭（按钮不出现、Run 正常）；smoke（provision→Ready→connect）；pipeline（保存→reload→generation 递增→recreate）；编译错误不部署；FullGradleBuild 回退；daemon 死亡/恢复；restart deploy（阶段 3）；API 29 资源路径（阶段 2 专项）。
4. **E2E 手测/脚本**：对照 CoGo `docs/manual-qa.md` 的场景表（tap、保存、外部写入、git pull、termux 写、资源保存、manifest 改、库模块改、后台/前台、杀 daemon、低内存、卸载 CoGo 后 proxy app 独立运行等）；自动化可用 ACS 的 `android-ui-test` 技能按文本定位按钮（CLAUDE.md 规定）。
5. **语料/基准**：选取若干开源/自建样本（Kotlin-only、Java-only、Kotlin+Java 混合、带资源、带 assets、带 service/provider、带自定义 Application、Compose 若支持）记录「编辑类型 → route → 结果（reload/rebuild/拒绝）」，作为回归矩阵；正确性 oracle 用「重编译类上界 + 输出等价」而非计时（照搬 CoGo 语料思路）。

### 6.2 性能指标（验收建议）

- **暖编辑（保存→App 可见）**：同机对比 Gradle 增量构建（同编辑），记录 median/p90；目标：≥2x（阶段 1），冲刺 4x（阶段 4）。记录 `E2eTimeline`（queue/compile/dex/relink/deploy/residual）与 `scratchFsType`、`compileOrdinal`。
- **首次 tap→Ready**：单列记录（含 proxy app 构建/安装），不纳入暖编辑指标；记录 prebuild 命中率（project open 后先预构建）。
- **daemon 内存**：记录 RSS（目标不高于 CoGo 的 537MB 档，ACS 可设 `-Xmx` 上限），并验证 `onTrimMemory` 可回收。
- **daemon IPC**：记录 round-trip（CoGo 20–60ms 参考）。
- **回退成本**：FullGradleBuild 路径耗时记录（用于对比，不作为失败）。
- **硬性**：任何指标不得以牺牲 never-stale 为代价（编译失败/未知编辑必须不部署）。

### 6.3 验收清单（按阶段）

- 阶段 0：见 §5 阶段 0 完成态与检查清单；另验证 flag 关闭零副作用（`QuickBuildFlagOffTest` 等价）。
- 阶段 1：见 §5 阶段 1；另验证：编译错误不烧 generation（generation 日志）、build_failed 状态可见、FullGradleBuild 重建后会话重新 Ready、daemon 死亡后恢复。
- 阶段 2：见 §5 阶段 2；另验证：资源保存后编辑器 `R` 符号可用（延后 `generateSources` 生效）、API 29 资源路径结论（通过或回退）、安装确认超时/拒绝/后台三种情况。
- 阶段 3：见 §5 阶段 3；另验证：组件代理的 manifest 产物（`aapt2 dump xmltree` 或解包检查）、activity-alias 属性、service/receiver 真名、`android:process` 构建失败消息、restart 任务恢复。
- 阶段 4：见 §5 阶段 4。

---

## 7. 风险、取舍与未决问题

### 7.1 风险（按影响排序）

1. **JDK 版本门槛（高）**：ACS 默认 JDK 17；daemon 以 Java 21 构建，Kotlin 2.3.21 BTA 在 JDK 17 上能否运行未知 `[未验证]`。若不支持，所有未安装 JDK 21 的设备都无法启动 daemon。缓解：阶段 1 前 spike；`DaemonJdkResolver` 明确选择/提示；或把 daemon 降到 17 并验证 BTA。
2. **Kotlin 编译器来源与版本匹配（高）**：没有随包 Gradle 发行版，必须随包（APK +~50–60MB）或按需下载（ACS 三源同步，需新增组件与清单）；项目 Kotlin 版本 ≠ daemon Kotlin 版本时元数据不兼容。缓解：先随包（debug/阶段 1），后续改按需组件；`setup.json.kotlinVersion` 不匹配回退 FullGradleBuild。
3. **API 29 资源热换未验证（高，针对黑鲨测试机）**：CoGo 的 `LegacyResourceSwap` 成功路径从未真机跑过。缓解：阶段 2 专项真机验证；失败则 API<30 资源编辑直接回退 FullGradleBuild（never-stale）。
4. **AGP 9.2 插件 API 兼容（中高）**：`ScopedArtifacts`/`MergedManifest`/`variantDependencies.runtimeClasspath`/`BuiltArtifacts` 在 AGP 9.2 的实现可能不同；`tooling:plugin` 目前编译依赖较旧 AGP。缓解：阶段 0 先做最小插件并真机构建验证；参考 CoGo 用仓库 AGP 编译、按类名反射 apply。
5. **安装确认链路改造（中高）**：ACS 现有 `ApkInstaller` + EventBus + Activity 绑定与 CoGo 的会话级 install verdict 不同；后台 `PENDING_USER_ACTION`、MIUI fallback、session 清理、超时。缓解：新 `QuickBuildInstallSession` 适配器 + 仪器测试覆盖三种确认路径。
6. **与现有 Run/安装/签名流程的冲突（中）**：真实 applicationId 共享槽位；`BaseEditorActivity.onInstallationResult` 的全局行为；`BuildPreferences.launchAppAfterInstall` 自动启动可能与会话启动重复；Shizuku 路径。缓解：Quick Build 使用独立 sender/receiver；Standard Run 双向确认与签名检查；阶段 3 做竞争门控。
7. **内存（中）**：daemon 常驻 + Gradle 峰值并存（CoGo 537MB + Gradle 384MB metaspace）。ACS 需在 proxy app 构建/重建前 shutdown daemon、按设备 RAM 设 `-Xmx`、`onTrimMemory` teardown。
8. **协议/版本偏移（中）**：daemon jar 与 client 同包但可被旧版本残留；runtime AAR 编进 proxy app，重装 CoGo 不更新运行中的 proxy app。缓解：`protocolVersion` 硬门、AIDL 只追加、重建会话才更新 runtime；stager 的 stamp 重解压。
9. **`LogSender` 等注入组件进入 restart 敏感集合（中）**：会导致每个 App 每次保存都重启。缓解：把 ACS 实际注入组件类名加入豁免，并用测试钉住。
10. **分类器/布局与 ACS 模板差异（中）**：ACS 模板 app 模块在根目录；QuickDevelop 有 `:ticode`；跨平台模板（Flutter/RN）不支持 → 明确拒绝（`QuickBuildProjectSupport` 扩展）。
11. **never-stale 的回归风险（高影响/低概率）**：任何优化或路径遗漏都可能部署陈旧代码。缓解：沿用 CoGo 的全部守卫（单飞/epoch/buildId/严格 generation/pending union/未知即保守），并保留 `docs/concurrency.md` 的机制表作为评审清单。
12. **运行时（runtime）无 androidx 约束**：任何便捷依赖都会进入用户 APK；评审必须守住 `runtime/build.gradle.kts` 无第三方依赖。
13. **安全缺口**：runtime 按包名信任 CoGo（CoGo 已知缺口）；`QuickBuildHostService` exported 依赖 uid 校验。缓解：阶段 3 增加签名校验（可选）。

### 7.2 取舍

- **采用 CoGo 的完整设计**（proxy app + classloader 热换 + 真实 applicationId），不采用 `.quickbuild` 后缀（会破坏 `${applicationId}` 占位符/包绑定集成，CoGo 已放弃，`quickbuild/README.md:227`）。
- **不引入 Koin**：ACS 用 `QuickBuildGraph` 单例 + `Lookup` 注册，保持与 ACS 现有风格一致（可测试性通过构造注入 + 内部工厂 seam 保留，参照 CoGo 的 `ExecutorFactory`/`WatcherFactory` 测试 seam，`QuickBuildSessionManager.kt:83-115`）。
- **不引入 Experiments 文件门控**：用 `DevOpsPreferences` 布尔（默认关）+ 可选 debug 文件 flag；保持与 ACS 偏好体系一致。
- **Kotlin 编译器先随包**：换取阶段 1 可运行，APK 体积代价后续用按需组件优化（需走 ACS 三源同步硬性要求，见 CLAUDE.md）。
- **API 29 资源热换**：先验证再启用；未验证前保守回退。
- **不移植 CoGo 的 `:app` 专用 bench 框架**：先做最小指标日志；bench harness 在阶段 4 视需要再建。

### 7.3 未决问题

1. Kotlin 2.3.21 BTA 在 ACS 默认 JDK 17 上能否运行？（阶段 1 spike）
2. AGP 9.2.0 下 `QuickBuildPlugin` 的 `ScopedArtifacts`/manifest transform/runtimeClasspath API 具体写法与可用性？（阶段 0 验证）
3. ACS 的 aapt2 37.0.0 / 34.0.4 是否支持 `Aapt2Link` 的全部参数（`--stable-ids`、`-R` `.flat`、`--auto-add-overlay`、`--output-text-symbols` 等）？（阶段 2 验证）
4. 黑鲨 Android 10/API 29 的 `LegacyResourceSwap` 是否可行？（阶段 2 专项）
5. `QuickBuildPlugin` 与 ACS `LogSenderPlugin` 的注入组件实际类名（用于 `COGO_INJECTED_COMPONENTS` 豁免）。
6. ACS 现有 `AndroidIDEInitScriptPlugin` 的插件注入在 Gradle 9.6.1 上是否稳定（CoGo 有 Gradle 9 未复验的已知问题；ACS 自身模板就是 Gradle 9.6.1，阶段 1 必测）。
7. `BuildService` 是否需增加「按次取消/按次 owner」以正确实现 Quick Build 停止 tap 不取消用户构建？（ACS `cancelCurrentBuild` 是全局的）
8. 生成源（KSP/kapt 输出）与 `generateSources` 的 `R.jar` 新鲜度（CoGo 有未验证的 open item：新资源 id 被代码引用时，热编译 R.jar 是 provisioning 时的快照，`docs/resource-updates.md` Open items）。
9. 多模块/QuickDevelop `:ticode` 的体验提示（每次编辑提示回退 vs 静默回退）。
10. 是否实现 CoGo 的 `QuickBuildProvider` 插件 API（阶段 3 决定）。
11. 是否实现 runtime 签名校验（阶段 3 决定）。
12. ACS 的 `core/app` 包名 `com.tom.rv2ide` 与安装身份 `dev.acs.ide` 在 runtime/manifest/action 常量中的统一规则（建议全部用安装身份）。

---

## 8. 源码索引

### 8.1 CoGo（`d:\android\projecet_iade\CodeOnTheGo`）

**文档 / ADR**
- `quickbuild/README.md`（总览、术语、目标、编辑类型边界、部署通道、会话/并发、设计决策、测试、限制）
- `quickbuild/protocol/README.md`（三种线格式、版本偏移规则、统计）
- `quickbuild/core/README.md`（domain-free 规则、包结构、两个不变量）
- `quickbuild/daemon/README.md`（never-exit 规则、serve 循环、session、两段编译、dex/relink、Traps）
- `quickbuild/docs/pipeline.md`（8 步类级地图，全部 file:line 线索）
- `quickbuild/docs/component-proxying-design.md`（组件代理、restart vs recreate、约束、gap）
- `quickbuild/docs/concurrency.md`（线程模型、竞争门控、mid-build、机制表）
- `quickbuild/docs/perf-roadmap.md`、`quickbuild/docs/low-spec-devices.md`、`quickbuild/docs/reliability-gaps.md`
- `quickbuild/docs/debugging.md`、`quickbuild/docs/resource-updates.md`、`quickbuild/docs/incremental-javac-design.md`、`quickbuild/docs/ksp-kapt-feasibility.md`、`quickbuild/docs/why-not-android-jar.md`、`quickbuild/docs/live-reload-alternatives.md`
- `docs/adr/0016-quick-build-compiles-outside-gradle.md`、`docs/adr/0002-on-device-builds-via-gradle-tooling-api.md`
- `EXPERIMENTS.md`

**协议 / 构建**
- `quickbuild/protocol/src/main/kotlin/org/appdevforall/cotg/quickbuild/protocol/DaemonProtocol.kt`
- `quickbuild/protocol/build.gradle.kts`、`quickbuild/core/build.gradle.kts`、`quickbuild/daemon/build.gradle.kts`、`quickbuild/runtime/build.gradle.kts`
- `settings.gradle.kts:145-148`

**gradle-plugin**
- `gradle-plugin/src/main/java/org/appdevforall/codeonthego/gradle/QuickBuildPlugin.kt`
- `gradle-plugin/src/main/java/org/appdevforall/codeonthego/gradle/AndroidIDEGradlePlugin.kt`
- `gradle-plugin/src/main/java/org/appdevforall/codeonthego/gradle/quickbuild/{QuickBuildTasks,QuickBuildManifestTransformer,ComponentProxiabilityResolver,ProxySourceGenerator,ClassOpener,QuickBuildJson,SupertypeResolver,BaselineGenerationAsset,RuntimeClassesExtractor}.kt`
- `gradle-plugin-config/src/main/java/org/appdevforall/codeonthego/tooling/api/GradlePluginConfig.java`（属性常量）

**core domain**
- `quickbuild/core/src/main/java/org/appdevforall/cotg/quickbuild/domain/{ChangedFiles.kt,watch/,classify/,session/,reload/,telemetry/,annotations/}`

**core data**
- `quickbuild/core/src/main/java/org/appdevforall/cotg/quickbuild/data/{AndroidProjectWatcher,DaemonProcessClient,AssetPackager,FileGenerationStore,QuickBuildScratch,QuickBuildPaths,QuickBuildProjectLayout,ProxyAppInfo,QuickBuildDaemon,ProjectWatcher}.kt`

**core service**
- `quickbuild/core/src/main/java/org/appdevforall/cotg/quickbuild/service/{provision/,deploy/,session/,telemetry/}`

**daemon**
- `quickbuild/daemon/src/main/kotlin/org/appdevforall/cotg/quickbuild/daemon/{DaemonMain,DaemonService}.kt`
- `.../daemon/compile/{IncrementalCompiler,JavaCompileStep,JavaSourceAbi,KotlincDiagnosticsParser}.kt`
- `.../daemon/dex/{DexTool,FinalStripper}.kt`
- `.../daemon/res/Aapt2Link.kt`
- `.../daemon/protocol/{ProtocolCodec,RequestRouter}.kt`

**runtime**
- `quickbuild/runtime/src/main/aidl/org/appdevforall/codeonthego/quickbuild/{IQuickBuildHost,IQuickBuildTarget}.aidl`
- `quickbuild/runtime/src/main/java/org/appdevforall/codeonthego/quickbuild/runtime/{QuickBuildAppComponentFactory,QuickBuildRuntime,QuickBuildClient,PayloadStore,PayloadPersistence,ResourceStore,ResourceSwapStrategy,LegacyResourceSwap,AssetExtractor,DirectoryAssetsProvider,StatusOverlay,ActivityTracker,RestartHandoff,Generations,DeployMetadata,BuildStatus,MiniJson,BaselineGeneration,BootProbation,FirstFrameGate,OverlayState,QuickBuildKeepAliveService,QuickBuildClassLoaders,LoaderRouter,CrashSummary,SwapAckGate,Streams,RuntimeLog,PersistedSelection}.java`
- `quickbuild/runtime/src/main/AndroidManifest.xml`、`quickbuild/core/src/main/AndroidManifest.xml`

**app 集成**
- `app/src/main/java/org/appdevforall/codeonthego/actions/build/QuickBuildAction.kt`
- `app/src/main/java/org/appdevforall/codeonthego/di/QuickBuildModule.kt`
- `app/src/main/java/org/appdevforall/codeonthego/quickbuild/{GradleQuickBuildProvisioner,QuickBuildArtifactStager,EnvironmentQuickBuildPaths,QuickBuildProjectSupport,QuickBuildGraphWarmUp,QuickBuildPrebuildStagger,AndroidProxyAppLauncher,QuickBuildStatusBar,QuickBuildOutputNarrator,QuickBuildOutputLines,GenerateSourcesDeferral,QuickBuildHistoryStore,QuickBuildRunTracker,QuickBuildMessages,QuickBuildFlashes,QuickBuildTransitions,QuickBuildPrebuildStagger}.kt`
- `app/src/main/java/org/appdevforall/codeonthego/app/PluginQuickBuildCoordinator.kt`
- `app/src/main/java/org/appdevforall/codeonthego/analytics/quickbuild/{QuickBuildMetrics,AnalyticsQuickBuildMetricsSink}.kt`
- `app/src/debug/java/org/appdevforall/codeonthego/quickbuild/`（bench hooks）
- `app/src/test/.../quickbuild/`、`app/src/androidTest/.../QuickBuild*Test.kt`
- `app/build.gradle.kts:536-744`（linked jars / dist check / daemon zip / variant asset）
- `common/src/main/java/org/appdevforall/codeonthego/utils/{Experiment,Experiments,FeatureFlags}.kt`

### 8.2 ACS（`d:\android\projecet_iade\android-acs`）

**构建 / 工具链**
- `settings.gradle.kts`（模块列表；`:tooling:plugin`、`:tooling:plugin-config`、`:utilities:preferences` 等）
- `composite-builds/build-logic/common/src/main/java/com/tom/rv2ide/build/config/BuildConfig.kt:28-70`（packageName/applicationId/compileSdk/minSdk/targetSdk）
- `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/constants.kt:36-40`（AGP/Gradle/Kotlin 版本）
- `core/common/src/main/java/com/tom/rv2ide/utils/Environment.java`（JAVA/JAVA_HOME/ANDROID_HOME/ANDROID_JAR/AAPT2/INIT_SCRIPT/GRADLE_USER_HOME/putEnvironment）
- `core/app/src/main/java/com/tom/rv2ide/app/configuration/JdkDistributionProviderImpl.kt`
- `core/app/src/main/java/com/tom/rv2ide/services/builder/Aapt2Selector.kt`
- `core/app/src/main/java/com/tom/rv2ide/handlers/system/installer/SdkManagerInstaller.kt`
- `core/app/src/main/java/com/tom/rv2ide/services/builder/{GradleBuildService,ToolingConnection,ToolingServerRunner,SlimBuildRequest,SlimBuildFiles,BackgroundBuildManager,BuildConnectionRegistry}.kt`
- `core/projects/src/main/java/com/tom/rv2ide/projects/builder/BuildService.kt`
- `tooling/api/src/main/java/com/tom/rv2ide/tooling/api/messages/TaskExecutionMessage.kt`
- `tooling/api/src/main/java/com/tom/rv2ide/tooling/api/{Aapt2Config.kt,LogSenderConfig.java}`
- `tooling/impl/src/main/java/com/tom/rv2ide/tooling/impl/ToolingApiServerImpl.kt:330-370`
- `tooling/plugin/src/main/java/com/tom/rv2ide/gradle/{AndroidIDEGradlePlugin,AndroidIDEInitScriptPlugin,LogSenderPlugin}.kt`
- `tooling/plugin-config/src/main/java/com/tom/rv2ide/tooling/api/LogSenderConfig.java`
- `composite-builds/build-logic/plugins/src/main/java/com/tom/rv2ide/plugins/tasks/GenerateInitScriptTask.kt`
- `core/app/src/main/assets/{acs-compat,acs-signing,acs-slim}/*.init.gradle`
- `core/app/build.gradle.kts:99-108`（namespace/applicationId）

**编辑器 / Action / 项目模型**
- `core/app/src/main/java/com/tom/rv2ide/actions/build/QuickRunWithCancellationAction.kt`
- `core/app/src/main/java/com/tom/rv2ide/actions/EditorActivityAction.kt`、`BaseBuildAction.kt`、`ActionData`
- `core/app/src/main/java/com/tom/rv2ide/utils/EditorActivityActions.kt`
- `core/app/src/main/java/com/tom/rv2ide/activities/editor/{EditorHandlerActivity,ProjectHandlerActivity,BaseEditorActivity}.kt`
- `core/projects/src/main/java/com/tom/rv2ide/projects/android/AndroidModule.kt`、`.../internal/ProjectManagerImpl.kt`

**安装 / 签名 / 启动**
- `core/common/src/main/java/com/tom/rv2ide/utils/ApkInstaller.kt`
- `core/app/src/main/java/com/tom/rv2ide/utils/{InstallationResultHandler,ApkSignature,IntentUtils}.kt`
- `core/app/src/main/java/com/tom/rv2ide/services/InstallationResultReceiver.kt`
- `core/app/src/main/java/com/tom/rv2ide/events/InstallationResultEvent.kt`
- `core/app/src/main/AndroidManifest.xml`（`InstallationResultReceiver`、`GradleBuildService` 等）

**偏好 / 事件 / 基础设施**
- `utilities/preferences/src/main/java/com/tom/rv2ide/preferences/internal/{BuildPreferences,DevOpsPreferences}.kt`
- `core/app/src/main/java/com/tom/rv2ide/preferences/`（Preference 扩展）
- `core/app/src/main/java/com/tom/rv2ide/app/IDEApplication.kt`
- `core/app/src/main/java/com/tom/rv2ide/templates/TemplateProjectCreator.kt`、`.../templates/android/*.kt`
- `core/app/src/main/java/com/tom/rv2ide/utils/EditorActivityActions.kt`

**已有文档**
- `docs/quickdevelop/README.md`（Quick Develop 模板，含 `:ticode` 多模块；与 Quick Build 无关但影响布局/分类器边界）
- `docs/experiments/`、`docs/assistant-standalone/`、`docs/ai-agent-port/`（其他体系移植文档，可作结构参考）
