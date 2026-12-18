# 07a CoGo 构建与性能工程 → ACS 移植设计

> **参考源**：`appdevforall/CodeOnTheGo`（branch `stage`，本地 `d:\android\projecet_iade\CodeOnTheGo`，下称 **CoGo**）
> **目标**：`android-acs`（本地 `d:\android\projecet_iade\android-acs`，下称 **ACS**）
> **许可证**：双方均 GPL-3.0；移植代码保留原版权头，并在文件头注明出处（如 `// Ported from CodeOnTheGo (appdevforall/CodeOnTheGo) ...`）。
> **路径约定**：`file:line` 均相对各自仓库根。`CoGo:...` = CodeOnTheGo 根相对路径；`ACS:...` = android-acs 根相对路径。
> **标注约定**：【源码事实】= 已在源码中逐行核对；【设计建议】= 本文提出的方案；【不确定】= 需在实施/升级时实测验证。

---

## 0. 摘要（一页内）

CoGo 的「构建与性能工程」由 6 块组成，全部落在 **`composite-builds/build-logic`（约定插件）+ `gradle-plugin`（注入用户工程的 init script 插件）+ `app`（构建服务/工具层）+ `shared`（路径键）+ `gradle.properties`** 上：

| # | 主题 | CoGo 落点 | ACS 现状（一句话） | 结论 |
|---|---|---|---|---|
| 1 | 构建产物重定向到 app 私有存储（ADFA-4930） | `BuildOutputLocation` + `BuildOutputRedirect` + `OldBuildOutput` + `RelocatedBuilds` + `ProjectStorageKey` | **完全缺失**：工具链直接写 `/sdcard` 工程目录的 `build/`、`.gradle/`、`.kotlin/` | **高收益、优先移植**；需自建一份自包含 init script（ACS 现有 `AndroidIDEInitScriptPlugin` 实际未注入构建） |
| 2 | 原生库压缩（ADFA-2306/4729） | `useLegacyPackaging=true` + `recompressApk`（no-compress 不含 `so`） | **已具备**：`AndroidModuleConf.kt:156` 已设 `useLegacyPackaging=true`，现有 APK 的 `.so` 已 deflate（实测 `libaapt2_37.so` 5.9MB→2.69MB）；**缺** `recompressApk`/advzip 与守护测试 | **保留现状 + 补 recompress 可选项 + 加回归断言**（防止将来加 recompress 时把 `so` 放进 no-compress） |
| 3 | AGP 9 legacy-kapt 资源补丁（`KaptResourcesConf`） | `KaptResourcesConf.kt` + `CollectKaptResourcesTask.kt` | **不受影响**：ACS 用 `kotlin-kapt` + `android.builtInKotlin=false`；实测 APK 已含 33 个 `META-INF/services/*`（含 `com.tom.rv2ide.lookup.Lookup`） | **暂不移植**；作为「将来切 built-in Kotlin + `com.android.legacy-kapt`」的前置资产登记，先补 APK 回归断言 |
| 4 | ABI 分包：v7/v8 product flavors | `AndroidModuleConf.kt` 全局 flavor 维度 + `isDefault` + 独立 versionCode | **已有等价能力**：`splits.abi`（仅 `core-app` 标记模块）+ `applicationVariants` 命名；所有库模块单 AAR 含双 ABI | **不迁 flavors**（ACS 无 per-ABI 依赖差异；迁移会翻倍构建矩阵、破坏 `assembleDebug` 习惯与 `updater.json` 单 versionCode 模型）；保留 splits |
| 5 | 工具链与 build-logic | AGP 9.3.1 / Gradle 9.6.1 / Kotlin 2.3.21 / KSP 2.3.14 / JDK 21 / `agp` 与 `agp-tooling` 分离 / `FAIL_ON_PROJECT_REPOS` / 集中约定 | AGP 9.2.0 / Gradle 9.6.1 / Kotlin 2.3.21 / KSP 2.3.13 / Java 11 / 已有 `agp`+`agp-tooling` 双版本槽位与 `FAIL_ON_PROJECT_REPOS`；`compileSdk=37.2`、`minSdk=26`、`buildTools 35.0.0` | **选择性对齐**：KSP 2.3.14、插件 AGP 依赖改 `compileOnly` + `minAgpCheck` 守卫、`AGP_VERSION_GRADLE_LATEST` 改读分布版本常量；**不要**改 `compileSdk 37.2` / `targetSdk 28` / `builtInKotlin=false` |
| 6 | 其他构建性能点 | `kapt.include.compile.classpath=false`、ADR 0012（volatile BuildInfo + 可复现 jar）、`GenerateAppBuildConfigTask`、`org.gradle.tooling.parallel` 等 | ACS 均**缺失**；`BuildInfo` 三个版本字段是编译期常量；`core:app` 的 `BuildConfig` 含 `VERSION_NAME/VERSION_CODE`；`utilities/build-info` jar 无复现设置；kapt 未关 classpath 指纹 | **高性价比、逐项独立可验收**：先 `kapt.include.compile.classpath=false`（已审计 13 个 kapt 模块全部显式 `kapt(...)`）→ BuildInfo 去常量/可复现 jar → `:core:app` 自生成 BuildConfig（去掉版本字段）→ `gradle.properties` 调优 |

**推荐实施顺序（每阶段可独立闭环）**：P0 基线测量与回归守护 → P1 产物重定向 → P2 原生库/recompress → P3 kapt 资源（仅回归守护）→ P4 ABI（决策留档，不改）→ P5 工具链对齐 → P6 其他构建性能点。P0/P1 收益最大，P5/P6 风险最低但收益分散。

---

## 1. 系统边界与目标

### 1.1 完整体系包含的组件（6 块）

1. **构建产物重定向（Build Output Relocation）**
   - 用户工程的 `build/`、`.gradle/`（`--project-cache-dir`）、`.kotlin/`（`-Pkotlin.project.persistent.dir`）从 FUSE 共享存储重定向到 `noBackupFilesDir/gradle-build/<projectKey>/`。
   - 由 IDE 注入的 Gradle 参数驱动，通过 init script 对每个子工程设置 `layout.buildDirectory`。
   - 以「同步后的 model 中 `buildDir` 是否落在该 tree」作为构建是否重定向的唯一判据；提供旧产物一次性清理、启动清扫、删除项目时清理。
2. **原生库压缩与 APK 重压缩（Native lib compression / recompressApk）**
   - `jniLibs.useLegacyPackaging = true` 让 `.so` 以 deflate 压缩打包、安装时解压到 `nativeLibraryDir`。
   - 可选后处理 `recompressApk`（advzip/Deflater 重压缩 + 重新签名），其 no-compress 列表必须排除 `so`。
3. **AGP 9 legacy-kapt 资源补丁（KaptResourcesConf）**
   - 在 AGP 9 内置 Kotlin + `com.android.legacy-kapt` 下，把 kapt 生成的 `META-INF/services` 等非 `.class` 资源复制进变体资源源集，确保进入 APK/AAR。
4. **ABI 分包（v7/v8 product flavors）**
   - 全局 `abi` flavor 维度，每模块产出 `v7`/`v8`；`v8` 为默认；版本号按 ABI 区分。
5. **工具链与 build-logic 约定**
   - AGP/Gradle/Kotlin/KSP/JDK 版本矩阵、`agp` 与 `agp-tooling` 分离、`RepositoriesMode.FAIL_ON_PROJECT_REPOS`、集中式 `AndroidModuleConf`、`gradle.properties` 调优。
6. **其他构建性能点**
   - `kapt.include.compile.classpath=false`、易变构建元数据移出 ABI（ADR 0012）、`GenerateAppBuildConfigTask`、`org.gradle.tooling.parallel` 等。

### 1.2 非目标

- 不移植 CoGo 的 **Quick Build**（另见 02 专题）；本文只涉及 Gradle 构建链路。
- 不移植 CoGo 的 **设备侧自动调优**（`GradleBuildTuner` / 策略 / 实验开关）作为本期必做项；在 §4.6 作为可选参考列出（依赖 07b 的 Experiment 体系）。
- 不移植 CoGo 的 **llama 原生 per-flavor 资产**、`sqlite-js`/`sqlite-debugger` AAR 等产品能力（只借鉴其构建组织方式）。
- 不改变 ACS 的安装身份（`dev.acs.ide`）、namespace（`com.tom.rv2ide`）、`external/logwire` 的 `compileSdk 36`/`languageVersion 2.1` 钉死约束、`android.builtInKotlin=false` + `android.newDsl=false`、热更新（`nonFinalResIds=false` / stable IDs）与签名流程。
- 不修改用户工程的 `build.gradle*`；所有行为通过 `--init-script` / `-P` 参数注入（与 ACS 现有 `acs-compat`/`acs-signing` 一致）。
- 不把重定向逻辑放进 `$GRADLE_USER_HOME/init.d`（终端 `./gradlew` 构建不重定向，见 §4.1.5）。

---

## 2. CoGo 现状架构（源码）

### 2.1 模块图

```
composite-builds/build-logic/plugins/          (Gradle convention plugins, 应用到所有模块)
  conf/AndroidModuleConf.kt                     ← 全局约定：SDK/ABI flavors/versionCode/kapt 资源/desugaring
  conf/KaptResourcesConf.kt                     ← legacy-kapt 资源补丁
  tasks/CollectKaptResourcesTask.kt
  tasks/GenerateAppBuildConfigTask.kt           ← :app 自生成 BuildConfig（去掉版本字段）
  tasks/GenerateInitScriptTask.kt               ← 生成 assets/data/common/androidide.init.gradle
composite-builds/build-logic/common/            (BuildConfig / ProjectConfig / VersionUtils)
gradle-plugin/                                  (com.itsaky.androidide.init / com.itsaky.androidide)
  AndroidIDEInitScriptPlugin.kt                 ← 注入构建：redirectBuildOutput / removeDaemonLogs / 插件 classpath
  BuildOutputRedirect.kt                        ← -Pcotg.build.outputDir → 每工程 buildDir
  COTGSettingsPlugin.kt                         ← 本地 Maven 仓库注入
  AndroidIDEGradlePlugin.kt / LogSenderPlugin.kt / JdwpPlugin / ProfilerPlugin / QuickBuildPlugin
gradle-plugin-config/                           (GradlePluginConfig：属性名常量)
app/
  services/builder/BuildOutputLocation.kt       ← 重定向目录/参数/清扫/model 判据
  services/builder/BuildOutputRedirect 对应?     （在 gradle-plugin 内）
  services/builder/OldBuildOutput.kt            ← 旧 build/ 一次性清理
  services/builder/RelocatedBuilds.kt           ← buildId ↔ 是否重定向（用于 metrics）
  services/builder/GradleBuildService.kt        ← getGradleExtraArgs / relocatedBuildOutputArgs
  activities/editor/ProjectHandlerActivity.kt   ← 同步引导 banner / 旧产物清理 / recordRelocatingSync
  app/CredentialProtectedApplicationLoader.kt   ← 启动 sweep
  viewmodel/RecentProjectsViewModel.kt          ← 删除项目时 removeTreesOf
  quickbuild/EnvironmentQuickBuildPaths.kt      ← noBackupFilesDir 存储决策（同源理由）
shared/
  utils/ProjectStorageKey.kt                    ← <sanitized-basename>-<sha256 前16位>
app/build.gradle.kts                            ← jniLibs.useLegacyPackaging / recompressApk / noCompress
gradle.properties                               ← 8G heap / aapt2 heap / parallel / tooling.parallel / kapt
```

### 2.2 关键类 / 接口（源码事实）

#### 2.2.1 路径键 `ProjectStorageKey`（`CoGo:shared/src/main/java/org/appdevforall/codeonthego/utils/ProjectStorageKey.kt:11-41`）
- `of(projectRoot: File)`：`<sanitized-basename>-<sha256(normalized-absolute-path) 前 16 hex>`；basename 仅保留 `[A-Za-z0-9._-]`，最长 40 字符，空则 `"project"`（`:29-40`）。
- 归一化用 `projectRoot.absoluteFile.normalize().path`（`:30`）。
- 同时被 Quick Build scratch 与 gradle-build tree 复用（`:7-10`）。

#### 2.2.2 重定向目录与参数 `BuildOutputLocation`（`CoGo:app/src/main/java/org/appdevforall/codeonthego/services/builder/BuildOutputLocation.kt:31-309`）
- 常量：`DIR_NAME = "gradle-build"`（`:33`）、`PROJECT_PATH_FILE = "project-path"`（`:36`）、`RELOCATING_SYNC_FILE = "relocating-sync"`（`:39`）、`KOTLIN_PERSISTENT_DIR = "kotlin.project.persistent.dir"`（`:41`）、`PROJECT_CACHE_DIR = "--project-cache-dir"`（`:44`）、`WATCH_FS/NO_WATCH_FS`（`:42-43`）。
- `treeFor(noBackupDir, projectDir)` = `noBackupDir/gradle-build/<ProjectStorageKey.of(canonicalProjectLocation)>`（`:55-58`）。
- `gradleArgs(tree)`（`:71-78`）返回固定顺序：
  1. `-Pcotg.build.outputDir=<tree.absolutePath>`
  2. `--project-cache-dir <tree>/project-cache`
  3. `-Pkotlin.project.persistent.dir=<tree>/kotlin`
  4. `--no-watch-fs`（因为 Gradle 拒绝 `--project-cache-dir` 与文件系统监听同时开启；`:65-69` 注释）
- `syncArgs(tree, projectDir)` = `prepare(tree, projectDir)` 成功则 `gradleArgs(tree)`，否则空（`:86-89`）。
- `isRelocating(args)` = 存在以 `-Pcotg.build.outputDir=` 开头的参数（`:92`）。
- `withoutWatchConflict(args)` = 若含 `--project-cache-dir` 则过滤掉 `--watch-fs`（`:98`）。
- `prepare(tree, projectDir)`：创建 tree，写 `project-path`（canonical path）；失败返回 false（`:107-120`）。
- `removeTreesOf(noBackupDir, projectDir)`：按 marker 内容匹配删除（`:129-135`）。
- `sweep(noBackupDir, volumesRoot=/storage)`：删项目已消失的 tree；父目录不存在时用「最近存在的祖先」判断卷是否未挂载（`:146-170`）；`deleteTreesWhere` 用 `NOFOLLOW_LINKS` 忽略符号链接（`:172-184`）；`deleteTree` 先删内容、最后删 marker（`:191-196`）。
- `isRelocated(modelBuildDir, tree)` = normalized absolute path 以 tree 为前缀（`:250-253`）。
- `modelRelocated(noBackupDir, projectDir, workspace=ProjectManagerImpl.workspace)`：`rootProject + subProjects` 任一 `buildDir` 在 tree 内即 true；无 workspace 返回 null（`:266-274`）。
- `syncPending(modelRelocated)` = `modelRelocated == false`（`:282`）。
- `recordRelocatingSync(tree)`：创建 `relocating-sync` 标记（`:289-295`）。
- `syncCanRelocate(tree, projectDir)` = 无 `relocating-sync` 且 `prepare` 成功（`:305-308`）。
- `offerWhenSlotFree` / `offerAgainIfBlockedByBuild`：等 Gradle slot 空闲后再展示引导（`:218-241`）。

#### 2.2.3 旧产物清理 `OldBuildOutput`（`CoGo:app/src/main/java/org/appdevforall/codeonthego/services/builder/OldBuildOutput.kt:14-91`）
- `REMOVED_FILE = "old-output-removed"`（`:16`）。
- `find(rootDir, tree, projectDirs, buildDirs)`：候选 = 已重定向工程的 `<projectDir>/build` + 根 `.gradle`、`.kotlin`、`buildSrc/.kotlin`；过滤：canonical 在 rootDir 内、不是符号链接目录、不是任何工程目录、不包含/不位于 model 仍在使用的 buildDir（`:35-55`）。
- `removeOnce`：已有 marker 则跳过；全部删除成功才写 marker（`:65-83`）。

#### 2.2.4 同步/构建关联 `RelocatedBuilds`（`CoGo:app/src/main/java/org/appdevforall/codeonthego/services/builder/RelocatedBuilds.kt:12-25`）
- `prepared(build, args)`：若 args 含重定向属性则记录 `buildId`；`completed(buildId)` 返回并移除（用于 `BuildCompletedMetric.relocatedOutput`）。

#### 2.2.5 init script 重定向（`CoGo:gradle-plugin/src/main/java/org/appdevforall/codeonthego/gradle/AndroidIDEInitScriptPlugin.kt`）
- `apply(target)`（`:69-110`）依次：`removeDaemonLogs`（`:142-165`，仅保留 2 个 daemon 日志）、`redirectBuildOutput`（`:128-140`）、`beforeSettings/beforeProject` 注入本地 Maven 仓库（`COTGSettingsPlugin`）、`settingsEvaluated` 应用 `COTGSettingsPlugin`、`rootProject` 注入插件 classpath、`projectsLoaded` 对每个有 buildFile 的子工程 `afterEvaluate` 应用 `com.itsaky.androidide` 插件。
- `redirectBuildOutput(gradle)`（`:128-140`）：
  - `rootBuild = generateSequence(gradle) { it.parent }.last()`；
  - `outputDir = rootBuild.startParameter.projectProperties[PROPERTY_BUILD_OUTPUT_DIR]`（属性从根 build 读，因为 included build 拿不到 `-P`，`:124-127` 注释）；
  - `isNestedBuild = gradle.parent != null`；
  - `gradle.beforeProject { project -> project.layout.buildDirectory.set(BuildOutputRedirect.buildDirFor(root, isNestedBuild, project.rootDir, project.path)) }`。
- `resolvePluginClasspath(bundledJar, initScriptClasspath)`（`:49-66`）：优先 `COGO_GRADLE_PLUGIN_PATH/COGO_GRADLE_PLUGIN_JAR_NAME`，否则 init script 自身 classpath，空则抛 `GradleException`。
- 生成脚本（`CoGo:composite-builds/build-logic/plugins/.../tasks/GenerateInitScriptTask.kt:41-103`）：`initscript { repositories { flatDir { dirs "$COGO_GRADLE_PLUGIN_PATH", "plugin" } } dependencies { classpath name: "$COGO_GRADLE_PLUGIN_NAME" } } apply plugin: org.appdevforall.codeonthego.gradle.AndroidIDEInitScriptPlugin`。

#### 2.2.6 目录布局 `BuildOutputRedirect`（`CoGo:gradle-plugin/src/main/java/org/appdevforall/codeonthego/gradle/BuildOutputRedirect.kt:19-71`）
- `buildDirFor(root, isNestedBuild, buildRootDir, projectPath)`（`:36-50`）：
  - 主构建：`<root>/main/<name>-<hash>`；
  - 嵌套构建（`buildSrc`/included build）：`<root>/<key(buildRootDir.name, normalized buildRootDir.path)>/<name>-<hash>`；
  - `<name>`：根工程为 `root`，其余取 `projectPath.substringAfterLast(':')`；
  - `key(name, identity)`：SHA-256 前 16 hex + 名称净化（`[A-Za-z0-9._-]` 之外替换为 `_`，最长 40，空则 `build`）（`:53-70`）。
- 注释说明：`:core:ui` 不能映射到 `core/ui`，否则会落进 `:core` 的 build 目录，被 `:core:clean` 删除或与 `generated`/`intermediates` 子工程冲突（`:14-17`）。

#### 2.2.7 构建服务接入（`CoGo:app/src/main/java/org/appdevforall/codeonthego/services/builder/GradleBuildService.kt`）
- `prepareBuild`（`:559-631`）：`relocatedBuilds.prepared(buildInfo, extraArgs)`（`:578`）；若开启自动调优，`GradleBuildTuner.toGradleBuildParams(...).copy(gradleArgs = BuildOutputLocation.withoutWatchConflict(gradleArgs + extraArgs))`（`:592-597`）。
- `getGradleExtraArgs`（`:715-760`）：`--init-script Environment.INIT_SCRIPT`（`:721-722`）、aapt2 override、JDWP/logsender 属性、`extraArgs.addAll(relocatedBuildOutputArgs(isSync))`（`:730`）、日志/缓存/offline 偏好。
- `relocatedBuildOutputArgs(isSync)`（`:770-790`）：
  - 无项目路径 → 空；
  - `isSync`：`BuildOutputLocation.syncArgs(tree, projectDir)`（总是尝试重定向）；
  - 非 sync：仅当 `modelRelocated == true` 才 `prepare + gradleArgs`；否则空（避免写到 model 不看的地方）；
  - `prepare` 失败只 `log.warn`（Gradle 会报真实错误）。
- `dispatchBuildResult`（`:679-709`）把 `relocatedBuilds.completed(buildId)` 写入 metrics（`:691`）。
- `noBackupFilesDir` 来自 Service Context（`:777`）。

#### 2.2.8 同步引导与旧产物清理（`CoGo:app/.../activities/editor/ProjectHandlerActivity.kt`）
- `reconcileBuildOutputSyncOffer`（`:1325-1366`）：`modelRelocated` → `syncPending` 且 `syncCanRelocate` 时，用 `notifySyncNeeded` 展示「同步以迁移构建产物」banner（文案 `msg_sync_build_output_relocate`、按钮 `btn_not_now`）；Gradle slot 忙则 `offerAgainAfterBuild`（`:1415-1422`）。
- `syncForBuildOutput`（`:1402-1412`）：若 `isBuildInProgress` 则提示 `msg_sync_build_output_deferred` 并延后重试；否则 `initializeProject(forceSync = true)`。
- `removeOldBuildOutput`（`:1373-1395`）：`modelRelocated == true` 且非 Quick Build 会话时，后台调用 `OldBuildOutput.removeOnce(...)`，有删除则 `flashInfoLong(msg_old_build_output_removed)`。
- `onProjectInitialized` 成功后（`:1905-1909`）：若本次是 sync，`BuildOutputLocation.recordRelocatingSync(treeFor(noBackupFilesDir, File(path)))`。
- 启动清扫：`CoGo:app/.../app/CredentialProtectedApplicationLoader.kt:161-166` 在 `Dispatchers.IO` 调 `BuildOutputLocation.sweep(app.noBackupFilesDir)`，删除数 > 0 记日志。
- 删除项目：`CoGo:app/.../viewmodel/RecentProjectsViewModel.kt:291` 调 `removeTreesOf(noBackupFilesDir, File(location))`。

#### 2.2.9 为什么用 `noBackupFilesDir`（`CoGo:app/.../quickbuild/EnvironmentQuickBuildPaths.kt:52-59`）
- 注释：项目在 FUSE 的 `/storage/emulated`，`noBackupFilesDir` 在 `/data`（ext4/f2fs），且这些树大、每次会话重建、不应被 Auto Backup。

### 2.3 数据流（源码事实）

#### 流程 1：一次同步（Sync）
```
ProjectHandlerActivity.initializeProject()
  → GradleBuildService.prepareBuild(buildInfo)
      → getGradleExtraArgs(isSync=true)
          → relocatedBuildOutputArgs(true)
              → BuildOutputLocation.syncArgs(tree, projectDir)
                  → prepare(tree, projectDir)        // mkdir + 写 project-path
                  → gradleArgs(tree)                 // -Pcotg.build.outputDir / --project-cache-dir / -Pkotlin.project.persistent.dir / --no-watch-fs
  → Gradle 执行；init script AndroidIDEInitScriptPlugin.apply → redirectBuildOutput
      → rootBuild.startParameter.projectProperties["cotg.build.outputDir"]
      → gradle.beforeProject { layout.buildDirectory = BuildOutputRedirect.buildDirFor(...) }
  → 同步成功、model 加载
      → ProjectHandlerActivity.onProjectInitialized → recordRelocatingSync(tree)  // 写 relocating-sync
      → manager.setup(...) 得到 workspace（GradleProject.buildDir 指向 tree 内）
```

#### 流程 2：一次构建（Build）
```
GradleBuildService.prepareBuild(buildInfo)
  → relocatedBuildOutputArgs(isSync=false)
      → BuildOutputLocation.modelRelocated(noBackupDir, projectDir)   // 读 ProjectManagerImpl.workspace
      → 仅当 == true：prepare + gradleArgs(tree)
  → 参数随 build 发送；init script 重定向 buildDir
  → 结果 → RelocatedBuilds.completed(buildId) → metrics
```

#### 流程 3：旧产物清理（一次）
```
ProjectHandlerActivity.removeOldBuildOutput()
  → modelRelocated == true 且非 Quick Build 会话
  → OldBuildOutput.removeOnce(tree, rootDir, projectDirs, buildDirs)
      → 候选：<project>/build（仅已重定向工程）+ root/.gradle + root/.kotlin + buildSrc/.kotlin
      → 过滤 in-use / symlink / 工程目录
      → 全部删成功 → 写 old-output-removed
```

#### 流程 4：原生库压缩 / recompress
```
AGP 打包：jniLibs.useLegacyPackaging = true → .so 以 DEFLATE 打包，extractNativeLibs=true
assemble<V8|V7><Release|Debug> finalizedBy recompressApk（release 总是；debug 仅 CI）
  → recompressApk(abi, buildName, noCompressExtensions)
      → 遍历 outputs/apk/<abi>/<buildName>/*.apk
      → recompressZip(input, output, noCompressExtensions, advzipArgs?)
          · 扩展名 ∈ noCompressExtensions → STORED（原样拷贝）
          · 其余 → advzip（release 且找到可执行文件）或 Deflater BEST_COMPRESSION
          · RawZipWriter：零时间戳、STORED 4 字节对齐
      → signApk(temp)（apksigner v2+v3）
      → 替换原 APK
noCompressRelease = noCompress - "so"      // so 不在列表 → 重新压缩（保持 deflate）
noCompressDebug   = noCompress - "jar" - "so"
```

#### 流程 5：ABI flavors
```
allprojects: configureAndroidModule()
  → 除 modulesWithoutAbiFlavors 外：
      android.flavorDimensions += "abi"
      productFlavors: v7(armeabi-v7a) / v8(arm64-v8a, isDefault=true)
  → :app：configureAppModule() → versionCode = 10*projectVersionCode + (v8→2, v7→1)
      outputFileName = CodeOnTheGo-<flavor>-<buildType>-MMdd-HHmm.apk
  → 非 app：defaultConfig.ndk.abiFilters += flavorsAbis.keys（库仍单 AAR 双 ABI）
```

#### 流程 6：kapt 资源（legacy-kapt）
```
plugins.withId("com.android.legacy-kapt")（KaptResourcesConf.kt:31-51）
  → 每个 variant:
      tasks.register("collect<Variant>KaptResources", CollectKaptResourcesTask)
        .kaptClassesDirectory.from(tasks.named("kapt<Variant>Kotlin", BaseKapt).flatMap { it.classesDir })
      variant.sources.resources.addGeneratedSourceDirectory(collect, CollectKaptResourcesTask::resourcesDirectory)
  → CollectKaptResourcesTask.collect(): fileSystemOperations.sync { from(kaptClassesDir); exclude("**/*.class"); into(resourcesDirectory) }
```

### 2.4 格式 / 契约

| 契约 | 值 / 格式 | 源码位置 |
|---|---|---|
| Gradle 属性名 | `cotg.build.outputDir` | `CoGo:gradle-plugin-config/.../GradlePluginConfig.java:55` |
| 参数组 | `-Pcotg.build.outputDir=<tree>`、`--project-cache-dir <tree>/project-cache`、`-Pkotlin.project.persistent.dir=<tree>/kotlin`、`--no-watch-fs` | `BuildOutputLocation.kt:71-78` |
| tree 根 | `<noBackupFilesDir>/gradle-build/<projectKey>` | `BuildOutputLocation.kt:33,58` |
| projectKey | `<sanitized-basename>-<sha256(path) 前16hex>` | `ProjectStorageKey.kt:29-40` |
| 工程 buildDir | `<tree>/main/<name>-<hash>`；嵌套构建 `<tree>/<buildKey>/<name>-<hash>` | `BuildOutputRedirect.kt:36-50` |
| marker | `project-path`（canonical path）、`relocating-sync`、`old-output-removed` | `BuildOutputLocation.kt:36,39`; `OldBuildOutput.kt:16` |
| 属性读取 | 从**根 build** 的 `startParameter.projectProperties` 读（included build 不继承 `-P`） | `AndroidIDEInitScriptPlugin.kt:124-131` |
| ABI flavor | `abi` 维度；`v7`=armeabi-v7a、`v8`=arm64-v8a（`isDefault`）；排除 `:plugin-api`、`:subprojects:sqlite-js`、`:subprojects:sqlite-debugger` | `AndroidModuleConf.kt:51,70-71,179-202` |
| versionCode | `10 * projectVersionCode + (v8→2 / v7→1)` | `AndroidModuleConf.kt:294-301` |
| no-compress 扩展名 | `so` 不在列表；`noCompressRelease = noCompress - "so"`，`noCompressDebug = noCompress - "jar" - "so"` | `app/build.gradle.kts:1122-1151` |

### 2.5 权限 / 安全（源码事实）

- 重定向目标在 `noBackupFilesDir`（app 私有、不可被其他 app 访问，且在 `/data` 不走 FUSE）；`project-path` 写的是 canonical path，用于删除/清扫匹配（`BuildOutputLocation.kt:100-120`）。
- 删除操作：`deleteWithoutFollowingLinks`（`CoGo:app/.../services/builder/DeleteWithoutFollowingLinks.kt`）不跟随符号链接；`deleteTreesWhere` 用 `LinkOption.NOFOLLOW_LINKS` 过滤 tree 目录（`BuildOutputLocation.kt:177-179`）；`OldBuildOutput.find` 要求 canonical 路径在 rootDir 内（`OldBuildOutput.kt:41-54`）。
- `sweep` 对未挂载存储卷有保护（不把整个卷当「项目已删除」）：
  - 父目录存在 → `isDeletedProjectDirectory()`（`ProjectLocation.kt:36-38`）；
  - 父目录也缺失 → 最近存在的祖先若是 `/storage` 且可读目录，才判为已删除（`BuildOutputLocation.kt:156-170`）。
- 外部 `./gradlew`（终端/AI shell）不带 `-Pcotg.build.outputDir`，不重定向（`ARCHITECTURE.md:75`）；`GradleMirror.installGlobalInitScript` 之类的全局 `init.d` 不参与重定向。
- `recompressApk` 之后重新签名（`app/build.gradle.kts:1261-1271`，`signApk` `:1579-1634`）：`apksigner --v3-signing-enabled true --v2-signing-enabled true`；签名配置取 `common` 或 `debug`。
- 风险点：`--project-cache-dir` 与 `--watch-fs` 互斥，`withoutWatchConflict` 保证不冲突（`BuildOutputLocation.kt:92-98`）。

### 2.6 配置（源码事实）

- `CoGo:gradle.properties:14-37`：
  - `android.aapt2.daemonHeapSize=8192M`（:14）
  - `org.gradle.caching=true`（:19）
  - `org.gradle.configureondemand=true`（:20）
  - `org.gradle.jvmargs=-Xmx8192M -Dkotlin.daemon.jvm.options="-Xmx8192M" ...`（:24）
  - `org.gradle.parallel=true`（:25）
  - `org.gradle.vfs.watch=true`（:26）
  - `org.gradle.workers.max=30`（:27）
  - `org.gradle.tooling.parallel=true`（:30，Gradle 9.4+ parallel sync）
  - `kapt.include.compile.classpath=false`（:37；注释说明与 ADR 0012 / ADFA-6954 配套，要求所有处理器显式 `kapt(...)`）
- `CoGo:gradle/wrapper/gradle-wrapper.properties`：`gradle-9.6.1-all.zip`。
- `CoGo:gradle/libs.versions.toml`：`agp=9.3.1`（:3）、`agp-tooling=9.3.1`（:4）、`gradle-tooling=8.6`（:17）、`kotlin=2.3.21`（:23）、`ksp=2.3.14`（:39）；`tooling-agp`/`tooling-builderModel` 用 `agp-tooling`（:333-334），`android-gradle-plugin` 用 `agp`（:342），`android-legacy-kapt`（:363）。
- `CoGo:composite-builds/build-logic/common/.../BuildConfig.kt:29-53`：`PACKAGE_NAME=org.appdevforall.codeonthego`、`COMPILE_SDK=36`、`MIN_SDK=28`、`MIN_SDK_FOR_APPS_BUILT_WITH_COGO=16`、`TARGET_SDK=28`、`BUILD_TOOLS_VERSION=36.0.0`、`NDK_VERSION=29.0.14206865`、`JAVA_VERSION=VERSION_21`。
- `CoGo:composite-builds/build-logic/common/.../config.kt:33`：`AGP_VERSION_MINIMUM = "7.3.0"`。
- `CoGo:composite-builds/build-logic/plugins/build.gradle.kts:112-115`：build-logic 自身 `apiVersion/languageVersion = KOTLIN_2_1` + `-Xuse-fir-lt=false`。
- `CoGo:settings.gradle.kts:74`：`RepositoriesMode.FAIL_ON_PROJECT_REPOS`。
- `CoGo:gradle-plugin/build.gradle.kts:68-94`：`androidBuildTool` configuration 把 AGP 挂到 `compileOnly`/`testImplementation`；`:112-132`：`minAgpCheck` source set 用 `AGP_VERSION_MINIMUM` 重编译非 Quick Build 源码，`check` 依赖 `minAgpCheckClasses`。
- `CoGo:build-info/build.gradle.kts:93-103`：`isPreserveFileTimestamps = false`、`isReproducibleFileOrder = true`；`BuildInfo.java.in:44-48,53-54,76-93` 用 `volatileValue(...)` 把易变字段移出编译期常量。
- `CoGo:build-info/build.gradle.kts:73-75`：`AGP_VERSION_LATEST = libs.versions.agp.tooling.get()`；`AGP_VERSION_GRADLE_LATEST = GRADLE_DISTRIBUTION_VERSION`（来自 `org.adfa.constants`，与随包 Gradle 分布绑定）。
- `CoGo:app/build.gradle.kts:217-222`：`packaging.jniLibs.useLegacyPackaging = true`；`:137-140`：`androidResources.noCompress.add("tflite")`。
- `CoGo:app/build.gradle.kts:1077-1272`：`recompressApk` 任务与函数；`:1247-1259`：advzip 只用于 release 或 `-Padvzip`；`:1298-1310`：`deflateBest`；`:1397-1508`：`RawZipWriter`（4 字节对齐、零时间戳）；`:1510-1577`：`recompressZip`。

### 2.7 测试（源码事实）

- `CoGo:gradle-plugin/src/test/.../BuildOutputRedirectTest.kt`：扁平布局、父子不嵌套、名称不碰撞、稳定且不含 `:`、嵌套构建按 root 区分、同名不同位置不碰撞。
- `CoGo:gradle-plugin/src/test/.../AndroidIDEInitScriptPluginTest.kt:86-140`：用 Gradle TestKit 真实构建断言 `Build directory of project '<path>' relocated to <expected>`；included build 也重定向（`:118-140`）。
- `CoGo:app/src/test/.../BuildOutputLocationTest.kt`：tree key、参数顺序、`withoutWatchConflict`、`prepare` 失败（无法创建/无法写 marker）、`isRelocated`/`modelRelocated`（含 root 自设 buildDir 但子工程在 tree 内的场景）、`syncCanRelocate`、失败 sync 不记录、删除只删本工程 tree。
- `CoGo:app/src/test/.../OldBuildOutputTest.kt`、`RelocatedBuildsTest.kt`。
- `CoGo:gradle-plugin/src/test/.../InitScriptClasspathTest.kt`：插件 classpath 解析（bundled jar 优先、fallback、空则失败）。

---

## 3. ACS 现状对照

### 3.1 已有

| 能力 | ACS 位置 | 说明 |
|---|---|---|
| 集中式 build-logic | `ACS:composite-builds/build-logic/plugins/.../conf/AndroidModuleConf.kt` | 统一 SDK/desugaring/buildTypes/packaging；`core-app` 标记插件 |
| `FAIL_ON_PROJECT_REPOS` | `ACS:settings.gradle.kts:61` | 已与 CoGo 一致 |
| `agp` / `agp-tooling` 双槽位 | `ACS:gradle/libs.versions.toml:2-3,238`；`ACS:utilities/build-info/build.gradle.kts:71` | 已分离（当前两者都是 9.2.0） |
| `useLegacyPackaging = true` | `ACS:.../AndroidModuleConf.kt:154-156`（仅 `com.tom.rv2ide.core-app`）；`assistant/app/build.gradle.kts:106`；`sandbox/twoyi/app/build.gradle.kts:38` | 现有 APK 的 `.so` 已是 DEFLATE（见 §4.2 实测） |
| ABI 分包 | `ACS:.../AndroidModuleConf.kt:43,158-163,187`；`ACS:core/app/build.gradle.kts:229-277` | `splits.abi`（arm64-v8a/armeabi-v7a，`isUniversalApk=false`），APK 名 `android-acs-<abi>[-cn]-<versionName>.apk` |
| 工具链 | `ACS:gradle/wrapper/gradle-wrapper.properties`（9.6.1）、`ACS:gradle/libs.versions.toml:2-3,27,29`（AGP 9.2.0 / Kotlin 2.3.21 / KSP 2.3.13） | Gradle 9.6.1 与 CoGo 一致 |
| AGP 9 兼容开关 | `ACS:gradle.properties:57-58` | `android.builtInKotlin=false` + `android.newDsl=false`（有意保留 `kotlin-android`+`kotlin-kapt`） |
| kapt | 13 个模块 `id("kotlin-kapt")`，全部显式 `kapt(...)`（`grep` 审计：无「有 kapt 插件无 kapt()」模块） | 含 `core/app`、`core/actions`、`core/indexing-api/core`、`core/lsp-api`、`core/projects`、`editor/impl`、`java/lsp`、`tooling/impl`、`utilities/lookup`、`utilities/templates-impl`、`xml/lsp`、`xml/utils`、`annotation/processors-ksp`（`kotlin("kapt")`） |
| init script 注入通道 | `ACS:core/app/.../ToolingConnection.kt:275-333`（`getBuildArguments()`）+ `ToolingApiServerImpl.kt:366-367` | 连接级参数对 sync（`RootModelBuilder.kt:116`）与 build（`ToolingApiServerImpl.kt:361`）都生效 |
| 自定义 init scripts | `GradleBuildService.kt:229-248`（logger/mirror/compat/signing 四份） | 资产 `acs-compat`/`acs-signing`/`acs-slim` |
| 构建服务多会话 | `ProjectManagerImpl.kt:75-140`、`ProjectSessionRegistry`、`ToolingConnection` per project | 支持多标签与后台连接 |
| 设备侧构建内存/并发 | `GradleBuildService.kt`、`BuildConnectionRegistry` | 与重定向无关，但需保留其约束 |

### 3.2 缺失（与 CoGo 对比）

1. **构建产物重定向整套**：无 `BuildOutputLocation`/`BuildOutputRedirect`/`OldBuildOutput`/`RelocatedBuilds`/`ProjectStorageKey`；用户工程 `build/`、`.gradle/`、`.kotlin/` 仍落在 `/storage/emulated/0/AndroidIDEProjects/...`（FUSE）。`Environment.PROJECTS_DIR = File(FileUtil.getExternalStorageDir(), "AndroidIDEProjects")`（`ACS:core/common/.../Environment.java:48,82`），另有 app 私有 `AT_ACSHOME_PROJECTS = HOME/ACSProjects`（`:83`）。
2. **`recompressApk` / advzip 后处理**：无；`noCompress` 无；`androidResources.noCompress` 无（仅 `generateLocaleConfig`，`ACS:core/app/build.gradle.kts:141-169`）。
3. **`kapt.include.compile.classpath=false`**：`ACS:gradle.properties` 未设置。
4. **易变元数据移出 ABI / 可复现 jar**：`ACS:utilities/build-info/src/main/java/com/tom/rv2ide/buildinfo/BuildInfo.java.in:39-41` 的 `VERSION_NAME`/`VERSION_NAME_SIMPLE`/`VERSION_NAME_DOWNLOAD` 是普通 `public static final String`（编译期常量）；`utilities/build-info/build.gradle.kts:78-79` 只有 `dependsOn("generateBuildInfo")`，无 `isPreserveFileTimestamps=false`/`isReproducibleFileOrder=true`；`ProjectConfig.simpleVersionName` 直接返回 `rootProject.version`（`ACS:.../ProjectConfig.kt:48-58`）。
5. **`:app` 自生成 BuildConfig（去掉版本字段）**：`AndroidModuleConf.kt:226` 统一 `buildConfig = true`；AGP 生成的 `core/app` `BuildConfig` 含 `VERSION_NAME/VERSION_CODE`（版本随发布/本地后缀变化）。`BuildConfig.CN_MIRROR` 自定义字段需保留（`core/app/build.gradle.kts:112`）。
6. **`org.gradle.configureondemand` / `org.gradle.tooling.parallel` / `org.gradle.workers.max` / `android.aapt2.daemonHeapSize`**：`ACS:gradle.properties` 均无（仅 `caching`/`parallel`/`daemon`，`:61-64`）。
7. **`GradleBuildService.getBuildArguments()` 是死代码**（`GradleBuildService.kt:161-183`；`ToolingConnection.kt:276-278` 注释确认 RPC 打到连接自己的 client）。
8. **`AndroidIDEInitScriptPlugin` 实际未注入用户构建**：`GenerateInitScriptTask` 生成的 `androidide.init.gradle` 仍引用 Maven 坐标 `io.github.mohammed-baqer-null:rv2ide-gradle-plugin:1.0.0`（`ACS:.../GenerateInitScriptTask.kt:57-68`）；`ToolsManager.writeInitScript()` 写 `Environment.INIT_SCRIPT`（`ACS:core/common/.../ToolsManager.java:278-292`），但 `GradleBuildService`/`ToolingConnection` 的 `--init-script` 列表只有 logger/mirror/compat/signing，**不含 `Environment.INIT_SCRIPT`**（`ToolingConnection.kt:304-314`）。【源码事实】

### 3.3 差异

| 维度 | CoGo | ACS |
|---|---|---|
| Android 模块 Kotlin 加载 | AGP 9 内置 Kotlin（不 apply `kotlin-android`） | `kotlin-android`（`builtInKotlin=false`） |
| kapt 插件 | `com.android.legacy-kapt` | `kotlin-kapt`（KGP kapt） |
| ABI 分包 | 全模块 v7/v8 product flavors（除 3 个） | 仅 `core-app` 用 `splits.abi`；库模块 `abiFilters` 双 ABI |
| 版本号 | `10*projectVersionCode + ABI 增量` | `projectVersionCode + 0`（`flavorsAbis` 值均为 0），`updater.json` 双 ABI 同 versionCode |
| `compileSdk` | 36 | 37（minor 2，`compileSdkPlatform=android-37.2`） |
| `minSdk` | 28 | 26 |
| `buildToolsVersion` | 36.0.0 | 35.0.0 |
| Java 目标 | 21 | 11（`BuildConfig.javaVersion`） |
| build-logic 自身编译 | Kotlin 2.1 + `-Xuse-fir-lt=false` | JVM target 11（无 languageVersion 钉死） |
| `:app` BuildConfig | 自生成（无版本字段） | AGP 生成（含版本字段） |
| `GradleBuildService` 架构 | 单连接 + `BuildInfo.buildId/runType` | 每项目 `ToolingConnection` + 多会话；`BuildInfo(tasks)` 无 runType/buildId |
| init script 插件 | 常驻注入（`Environment.INIT_SCRIPT` 经 `--init-script`） | 插件存在但未注入（见 §3.2-8） |
| 项目存储路径 | `/sdcard`（`Environment.PROJECTS_DIR`） | `/storage/emulated/0/AndroidIDEProjects` + `HOME/ACSProjects` |

### 3.4 可复用（不重写，直接移植/适配）

- `ProjectStorageKey`（纯 Kotlin、无 Android 依赖）→ 可放 `ACS:core/common` 或 `ACS:core/app`（ACS 无 `shared` 模块；`utilities/shared` 是纯 Java 工具，注意包名与 `File` 类型可用）。
- `BuildOutputLocation` 的判据逻辑（`prepare`/`syncPending`/`modelRelocated`/`sweep`/`removeTreesOf`）可直接移植到 `com.tom.rv2ide.services.builder`。
- `BuildOutputRedirect` 算法（`main/<name>-<hash>`、嵌套构建 key）可直接移植到 `ACS:tooling/plugin`（或 Groovy init script，见 §4.1.3）。
- `OldBuildOutput`、`RelocatedBuilds` 直接移植。
- `BuildOutputLocationTest` / `BuildOutputRedirectTest` / `AndroidIDEInitScriptPluginTest` 用例可改写后复用。
- `kapt.include.compile.classpath=false`、`volatileValue` + 可复现 jar、`GenerateAppBuildConfigTask` 直接参考。
- `recompressApk` 的 `RawZipWriter`/`recompressZip`/`signApk` 可按需移植（注意 ACS 签名配置是 `custom`，`apksigner` 路径/Windows `apksigner.bat`）。

---

## 4. 移植设计（逐项）

> 每项包含：源码事实 / ACS 现状 / 设计（具体文件与签名）/ 预期收益 / 风险与兼容性 / 验证方法。
> 所有新文件保留 GPL-3.0 版权头，并注明 `Ported from CodeOnTheGo (appdevforall/CodeOnTheGo)`。

### 4.1 项 1：构建产物重定向到 app 私有存储（ADFA-4930）

#### 4.1.1 源码事实（CoGo）
见 §2.2.2–§2.2.9、§2.3 流程 1/2/3、§2.4 契约。要点复述：
- 参数组 4 项（`BuildOutputLocation.kt:71-78`）；tree 在 `noBackupFilesDir/gradle-build/<projectKey>`（`:58`）；每工程 `buildDir` 由 init script 设为 `<tree>/main/<name>-<hash>`（`BuildOutputRedirect.kt:36-50`）；同步总是尝试重定向，构建只在 model 已重定向时重定向（`GradleBuildService.kt:770-790`）；旧 `build/` 一次性清理（`OldBuildOutput.kt:35-83`）；启动 sweep（`CredentialProtectedApplicationLoader.kt:161-166`）；删除项目清理（`RecentProjectsViewModel.kt:291`）；终端 `./gradlew` 不重定向（`ARCHITECTURE.md:75`）。

#### 4.1.2 ACS 现状
- 工程位于 `/storage/emulated/0/AndroidIDEProjects`（`Environment.java:82`）或 app 私有 `HOME/ACSProjects`（`:83`）；前者走 FUSE。
- 构建参数统一出口：`ToolingConnection.getBuildArguments()`（`ToolingConnection.kt:275-333`）——它同时被：
  - **同步**：`RootModelBuilder.build` → `finalizeLauncher(executor)`（`RootModelBuilder.kt:116`）→ `Main.finalizeLauncher` 中 `client.getBuildArguments()`（`Main.kt:204-210`）；
  - **构建**：`ToolingApiServerImpl.executeTasks` → `Main.finalizeLauncher(builder)`（`ToolingApiServerImpl.kt:361`）→ 同上。
  - **后台连接**：`BackgroundBuildManager.kt:97-128` 同样走 `connection.initializeProject` → `getBuildArguments()`。
- `ToolingConnection` 构造参数只有 `projectPath`/`sink`/`clientFactory`/`publishProjectProxy`（`ToolingConnection.kt:67-78`），没有 `noBackupFilesDir`；`GradleBuildService`（Service，可拿 `noBackupFilesDir`）在两处创建它（`GradleBuildService.kt:383-394, 450-460`）。
- 多会话：`ProjectManagerImpl.getWorkspaceFor(projectDir)`（`ProjectManagerImpl.kt:117-121`）可取指定项目 workspace；`IWorkspace.getRootProject()/getSubProjects()`（`IWorkspace.kt`）；`GradleProject.buildDir`（`GradleProject.kt:40-47`）由 `WorkspaceModelBuilder` 从 model 的 `metadata.buildDir` 填（`WorkspaceModelBuilder.kt:83,104,133`）。
- 同步成功回调：`ProjectHandlerActivity.onProjectInitialized`（`ProjectHandlerActivity.kt:605-720`），成功后 `manager.setupProject(targetSession, projectProxy)`，`targetSession.projectInitialized = true`；已有 `notifySyncNeeded` banner（`:244-270`）。
- 启动：`IDEApplication.onCreate`（`IDEApplication.kt:177-250`）已有后台线程模式；删除项目：`MainFragment.deleteProject`（`MainFragment.kt:804-835`）。
- `SlimBuildRequest` 自带 `--project-cache-dir`（`SlimBuildRequest.kt:72-88`）——必须避免与重定向参数重复/冲突。
- `GradleMirror.installGlobalInitScript()` 往 `$GRADLE_USER_HOME/init.d/acs-mirror.init.gradle` 写全局脚本（`IDEApplication.kt:227-230`）——**不得**把重定向放进全局 init.d。
- `androidide.init.gradle` 生成但未注入（§3.2-8）。

#### 4.1.3 设计

**原则**：沿用 CoGo 的「model 是唯一记录 + 同步迁移 + 构建跟随 model + 一次性清理 + 启动清扫」语义，但把 init script 改为 **ACS 自包含 Groovy init script**，不依赖当前未注入的 `AndroidIDEInitScriptPlugin`（避免引入 Maven 坐标解析/网络/插件冲突）。保留将来切回 Kotlin 插件的选项（§4.1.6）。

**A. 路径键（新文件）**
- `ACS:core/app/src/main/java/com/tom/rv2ide/services/builder/ProjectStorageKey.kt`（或放 `core/common` 供将来 Quick Build 共用；建议 `core/common` 的 `com.tom.rv2ide.utils`，因为 `core/app` 与 `tooling/plugin` 都需要同一算法，而 `core/common` 已被两者依赖？`tooling/plugin` 依赖 `utilities/build-info` 与 `tooling/plugin-config`，不依赖 `core/common`。为不新增依赖，app 侧放 `core/app`，gradle init script 侧在 Groovy 中实现同一算法并用测试向量锁定）。
  ```kotlin
  object ProjectStorageKey {
    private const val HASH_CHARS = 16
    private const val MAX_BASENAME_CHARS = 40
    fun of(projectRoot: File): String
  }
  ```
  语义与 `CoGo:shared/.../ProjectStorageKey.kt:29-40` 完全一致（`absoluteFile.normalize().path` 的 SHA-256 前 16 hex + basename 净化 40 字符）。
- 新增 `canonicalProjectLocation()` 与 `isDeletedProjectDirectory()`（移植 `CoGo:app/.../utils/ProjectLocation.kt:27-38`）到 `ACS:core/app/src/main/java/com/tom/rv2ide/services/builder/ProjectLocation.kt`（internal）。

**B. `BuildOutputLocation`（新文件）**
- `ACS:core/app/src/main/java/com/tom/rv2ide/services/builder/BuildOutputLocation.kt`，逐方法移植（包名 `com.tom.rv2ide.services.builder`），属性名改为 `acs.build.outputDir`：
  ```kotlin
  object BuildOutputLocation {
    const val DIR_NAME = "gradle-build"
    const val PROJECT_PATH_FILE = "project-path"
    const val RELOCATING_SYNC_FILE = "relocating-sync"
    fun treeFor(noBackupDir: File, projectDir: File): File
    fun gradleArgs(tree: File): List<String> =
      listOf(
        "-P$PROPERTY_BUILD_OUTPUT_DIR=${tree.absolutePath}",
        "--project-cache-dir", File(tree, "project-cache").absolutePath,
        "-Pkotlin.project.persistent.dir=${File(tree, "kotlin").absolutePath}",
        "--no-watch-fs",
      )
    fun syncArgs(tree: File, projectDir: File): List<String>
    fun isRelocating(args: List<String>): Boolean
    fun withoutWatchConflict(args: List<String>): List<String>
    fun prepare(tree: File, projectDir: File): Boolean
    fun removeTreesOf(noBackupDir: File, projectDir: File): Int
    fun sweep(noBackupDir: File, volumesRoot: File = File("/storage")): Int
    fun isRelocated(modelBuildDir: File, tree: File): Boolean
    fun modelRelocated(noBackupDir: File, projectDir: File, workspace: IWorkspace? = null): Boolean?
    fun syncPending(modelRelocated: Boolean?): Boolean
    fun recordRelocatingSync(tree: File)
    fun syncCanRelocate(tree: File, projectDir: File): Boolean
  }
  ```
  - `modelRelocated` 默认参数：ACS 不能像 CoGo 那样读全局 `ProjectManagerImpl.getInstance().workspace`（多会话下 `workspace` 是活跃会话；`IProjectManager` 接口可能只有活跃 workspace）。设计为**显式传 `workspace`**（`ToolingConnection` 用 `ProjectManagerImpl.getInstance().getWorkspaceFor(File(projectPath))`；`ProjectHandlerActivity` 用 `targetSession.workspace`），默认 null。
  - 新增 `withoutSlimConflict(args: List<String>, pendingArgs: List<String>)` 或 `relocationArgsFor(isSync, projectDir, workspace, callerArgs)`：当调用方（slim 请求）已带 `--project-cache-dir` 时，去掉重定向参数里的 `--project-cache-dir`（保留 `-Pacs.build.outputDir` 与 `-Pkotlin.project.persistent.dir`）；若 slim 请求想完全隔离，可整体跳过（见 §4.1.6 风险）。
- 属性常量：在 `ACS:tooling/plugin-config/src/main/java/com/tom/rv2ide/tooling/api/ToolingConfig.java` 增加
  ```java
  public static final String PROPERTY_BUILD_OUTPUT_DIR = "acs.build.outputDir";
  ```
  （ACS 的 `ToolingConfig` 目前为空，正是 CoGo `GradlePluginConfig` 的对应物；也可新建 `GradlePluginConfig.java` 以镜像 CoGo，但 `ToolingConfig` 已在 app/tooling 依赖链中，改动面更小。）

**C. init script（自包含）**
- 新增 `ACS:core/app/src/main/assets/acs-build-output/acs-build-output.init.gradle`（随 APK 发布，由 `GradleBuildService.releaseInitScript()` 释放到 `Environment.TMP_DIR`，同 `acs-compat` 模式，`GradleBuildService.kt:256-268`）。
- 内容（Groovy）：
  ```groovy
  // 由 IDE 通过 -Pacs.build.outputDir=<tree> 驱动；无该属性时保持 Gradle 默认。
  def rootBuild = gradle
  while (rootBuild.parent != null) rootBuild = rootBuild.parent
  def outputDir = rootBuild.startParameter.projectProperties['acs.build.outputDir']
  if (outputDir) {
      def root = new File(outputDir)
      def isNested = gradle.parent != null
      gradle.beforeProject { p ->
          p.layout.buildDirectory.set(buildDirFor(root, isNested, p.rootDir, p.path))
      }
  }
  // buildDirFor / key：与 CoGo BuildOutputRedirect.kt:36-70 完全同算法
  //   main/<name>-<sha256(projectPath) 前16hex>
  //   嵌套构建：<key(rootDir.name, rootDir.canonicalPath)>/<name>-<hash>
  //   name：':' -> 'root'，其余 substringAfterLast(':')
  //   净化：非 [A-Za-z0-9._-] -> '_'，最长 40，空 -> 'build'
  ```
  - 注意 Groovy 中 `MessageDigest.getInstance("SHA-256")`、`Charsets.UTF_8`、`File.absoluteFile.normalize().path` 与 Kotlin 等价；**必须**对 `projectPath` 做与 Kotlin 相同的 identity（`:`、`:app`），并写测试向量（例如 `buildDirFor("/out", false, any, ":core:ui")` 的期望名）。
  - 读取 `rootBuild.startParameter.projectProperties`（与 CoGo 一致，解决 included build 不继承 `-P`）。
- 注入：在 `ToolingConnection` 增加 `buildOutputInitScriptPath` 字段（同 `compatInitScriptPath` 模式，`ToolingConnection.kt:117-131, 335-352`），由 `GradleBuildService.syncInitScripts` 释放并设置（`GradleBuildService.kt:229-248`），`getBuildArguments()` 的 `initScripts` 列表加入该路径（`:304-314`）。
  - **顺序**：放在 compat/signing 之后即可；不依赖顺序。
  - 该脚本必须只在 `-Pacs.build.outputDir` 存在时生效，所以即使被注入到所有构建（含未重定向的旧 model 构建），也不会改变 buildDir。

**D. 构建参数接入（`ToolingConnection` / `GradleBuildService`）**
- `ToolingConnection` 构造新增 `noBackupDir: File`（由 `GradleBuildService.noBackupFilesDir` 传入；`createBackgroundConnection` 与 `requireConnection` 两处 `ToolingConnection(...)` 都改；`ToolingConnection.kt:67-78`；`GradleBuildService.kt:383-394, 450-460`）。
- 区分 sync 与 build：CoGo 用 `buildInfo.buildId.runType == ProjectSync`（`GradleBuildService.kt:570`）；ACS 的 `BuildInfo` 只有 `tasks`（`tooling/api/.../BuildInfo.kt`）。两种方案：
  - **方案 1（推荐，显式）**：`ToolingConnection.initializeProject` 在调用 `server!!.initialize(effective)` 前设置 `@Volatile private var relocatingSync = true`，`performBuildTasks` 完成（`whenComplete`）后清零；`getBuildArguments()` 读取该标志决定 `isSync`。由于每连接同一时刻只允许一个构建（`performBuildTasks` 的 busy 检查），无并发竞态。
  - 方案 2：给 `IToolingApiClient.getBuildArguments(isSync: Boolean)` 加参数（需同步改 `ForwardingToolingApiClient` 与 `ToolingConnection`，以及 tooling server 的 `Main.finalizeLauncher` 调用点 `RootModelBuilder`/`ToolingApiServerImpl`）。更显式但改动 RPC 面。
  - 设计采用方案 1，并在 `ToolingConnection` 内注释说明。
- `getBuildArguments()` 新增逻辑（等价 `CoGo:GradleBuildService.relocatedBuildOutputArgs`）：
  ```kotlin
  val projectDir = File(projectPath)
  val tree = BuildOutputLocation.treeFor(noBackupDir, projectDir)
  val workspace = ProjectManagerImpl.getInstance().getWorkspaceFor(projectDir)  // 后台连接安全：只读会话表
  val relocating =
    if (isSync) {
      BuildOutputLocation.syncArgs(tree, projectDir).also {
        if (it.isEmpty()) log.warn("Cannot write build output tree {}; syncing with output in project folder", tree)
      }
    } else if (BuildOutputLocation.modelRelocated(noBackupDir, projectDir, workspace) == true) {
      if (!BuildOutputLocation.prepare(tree, projectDir)) {
        log.warn("Cannot write build output directory {}; Gradle will report it", tree)
      }
      BuildOutputLocation.gradleArgs(tree)
    } else emptyList()
  args.addAll(relocating)
  ```
  - `relocating` 为空时不得加入任何重定向参数（保持旧行为：旧 model 未重定向的工程继续写工程目录，直到下一次同步）。
  - `--no-watch-fs` 与 `--project-cache-dir` 已在 `gradleArgs` 中；若 `BuildPreferences`/其他参数未来加 `--watch-fs`，调用 `withoutWatchConflict(args)` 包一层（目前 ACS 没有 `--watch-fs`，但保留该函数与测试）。
  - **Slim 冲突**：`ToolingConnection.executeTasks(tasks, arguments)` 的 `arguments` 来自 `SlimBuildRequest`（含 `--project-cache-dir`）。在 `executeTasks` 记录 `pendingTaskArguments = arguments`，`getBuildArguments()` 若发现 `pendingTaskArguments` 含 `--project-cache-dir` 或 `-Pacs.slim.request=`，则用去掉 `--project-cache-dir` 的版本（或整体跳过重定向，见 §4.1.6）。
- 注意：`ToolingConnection` 类注释的「不得触碰 `ProjectManagerImpl`」硬边界（`ToolingConnection.kt:60-62`）针对的是编辑器全局单例的**写**与事件；这里读取 `getWorkspaceFor(projectPath)` 是按路径查只读会话表，不写全局、不发事件，符合边界（需在实现时确认 `ProjectManagerImpl.getInstance()` 在后台/无会话时不抛异常：`getWorkspaceFor` 用 `sessions.find(projectDir)`，见 `ProjectManagerImpl.kt:117-121`；若 `ProjectManagerImpl.getInstance()` 未初始化，需 try/catch 返回 null）。

**E. 同步成功记录**
- `ACS:core/app/.../activities/editor/ProjectHandlerActivity.kt` 的 `onProjectInitialized(result, projectPath)` 成功路径（`manager.setupProject(...)` 之后、`targetSession.projectInitialized = true` 附近，`ProjectHandlerActivity.kt:670-690`）：若本次为同步（`result.isSuccessful` 且 `onProjectInitialized` 只在 sync 路径调用），调用
  ```kotlin
  BuildOutputLocation.recordRelocatingSync(BuildOutputLocation.treeFor(noBackupFilesDir, File(projectPath)))
  ```
  - 失败/取消不记录（与 CoGo 一致，`ProjectHandlerActivity.kt:1905-1909`）。

**F. 同步引导（旧工程迁移）**
- 在 `ProjectHandlerActivity` 增加 `reconcileBuildOutputSyncOffer()`（移植 `CoGo:ProjectHandlerActivity.kt:1325-1366`）：
  - 在 `postProjectInit(true, null)` 之后（或 `BaseEditorActivity.onResume` 的 editor 部分，`BaseEditorActivity.kt:1133-1188`）调用；
  - 用现有 `notifySyncNeeded` 机制（`ProjectHandlerActivity.kt:248-270`）但需要支持自定义文案/按钮（扩展 `notifySyncNeeded` 或新增 `notifySyncNeeded(message, onConfirm)`，参考 CoGo 的 `notifySyncNeeded(onConfirm, message, dismissText)`）；文案新增到 `core/resources` 字符串（如 `msg_sync_build_output_relocate`、`btn_not_now`、`msg_sync_build_output_deferred`、`msg_old_build_output_removed`）；
  - `buildService.isBuildInProgress` 时延后（可先不实现 `buildSlotBusy` StateFlow，改用 `notifySyncNeeded` 已有 guard + 下次 onResume 重试；若要做完整等价，需在 `GradleBuildService` 暴露 `StateFlow<Boolean>` 或复用 `isBuildInProgress` 轮询）。
- 旧产物清理：在 `postProjectInit(true, ...)` 后调用 `removeOldBuildOutput()`（移植 `CoGo:ProjectHandlerActivity.kt:1373-1395`），条件 `modelRelocated == true`；ACS 无 Quick Build 会话概念，去掉该判断；`OldBuildOutput.removeOnce(tree, workspace.projectDir, projectDirs, buildDirs)`。
- 删除项目：`MainFragment.deleteProject`（`MainFragment.kt:804-835`）在 `project.deleteRecursively()` 成功后调用 `BuildOutputLocation.removeTreesOf(noBackupFilesDir, project)`（用 `requireContext().noBackupFilesDir` 或 `applicationContext`）。
- 启动清扫：`IDEApplication.onCreate`（`IDEApplication.kt:177-250`）新增后台线程（同 `legacy-migration` 模式）：
  ```kotlin
  Thread({
    runCatching { BuildOutputLocation.sweep(noBackupFilesDir) }
      .onSuccess { if (it > 0) log.info("Swept {} orphaned build output tree(s)", it) }
      .onFailure { log.warn("Build output sweep failed", it) }
  }, "gradle-build-sweep").start()
  ```

**G. 旧产物清理 `OldBuildOutput`**
- 新文件 `ACS:core/app/src/main/java/com/tom/rv2ide/services/builder/OldBuildOutput.kt`，逐方法移植 `CoGo:OldBuildOutput.kt:14-91`。
- `DeleteWithoutFollowingLinks`（`CoGo:app/.../services/builder/DeleteWithoutFollowingLinks.kt`）一并移植到 `com.tom.rv2ide.services.builder`（`BuildOutputLocation.deleteTree` 与 `OldBuildOutput` 依赖）。

**H. 构建结果 metrics（可选）**
- `RelocatedBuilds` 可移植到 `core/app`，用于日志/AI 诊断（ACS 无 analytics 模块，可只记日志或省略）。若省略，则 `BuildOutputLocation.isRelocating(args)` 单测即可。**建议保留**（供将来诊断与验收日志用），不引入新依赖。

**I. 不改的部分**
- 不把重定向写入 `GradleMirror.installGlobalInitScript()` 的 `init.d`（`IDEApplication.kt:227-230`），避免终端 `./gradlew` 被重定向（CoGo 语义：`ARCHITECTURE.md:75`）。
- 不修改用户工程文件。
- 不改变 `assistant/app`（不使用 GradleBuildService/ToolingConnection，无需接入）。

#### 4.1.4 预期收益
- 将每个用户工程在 `/sdcard`（FUSE）上的 `build/`、`.gradle/`、`.kotlin/` 写入迁移到 `/data`（app 私有 f2fs/ext4），按 CoGo 实测「warm builds up to about twice as fast on the devices measured」（`BuildOutputLocation.kt:21-24` 注释）。ACS 黑鲨（Android 10）与 PJA110 同样是 `/sdcard` FUSE 路径，预期 warm 构建耗时明显下降（具体倍数需在 P0 基线后实测，【不确定】）。
- 减少 FUSE 上大文件（dex、jar、merged resources）写入/扫描，间接降低构建 OOM/IO 抖动与 `--project-cache-dir` 文件锁问题。
- 删除项目/卸载前可清理产物，释放共享存储。

#### 4.1.5 风险与兼容性
1. **旧工程 model 不一致**：已有项目首次升级后 model 仍指向 `<project>/build`；按 CoGo 语义必须等到下一次 sync 才迁移。**禁止**对未重定向的 model 强制重定向（会导致 IDE 读不到产物）。必须完整实现 `syncPending` 引导 banner（否则用户需手动点 Sync 才迁移，体验不完整）。
2. **`--project-cache-dir` 与 Slim 请求冲突**：`SlimBuildRequest.kt:72-88` 自带 `--project-cache-dir`；若连接级参数也加，Gradle 可能报重复参数或使 slim 的隔离失效。必须在 `getBuildArguments()` 中检测调用方参数并去重（§4.1.3-D）。验收必须覆盖「精简打包」路径。
3. **`--project-cache-dir` 与文件系统监听互斥**：若用户工程 `gradle.properties` 设 `org.gradle.vfs.watch=true`，需 `--no-watch-fs` 覆盖（已包含）；若未来加入 `--watch-fs`，用 `withoutWatchConflict`。Android 上 Gradle 原生 file-events 库本就加载不了（`CoGo:BuildOutputLocation.kt:67-69`），移除无害。
4. **init script 依赖 Groovy 侧 hash 与 app 侧一致**：两处算法必须严格同源（`BuildOutputRedirect.kt:23-27` 已提醒长度常量要一起改）。用固定测试向量 + Gradle TestKit（或 `gradlew` 实测）锁定；不要只测 Kotlin 侧。
5. **`included build` / `buildSrc`**：`-P` 不传给 included build，init script 必须从 `rootBuild.startParameter.projectProperties` 读；嵌套构建需独立 key，否则 `buildSrc` 与主构建的 `:` 工程会冲突。CoGo 有 TestKit 用例（`AndroidIDEInitScriptPluginTest.kt:118-140`），ACS 也应补。
6. **`modelRelocated` 读多会话**：ACS 多标签页，必须用 `getWorkspaceFor(projectDir)` 而不是活跃 `workspace`；`ProjectHandlerActivity` 回调已带 `projectPath`，注意不要在回调里用 `manager.workspace`（活跃会话可能已切换，见 `ProjectHandlerActivity.kt:605-640` 的注释）。
7. **后台连接**：`BackgroundBuildManager` 的连接没有 `noBackupFilesDir` 参数（需传入）；后台项目可能未在会话表里（`getWorkspaceFor` 返回 null）→ 构建不重定向，符合「无 model 不重定向」语义。
8. **`prepare` 失败**：目录不可写（存储满、权限）时不能崩；`syncArgs` 返回空 → 回退工程目录；`log.warn`。
9. **符号链接**：删除 tree / 旧 build 时不能跟随符号链接（`DeleteWithoutFollowingLinks` + `OldBuildOutput.find` canonical 检查）。
10. **`androidide.init.gradle` 未注入**：不要误以为现有 `AndroidIDEInitScriptPlugin` 会生效；本方案独立注入新 init script。若将来决定统一走 Kotlin 插件（§4.1.6），需先把 `GenerateInitScriptTask` 的 Maven 坐标改成随包 jar 并接入 `--init-script`。
11. **`BuildInfo`/model 读产物路径**：ACS 的 `AndroidProjectImpl`/`GradleProjectImpl`/`JavaProjectImpl` 已从 model 的 `buildDir` 读产物（`tooling/impl/.../AndroidProjectImpl.kt:157`、`GradleProjectImpl.kt:40`、`JavaProjectImpl.kt:115`），满足 CoGo「从 model 读，不硬编码 `<project>/build`」的前提；但需 grep 确认 `core/app` 中无硬编码 `<project>/build` 读取（实施时检查，如 `SlimBuildReport`/`APK` 查找逻辑）。

#### 4.1.6 可选替代：走 Kotlin 插件（不推荐作为首选）
- 若希望与 CoGo 结构完全一致：把 `BuildOutputRedirect.kt` 放入 `ACS:tooling/plugin`，修改 `GenerateInitScriptTask.kt:57-68` 用 `flatDir` + 随包 `androidide-plugin.jar`（参考 CoGo `GenerateInitScriptTask.kt:78-98`），并把 `Environment.INIT_SCRIPT` 加入 `ToolingConnection.getBuildArguments()` 的 init script 列表。
- 代价：`AndroidIDEInitScriptPlugin.apply` 还会注入仓库、应用 `com.tom.rv2ide` 插件到所有子工程（`ACS:tooling/plugin/.../AndroidIDEInitScriptPlugin.kt:44-75`），可能与现有 mirror/compat init script 的仓库顺序冲突、触发网络解析；且 `AndroidIDEAssetsPlugin` 需把插件 jar 打进 APK（`core/app` 构建链改动）。**建议保留为后续统一化选项，本期用自包含 Groovy init script。**

#### 4.1.7 验证方法
- 单元测试（`core/app/src/test/.../services/builder/`，JUnit4，ACS 已有 `testImplementation(libs.tests.junit)`）：
  - `ProjectStorageKey`/`BuildOutputRedirect` 等价算法测试向量（含 `:`, `:app`, `:core:ui`, 含空格/非 ASCII 名称、嵌套构建同名不同路径）。
  - `BuildOutputLocationTest`（移植 CoGo 用例：参数顺序、`prepare` 失败、`modelRelocated` 多工程、`syncCanRelocate`、`sweep` 不跟随 symlink、删除只删本工程）。
  - `withoutWatchConflict`、slim 去重逻辑。
- Gradle 集成测试：用 `gradlew --init-script <acs-build-output.init.gradle> -Pacs.build.outputDir=<tmp> help` 检查 `Build directory of project ... relocated to ...` 日志（参考 `CoGo:AndroidIDEInitScriptPluginTest.kt:86-140`；可在 `tooling/plugin` 的 TestKit 或临时脚本里做）。
- 实机（黑鲨 `9c18cb30`）：
  1. 新建/打开工程 → 观察 `adb shell ls /data/data/dev.acs.ide/no_backup/gradle-build/` 出现 `<projectKey>/main/...`、`project-cache`、`kotlin`、`project-path`；
  2. 检查工程目录下 `build/` 不再增长（旧工程首次同步后 `old-output-removed` 出现，旧 `build/` 被删）；
  3. 断网/清 cache 后重新 sync → 构建成功；
  4. 终端 `./gradlew help` 仍写工程目录（不重定向）；
  5. 删除工程 → tree 被删；启动时残留 tree 被 sweep；
  6. 精简打包（slim）构建仍成功，不出现重复 `--project-cache-dir` 报错；
  7. 日志中出现 `recordRelocatingSync`/`relocated` 相关记录（按「日志触发为准」验收）。
- 性能：P0 记录同一工程「warm 增量构建（改一个 Kotlin 文件）」「冷 sync」耗时（3 次中位数），P1 后对比；记录 `/sdcard` 与 `/data` 写入量。

---

### 4.2 项 2：原生库压缩与 APK 重压缩（ADFA-2306 / 4729）

#### 4.2.1 源码事实（CoGo）
- `app/build.gradle.kts:217-222`：`packaging { jniLibs { useLegacyPackaging = true } }`，注释：所有 variant 让 `.so` deflate 压缩并在安装时解压到 `nativeLibraryDir`；AGP 9 拒绝 manifest 的 `extractNativeLibs`。
- `ARCHITECTURE.md:127`：~5.9 MB 节省；`libtree-sitter-kotlin.so` 4.18MB→339kB；`recompressApk` 的 no-compress 列表不能含 `"so"`（ADFA-2306 修 release，ADFA-4729 修 CI debug）。
- `app/build.gradle.kts:1122-1151`：`noCompress` 集合；`noCompressDebug = noCompress - "jar" - "so"`、`noCompressRelease = noCompress - "so"`；注释说明 debug 的 jar 用 deflate（~75% 缩小），release 的 jar 保持 STORED（`tooling-api-all.jar` 以 `.jar.br` 分发）。
- `recompressApk`（`:1077-1272`）：`assembleV8Release`/`assembleV7Release` `finalizedBy("recompressApk")`；debug 仅 `isCiCd`（`GITHUB_ACTIONS=true`）才挂（`:1186-1226`，注释：本地 debug 不挂是为了配置缓存可序列化）；`advzip` 仅 release 或 `-Padvzip`（`:1247-1259`）；`recompressZip` 对扩展名 ∈ noCompressExtensions 的条目强制 STORED，其余用 advzip/`Deflater(BEST_COMPRESSION)`；`RawZipWriter` 写零时间戳、STORED 4 字节对齐；`signApk` 用 `apksigner` v2+v3 重新签名。
- `app/build.gradle.kts:137-140`：`androidResources.noCompress.add("tflite")`（另有 AAPT2 `noCompress` 仅此一项）。

#### 4.2.2 ACS 现状（源码事实 + 实测）
- `ACS:.../AndroidModuleConf.kt:154-156`：`if (project.plugins.hasPlugin("com.tom.rv2ide.core-app")) { android.packagingOptions.jniLibs.useLegacyPackaging = true ... }`。`core/app` 应用了 `com.tom.rv2ide.core-app`（`ACS:core/app/build.gradle.kts:33`），所以主 app 已启用。
- `ACS:assistant/app/build.gradle.kts:98-110`：显式 `packaging.jniLibs.useLegacyPackaging = true`（注释解释 library 模块设置无效）；`sandbox/twoyi/app/build.gradle.kts:38` 同样。
- `ACS:termux/application/build.gradle.kts:40`、`termux/emulator/build.gradle.kts:28`、`termux/shared/build.gradle.kts:28` 也设了 `useLegacyPackaging = true`，但它们是 library（对最终 APK 无影响；`assistant/termux/build.gradle.kts:58-66` 注释已记录此坑）。
- `ACS:core/app/src/main/AndroidManifest.xml:50` 仍有 `android:extractNativeLibs="true"`（与 DSL 并存；AGP 9.2.0 当前可构建；CoGo 注释称 AGP 9 拒绝该 manifest 属性，【不确定】9.3.1 是否会报错，升级时需验证）。
- 实测现有 APK（只读 zip 检查）：
  - `core/app/build/outputs/apk/debug/android-acs-arm64-v8a-debug-1.0.0+gh.r04-local.apk`：36 个 `.so`，`compress_type=8`（DEFLATE），例如 `lib/arm64-v8a/libaapt2_37.so` 5,945,936 → 2,691,151；`libmlkit_google_ocr_pipeline.so` 11,064,544 → 4,689,888。
  - release APK（r02）：22 个 `.so`，同样 DEFLATE；`libtermux-bootstrap.so` 30,971,872 → 30,181,474（本身不可压）。
  - 结论：**ACS 主 app 已经获得 `.so` deflate 的收益**（因为 `useLegacyPackaging=true` + 无 recompress 步骤把 `so` 改回 STORED）。
- ACS 无 `recompressApk`/`advzip`/`noCompress`；`core/app/build.gradle.kts:141-169` 只有 `androidResources.generateLocaleConfig` 与 stable IDs；`packaging` 只有 resources excludes/pickFirsts 与 `jniLibs.keepDebugSymbols`（`:201-227`）。
- ACS 签名配置 `signingConfigs.custom`（env 驱动，`core/app/build.gradle.kts:118-139`）；CI `asm_build.yml` 用 `assembleDebug`/`assembleRelease`（`:108` 注释等）。

#### 4.2.3 设计
**结论：不重复做 `useLegacyPackaging`（已生效），只补「recompress 后处理 + 守护」；是否启用 advzip 后处理按收益/风险决定。**

1. **守护测试（必做，低成本）**
   - 新增一个 CI/本地可运行的检查脚本（或 Gradle task，如 `:core:app:verifyApkPackaging`）：
     - 用 Python `zipfile`/`apkanalyzer` 检查目标 APK 中 `lib/*/*.so` 的 `compress_type == 8`（DEFLATE）；
     - 断言 `AndroidManifest.xml` 的 `extractNativeLibs` 为 true（二进制 XML 需用 `aapt2 dump xmltree` 或直接检查 `zipinfo` + 现有安装后 `nativeLibraryDir` 实测）；
     - 若未来新增 recompress，断言 `noCompress` 不含 `"so"`。
   - 也可作为 `core/app` 的 JVM 单测（读取已构建 APK 路径由 property 传入，未构建则 skip）或 `tools/` 脚本；优先简单脚本 + CI 步骤（`asm_build.yml` 构建后检查）。
2. **`recompressApk` 移植（可选，建议 P2 评估后决定）**
   - 新任务放在 `ACS:core/app/build.gradle.kts`（与 CoGo 同构），但注意 ACS 的产物路径/命名由 `applicationVariants.all` 决定（`core/app/build.gradle.kts:229-277`），不是 CoGo 的 `outputs/apk/v8/release`；实现时应遍历 `layout.buildDirectory.dir("outputs/apk/<buildType>")` 下匹配 `android-acs-<abi>*<buildType>*.apk` 的文件，或直接对 `package<Variant>` 输出文件操作（更稳）。
   - `noCompress` 列表建议从 CoGo 移植但按 ACS 实际资产裁剪：`ogg/mp3/mp4/zip/jar/ttf/otf/br/tflite/binarypb/bincfg/conv_model/lstm_model`（**不含 `so`**）。ACS 的 `.br` 资产（`assets/release/common/.../*.br`）需保持 STORED（已压缩）；`.jar` 在 ACS 的 debug/release 都建议 deflate（ACS 没有 CoGo 的 `.jar.br` 分发模型；需确认 `assets` 内 `tooling-api-all.jar` 是否压缩存放——CoGo release 保持 jar STORED 是因为它用 `.jar.br`，ACS 若没有 `.jar.br` 则可 deflate）。**这是与 CoGo 的差异，不要照抄 `noCompressRelease = noCompress - "so"` 的 jar 处理**，需按 ACS 资产清单确认。
   - `advzip`：仅 release 启用，找不到可执行文件回退 `Deflater(BEST_COMPRESSION)`；参考 CoGo `:1247-1259`（release 收益 ~2MB，debug 上 200-300s 不划算）。
   - `signApk`：ACS 必须用与当前 `custom` signingConfig 一致的 keystore（`SIGNING_STORE_FILE`/`SIGNING_STORE_PASSWORD`/`SIGNING_KEY_PASSWORD`/`SIGNING_KEY_ALIAS`，`core/app/build.gradle.kts:118-139`），调用 `apksigner`（Windows `apksigner.bat`，路径从 `androidComponents.sdkComponents.sdkDirectory` 或 `Environment.ANDROID_HOME` 取）。**风险**：若 CI/本地环境无 `apksigner` 或密码未设，任务会失败；必须与现有发布脚本/CI 签名流程兼容（`asm_build.yml` 使用 Secrets，`publish-release.ps1` 使用环境变量）。建议仅在 `-Pacs.recompress=true` 或 CI release 时启用，默认不改变现有构建行为。
   - 若不想引入重签风险，**最小方案**：只加守护测试，不移植 recompressApk（ACS 当前 `.so` 已压缩；额外 2MB 收益有限）。**推荐先做最小方案**，把 recompress 作为独立可选项（阶段 2b）。
3. **`useLegacyPackaging` 作用域补全**
   - 当前仅 `core-app` 标记模块 + `assistant/app` + `sandbox/twoyi/app` 显式设置；`core/app` 主 app 已覆盖。检查未来新增的 application 模块（目前只有 `core/app`、`assistant/app`、`sandbox/twoyi/app`）——建议在 `AndroidModuleConf` 中对所有 `com.android.application` 统一设 `useLegacyPackaging = true`（在 `configureAndroidModule` 的 `if (isAppModule)` 分支），避免新 app 模块遗漏；library 模块不要设（无效）。
   - 注意 `android.packagingOptions` 在 AGP 9.2.0 仍可用（`AndroidModuleConf.kt:155-156` 注释实测）；若升 AGP 9.3.1 改用 `android.packaging.jniLibs.useLegacyPackaging`（与 CoGo `app/build.gradle.kts:217-222` 一致）。
4. **`extractNativeLibs` manifest 属性**
   - 当前 `core/app/src/main/AndroidManifest.xml:50` 保留；在 AGP 9.2.0 可构建且 APK 的 `.so` 已 DEFLATE（说明 `useLegacyPackaging` 生效）。升级 AGP 9.3.1 时验证是否报错；若报错则删除该属性（由 DSL 生成 manifest 属性）。【不确定】

#### 4.2.4 预期收益
- 主 app 已获得 `.so` deflate 收益（实测约：`libaapt2_37.so` 省 3.25MB、`libmlkit_google_ocr_pipeline.so` 省 6.37MB、`libaapt2.so` 省 2.55MB 等；总节省需按 APK 全部 `.so` 汇总，CoGo 为 ~5.9MB）。**没有可再省的「未压缩 .so」**。
- 若启用 `recompressApk` + advzip：release APK 再省约 2MB（CoGo 实测，ADFA-1167）；debug 不启用 advzip。
- 守护测试防止回归（例如未来加 `noCompress` 或改 `useLegacyPackaging` 时静默变大）。

#### 4.2.5 风险与兼容性
- **重复压缩/重签风险**：`recompressApk` 必须保留 v2/v3 签名；重签后需 `apksigner verify --print-certs` 比对证书（ACS CLAUDE.md 要求）。
- **`noCompress` 列表误含 `so`**：CoGo 的 ADFA-2306/4729 教训；守护测试必须断言。
- **advzip 依赖**：本机/CI 不一定有 `advzip`；必须回退到 `Deflater` 且不改变产物可用性。
- **配置缓存**：CoGo 注释（`app/build.gradle.kts:1187-1189`）说明本地 debug 不挂 recompress 是为了配置缓存；ACS 未启用配置缓存（`gradle.properties:62` 注释掉），但仍应避免在 `doLast` 里捕获 `Project`。
- **`noCompress` 与资产类型**：ACS 的 `.br` 资产必须 STORED；不要照抄 CoGo 对 jar 的 release 策略（ACS 无 `.jar.br` 分发假设，需核对 `assets/`）。
- **AGP 9.3.1**：`extractNativeLibs` manifest 属性与 `packagingOptions` 弃用（见 §4.5）。

#### 4.2.6 验证方法
- 只读脚本对构建出的 debug/release APK 检查：`lib/*/*.so` 全部 `compress_type == 8`；`AndroidManifest` `extractNativeLibs=true`；若启用 recompress，再检查 no-compress 扩展名条目为 STORED。
- 实机安装后 `adb shell ls -l /data/app/.../lib/arm64/` 存在 `libaapt2_37.so`/`libproot.so` 等且可执行（`run-as` 或 `adb shell` 检查 `nativeLibraryDir`）。
- 若启用 recompress：`apksigner verify --print-certs` 证书与 `D:/android/keys/acs-debug-signing.jks`（本机）或 CI 密钥一致；覆盖安装 `adb install -r -d` 成功。
- 对比 APK 大小（启用/关闭 recompress 各一次）。

---

### 4.3 项 3：AGP 9 legacy-kapt 资源补丁（KaptResourcesConf）

#### 4.3.1 源码事实（CoGo）
- `CoGo:composite-builds/build-logic/plugins/.../conf/KaptResourcesConf.kt:25-51`：`plugins.withId("com.android.legacy-kapt")` 时，为每个 variant 注册 `collect<Variant>KaptResources`，输入 `kapt<Variant>Kotlin` 的 `classesDir`（`BaseKapt`），输出目录登记为 `variant.sources.resources.addGeneratedSourceDirectory(...)`。
- `CollectKaptResourcesTask.kt:32-61`：`@CacheableTask`；`fileSystemOperations.sync { from(kaptClassesDirectory); exclude("**/*.class"); into(resourcesDirectory) }`。
- `ARCHITECTURE.md:121`：AGP 9 内置 Kotlin 下 Android 模块不 apply `kotlin-android`；用 kapt 的模块 apply `com.android.legacy-kapt`；legacy kapt 不打包 annotation processor 写的资源，缺 `KaptResourcesConf` 会让所有 `@AutoService` provider 的 `META-INF/services` 在 APK 缺失。
- 调用点：`AndroidModuleConf.kt:166` `packageKaptGeneratedResources()`。

#### 4.3.2 ACS 现状（源码事实）
- ACS 使用 `kotlin-android` + `kotlin-kapt`，并设 `android.builtInKotlin=false` + `android.newDsl=false`（`ACS:gradle.properties:57-58`）；**不**使用 `com.android.legacy-kapt`。
- 实测 ACS 已构建 APK（debug r04 / release r02）包含 **33 个 `META-INF/services/*`** 条目，包括 `com.tom.rv2ide.lookup.Lookup`、`com.tom.rv2ide.actions.ActionsRegistry`、`com.tom.rv2ide.projects.IProjectManager`、`com.tom.rv2ide.app.configuration.*` 等（`core/app/build/intermediates/classes/*/transform*ClassesWithAsm/dirs/META-INF/services/` 也可见）。说明当前 KGP kapt 生成的资源**会被 AGP 打包**，不存在 CoGo 的问题。
- ACS kapt 模块清单（`grep`）：13 个 `kotlin-kapt` 模块 + `annotation/processors-ksp`（`kotlin("kapt")`）；每个都显式声明了 `kapt(...)`（无「有插件无声明」模块）。
- 若将来按 `ACS:gradle.properties:53-56` 注释做 kapt→KSP / built-in Kotlin 迁移：届时使用 `com.android.legacy-kapt` 会复现 CoGo 问题，需要本补丁。

#### 4.3.3 设计
**结论：当前不移植为启用代码；移植为「条件就绪资产 + 回归守护」。**

1. **回归守护（必做，P3）**
   - 在 CI 的 APK 构建后增加检查：APK 内必须存在至少 N 个 `META-INF/services/com.tom.rv2ide.*` 条目（例如 `com.tom.rv2ide.lookup.Lookup`、`com.tom.rv2ide.projects.IProjectManager`、`com.tom.rv2ide.actions.ActionsRegistry`），否则失败。可用 `tools/verify-apk-packaging.py`（新脚本，只读检查 zip）或在 `asm_build.yml` 加 `python3 -c ...` 步骤。
   - 若未来迁移到 built-in Kotlin，此检查会立刻暴露问题。
2. **条件移植（预留，P3b / 迁移时启用）**
   - 在 `ACS:composite-builds/build-logic/plugins/src/main/java/com/tom/rv2ide/plugins/conf/KaptResourcesConf.kt` 增加等价文件：
     ```kotlin
     fun Project.packageKaptGeneratedResources() {
       plugins.withId("com.android.legacy-kapt") { ... }
     }
     ```
   - 新增 `ACS:.../plugins/tasks/CollectKaptResourcesTask.kt`（逐行移植 `CoGo:CollectKaptResourcesTask.kt`，包名 `com.tom.rv2ide.plugins.tasks`）。
   - 在 `ACS:.../AndroidModuleConf.kt:152`（`configureCoreLibDesugaring` 之后）调用 `packageKaptGeneratedResources()`。
   - **当前即使加入也因 `plugins.withId("com.android.legacy-kapt")` 永不触发而无副作用**；可先合入（作为迁移预备）或等迁移时再合入——建议**等迁移时再合入**，避免死代码（见「禁止半成品」原则）。
3. **不需要修改**：`core/app` 的 kapt 配置（`kapt { arguments { arg("eventBusIndex", ...) } }`，`core/app/build.gradle.kts:280`）与 `libs.google.auto.service` 处理器声明保持。

#### 4.3.4 预期收益
- 当前：无直接构建性能收益；避免未来迁移 built-in Kotlin 时出现「所有 `@AutoService` 实现运行期消失」的大面积回归（CoGo 的原始 bug）。
- 回归守护防止现有 `META-INF/services` 打包被无意破坏。

#### 4.3.5 风险与兼容性
- **不要提前改 `kotlin-kapt` → `com.android.legacy-kapt`**：ACS 的 `android.builtInKotlin=false` 下 `com.android.legacy-kapt` 不适用/行为不同；迁移是独立大工程（见 CLAUDE.md）。
- `CollectKaptResourcesTask` 若在 `kotlin-kapt` 下被误启用，会与现有资源处理重复；用 `plugins.withId("com.android.legacy-kapt")` 条件隔离。
- 任务 `@CacheableTask` 的输入路径敏感度需保持 `RELATIVE`（CoGo 同）。

#### 4.3.6 验证方法
- 当前：对构建出的 APK 运行守护检查，确认 33 个 `META-INF/services/*` 存在；单测（`core/app` 或脚本）可读 `zipfile` 断言。
- 未来迁移后：对比迁移前后 APK 的 `META-INF/services` 列表；在设备上触发 `Lookup` 服务加载（如打开设置页/项目初始化日志）确认无 `ServiceConfigurationError`。

---

### 4.4 项 4：ABI 分包（v7/v8 product flavors）

#### 4.4.1 源码事实（CoGo）
- `AndroidModuleConf.kt:51`：`flavorsAbis = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2)`；`:70-71`：`modulesWithoutAbiFlavors = setOf(":plugin-api", ":subprojects:sqlite-js", ":subprojects:sqlite-debugger")`。
- `:179-202`：除排除模块外，`android.flavorDimensions += "abi"`；`v7`（armeabi-v7a）、`v8`（arm64-v8a，`isDefault=true`，注释 ADFA-4017）。
- `:286-333` `configureAppModule()`：`versionCode = 10 * projectVersionCode + verCodeIncrement`（`:301`）；APK 名 `CodeOnTheGo-<flavor>-<buildType>-MMdd-HHmm.apk`（`:305-309`）；`hasBundledAssets(variant)` 时把 `assets/release/common` 与 `assets/release/<flavor>` 加入 assets 源（`:312-330`）。
- `:168-177`：非 `:app` 模块 `defaultConfig.ndk.abiFilters += flavorsAbis.keys`（库仍单 AAR 含双 ABI）。
- `:204-207`：`instrumentation` build type（`initWith(debug)`）。
- `ARCHITECTURE.md:122`：没有 flavorless variant，任务 `assembleV8Debug`/`assembleV7Release` 等。
- ADR 0005（`CoGo:docs/adr/0005-per-abi-product-flavors.md`）：选择 product flavors 而非 splits 的原因是 per-ABI 需要**不同制品**（llama AAR、`assets/release/v7|v8`）；明确拒绝了 Gradle ABI splits 与 universal APK。

#### 4.4.2 ACS 现状（源码事实）
- `ACS:.../AndroidModuleConf.kt:43`：`flavorsAbis = mapOf("arm64-v8a" to 0, "armeabi-v7a" to 0)`（版本增量均为 0）。
- `:154-163`：仅当模块应用 `com.tom.rv2ide.core-app` 时：
  ```kotlin
  android.packagingOptions.jniLibs.useLegacyPackaging = true
  android.splits.abi.apply { reset(); isEnable = true; isUniversalApk = false; include("arm64-v8a", "armeabi-v7a") }
  ```
- `:165-190`：`onVariants` 要求每个 output 必须有 ABI filter，否则抛 `IllegalStateException`；`output.versionCode.set(projectVersionCode + verCodeIncr)`（两 ABI 同值）。
- `:191-196`：非 core-app 模块 `defaultConfig.ndk.abiFilters` 双 ABI。
- `ACS:core/app/build.gradle.kts:229-277`：`applicationVariants.all` 按 ABI 命名 `android-acs-<abi>[-cn]-<versionName>.apk`，缺 ABI filter 抛异常。
- `ACS:updater.json:5-17`：`armeabi-v7a` 与 `arm64-v8a` 两个 variant 的 `versionCode` 相同（1055），`versionName` 相同；应用内更新按 `versionCode` 比较。
- CI/脚本调用：`./gradlew :core:app:assembleDebug`、`:core:app:assembleRelease`、根 `assembleDebug`（`ACS:CLAUDE.md:212,220`；`ACS:.github/workflows/asm_build.yml`；`ACS:tools/publish-release.ps1:210,224`）。
- ACS 无 per-ABI 依赖差异（`core/app/build.gradle.kts` 的依赖不按 ABI 分；assets 也无 `assets/release/v7|v8` 结构；`libtermux-bootstrap.so` 等在 `termux/application/src/main/jniLibs/<abi>` 由 AGP 按 ABI 自动裁剪）。
- `ACS:assistant/app`、`sandbox/twoyi/app` 为 application 模块但未用 core-app 标记；`assistant/app` 无 splits（默认含所有 ABI 的依赖，但依赖里 proot/termux 的 jniLibs 会按设备支持? 需确认；当前独立助手仅实验性）。

#### 4.4.3 设计
**结论：不迁移到 product flavors；保留 `splits.abi`。仅吸收 CoGo 的两个不变量/改进点：**

1. **不变量记录（文档 + 注释）**：在 `AndroidModuleConf.kt` 注释中明确「ACS 用 splits 而非 flavors」及理由（单 AAR 双 ABI 降低构建矩阵；`updater.json` 单 versionCode；无 per-ABI 制品差异）。与 CoGo ADR 0005 的差异原因留档（可在 07b 的 ADR 目录新增一条，或在本文件注释）。
2. **版本号策略**：ACS 两 ABI 的 `versionCode` 相同是**有意**的（`updater.json` 单一 versionCode；设备按 ABI 选择对应 APK）。**不要**照搬 CoGo 的 `10*versionCode + 1/2`，否则：
   - `updater.json` 必须改成每 ABI 不同 versionCode，应用内更新比较逻辑需改；
   - 两个 ABI 的 versionCode 不同会让「切换 ABI 的设备」出现降级/升级误判。
   - 若未来确需区分（例如防止 v8 装到仅支持 v7 的设备），应在 `updater.json` 与 `TomIDEUpdater` 一起改，不在本次范围。
3. **可选小改进**：`splits.abi` 只对 `core-app` 生效；`assistant/app`/`sandbox/twoyi` 若将来要分 ABI，可考虑在 `AndroidModuleConf` 中对所有 application 模块统一开启 splits（`isUniversalApk=false`），但需确认 `assistant/app` 的发布/安装流程；本期不动。
4. **不做的事**：不引入 `flavorDimensions`/`productFlavors`；不改变 `assembleDebug`/`assembleRelease` 任务名；不引入 `assets/release/v7|v8`；不增加 `hasBundledAssets` 分支。

#### 4.4.4 预期收益
- 避免一次高风险的大迁移（约 80 个模块变体翻倍、CI 时间翻倍、所有脚本/文档/测试任务名改动、`updater.json` 模型改动）；保留 ACS 现有单 AAR 双 ABI 的构建速度优势。

#### 4.4.5 风险与兼容性
- 若未来 ACS 出现 per-ABI 不同依赖/资产（例如某 ABI 专用原生库或 asset），需重新评估：届时可采用 CoGo 的 `productFlavors` + `hasBundledAssets` 方案（`AndroidModuleConf.kt:286-333`），并同步改 `updater.json`/CI。
- `assistant/app` 目前无 splits：若其打包体积/ABI 成为问题，单独处理（不属于本项）。
- `core/app` 的 `applicationVariants.all` 在 AGP 9.2.0 仍可用（当前构建产物验证）；AGP 9.3.1 升级时需复测（见 §4.5）。

#### 4.4.6 验证方法
- 现有构建：`:core:app:assembleDebug` 产出 `android-acs-arm64-v8a-...apk` 与 `android-acs-armeabi-v7a-...apk` 两个 APK（当前已实测存在）。
- 检查 APK 的 `lib/` 只含单一 ABI 目录；`updater.json` 的 versionCode 与 APK `versionCode` 一致（`aapt dump badging` 或 `apkanalyzer manifest version-code`）。
- 文档检查：`CLAUDE.md` 与 CI 中的 `assembleDebug/assembleRelease` 任务名无需改。

---

### 4.5 项 5：工具链与 build-logic

#### 4.5.1 源码事实（CoGo）
- `CoGo:gradle/libs.versions.toml:3-4,17,23,39`：`agp=9.3.1`、`agp-tooling=9.3.1`、`gradle-tooling=8.6`、`kotlin=2.3.21`、`ksp=2.3.14`；`:333-335` `tooling-agp`/`tooling-builderModel` 用 `agp-tooling`；`:342` `android-gradle-plugin` 用 `agp`；`:359-366` 插件别名（`android-legacy-kapt`、`kotlin-kapt` 等）。
- `CoGo:ARCHITECTURE.md:121`：AGP 9.3.1 + Gradle 9.6.1 + Kotlin 2.3.21 + KSP 2.3.14；JDK 21；AGP 9.3.1 lint 调 JDK 21 API（JDK 17 会在 `extractV8ReleaseAnnotations` 等任务失败）；AGP 9 内置 Kotlin（Android 模块不 apply `kotlin-android`）；kapt 用 `com.android.legacy-kapt`；`KaptResourcesConf`；`agp` 与 `agp-tooling` 分离（`AGP_VERSION_LATEST` 是随包给用户工程用的 `agp-tooling` / harvested `localMvnRepository`）。
- `CoGo:ARCHITECTURE.md:123`：`COMPILE_SDK=36`、`MIN_SDK=28`、`TARGET_SDK=28`（**W^X**：更高 target 强制 W^X，阻止执行 app 可写目录中的代码，对在设备上编译运行代码的 IDE 是致命的，硬要求）；`MIN_SDK_FOR_APPS_BUILT_WITH_COGO=16` 与 IDE 自身 `MIN_SDK` 区分。
- `CoGo:BuildConfig.kt:29-53`：上述数值 + `BUILD_TOOLS_VERSION=36.0.0`、`NDK_VERSION=29.0.14206865`、`JAVA_VERSION=VERSION_21`。
- `CoGo:composite-builds/build-logic/common/.../config.kt:33`：`AGP_VERSION_MINIMUM = "7.3.0"`。
- `CoGo:gradle-plugin/build.gradle.kts:68-94`：`androidBuildTool` configuration 仅 `compileOnly`/`testImplementation`（AGP 不进入插件运行时）；`:112-132`：`minAgpCheck` 用 `AGP_VERSION_MINIMUM` 重编译非 Quick Build 源码并在 `check` 中依赖。
- `CoGo:build-info/build.gradle.kts:73-79`：`AGP_VERSION_LATEST = libs.versions.agp.tooling.get()`；`AGP_VERSION_GRADLE_LATEST = GRADLE_DISTRIBUTION_VERSION`（来自 `org.adfa.constants`，与随包 Gradle 分布绑定，注释称「Read from the constant rather than repeated: AGP refuses to configure on a Gradle distribution older than it expects, so a stale copy here fails every TestKit test」）。
- `CoGo:settings.gradle.kts:74`：`RepositoriesMode.FAIL_ON_PROJECT_REPOS`；`:100+` 模块 include；`:23-35` 插件仓库；`:37-80` 依赖仓库与 composite substitutions。
- `CoGo:composite-builds/build-logic/plugins/build.gradle.kts:112-115`：build-logic 自身 `languageVersion/apiVersion = KOTLIN_2_1` + `-Xuse-fir-lt=false`。
- `CoGo:gradle.properties`（§2.6）。

#### 4.5.2 ACS 现状（源码事实）
- `ACS:gradle/libs.versions.toml:2-3,22,27,29`：`agp=9.2.0`、`agp-tooling=9.2.0`、`gradle-tooling=8.9`、`kotlin=2.3.21`、`ksp=2.3.13`；`:238-239` `tooling-builderModel` 用 `agp-tooling`，`tooling-gradleApi` 用 `com.github.AndroidIDE-Rv2Official:tom-gradle-tooling-api`。
- `ACS:gradle/wrapper/gradle-wrapper.properties`：`gradle-9.6.1-bin.zip`；注释记录 AGP 9.2.0 最低 Gradle 9.4.1。
- `ACS:composite-builds/build-logic/common/.../BuildConfig.kt:49-75`：`compileSdk=37`、`compileSdkMinor=2`、`compileSdkPlatform="android-37.2"`、`buildToolsVersion="35.0.0"`、`minSdk=26`、`targetSdk=28`、`ndkVersion="26.1.10909125"`、`javaVersion=VERSION_11`。
- `ACS:composite-builds/build-logic/common/.../config.kt:33`：`AGP_VERSION_MINIMUM = "7.2.0"`。
- `ACS:tooling/plugin/build.gradle.kts:35`：`implementation("com.android.tools.build:gradle:${AGP_VERSION_MINIMUM}")`（普通 `implementation`，无 `androidBuildTool`/`compileOnly` 隔离；无 `minAgpCheck` source set）。
- `ACS:utilities/build-info/build.gradle.kts:70-72`：`AGP_VERSION_MINIMUM`、`AGP_VERSION_LATEST = libs.versions.agp.tooling.get()`、`AGP_VERSION_GRADLE_LATEST = SdkConstants.GRADLE_LATEST_VERSION`（来自 AGP 的 `SdkConstants`，不是随包 Gradle 分布常量）。
- `ACS:settings.gradle.kts:61`：`RepositoriesMode.FAIL_ON_PROJECT_REPOS`；`:22-32` 插件仓库；`:34-70` 依赖仓库。
- `ACS:composite-builds/build-logic/plugins/build.gradle.kts:30-33`：仅 `jvmTarget = JVM_11`；无 languageVersion/apiVersion 钉死。
- `ACS:gradle.properties:14-65`：`org.gradle.jvmargs=-Xmx4096M ...`（:14-19）、`android.nonFinalResIds=false`（:36）、`android.builtInKotlin=false`/`android.newDsl=false`（:57-58）、`org.gradle.caching=true`（:61）、`org.gradle.configuration-cache` 注释掉（:62）、`org.gradle.parallel=true`（:63）、`org.gradle.daemon=true`（:64）、`android.r8.version=8.6.17`（:65）；**无** `android.aapt2.daemonHeapSize`、`configureondemand`、`vfs.watch`、`workers.max`、`tooling.parallel`、`kapt.include.compile.classpath`。
- `ACS:core/app/build.gradle.kts:32-44`：`com.tom.rv2ide.core-app` + `com.android.application` + `kotlin-android` + `kotlin-kapt` + ...；`:115` `experimentalProperties["android.experimental.enableGlobalSynthetics"] = true`。
- `ACS:external/logwire/build.gradle.kts:11-75`：`compileSdk=36`、`languageVersion=KOTLIN_2_1`（硬约束，勿动）。
- `ACS:.github/workflows/asm_build.yml:82-90`：`setup-java@v4` JDK 21；`:120-140` 安装 `platforms;android-37.2`、`build-tools;35.0.0`。

#### 4.5.3 设计（选择性对齐，不盲目追版本）

**A. 版本与 SDK 常量**
| 项 | 动作 | 说明 |
|---|---|---|
| KSP 2.3.13 → 2.3.14 | 【建议】升级 `ACS:gradle/libs.versions.toml:29` | 与 Kotlin 2.3.21 配套；需验证 `editor/impl`、`utilities/xml-inflater` 的 KSP 生成无回归 |
| AGP 9.2.0 → 9.3.1 | 【建议但风险高，独立阶段】 | ACS 钉了 `builtInKotlin=false` + `newDsl=false`，AGP 9.3.1 是否仍支持这两个开关需实测；CoGo 的 `ARCHITECTURE.md:121` 说 AGP 9.3.1 lint 调 JDK 21 API（ACS CI 已 JDK 21，满足）；升级前必须验证：`packagingOptions`/`splits.abi`/`applicationVariants.all`/`BuildConfig`/`kotlin-kapt`/`kapt` 全部仍可用，`android:extractNativeLibs` manifest 是否被拒绝；`agp` 与 `agp-tooling` 同步升 9.3.1 |
| `compileSdk=37 (+minor 2)` | **保持** | ACS 用 Material3 1.4.0-alpha10（minCompileSdk 35）并已对齐 android-37.2；CoGo 的 36 不适用 |
| `minSdk=26` | **保持** | ACS 支持更广设备；CoGo 28 无强制理由（W^X 由 targetSdk 决定，不是 minSdk） |
| `targetSdk=28` | **保持** | 与 CoGo 一致，W^X 硬约束（`ARCHITECTURE.md:123`） |
| `buildToolsVersion=35.0.0` | **保持**（或随 AGP 9.3.1 评估 36.0.0） | 需与 CI 安装的 build-tools 一致（`asm_build.yml` 安装 35.0.0）；升级需同步 CI |
| `ndkVersion=26.1.10909125` | **保持** | ACS 的 NDK 组件按需下载，勿与 CoGo 29 混用 |
| `javaVersion=VERSION_11` | **保持** | ACS 全模块按 11 编译；升 21 是大工程（需验证 desugaring/runtime），非本期收益 |
| `GRADLE_DISTRIBUTION_VERSION` vs `SdkConstants.GRADLE_LATEST_VERSION` | 【建议】把 `utilities/build-info` 的 `AGP_VERSION_GRADLE_LATEST` 改为随包 Gradle 分布版本常量（ACS 可在 `build-deps-common` 或 `BuildConfig` 定义 `GRADLE_DISTRIBUTION_VERSION = "9.6.1"`） | CoGo 注释指出陈旧副本会让 TestKit 在旧分布上失败（`build-info/build.gradle.kts:76-79`）；ACS 的 `SdkConstants.GRADLE_LATEST_VERSION` 是 AGP 认为的最新值，未必等于实际随包 9.6.1 |

**B. `agp` 与 `agp-tooling` 分离**
- ACS 已有两个版本槽位（`libs.versions.toml:2-3`）且 `AGP_VERSION_LATEST` 读 `agp-tooling`（`utilities/build-info/build.gradle.kts:71`）——**保留**。
- 【建议】`ACS:tooling/plugin/build.gradle.kts:35` 把 `implementation("com.android.tools.build:gradle:${AGP_VERSION_MINIMUM}")` 改为 `compileOnly` + 独立 configuration（参考 CoGo `gradle-plugin/build.gradle.kts:68-80,94`），避免插件运行时/测试 classpath 带入 AGP 传递依赖；并增加 `minAgpCheck` source set（用 `AGP_VERSION_MINIMUM = 7.2.0` 重编译非特殊插件源码，挂到 `check`）——注意 ACS 插件源码目前只用到 `ApplicationAndroidComponentsExtension` 等 API，需验证 7.2.0 下可编译。
- 【建议】`tooling/plugin` 的插件版本号来源 `AGP_VERSION_MINIMUM`（7.2.0）与 CoGo 的 7.3.0 不同：ACS 保持 7.2.0（更宽兼容），除非实测 7.2.0 编译失败。

**C. `RepositoriesMode.FAIL_ON_PROJECT_REPOS`**
- ACS 已有（`settings.gradle.kts:61`），无需改。实施时检查新增模块的 build 文件不得自声明 `repositories {}`（Gradle 会在配置期报错）。

**D. 集中式约定（build-logic）**
- ACS 已有 `AndroidModuleConf.kt`；建议将本文件涉及的约定（`useLegacyPackaging` 对所有 application 模块、`splits` 说明、`kapt` 资源条件补丁、`kapt.include.compile.classpath` 注释）都落在该文件/`gradle.properties`，避免模块级重复。
- `build-logic/plugins/build.gradle.kts` 的 Kotlin 版本：CoGo 钉 `KOTLIN_2_1` + `-Xuse-fir-lt=false`（`:112-115`）是为 build-logic 自身稳定；ACS 可评估是否需要（当前 build-logic 用 Kotlin 2.3.21 编译正常；若升级 AGP 后 build-logic 报 FIR 问题再钉）。【建议：低优先级】

**E. `gradle.properties` 对齐（ACS 侧）**
- 只对 ACS 自身（桌面/CI 构建）调优，**不要**把 8G 直接套到低内存机器；建议：
  - `org.gradle.tooling.parallel=true`（Gradle 9.4+ 并行 sync；ACS 9.6.1 支持）——【建议】加；
  - `org.gradle.configureondemand=true`——【建议】加（CoGo 同；需验证 ACS 的 `afterEvaluate`/`configureAndroidModule` 在按需配置下行为一致；ACS root `subprojects { afterEvaluate { apply(AndroidIDEPlugin) } }` 在 configure-on-demand 下可能不触发未请求的子项目，CoGo 也用 afterEvaluate + configureondemand 但注释提到 `projectsEvaluated` sweep 会漏，`gradle-plugin/build.gradle.kts:41-43`；ACS 需实测）；
  - `org.gradle.workers.max`：按机器设置（CoGo 30 是 CI/桌面；ACS 可设 `Runtime.availableProcessors()` 或留空）；
  - `android.aapt2.daemonHeapSize`：CoGo 8192M 是桌面；ACS 可设 2048M~4096M（需与机器内存匹配，避免 OOM）；
  - `org.gradle.vfs.watch=true`：**不建议**在设备侧工程上依赖；ACS 桌面构建可加，但注意重定向的 `--no-watch-fs` 已覆盖用户工程构建；CoGo 注释（`BuildOutputLocation.kt:67-69`）说 Android 上 Gradle 原生 file-events 库加载不了（ADFA-6545），故对设备侧无益；
  - `kapt.include.compile.classpath=false`：见 §4.6。
- 升级 AGP 9.3.1 时注意 `android.r8.version=8.6.17`（ACS 自设）与 AGP 内置 R8 的兼容性（【不确定】，需验证）。

#### 4.5.4 预期收益
- KSP 2.3.14 与 Kotlin 2.3.21 对齐，减少潜在 KSP 兼容告警。
- `tooling/plugin` 的 AGP 依赖隔离 + `minAgpCheck` 防止插件误用新 AGP API（CoGo 的实际回归防护）。
- `org.gradle.tooling.parallel=true` 可加快 Gradle 9.4+ 的同步（IDE sync 为模型查询）；`configureondemand` 可减少无关模块配置时间（在桌面/CI 上）。
- `AGP_VERSION_GRADLE_LATEST` 准确性修复（工具链信息正确，避免 TestKit/用户工程诊断误报）。

#### 4.5.5 风险与兼容性
- **AGP 9.3.1 是最大风险**：ACS 的 `android.builtInKotlin=false`/`android.newDsl=false` 是 AGP 9.2.0 的绕过开关，9.3.1 可能移除或行为变化；`packagingOptions`/`splits`/`applicationVariants` 在 9.3.x 的弃用状态未知；必须单独立项、先在分支验证完整构建（debug+release+CN）、`kapt`、`@AutoService`、APK 安装。
- `configureondemand` 与 ACS 根 `subprojects { afterEvaluate { ... } }` / `AndroidIDEPlugin` 的交互需实测（若某些模块未被配置，插件不应用会导致问题；可先只对 CI/桌面开启，或验证后保留）。
- `kapt.include.compile.classpath=false` 要求所有处理器显式声明；ACS 已审计（§3.1），但 `annotation/processors-ksp` 用 `kotlin("kapt")` 需确认其 `kapt(libs.google.auto.service)` 仍生效。
- `compileSdk 37.2` 与 AGP 9.3.1 的 `HIGHEST_SUPPORTED_API` 可能变化；`android.suppressUnsupportedCompileSdk=37.0,37.2`（`gradle.properties:40`）按需保留。
- 不要修改 `external/logwire` 的 `compileSdk 36`/`languageVersion 2.1`（`ACS:external/logwire/build.gradle.kts:11-75`，CLAUDE.md 硬约束）。

#### 4.5.6 验证方法
- 构建矩阵：`:core:app:assembleDebug`、`:core:app:assembleRelease -x lintVitalRelease`、`-PcnMirror=true`、`assistant/app:assembleDebug`、关键库模块 `:core:projects:assembleDebug` 等。
- `./gradlew buildEnvironment` 检查 AGP/Kotlin/KSP 解析版本；`./gradlew :tooling:plugin:minAgpCheckClasses`（若实现）。
- 对 APK 运行 §4.3/§4.2 的打包检查（`META-INF/services`、`.so` DEFLATE）。
- `gradle.properties` 每项单独开关测量配置阶段耗时（`--profile` 或 Gradle build scan 日志）与内存峰值。

---

### 4.6 项 6：其他可直接借鉴的构建性能点

#### 4.6.1 `kapt.include.compile.classpath=false`（CoGo ADFA-6954）
- **源码事实**：`CoGo:gradle.properties:32-37` 注释：kapt 仅在 false 时按 ABI 指纹编译 classpath；BuildInfo 的 per-commit 值已移出 ABI（ADR 0012），因此不再每个 commit 重跑库模块的 kapt；同时 kapt 不再从 compile classpath 发现处理器，需显式 `kapt(...)`。
- **ACS 现状**：未设置；`ACS:gradle.properties` 无此行。ACS 的 `utilities/build-info` 的 `BuildInfo` 含易变常量（`VERSION_NAME`/`VERSION_NAME_SIMPLE`/`VERSION_NAME_DOWNLOAD`，`BuildInfo.java.in:39-41`），版本变更时 jar 字节变化；且 jar 无复现设置。默认 `true` 下 kapt 会指纹完整 classpath（jar 内容），导致所有 kapt 模块在依赖 jar 变化时重跑。
- **设计**：
  - 在 `ACS:gradle.properties` 加 `kapt.include.compile.classpath=false`（附注释，指向本项）。
  - 审计：ACS 13 个 `kotlin-kapt` 模块 + `annotation/processors-ksp`（`kotlin("kapt")`）均已显式 `kapt(...)`（§3.1）；需确认没有模块依赖 compile classpath 自动发现（grep `kapt(` 已覆盖）。
  - 若某个模块只通过 `implementation` 引入处理器而未 `kapt(...)`，改为显式 `kapt(...)`。
- **收益**：kapt 模块在 classpath jar 变化（尤其 `build-info`、`common`）时不再全量重跑；对 ACS 的 14 个 kapt 模块增量构建收益明显。
- **风险**：漏声明处理器会导致该模块生成代码消失（编译失败会立刻暴露，不会静默）；`annotation/processors-ksp` 需验证。
- **验证**：修改一个非 kapt 模块（如 `core/common`）的源码后执行 `:core:projects:kaptDebugKotlin` 应 UP-TO-DATE 或仅受 ABI 影响；全量 `assembleDebug` 通过；APK 的 `META-INF/services` 仍在。

#### 4.6.2 易变构建元数据移出 ABI + 可复现 jar（ADR 0012）
- **源码事实（CoGo）**：`CoGo:build-info/src/main/java/.../BuildInfo.java.in:44-48,53-54,76-93` 用 `private static String volatileValue(String value)` 包住 `VERSION_NAME_SIMPLE`/`VERSION_NAME_PUBLISHING`/`VERSION_NAME_DOWNLOAD`/`CI_GIT_BRANCH`/`CI_GIT_COMMIT_HASH`，使其初始化为非编译期常量（`javac` 不写 `ConstantValue`，值离开 ABI）；`CoGo:build-info/build.gradle.kts:96-103` `isPreserveFileTimestamps=false`、`isReproducibleFileOrder=true`；`CoGo:docs/adr/0012-volatile-build-metadata-out-of-abis.md` 记录：之前每次无改动构建会重跑 30 个 `compileV8DebugKotlin` + 12 个 kaptGenerateStubs + 11 个 kapt；`simpleVersionName` 从 commit 时间（UTC）派生而非 wall clock；`:common` 的 `BASIC_INFO` 从 `const val` 改普通 `val`。
- **ACS 现状**：
  - `ACS:utilities/build-info/src/main/java/com/tom/rv2ide/buildinfo/BuildInfo.java.in:39-41`：`VERSION_NAME`/`VERSION_NAME_SIMPLE`/`VERSION_NAME_DOWNLOAD` 为普通 `public static final String`（编译期常量，值进入 ABI）。
  - `ACS:utilities/build-info/build.gradle.kts:45-76`：`generateBuildInfo` 的 `doLast` 中调用 `rootProject.simpleVersionName`（`= rootProject.version`）与 `rootProject.downloadVersion`（`VersionUtils.getLatestSnapshotVersion` 会在 `doLast` 中发起 HTTP 请求，`ACS:.../VersionUtils.kt:36-70`）；无 `isPreserveFileTimestamps=false`/`isReproducibleFileOrder=true`（`:78-79` 仅 `dependsOn`）。
  - `ACS:core/app/.../utils/ReleaseAssets.java:184`：`private static final String USER_AGENT = "AndroidCodeStudio/" + BuildInfo.VERSION_NAME;`——Java 常量表达式，值被内联到 `ReleaseAssets`（属于 ABI 的一部分）；其他使用点（`AboutActivity.kt:231`、`TomIDEUpdater.kt:242`、`BuildInfoUtils.kt:38`、`tooling/plugin/common.kt:39-41`）是 Kotlin 读取。
  - ACS 的 `BuildConfig.VERSION_NAME/VERSION_CODE` 在 `core:app` 的 AGP 生成 BuildConfig 中（见 §4.6.3）。
- **设计**：
  1. `BuildInfo.java.in` 对易变字段使用 `volatileValue(...)` 包装（保持方法名/语义与 CoGo 一致）；稳定字段（`PACKAGE_NAME`、`APPLICATION_ID`、`AGP_VERSION_*`、`REPO_*` 等）保持常量。
  2. `ReleaseAssets.USER_AGENT` 改为运行期读取（如 `static String userAgent() { return "AndroidCodeStudio/" + BuildInfo.VERSION_NAME; }` 或在 `HttpURLConnection` 设置处拼接），避免常量内联。
  3. `utilities/build-info/build.gradle.kts` 的 `Jar` 任务加 `isPreserveFileTimestamps = false`、`isReproducibleFileOrder = true`。
  4. `simpleVersionName`：ACS 当前 `= rootProject.version`（`ProjectConfig.kt:48-58`），版本含 `+gh.rNN` 与 `-local` 后缀（`settings.gradle.kts:93-113`）；不需要改成 commit 时间，但需保证同一 commit/版本下重复构建字符串一致（当前由环境变量/updater.json 决定，本地 `-local` 固定；CI 由 `REVISION_NUM` 固定；可接受）。**注意**：`VERSION_NAME_DOWNLOAD` 依赖网络（`VersionUtils.getLatestSnapshotVersion`），建议改为不访问网络（CoGo 的 `downloadVersion` 在本地返回 `latest.integration`，`CoGo:ProjectConfig.kt` 的 `downloadVersion` 不访问网络）；ACS 可改为本地固定值或缓存到文件，避免配置/任务期网络失败与不确定性。
  5. Kotlin 侧若有 `const val` 引用易变 `BuildInfo` 字段（需 grep `const val.*BuildInfo`；当前 grep 只发现 `ReactNativeSources.kt:105` 引用 `APPLICATION_ID` 稳定字段），保持不动。
- **收益**：版本变化/重复构建不再触发全仓 Kotlin/kapt 重编译（CoGo 实测：无改动构建从 30 个 Kotlin 模块重编译降到 0/1 个）；构建缓存与 up-to-date 真正生效；消除 `generateBuildInfo` 的网络依赖。
- **风险**：`volatileValue` 使字段不再是编译期常量，若代码在注解参数/`when` 常量分支使用会编译失败（需 grep 确认；ACS 当前使用点均在运行期读取，`ReleaseAssets` 是唯一常量内联点，需改）。`downloadVersion` 去网络后需确认 `tooling/plugin/common.kt:39-41` 的 `depVersion()` 语义不受影响（本地构建可能改用 `LATEST_INTEGRATION`，需评估）。
- **验证**：两次无改动 `./gradlew :core:app:assembleDebug` 比较 `--profile`/任务执行列表（Kotlin/kapt 任务应 UP-TO-DATE）；版本号变化一次后仅 `build-info`/依赖它的模块重编译（预期减少）；`BuildInfo` 字段运行期值正确（关于页/更新器）。

#### 4.6.3 `:app` 自生成 BuildConfig（去掉版本字段，ADFA-6954）
- **源码事实（CoGo）**：`GenerateAppBuildConfigTask.kt:11-91`：`:app` 的 `buildFeatures.buildConfig = false`，由 `registerAppBuildConfig()` 注册任务生成同名 `BuildConfig`，含 `DEBUG`/`APPLICATION_ID`/`BUILD_TYPE`/`FLAVOR`/`stringFields`，**不含** `VERSION_CODE`/`VERSION_NAME`；`AndroidModuleConf.kt:231-238` 注释：AGP 拒绝在 BuildConfig 关闭时使用 `buildConfigField`，新字段加到任务的 `stringFields`。版本仍写入 manifest；运行期从 `BuildInfo.VERSION_NAME_SIMPLE` 或 `PackageManager` 读。
- **ACS 现状**：
  - `ACS:.../AndroidModuleConf.kt:226` `buildConfig = true`（所有模块）；`core/app/build.gradle.kts:112` `buildConfigField("boolean", "CN_MIRROR", ...)`；AGP 生成的 `com.tom.rv2ide.BuildConfig` 含 `VERSION_NAME`/`VERSION_CODE`（随 `rootProject.version`/`projectVersionCode` 变化）。
  - `core/app` 使用 `BuildConfig.DEBUG`（`AssistantFullscreenActivity.kt:223`、`IDEApplication.kt:89,243`、`ReactNativeSources.kt:434`）、`BuildConfig.BUILD_TYPE`（`AboutActivity.kt:277,284`、`BuildInfoUtils.kt:40`）、`BuildConfig.CN_MIRROR`（多处：`MainActivity.kt:163`、`TomIDEUpdater.kt:544,565,571,590`、`IDEApplication.kt:187`、`DartSdkInstaller.kt:100,104`）。
  - `BuildConfig.VERSION_NAME/VERSION_CODE` 在 `core/app` 中**没有**直接引用（grep 未命中）；版本读取走 `BuildInfo` 或 `PackageManager`（`TomIDEUpdater`/`BuildInfoUtils`）。因此移植成本低。
- **设计**：
  1. 将 CoGo 的 `GenerateAppBuildConfigTask` 移植到 `ACS:composite-builds/build-logic/plugins/.../tasks/GenerateAppBuildConfigTask.kt`（包 `com.tom.rv2ide.plugins.tasks`），生成字段：`DEBUG`、`APPLICATION_ID`、`BUILD_TYPE`、`CN_MIRROR`（从 `-PcnMirror` 读取，作为 `stringFields` 或专门 input）。
  2. `AndroidModuleConf.kt`：对 `:core:app`（`project.path == ":core:app"`，ACS 没有 `:app`）设置 `android.buildFeatures.buildConfig = false` 并注册任务；`core/app/build.gradle.kts:112` 的 `buildConfigField` 移到任务 `stringFields`（`CN_MIRROR`）。
  3. 确认 `BuildConfig.VERSION_NAME/VERSION_CODE` 无引用（已 grep）；若将来需要，用 `PackageManager`/`BuildInfo`。
  4. `assistant/app` 保持 AGP BuildConfig（或同样处理，但收益小）。
- **收益**：版本号/版本名变化不再触发 `:core:app` 的 kapt/Kotlin/Java 编译与 dex 重跑（CoGo 的 ADFA-6954 核心收益）；对 ACS 发布/本地 `-local` 切换尤其明显。
- **风险**：AGP 对 `buildConfig=false` 的校验；生成类必须与 AGP 字段名/类型完全兼容（`DEBUG` 用 `Boolean.parseBoolean("true")` 以让 release 常量折叠）；`CN_MIRROR` 必须正确注入（CI 两种构建：常规/CN）；`assistant/app` 不受影响。
- **验证**：修改 `REVISION_NUM`/版本后构建，观察 `:core:app:compile*Kotlin`/`kapt*` 是否 UP-TO-DATE（只 `processManifest`/package 变化）；运行 App 检查 `BuildConfig.DEBUG`/`BUILD_TYPE`/`CN_MIRROR` 行为与版本显示（关于页/更新器）。

#### 4.6.4 Gradle 参数与设备侧调优
- **源码事实（CoGo）**：
  - `gradle.properties`：`org.gradle.tooling.parallel=true`（:30，Gradle 9.4+ parallel sync）；`org.gradle.configureondemand=true`（:20）；`org.gradle.workers.max=30`（:27）；`android.aapt2.daemonHeapSize=8192M`（:14）；`org.gradle.vfs.watch=true`（:26）。
  - 设备侧 `GradleBuildTuner`（`app/.../services/builder/GradleBuildTuner.kt`、`BalancedStrategy.kt`/`HighPerformanceStrategy.kt`/`LowMemoryStrategy.kt`/`ThermalSafeStrategy.kt`、`GradleTuningConfig.kt`）：按设备 RAM/核数/热状态选策略，输出 `GradleBuildParams`（JVM 堆、Metaspace、worker 数、parallel、configureOnDemand、caching、vfsWatch、configurationCache、Kotlin daemon/in-process、AAPT2 daemon/threads）；受 `Experiment.GRADLE_AUTO_TUNE` 开关控制（`GradleBuildTuner.kt:17-26` 注释：开关关闭时只传 IDE 常规参数，Gradle 用默认值）；默认 `GradleDaemonConfig` 中 `configurationCache` 在 6GB+ 才开（`HighPerformanceStrategy.kt`），`BalancedStrategy` 设 `configureOnDemand=true`、`vfsWatch` 仅 ≥5GB（`BalancedStrategy.kt`）。
  - `GradleBuildService.kt:581-604`：实验开关开启时 `GradleBuildTuner.autoTune(...)` + `toGradleBuildParams(...)`，并把 `gradleArgs + extraArgs` 经 `withoutWatchConflict` 处理。
- **ACS 现状**：`ACS:core/app/.../GradleBuildService.kt` 无自动调优；`Main.kt:146-150` 固定 `-Dorg.gradle.jvmargs=-Xmx2g -XX:MaxMetaspaceSize=512m`（工具 server 进程的 Gradle 启动参数），`ToolingApiServerImpl.kt:250-260` 的 `ensureProjectGradleProperties` 会写 `org.gradle.jvmargs=-Xmx2048m -XX:MaxMetaspaceSize=512m` 等；无策略/热管理。
- **设计（可选，依赖 07b Experiment 体系）**：
  - 先做 `gradle.properties` 的桌面/CI 调优（§4.5.3-E）。
  - 设备侧自动调优**不作为本期必做**；若要做，移植 `GradleTuningConfig`/`GradleBuildTuner`/策略（纯 Kotlin，无 Android 依赖部分可单测）+ 在 `GradleBuildService.prepareBuild` 里加 `Experiment.GRADLE_AUTO_TUNE` 分支，并把 `withoutWatchConflict` 与重定向参数合并（CoGo `GradleBuildService.kt:596` 已有先例）。**注意**：ACS 的 `Main.kt` 固定 jvmargs 在 `ToolingConnection`/server 侧，设备调优参数需通过 `getBuildArguments()` 的 `-Dorg.gradle.jvmargs=...` 或 Gradle properties 传递，且不要覆盖 `ToolingApiServerImpl.ensureProjectGradleProperties` 的 UTF-8/locale 设置。
- **风险**：设备内存差异大（黑鲨/ PJA110 4GB 级），调优参数需实测避免 OOM；`--no-daemon`/`--max-workers` 与 ACS 现有并发闸门（`BuildConnectionRegistry.tryAcquireBuildPermit`）交互。
- **验证**：同一工程在低内存/高内存设备上的构建耗时与 OOM 率；日志确认策略选择与参数生效。

#### 4.6.5 其他小点（源码事实）
- **`failOnNoDiscoveredTests`**（CoGo `AndroidModuleConf.kt:224-228`）：Gradle 9 对无测试的 Test 任务失败；CoGo 对没有 `src/test` 的模块设 `failOnNoDiscoveredTests = false`。ACS 可评估是否遇到（ACS 模块大多有测试；若 CI 报 `No tests discovered` 再加）。
- **`spotless`**：CoGo 用 `spotless { ratchetFrom = "origin/stage" ... }` 且 `buildOutputExcludes` 计算 `layout.buildDirectory` 相对路径（`CoGo:build.gradle.kts:152-337`），注释记录 flox 的 `/nix/store` 符号链接导致 `spotlessCheck` 12 分钟（ADFA-4816）。ACS 根 build 无 spotless；若引入格式化，应参考其 prune 规则（不属于性能必需）。
- **`disableCoreLibDesugaringForModules`**（CoGo `AndroidModuleConf.kt:52-63`）：对注入用户工程的 AAR 模块（`:logsender`、`:logger`、`:quickbuild:runtime`、`sqlite-js/debugger`）关闭 core library desugaring，避免强迫用户工程开启 desugaring。ACS 已用 `NoDesugarPlugin` 标记（`AndroidModuleConf.kt:233`，`external/logwire` 使用 `apply { plugin(NoDesugarPlugin::class.java) }`，`ACS:external/logwire/build.gradle.kts:8`）——语义等价，无需改。
- **`removeDaemonLogs`**（CoGo `AndroidIDEInitScriptPlugin.kt:142-165`）：每次构建只保留最近 2 个 Gradle daemon 日志，防止日志堆积；ACS 若接入 init script 插件可一并移植（低优先级）。
- **`--init-script` 注入的 `configureondemand` 注意**：CoGo `gradle-plugin/build.gradle.kts:41-43` 注释提到 `projectsEvaluated` 扫描在 configure-on-demand 下会漏项目，故用 `projectsLoaded`/`afterEvaluate`。ACS 若开启 `configureondemand`，需检查 `AndroidIDEPlugin` 的 `afterEvaluate` 应用是否仍覆盖所有被构建模块（见 §4.5.5）。
- **`gradle-plugin` 的 `minAgpCheck`**（`CoGo:gradle-plugin/build.gradle.kts:104-132`）：防止插件误用新 AGP API；ACS 可移植（§4.5.3-B）。
- **`build-info` 的 `Jar` 可复现设置**（§4.6.2）。
- **`GradleBuildService.getBuildArguments` 死代码**：ACS 可删除/标注（`GradleBuildService.kt:161-183`），避免后续维护误改（实际生效的是 `ToolingConnection.getBuildArguments`，`ToolingConnection.kt:276-278` 注释已说明）。

---

## 5. 分阶段实施计划

> 原则：每阶段自身可运行、可验收、可回滚；不允许「只搭架子、留半截」。每阶段完成态必须同时满足「代码 + 测试 + 验证记录」。
> 阶段依赖：P0 → P1 → P2；P3 独立（守护可先做）；P4 为决策留档（无代码）；P5 可在 P1 前或后（建议 P1 稳定后）；P6 各项可独立，建议 P0 后按序做。

```
P0 基线测量与回归守护
 ├─→ P1 构建产物重定向（最大收益）
 │     └─→ P2 原生库/recompress（依赖 P1 的 APK 检查脚本可复用）
 ├─→ P3 kapt 资源回归守护（条件资产，不启用）
 ├─→ P4 ABI 分包决策留档（不改代码）
 ├─→ P5 工具链对齐（KSP / 插件 AGP 依赖 / tooling.parallel）
 └─→ P6 其他构建性能点（kapt.classpath → BuildInfo/ADR0012 → :app BuildConfig → 设备调优可选）
```

### 阶段 P0：基线测量与回归守护（1 个 PR）
**改动**
- 新增 `ACS:tools/verify-apk-packaging.py`（只读 zip 检查）：
  - `.so` 必须 DEFLATE（`compress_type == 8`）；
  - `META-INF/services/com.tom.rv2ide.lookup.Lookup` 等关键服务条目存在；
  - 可选：检查 `AndroidManifest.xml` `extractNativeLibs`（用 `aapt2 dump xmltree` 或 `apkanalyzer`，若工具不可用则 skip 并打印提示）。
- 在 `.github/workflows/asm_build.yml` 构建步骤后调用该脚本（debug/release 各一次）。
- 记录基线：当前 `assembleDebug`/`assembleRelease` 的 APK 大小、`.so` 条目统计、`--profile` 下各任务耗时、同一示例工程的 sync/增量构建耗时（写在 `docs/cogo-port/` 的验证记录或 PR 描述；不新增其他文件）。
**完成态**
- 脚本对现有 APK 通过；CI 运行通过；基线数字记录在案。
**禁止半成品**
- 不修改任何构建配置/源码；不引入 recompress 等未完成功能。
**验收**：CI 日志出现脚本输出；本地对 `core/app/build/outputs/apk/...` 运行通过。

### 阶段 P1：构建产物重定向（核心，建议拆 2–3 个 PR 但同一阶段闭环）
**PR 1.1（参数/目录/init script）**
- 新增 `ToolingConfig.PROPERTY_BUILD_OUTPUT_DIR`（`ACS:tooling/plugin-config`）。
- 新增 `ProjectStorageKey.kt`、`ProjectLocation.kt`、`BuildOutputLocation.kt`、`DeleteWithoutFollowingLinks.kt`、`OldBuildOutput.kt`（`ACS:core/app/.../services/builder/`）。
- 新增 `ACS:core/app/src/main/assets/acs-build-output/acs-build-output.init.gradle`；`GradleBuildService` 释放该脚本并设置 `ToolingConnection` 字段；`ToolingConnection` 构造加 `noBackupDir`；`getBuildArguments()` 接入 `relocatedBuildOutputArgs`（含 sync 标志、slim 去重、`withoutWatchConflict`）。
- 单元测试：`ProjectStorageKey`/`BuildOutputLocation`/`OldBuildOutput` 移植用例 + Groovy 算法测试向量。
**PR 1.2（生命周期接入）**
- `ProjectHandlerActivity`：`onProjectInitialized` 成功记录 `recordRelocatingSync`；`reconcileBuildOutputSyncOffer`（banner）；`removeOldBuildOutput`。
- `MainFragment.deleteProject`：`removeTreesOf`。
- `IDEApplication.onCreate`：`sweep` 后台线程。
- 字符串资源（`core/resources`）：`msg_sync_build_output_relocate`、`btn_not_now`、`msg_sync_build_output_deferred`、`msg_old_build_output_removed`。
- `RelocatedBuilds`（可选日志/metrics）。
**完成态（定义）**
1. 新工程首次 sync 后，`no_backup/gradle-build/<projectKey>/{main/*,project-cache,kotlin,project-path}` 生成，工程目录 `build/` 不再写入；`modelRelocated` 为 true。
2. 旧工程打开时出现「同步以迁移」banner（可延后/拒绝，下次仍会提示）；点 Sync 后迁移成功并写 `relocating-sync`；旧 `build/` 被一次性清理并写 `old-output-removed`。
3. 未重定向 model 的工程构建仍写工程目录（不破坏旧工程）；失败 sync 不写 `relocating-sync`。
4. 删除工程清 tree；启动清扫孤儿 tree；符号链接不被跟随。
5. 终端 `./gradlew` 不重定向；slim 构建不因 `--project-cache-dir` 冲突失败；后台连接正常。
**禁止半成品**
- 不得只做 app 参数不写 init script（会导致 Gradle 仍写工程目录而 model 指 tree，产物错位）。
- 不得只做 sync 不做 build 的 `modelRelocated` 判断（会导致构建写到 model 不看的位置）。
- 不得省略旧产物清理/启动清扫/删除清理/同步引导其中任意一环。
- 不得把重定向放进全局 `init.d`。
**验收**：§4.1.7 全部条目；实机日志 + 目录检查；单测/集成测试通过；P0 脚本仍通过。

### 阶段 P2：原生库压缩守护与 recompress（可选）
**PR 2.1（必做）**
- `AndroidModuleConf`：在 `isAppModule` 分支统一 `useLegacyPackaging = true`（保留 `core-app` 特例；注意 `assistant/app` 已有显式设置）。
- P0 脚本增加断言：`lib/*/*.so` 全部 DEFLATE；若检测到 recompress 相关 no-compress 列表含 `so` 则失败（脚本读 `core/app/build.gradle.kts` 或由 Gradle task 导出配置）。
**PR 2.2（可选，单独开关）**
- 移植 `recompressApk`（`RawZipWriter`/`recompressZip`/`signApk`/`advzip`）到 `core/app/build.gradle.kts`（或独立脚本/任务），默认不启用（仅 `-Pacs.recompress=true` 或 CI release 开启）；`noCompress` 不含 `so`，按 ACS 资产核对 jar/br 策略。
**完成态**
- 2.1：APK 检查脚本在 CI 通过；新 app 模块自动获得 `useLegacyPackaging`。
- 2.2（若做）：release APK 重压缩后 `apksigner verify --print-certs` 一致、可覆盖安装；APK 大小下降记录；debug 不启用 advzip。
**禁止半成品**
- 不把 `"so"` 写进任何 no-compress 列表；不引入未经签名的重压缩产物；不改变默认构建行为（2.2 需显式开关）。
**验收**：§4.2.6。

### 阶段 P3：AGP 9 legacy-kapt 资源（当前仅守护）
**改动**
- P0 脚本已含 `META-INF/services` 断言（可在此阶段补齐 `com.tom.rv2ide.lookup.Lookup` 等清单）。
- 不新增 `KaptResourcesConf`/`CollectKaptResourcesTask` 到构建（除非决定迁移 built-in Kotlin，另立项目）。
**完成态**：守护断言在 CI 通过；文档记录「若迁移到 `com.android.legacy-kapt` 需移植 `CoGo:.../KaptResourcesConf.kt` + `CollectKaptResourcesTask.kt` 并接入 `AndroidModuleConf.kt`」。
**禁止半成品**：不加入不会触发的死代码；不把 ACS 的 `kotlin-kapt` 换成 `com.android.legacy-kapt`。
**验收**：脚本输出服务条目数（当前 33）；迁移演练（可选，单独分支）验证补丁有效。

### 阶段 P4：ABI 分包（决策留档，不改代码）
**改动**
- 在 `AndroidModuleConf.kt` 的 `splits.abi` 附近补注释说明「ACS 选 splits 而非 flavors 的理由（对比 CoGo ADR 0005）」；可选在 `docs/cogo-port/07a-build-performance.md` 记录（本文即记录）。
**完成态**：文档/注释到位；无构建配置变更；`assembleDebug` 仍产出两个 ABI APK。
**禁止半成品**：不引入 flavor 维度、不改 versionCode 策略、不改 `updater.json`。
**验收**：现有构建/发布流程不变；`updater.json` 与 APK versionCode 一致。

### 阶段 P5：工具链与 build-logic 对齐
**PR 5.1（低风险）**
- KSP 2.3.13 → 2.3.14（`ACS:gradle/libs.versions.toml:29`）。
- `utilities/build-info` 的 `AGP_VERSION_GRADLE_LATEST` 改为随包 Gradle 版本常量（新增 `GRADLE_DISTRIBUTION_VERSION = "9.6.1"` 到 `build-logic/common` 或 `build-deps-common` 常量模块，与 wrapper 保持一致；更新 `utilities/build-info/build.gradle.kts:72`）。
- `tooling/plugin/build.gradle.kts:35`：AGP 依赖改 `compileOnly` + `androidBuildTool` configuration（参考 CoGo）；加 `minAgpCheck` source set 并挂 `check`（若 `AGP_VERSION_MINIMUM=7.2.0` 编译失败，则记录并调整）。
- `gradle.properties`：加 `org.gradle.tooling.parallel=true`；评估 `configureondemand`（先本地/CI 实测再决定是否提交）。
**PR 5.2（高风险，独立验证）**
- AGP 9.2.0 → 9.3.1（`agp` 与 `agp-tooling` 同步），验证 `builtInKotlin=false`/`newDsl=false`、`packagingOptions`/`splits`/`applicationVariants`、kapt、APK 打包检查、`android:extractNativeLibs` manifest 是否被拒；若失败则回滚并保留 9.2.0，记录结论。
**完成态**
- 5.1：`assembleDebug`/`assembleRelease`/`assistant/app` 通过；`META-INF/services` 与 `.so` 检查通过；`AGP_VERSION_GRADLE_LATEST` 输出 9.6.1。
- 5.2（若做）：完整构建 + APK 安装 + 关键功能（项目同步/构建/安装）验证通过。
**禁止半成品**
- 不盲目升 `compileSdk`/`minSdk`/`javaVersion`/`ndkVersion`；不改 `external/logwire` 的钉死值；不在未验证时同时改多项工具链。
**验收**：§4.5.6。

### 阶段 P6：其他构建性能点（逐项独立 PR）
**PR 6.1**：`kapt.include.compile.classpath=false`（`ACS:gradle.properties`）+ 验证。
**PR 6.2**：`BuildInfo` 易变字段 `volatileValue` + `ReleaseAssets` 去内联 + `utilities/build-info` jar 可复现 + `downloadVersion` 去网络/确定性（按需）。
**PR 6.3**：`:core:app` 自生成 `BuildConfig`（`GenerateAppBuildConfigTask` 移植；`CN_MIRROR` 保留；无版本字段）。
**PR 6.4（可选）**：设备侧 `GradleBuildTuner`（依赖 07b 的 Experiment 开关；移植策略 + `prepareBuild` 接入 + `withoutWatchConflict` 合并）。
**完成态**
- 6.1：无改动二次构建 kapt 任务 UP-TO-DATE 比例提升；全量构建通过。
- 6.2：无改动构建重编译模块数下降（记录前后对比）；版本变更只触发必要模块。
- 6.3：改版本号后 `:core:app` 编译/kapt 不再重跑；`DEBUG`/`BUILD_TYPE`/`CN_MIRROR` 行为正确。
- 6.4（若做）：实验开关关闭时行为与现在完全一致；开启时策略生效并可关闭。
**禁止半成品**
- 6.1 不得在未审计处理器声明时开启；6.2 不得把稳定字段也 `volatileValue`；6.3 不得丢 `CN_MIRROR`；6.4 不得在开关关闭时改变参数。
**验收**：§4.6 各验证方法。

---

## 6. 测试与验收标准

### 6.1 单元测试（JVM，可无设备）
| 测试 | 覆盖 | 位置 |
|---|---|---|
| `ProjectStorageKey`/`BuildOutputRedirect` 向量 | key 稳定性/净化/长度/嵌套构建/同名不同路径 | `core/app/src/test/.../services/builder/`（新） |
| `BuildOutputLocationTest` | 参数顺序、`prepare` 失败（mkdir/marker 不可写）、`withoutWatchConflict`、`isRelocated`/`modelRelocated`（含 root 自设 buildDir）、`syncPending`、`syncCanRelocate`、`sweep`（未挂载卷保护、不跟随 symlink）、`removeTreesOf` | 同上 |
| `OldBuildOutputTest` | `find` 过滤规则（in-use、symlink、工程目录、buildSrc）、`removeOnce` 仅一次 | 同上 |
| slim 去重 | 调用方含 `--project-cache-dir` 时重定向参数不重复 | 同上 |
| init script 集成 | TestKit/Gradle 临时工程：`-Pacs.build.outputDir` → 日志出现重定向；included build 也重定向；无属性时不改 buildDir | `tooling/plugin` 测试或 `core/app` 外部脚本 |
| `Kapt` 守护 | APK zip 含 `META-INF/services/com.tom.rv2ide.lookup.Lookup` 等 | `tools/verify-apk-packaging.py`（CI） |
| 打包守护 | `.so` 均 DEFLATE | 同上 |
| `BuildInfo` 行为 | 易变字段运行期值正确；无 `ConstantValue`（可用 `javap -v` 检查，或单测读取） | `utilities/build-info` / `core/app` |

### 6.2 设备 / CI 验收（按 ACS 惯例：日志触发为准）
- 黑鲨 `9c18cb30`（Android 10 / SDK 29）实机：
  - P1：创建/打开工程 → 检查 `no_backup/gradle-build` 结构；`/sdcard/AndroidIDEProjects/<proj>/build` 不再更新；旧工程迁移 banner 出现、Sync 后迁移；`old-output-removed`；删除工程后 tree 消失；重启 App 后 sweep 日志；终端 `./gradlew` 不重定向；slim 构建成功。
  - P2：安装 APK 后 `nativeLibraryDir` 含可执行 `.so`（`libaapt2_37.so` 等）；若启用 recompress，`apksigner verify --print-certs` 与本地/CI 密钥一致，`adb install -r -d` 覆盖安装成功。
  - P3：APK 内 `META-INF/services` 条目齐全；应用启动无 `ServiceConfigurationError`。
  - P5/P6：构建后启动 App，关于页版本正确；更新器读取版本/渠道（`CN_MIRROR`）正确；项目 sync/build/install 闭环正常。
- CI（`.github/workflows/asm_build.yml`）：debug/release 均运行 `verify-apk-packaging.py`；发布流程 `publish-release.ps1` 构建不变。
- 所有新行为须有日志证据（ACS 验收习惯）：`BuildOutputLocation` 迁移/清扫/旧产物清理日志、`recordRelocatingSync` 记录、kapt/编译 UP-TO-DATE 的任务列表对比。

### 6.3 量化指标（P0 记录 → 各阶段对比）
- 同一示例工程：冷 sync 时间、warm 增量构建时间（改 1 个 Kotlin 文件）、全量构建时间、构建期间 `/sdcard` 写入量（可用 `adb shell` 统计或 FUSE 日志）。
- APK 大小（debug/release、v8/v7）与 `.so` 压缩统计。
- 无改动二次构建中执行（非 UP-TO-DATE）的 `compile*Kotlin`/`kapt*` 任务数量。
- 配置阶段耗时（`--profile` / `--configuration-cache` 预留）。

---

## 7. 风险、取舍与未决问题

### 7.1 关键风险
1. **旧 model 与重定向不同步**（最高风险）：必须完整实现「同步迁移 + build 跟随 model + 引导 banner」，否则产物错位/旧工程无法构建。回滚方案：去掉 `-Pacs.build.outputDir` 参数即可恢复写工程目录（model 在下一次 sync 前仍指工程目录）。
2. **init script 算法重复实现**：Groovy 与 Kotlin 两份 key 算法必须一致；用固定测试向量 + 集成测试锁定。若嫌重复，可改为「app 预生成工程路径映射」或「走 Kotlin 插件」，但本期选简单方案。
3. **slim 构建参数冲突**：`--project-cache-dir` 重复；必须去重并验收。
4. **AGP 9.3.1 升级**：`builtInKotlin=false`/`newDsl=false` 是 ACS 的关键绕过；9.3.1 行为未验证；`android:extractNativeLibs="true"` manifest 是否被拒未验证。升级失败即回退 9.2.0，不影响其他阶段。
5. **`kapt.include.compile.classpath=false` 漏声明处理器**：编译期会报错（不会静默），但需审计全部 kapt 模块；已初步审计。
6. **`BuildInfo` 去常量**：`volatileValue` 使字段非常量，若某处用于注解/常量分支会编译失败；`ReleaseAssets.USER_AGENT` 是已知内联点需改；`downloadVersion` 去网络可能影响 `tooling/plugin` 的本地依赖版本语义，需评估。
7. **`recompressApk` 重签**：签名/证书/密钥环境复杂（ACS 本机密钥 `D:/android/keys/acs-debug-signing.jks`、CI secrets）；默认不启用，仅在验证充分后作为可选开关。
8. **`configureondemand`**：可能漏配置某些模块（`afterEvaluate` 应用插件的模式）；需实测或暂缓。
9. **设备侧内存**：`gradle.properties` 的 8G/30 workers 是 CoGo 桌面/CI 配置，不能照搬；ACS 设备侧构建由工具 server 的固定 2G jvmargs 控制，调优需按设备。

### 7.2 取舍
- **不迁 ABI flavors**：放弃 CoGo 的 per-flavor 资产能力，换取构建矩阵不翻倍、`assembleDebug`/`updater.json` 兼容；若未来出现 per-ABI 制品需求再评估。
- **不移植 legacy-kapt 补丁为启用代码**：当前 ACS 用 KGP kapt 无此问题；仅保留守护与迁移预案，避免死代码。
- **自包含 Groovy init script 而非接入现有 Kotlin 插件**：避免 Maven 坐标/网络/仓库冲突与打包链改动；代价是算法双份实现（用测试向量约束）。
- **recompressApk 默认关闭**：ACS `.so` 已压缩，额外收益 ~2MB 且重签风险高；先做守护，后按需开启。
- **暂不做设备自动调优**：依赖 07b Experiment 体系与大量设备实测；本期先做 `gradle.properties`/构建侧收益。

### 7.3 未决问题
1. `ACS:core/app` 中是否存在硬编码读取 `<project>/build` 的代码（如 APK 查找、SlimBuildReport、AI 工具）？实施 P1 前需 grep 确认并改为从 model 的 `buildDir` 读取（CoGo 的硬约束：`ARCHITECTURE.md:75`）。
2. ACS 的 `ModelBuilder` 是否会把 `layout.buildDirectory` 的重定向结果反映到 `AndroidProjectMetadata.buildDir` / `GradleProject.buildDir`？`WorkspaceModelBuilder` 取 `metadata.buildDir`（`WorkspaceModelBuilder.kt:83`），需确认 `AndroidProjectModelBuilder`/`GradleProjectModelBuilder` 用 AGP model 的 `buildDirectory` 字段（而非 `projectDir/build`）。若未反映，需同步修 `tooling/impl` 的 model builder（否则 `modelRelocated` 永远 false）。【不确定，P1 首要核查项】
3. ACS 多会话/后台连接下 `ProjectManagerImpl.getInstance().getWorkspaceFor` 在 `ToolingConnection`（无 UI、后台线程）调用是否安全、是否会初始化单例副作用；若 `getInstance()` 在无 Activity 时未就绪，需注入 workspace 查询函数或由 `GradleBuildService` 传入。
4. `BuildOutputLocation.gradleArgs` 的 `-Pkotlin.project.persistent.dir` 对 ACS 用户工程使用的 Kotlin 版本（模板 `KOTLIN_VERSION = 2.1.0` 等）是否生效/兼容；旧 Kotlin Gradle plugin 忽略该属性（CoGo 注释 `BuildOutputLocation.kt:63`），无副作用。
5. `--no-watch-fs` 对 ACS 现有 `gradle.properties`/工具链是否无副作用；Gradle 9.6.1 在 Android 上的 vfs watch 行为（CoGo 说原生库加载不了，ADFA-6545）。
6. `recompressApk` 是否值得在 ACS 做（需先测 ACS APK 在 advzip 下的实际节省；可能小于 CoGo 的 2MB）。
7. `gradle.properties` 的 `org.gradle.tooling.parallel=true` 在 Gradle 9.6.1 + 工具 server 进程下的兼容性（CoGo 标注 9.4+，应可用）。
8. `AGP_VERSION_GRADLE_LATEST` 的常量来源：ACS 是否已有随包 Gradle 版本常量可复用（目前 `SdkConstants.GRADLE_LATEST_VERSION`）；若无，需在 `build-logic/common` 新增并与 wrapper 保持同步（可用测试断言）。
9. `assistant/app` 的 `useLegacyPackaging` 已设；`sandbox/twoyi` 是否纳入 CI/发布不在本项范围。

---

## 8. 源码索引

### 8.1 CoGo（相对 `CodeOnTheGo/`）

| 路径 | 说明 |
|---|---|
| `ARCHITECTURE.md:70-75` | ADFA-4930 重定向总述、model 记录、终端不重定向、旧产物清理 |
| `ARCHITECTURE.md:112-113` | 集中约定、flavors、FAIL_ON_PROJECT_REPOS |
| `ARCHITECTURE.md:120-127` | 工具链（AGP 9.3.1/Gradle 9.6.1/Kotlin 2.3.21/KSP 2.3.14/JDK21）、legacy-kapt 资源、flavors、SDK 28/W^X、native 压缩 |
| `gradle.properties:14-37` | 8G heap、aapt2 heap、caching、configureondemand、parallel、vfs.watch、workers.max、tooling.parallel、kapt.include.compile.classpath=false |
| `gradle/wrapper/gradle-wrapper.properties` | gradle-9.6.1-all |
| `gradle/libs.versions.toml:3-4,17,23,39,333-335,342-343,359-366` | 版本与 tooling/agp 分离 |
| `settings.gradle.kts:22-80` | plugin/dependency 仓库、composite substitutions、FAIL_ON_PROJECT_REPOS |
| `composite-builds/build-logic/common/.../BuildConfig.kt:29-53` | COMPILE_SDK/MIN_SDK/TARGET_SDK/BUILD_TOOLS/NDK/JAVA_VERSION |
| `composite-builds/build-logic/common/.../config.kt:33` | AGP_VERSION_MINIMUM = 7.3.0 |
| `composite-builds/build-logic/common/.../ProjectConfig.kt` | simpleVersionName（commit 时间 UTC）、downloadVersion（不访问网络）、projectVersionCode |
| `composite-builds/build-logic/plugins/build.gradle.kts:112-115` | build-logic Kotlin 2.1 + `-Xuse-fir-lt=false` |
| `composite-builds/build-logic/plugins/.../conf/AndroidModuleConf.kt:51,52-63,70-71,144-239,260-333` | flavorsAbis、desugaring 排除、SDK、app/lib 默认、flavors、buildTypes、:app BuildConfig、versionCode、APK 名、assets |
| `composite-builds/build-logic/plugins/.../conf/KaptResourcesConf.kt:31-51` | legacy-kapt 资源补丁 |
| `composite-builds/build-logic/plugins/.../tasks/CollectKaptResourcesTask.kt:32-61` | 资源复制任务 |
| `composite-builds/build-logic/plugins/.../tasks/GenerateAppBuildConfigTask.kt` | :app 自生成 BuildConfig |
| `composite-builds/build-logic/plugins/.../tasks/GenerateInitScriptTask.kt:41-103` | 生成 androidide.init.gradle（flatDir 插件） |
| `gradle-plugin/.../AndroidIDEInitScriptPlugin.kt:69-140` | 注入/redirectBuildOutput/插件 classpath |
| `gradle-plugin/.../BuildOutputRedirect.kt:19-71` | buildDirFor/key |
| `gradle-plugin/.../COTGSettingsPlugin.kt` | 本地 Maven 仓库注入 |
| `gradle-plugin-config/.../GradlePluginConfig.java:55` | PROPERTY_BUILD_OUTPUT_DIR = cotg.build.outputDir |
| `gradle-plugin/build.gradle.kts:68-94,104-132` | androidBuildTool/compileOnly、minAgpCheck |
| `gradle-plugin/src/test/.../BuildOutputRedirectTest.kt` | 重定向算法测试 |
| `gradle-plugin/src/test/.../AndroidIDEInitScriptPluginTest.kt:86-140` | TestKit 重定向/嵌套构建测试 |
| `gradle-plugin/src/test/.../InitScriptClasspathTest.kt` | 插件 classpath 解析测试 |
| `app/build.gradle.kts:137-140,217-222,1077-1272,1122-1151,1229-1272,1397-1577,1579-1634` | noCompress、useLegacyPackaging、recompressApk、noCompress 列表、RawZipWriter、signApk |
| `app/src/main/java/.../services/builder/BuildOutputLocation.kt:31-309` | 目录/参数/判据/清扫 |
| `app/src/main/java/.../services/builder/OldBuildOutput.kt:14-91` | 旧产物清理 |
| `app/src/main/java/.../services/builder/RelocatedBuilds.kt:12-25` | buildId ↔ 重定向 |
| `app/src/main/java/.../services/builder/GradleBuildService.kt:559-631,715-760,770-790` | prepareBuild/extraArgs/relocatedBuildOutputArgs |
| `app/src/main/java/.../activities/editor/ProjectHandlerActivity.kt:1325-1422,1905-1909` | 同步引导/旧产物清理/recordRelocatingSync |
| `app/src/main/java/.../app/CredentialProtectedApplicationLoader.kt:161-166` | 启动 sweep |
| `app/src/main/java/.../viewmodel/RecentProjectsViewModel.kt:291` | 删除项目清理 |
| `app/src/main/java/.../quickbuild/EnvironmentQuickBuildPaths.kt:52-59` | noBackupFilesDir 理由 |
| `shared/src/main/java/.../utils/ProjectStorageKey.kt:11-41` | 路径键 |
| `app/src/main/java/.../utils/ProjectLocation.kt:27-38` | canonicalProjectLocation / isDeletedProjectDirectory |
| `app/src/test/java/.../services/builder/BuildOutputLocationTest.kt` 等 | 重定向单测 |
| `build-info/build.gradle.kts:73-79,93-103` | AGP_VERSION_LATEST/GRADLE、可复现 jar |
| `build-info/src/main/java/.../BuildInfo.java.in:44-48,53-54,76-93` | volatileValue |
| `docs/adr/0012-volatile-build-metadata-out-of-abis.md` | 易变元数据移出 ABI |
| `docs/adr/0005-per-abi-product-flavors.md` | v7/v8 flavors 决策 |
| `app/src/main/java/.../services/builder/GradleBuildTuner.kt`、`GradleTuningConfig.kt`、`BalancedStrategy.kt`、`HighPerformanceStrategy.kt` | 设备调优（可选参考） |

### 8.2 ACS（相对 `android-acs/`）

| 路径 | 说明 |
|---|---|
| `gradle.properties:14-65` | jvmargs 4G、nonFinalResIds、builtInKotlin/newDsl、caching/parallel/daemon、r8 版本 |
| `gradle/wrapper/gradle-wrapper.properties` | gradle-9.6.1-bin |
| `gradle/libs.versions.toml:2-3,22,27,29,238-239,255-269` | AGP/agp-tooling/Kotlin/KSP/依赖分析等 |
| `settings.gradle.kts:22-70,72-114,118-198` | 仓库/版本/模块 include、FAIL_ON_PROJECT_REPOS |
| `composite-builds/build-logic/common/.../BuildConfig.kt:49-75` | compileSdk 37.2、minSdk 26、targetSdk 28、buildTools 35、ndk 26、java 11 |
| `composite-builds/build-logic/common/.../config.kt:33` | AGP_VERSION_MINIMUM = 7.2.0 |
| `composite-builds/build-logic/common/.../ProjectConfig.kt:48-120` | simpleVersionName、projectVersionCode、downloadVersion（网络） |
| `composite-builds/build-logic/plugins/.../conf/AndroidModuleConf.kt:43,45-241` | flavorsAbis(0)、SDK、core-app 的 useLegacyPackaging/splits、abiFilters、buildTypes、buildConfig |
| `composite-builds/build-logic/plugins/.../AndroidIDEPlugin.kt`、`AndroidIDECoreAppPlugin.kt` | 模块级插件 |
| `composite-builds/build-logic/plugins/.../tasks/GenerateInitScriptTask.kt:40-68` | 生成 androidide.init.gradle（Maven 坐标） |
| `tooling/plugin/src/main/java/.../gradle/AndroidIDEInitScriptPlugin.kt:44-75` | 现有 init script 插件（未注入） |
| `tooling/plugin/build.gradle.kts:30-60` | 插件 jar、AGP 依赖、注册 |
| `tooling/plugin-config/.../ToolingConfig.java`、`LogSenderConfig.java` | 属性常量 |
| `tooling/api/.../IToolingApiClient.kt:83`、`ForwardingToolingApiClient.kt:58-61` | getBuildArguments RPC |
| `tooling/api/.../Aapt2Config.kt`、`messages/InitializeProjectParams.kt`、`messages/result/BuildInfo.kt` | 契约 |
| `tooling/impl/.../Main.kt:146-210` | finalizeLauncher / getBuildArguments 合并 |
| `tooling/impl/.../ToolingApiServerImpl.kt:121-230,330-383` | initialize/executeTasks/参数 |
| `tooling/impl/.../sync/RootModelBuilder.kt:46-141` | 模型构建与 finalizeLauncher |
| `tooling/impl/.../sync/WorkspaceModelBuilder.kt:75-140` | model buildDir 映射 |
| `core/app/build.gradle.kts:32-44,98-139,141-169,201-227,229-277,280,386-408` | 插件、compileSdk、androidResources、packaging、applicationVariants、kapt、变体资产 |
| `core/app/src/main/AndroidManifest.xml:50` | extractNativeLibs=true |
| `core/app/src/main/java/.../services/builder/ToolingConnection.kt:60-78,117-131,275-352,359-410` | 连接构造、init scripts、getBuildArguments、initialize/execute |
| `core/app/src/main/java/.../services/builder/GradleBuildService.kt:111-116,161-183,193-248,374-480` | init script 常量、死代码 getBuildArguments、连接创建/释放 init scripts |
| `core/app/src/main/java/.../services/builder/SlimBuildRequest.kt:72-88` | slim 的 `--project-cache-dir` |
| `core/app/src/main/java/.../services/builder/BackgroundBuildManager.kt:97-128` | 后台连接初始化 |
| `core/app/src/main/java/.../activities/editor/ProjectHandlerActivity.kt:244-270,460-520,605-720,821+` | 同步/回调/notifySyncNeeded |
| `core/app/src/main/java/.../activities/editor/BaseEditorActivity.kt:1133-1188` | onResume |
| `core/app/src/main/java/.../fragments/MainFragment.kt:804-835` | 删除项目 |
| `core/app/src/main/java/.../app/IDEApplication.kt:177-250` | onCreate/后台线程/全局 init.d |
| `core/common/src/main/java/.../utils/Environment.java:48-94` | PROJECTS_DIR、ACSProjects、INIT_SCRIPT |
| `core/common/src/main/java/.../managers/ToolsManager.java:278-292` | 写 init script |
| `core/projects/src/main/java/.../internal/ProjectManagerImpl.kt:75-140` | 多会话、getWorkspaceFor |
| `core/projects/src/main/java/.../IWorkspace.kt`、`GradleProject.kt:40-47` | workspace/buildDir |
| `utilities/build-info/src/main/java/.../BuildInfo.java.in:39-41` | 版本常量 |
| `utilities/build-info/build.gradle.kts:45-79` | generateBuildInfo/AGP 版本 |
| `core/app/src/main/java/.../utils/BuildInfoUtils.kt:38`、`ReleaseAssets.java:184` | BuildInfo 使用/常量内联 |
| `external/logwire/build.gradle.kts:11-75` | compileSdk 36 / languageVersion 2.1 硬约束 |
| `assistant/app/build.gradle.kts:98-110`、`assistant/termux/build.gradle.kts:58-66` | useLegacyPackaging 说明 |
| `sandbox/twoyi/app/build.gradle.kts:38`、`termux/application/build.gradle.kts:40` 等 | useLegacyPackaging 其他位置 |
| `.github/workflows/asm_build.yml:82-140` | JDK 21、SDK/build-tools 安装、构建流程 |
| `updater.json:5-17` | 双 ABI 同 versionCode |
| `CLAUDE.md:188-220` | 签名/构建命令 |
| `docs/cogo-port/00-overview.md` | 系列总览与跨专题依赖 |
