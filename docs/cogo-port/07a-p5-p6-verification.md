# 07a P2–P6 验证记录

> 日期：2026-12-18
> 参考：[07a-build-performance.md](07a-build-performance.md) §4.2–§4.6 / §5

## P2–P4

- `AndroidModuleConf.kt`：所有 `com.android.application` 模块统一 `android.packaging.jniLibs.useLegacyPackaging = true`（移除 core-app 专属重复设置）；注释留档「保留 `splits.abi`、不迁 v7/v8 flavors」。
- `tools/verify-apk-packaging.py`：新增必需服务断言 `META-INF/services/com.tom.rv2ide.lookup.Lookup`、`...projects.IProjectManager`、`...actions.ActionsRegistry`。
- 构建 + 检查：`./gradlew :core:app:assembleDebug --offline` 成功；脚本对 r05 APK 输出 PASS（3 个服务均存在，`.so` 全 DEFLATE）。

## P5 工具链

- KSP 2.3.13 → 2.3.14（`gradle/libs.versions.toml`）；首次需联网缓存 `symbol-processing-api/common-deps/aa-embeddable`（本机已缓存）。
- `BuildConfig.gradleDistributionVersion = "9.6.1"`；`utilities/build-info` 的 `AGP_VERSION_GRADLE_LATEST` 改读该常量（生成值已验证 `9.6.1`）。
- `tooling/plugin/build.gradle.kts`：AGP 依赖 `implementation` → `compileOnly`（不再随插件 JAR 分发）。
- `gradle.properties`：新增 `org.gradle.tooling.parallel=true`。
- 构建：`./gradlew :core:app:assembleDebug :tooling:plugin:jar --offline` 成功。
- **P5.2 AGP 9.3.1 未做**：本机缓存无 AGP 9.3.1、外网下载慢且高风险；按文档结论保留 9.2.0，待独立验证（需同时验证 `builtInKotlin=false`/`newDsl=false`、`packagingOptions`/`splits`/`applicationVariants`、`extractNativeLibs`、kapt）。

## P6 其他构建性能点

- `gradle.properties`：新增 `kapt.include.compile.classpath=false`。
- `BuildInfo.java.in`：`VERSION_NAME`/`VERSION_NAME_SIMPLE`/`VERSION_NAME_DOWNLOAD` 用 `volatileValue(...)` 包装（不再是编译期常量）。
- `ReleaseAssets.java`：`USER_AGENT` 改为运行期 `userAgent()` 拼接。
- `utilities/build-info/build.gradle.kts`：`Jar` 任务 `isPreserveFileTimestamps=false` + `isReproducibleFileOrder=true`。
- `ProjectConfig.downloadVersion`：去掉配置/任务期 HTTP 请求（固定 `"1.0.0"`，可用 `ACS_GRADLE_PLUGIN_VERSION` 覆盖）。
- `GenerateAppBuildConfigTask.kt`（build-logic）+ `AndroidModuleConf`：`:core:app` `buildFeatures.buildConfig = false`，由任务生成 `BuildConfig`（`DEBUG`/`APPLICATION_ID`/`BUILD_TYPE`/`CN_MIRROR`，不含 `VERSION_CODE`/`VERSION_NAME`）；移除 `core/app/build.gradle.kts` 的 `buildConfigField`。
- 验证：构建成功；生成文件 `core/app/build/generated/java/generateDebugAppBuildConfig/com/tom/rv2ide/BuildConfig.java` 含 `CN_MIRROR = false`；APK 检查 PASS；实机安装后冷启 + 打开 `UbuntuSvcTest3` 同步成功（`项目已初始化`），构建产物仍落 `no_backup/gradle-build/`。

## P1 补漏

- 抽出 `BuildOutputLocation.withoutProjectCacheDir` 并补单测（`BuildOutputLocationTest` 9 条，原 8 条 + 新 1 条）。
- 实机精简打包：`SlimBuildRequest` 参数正确传入（含 `--project-cache-dir`、`-Pacs.slim.request=`），我们的去重逻辑生效；但构建在既有 `acs-slim.init.gradle:190` 的 `android.ndk` 处失败（AGP 9.2 的 `ApplicationExtensionImpl` 无 `ndk` 属性）——**与本改动无关的既有问题**，记录待修。
- 旧工程 banner 实测未触发（打开工程会立即同步并迁移）；删除工程设备端清理仅单测覆盖；warm 构建性能基线未测。

## 修复：AGP 9.2 精简打包 `android.ndk` 不存在（2026-12-20）

- 根因：AGP 9.2 的 `CommonExtension` 不再暴露 `android.ndk`；ABI 过滤改为各
  `VariantDimension` 上的 `ndk.abiFilters`。精简打包表单默认勾选当前设备 ABI，因此默认操作就会触发
  `UnknownPropertyException`。
- 修复：`acs-slim.init.gradle` 在 `finalizeDsl` 中分别对 `android.defaultConfig`、
  `android.buildTypes`、`android.productFlavors` 应用 `abiFilters`（覆盖语义），再关闭 `splits.abi`。
- 验证：用从设备拉取的模板工程（AGP 9.2.0 / Kotlin 2.3.21，`android.newDsl=false`）在 PC 执行
  `--init-script acs-slim.init.gradle -Pacs.slim.abi=arm64-v8a :app:assembleDebug :app:acsSlimReport`
  ——`:app:minifyDebugWithR8`、`:app:packageDebug`、`:app:acsSlimReport` 全部成功，产物
  `app/build/acs-slim/shrink/outputs/apk/debug/app-debug.apk`（约 1.49MB）。
