# 04 Phase 4 / 06 Phase 4 · 插件文档与模板贡献（非 UI 运行时）· 验证记录

> 日期：2026-12-18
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

## 未做 / 说明
- `PluginDocCompat` 目前是明文/恒等编解码桩：与当前明文 seed 库匹配；接入 brotli4j 与真实
  共享字典后需替换为真实字典压缩（否则 `brotli` 列会写入未压缩数据）。
- `IdeTooltipService` 的真实弹窗展示属 UI（当前 plugin-manager 占位 no-op，由 UI 会话接
  `core/idetooltips` + 弹窗）。
- `tools/cgt-export`（可选导出工具）与示例 `.cgt` 三源发布未做。
