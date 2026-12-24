# 04 Phase 3 · 内容包更新（非 UI 运行时部分）· 验证记录

> 日期：2026-12-18
> 参考：[04-documentation-db.md](04-documentation-db.md) §4.5 / §4.10 / §5 Phase 3
> 范围：`DocumentationDbInstaller.installPackage` + `DocumentationDbUpdater`。
> Tooltip 体系（`core/idetooltips` 查询/弹窗/长按接入）与 brotli 解码属 Phase 3 其余部分，留待后续。

## 产物

- `core/documentation/.../DocumentationDbInstaller.kt`（扩展）：
  - `Source`（BUNDLED / DOWNLOADED / DEBUG_OVERRIDE / PLUGIN）与 `InstallResult(installed, version, message)`；
  - `installPackage(packageFile, target, expectedSha256, source)`：
    sha256（若给定，忽略大小写）→ 可打开 + 版本支持（major ≤ 3）→ `PRAGMA integrity_check` →
    与已安装库比较：候选更低拒绝（不降级）、相等时比较 `LastChange('wholedb').changeTime`
    （相同则跳过，仅内容修订才替换）→ 同目录 `.pkg.tmp` + 原子改名；
  - `installedVersion()` / `compareVersions()` / `sha256Hex()` 辅助；
  - `ensureInstalled()` 复用同一校验/替换路径（行为不变，日志带来源）。
- `core/app/.../documentation/DocumentationDbUpdater.kt`：
  - `downloadAndInstall(expectedSha256, target, stagingDir, candidates, download, onOutput)`：
    `MirrorSources.candidates("docdb-v1", "documentation.db")` 渠道顺序（常规版 GitHub 直连 →
    Gitee → 转发站；CN 版 Gitee 优先）→ 暂存下载 → `installPackage` → 清理临时文件；
  - 当前运行时无 brotli4j，暂不接受 `.br` 外层压缩包（等 brotli4j 接入后扩展）。

## 验证

### 编译与单测
- `:core:documentation:testDebugUnitTest`、`:core:app:assembleDebug` 成功（离线）。

### 设备端（黑鲨 9c18cb30，Android 10）
`core/app/src/androidTest/kotlin/com/tom/rv2ide/documentation/DocumentationDbPackageDeviceTest.kt`
（使用 APK 资产里的 seed `documentation.db` 与真实 SQLite）：

```
am instrument -w -e class com.tom.rv2ide.documentation.DocumentationDbPackageDeviceTest \
  dev.acs.ide.test/androidx.test.runner.AndroidJUnitRunner
OK (3 tests)
```
覆盖：
1. `installsPackageAndSkipsOlderOrSameVersion`：首次安装成功（3.0.0）；同包再次安装跳过且保留
   原文件；错误 sha256 拒绝；降级包（2.0.0）拒绝且保持 3.0.0；损坏包拒绝。
2. `updaterDownloadsVerifiesAndInstalls`：更新器按 `docdb-v1/documentation.db` 请求并下载 →
   校验 → 安装成功；下载失败不落盘。
3. `compareVersionsAndSha256Helpers`：版本比较与 sha256 长度。

## 附：Tooltip 数据层（`core/idetooltips` 模块，非 UI 部分）

- 新增模块 `core/idetooltips`（`settings.gradle.kts` 注册；`core/app` 依赖）：
  - `IDETooltipItem` / `TooltipCategory`（ide/java/kotlin/xml）/ `TooltipTag`（首批 5 个与
    `tools/docdb/content/tooltips/tooltips.yaml` 一一对应：`main_build`、`main_sync`、
    `editor_terminal`、`ai_agent_input`、`help_home`，含 `ALL` 供覆盖率测试）；
  - `TooltipQuery`：`queryTooltip`（先 `DatabaseVersionResolver.requireKeyedTooltips`）、
    `readTooltip`（0 行 → `NoTooltipFoundException`；多行 → `DatabaseCorruptionException`）、
    `queryTooltipButtons`（按 `buttonNumberId` 排序；相对 uri 补 `http://localhost:6174/`）；
  - `ToolTipManager`：数据读取入口 `getTooltip(context, category, tag)` / `getTooltip(file, ...)`；
    不在静态初始化读 `Environment.DOC_DB`；`resolveActiveDatabase()` 按 `(mtime, size)` 决定
    调试覆盖库或安装库。
- 设备端 `core/app/src/androidTest/kotlin/.../idetooltips/TooltipQueryDeviceTest.kt`：
  ```
  am instrument -w -e class com.tom.rv2ide.idetooltips.TooltipQueryDeviceTest \
    dev.acs.ide.test/androidx.test.runner.AndroidJUnitRunner
  OK (3 tests)
  ```
  覆盖：keyed schema 查询/按钮排序与 URI 前缀/`NoTooltipFoundException`；版本 < 3 拒绝
  （`need 3 or later`）；seed 库覆盖 `TooltipTag.ALL` 且按钮 uri 都能解析到 `Content.path`；
  `ToolTipManager` 命中/未命中/缺库返回 null。

## 附：Brotli 字典解码、Pebble 模板渲染与 `/pr/bs`（04 Phase 3 运行时补齐）

- 依赖：`com.aayushatharva.brotli4j:brotli4j:1.18.0`（Maven Central）+ Android 原生
  `libbrotli.so`（`core/documentation/src/main/jniLibs/{arm64-v8a,armeabi-v7a}/`，取自 CoGo
  同版本预编译库；Brotli4j Apache-2.0 / Brotli MIT）；`projects.subprojects.pebble`（vendored
  Pebble 4.1.1）与 gson 加入 `core/documentation`。
- `core/documentation/utils/DocumentationCompression.kt`（CoGo 移植）：
  `toDirectByteBuffer`、`loadCompressionDictionary`（按 MAJOR 版本门控 + `CompressionDictionary`
  校验，不吞异常）、`expectsCompressionDictionary`、`expectsCompressedTemplates`、
  `BrotliDictionaryCodec`（`compress` q11/w24 + prepared dictionary；`decompress` attach
  dictionary；`UnsatisfiedLinkError` → `IOException`）。
- `core/documentation/DatabaseTemplateLoader.kt`（CoGo 移植）：`Templates` 表按名解析，
  `extends/include` 生效，v3 模板 Brotli 解码，全部失败包成 `LoaderException` 并带模板名。
- `DocumentationContentSource`：`brotli` 行经 codec 解码；`templateId > 0` 用 Pebble 渲染
  （`maxRenderedSize=4Mi`、JSON 上下文、`TemplateRenderException` 包装 Pebble 错误/栈溢出）；
  新增 `renderNamedTemplate`；`clearTemplateCache` 真正清空名称缓存与引擎缓存；换库时重置
  codec/模板压缩标记并清缓存。
- `WebServer` `/pr/bs`：由 501 改为真实渲染 `bookshelf` 模板（`Bookshelf`/`BookCategories`/
  `Content` 关系查询 + gson，显式 `@SerializedName`，缺失模板时回显 `TemplateRenderException`
  消息）。
- 设备端测试 `DocumentationContentSourceBrotliTemplateDeviceTest`（2 项通过）：
  真实 `libbrotli.so` 按共享字典解出 `brotli` 行；`none` 行照常；缺失 404；
  `templateId=1` 的 JSON 行经 Pebble 渲染（含 `include "partial.peb"`）；
  `renderNamedTemplate` 直接渲染；缺失模板抛 `TemplateRenderException`。

## 附：Tooltip 弹窗 UI、长按帮助与补全 tooltip（2026-12-20）

- `core/idetooltips/ToolTipManager.kt`：移植 CoGo 弹窗 UI：
  - Level 0 summary → See more → Level 1 detail + Tier 3 按钮链接；WebView 的
    `shouldInterceptRequest` 走 `OffDeviceRequests.block`，`loadDataWithBaseURL` 前
    `keepOnDevice`；站内 `http://localhost:6174/...` 链接经 `TooltipHost.openHelp` 打开
    `HelpActivity`，站外链接经 `openExternal` 确认后打开；info 按钮显示调试元数据；
    鼠标悬停离开后延迟 800ms 关闭；无内容时显示回退提示。
  - 新增 `TooltipHost` 回调接口，由 `core/app` 的 `TooltipHostBootstrap` 在
    `IDEApplication.onCreate` 注入（模块依赖方向 app → 库）。
  - 弹窗构建整体包 try/catch（除 `CancellationException`），异常只记日志不崩主线程。
- `core/idetooltips/ViewUtils.kt`：移植 `showTooltipIfPresent` /
  `showIdeCategoryTooltipIfPresent` / `longPressHelpTimeoutMillis`（2× 平台长按，下限 800ms）/
  `displayTooltipOnLongPress` / `performOnHold` / `clearLongPressHelp` / `clearOnHold` /
  `HoldTouchListener`。
- 资源：`core/idetooltips/src/main/res/{layout/ide_tooltip_window,drawable/idetooltip_popup_background,
  drawable/idetooltip_ic_info,values/ids}.xml`；文案与配色加入 `core/resources`
  `values/tooltip_strings.xml`（含 `values-zh-rCN`）与 `values/tooltip_colors.xml`。
- 接入点：
  - 编辑器工具栏 `QuickRunWithCancellationAction` 长按 → `main_build` tooltip（缺库/缺内容时
    回退到原有运行帮助浮层）；
  - `ProjectSyncAction` 工具栏项长按 → `main_sync`；
  - 主页 AI 卡片（`homeAi`/`homeAiLoop`）长按 → `ai_agent_input`；
  - 主页顶栏文档按钮长按 → `help_home`；
  - 助手顶栏终端按钮长按 → `editor_terminal`；
  - 补全列表项长按 → `TooltipCategory`（java/kt/xml/ide）+ `DocumentationReferenceProvider.getTag`
    → tooltip；无 tag 时保留原 Android 开发者文档 URL 外开兜底；
  - `plugin-manager` 的 CoGo 包名兼容 shim `TooltipManager` 改为委托真实 UI，`IdeTooltipService`
    插件 tooltip 可用。
- `HelpActivity` 支持 `EXTRA_CONTENT_URL` / `EXTRA_CONTENT_TITLE` 及
  `HelpActivity.launch(context, url, title)`。
- 验证：`:core:idetooltips:testDebugUnitTest`（`ViewUtilsTest` 1 项）通过；
  `:core:idetooltips:compileDebugKotlin`、`:plugin-manager:compileDebugKotlin`、
  `:editor:impl:compileDebugKotlin`、`:core:app:compileDebugKotlin` 通过（2026-12-20，离线）；
  `spotlessApply` 通过（本次触及的 Kotlin 文件已按 ktlint/2 空格格式化）。

## 未做（Phase 3 其余部分）
- 启动/设置页「检查更新」入口（`docdb-v1` 尚未发布，避免接入后必然失败）。
- 实机验证弹窗/长按/补全 tooltip。
