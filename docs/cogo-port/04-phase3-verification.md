# 04 Phase 3 · 内容包更新（非 UI 运行时部分）· 验证记录

> 日期：2026-12-18（2026-12-25 补内容包更新入口与实机验证；2026-12-26 补 docdb-v1 发布、成功更新与 tooltip UI 交互验收；2026-12-26 补教程扩充与 docdb-v2 发布）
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
  - `downloadAndInstall(expectedSha256, pinnedSha256, target, stagingDir, candidates, download, onOutput)`：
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

## 补充：内容包更新入口与 `.br`/sha256 支持（2026-12-25）

- `core/app/.../documentation/DocumentationDbUpdater.kt`：
  - 发布资产改为 `docdb-v1/documentation.db.br` + `documentation.db.br.sha256`（与
    `tools/docdb/pack.py`、`.github/workflows/docdb.yml` 产物一致）；外层普通 Brotli 由
    `core/documentation` 新增的 `decompressPlainBrotli`（Android `libbrotli.so`，**无字典**；
    库内 `Content`/`Templates` 行才用共享字典）解压后再走
    `DocumentationDbInstaller.installPackage`（sha/完整性/版本不降级/原子替换行为不变）。
  - sha256 来源优先级：`expectedSha256` → `PINNED_SHA256`（已填入 `pack.py` 产物摘要
    `20c4f8c167f1e71e5d4629dff0de5190d05b06978ae7c781508c4a48606d3c9f`，`pinnedSha256` 参数可覆盖
    以便测试侧车回退）→ 同 tag 的 `.sha256` 侧车文件（读取前限制 ≤4096 字节）；拿不到或不匹配
    均拒绝安装（不会「只下载不校验」）。新增 `parseSha256Sidecar`。
  - `DocumentationDbInstaller.InstallStatus`：`INSTALLED` / `UP_TO_DATE` / `DOWNLOAD_FAILED` /
    `VERIFY_FAILED` / `INSTALL_FAILED`，`InstallResult.status` 让 UI 区分「已安装 / 已是最新 /
    失败（下载/校验/安装）」；`docdb-v1` 尚未发布时下载失败返回 `DOWNLOAD_FAILED`，不崩溃。
- `HelpActivity`（帮助中心「文档」分组）新增「检查文档更新」行：
  - 点击后在 IO 线程调用 `DocumentationDbUpdater.downloadAndInstall()`；检查期间禁用重复点击
    并显示「正在检查更新…」，结束后面板副标题与 Toast 报告结果；
  - 安装成功后调用 `DocumentationRequestInterceptor.shared()?.reload()` 与
    `DocumentationWebServer.reload()`（新增 `DocumentationContentSource.reload()` 强制立即
    重开新库），无需重启即可看到新内容；两次 reload 在 `Dispatchers.IO` 执行（避免主线程
    SQLite/磁盘 I/O）。更新检查与「安装离线文档」共享 in-flight 守卫。
- 字符串：`core/resources/src/main/res/values{,-zh-rCN}/docdb_strings.xml`（`docdb_update_*`）。
- 发布：新增 `tools/publish-docdb.ps1`（校验 `.br`/`.sha256` 一致、`PINNED_SHA256` 已填、
  拒绝分卷/超过 Gitee 100MB，默认拒绝覆盖，`-DryRun` 只校验；GitHub `android-acs` 与 Gitee
  `android-acs-mirror` 同名同内容上传），并更新 `tools/docdb/README.md` 发布说明。
  **本轮未上传 `docdb-v1`**（没有外部上传授权）。发布步骤：确认 `PINNED_SHA256` 与待发布的
  `pack.py` 产物一致，运行 `publish-docdb.ps1 -DryRun` 后再上传 `documentation.db.br` 与
  `documentation.db.br.sha256` 到两侧。
- 单测/编译（2026-12-25，离线）：
  - `:core:documentation:testDebugUnitTest` 41 项通过；
  - `:core:app:testDebugUnitTest --tests "com.tom.rv2ide.documentation.*"`：
    `DocumentationDbUpdaterTest` 9 项（sidecar 解析、sha 校验、解压失败、UP_TO_DATE、下载失败、
    缺 sha 拒绝、侧车 sha 不匹配拒绝、侧车不可解析/超长拒绝、pin 格式）
    + `DocumentationUpdatePresentationTest` 2 项通过；
  - `:core:app:compileDebugKotlin`、`:core:app:compileDebugAndroidTestKotlin` 通过；
  - `python tools/docdb/build.py --out build/docdb/documentation.db` → `verify.py` PASS
    （pages=20 templates=4 tooltips=5 bookshelf=2 version=3.0.0）→ `pack.py` 产出
    `documentation.db.br`（22144 bytes，sha256 `20c4f8c1…`）；`tools/publish-docdb.ps1
    -DryRun` 输出预期双源 URL（未上传）；不带 `-SkipPinCheck` 时因
    `PINNED_SHA256` 为空按预期拒绝。
- 设备端 `DocumentationDbPackageDeviceTest` 已更新为 `.br` 压缩包 + `.sha256` 侧车/固定 sha
  流程，并已在黑鲨实机运行通过（见下节）。

## 实机验证（2026-12-25，黑鲨 9c18cb30，Android 10 / SDK 29）

```
am instrument -w -e class com.tom.rv2ide.documentation.DocumentationDbPackageDeviceTest \
  dev.acs.ide.test/androidx.test.runner.AndroidJUnitRunner             → OK (3 tests)（Time: 1.089）
am instrument -w -e class com.tom.rv2ide.documentation.DocumentationContentSourceBrotliTemplateDeviceTest \
  dev.acs.ide.test/androidx.test.runner.AndroidJUnitRunner             → OK (2 tests)（Time: 1.369）
```

- 首次运行三个测试类时报 `INSTRUMENTATION_RESULT: shortMsg=Process crashed`，logcat 为 Android 10
  `Timeout waiting for provider dev.acs.ide.shizuku`（`timeout publishing content providers`，进程
  10s 被系统 kill）；`am force-stop dev.acs.ide` 后重跑均通过（非测试异常）。
- 帮助中心「检查文档更新」失败路径：`am start -n dev.acs.ide/com.tom.rv2ide.activities.HelpActivity`
  →「文档」分组有「检查文档更新 / 下载最新的离线帮助内容」→ 点击后副标题 `正在检查更新…` →
  约 24s 后显示 `检查更新失败：无法下载文档包，请检查网络或稍后重试。`；logcat：
  `HelpActivity: Checking for documentation updates` → `DocumentationDbUpdater: Failed to download
  documentation content package from 3 mirror(s)` → `HelpActivity: Documentation update check
  finished: status=DOWNLOAD_FAILED, version=null, message=Download failed`；无崩溃。
- 未验证：`docdb-v1` 未发布，成功下载 → 校验 → `.br` 解压 → 安装 → reload 的实机闭环。

## 发布与实机验证（2026-12-26）

- 发布（授权后执行）：
  - `SOURCE_DATE_EPOCH=1798214400`（固定 2026-12-26 00:00 +0800，否则 `build.py` 写入的
    `changeTime` 每次不同）→ `build.py` / `verify.py`（PASS，pages=20 templates=4 tooltips=5
    bookshelf=2）→ `pack.py` → `documentation.db.br` 21900 bytes，sha256
    `80d26d48dbbbcb9b75e6bb2f4cda2e13baa417fbb2533039bcc6ea26768273bf`；
    `DocumentationDbUpdater.PINNED_SHA256` 更新为同值。
  - 修复 `tools/publish-docdb.ps1` 匹配 `PINNED_SHA256: String = "..."` 的正则（原正则不认类型
    标注，误报「请先填入」）；`publish-docdb.ps1 -DryRun` 通过后正式上传：
    GitHub `706412584/android-acs` Release `docdb-v1` 与 Gitee
    `wu-yongchengsvip_admin/android-acs-mirror` Release `docdb-v1`（id=1515822），两侧同名
    `documentation.db.br`（21900 bytes）+ `documentation.db.br.sha256`；Gitee 下载复核 sha256
    一致，GitHub `gh release view` 显示 `sha256:80d26d48…` / 侧车 `sha256:6c83818a…`。
- 黑鲨 9c18cb30（debug APK 覆盖安装，未卸载/清数据）：
  - 帮助中心 →「检查文档更新」：副标题 `正在检查更新…` → 约 17s 后 `已更新到 3.0.0`
    （Toast 同）；logcat：`HelpActivity: Checking for documentation updates` →
    `DocumentationDbInstaller: Installed documentation.db 3.0.0 (DOWNLOADED)` →
    `DocumentationDbUpdater: ... installed=true, version=3.0.0, status=INSTALLED` →
    `HelpActivity: Documentation update check finished: status=INSTALLED, version=3.0.0`。
  - force-stop 后拉设备库：`DocumentationDatabaseVersion=(3,0,0,'acs','tools/docdb build',1798214400)`、
    `LastChange=('wholedb',1798214400,'acs')`、`Content=20`（110592 bytes）。
- Tooltip UI 交互实机验收（uiautomator2 长按，PopUpWindow 居中）：
  - 主页顶栏文档按钮（`home_docs`）长按 → `help_home`：Level 0 "Open offline help." + `+ 查看更多`
    → Level 1 detail + "Help home" 链接 → 点击后 `HelpActivity` 打开 `/i/index.html`
    （logcat `HelpActivity: Loaded 'http://localhost:6174/i/index.html'`）。
  - 主页 AI 卡片长按 → `ai_agent_input`："Ask the AI Agent." → detail + "AI Agent" → `/i/ai-agent.html`。
  - 编辑器 `MyProject617003` 工具栏「快速运行」长按 → `main_build`："Build and run the open project."
    → detail + "Build and run" → `/i/build-run.html`。
  - 编辑器「同步项目」长按 → `main_sync`："Sync the project with Gradle." → detail + "Build and run"。
  - 点弹窗外空白处关闭；全程无 `No tooltip for ...` / `Failed to show tooltip` 日志。
  - 未单独走查：助手顶栏终端（`editor_terminal`）、补全列表项长按（需打开文件触发补全）、
    站外链接同意弹窗。

## 教程扩充与 docdb-v2 发布（2026-12-26）

- 帮助内容从 4 篇扩为 32 个 Content 行（10 篇双语教程 + 11 个 API 参考页 + `guide.css`）：
  新增 `getting-started`、`editor`、`plugins`、`templates`、`settings`、`faq`（`.html` + `.zh.html`），
  重写 `index`/`build-run`/`terminal`/`ai-agent` 的中英文版（面向新手逐步教程 + 常见问题）；
  `guide.css` 增加列表/代码块/提示样式；`bookshelf.yaml` 扩为 9 本指南 + API 参考。
- `HelpActivity`「使用指南」分组从 3 项扩为 9 项（新手入门/编辑器基础/构建与运行/终端与 Ubuntu/
  AI 助手/插件/模板与新建项目/设置与构建环境/常见问题），新增 `ws_guide_*` 中英字符串。
- `tools/docdb/build.py` `SCHEMA_VERSION=(3,1,0)`；`SOURCE_DATE_EPOCH=1798257600`（2026-12-26 12:00 +0800）
  → `documentation.db` 135168 bytes（pages=32 templates=4 tooltips=5 bookshelf=2）→ `verify.py` PASS
  → `pack.py`：`documentation.db.br` 45654 bytes，sha256
  `d01badbceb347b4f893e1d2e8f0d36d24e46be857d91e60387b5f88f247ce8f8`；内置 seed（`--plain`）
  同步重建为 3.1.0（286720 bytes，changeTime 1798257600）。
- `DocumentationDbUpdater`：`RELEASE_TAG="docdb-v2"`、`PINNED_SHA256=d01badbc…`；`publish-docdb.ps1`
  默认 Tag 改为 `docdb-v2`。`-DryRun` 通过后上传 GitHub `android-acs` 与 Gitee
  `android-acs-mirror` 的 `docdb-v2`（Gitee release id=1516130），两侧同名 `documentation.db.br`
  （45654 bytes）+ `documentation.db.br.sha256`（87 bytes）；Gitee 下载与 `gh release download`
  复核 sha256 一致（GitHub 资产 digest `sha256:d01badbc…`）。`docdb-v1` 保留不删。
- 黑鲨 9c18cb30（debug APK 覆盖安装，未卸载/清数据）：
  - 安装后启动：logcat `DocumentationDbInstaller: Installed documentation.db 3.1.0 (BUNDLED)`；
  - 帮助中心列表显示 9 个指南入口（截图 `verify-help-v2-list.png`、`verify-help-v2-list-bottom.png`），
    点「新手入门」加载 `/i/getting-started.zh.html`（5032 bytes，新 CSS 生效，截图
    `verify-help-v2-getting-started.png`）；「常见问题」加载 `/i/faq.zh.html`；
  - 「检查文档更新」（当前 3.1.0）：Toast/副标题 `已是最新版本（3.1.0）`，logcat `status=UP_TO_DATE`；
  - 把设备库换回 3.0.0（git HEAD 的旧 seed，changeTime 1797617607）后再点「检查文档更新」：
    Toast/副标题 `已更新到 3.1.0`，logcat `Installed documentation.db 3.1.0 (DOWNLOADED)`、
    `status=INSTALLED`；设备库 `(3,1,0,1798257600)`、`Content=32`；清理 `/data/local/tmp/olddoc.db`。

## 未做（Phase 3 其余部分）
- 助手顶栏终端（`editor_terminal`）与补全列表项长按 tooltip 的实机交互未单独走查；站外链接
  同意弹窗未实机验收。
