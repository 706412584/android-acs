# 04 Phase 4 / 06 Phase 4 · 插件文档与模板贡献（非 UI 运行时）· 验证记录

> 日期：2026-12-18（2026-12-25 补设备端测试与示例插件实机验证；2026-12-26 补插件 tooltip UI 实机交互验收）
> 参考：[04-documentation-db.md](04-documentation-db.md) §5 Phase 4、[06-templates.md](06-templates.md) §5 阶段 4
> 范围：app 侧接线 + 设备端验证；`plugin-manager` 的 `PluginDocumentationManager` /
> `IdeTemplateServiceImpl` / `PluginProjectManager` 已在 P0 移植时落地。

## 04 Phase 4（插件文档贡献）

- `PluginHostRuntime.initialize`：后台加载插件前先 `DocumentationDbInstaller.ensureInstalled(app)`，
  保证插件 tooltip / Tier 3 文档首次加载时 `documentation.db` 已就绪（否则
  `PluginDocumentationManager` 会因库不存在而跳过）。
- 插件文档写入走 `PluginDocumentationManager`（已在 `PluginManager.activateLoadedPlugin` 中
  `installPluginDocumentationAsync`，加载后 `verifyAllPluginDocumentation`，禁用/卸载时清理）。
- 新增 `.github/workflows/docdb.yml`：`tools/docdb/**` 变更时在 CI 上执行
  `build.py → verify.py → pack.py` 并上传产物（04 Phase 4 内容工具链门禁）。
- 设备端测试 `core/app/src/androidTest/kotlin/.../plugins/PluginDocAndTemplateContributionDeviceTest.kt`
  `pluginDocumentationIsWrittenAndRemovedFromDocumentationDb`：
  假 `DocumentationExtension`（1 条 tooltip + 相对按钮 uri）→ `installPluginDocumentation`
  写入 `plugin_<id>` 分类（summary/detail 追加第三方免责声明，按钮 uri 命名空间化为
  `http://localhost:6174/plugin/<id>/index.html`）→ `TooltipQuery` 可查 →
  `removePluginDocumentation` 删除并回调 `onDocumentationUninstall` → 再查抛 `NoTooltipFoundException`。

## 06 Phase 4（插件模板贡献）

- `PluginHostRuntime.initialize`：调用
  `mgr.setTemplateReloadListener { TemplateRegistry.reloadExternal() }`，插件注册/卸载/提取
  `.cgt` 后向导模板列表立即重载（修复 CoGo 未接线 `onTemplatesChanged` 的问题）。
- `extensions.jar` 策略：`ZipRecipeExecutor` 默认不加载 `extensions.jar`（记 warning 跳过，
  不执行任意代码），满足阶段 4 安全约束。
- 设备端测试同文件 `pluginBundledTemplatesAreExtractedCleanedAndNotified`：
  自定义 ClassLoader 提供 `templates/` 清单与 `templates/demo.cgt` →
  `PluginProjectManager.extractBundledCgtTemplates("devicetest", loader)` 在
  `Environment.TEMPLATES_DIR` 生成 `plugin_devicetest_demo.cgt` 并触发重载监听；
  `cleanupPluginTemplates` 删除并再次触发监听。

## 验证命令与结果

```
:core:app:assembleDebug :core:app:assembleDebugAndroidTest --offline  → BUILD SUCCESSFUL
am instrument -w -e class com.tom.rv2ide.plugins.PluginDocAndTemplateContributionDeviceTest \
  dev.acs.ide.test/androidx.test.runner.AndroidJUnitRunner
OK (2 tests)
```

## 04 Phase 4：API 参考内容生成（`tools/docdb/gen_api_reference.py`）

- 新增 `tools/docdb/gen_api_reference.py`：读取 `plugin-api/api/plugin-api.snapshot.txt`
  （`tools/plugin-api-snapshot.py` 产出的源码级公共声明快照），确定性生成
  `tools/docdb/content/pages/api-reference.html`（包索引：10 个包，58 源文件，217 类型，
  495 公共成员）与 `api-<包名>.html`（每包一页，按源文件分节列出类型与公共成员，主类型
  按文件同名优先）。`--check` 对比磁盘文件，缺失/过期/多余时退出 1；默认写入并清理过期
  `api-*.html`。
- `content/pages/index.html` 增加 `api-reference.html` 入口，并把原有 `i/*.html` 链接修正
  为同目录相对路径（页面实际加载在 `http://localhost:6174/i/index.html`）。
- `.github/workflows/docdb.yml`：新增 `gen_api_reference.py --check` 步骤；触发路径增加
  `plugin-api/api/plugin-api.snapshot.txt`。
- 验证：
  ```
  python tools/docdb/gen_api_reference.py          # wrote 11 pages
  python tools/docdb/gen_api_reference.py --check  # Plugin API reference pages OK (11 pages)
  python tools/docdb/build.py --out build/docdb/documentation.db
    → pages=15 templates=3 tooltips=5 dictionary=4087 bytes version=3.0.0
  python tools/docdb/verify.py build/docdb/documentation.db → PASS
  python tools/docdb/pack.py build/docdb/documentation.db   → documentation.db.br 18266 bytes
  ```
  （15 页 = 原有 4 页 + 11 个 API 参考页；所有页面经 brotli 字典压缩并可解码。）

## 04 Phase 4：Bookshelf 种子数据与 `bookshelf.peb`

- 新增 `tools/docdb/content/bookshelf.yaml`（2 个分类：Guides 3 本、Plugin API 1 本，全部指向已生成
  的 `i/*.html`）与 `tools/docdb/content/templates/bookshelf.peb`（`/pr/bs` 使用的 Pebble 模板，
  读取 `result[].category/description/books[].title/description/link/pdf` 上下文）。
- `build.py`：`load_bookshelf()` 校验分类/书名/path；把 `BookCategories` / `Bookshelf` 行写入
  （path 必须命中 `Content.path`，否则构建失败）；bookshelf 数据参与共享字典派生；摘要输出
  `bookshelf=N`。`verify.py` 计数增加 `BookCategories` / `Bookshelf`。
- 验证：`build.py` → `pages=15 templates=4 tooltips=5 bookshelf=2`；`verify.py` →
  `BookCategories=2, Bookshelf=4`、PASS；`pack.py` 产出 `documentation.db.br`（18759 bytes）；
  SQL 查询确认 4 本书的 `Content.path` 均可解析。

## 04 Phase 4 补齐：PluginDocCompat 真实字典压缩 + 示例插件（2026-12-25）

- `plugin-manager/.../utils/PluginDocCompat.kt` 不再是恒等编解码桩：`plugin-manager` 新增
  `implementation(projects.core.documentation)`（无依赖环），兼容层把
  `BrotliDictionaryCodec` / `loadCompressionDictionary` / `expectsCompressionDictionary` 委托给
  `core/documentation` 的 `DocumentationCompression.kt`，`DatabaseVersionResolver` 委托给
  `core/documentation` 的同名实现并保留 `requireKeyedTooltips` 门禁与原有 `ByteArray?` 入口/返回
  类型（插件管理器内部 API/ABI 不变）。
  - v3（major ≥ 2）从库内 `CompressionDictionary(id=1)` 取共享字典（最小 8 字节，直接
    `ByteBuffer` + `PreparedDictionary`，brotli4j q11/w24）压缩 `brotli` 行；无字典/旧版本按普通
    Brotli；声明了字典但不可用（缺表/空行/不足 8 字节）时仍拒绝写入并延后到下次激活；
  - `PluginDocumentationManager.installPluginTier3Documentation` 写入前新增
    `DatabaseVersionResolver.requireKeyedTooltips(db)` 门禁：版本 < 3 拒绝并记日志、不写
    `Content` 行；安装成功继续写代际标记 `TIER3_COMPRESSION_GENERATION = 2`。
- 示例插件 `samples/plugins/doc-contribution-plugin/`：实现 `DocumentationExtension`，id
  `sample.doc-contribution`，贡献 tooltip `overview`（按钮 `index.html`）与 Tier 3 页面
  `src/main/assets/docs/index.html`（`getTier3DocsAssetPath() = "docs"`）。README 给出仓库内
  `includeBuild` 构建与离线/设备端 `plugin-maven-repo.zip` 本地仓库步骤（示例
  `settings.gradle.kts` 自动发现 `build/plugin-sdk/plugin-maven-repo`）。
  - 验证：把 `plugin-maven-repo.zip` 解压到 `build/plugin-sdk/plugin-maven-repo` 后，
    `JAVA_HOME=<JDK17> ./gradlew -p samples/plugins/doc-contribution-plugin assemblePlugin --offline`
    成功产出 `build/plugin/doc-contribution-plugin.cgp`（2026-12-25；APK 内含 `plugin.json`、
    `assets/docs/index.html`、`assets/cgp-build.properties`）。
- 单测/编译（2026-12-25，离线）：
  - `:plugin-manager:testDebugUnitTest --tests "org.appdevforall.codeonthego.plugins.manager.documentation.*"`
    + `PluginLinkageErrorTest`：`PluginDocumentationManagerTier3Test` 3 项（v2/v3 字典读取、7 字节/
    缺失/版本 1 门控、codec 拒绝 <8 字节；v2 与缺字典的 Tier 3 拒绝写入）、
    `PluginTooltipTablesTest` 9 项、`PluginLinkageErrorTest` 2 项全部通过；真实 brotli 字典压缩
    往返依赖 Android 原生库，由设备端测试覆盖；
  - `:plugin-manager:compileDebugKotlin`、`:core:app:compileDebugKotlin`、
    `:core:app:compileDebugAndroidTestKotlin` 通过。
- 设备端新增 `core/app/src/androidTest/kotlin/.../plugins/PluginTier3DocumentationDeviceTest.kt`：
  临时把 seed 库 `text/html` 的 `compression` 设为 `brotli` → `installPluginTier3Documentation`
  写入（`Content.content` 为压缩数据而非原 HTML）→ `DocumentationContentSource` 用真实
  `libbrotli.so` + 同一字典解回原 HTML → `TooltipQuery` 读到插件 tooltip 与命名空间化按钮 URI →
  `verifyAndRecreateTier3Documentation` 幂等 → `removePluginTier3Documentation` /
  `removePluginDocumentation` 清理并恢复 `ContentTypes`。
  运行命令：
  `am instrument -w -e class com.tom.rv2ide.plugins.PluginTier3DocumentationDeviceTest dev.acs.ide.test/androidx.test.runner.AndroidJUnitRunner`
  （已实机运行通过，见下节）。
- `IdeTooltipService` 已由 `plugin-manager` 的 `TooltipManager` shim 委托 `core/idetooltips` 真实
  弹窗（2026-12-20，待实机验证；弹窗 UI 交互未验收）。

## 实机验证（2026-12-25，黑鲨 9c18cb30，Android 10 / SDK 29）

```
am instrument -w -e class com.tom.rv2ide.plugins.PluginDocAndTemplateContributionDeviceTest \
  dev.acs.ide.test/androidx.test.runner.AndroidJUnitRunner      → OK (2 tests)
am instrument -w -e class com.tom.rv2ide.plugins.PluginTier3DocumentationDeviceTest \
  dev.acs.ide.test/androidx.test.runner.AndroidJUnitRunner      → OK (1 test)
```

- 首次运行遇 Android 10 `Timeout waiting for provider dev.acs.ide.shizuku`（`timeout publishing
  content providers`，进程被系统 kill → `Process crashed`）；`am force-stop dev.acs.ide` 后重跑通过。
- 示例插件 `doc-contribution-plugin`（id `sample.doc-contribution`，640216 bytes，旧 `.cgp` 无
  `vcs_revision`/`build_timestamp`）安装 → 写入 → 访问 → 卸载闭环：
  - 推送：`adb push` 到 `/data/local/tmp/doc-contribution-plugin.cgp` → `chmod 644` →
    `adb shell run-as dev.acs.ide cp /data/local/tmp/doc-contribution-plugin.cgp cache/doc-contribution-plugin.cgp`；
    `am start -n dev.acs.ide/com.tom.rv2ide.activities.PluginManagerActivity --es
    pending_install_file_path /data/user/0/dev.acs.ide/cache/doc-contribution-plugin.cgp`（`exported=false`，
    经 root 启动；`pending_install_file_path` 为既有 extra）；确认 sheet「安装插件 / 文档贡献（示例） ·
    AndroidIDE-ACS · 1.0.0 / 文件 doc-contribution-plugin.cgp / 插件标识 sample.doc-contribution /
    插件声明的权限 未声明权限」→ 确认安装 → 列表「已安装 5 个 · 正常启用 5 个」。
  - logcat：`PluginDocManager: Installing 1 tooltip entries for plugin sample.doc-contribution`、
    `Successfully installed documentation`、`Installed 1 Tier 3 documents for plugin
    sample.doc-contribution (skipped=0)`、`[host] Successfully loaded and activated plugin:
    Doc Contribution (Sample) (sample.doc-contribution)`。
  - DB（须 `am force-stop dev.acs.ide` 后 `adb exec-out run-as dev.acs.ide cat databases/documentation.db`，
    经 `adb shell` 的 CRLF 会破坏拷贝）：`Content` 行 `plugin/sample.doc-contribution/index.html`
    （528 bytes，contentTypeID=1 `text/html`，compression `none`，头 `3c21444f` = `<!DOCTYPE ht`）；
    `TooltipCategories` `(2,'plugin_sample.doc-contribution')`；`Tooltips` `(9,2,'overview')`；
    `TooltipButtons` 按钮号 0，description `Open sample page`，uri
    `plugin/sample.doc-contribution/index.html`。
  - WebServer（`HelpActivity.onCreate` 才 `ensureStarted`）：启动后
    `curl http://127.0.0.1:6174/plugin/sample.doc-contribution/index.html` → `HTTP/1.1 200 OK`、
    `Content-Type: text/html; charset=utf-8`、`Content-Length: 528`，返回完整 HTML
    （title "Doc Contribution Sample"）。
  - 插件详情 sheet 无 provenance 块（旧 `.cgp` 缺字段按契约省略）。
  - 卸载：确认「卸载「文档贡献（示例）」？」→ `PluginDocManager: Successfully removed documentation
    for plugin sample.doc-contribution`、`Removed 1 Tier 3 rows ...`、`Plugin uninstall completed
    successfully`；卸载后 DB `Content where path like 'plugin/%'` 为空、plugin tooltip 分类为空、
    按钮 uri 为空；插件目录删除，其余 4 个示例插件保留。

## 插件 tooltip UI 实机验收（2026-12-26，黑鲨 9c18cb30 / Android 10）

- 示例插件 `samples/plugins/doc-contribution-plugin` 新增 `SettingsExtension` 条目与
  `DocContributionFragment`（`PluginScreenActivity` 可打开）：页面按钮「显示插件 tooltip」作为
  anchor 调用 `context.services.get(IdeTooltipService::class.java).showTooltip(button, "overview")`；
  `build.gradle.kts` 增加 `compileOnly("androidx.fragment:fragment:1.6.2")`（与
  `ubuntu-python-service-plugin` 相同的离线缓存对齐）。
- 构建：`JAVA_HOME=D:/android/openjdk17/jdk-17.0.2 ./gradlew -p samples/plugins/doc-contribution-plugin
  assemblePlugin --offline` → `build/plugin/doc-contribution-plugin.cgp`（642708 bytes，含
  `plugin.json` / `assets/docs/index.html` / `assets/cgp-build.properties`）。
- 安装（debug APK `1.0.0+gh.r12-local`）：`adb push` → `run-as dev.acs.ide cp` 到 cache →
  `am start -n dev.acs.ide/com.tom.rv2ide.activities.PluginManagerActivity --es
  pending_install_file_path ...` → 确认安装 → 列表「已安装 5 个 · 正常启用 5 个」；logcat
  `Installing 1 tooltip entries for plugin sample.doc-contribution`、`Successfully installed
  documentation`、`Installed 1 Tier 3 documents ...`。
- 打开示例页：`su -c am start -n dev.acs.ide/com.tom.rv2ide.activities.PluginScreenActivity --es
  org.appdevforall.codeonthego.plugins.extra.PLUGIN_ID sample.doc-contribution --es
  org.appdevforall.codeonthego.plugins.extra.FRAGMENT_CLASS_NAME
  com.example.docsample.DocContributionFragment --es ...TITLE "Doc Contribution"` → 页面显示标题、
  说明与「显示插件 TOOLTIP」按钮。
- 点击按钮（uiautomator2 按 `className=android.widget.Button, textContains=TOOLTIP` 定位）：
  - Level 0 弹窗：标题「提示信息」+ `Doc Contribution sample contributes IDE documentation.` +
    第三方免责声明 +「+ 查看更多」；
  - 点「+ 查看更多」→ Level 1：detail 文本 + 免责声明 + 按钮「Open sample page」；
  - 点「Open sample page」→ `HelpActivity` 加载 `http://localhost:6174/plugin/sample.doc-contribution/index.html`
    （logcat `DocumentationRequestInterceptor: Served '/plugin/sample.doc-contribution/index.html'
    in-process, 543 of 543 bytes`、`HelpActivity: Loaded ... in 5 ms`），页面显示「Doc Contribution
    Sample」及说明文字；
  - 点弹窗外空白（如 `(30, 300)`）→ 弹窗关闭，页面状态「已调用 showTooltip("overview")」；
  - logcat 无 `IdeTooltipService` / `Failed to show tooltip` / `InflateException` 报错。
- 截图（`C:/Users/70641/AppData/Local/Temp/`）：`verify-plugin-tooltip-level0.png`、
  `verify-plugin-tooltip-level1.png`、`verify-plugin-tooltip-open-page.png`、
  `verify-plugin-tooltip-dismissed.png`、`verify-plugin-tooltip-page-status.png`。
- 验收后卸载插件并清理设备临时 `.cgp`（恢复 4 个示例插件基线）。

## 未做 / 说明
- 内置 tooltip 弹窗 UI 已于 2026-12-26 在黑鲨实机验证（`help_home`/`ai_agent_input`/`main_build`/
  `main_sync` 长按 → See more → 链接打开 HelpActivity，见 `04-phase3-verification.md`）；
  `IdeTooltipService` 插件 tooltip 实机 UI 交互同日验收（见上一节）。
- ~~`tools/cgt-export`（可选导出工具）与示例 `.cgt` 三源发布未做~~ → 已完成：`tools/cgt-export` +
  `samples/templates/HelloTemplate.cgt` 由 06 阶段 4 交付，并随 `templates-v1` 发布 GitHub/Gitee
  （见 `06-phase3-verification.md`、`PROGRESS.md`）。
