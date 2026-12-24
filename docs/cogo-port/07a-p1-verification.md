# 07a P1 构建产物重定向 — 实施与验证记录

> 日期：2026-12-17
> 设备：黑鲨 SKW-A0（`9c18cb30`，Android 10 / API 29）
> 构建：debug，`arm64-v8a`，本地签名 `D:/android/keys/acs-debug-signing.jks`
> 参考设计：[07a-build-performance.md](07a-build-performance.md) §4.1 / §5 P0–P1

## 改动清单

**核心（主代理）**
- `tooling/plugin-config/.../ToolingConfig.java`：新增 `PROPERTY_BUILD_OUTPUT_DIR = "acs.build.outputDir"`。
- 新增 `core/app/.../services/builder/`：`ProjectStorageKey.kt`、`ProjectLocation.kt`、`BuildOutputLocation.kt`、`DeleteWithoutFollowingLinks.kt`、`OldBuildOutput.kt`。
- 新增 `core/app/src/main/assets/acs-build-output/acs-build-output.init.gradle`（自包含 Groovy init script，按 Gradle 工程路径哈希设置 `layout.buildDirectory`）。
- 新增单测：`BuildOutputLocationTest.kt`（8 条）、`OldBuildOutputTest.kt`（2 条）。

**接线（代理）**
- `ToolingConnection.kt`：`noBackupDir`、`buildOutputInitScriptPath`、`relocatingSync`、`pendingTaskArguments`、`getBuildArguments()` 追加重定向参数、slim `--project-cache-dir` 去重、`withoutWatchConflict`。
- `GradleBuildService.kt`：释放 `acs-build-output.init.gradle` 并注入；两处 `ToolingConnection` 传 `noBackupDir`。

**生命周期（代理）**
- `ProjectHandlerActivity.kt`：同步成功写 `relocating-sync`；`reconcileBuildOutputSyncOffer` 引导 banner；`removeOldBuildOutput` 清理旧产物；`onResume` 重试。
- `MainFragment.kt`：删除工程后 `removeTreesOf`。
- `IDEApplication.kt`：启动线程 `BuildOutputLocation.sweep`。
- `core/resources`：`msg_sync_build_output_relocate`、`btn_not_now`、`msg_old_build_output_removed`（en + zh-rCN）。

**P0 守护（代理）**
- 新增 `tools/verify-apk-packaging.py`；`.github/workflows/asm_build.yml` 在 `Stage CN APKs` 后增加 `Verify APK packaging` 步骤。

## 单元测试

```
./gradlew :core:app:testDebugUnitTest --tests "com.tom.rv2ide.services.builder.*" --offline
```

- `BuildOutputLocationTest`：8/8 通过。
- `OldBuildOutputTest`：2/2 通过。
- 同包既有 `SlimBuildRequestTest.initScriptReadsOnlyPropertiesTheRequestProvides` 失败（`acs.slim.abi` 只在 `abis` 非空时由请求生成）——**与本次改动无关**（未改 `SlimBuildRequest` / `acs-slim` 脚本），为分支既有问题，未处理。

## init script 独立验证（临时 Gradle 工程）

`./gradlew -p /tmp/bo-init-test --no-daemon --offline --init-script <acs-build-output.init.gradle> -Pacs.build.outputDir=/tmp/bo-out :where :app:where`

- 根工程 → `/tmp/bo-out/main/root-e7ac0786668e0ff0`
- `:app` → `/tmp/bo-out/main/app-fe6d6407b0d4f368`
- 与 `sha256(":").take(16) = e7ac0786668e0ff0`、`sha256(":app").take(16) = fe6d6407b0d4f368` 一致（与 `BuildOutputRedirect.kt` 算法同源）。

## 实机验证（黑鲨 9c18cb30）

测试工程：`/storage/emulated/0/AndroidIDEProjects/UbuntuSvcTest3`（既有工程，多模块 `:app`/`:proot`/`:ubuntuservice`）。

1. **打开工程 → 同步**
   - UI 显示「项目已初始化」「已移除工程目录中的旧构建产物。」
   - 日志：`BaseEditorActivity: Removed 6 old build output folder(s) from /storage/emulated/0/AndroidIDEProjects/UbuntuSvcTest3`
   - 生成 `no_backup/gradle-build/UbuntuSvcTest3-cccfe292775187e4/`：
     - `project-path` = `/storage/emulated/0/AndroidIDEProjects/UbuntuSvcTest3`
     - `relocating-sync`、`old-output-removed` 标记存在
     - `main/root-e7ac0786668e0ff0/reports/problems`
     - `project-cache/`、`kotlin/`
   - 工程目录下 `build/`、`.gradle/`、`.kotlin/` 已不存在（旧产物清理完成）。
2. **IDE 内运行 `:app:assembleArm64Debug`**
   - UI：`BUILD SUCCESSFUL in 1m 11s`
   - 产物：`no_backup/gradle-build/UbuntuSvcTest3-cccfe292775187e4/main/app-fe6d6407b0d4f368/outputs/apk/arm64/debug/app-arm64-debug.apk`
   - 四个模块的 buildDir 均落在 tree：`app-fe6d6407b0d4f368`、`proot-de6ae3763d8e5f90`、`root-e7ac0786668e0ff0`、`ubuntuservice-c4d9a62230be3776`
   - tree 总大小约 170 MB；工程目录仍无 `build/`、`.gradle/`、`.kotlin/`。
3. **启动清扫**
   - 手工造孤儿 tree `no_backup/gradle-build/OrphanTest-1234`（`project-path` 指向不存在的工程）→ 重启 App：
   - 日志：`IDEApplication: Swept 1 orphaned build output tree(s)`；孤儿 tree 被删除，真实工程 tree 保留。
4. **终端不重定向**
   - `files/home/.gradle/init.d/` 仅有 `acs-mirror.init.gradle`，没有构建产物重定向脚本（重定向仅通过连接参数 `--init-script` 注入）。
5. **APK 打包守护（P0）**
   - 新包 `android-acs-arm64-v8a-debug-1.0.0+gh.r05-local.apk`：`python3 tools/verify-apk-packaging.py` → PASS（全部 `.so` DEFLATE，`META-INF/services/*` 33 条，`extractNativeLibs=true`）。
   - 基线（r04 包，168,872,460 bytes）：`.so` 23 个全部 DEFLATE（68,235,924 → 42,000,970 bytes），`META-INF/services/*` 33 条。

## 未覆盖 / 后续

- **旧工程 banner**：ACS 打开工程默认会立即同步，因此本次实测直接走「同步 → 迁移」，未观察到「同步以迁移」banner；代码路径已接入并在编译中验证。
- **slim 构建去重**：代码路径已实现（`withoutSlimConflict`），未做实机精简打包验证。
- **删除工程清理**：仅单测覆盖（`removeTreesOf`），未在设备上删除用户工程。
- **性能对比**：尚未记录 P0 基线耗时（同一工程 warm 增量构建）与 P1 后对比；建议后续用 `MyProject*` 小工程补测。

## 2026-12-24 增补：构建位置切换与工程构建缓存清理

**设置入口**（「设置 → 构建与运行」）
- `GradleOptions` 新增「构建产物位置」单选（`BuildPreferences.BUILD_OUTPUT_LOCATION`，默认 `private`）：
  - `private`（默认）：`no_backup/gradle-build/<projectKey>/`（ADFA-4930，跳过 /sdcard FUSE）；
  - `project`：工程目录里 Gradle 默认的 `build/`、`.gradle/`、`.kotlin/`。
- `MoreBuildOptions` 新增「清理工程构建缓存」：后台统计 `no_backup/gradle-build/` 总占用与各工程树大小（`project-path` 标记映射到工程名）；弹窗为多选列表（标题带总占用，默认全选），只删除勾选的工程树；构建/同步进行中时拒绝；清理后通知 Quick Build 会话刷新基线。
- 同页「清除 Gradle 缓存」摘要与确认框显示 `GRADLE_USER_HOME/caches` 当前占用（原只有文字说明），构建/同步进行中同样拒绝。
- 字符串（en + zh-rCN）：`idepref_build_output_location_*`、`idepref_build_clearBuildOutput_*`、`idepref_build_clearCache_*`、`msg_clear_build_output*`、`msg_clear_cache_size`、`msg_sync_build_output_restore`。

**语义**
- 偏好只决定「同步时把产物迁向哪」：`ToolingConnection.getBuildArguments()` 在同步分支调用 `BuildOutputLocation.syncArgsForMode(isPrivateBuildOutput, tree, projectDir)`；构建分支仍跟随已同步 model（`modelRelocated`），所以切换后不会出现产物位置与 model 不一致。
- 切换后 banner：工程目录模式下若 model 仍在私有树里，`reconcileBuildOutputSyncOffer` 显示 `msg_sync_build_output_restore` 引导同步；私有目录模式沿用原 `msg_sync_build_output_relocate`。`removeOldBuildOutput` 与 `recordRelocatingSync` 仅在私有目录模式执行；工程目录模式同步成功时 `clearRelocatingSync` 清除旧标记。
- `BuildOutputLocation` 新增 `trees`/`usage`/`totalUsage`/`sizeOf`/`clearSelected`/`clearAll`/`clearRelocatingSync`（不跟随符号链接；`clearSelected` 只接受 `gradle-build` 下的直接子目录）。`clearAll` 等价于 `clearSelected(全部树)`。

**测试**
- `BuildOutputLocationTest` 新增 5 条：`syncArgsForMode`（工程目录不建树）、`usage`/`totalUsage` 统计、`clearAll`（含无标记残留）、`clearSelected`（只删所选、拒绝越界路径）、`clearRelocatingSync`。
- `BuildConnectionRegistryTest` 新增 `anyBuildInProgress`。
- `BuildPreferencesTest`（Robolectric）：默认私有目录、可切工程目录、未知值回退。
- 定向复跑：`BuildOutputLocationTest` 14/14、`BuildConnectionRegistryTest` 13/13、`BuildPreferencesTest` 2/2 通过。

**实机验证（黑鲨 9c18cb30，2026-12-24）**
- 设置 → 构建与运行：新增「构建产物位置」（默认显示「当前：应用私有目录（推荐）。切换后需同步项目生效。」），「精简打包与更多设置」内新增「清理工程构建缓存」（摘要「当前占用 252 MB」）。
- 清理：弹窗列出各工程占用（UbuntuSvcTest3 170 MB / MyProject803580 81.65 MB / MyProject152376 138 B / MyProject726594 54 B），确认后 `no_backup/gradle-build` 清空，摘要更新为「当前没有工程构建缓存」。
- 切到「工程目录」并同步 MyProject803580：工程目录出现 `.gradle/`、`build/`，`no_backup/gradle-build` 保持为空；偏好保存为 `ide.build.outputLocation=project`。
- 切回「应用私有目录」并重新同步：`no_backup/gradle-build/MyProject803580-6b9736a234ab9d51` 重新生成（含 `project-path`、`relocating-sync`、`project-cache`、`main/root-...`），工程目录的 `.gradle`、`build` 由旧产物清理移除。
- 未在设备上覆盖：构建/同步进行中点击清理的拒绝提示（`anyBuildInProgress` 由单测覆盖）；切换后 banner 停留视角（重新打开工程即自动同步，未停留在旧 model 的编辑器界面）。
- 2026-12-24 复验（多选 + Gradle 缓存大小）：弹窗标题「清理工程构建缓存（共 169 kB）」，多选列表含 `MyProject803580 — 169 kB`、`DummyProj-1234 — 0 B`（默认勾选）；取消勾选前者后确认，仅删除 `DummyProj-1234`，`MyProject803580` 树保留、摘要更新为「当前占用 169 kB」；「清除 Gradle 缓存」摘要显示「当前占用 1.32 GB · 清除后，下次构建需重新下载依赖」，确认框显示「Gradle 缓存当前占用 1.32 GB…」（取消未删）。
