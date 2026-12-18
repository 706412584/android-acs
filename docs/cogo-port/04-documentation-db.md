# 04 · CoGo 离线文档数据库与应用内帮助 — 完整体系移植设计

> 专题 4 / 9（索引见 [00-overview.md](00-overview.md)）
> 参考仓库：CoGo `appdevforall/CodeOnTheGo`（branch `stage`，本地 `d:\android\projecet_iade\CodeOnTheGo`）
> 目标仓库：ACS `android-acs`（namespace `com.tom.rv2ide`，applicationId `dev.acs.ide`）
> 许可证：两边均为 GPL-3.0，移植代码保留版权头与出处；第三方（Pebble）按其 BSD-3 要求保留 LICENSE/NOTICE。
> 路径约定：未特别说明时，CoGo 路径相对 `CodeOnTheGo/`，ACS 路径相对 `android-acs/`。
> 标注约定：**【源码事实】** = 已在源码/文档中核实，附 `file:line`；**【设计建议】** = 本文提出的方案，尚未实现；**【不确定】** = 无法从本地源码确认，需进一步核实。

---

## 0. 摘要

CoGo 的「应用内帮助」是一套**以单个预构建 SQLite 库 `documentation.db` 为唯一内容源的完整体系**，不是零散的帮助页面：

- **内容层**：`documentation.db` 是一个星型 schema 的预构建库（schema 由外部仓库 `OfflineDocumentationTools` 拥有，CoGo 运行时绝不建表/迁移）。两张事实表：`Content`（Tier 3 网页/静态资源，3 万+ 行，Brotli 共享字典压缩、>1 MB 分片、`templateId` 指向 Pebble 模板）与 `Tooltips`（Tier 1/2 文本，v3 拆成 `Tooltips` + `TooltipTexts` + `TooltipButtons` + 查表维度）。版本由 `DocumentationDatabaseVersion` 表判定（MAJOR 2 = 字典 Brotli，MAJOR 3 = keyed tooltips + 模板也压缩）。
- **运行时层**：`common` 的 `DocumentationContentSource` 是唯一读取管线（查行、分片重组、字典 Brotli 解码、Pebble 渲染、调试库切换、文件重写重开）；`DocumentationRequestInterceptor` 在 WebView 的 `shouldInterceptRequest` 内直接应答（无 socket），`app` 的 `WebServer` 在 `localhost:6174` 提供 HTTP 回退与 `/pr/` 调试端点；两者共用同一 URL 空间与同一内容源语义。`idetooltips` 的 `ToolTipManager` + `TooltipQuery` 按 `(categoryId, tag)` 查 Tier 1/2 并弹出 `PopupWindow`（Tier 1 summary → See more → Tier 2 detail + Tier 3 链接）。`OffDeviceRequests` 把文档 WebView 锁在设备内。
- **安装层**：`documentation.db` 作为资产随 APK 分发（release 为 `documentation.db.br`），由 `BundledAssetsInstaller` / `SplitAssetsInstaller` 在首次安装时解压到 `Environment.DOC_DB = context.getDatabasePath("documentation.db")`；**更新 App 不会替换已安装的库**（已知粗糙边缘）。`/sdcard/Download/documentation.db` 可在运行时按 mtime 覆盖安装库（调试用，`adb push` 保留源 mtime 是坑）。
- **生产链**：外部 `OfflineDocumentationTools`（`docdb-studio` GUI、ingest 脚本、Dokka 插件 `Dokka-plugin-kdoc2json`、schema 所有权、字典 remint）维护主库（存于 Google Drive）；CI `compress_docdb.yml` 每日重 mint 字典并 Brotli 压缩，`release.yml` / `generate_assets.yml` 从 Drive 取库，`dev-assets` 存 debug/release 资产镜像。`docs/docdb/` 放一次性 SQL/页面脚本。
- **插件贡献**：`plugin-manager` 的 `PluginDocumentationManager` 向**同一个 `documentation.db`** 写入（`OPEN_READWRITE`）：tooltip 按 `plugin_<pluginId>` 类别整类替换，Tier 3 资源写到保留路径前缀 `plugin/<pluginId>/...`；旧的 `plugin_documentation.db` 已废弃并在 `initialize()` 删除。

**ACS 现状**：确认**完全没有**文档数据库、没有本地文档 Web 服务器、没有 tooltip 体系（现有 `HoverTooltipManager`/`CompletionTooltipManager` 只是 LSP 文本浮层，不是 `documentation.db` 驱动）。可复用的基础设施很完整：`MirrorSources` + `ReleaseAssets`（多源下载 + sha256 钉死）、`Environment`、`data/common` 资产机制、`tools/` 工具链、`termux` 资产/idesetup 流程、WebView 多个现成用法、JUnit 单测体系。

**移植核心结论**：

1. **运行时逐字对齐 CoGo v3 语义**（schema、版本判定、字典压缩、分片、模板、拦截器/WebServer、tooltip 查询、调试覆盖），但放到 ACS 自己的模块/包（建议新增 `core/documentation`、`core/idetooltips`，`WebServer`/`HelpActivity` 放 `core/app`），不把重型依赖塞进 `core/common`。
2. **内容自建，不照搬 CoGo 的数百 MB 数据**：CoGo 库在 Google Drive（国内不可达）、体积大、内容来源/许可复杂；改为 ACS 自建 `tools/docdb/` 工具链，产出**同 schema v3** 的小型核心库（随包或按需下载），保留未来导入第三方内容包的能力（许可审查 + `verify.py` 门禁）。
3. **修复 CoGo 已知坑**：安装/更新与 JDK/SDK 解耦、版本比较不降级、原子替换、sidecar 元数据（不依赖 mtime）、`ToolTipManager` 不在静态初始化读 `Environment.DOC_DB`、调试覆盖比较 mtime+size。
4. **分 5 个阶段**（Phase 0 工具链/契约 → Phase 1 最小闭环 → Phase 2 传输/安全/调试覆盖 → Phase 3 tooltip/代码补全/内容包更新 → Phase 4 插件贡献，依赖 01 插件体系），每阶段都是可运行闭环。

**主要风险**：内容版权与来源、brotli4j Android 原生库（arm64/armv7）与 Pebble 移植、APK 体积与离线首装体验的取舍、`/sdcard/Download` 在 targetSdk 28 下的存储权限、插件贡献依赖 01。

---

## 1. 系统边界与目标

### 1.1 完整体系包含（本专题范围）

1. **数据层**：`documentation.db` schema（v3）：`Content` / `ContentTypes` / `Languages` / `Templates` / `Tooltips` / `TooltipTexts` / `TooltipCategories` / `TooltipButtons` / `TooltipButtonNumbers` / `TooltipButtonDescriptions` / `TooltipButtonUris` / `DocumentationDatabaseVersion` / `CompressionDictionary` / `Bookshelf` / `BookCategories` / `LastChange`，以及版本判定、字典压缩、分片、模板渲染等契约。
2. **内容生产链**：schema 所有权与生成工具（CoGo 是外部 `OfflineDocumentationTools`）；ACS 对应自建 `tools/docdb/`：页面/HTML/模板/tooltip 源 → `documentation.db` → 校验 → Brotli 打包 → 发布。
3. **运行时读取层**：`DocumentationContentSource`（查行、分片、字典解码、Pebble 渲染、调试库/文件重写切换）、`DatabaseTemplateLoader`、`RangeResponse`、`ContentTypeHeaders`、`DatabaseVersionResolver`、`DocumentationCompression`。
4. **传输层**：`DocumentationRequestInterceptor`（WebView 进程内应答，支持 206 Range）与 `WebServer`（`localhost:6174`、`/pr/` 调试端点、bookshelf 模板渲染）。
5. **帮助 UI**：`HelpActivity`（WebView）、`FAQActivity`（可选）、tooltip WebView 片段/弹窗、`OffDeviceRequests`（离线拦截、外链确认、代理拦截）。
6. **Tooltip 体系**：`idetooltips` 模块：`ToolTipManager`、`TooltipQuery`、`IDETooltipItem`、`TooltipCategory`、`TooltipTag`、长按辅助（`ViewUtils`）、tooltip 弹窗布局与字符串模板；含**代码补全 tooltip**（长按补全项按 `(category, tag)` 查询）。
7. **安装/更新层**：资产安装（首次/更新/调试覆盖）、`Environment.DOC_DB`、版本与 sha256 元数据、多源下载（复用 `MirrorSources`/`ReleaseAssets`）。
8. **插件贡献**（依赖 01 插件体系）：`DocumentationExtension` 契约、`PluginDocumentationManager`（tooltip 写库 + Tier 3 写库 + 压缩代际标记）、`PluginTooltipTables`、`Tier3AssetWalker`、`ExtensionToContentTypeResolver`、`IdeTooltipService`。
9. **治理**：schema/版本政策、调试旗标、测试与验收、文档。

### 1.2 非目标

- 不改变 ACS 现有的 LSP hover/completion 浮层语义（`HoverTooltipManager`、`CompletionTooltipManager`）——只在补全窗口的长按行为上接入文档 tooltip，作为可选增强。
- 不引入 Room 或把 `documentation.db` 变成 ACS 自有 schema；schema 仍由外部工具链拥有，App 只读（插件写入是唯一受控例外）。
- 不做在线文档站、不做云端同步；帮助内容全部离线。
- 不在首版实现多语言内容（CoGo 的 `UNIQUE(path)` 也不支持，见 7.3）。
- 不复制 CoGo 的 `documentation.db` 数据（理由见 4.4）。
- 不把插件体系本身纳入本专题（那是 01）；Phase 4 只在 01 落地后接入。

---

## 2. CoGo 现状架构

### 2.1 模块与数据流总览

【源码事实】涉及模块与位置：

| 模块 | 关键类/文件 | 职责 |
|---|---|---|
| `common` | `documentation/DocumentationContentSource.kt`、`DocumentationRequestInterceptor.kt`、`DatabaseTemplateLoader.kt`、`RangeResponse.kt`、`OffDeviceRequests.kt`、`utils/DatabaseVersionResolver.kt`、`DocumentationCompression.kt`、`ContentTypeHeaders.kt`、`utils/Environment.java` | 唯一内容读取管线、版本/压缩/模板、WebView 拦截、离线拦截 |
| `app` | `localWebServer/WebServer.kt`、`assets/BundledAssetsInstaller.kt`、`SplitAssetsInstaller.kt`、`AssetsInstallationHelper.kt`、`AssetsInstaller.kt`、`viewmodel/InstallationViewModel.kt`、`activities/MainActivity.kt`（`startWebServer`）、`activities/editor/FAQActivity.kt`、`fragments/IDETooltipWebViewFragment.kt` | HTTP 回退、首次安装、Activity 接入 |
| `common`（活动） | `activities/editor/HelpActivity.kt` | 帮助 WebView（在 common 模块内） |
| `idetooltips` | `ToolTipManager.kt`、`TooltipQuery.kt`、`IDETooltipItem.kt`、`TooltipCategory.kt`、`TooltipTag.kt`、`utils/ViewUtils.kt` | Tier 1/2 查询与弹窗、长按帮助 |
| `plugin-api` | `plugins/extensions/DocumentationExtension.kt`、`plugins/services/IdeTooltipService.kt` | 插件文档/tooltip 契约 |
| `plugin-manager` | `documentation/PluginDocumentationManager.kt`、`PluginTooltipTables.kt`、`Tier3AssetWalker.kt`、`ExtensionToContentTypeResolver.kt`、`PluginTooltipNaming.kt` | 插件文档写入 `documentation.db` |
| `subprojects/pebble` | vendored Pebble 4.1.1（BSD-3，含 Android `LexerImpl` 性能修补） | 模板引擎 |
| `resources` | `res/values/strings.xml`（`tooltip_html_template`、`docs_url` 等） | tooltip/帮助文案 |

【源码事实】数据流（Tier 3）：

```
WebView (HelpActivity / FAQActivity / tooltip fragment)
  ├─ shouldInterceptRequest → DocumentationRequestInterceptor.intercept()
  │      └─ DocumentationContentSource.lookupRequestPath(path)
  │             ├─ Content 行查询（raw → percent-decoded）
  │             ├─ readChunks() 重组 >1MB 分片
  │             ├─ BrotliDictionaryCodec（按版本决定是否挂字典）
  │             ├─ templateId>0 → Pebble 渲染（DatabaseTemplateLoader 读 Templates）
  │             └─ debug db / 安装文件重写 的切换（读锁/写锁）
  └─ 未命中/未拦截 → WebServer (localhost:6174) → 同一个 DocumentationContentSource
```

【源码事实】Tier 1/2 数据流：UI 控件长按（`ViewUtils.showTooltipIfPresent` / `displayTooltipOnLongPress`）→ `ToolTipManager.showTooltip(context, anchor, category, tag)` → `getTooltip`（IO 线程）→ `readTooltip` → `queryTooltip` + `queryTooltipButtons` → 弹出 `PopupWindow`（Level 0 summary → See more → Level 1 detail + 链接 → `HelpActivity.launch`）。

### 2.2 `documentation.db` schema 与契约

【源码事实】`docs/documentation-database.md:5`：这是**预构建数据库**，CoGo 运行时**从不创建或迁移 schema**（ADR 0001 例外 3，`docs/adr/0001-prefer-room-for-persistence.md:19-39`）；schema 归 `OfflineDocumentationTools`（`docdb-studio`）所有，**不能从本仓库改 schema**。唯一写者是 `PluginDocumentationManager`（`docs/documentation-database.md:93-99`）。

#### 2.2.1 表结构（文档版本 3）

【源码事实】`docs/documentation-database.md:14-89`，以下 DDL 与约束均出自该文档（与源码查询一致）：

**Tier 3 事实表 `Content`**（`:20-32`）：

```sql
CREATE TABLE Content (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    path TEXT NOT NULL,
    languageID INTEGER NOT NULL,
    content BLOB NOT NULL,
    contentTypeID INTEGER NOT NULL,
    templateId INTEGER,
    FOREIGN KEY (languageID) REFERENCES Languages(id),
    FOREIGN KEY (contentTypeID) REFERENCES ContentTypes(id),
    UNIQUE(path)
);
```

- `path` 是查找键（`UNIQUE(path)` 即索引），带短前缀避免不同文档集冲突，如 `k/index.html`（Kotlin）vs `j/index.html`（Java）（`:36`）；`WebServer`/拦截器按请求路径匹配它。
- `content` 按 `ContentTypes.compression` 压缩：文本类 Brotli（对 `CompressionDictionary` 共享字典，MAJOR ≥ 2），图片/视频/字体按格式压缩（`:37`）。
- >1 MB 的内容拆行：首行路径为 `path`，续行 `path-1`、`path-2`…（`languageId = 1`），由 `DocumentationContentSource` 重组（`:37`；`DocumentationContentSource.kt:689-709,875,900`）。
- `templateId`：`0`/未设 = 传统 HTML；正数 = `content` 是 JSON 事实数据，用 `Templates` 中对应 Pebble 模板渲染（`:38`）。
- `UNIQUE(path)` 拒绝同路径多语言；目前只有 `EN-us`（`:39`）。

**维度表**：`Languages(id, value)`（4 字母码如 `EN-us`）、`ContentTypes(id, value, compression)`（MIME + 压缩方案，约 30 行）（`:41`）。

**Tier 1/2 事实表 `Tooltips`（v3，ADFA-3305）**（`:45-73`）：

```sql
CREATE TABLE TooltipTexts (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    summary TEXT NOT NULL,
    detail TEXT NOT NULL
);
CREATE TABLE Tooltips (
    id INTEGER NOT NULL,
    categoryId INTEGER NOT NULL,
    tag TEXT NOT NULL,
    PRIMARY KEY (categoryId, tag),
    FOREIGN KEY(categoryId) REFERENCES TooltipCategories(id),
    FOREIGN KEY(id) REFERENCES TooltipTexts(id)
) WITHOUT ROWID;
CREATE TABLE TooltipButtons (
    tooltipId INTEGER NOT NULL,
    buttonNumberId INTEGER NOT NULL,
    descriptionId INTEGER NOT NULL,
    uriId INTEGER NOT NULL,
    PRIMARY KEY (tooltipId, buttonNumberId),
    FOREIGN KEY(tooltipId) REFERENCES TooltipTexts(id),
    FOREIGN KEY(buttonNumberId) REFERENCES TooltipButtonNumbers(id),
    FOREIGN KEY(descriptionId) REFERENCES TooltipButtonDescriptions(id),
    FOREIGN KEY(uriId) REFERENCES TooltipButtonUris(id)
) WITHOUT ROWID;
-- 另有 TooltipButtonDescriptions(id INTEGER PRIMARY KEY, description)、TooltipButtonUris(id INTEGER PRIMARY KEY, uri)、TooltipButtonNumbers(id)、TooltipCategories(id, category)
```

- `summary` = Tier 1（初始弹窗），`detail` = Tier 2（See more 后）；两者可含 HTML（`:75`）。
- 按 `(categoryId, tag)` 查（IDE 在控件上打 tag）；`Tooltips` 以该键为主键，`TooltipTexts` 按 id 取文本；v3 拆分是为了避免 `WITHOUT ROWID` 大行溢出页开销（`:76-77`）。
- 新 tooltip 的 id 来自 `TooltipTexts`（`AUTOINCREMENT`）；`Tooltips` 无 rowid，插入不返回 id（`:77`；`PluginTooltipTables.kt:177-188`）。
- `TooltipButtons` 按 `(tooltipId, buttonNumberId)` 存储并天然有序；description/uri 去重存查表；按钮 uri 应能解析到 `Content.path`（去掉 `?query`/`#fragment`）（`:79`）。
- `TooltipButtonNumbers(id)` 只用于固定多按钮显示顺序（`:80`）。

**支撑表**：

- **`DocumentationDatabaseVersion(major, minor, patch, who, comment, changeTime)`**（`:84`）：数据库自身的 semver（ADFA-5220），契约上**恰好一行**（`populate_db.py` 替换而非追加）；读方取 `ORDER BY changeTime DESC, rowid DESC LIMIT 1`（不取 `MAX(major)`，因为降级重建要读成降级）；`resolveMajorVersion` 对多行告警；表缺失/空返回 null。**MAJOR ≥ 2** = brotli `Content` 行用共享字典压缩；**MAJOR ≥ 3** = tooltip 为上述 keyed 形态、且所有模板被压缩。
- **`CompressionDictionary(id, data)`**（`:85`）：单行（`id INTEGER PRIMARY KEY CHECK (id = 1)`），存所有字典压缩 `Content` 行/模板使用的原始 Brotli 字典。字典与内容版本锁在一起；`remint_dictionary.py` 重训时同事务重压所有行与模板（`OfflineDocumentationTools` #48）。读方/写方共用 `:common` 的 `loadCompressionDictionary`；`DocumentationContentSource` 在切换库后首次读取时才懒加载（且仅当 `MAJOR ≥ 2`），按库缓存。
- **`Templates(id, name, content)`**（`:86`）：`id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, content BLOB NOT NULL, UNIQUE('name')`（SQLite 把 `'name'` 解析为列名）；模板间引用按 `name`（ADFA-5405），扁平命名空间无目录/前后缀；从 v3 起 `content` 也是对该库字典 Brotli 压缩的 UTF-8 文本（低于 3 为纯 UTF-8，`expectsCompressedTemplates`）；引用了不存在的名字会让请求失败（ADFA-5405 前会静默把名字当模板体）。
- **`Bookshelf(contentID, bookCategoryID, title, description)` / `BookCategories(id, category, description)`**（`:87`）：Dynamic Bookshelf，PDF 等书籍与 `Content.id` 关联；两个 trigger 在 PDF 行增删时同步；title/description 需手填。
- **`LastChange(documentationSet, changeTime, who)`**（`:88`）：`docdb-studio` 编辑审计；`DatabaseVersionResolver` 读 `documentationSet = 'wholedb'` 行报告构建/编辑戳（缺省回退最近一行）。
- 其他 `ide_tooltip_table`、`PUCC` 为历史/示例表，不在活跃查找路径（`:89`）。

#### 2.2.2 版本判定

【源码事实】`common/src/main/java/org/appdevforall/codeonthego/utils/DatabaseVersionResolver.kt`：

- 常量：`MAJOR_VERSION_WITH_COMPRESSION_DICTIONARY = 2`（`:22`）、`MAJOR_VERSION_WITH_KEYED_TOOLTIPS = 3`（`:28`）、`MAJOR_VERSION_WITH_COMPRESSED_TEMPLATES = 3`（`:35`）。
- `resolveDatabaseVersion(db)`（`:66-96`）：读 `LastChange` 的 `wholedb` 行格式化为版本戳；缺失回退 `LastChange` 最新行；都没有/异常返回 `Version Unknown`。
- `resolveMajorVersion(db)`（`:114-149`）：先查 `sqlite_master` 是否有 `DocumentationDatabaseVersion` 表（无 → null）；再 `ORDER BY changeTime DESC, rowid DESC LIMIT 1` 取 major，多行告警，NULL 告警并返回 null。**刻意不 catch 异常**（调用方按库缓存结果，瞬态 SQLite 错误不能被固化成「无版本」）。
- `requireKeyedTooltips(db)`（`:157-163`）：若声明版本为 null 或 < 3，抛 `IllegalStateException`（tooltip 读写入口先调用）。

#### 2.2.3 压缩、分片与模板

【源码事实】`common/src/main/java/org/appdevforall/codeonthego/utils/DocumentationCompression.kt`：

- `loadCompressionDictionary(db)`（`:63-111`）：先看 `resolveMajorVersion`，`null` 或 `< 2` → 返回 null 并 warn（按无字典 Brotli 处理）；再确认 `CompressionDictionary` 表存在、`id = 1` 行存在、`data` 非 NULL、长度 ≥ `MIN_DICTIONARY_BYTES = 8`（`:21`）；返回 `toDirectByteBuffer(bytes)`（`:31-35`，`attachDictionary` 要求 direct buffer 且 capacity 恰等于 size）。**不 catch 异常**（瞬态失败不能被缓存成「无字典」，否则读方/写方会不一致）。
- `expectsCompressionDictionary(db)`（`:124-127`）：`major >= 2`。写方用它区分「合法无字典」与「声明了却缺失的损坏库」。
- `expectsCompressedTemplates(db)`（`:134-137`）：`major >= 3`。
- `BrotliDictionaryCodec(dictionary: ByteBuffer?)`（`:148-269`）：
  - 构造时 `require` 字典为 direct 且 ≥ 8 字节（`:157-162`）。
  - `preparedDictionary` 懒生成（编码用，`:170-172`）；`warmUp()` 提前构建（`:182-185`，避免在写事务内做 ~780 KB 分配）。
  - `compress(input)`（`:191-199`）使用 `Encoder.Parameters().setQuality(11).setWindow(24)`（`:265-267`，与离线管线一致），挂 prepared dictionary。
  - `decompress(input)`（`:221-236`）：`BrotliInputStream` + `attachDictionary` + `readBytes()`；无重试逻辑（v2+ 的 brotli 行一律按字典压缩，不再猜测）。
  - `ensureBrotliAvailable()`（`:254-260`）：触发 `Brotli4jLoader.ensureAvailability()`，把 `UnsatisfiedLinkError` 转成 `IOException`（避免 `Error` 逃出 catch 杀进程）。
- 分片：`DocumentationContentSource.CONTENT_CHUNK_SIZE = 1024 * 1024`（`:875`）；`readChunks`（`:689-709`）仅在首块大小恰为 1 MiB 时继续读 `path-1`、`path-2`…（查询 `SELECT content FROM Content WHERE path = ? AND languageId = 1`，`:900`），保持 `List<ByteArray>` 避免拼接峰值（注释 `:683-688`）。
- 模板渲染：`DocumentationContentSource`（`:163-908`）
  - `DatabaseTemplateLoader`（`documentation/DatabaseTemplateLoader.kt:52-157`）按 `Templates.name` 精确查找（`:152`），`resourceExists` 计数判重（`:155`），每次加载经 `decode`（v3 解码、v2 原样）；所有失败包成 `LoaderException` 并带模板名。
  - Pebble 引擎：`PebbleEngine.Builder().loader(templateLoader).maxRenderedSize(4 * 1024 * 1024).build()`（`DocumentationContentSource.kt:243-248,891`）；`gson` 用 `LONG_OR_DOUBLE`（`:254-259`）。
  - `render`（`:569-582`）用 `templateNames`（`ConcurrentHashMap<Int,String>`，`:252`）缓存 id→name；`renderNamed`（`:596-631`）校验 JSON 上下文非空、把 `PebbleException` / `StackOverflowError` 包成 `TemplateRenderException`；`clearTemplateCache()` 在写锁下清 `templateNames` + engine 的 templateCache/tagCache（`:423-431`）。
  - `templateId > 0` 时 `render(...)`；`templateId <= 0` 直接返回解码后的字节（`:515-518`）。
  - Help+Manual 的 `jstopics/X.js` 虚拟渲染：`lookupRequestPath` 在 raw/percent-decoded 都未命中后，用 `helpmanual-jstopic.peb` 从 `helpmanual-topic.peb` 页面 JSON 渲染 `text/javascript`（`:330-344,544-560,902-906`）。
  - 查找：`lookupRequestPath(rawPath)` 先查 raw（存储路径本身是 percent-encoded），未命中再 percent-decoded（保留字面 `+`，畸形转义按原样）；两传输共用（`:330-360`）。
  - 线程安全：`ReentrantReadWriteLock`，`lookup`/`withDatabase` 持读锁；切换库持写锁；`openIfNeeded`/`swapDatabaseIfChanged` 在拿读锁之前执行（不可升级，`:301-320,755-759`）；切换检查 1 秒限频（`swapCheckDue`，`:766-771`）。
  - 调试库切换：`swapDebugDatabaseIfNewer`（`:778-800`）比较 `debugDatabaseFile.lastModified() > databaseTimestamp`；失败记录 `failedDebugSwapTimestamp` 避免反复重试；`reopenInstalledDatabaseIfRewritten`（`:805-829`）在活动库是安装库且文件 mtime 变化时重开（安装器流式写入时失败后等时间戳再变）。
  - `switchToDatabase`（`:840-872`）：先开新库再关旧库；重置 `codec`/`codecStale`/`templatesCompressed`、清模板缓存、`generation++`。

#### 2.2.4 插件命名空间与写库

【源码事实】`plugin-manager/src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/documentation/`：

- **没有独立的 `plugin_documentation.db` schema**：`PluginDocumentationManager` 打开的就是 `documentation.db`（`databaseName = "documentation.db"`，`:47-62`）；`initialize()` 会删除遗留的 `plugin_documentation.db`（`:69-80`）。插件写入**同一个库**，用命名空间隔离：
  - tooltip 类别：`plugin_<pluginId>`（`PluginTooltipNaming.kt:15`，前缀 `PLUGIN_CATEGORY_PREFIX = "plugin_"`）。
  - Tier 3 路径：`plugin/<pluginId>/<relative-path>`（`DocumentationExtension.kt:43-50`；`PluginDocumentationManager.kt:303,509-514`）。
- `installPluginDocumentation`（`:85-127`）：调用 `plugin.onDocumentationInstall()`；`getTooltipEntries()`；在单个事务里 `writePluginTooltips(db, pluginCategory(pluginId), ...)`；每条 tooltip 的 summary/detail 追加第三方免责声明（`:113-114`）。
- `PluginTooltipTables.writePluginTooltips`（`PluginTooltipTables.kt:36-63`）：先 `requireKeyedTooltips(db)`；按类别删旧（`deleteCategoryTooltips`，`:78-87`：先删 buttons、texts、tooltips、category）；`TooltipButtonDescriptions`/`TooltipButtonUris` 去重（`textIds` 分块 500 查询 + 缺则插入，`:101-121`）；`insertTooltip`（`:152-189`）从 `TooltipTexts` 取新 id（`AUTOINCREMENT`），再插 `Tooltips`；最后 `deleteUnusedButtonText`（`:91-94`）清理无引用文本。
- `installPluginTier3Documentation`（`:181-369`）：
  - 资产目录来自 `plugin.getTier3DocsAssetPath()`；用 `AssetManager` 反射 `addAssetPath` 只打开插件 APK（`openPluginOnlyAssets`，`:494-503`）。
  - 字典处理（`:221-243`）：能读到字典 → 按字典压缩；无字典且 `!expectsCompressionDictionary` → 明文 brotli（兼容旧库）；**声明了应有字典却读不到 → 放弃安装并返回 false**（等下次激活重试，不写明文）。
  - 遍历资产（`Tier3AssetWalker.walk`）：每个资产上限 10 MiB（`Tier3AssetWalker.kt:31`）；按扩展名查 `ContentTypes`（`ExtensionToContentTypeResolver.kt:17-60`，含 `map/md/woff/woff2/ttf/otf/mjs/wasm` 回退表）；路径规范化禁止 `..`（`:566-572`）；`compression == "brotli"` 时 `codec.compress`。
  - 所有压缩在事务外完成（避免 quality 11 持写锁阻塞 WebServer 读者，`:257-262`），累计暂存上限 `MAX_STAGED_BYTES = 32 MiB`（`:44`）；超限整单失败（不提交子集）；全部资产被跳过也失败（不删旧内容）。
  - 事务内：`removePluginTier3Internal` + `insertContentChunked`（`:517-542`，按 1 MiB 分片；若大小恰为 1 MiB 整数倍会补一个空尾块 `:539-541`）。
  - 提交后用 `SharedPreferences("plugin_tier3_docs")` 记 `TIER3_COMPRESSION_GENERATION = 2`（`:37,447-466`），`commit()` 落盘；代际 1 为旧明文 brotli。`verifyAndRecreateTier3Documentation`（`:413-432`）在缺失或代际不符时重装。
- `removePluginDocumentation` / `removePluginTier3Documentation`（`:132-164,374-406`）：事务删除并清代际标记。
- 插件契约 `DocumentationExtension`（`plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/extensions/DocumentationExtension.kt:10-96`）：`getTooltipCategory()`、`getTooltipEntries(): List<PluginTooltipEntry>`、`onDocumentationInstall()`、`onDocumentationUninstall()`、`getTier3DocsAssetPath(): String?`；`PluginTooltipEntry(tag, summary, detail, buttons)`；`PluginTooltipButton(description, uri, order, directPath)`（`directPath=true` 或 `/` 开头 → 根路径，含 `://` 原样，否则前缀 `plugin/<pluginId>/`，`PluginDocumentationManager.kt:589-599`）。
- `IdeTooltipService`（`plugin-api/.../services/IdeTooltipService.kt`）：插件调用 IDE tooltip（`showTooltip(anchorView, category, tag)`，`ide/java/kotlin/xml` 读 IDE 文档，其它读插件自己的条目；`showTooltip(anchorView, tag)` 读插件自己的条目）。

### 2.3 运行时读取链路

#### 2.3.1 `DocumentationContentSource`

见 2.2.3。补充要点：

- 公开 API：`open()`（`:272-278`）、`lookup(path)`（`:287`）、`lookupRequestPath(rawPath)`（`:330-344`）、`refreshDatabase()`（测试 seam，`:370-373`）、`withDatabase(block)`（`:382-392`）、`renderNamedTemplate(name, path, contextJson)`（`:411-415`）、`clearTemplateCache()`（`:423-431`）、`close()`（`:450-460`）。
- 结果类型：`DocumentationLookup`（`Found(content)` / `NotFound` / `Ambiguous(rowCount)` / `Failed(cause)`，`:95-112`）；`DocumentationContent(bytes, mimeType)`（`:90-93`）。
- `readContent`（`:486-520`）：先 best-effort `codec(database)` 预热字典（失败只 warn，不使 `compression='none'` 行失败）；查询 `Content C, ContentTypes CT WHERE C.contentTypeID = CT.id AND C.path = ?`（`:893-898`）；多行 → `Ambiguous`；解码后若 `templateId > 0` 渲染。
- 查询模板名：`templateName`（`:649-681`）按 `Templates.id` 查，多行/缺失/NULL 名均抛 `TemplateRenderException`（消息可安全进 HTTP 响应体，不含 SQL/路径）。

#### 2.3.2 `DocumentationRequestInterceptor`

【源码事实】`common/src/main/java/org/appdevforall/codeonthego/documentation/DocumentationRequestInterceptor.kt`：

- 构造 `DocumentationRequestInterceptor(contentSource)`（`:43-45`）；`intercept(request)`（`:60-72`）捕获 `Throwable`（含 OOM/StackOverflow），失败返回 null 回退 WebServer。
- `contentFor`（`:79-96`）：`disabled` 哨兵（`Download/CodeOnTheGo.nointercept`，`:50,173`）存在 → null；仅 GET（`:81`）；`host == "localhost" && port == 6174`（`:84,174-175`）；取 `url.encodedPath` 去掉前导 `/`（`:89`）；空路径或 `pr/` 前缀 → null（`:90`）；`lookupRequestPath`，仅 `Found` 返回。
- `replyFor`（`:105-125`）+ `RangeResponse`（`RangeResponse.kt:28-150`）：单个可满足 Range → 206 + `Content-Range`，body 截到 range 末字节（因为 WebView 会按 range 截流，200 会导致从中间开始）；多 range/畸形/不可满足按 WebView 语义处理（`RangeResponse.of`，`:47`）；统计 `servedRequests/servedBytes`。
- `response`（`:145-158`）：`WebResourceResponse(type, charset, status, reason, headers, ByteArrayInputStream(bytes, 0, reply.streamLength))`；MIME 拆分用 `ContentTypeHeaders.typeAndCharset`（`ContentTypeHeaders.kt:66`）。
- 共享实例 `shared`（`:200-219`）：单例（一个数据库句柄 + 一份字典），`Environment.DOC_DB` 未设置时返回 null 并下次重试（不能用 `lazy`，会缓存 null）；`isSharedInitialized`（`:227-228`）；`clearSharedTemplateCache`（`:235-238`）。
- `servedSummary()`（`:128-133`）。

#### 2.3.3 `localWebServer` / `WebServer`

【源码事实】`app/src/main/java/org/appdevforall/codeonthego/localWebServer/WebServer.kt`：

- `ServerConfig`（`:29-52`）：`port = 6174`、`databasePath`、`fileDirPath`、`bindName = "localhost"`、`debugDatabasePath = /sdcard/Download/documentation.db`、`debugEnablePath = .../CodeOnTheGo.webserver.debug`、`experimentsEnablePath = .../CodeOnTheGo.exp`、`clearCacheEnablePath = .../CodeOnTheGo.webserver.cs0`、`projectDatabasePath = /data/data/org.appdevforall.codeonthego/databases/RecentProject_database`（注释「hack code」）、`debugDatabaseCheckIntervalMs = 1000`。
- 自己构造 `DocumentationContentSource(File(config.databasePath), File(config.debugDatabasePath), interval)`（`:114-119`）；`start()` 打开 contentSource、绑定 `InetSocketAddress(bindName, port)`、进入 `acceptLoop`（`:360-418`）；`acceptLoop` 对 `accept()` 失败做 50ms→2s 指数退避并持续重试（`IOException` 也算，`:216-311`，修 ADFA-5242）；`stop()` 置 `stopRequested` 并关监听 socket（`:197-207`）。
- 请求处理（`:484-541`）：仅支持 GET（否则 501），丢弃 `?` 查询串；`serveRequest`（`:550-601`）：`pr/` 前缀优先（`:556-566`）：
  - `pr/bs`：bookshelf（`renderNamedTemplate("bookshelf", ...)` + `readBookshelf` 组装 JSON，`:860-1040`；避免 JSON1 函数，纯关系查询 + gson）。
  - `pr/db`：`LastChange` 最近 20 行 HTML 表（`:644-753`）。
  - `pr/pr`：读取 `config.projectDatabasePath` 的 `recent_project_table`（`:823-849,1053-1115`）。
  - `pr/ex`：返回实验 CSS（`:805-814`）。
  - 其它 `pr/` → 404。
- 普通路径：`contentSource.lookupRequestPath(path)`（`:570`）；`Found` → 200（`ContentTypeHeaders.headerValue`，`:608-634`）；`NotFound` → 404；`Ambiguous` → 500 带行数与查询路径；`Failed` → 500，仅 `TemplateRenderException.message` 可回显（SQL/路径不外泄，`:591-599`）。
- 调试端点错误回显只允许 `TemplateRenderException`（`:779-786`）。

#### 2.3.4 `idetooltips` / `ToolTipManager` / `TooltipQuery`

【源码事实】`idetooltips/src/main/java/org/appdevforall/codeonthego/idetooltips/`：

- `TooltipQuery.kt`：
  - `QUERY_TOOLTIP`（`:14-20`）：`Tooltips T JOIN TooltipTexts X ON X.id = T.id WHERE T.categoryId IN (SELECT id FROM TooltipCategories WHERE category = ?) AND T.tag = ?`（先查 category id，避免全表扫，ADFA-6597）。
  - `QUERY_TOOLTIP_BUTTONS`（`:25-32`）：`TooltipButtons B JOIN TooltipButtonDescriptions D ... JOIN TooltipButtonUris U ... WHERE B.tooltipId = ? ORDER BY B.buttonNumberId`。
  - `queryTooltip`（`:38-45`）：先 `DatabaseVersionResolver.requireKeyedTooltips(database)`。
  - `readTooltip`（`:52-92`）：0 行 → `NoTooltipFoundException`；>1 行 → `DatabaseCorruptionException`；1 行 → 取 id/summary/detail；按钮 URI 前缀 `http://localhost:6174/`（`:85`）；返回 `IDETooltipItem`（`rowId`/`id` 都为 tooltipId）。
  - `queryTooltipButtons`（`:95-101`）。
- `ToolTipManager`（`ToolTipManager.kt:52-606`）：
  - **静态字段**：`databaseTimestamp: Long = File(Environment.DOC_DB.absolutePath).lastModified()`（`:58`，对象初始化时读取）；`debugDatabaseFile = /sdcard/Download/documentation.db`（`:59-60`）。
  - `getTooltip(context, category, tag)`（`:62-105`）：IO 线程；若 debug 文件存在且 `debugDatabaseTimestamp > databaseTimestamp` 则用 debug 库（`:71-78`，`databaseTimestamp` 是静态缓存值）；`SQLiteDatabase.openDatabase(dbPath, null, OPEN_READONLY)` 每次查询新开/关闭（`:81`）；`resolveDatabaseVersion` 失败降级为 `"n/a"`；调 `readTooltip`；`NoTooltipFoundException` → null。
  - `showTooltip(context, anchorView, category, tag, requestFocus)`（`:146-184`）：主线程协程取 tooltip；有则 `showTooltipPopup(level=0, onHelpLinkClicked = HelpActivity.launch)`；无则构造占位 `IDETooltipItem(-1, -1, category, tag, "", "", [], "")` 并显示 fallback（`:171-181`）。
  - `setupAndShowTooltipPopup`（`:249-469`）：inflate `ide_tooltip_window`；Level 0 用 `summary`（若为空/`"n/a"` 用 `tooltip_missing_fallback_html` 含 `docs_url`，`:289-298,557-558`）；Level 1 用 `detail` + 链接 HTML（`tooltip_links_html_template` / `tooltip_detail_links_template`，`:299-313`）；用 `WebView` 加载 `loadDataWithBaseURL(null, styledHtml, "text/html", "UTF-8", null)`，开启 JS（`:353-357`）；`shouldInterceptRequest` 先 `OffDeviceRequests.block(request)`（`:323-326`）；`shouldOverrideUrlLoading` 对站外链接走 `OffDeviceRequests.openWithConsent`，对站内链接关闭弹窗并 `onActionButtonClick`（`:328-350`）；`see_more` 在 Level 0 且 detail 非空或 buttons 非空时可见（`:359-375`）；暗色/亮色取色 `tooltip_text_color_dark/light`、`brand_color`、`tooltip_link_color_light`（`:274-286`）；info 按钮显示调试元数据（`:474-516`）；feedback 按钮（`FeedbackManager`，`:518-533`）；sponsor 按钮（`:434-442`）；鼠标 hover 守卫（`:444-466`）；overlay 窗口支持（`:397-401,560-587`）；`canShowPopup`（`:222-242`）供长按前判断（避免触觉反馈误报）。
  - `TooltipCategory`（`TooltipCategory.kt:3-8`）：`ide` / `java` / `kotlin` / `xml`。
  - `IDETooltipItem`（`IDETooltipItem.kt:20-29`）：`rowId, id, category, tag, summary, detail, buttons: ArrayList<Pair<String,String>>, lastChange`。
  - `TooltipTag.kt`：大量 `const val`（如 `project.sidebar.filetree`、`editor.toolbar.help`、`prefs.general`…），`gradleTaskTooltipTag(taskPath)` 等辅助。
  - `ViewUtils.kt`：`showTooltipIfPresent`（`:25-42`，先 `canShowPopup` 再触觉反馈）；`longPressHelpTimeoutMillis`（`:65`，`max(platform*2, 800ms)`）；`View.displayTooltipOnLongPress`（`:93`）；`View.performOnHold`（`:125`）。
- `idetooltips/build.gradle.kts`：Kotlin `apiVersion/languageVersion = 2.0`（因为类随 plugin-api 坐标发布给插件编译）；依赖 `core/common`、`resources`。

#### 2.3.5 代码补全 tooltip

【源码事实】

- `editor/src/main/java/org/appdevforall/codeonthego/editor/ui/EditorCompletionWindow.kt:58-105`：在 `setLayout` 里给补全列表设 `setOnItemLongClickListener`：按编辑器文件扩展名选 `TooltipCategory`（`java`/`kt`/`xml`/`ide`，`:76-80`）；tag 来自 `DocumentationReferenceProvider.getTag(completionData)`（无 data 时取 `ideLabel` 冒号后段，`:88-97`）；先 `hide()` 再 `TooltipManager.showTooltip(context = editor.context, anchorView = editor, category, tag ?: "")`。
- `lsp/api/src/main/java/org/appdevforall/codeonthego/lsp/util/DocumentationReferenceProvider.kt:31-83`：`getTag(data)` 对 `ClassCompletionData` / `MemberCompletionData`（含方法参数）拼出 `android.widget.TextView#setText(android.content.CharSequence)` 这类 tag，仅对 `android/androidx/com.google.android.material/java` 包返回；非这些包返回 null。
- `app/src/main/java/org/appdevforall/codeonthego/actions/file/ShowTooltipAction.kt:100-121`：文件内选中文本 + 编辑器 tag → tooltip category/tag（XML 属性取冒号后，Kotlin/Java 操作符映射 `kotlin.operator.X`/`java.operator.X`）。

#### 2.3.6 `OffDeviceRequests`

【源码事实】`common/src/main/java/org/appdevforall/codeonthego/documentation/OffDeviceRequests.kt:53-226`：

- `isOffDevice(url)` / `offDeviceHost`（`:73,192-225`）：仅 http/https 可能离机；`localhost`/`::1`/`127.x` 视为本机；畸形 URL 失败关闭（按离机处理）；处理 `http://localhost@example.com`、空白/控制字符等绕过。
- `block(request)`（`:81-85`）：离机请求返回空 204 本地响应；本机返回 null 继续走拦截器/服务器。
- `openWithConsent(activity, url)`（`:94-101`）：离机链接经 `UrlManager.openUrl`（带确认对话框）打开外部浏览器。
- `keepOnDevice(settings, load)`（`:128-135`）：`safeBrowsingEnabled = false`；设置进程级 `ServiceWorkerClient`（`:133,181-184`）；`blockHosts` 用 `androidx.webkit` `ProxyController.setProxyOverride` 把离机 host 指到 `127.0.0.1:9`（`:61,163-179`）；`load` 在拦截就位后执行。
- `setOffline(offline)`（`:145-148`）：未同意数据分享时拦截全部 host；同意后只拦 `content-autofill.googleapis.com`（`:58,169-177`）。
- 已知边界：`shouldInterceptRequest` 看不到 preconnect/dns-prefetch/WebSocket/WebRTC/重定向跳转，只有代理覆盖能挡（注释 `:44-48`）。

### 2.4 资源安装与更新

【源码事实】

- **安装位置**：`Environment.DOC_DB = context.getDatabasePath("documentation.db")`（`common/.../utils/Environment.java:47,96,188`，即 app 私有 `databases/` 目录）。
- **两种安装器**（`app/.../assets/AssetsInstaller.kt:12-32`）：`USE_BUNDLED_ASSETS` 在非 debug（及 instrumentation）为 true → `BundledAssetsInstaller`；debug/profileable → `SplitAssetsInstaller`（从 `/sdcard/Download/assets-<arch>.zip` 读）。
  - `BundledAssetsInstaller`（`:36-198`）：`DOCUMENTATION_DB` 分支（`:143-149`）用 `BrotliInputStream(assets.open(ToolsManager.getDatabaseAsset("documentation.db.br")))` 解压到 `Environment.DOC_DB`；`expectedSize(DOCUMENTATION_DB) = 297763377`（`:181`）。
  - `SplitAssetsInstaller`（`:32-222`）：`DOCUMENTATION_DB` 分支（`:144-159`）优先用 `/sdcard/Download/documentation.db`（若存在，debug 覆盖），否则用 zip entry；`expectedSize = 224296960`（`:205`）。
  - `AssetsInstallationHelper`（`:50-408`）：`expectedEntries` 数组含 `DOCUMENTATION_DB`（`:129-139`），所有条目并行 `async` 安装（`:174-188`）；先 `Brotli4jLoader.ensureAvailability()`（`:146`）。
- **首次安装/更新策略**：`InstallationViewModel.startIdeSetup`（`viewmodel/InstallationViewModel.kt:60-129`）在 `checkToolsIsInstalled()`（JDK 分布非空且 `ANDROID_HOME` 存在，`:135-137`）为 true 时直接 `InstallationComplete` 返回，不执行资产安装。因此：**App 更新不会替换已安装的 `documentation.db`**；首次用 v2 库安装的设备永远停在 v2，v3 之后无 tooltip（文档 `docs/documentation-database.md:10` 明确记录，ADFA-3305 接受此现状，只能清应用数据恢复）。`docs/documentation-database.md:10` 还说明 `InstallationViewModel` 在无 JDK/Android SDK 时才跑资产安装。
- **调试覆盖**：`/sdcard/Download/documentation.db` 比已安装副本新（mtime）时，`DocumentationContentSource`（两传输共用）与 `ToolTipManager` 在请求时切换（`docs/documentation-database.md:11`）。注意两处实现差异（源码事实）：
  - `DocumentationContentSource`：每次 lookup/withDatabase 前按 `debugCheckIntervalMs`（默认 1s）限频比较 `debugDatabaseFile.lastModified() > databaseTimestamp`，并支持换库后重新打开；失败记录时间戳避免重复重试（`:755-829`）。
  - `ToolTipManager`：`databaseTimestamp` 是对象初始化时的静态 `val`（`:58`），之后每次 `getTooltip` 重新取 debug 文件 mtime 比较（`:71-78`）；安装库在运行中被重写不会刷新这个静态值（与 ContentSource 不同）。
  - **mtime 坑**：`adb push` 保留源文件 mtime，推一个比设备上旧的文件不会触发切换且无任何报错；文档要求 push 后 `adb shell touch /sdcard/Download/documentation.db`（`docs/documentation-database.md:11`，ADFA-5153 实坑）。调试库若声明版本 < 3 会拒绝 tooltip 并打日志，需先用 `migrate_tooltip_schema.py` 转换（同处）。
- **调试旗标**（文件存在即开，`/sdcard/Download/` 下）：`CodeOnTheGo.webserver.debug`、`CodeOnTheGo.exp`、`CodeOnTheGo.webserver.cs0`（清模板缓存，`WebServer.kt:44-46,133-140,766-771`）、`CodeOnTheGo.nointercept`（禁用进程内拦截，`DocumentationRequestInterceptor.kt:50,173`）。

### 2.5 生产链（内容从哪来）

【源码事实】

- **外部仓库 `appdevforall/OfflineDocumentationTools`**（`ARCHITECTURE.md:135-145`、`docs/documentation-database.md:5,103-118`）：
  - 角色：构建与编辑 `documentation.db`，**拥有 schema**；`docdb-studio`（Flet GUI，主库保持 v2 tooltip 形态，发布前用 `migrate_tooltip_schema.py` 转 v3）；ingest 脚本（`ProcessKotlinDocs/ProcessKotlinWebsiteJSON` 等）；`Dokka-plugin-kdoc2json`（KDoc → JSON 供 Pebble 模板）；`populate_db.py`；`migrate_content_to_dictionary_brotli.py`；`remint_dictionary.py` / `verify_remint_dictionary.py`；`scripts/rebuild_database.py`（打包 `Templates,Content,TooltipTexts`，`--page-size 4096`）。
  - 约定：`docdb-studio` 的 `AGENTS.md` 锁定 schema，不能从 CoGo 改；tooltip 唯一键 `(categoryId, tag)`；button uri 在写库前对 `Content.path`（去 `?query`/`#fragment`）校验；每次编辑更新 `LastChange`。
  - **许可**：`OfflineDocumentationTools` 与库内容的许可无法从本地 CoGo 源码确认 → 【不确定】需单独核查。
- **主库位置**：canonical 副本在 **Google Drive**（`ARCHITECTURE.md:139-145`）；CoGo CI 从 Drive 读，不读 dev-assets（dev-assets 里也有 debug/release 副本，但手工更新会滞后）。
- **CI**（`.github/workflows/`）：
  - `compress_docdb.yml`（每日 10:00 UTC，`workflow_dispatch`）：从 Drive 下载 `documentation.db`；校验大小 > 1MB；**强制 schema 3.x**（`DocumentationDatabaseVersion` 最新行，`:104-135`）；MD5 无变化跳过；checkout `OfflineDocumentationTools` 固定 commit `c040d1d5...`（`:167-174`）；`uv` 跑 `remint_dictionary.py --seeds 4`、`verify_remint_dictionary.py`、`rebuild_database.py copy.db final.db --pack Templates,Content,TooltipTexts --page-size 4096`（`:182-202`）；`PRAGMA integrity_check`；`brotli -f -q 11 -w 24 -o documentation.db.br final.db`（`:204-214`）；上传 `documentation.db.br` + md5 到 Drive（`:223-278`）。
  - `release.yml`：`download_assets` 用 `:app:assetsDownloadRelease -PassetsSkip=assets/release/common/database/documentation.db.br`（`:173`）；`download_documentation` 从 Drive 取 `documentation.db.br` 并校验 md5（`:192-360`），作为 artifact 供后续构建。
  - `generate_assets.yml`（手动）：`assetsDownloadDebug -PassetsSkip=assets/documentation.db`（`:54-61`），从 Drive 取 `documentation.db.br` 解压成 `assets/documentation.db`（`:63-104`），`:app:assembleAssets` 生成 `assets-arm64-v8a.zip`/`assets-armeabi-v7a.zip`（`:106-112`），上传 Drive。
- **Gradle**（`app/build.gradle.kts`）：
  - `downloadDocDb`（`:745-790`）：从 `appdevforall/OfflineDocumentationTools` 最新 release 找 `.sqlite` 资产下载为 `assets/documentation.db`（失败只打日志）。
  - `devAssetsBaseUrl = "https://dev-assets.appdevforall.org"`（`:1636`）；`debugAssets` 含 `assets/documentation.db` → `$devAssetsBaseUrl/debug/documentation.db`（`:1657-1659`）；`releaseAssets` 含 `assets/release/common/database/documentation.db.br` → `$devAssetsBaseUrl/release/documentation.db.br`（`:1693-1695`）；`assetsSkip` 属性（`:1718-1722`）；`:app:assetsDownloadDebug` / `assetsDownloadRelease`（`:1724-1737`）；`createAssetsZip` 把 `documentation.db` 列入 split zip 条目（`:1004-1055`）；`assembleAssets` 汇总 v7/v8（`:1073-1075`）。
  - `DevAssetsDownloadTask` 校验 `.md5`（`ARCHITECTURE.md:135`）。
- **`docs/docdb/`**：一次性 SQL/页面脚本（`ADFA-5088-preference-tooltips.sql`：对主库 v2 形态做 `INSERT ... ON CONFLICT ... DO UPDATE`，`.bail on` + 事务 + 700 权限临时目录写 Brotli payload 的守卫模式；`ADFA-7083/`：7 个 Help+Manual 页面，`build.py` 从 Markdown 生成 JSON，`apply.py` 单事务写入并追加导航链接，`test_examples.py`/`test_app_examples.py` 验证 SQL/代码示例）。
- **内容形态**：`docs/documentation-database.md:12` 提醒：本地/下载/调试副本可能与 git 无关、schema 或行内容陈旧，不能当 ground truth，写 SQL 前先 diff/重下。

### 2.6 配置与调试旗标

【源码事实】

- 文件旗标（`/sdcard/Download/`）：`CodeOnTheGo.webserver.debug`（`WebServer.kt:38-39,133`）、`CodeOnTheGo.exp`（`:40-42,137`）、`CodeOnTheGo.webserver.cs0`（`:44-46,140`）、`CodeOnTheGo.nointercept`（`DocumentationRequestInterceptor.kt:50,173`）、`documentation.db`（调试覆盖，`WebServer.kt:34-36`、`DocumentationContentSource.kt:169-173`、`ToolTipManager.kt:59-60`）。
- `ServerConfig` 字段（`WebServer.kt:29-52`）与 `DocumentationContentSource` 构造参数 `debugCheckIntervalMs = 1_000`（`DocumentationContentSource.kt:172`）。
- 无独立「配置项」；文档入口 URL `docs_url = http://localhost:6174/i/index.html`（`resources/src/main/res/values/strings.xml:1535`）。

### 2.7 权限与安全

【源码事实】

- 数据库只读打开（`OPEN_READONLY`，`DocumentationContentSource.kt:849`、`ToolTipManager.kt:81`）；唯一写路径 `PluginDocumentationManager`（`OPEN_READWRITE`，`PluginDocumentationManager.kt:57`）。
- `WebServer` 只绑 `localhost`（`WebServer.kt:33,391`），但文档注释指出**本机任何 App 都可访问该端口**，因此错误响应只回显 `TemplateRenderException` 消息，不回显 SQL/文件路径（`WebServer.kt:591-599,779-786`）。
- `ContentTypeHeaders` 防御响应拆分：控制字符 → `application/octet-stream`；`text`/`text/text` 归一为 `text/plain`；重建 header（`ContentTypeHeaders.kt:20-...`）。
- `OffDeviceRequests` 阻断文档 WebView 的外网请求（详见 2.3.6）；`keepOnDevice` 关 Safe Browsing、设进程级 ServiceWorkerClient 与代理覆盖（`OffDeviceRequests.kt:128-179`）。
- 插件写入：资产路径禁止 `..`（`PluginDocumentationManager.kt:566-572`）；`Tier3AssetWalker` 单资产 10 MiB、暂存总上限 32 MiB；`AssetManager.addAssetPath` 隔离插件 APK；插件按钮 URI 相对路径强制加 `plugin/<pluginId>/` 前缀（`:589-599`）；`Tooltips`/`Content` 全部参数化查询。
- SQLite 陷阱：部分设备系统 SQLite 无 JSON1（`docs/documentation-database.md:115`，ADFA-5179）→ 关系查询 + Kotlin 组装 JSON；`.system` 行与 `.bail on` 的坑（`:116-118`）。
- `debugDatabasePath` 在 `/sdcard/Download`：可被其他应用写（调试覆盖本身是开发功能）；`ContentTypeHeaders` 对来自调试库的 MIME 做了控制字符拒绝。

### 2.8 测试

【源码事实】文档相关测试（部分）：

- `common/src/test/java/org/appdevforall/codeonthego/documentation/DocumentationContentSourceTest.kt`：~40 条（查行/未找到/重复/读取失败、percent-encoding 回退、分片重组、模板渲染/继承/include/循环/缺失、jstopics 渲染、调试库切换、模板缓存失效、版本 <3 模板明文等）；用 `mockkStatic(SQLiteDatabase)` 模拟数据库（`:47-72`）。
- `DocumentationRequestInterceptorTest.kt` / `DocumentationRequestInterceptorResponseTest.kt`：路径匹配、GET-only、host/port、`pr/` 拒绝、sentinel、Range/计数、MIME 拆分。
- `DatabaseTemplateLoaderTest.kt`、`RangeResponseTest.kt`、`OffDeviceRequestsTest.kt`、`ContentTypeHeadersTest.kt`、`DatabaseVersionResolverBranchTest.kt`。
- `common/src/androidTest/java/.../DatabaseVersionResolverTest.kt`。
- `app/src/test/java/.../localWebServer/WebServerTest.kt`、`BrotliContentSourceTest.kt`、`BrotliDictionaryDecodeTest.kt`（brotli4j 桌面原生只在 app 模块接线，`common/build.gradle.kts:55-61` 注释）。
- `idetooltips/src/test/.../TooltipQueryTest.kt`、`GradleTaskTooltipTagTest.kt`。
- `plugin-manager/src/test/.../PluginTooltipTablesTest.kt`。
- `plugin-api/src/test/.../PluginTooltipButtonBinaryCompatTest.kt`、`PreTooltipTagConstructorsTest.kt`。
- `app/src/test/.../preferences/IDEPreferencesTooltipTagsTest.kt`。

### 2.9 已知粗糙边缘（文档明示）

【源码事实】`docs/documentation-database.md:120-124` 及正文：

1. Tier 3 页面引用站外资源是**内容问题**（文档 WebView 已本地空响应，外链走确认）；不是 `WebServer` bug（`:122`）。
2. `UNIQUE(path)` 而非 `UNIQUE(path, languageID)`，第二语言无法加入，多语言未接线（`:39,123`）。
3. `TooltipButtonNumbers` 整张表只钉排序，可用 `TooltipButtons` 上的排序列替代（`:80,124`）。
4. 首次安装后 App 更新不替换 `documentation.db`（`:10`）。
5. `ToolTipManager` 的 debug 库比较基于静态 `databaseTimestamp`（源码 `:58`），与 ContentSource 的每次检查不同；且 `adb push` 保留 mtime（`:11`）。
6. 调试副本可能陈旧/缺 `UNIQUE(path)`/`templateId`（`:12`）。
7. `WebServer` 的 `/pr/pr` 硬编码 CoGo 的 recent project 数据库路径（`WebServer.kt:47-48`）。

---

## 3. ACS 现状对照

### 3.1 结论

【源码事实】ACS 仓库中**不存在**：
- 任何 `documentation.db` / `documentation-database` / `DocumentationContentSource` / `DocumentationRequestInterceptor` / `ToolTipManager` / `idetooltips` / `localWebServer` 代码或依赖（全仓 grep 无结果，`docs/` 下无相关文档）。
- 本地文档 Web 服务器（`core/app` 只有 `LocalPortForwarder`（Ubuntu 端口转发，`core/app/src/main/java/com/tom/rv2ide/ubuntu/LocalPortForwarder.kt:29`）、`LocalWebPreviewActivity`（Ubuntu 本地预览 WebView，`.../ubuntu/LocalWebPreviewActivity.kt:29`）、AI 工具的 `BrowserTool`（`core/app/.../artificial/agent/tool/BrowserTool.java:42`）等无关 HTTP/WebView 用法）。
- 文档数据库驱动的 tooltip 体系。现有「tooltip」仅指编辑器 LSP 浮层：
  - `editor/impl/src/main/java/com/tom/rv2ide/editor/ui/HoverTooltipManager.kt:18`（hover 取 LSP hover 文本）。
  - `editor/impl/src/main/java/com/tom/rv2ide/editor/ui/CompletionTooltipManager.kt:20`（补全项 detail/hover 文本）。
- `docs` 入口是外部浏览器打开仓库 README：`core/common/.../app/BaseApplication.java:44`（`DOCS_URL = BuildInfo.REPO_URL + "#readme"`）、`:202-204`（`openDocs()` → `openUrl`）；`MainActivity.kt:118-120` 与 `MainFragment.kt:139` 调用。

### 3.2 ACS 可复用基础设施

【源码事实】

| 能力 | ACS 位置 | 说明 / 与文档体系的关系 |
|---|---|---|
| 多源下载（渠道顺序、探测跳过、停滞判定、分卷） | `core/common/src/main/java/com/tom/rv2ide/utils/MirrorSources.kt:191,212,225,257,277` | 内容包下载直接复用 `candidates(tag, fileName)` / `download` / `downloadParts`；渠道由 `IDEApplication.kt:187` 注入 `BuildConfig.CN_MIRROR` |
| 可选组件下载 + sha256 钉死 + 取消/进度 | `core/app/src/main/java/com/tom/rv2ide/utils/ReleaseAssets.java:103,136-178,204,212,455` | 内容包可加 `Asset` 常量（tag `components-v1`，`:103`）；`ensure`/`download`/`Request` 现成 |
| 环境路径 | `core/common/src/main/java/com/tom/rv2ide/utils/Environment.java:73`（`init`） | 需新增 `DOC_DB = context.getDatabasePath("documentation.db")`（CoGo `Environment.java:96,188`） |
| 资产路径与读取 | `core/common/src/main/java/com/tom/rv2ide/managers/ToolsManager.java:52,198`（`COMMON_ASSET_DATA_DIR = "data/common"`、`getCommonAsset`）；`composite-builds/build-logic/.../AndroidIDEAssetsPlugin.kt:102,143`；`core/app/build.gradle.kts:350-420`（生成资产目录登记） | 可把 `documentation.db.br` 作为生成资产登记到变体；`termux/application/src/main/assets/data/common/{arm,arm64}/idesetup` 证明 `data/common` 资产目录机制存在 |
| 首次安装/引导 | `core/app/.../activities/OnboardingActivity.kt:138,165-171,181-188`；`core/app/.../fragments/onboarding/IdeSetupConfigurationFragment.kt:79,162,184`；`termux/application/.../terminal/IdesetupSession.kt:58-118`；`tools/idesetup/README.md` | 现有资产/工具链安装走 `idesetup`；文档库安装**不应**绑到 JDK/SDK 判定上（避免 CoGo 的「更新不替换」问题） |
| WebView | `core/app/.../ubuntu/LocalWebPreviewActivity.kt:29`；`core/app/.../fragments/GithubLoginWebDialogFragment.kt:61`；`core/app/.../artificial/agent/tool/BrowserTool.java:42` | 可参考 WebView 配置/主线程模型/销毁；帮助页需新写 WebViewClient（拦截 + 外链） |
| 外链/意图 | `core/common/.../app/BaseApplication.java:210-240`（`openUrl`） | 可扩展为带确认的 `openExternalUrl`（对应 CoGo `UrlManager`） |
| 原始 SQLite 用法 | `core/app/.../artificial/agent/redteam/RedteamStoreImpl.java:52`（framework `SQLiteOpenHelper`） | 证明 ACS 可接受 framework SQLite 作为例外；文档库为**预构建只读库**，无需 ORM |
| 单测 | `core/common/src/test/java/com/tom/rv2ide/utils/MirrorSourcesTest.kt`；`core/app/src/test/java/com/tom/rv2ide/utils/ReleaseAssetsTest.java` | 纯 JVM JUnit4；无 mockk/robolectric/truth 依赖（`gradle/libs.versions.toml` 无 `tests.*` 项，`core/app/build.gradle.kts:643-644` 仅 junit + org.json） |
| 构建配置 | `composite-builds/build-logic/common/.../BuildConfig.kt:49,52,67,70`（compileSdk 37 / minor 2、minSdk 26、targetSdk 28）；`AndroidModuleConf.kt:43,158-192`（ABI 仅 arm64-v8a、armeabi-v7a） | 与 CoGo（minSdk 28、v7/v8 flavor）不同；brotli4j 原生库需覆盖这两个 ABI |
| 已有依赖 | `gradle/libs.versions.toml:175,181`（gson 2.11.0 / 2.10.1）、org.json | **无** brotli4j、Pebble、androidx.webkit（全仓 grep 无）→ 需新增 |
| 组件发布 | `tools/publish-optional-components.ps1`、`tools/gen-acs-manifests.py`、`acs-manifest-github.json`、`updater.json`、三源同步规则（`CLAUDE.md`） | 内容包发布需遵守 GitHub + Gitee 同名同内容、Gitee 100MB 单附件/1GB 配额 |

### 3.3 差异对照表

| 维度 | CoGo | ACS 现状 | 移植处理 |
|---|---|---|---|
| 包/命名空间 | `org.appdevforall.codeonthego` | `com.tom.rv2ide` | 新代码用 ACS 包名，保留 GPL 头与出处注释 |
| 模块布局 | 文档管线在 `common`；tooltip 在 `idetooltips`；WebServer 在 `app`；插件写入在 `plugin-manager` | 无 `idetooltips`；无插件体系；`core/common` 被广泛依赖 | 新增 `core/documentation` + `core/idetooltips`；`WebServer`/`HelpActivity` 放 `core/app`；插件部分 Phase 4 |
| minSdk / targetSdk | 28 / 28 | 26 / 28 | 代码兼容 26（`androidx.webkit` 特性需运行时检查） |
| ABI | v7/v8 flavors | arm64-v8a / armeabi-v7a splits | brotli4j 原生需两个 ABI |
| 依赖 | brotli4j 1.18.0（手编 Android `.so`）、vendored Pebble 4.1.1（BSD-3 + Android 修补）、gson、androidx.webkit | 无 brotli4j / Pebble / webkit | 新增依赖；建议 vendored Pebble 或 Maven + 性能验证；加 `androidx.webkit`（或降级实现） |
| 安装入口 | `InstallationViewModel` + 资产安装器（仅首装） | `OnboardingActivity` + idesetup（无文档资产） | 新增独立的 `DocumentationDbInstaller`（幂等、可更新、原子） |
| 文档入口 | `HelpActivity` + tooltip 链接 + FAQ | `BaseApplication.openDocs()` 打开外部 README | 改为本地 `HelpActivity`（本地库缺失时回退外部） |
| 内容生产 | 外部 `OfflineDocumentationTools` + Google Drive + CI | 无 | 自建 `tools/docdb/` + 内容源；兼容 v3 schema |
| 插件 | `plugin-api` + `plugin-manager` | 无（01 专题） | Phase 4 依赖 01 |
| 测试 | JUnit + mockk + truth + robolectric + 桌面 brotli4j | JUnit4（纯逻辑） | 纯逻辑抽离 + JUnit；SQLite/WebView 用 instrumented / `android-ui-test`；按需新增测试依赖 |

### 3.4 ACS 接入点清单（精确到文件/类/方法）

【源码事实 + 设计建议】

| 接入点 | 文件/类/方法 | 用途 |
|---|---|---|
| 环境 | `core/common/.../utils/Environment.java:73` `init(Context)` | 新增 `public static File DOC_DB;`（`context.getDatabasePath("documentation.db")`） |
| 应用启动 | `core/common/.../app/BaseApplication.java:60-63` `onCreate`（`Environment.init(this)` 在 `:63`） | `Environment.DOC_DB` 就绪；可挂后台 docdb 安装检查（不阻塞主线程） |
| 文档入口（主页） | `core/app/.../activities/MainActivity.kt:118-120`（`binding.homeDocs` → `BaseApplication.openDocs()`） | 改为打开 `HelpActivity`（本地 `http://localhost:6174/i/index.html`），库不可用回退 `openUrl(DOCS_URL)` |
| 文档入口（动作列表） | `core/app/.../fragments/MainFragment.kt:139`（`MainScreenAction.ACTION_DOCS`） | 同上 |
| `openDocs` | `core/common/.../app/BaseApplication.java:202-204` | 增加本地帮助优先逻辑（或新增 `openLocalDocs()` 由两处调用） |
| 补全长按 | `editor/impl/src/main/java/com/tom/rv2ide/editor/ui/EditorCompletionWindow.kt:58-80`（`setOnItemLongClickListener` 目前调 `DocumentationReferenceProvider.getUrl` 开浏览器） | 改为 `DocumentationReferenceProvider.getTag(data)` + `TooltipManager.showTooltip(...)`；无 tooltip 时保留 `getUrl` 回退 |
| 补全 tag | `core/lsp-api/src/main/java/com/tom/rv2ide/lsp/util/DocumentationReferenceProvider.kt:31-83`（`getUrl` 在 `:55`） | 新增 `getTag(data)`（CoGo 版本），保留 `getUrl` |
| 长按帮助（UI 控件） | `core/app/.../activities/MainActivity.kt`、`MainFragment.kt`、`PreferencesActivity.kt:39`、`editor/impl/...` 工具栏/对话框 | 逐批接入 `View.displayTooltipOnLongPress` / `showTooltipIfPresent` + `TooltipTag` 常量 |
| 编辑器 hover | `editor/impl/.../HoverTooltipManager.kt:18`（LSP hover） | 非目标；后续可选在 hover 卡片加「完整文档」链接 |
| 最近项目 `/pr/pr` | CoGo `WebServer.kt:48` 硬编码路径 | ACS 不复制；可改为 ACS 的 recent project 数据源或直接去掉该调试端点 |
| 资产生成 | `core/app/build.gradle.kts:350-420`（`androidComponents.onVariants` 生成资产登记）、`AndroidIDEAssetsPlugin.kt` | 若随包带 seed db，登记生成资产目录 `data/common/docdb/documentation.db.br` |
| 下载组件 | `core/app/.../utils/ReleaseAssets.java:103,136-178`、`core/common/.../utils/MirrorSources.kt:212,225,257,277` | 内容包下载/校验 |
| 实验/调试 | `/sdcard/Download/` 文件旗标（CoGo 做法）或 07b 的实验开关 | 调试覆盖与日志旗标 |
| 插件（Phase 4） | `core/plugin-api`、`core/plugin-manager`（01 落地后） | `DocumentationExtension` / `PluginDocumentationManager` |

---

## 4. 移植设计

### 4.1 设计原则与总体架构

【设计建议】

1. **运行时与 CoGo v3 逐字对齐**：URL 空间（`http://localhost:6174/...`）、表结构、版本语义、压缩参数（quality 11 / window 24 / 共享字典）、分片规则（1 MiB，`path-N`）、模板名称规则、错误语义（`NotFound`/`Ambiguous`/`Failed`）、`RangeResponse` 206 语义、调试旗标语义都保持一致，便于直接参考 CoGo 测试与文档；差异只放在模块位置、包名、安装/更新策略、ACS 专属入口。
2. **schema 只读、工具拥有**：App 不建表/不迁移；`tools/docdb/` 是 schema 的唯一拥有者；App 的写路径只有（未来的）插件写入。
3. **依赖隔离**：把 brotli4j、Pebble、SQLite 读取逻辑放进独立模块 `core/documentation`，不污染 `core/common` 的依赖图。
4. **不绑首装**：文档库安装/更新与 JDK/SDK 安装解耦；独立、幂等、可升级、原子。
5. **内容自建、可换包**：ACS 自建核心内容；内容包通过 ACS 现有镜像/组件机制分发；运行时只认 schema + 校验结果。
6. **可测试**：纯逻辑（版本判定、Range、MIME/charset、分片拼接、调试覆盖决策、路径规范化、tag 生成、安装版本比较）与 Android API 解耦，JVM 单测覆盖；SQLite/WebView/brotli native 用设备测试。
7. **安全默认**：文档 WebView 默认离线拦截；外部链接需确认；错误响应不回显 SQL/路径；插件路径规范化。

总体架构（ACS）：

```
tools/docdb/ (host Python)
  content sources (md/html/tooltip yaml) ──build.py──▶ documentation.db (v3)
        └─ verify.py ─ pack.py (brotli q11 w24 + sha256) ─▶ release (GitHub/Gitee) or assets/data/common/

core/documentation (new)
  DocumentationContentSource ── DatabaseVersionResolver / DocumentationCompression / DatabaseTemplateLoader
  DocumentationRequestInterceptor (WebView) ── RangeResponse / ContentTypeHeaders
  OffDeviceRequests
  DocumentationDbInstaller (bundled / downloaded / debug override; sidecar meta)
        ▲                                  ▲
core/idetooltips (new)                    core/app
  ToolTipManager / TooltipQuery            WebServer (localhost:6174, /pr/*)
  TooltipTag / TooltipCategory             HelpActivity / FAQActivity (WebView)
  ViewUtils (long-press helpers)           MainActivity / MainFragment / Preferences 入口
        ▲
editor/impl: EditorCompletionWindow ── core/lsp-api: DocumentationReferenceProvider.getTag

core/plugin-api + core/plugin-manager (Phase 4, via 01)
  DocumentationExtension ── PluginDocumentationManager ── PluginTooltipTables / Tier3AssetWalker
```

### 4.2 模块与包划分

【设计建议】

| 模块 | 包 | 内容（从 CoGo 移植/新写） | 依赖 |
|---|---|---|---|
| `core/documentation`（新 Android library） | `com.tom.rv2ide.documentation` | `DocumentationContentSource.kt`、`DatabaseTemplateLoader.kt`、`RangeResponse.kt`、`DocumentationRequestInterceptor.kt`、`OffDeviceRequests.kt`；`utils/DatabaseVersionResolver.kt`、`DocumentationCompression.kt`、`ContentTypeHeaders.kt`；`DocumentationDbInstaller.kt`、`DocDbVersion.kt`、`DocDbMeta.kt`（新） | `core/common`（`Environment`、`MirrorSources`、`ReleaseAssets` 若在 app 则反向注入）、`core/resources`、`brotli4j` + Android native、Pebble（vendored 或 Maven）、`gson`、`androidx.core`、`androidx.webkit`（仅 OffDeviceRequests 代理覆盖，可选） |
| `core/idetooltips`（新 Android library） | `com.tom.rv2ide.idetooltips` | `ToolTipManager.kt`、`TooltipQuery.kt`、`IDETooltipItem.kt`、`TooltipCategory.kt`、`TooltipTag.kt`、`NoTooltipFoundException.kt`、`utils/ViewUtils.kt`；`res/layout/ide_tooltip_window.xml`、strings/colors/drawables/anim | `core/documentation`、`core/common`、`core/resources`；Kotlin `apiVersion/languageVersion` 按需（若随 plugin-api 发布则 2.0） |
| `core/app`（现有） | `com.tom.rv2ide.localWebServer`、`com.tom.rv2ide.activities` 等 | `WebServer.kt`（含适配的 `ServerConfig`）、`HelpActivity.kt`、`FAQActivity.kt`（可选）、`activities/editor/IDETooltipWebviewFragment` 等价物、`DocumentationStartup`（挂安装/更新）、`MainActivity`/`MainFragment`/`BaseApplication` 入口改造 | `core/documentation`、`core/idetooltips`、`core/common`、`androidx.webkit` |
| `editor/impl`（现有） | `com.tom.rv2ide.editor.ui` | `EditorCompletionWindow` 长按接入；可加 `EditorTooltipTags` | `core/idetooltips`（新依赖；无环：`core/common` 只依赖 `editor/lexers`） |
| `core/lsp-api`（现有） | `com.tom.rv2ide.lsp.util` | `DocumentationReferenceProvider.getTag` | 现有 |
| `core/common`（现有） | `com.tom.rv2ide.utils` | `Environment.DOC_DB` 字段；`BaseApplication.openDocs()` 本地优先 | 现有 |
| `subprojects/pebble`（新，可选 vendored） | `io.pebbletemplates.pebble` | 从 CoGo 拷贝 Pebble 4.1.1 源码（BSD-3，保留 LICENSE/NOTICE 与 LexerImpl Android 修补） | 无 Android 依赖 |
| `tools/docdb/`（新） | — | `build.py`、`verify.py`、`pack.py`、`schema.sql`、`content/`、`README.md` | Python 3 + sqlite3 + brotli |
| `core/plugin-api` + `core/plugin-manager`（Phase 4，01 落地后） | `com.tom.rv2ide.plugins.extensions` 等 | `DocumentationExtension`、`PluginTooltipEntry`、`PluginTooltipButton`、`IdeTooltipService`、`PluginDocumentationManager`、`PluginTooltipTables`、`Tier3AssetWalker`、`ExtensionToContentTypeResolver`、`PluginTooltipNaming` | 01 的插件框架 |

> 备选：把 `core/documentation` 直接并入 `core/common`（与 CoGo 的 `common` 一致，少一个模块）。不推荐：brotli4j（含 native）+ Pebble 会进入所有依赖 `core/common` 的模块，增大 APK 与编译面。若为减少改动选择并入，必须接受这一代价。

### 4.3 数据模型与接口签名草案

【设计建议】以下签名以 CoGo 为蓝本，包名替换为 `com.tom.rv2ide`；标注了相对 CoGo 的新增/修改。

#### 4.3.1 Schema DDL（与 CoGo v3 完全一致）

直接采用 `docs/documentation-database.md:20-89` 的 DDL（`Content`、`ContentTypes`、`Languages`、`Templates`、`Tooltips`、`TooltipTexts`、`TooltipCategories`、`TooltipButtons`、`TooltipButtonNumbers`、`TooltipButtonDescriptions`、`TooltipButtonUris`、`DocumentationDatabaseVersion`、`CompressionDictionary`、`Bookshelf`、`BookCategories`、`LastChange`）。ACS 的 `tools/docdb/schema.sql` 固化它，并额外约定：

- `DocumentationDatabaseVersion` 恰好一行；ACS 起始版本 `3.0.0`。
- `Languages` 至少一行 `(1, 'EN-us')`；`ContentTypes` 至少含 `text/html`(brotli)、`text/css`(brotli)、`application/javascript`(brotli)、`text/plain`(brotli)、图片/字体类型（`none` 或对应压缩）、`application/json`（brotli 或 none）。
- `Templates` 至少含 ACS 页面模板（如 `acs-topic.peb`、`acs-index.peb`、`acs-nav.peb`）与（可选）`bookshelf`。
- `CompressionDictionary` 单行 `id = 1`，字典 ≥ 8 字节。
- `LastChange` 至少一行 `documentationSet = 'wholedb'`（用于版本戳与调试日志）。

#### 4.3.2 版本与压缩

```kotlin
// com.tom.rv2ide.documentation.utils.DatabaseVersionResolver
object DatabaseVersionResolver {
  const val VERSION_UNKNOWN = "Version Unknown"
  const val MAJOR_VERSION_WITH_COMPRESSION_DICTIONARY = 2
  const val MAJOR_VERSION_WITH_KEYED_TOOLTIPS = 3
  const val MAJOR_VERSION_WITH_COMPRESSED_TEMPLATES = 3
  const val MAX_SUPPORTED_MAJOR = 3 // 【新增】安装器/运行时拒绝未知更高 major

  fun resolveDatabaseVersion(db: SQLiteDatabase): String
  fun resolveMajorVersion(db: SQLiteDatabase): Int? // 最新行（changeTime DESC, rowid DESC），不 catch
  fun requireKeyedTooltips(db: SQLiteDatabase)
}

// com.tom.rv2ide.documentation.utils.DocumentationCompression
fun loadCompressionDictionary(db: SQLiteDatabase): ByteBuffer?
fun expectsCompressionDictionary(db: SQLiteDatabase): Boolean
fun expectsCompressedTemplates(db: SQLiteDatabase): Boolean
class BrotliDictionaryCodec(dictionary: ByteBuffer?) {
  fun warmUp()
  fun compress(input: ByteArray): ByteArray
  fun decompress(input: InputStream): ByteArray
}
```

#### 4.3.3 内容源

```kotlin
// com.tom.rv2ide.documentation
class DocumentationContent(val bytes: ByteArray, val mimeType: String)

sealed interface DocumentationLookup {
  data class Found(val content: DocumentationContent) : DocumentationLookup
  object NotFound : DocumentationLookup
  data class Ambiguous(val rowCount: Int) : DocumentationLookup
  data class Failed(val cause: Exception) : DocumentationLookup
}
data class RequestLookup(val queriedPath: String, val lookup: DocumentationLookup)
class TemplateRenderException(message: String?, cause: Throwable? = null) : IllegalStateException(message, cause)

class DocumentationContentSource(
  databaseFile: File,
  debugDatabaseFile: File,
  debugCheckIntervalMs: Long = 1_000,
) : Closeable {
  fun open()
  fun lookup(path: String): DocumentationLookup
  fun lookupRequestPath(rawPath: String): RequestLookup
  fun <T> withDatabase(block: (SQLiteDatabase) -> T): T
  fun renderNamedTemplate(name: String, path: String, contextJson: (SQLiteDatabase) -> ByteArray): ByteArray
  fun clearTemplateCache()
  override fun close()
  // 与 CoGo 一致：内部 ReentrantReadWriteLock；调试库/安装库重写切换；字典懒加载
}
```

#### 4.3.4 拦截器 / WebServer / 离线拦截

```kotlin
// com.tom.rv2ide.documentation
class DocumentationRequestInterceptor(private val contentSource: DocumentationContentSource) {
  fun intercept(request: WebResourceRequest): WebResourceResponse?
  fun servedSummary(): String
  fun clearTemplateCache()
  companion object {
    val shared: DocumentationRequestInterceptor? // 懒建；DOC_DB 未就绪返回 null 并重试
    val isSharedInitialized: Boolean
    fun clearSharedTemplateCache()
  }
}

// com.tom.rv2ide.localWebServer
data class ServerConfig(
  val port: Int = 6174,
  val databasePath: String,
  val fileDirPath: String,
  val bindName: String = "localhost",
  val debugDatabasePath: String = "/sdcard/Download/documentation.db",
  val debugEnablePath: String = "/sdcard/Download/AndroidCodeStudio.docdb.debug",
  val experimentsEnablePath: String = "/sdcard/Download/AndroidCodeStudio.exp",
  val clearCacheEnablePath: String = "/sdcard/Download/AndroidCodeStudio.docdb.cs0",
  val debugDatabaseCheckIntervalMs: Long = 1_000,
)
class WebServer(private val config: ServerConfig) {
  fun start()
  fun stop()
  fun logDatabaseLastChanged()
}

// com.tom.rv2ide.documentation
object OffDeviceRequests {
  fun isOffDevice(url: String): Boolean
  fun block(request: WebResourceRequest): WebResourceResponse?
  fun openWithConsent(activity: Activity, url: String): Boolean
  @MainThread fun keepOnDevice(settings: WebSettings, load: () -> Unit)
  @MainThread fun setOffline(offline: Boolean)
}
```

> 旗标文件名：设计建议改为 `AndroidCodeStudio.*`（与 ACS 应用身份一致），不再沿用 `CodeOnTheGo.*`；若未来需要直接兼容 CoGo 调试脚本，可在实现里同时识别两组名字（一行 `exists` 判断），但必须在 README 写清。`ServerConfig.projectDatabasePath` **不移植**（CoGo 硬编码 `org.appdevforall.codeonthego` 路径）；`/pr/pr` 改为读 ACS 的最近项目数据源或移除该端点（设计建议：Phase 2 先移除，只保留 `/pr/db`、`/pr/bs`、`/pr/ex`）。

#### 4.3.5 安装/更新/调试覆盖

```kotlin
// com.tom.rv2ide.documentation
data class DocDbVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<DocDbVersion>

data class DocDbMeta(
  val version: DocDbVersion,
  val sha256: String,
  val source: Source, // BUNDLED, DOWNLOADED, DEBUG_OVERRIDE, PLUGIN
  val installedAt: Long,
  val fileSize: Long,
  val lastModified: Long,
) { enum class Source { BUNDLED, DOWNLOADED, DEBUG_OVERRIDE, PLUGIN } }

class DocumentationDbInstaller(private val context: Context) {
  /** 首次或随包升级时安装 seed；幂等；不降级；原子替换。 */
  suspend fun installBundledIfNeeded()
  /** 安装一个下载好的内容包（校验 sha256 + schema 版本 + 完整性后原子替换）。 */
  suspend fun installPackage(file: File, sha256: String, source: DocDbMeta.Source): Boolean
  /** 读取当前安装状态（sidecar + 库内版本）。 */
  fun currentMeta(): DocDbMeta?
  /** 调试覆盖决策：返回应使用的库文件（/sdcard/Download 或安装库）。 */
  fun resolveActiveDatabase(): File
}
```

规则（【设计建议】）：

- 安装位置 `Environment.DOC_DB`（`context.getDatabasePath("documentation.db")`）；sidecar `documentation.db.meta`（JSON，同目录）记录 `DocDbMeta`。**不依赖 mtime 作为唯一版本依据**。
- 安装前校验：文件可被 `SQLiteDatabase.openDatabase(..., OPEN_READONLY)` 打开；`PRAGMA integrity_check` 为 `ok`（大库可只做快速检查 + 版本/表存在检查）；`DocumentationDatabaseVersion` 的 major 在支持范围 `[2, MAX_SUPPORTED_MAJOR]`（我们自建包恒为 3）；若 sha256 给定了则必须匹配。任何一项失败保留旧库并返回 false。
- 原子替换：写临时文件（同目录 `documentation.db.tmp`）→ 校验 → `renameTo` 覆盖 → 写 sidecar（`commit`/原子写）。ContentSource 通过 `reopenInstalledDatabaseIfRewritten`（或 sidecar 变更触发的显式 `reopen`）重新打开。
- 版本比较：候选 `version > installed` 才替换；相等但 sha256 不同 → 视为同一版本的内容修订，按 `LastChange.changeTime` 或 sha256 决定（建议：sha256 不同且候选 `changeTime` 更新才替换，且只在显式「检查更新」或启动检查时）；候选更低 → 拒绝（不降级）。
- 调试覆盖：仅 debug 构建或开发者偏好开启；路径 `/sdcard/Download/documentation.db`；比较 `(lastModified, fileSize)` 与当前活动库（比 CoGo 仅 mtime 更稳），并可选比较库内 `DocumentationDatabaseVersion` / `LastChange`；命中时日志打印路径与原因。保留「push 后 touch」的文档说明。

#### 4.3.6 Tooltip

```kotlin
// com.tom.rv2ide.idetooltips
data class IDETooltipItem(
  val rowId: Int, val id: Int, val category: String, val tag: String,
  val summary: String, val detail: String,
  val buttons: ArrayList<Pair<String, String>>, val lastChange: String,
)
object TooltipCategory { const val CATEGORY_IDE = "ide"; const val CATEGORY_JAVA = "java"; const val CATEGORY_KOTLIN = "kotlin"; const val CATEGORY_XML = "xml" }
object TooltipTag { /* ACS 自己的 tag 常量；与 tools/docdb 内容清单一一对应 */ }

object ToolTipManager {
  suspend fun getTooltip(context: Context, category: String, tag: String): IDETooltipItem?
  fun showTooltip(context: Context, anchorView: View, category: String, tag: String, requestFocus: Boolean = true)
  fun showIdeCategoryTooltip(context: Context, anchorView: View, tag: String, requestFocus: Boolean = true)
  fun dismissActiveTooltip()
  fun canShowPopup(context: Context, view: View): Boolean
}
// TooltipQuery.kt: queryTooltip / readTooltip / queryTooltipButtons（同 CoGo，requireKeyedTooltips）
// ViewUtils.kt: showTooltipIfPresent / showIdeCategoryTooltipIfPresent / longPressHelpTimeoutMillis / displayTooltipOnLongPress / performOnHold
```

【设计建议】`ToolTipManager` 不沿用 CoGo 的静态 `databaseTimestamp` 初始化；改为通过 `DocumentationDbInstaller.resolveActiveDatabase()`（或 `DocDbLocator`）在每次查询时决定路径并比较 `(mtime,size)`/sidecar；仍保留「每次 `getTooltip` 打开/关闭只读库」的简单实现（或后续改为共享只读连接并复用 ContentSource 的切换逻辑——需测锁与生命周期）。

#### 4.3.7 代码补全 tag

```kotlin
// core/lsp-api .../DocumentationReferenceProvider.kt
object DocumentationReferenceProvider {
  const val DOCS_BASE_URL = "https://developer.android.com/reference/"
  fun getUrl(data: ICompletionData): String?      // 保留（外部回退）
  fun getTag(data: ICompletionData): String?      // 【新增，移植 CoGo】android.widget.TextView#setText(android.content.CharSequence)
}
```

【设计建议】`EditorCompletionWindow` 的长按：

```kotlin
it.setOnItemLongClickListener { _, view, position, _ ->
  val item = items[position] as? com.tom.rv2ide.lsp.models.CompletionItem ?: return@setOnItemLongClickListener false
  val data = item.data
  val category = when (editor.file?.extension) { "java" -> CATEGORY_JAVA; "kt" -> CATEGORY_KOTLIN; "xml" -> CATEGORY_XML; else -> CATEGORY_IDE }
  val tag = data?.let { DocumentationReferenceProvider.getTag(it) }
  if (tag.isNullOrEmpty()) {
    // 回退旧行为：外部打开 Android 参考文档（仅当 getUrl 非空）
    val url = data?.let { DocumentationReferenceProvider.getUrl(it) } ?: return@setOnItemLongClickListener false
    /* open external url as today */
  } else {
    hide()
    TooltipManager.showTooltip(context = editor.context, anchorView = editor, category = category, tag = tag)
  }
  true
}
```

注意：CoGo 的 `getTag` 在 `DocumentationReferenceProvider.kt:45-83`；tag 形态必须与内容生产端生成的行一致（见 4.4）。

#### 4.3.8 插件贡献契约（Phase 4）

```kotlin
// core/plugin-api
interface DocumentationExtension : IPlugin {
  fun getTooltipCategory(): String
  fun getTooltipEntries(): List<PluginTooltipEntry>
  fun onDocumentationInstall(): Boolean = true
  fun onDocumentationUninstall() {}
  fun getTier3DocsAssetPath(): String? = null
}
data class PluginTooltipEntry(val tag: String, val summary: String, val detail: String = "", val buttons: List<PluginTooltipButton> = emptyList())
data class PluginTooltipButton(val description: String, val uri: String, val order: Int = 0, val directPath: Boolean = false)
interface IdeTooltipService { fun showTooltip(anchorView: View, category: String, tag: String); fun showTooltip(anchorView: View, tag: String) }
```

写入规则与 CoGo 一致（见 2.2.4）：`plugin_<pluginId>` 类别、`plugin/<pluginId>/...` 路径、单事务整类替换、字典压缩代际、32 MiB 暂存上限、10 MiB 单资产上限、`requireKeyedTooltips`。

### 4.4 内容从哪来（决策）

【设计建议，含源码事实依据】

**结论：运行时采用 CoGo v3 schema（可读 CoGo 格式），但内容自建；不照搬 CoGo 的 `documentation.db`，也不直接依赖 `OfflineDocumentationTools`。**

理由（源码事实支撑）：

1. **可达性**：CoGo 主库在 Google Drive（`ARCHITECTURE.md:139-145`），国内不可达；dev-assets 域名（`dev-assets.appdevforall.org`）同样不在 ACS 的镜像体系内。
2. **体积**：CoGo 的 `expectedSize` 声明 release `.br` 资产条目 297,763,377 字节、debug split zip 条目 224,296,960 字节（`BundledAssetsInstaller.kt:181`、`SplitAssetsInstaller.kt:205`）；ACS 有 APK 瘦身与按需下载的产品约束（`CLAUDE.md` / 记忆），不能直接打进 APK。
3. **许可与内容归属**：库内容来自 Help+Manual 导出、Kotlin 文档 JSON、Android 参考文档等，其再分发许可无法从 CoGo 源码确认；`OfflineDocumentationTools` 许可亦未核实 → 【不确定】。直接搬运有合规风险。
4. **可控性**：自建内容能精确匹配 ACS 的 `TooltipTag` 与 UI 文案（中文/英文），且可用 `tools/docdb/verify.py` 在 CI 门禁。

**内容源（ACS 自建）**：

| 内容集 | 来源 | 目标路径/类别 | 阶段 |
|---|---|---|---|
| 核心帮助页 | ACS 自己的 Markdown/HTML（`tools/docdb/content/pages/*.md` 或 `*.html`） | `i/` 或 `a/` 前缀（如 `i/index.html`、`i/build-run.html`、`i/terminal.html`、`i/ai-agent.html`） | Phase 0–1 |
| 核心 tooltip | `tools/docdb/content/tooltips/*.yaml`（与 `TooltipTag` 一一对应） | `Tooltips` 表，category `ide` | Phase 0–3（随 tag 增加） |
| 代码补全 API tooltip（可选） | 用脚本从 Android/JDK 参考文档或 KDoc 生成（CoGo 用 Dokka `kdoc2json`，见 `ARCHITECTURE.md:137`）；格式需匹配 `DocumentationReferenceProvider.getTag` | category `java`/`kotlin`/`xml`，tag 如 `android.widget.TextView`、`android.widget.TextView#setText(android.content.CharSequence)` | Phase 3+（可做独立内容包） |
| 书籍（Dynamic Bookshelf，可选） | 自建 PDF/HTML 书籍 | `Bookshelf`/`BookCategories` + `Content`（PDF） | Phase 3/4 |
| 第三方内容包（可选） | 仅在许可审查通过后，导入 CoGo 风格 v3 库/页面 | 走 `installPackage` + `verify.py` 同款检查 | Phase 3+（非必需） |

**工具链 `tools/docdb/`（新增，Python 3）**：

- `schema.sql`：v3 DDL（见 4.3.1）+ 维度初始行。
- `build.py`：读取 `content/` → 生成 `documentation.db`（v3）：
  - 页面：Markdown/HTML → 渲染所需 JSON 或 HTML；写入 `Content`（按 `ContentTypes.compression` 决定是否 Brotli 字典压缩）；`path` 规范化（无前导 `/`、无 `..`、percent-encoding 与运行时 `lookupRequestPath` 对齐）。
  - 模板：写入 `Templates`（v3 起模板文本也用同一字典 Brotli 压缩）。
  - tooltip：写入 `TooltipCategories`/`TooltipTexts`/`Tooltips`/`TooltipButtons` + 去重表；按钮 uri 指向存在的 `Content.path`。
  - 版本：写 `DocumentationDatabaseVersion(3,0,0,...)` 单行 + `LastChange('wholedb',...)`。
  - 字典：可选 `train_dictionary.py` 从内容样本训练；`build.py` 支持「无字典（plain brotli）」与「有字典」两种模式；**必须保证 `MAJOR` 与压缩方式一致**（有字典才写 `CompressionDictionary` 且 `MAJOR >= 2`；模板压缩要求 `MAJOR >= 3`）。
  - 参数与 CoGo 对齐：Brotli quality 11 / window 24；>1 MiB 内容分片 `path-1`…（且 1 MiB 整数倍补空尾块，与 `PluginDocumentationManager.kt:539-541` 一致，或读取端容忍两种——设计建议：写入端按 CoGo 行为补空块，读取端 `readChunks` 按长度终止）。
- `verify.py`：`PRAGMA integrity_check`；`DocumentationDatabaseVersion` 单行且 major=3；`UNIQUE(path)` 存在；所有 `Content.templateId` 在 `Templates` 中存在；所有 `TooltipButtons.uriId` 的 uri（去 `?query`/`#fragment`）能在 `Content.path` 找到（允许外部 `://`）；`ContentTypes.compression` 合法；Brotli 行可解码（有字典时用字典）；`LastChange` 存在；输出摘要（版本、行数、大小、sha256）。
- `pack.py`：`brotli -f -q 11 -w 24 -o documentation.db.br documentation.db` + 生成 `documentation.db.br.sha256`（或直接计算）；大包按 95 MB 分片（`*.part.00`…）并输出拼接清单（与 ACS 组件分卷约定一致）。
- `README.md`：内容格式、构建/校验/发布命令、版本与字典重训注意事项、调试覆盖 `adb push` + `touch` 提示。

**闭环**：`tools/docdb/build.py` → `verify.py` → `pack.py` → 上传到 GitHub/Gitee Release（见 4.5）→ App 下载或随包安装 → `DocumentationContentSource` 服务 → `HelpActivity`/tooltip 展示 → 更新检查（版本 + sha256）替换。

**CI（新增，参考 CoGo 的 `compress_docdb.yml` 但更简单）**：
- 新增 `.github/workflows/docdb.yml`（`workflow_dispatch` + 路径触发 `tools/docdb/**`）：安装 Python/sqlite3/brotli → `build.py` → `verify.py` → `pack.py` → 上传 artifact（或仅在 release 流程上传）。不需要 Google Drive 认证；不依赖外部 `OfflineDocumentationTools`。
- 发布：使用 ACS 的组件发布脚本（`tools/publish-optional-components.ps1` 或新 `tools/publish-docdb.ps1`）上传到 GitHub `android-acs` 与 Gitee `android-acs-mirror` 同名同内容；超过 100 MB 时分 95 MB 分卷（两边同名）；遵守三源同步规则（`CLAUDE.md`）。**若包保持小体积（核心库几 MB），不分卷最省事。**
- 校验：发布前记录 sha256；App 侧 `ReleaseAssets` 常量钉死（类似 `R2_ENGINE` 等，`ReleaseAssets.java:136-178`）；修改内容包后必须同步更新常量（否则拒绝安装）——或改用 manifest 携带 sha256（`tools/gen-acs-manifests.py` 体系），设计建议：**小包用 `ReleaseAssets` 常量，大包/多版本用 manifest**。

### 4.5 打包、安装与更新

【设计建议】

**打包（APK 内 seed）**：
- 方案 A（推荐首版）：把 `tools/docdb/` 产出的**小型核心库**（建议目标 < 10–15 MB 压缩后；内容仅核心帮助页 + 少量 tooltip）以 `documentation.db.br` 放入 `core/app/src/main/assets/data/common/docdb/`（或由 Gradle 生成资产任务放入 `data/common`），使用 `ToolsManager.getCommonAsset("docdb/documentation.db.br")` 读取（路径风格与 `idesetup`、`logger-runtime.aar` 一致，见 `IdesetupSession.kt:87`、`IDEApplication.kt:382`）。构建时可用环境变量/属性跳过（类似 CoGo `assetsSkip` 的思路，但 ACS 用 gradle 属性即可）。
- 方案 B：不随包，首次进入帮助或后台首次启动时按需下载核心包。缺点是首装离线无帮助；推荐 A（小 seed）+ B（可选大包）。
- 注意：`documentation.db.br` 外层 Brotli（无字典，普通 `BrotliInputStream` 解压即可，类似 CoGo `BundledAssetsInstaller.kt:144`）；库内 `Content`/`Templates` 行才用共享字典。两者不要混淆。

**安装**：
- `DocumentationDbInstaller.installBundledIfNeeded()`：
  - 触发点：`BaseApplication.onCreate` 之后后台线程，或首次 `HelpActivity`/`ToolTipManager`/`DocumentationRequestInterceptor.shared` 访问时懒触发（避免首启阻塞）。**与 JDK/SDK 安装状态无关**（修复 CoGo 首装后更新不替换的问题）。
  - 若 `Environment.DOC_DB` 不存在 → 解压 seed `.br` 到临时文件 → 校验 → rename → 写 sidecar。
  - 若已存在 → 读取库内版本与 sidecar；仅当 seed 版本更高（或同版本但 seed sha256 不同且 `LastChange.changeTime` 更新）才替换；否则跳过。
  - 校验失败：保留旧库，日志 `docdb install failed: ...`，不崩溃。
- `DocumentationDbInstaller.installPackage(...)`：下载内容包后同样走校验 + 原子替换；更新 `DocumentationContentSource`（其 `reopenInstalledDatabaseIfRewritten` 会在文件 mtime 变化后重开；也可在安装成功后显式通知 `DocumentationRequestInterceptor.shared?.clearTemplateCache()` 并调用 `refreshDatabase`——注意 `refreshDatabase` 是 `@VisibleForTesting`，可新增公开 `reload()`）。

**更新检查**：
- 触发：启动后延迟 + 节流（如 24h，偏好可关）；或设置页「检查文档更新」；只在网络可用时。
- 源：`MirrorSources.candidates("docdb-v1", "documentation.db.br")`（常规版 GitHub→代理→Gitee；CN 版 Gitee 优先），与 `MirrorSources.orderedBases`/`candidates` 一致（`MirrorSources.kt:191,212,225`）；下载用 `MirrorSources.download`/`downloadParts` 或 `ReleaseAssets.Request`（带取消/进度，`ReleaseAssets.java:455`）。
- 比较：下载后先读 `DocumentationDatabaseVersion`/`LastChange` 与本地比较，或直接比对 sha256；只有「更新」才安装；sha256 不匹配直接丢弃并日志。
- 三源同步：GitHub release tag（如 `docdb-v1`）+ Gitee 同名文件；若走 `components-v1` 需确认 tag 命名与 `ReleaseAssets.RELEASE_TAG` 一致（`ReleaseAssets.java:103`）——建议新 tag `docdb-v1` 并在 `ReleaseAssets` 里支持「per-asset tag」或新增下载方法（当前 `ReleaseAssets` 的 base 统一拼 `RELEASE_TAG`，需要小改，标注为设计点）。
- 版本策略见 4.10。

**存储**：`Environment.DOC_DB = context.getDatabasePath("documentation.db")`；sidecar `documentation.db.meta`；临时文件同目录（保证 rename 同文件系统原子）；清理策略：安装成功后删临时文件；不保留旧版本副本（失败时旧库未被替换）。

### 4.6 运行时查询与拦截

【设计建议】

- 逐字移植 `DocumentationContentSource` / `DatabaseTemplateLoader` / `RangeResponse` / `ContentTypeHeaders` / `DocumentationCompression` / `DatabaseVersionResolver` / `DocumentationRequestInterceptor` / `OffDeviceRequests` 到 `core/documentation`（保留 GPL 头，加 ACS 出处注释）。
- 关键契约保持不变：
  - URL 空间 `http://localhost:6174/...`；路径 = `url.encodedPath.removePrefix("/")`；先 raw 后 percent-decoded；`pr/` 不由拦截器处理。
  - 拦截器：GET only、host/port 匹配、`CodeOnTheGo.nointercept` → ACS 名 `AndroidCodeStudio.nointercept`（或双认）；`RangeResponse` 206 语义；`shared` 懒建且不缓存 null。
  - `WebServer`：仅 GET；`/pr/bs`、`/pr/db`、`/pr/ex`（`/pr/pr` 不移植或适配）；只回显 `TemplateRenderException`；启动/停止由 `MainActivity`（或 app 级单例）管理；建议修复 CoGo 的「MainActivity 销毁后无回退」问题：在 `IDEApplication`/`BaseApplication` 级别持有单例服务器（或至少在 HelpActivity 生命周期内确保可回退）。`bind` 失败（端口占用）只日志，拦截器仍工作。
  - 调试库切换：保留 `DocumentationContentSource` 的 mtime 比较 + 失败时间戳去重 + 1s 限频；`ToolTipManager` 走统一的 `resolveActiveDatabase()`（见 4.3.5）。
  - 字典与模板：按版本门控（2/3）；模板压缩仅 v3；解码失败日志带模板名与库路径；不把原始异常消息（含 SQL/路径）返回给客户端。
- 线程模型：保持 `ReentrantReadWriteLock`；`switchToDatabase` 先开新库再关旧库；`clearTemplateCache` 写锁；`lookup`/`withDatabase` 读锁；注意 `renderNamedTemplate` 的回调在同一读锁下执行（`contextJson` 里不能再调 `withDatabase`，会死锁——CoGo 注释 `DocumentationContentSource.kt:400-404`，移植时保留警告）。
- 调试旗标：建议统一放在 `/sdcard/Download/`（`AndroidCodeStudio.docdb.debug`、`AndroidCodeStudio.exp`、`AndroidCodeStudio.docdb.cs0`、`AndroidCodeStudio.nointercept`）；也可与 07b 的 Experiment 开关对接（`AndroidCodeStudio.exp` 与实验框架二选一或并行，需在 07b 落地后统一）。

### 4.7 WebView 帮助页 UI

【设计建议】

- 新增 `HelpActivity`（`core/app/src/main/java/com/tom/rv2ide/activities/HelpActivity.kt`，或 `activities/editor/HelpActivity.kt`），参考 CoGo `HelpActivity.kt:46-351`：
  - Intent extras：`url`（`CONTENT_KEY`）、`title`（`CONTENT_TITLE_KEY`）；`launch(context, url, title)`。
  - 布局：Toolbar + WebView（+ 可选进度/错误页）；使用 ACS 现有主题/`EdgeToEdgeIDEActivity` 或 `BaseIDEActivity` 风格（ACS 有 `EdgeToEdgeIDEActivity`，`PreferencesActivity.kt:39` 继承它）；WebView 设置参考 `HelpActivity.kt:140-146`（JS、DOM storage、mixed content；**注意**：`allowFileAccessFromFileURLs`/`allowUniversalAccessFromFileURLs` 在 targetSdk 28 可用但应只在必要页面开启，安全上建议默认关闭 file access，仅 `http://localhost:6174` 与 `file:///android_asset/` 白名单）。
  - `WebViewClient.shouldInterceptRequest`：`DocumentationRequestInterceptor.shared?.intercept(request) ?: OffDeviceRequests.block(request) ?: super.shouldInterceptRequest(...)`（同 CoGo `HelpActivity.kt:151-157`）。
  - `shouldOverrideUrlLoading`：`http://localhost:6174/` 留在 WebView；外链走 `OffDeviceRequests.openWithConsent(activity, url)`（ACS 实现，内部用 AlertDialog + `BaseApplication.openUrl`）；`mailto:/tel:/sms:` 交给系统。
  - 返回键：WebView `goBack()` 否则 finish；Toolbar 返回箭头根据 `canGoBack()` 显示。
  - `onPageFinished` 日志：`Loaded '<url>' in <ms> ms; in-process totals: <servedSummary>`（用于实机验收日志）。
  - 加载前 `OffDeviceRequests.keepOnDevice(webView.settings) { webView.loadUrl(url) }`（或 `setOffline` 先设置模式）。
- 入口：`BaseApplication.openDocs()` 改为：若 `Environment.DOC_DB` 存在且可读 → `HelpActivity.launch(context, "http://localhost:6174/i/index.html", getString(R.string.title_help))`；否则回退 `openUrl(DOCS_URL)`（并提示文档库未安装）。`MainActivity.kt:118-120` 与 `MainFragment.kt:139` 不变（都调 `openDocs`）。
- `FAQActivity`（可选）：如果保留 FAQ 入口，简单 WebView + 拦截器；ACS 当前无 FAQ 入口，可跳过。
- Tooltip 的「查看完整文档」链接：`ToolTipManager` 按钮 URL 统一拼 `http://localhost:6174/`，点击 → `HelpActivity.launch(context, url, title)`（同 CoGo `ToolTipManager.kt:166-168,344-348`）。
- Bookshelf（可选，Phase 3/4）：`/pr/bs` 端点 + `bookshelf` 模板 + `Bookshelf`/`BookCategories` 表；入口可放帮助首页。若不做，schema 仍保留表（不影响）。

### 4.8 代码补全 tooltip 与 UI 长按帮助

【设计建议】

- 模块 `core/idetooltips` 移植 CoGo 的 `ToolTipManager`/`TooltipQuery`/`ViewUtils`/资源；`TooltipTag` 先定义 ACS 第一阶段要接的 tag（建议：主屏动作 `main.action.createproject` 等、编辑器工具栏、偏好页各屏、代码动作对话框），并与 `tools/docdb/content/tooltips/` 清单一一对应；新增一个单测/脚本检查「每个 `TooltipTag` 常量在 seed db 中有行」（防止接入了 tag 却没内容）。
- 长按接入：用 `View.displayTooltipOnLongPress(context, tag)`（移植 `ViewUtils.kt:93`，内部 `performOnHold` 实现 800ms/2×系统长按时长，短按仍触发点击）；对已有 `setOnLongClickListener` 的控件注意不要双重触发（`ViewUtils` 注释说明处理方式，`ViewUtils.kt:65-124`）。
- 代码补全：见 4.3.7。接入点 `EditorCompletionWindow.kt:58-80`；依赖 `editor/impl` → `core/idetooltips` → `core/documentation` → `core/common` → `editor/lexers`（无环）。若担心 `editor/impl` 增加依赖，可改为把 `ToolTipManager.showTooltip` 通过 `core/lsp-api` 的一个小接口注入——但当前依赖图允许直接依赖，建议直接加并测构建。
- Hover（LSP）浮层不改；后续可在 `HoverTooltipManager` 的卡片里加「完整文档」按钮（可选）。
- Tooltip UI：移植 `ide_tooltip_window.xml` 与 `strings.xml` 的 `tooltip_html_template`、`tooltip_links_html_template`、`tooltip_detail_links_template`、`tooltip_missing_fallback_html`、`docs_url` 等；**不移植** CoGo 的 feedback/sponsor 按钮（依赖 `FeedbackManager`/赞助链接，与 ACS 无关），保留 See more + 链接按钮 +（可选）info 调试按钮（debug 构建）。
- 暗色/亮色取色使用 ACS 主题色（`isSystemInDarkMode()` 等价物；ACS 有 `IThemeManager`/主题偏好，需适配，标注为待定）。

### 4.9 插件文档贡献（Phase 4）

【设计建议】依赖 01 插件体系落地：

- 在 `core/plugin-api` 增加 `DocumentationExtension`、`PluginTooltipEntry`、`PluginTooltipButton`、`IdeTooltipService`（签名见 4.3.8；保留 CoGo 的 `directPath` 二进制兼容构造器思路）。
- 在 `core/plugin-manager`（或 01 的插件管理模块）增加 `PluginDocumentationManager`、`PluginTooltipTables`、`Tier3AssetWalker`、`ExtensionToContentTypeResolver`、`PluginTooltipNaming`；逻辑照 2.2.4。
- 插件生命周期接入：参考 CoGo `PluginManager.kt:844-875`（安装/激活时 `verifyAndRecreateDocumentation` + `verifyAndRecreateTier3Documentation`；卸载时移除）；具体钩子以 01 的实现为准。
- 插件写库前置条件：`documentation.db` 存在且声明版本 ≥ 3；否则跳过并日志（不创建 schema）。
- 压缩代际：用 SharedPreferences（如 `plugin_tier3_docs`）记录 `TIER3_COMPRESSION_GENERATION`；升级压缩方式时 bump。
- 安全：沿用 CoGo 的路径规范化、单资产/总暂存上限、事务整类替换、只接受插件 APK 的 AssetManager。
- 若 01 延期：本阶段不启动；Phase 0–3 不依赖插件体系，可独立完成并交付。

### 4.10 版本策略

【设计建议】

- **ACS 起始 schema 版本：`3.0.0`**（与 CoGo v3 相同表结构）；`DocumentationDatabaseVersion` 单行；`tools/docdb/build.py` 写死/由参数写入。
- **读兼容**：`MAJOR >= 2` 才启用字典 Brotli（`Content`）；`MAJOR >= 3` 才读 tooltip（`requireKeyedTooltips`）且模板压缩；`MAJOR < 2` 的库按 plain Brotli / plain 模板读（为了理论上的旧包；我们自建包不需要，但保留代码语义与 CoGo 一致）。
- **拒绝未知更高 major**：`MAX_SUPPORTED_MAJOR = 3`。`DocumentationDbInstaller` 安装前若 `major > 3` 拒绝（保留旧库）；`DocumentationContentSource` 若运行中遇到 `major > 3` 打 warn 并拒绝（避免用 v3 语义误解码未来格式）——这是相对 CoGo 的收紧，需在测试里覆盖。
- **安装器比较规则**：`(major, minor, patch)` 字典序比较；候选 > 已装 → 安装；候选 < 已装 → 拒绝（不降级）；相等 → 若 sha256 相同则跳过，不同则比较 `LastChange('wholedb').changeTime`（候选更新才替换）。
- **调试覆盖**：调试库版本 < 3 时 `ToolTipManager` 会拒绝（CoGo 行为，`TooltipQuery.kt:38-45` + `requireKeyedTooltips`）；`Content` 读取按版本处理。日志明确打印 debug 库路径与版本。
- **内容修订与 schema 修订分离**：仅内容变化（页面/tooltip 文本）→ 同 major 提升 minor/patch（或同 semver 但更新 `LastChange`/sha256）；schema/压缩/模板规则变化 → 提升 major（并需同时更新 App 的 `MAX_SUPPORTED_MAJOR` 与 `tools/docdb`）。旧 App 遇到新 major 包拒绝安装（见上），避免「装了读不了」。
- **多语言**：`UNIQUE(path)` 限制仍在；如未来需要中文帮助，设计建议用**路径前缀**（如 `zh/i/index.html`）而非改 `languageID`，因为改 `UNIQUE(path, languageID)` 需要跨工具/运行时的 schema 变更；在 7.3 列为未决。

### 4.11 兼容与迁移

【设计建议】

- ACS 无历史文档库，无需迁移旧库；只需处理：
  - 已安装旧版 ACS 升级到带 docdb 的版本：首次触发 `installBundledIfNeeded()` 安装 seed。
  - 调试覆盖文件残留（`/sdcard/Download/documentation.db`）可能被误当新库：比较 `(mtime,size)` + 版本/校验；版本 < 3 的调试库只影响 tooltip 读取（Content 仍可读，按 v2 语义）。
  - 若用户从 CoGo 导入 `documentation.db`（第三方内容包）：schema v3 兼容可直接读；但需许可审查（4.4）。
  - 与 ACS 现有外部文档链接 `DOCS_URL`：保留为 fallback。
- 与 01/06/07b 的兼容：`core/plugin-api` 的 `DocumentationExtension` 在 01 落地后加入；`subprojects/pebble` 的 Kotlin/Java 版本与 AGP 9.2/Kotlin 2.3 兼容（纯 Java 库，风险低；CoGo 用 AGP 9.3.1/Kotlin 2.3.21 可作参考）；`AndroidIDEAssetsPlugin` 资产生成与 `07a` 的构建约定一致。
- `targetSdk 28` 保持（与 CoGo 一致），`androidx.webkit` 的 `PROXY_OVERRIDE` 特性需运行时检查（`OffDeviceRequests.kt:164-178`），不支持时降级为仅 `shouldInterceptRequest` 拦截并日志告警。

### 4.12 权限与安全

【设计建议】

- 继承 CoGo 的全部安全约束（2.7）：只读库、错误不回显 SQL/路径、`ContentTypeHeaders` 防响应拆分、`OffDeviceRequests` 离线拦截 + 外链确认 + 代理覆盖、插件路径规范化/限额/事务。
- ACS 额外：
  - `HelpActivity` 的 WebView 默认关闭 `allowFileAccessFromFileURLs`/`allowUniversalAccessFromFileURLs`（CoGo 为兼容 Help+Manual 打开；ACS 自建内容不需要 file URL，除非明确需要）；JS 默认按页面需要（CoGo 开 JS，`HelpActivity.kt:140`）。
  - 外部链接确认：ACS 当前 `BaseApplication.openUrl` 无确认（`BaseApplication.java:210-240`）；为文档 WebView 新增 `openWithConsent`（AlertDialog 显示目标 host，用户确认后 `Intent.ACTION_VIEW`）。
  - 调试覆盖仅 debug 构建或开发者偏好（CoGo 的 TODO：`ToolTipManager.kt:70` 注释说 debug 库代码应只在 debug 构建存在）；release 版忽略 `/sdcard/Download/documentation.db`（或仅当显式开发者开关）。
  - 内容包下载必须 sha256 校验（`ReleaseAssets` 风格）；镜像被劫持/坏缓存不落位。
  - `WebServer` 只在 `localhost` 绑定；若端口被占，记录日志，拦截器路径仍可用。
  - 调试旗标文件在 `/sdcard/Download/`：targetSdk 28 下需存储权限（ACS 已请求存储权限用于项目目录）；Android 11+ 分区存储可能影响，见 7.3。

### 4.13 调试覆盖

【设计建议】

- 路径保持 `/sdcard/Download/documentation.db`（与 CoGo 一致，便于开发习惯）；同时支持 app 专属外部目录 `context.getExternalFilesDir(null)/documentation.db` 作为备选（不需要存储权限，适合 Android 11+）。
- 比较规则：`(lastModified, fileSize)` 任一大于当前活动库，或 sidecar/库内版本更高 → 覆盖；失败记录 `(mtime,size)` 避免每次重试。保留 `DocumentationContentSource` 的 1s 限频与 `failed*Timestamp` 语义；`ToolTipManager` 复用同一决策函数（修复 CoGo 静态 `databaseTimestamp` 的问题）。
- 日志：命中时 `log.info("Using debug documentation database '{}' (version {}).", path, version)`；失败时 `log.error(...)`；拒绝低版本 tooltip 时 `log.warn("Debug documentation database '{}' declares version {}; tooltips need 3+.", ...)`。
- 文档化 `adb push` 坑：`adb push documentation.db /sdcard/Download/ && adb shell touch /sdcard/Download/documentation.db`（或我们的实现同时比 size，减少误判，但仍建议 touch）。
- 调试旗标：`AndroidCodeStudio.docdb.debug`（WebServer 详细日志）、`AndroidCodeStudio.exp`（实验 CSS）、`AndroidCodeStudio.docdb.cs0`（清模板缓存，同时清 `DocumentationRequestInterceptor` 的 shared 缓存）、`AndroidCodeStudio.nointercept`（回退 WebServer）。旗标在启动时冻结（同 CoGo `WebServer.kt:133-140`），改后重启服务器/进程。

---

## 5. 分阶段实施计划

> 每阶段都是**可运行闭环**：有内容、有安装、有展示、有验收；不是「先搭架子后补洞」。
> 阶段依赖：Phase 0 → Phase 1 → Phase 2 → Phase 3；Phase 4 额外依赖 01 插件体系。

### Phase 0 — 契约冻结与内容工具链（无 App 运行时改动）

**范围**

- 冻结 schema v3 契约（4.3.1 DDL 与版本规则）；确定内容来源决策（4.4）与 `TooltipTag` 首批清单。
- 新增 `tools/docdb/`：`schema.sql`、`build.py`、`verify.py`、`pack.py`、`content/`（至少 3 个帮助页 + 5 条 tooltip）、`README.md`。
- 新增 `core/documentation` 模块骨架与纯逻辑类（`DatabaseVersionResolver`、`ContentTypeHeaders`、`RangeResponse`、分片/路径辅助、`DocDbVersion` 比较），配 JVM 单测。
- 决定并记录测试依赖策略（是否引入 robolectric/mockk；至少纯逻辑用 JUnit4）。

**完成态**

- `python tools/docdb/build.py --out build/docdb/documentation.db` 产出合法 v3 库；`verify.py` 通过并打印版本/行数/sha256；`pack.py` 产出 `.br`。
- 纯逻辑单测在 `:core:documentation:test` 通过（版本解析、Range、MIME/charset、版本比较、路径规范化）。
- 文档：`tools/docdb/README.md` 说明「内容从哪来、如何加页面/tag、如何校验/发布」。

**禁止半成品检查**

- [ ] 没有 `schema.sql`/`verify.py` 就不写任何运行时 SQL。
- [ ] 库必须声明 `DocumentationDatabaseVersion` 且 major=3；不得留下无版本表的产物。
- [ ] 每个 tooltip 的按钮 uri 必须能解析到 `Content.path`（verify 强制）。
- [ ] 不得把 CoGo 的 `documentation.db` 或 `OfflineDocumentationTools` 代码/内容复制进仓库（除非单独完成许可审查并记录）。

**依赖**：无（可立即开工）。

### Phase 1 — 最小可运行闭环：安装 → 读取 → 帮助页

**范围**

- `core/documentation`：移植 `DocumentationContentSource`（含 `DatabaseTemplateLoader`、字典解码、分片、调试切换的最小版）、`DocumentationCompression`、`Environment.DOC_DB`；新增 `DocumentationDbInstaller`（仅 bundled seed 安装，原子 + sidecar + 不降级）。
- 依赖接入：`core/common/build.gradle.kts` 或 `core/documentation/build.gradle.kts` 加 brotli4j（含 Android native）+ Pebble（vendored `subprojects/pebble` 或 Maven）+ gson。
- `core/app`：`HelpActivity`（WebView + 基础 `shouldInterceptRequest` 走 `DocumentationRequestInterceptor` + 本地页面加载 + 返回导航）；`BaseApplication.openDocs()` 本地优先（库缺失回退外部 README）；seed `documentation.db.br` 随包（`assets/data/common/docdb/`，生成资产登记）。
- `DocumentationRequestInterceptor` 最小版（host/port/GET/`pr/` 拒绝；Range 206 可后置到 Phase 2，但若页面无 Range 需求可先简化——**禁止**：若先简化，必须保留接口并在 Phase 2 补齐，不能永远缺）。

**完成态**

- 全新安装 → 点「文档」→ `HelpActivity` 打开 `http://localhost:6174/i/index.html` → 页面文字可见、无网络请求；日志显示内容来自库。
- App 升级覆盖安装后，若 seed 版本更高，已安装库被原子更新（验证不再重现 CoGo「更新不替换」）；若同版本则跳过。
- 卸载/清数据后重装仍可正常打开。

**禁止半成品检查**

- [ ] 不得把安装绑在 JDK/SDK 安装状态上（必须独立触发/幂等）。
- [ ] 不得在没有校验（打开 + 版本 + 完整性）的情况下覆盖 `Environment.DOC_DB`。
- [ ] 不得在 `Environment.DOC_DB` 未初始化时崩溃（`ToolTipManager` 等不得在静态初始化读它）。
- [ ] `HelpActivity` 必须在库缺失/损坏时给出可理解的错误/回退（外部 README），不能白屏。
- [ ] 不得在 release 构建中读取 `/sdcard/Download/documentation.db`（除非显式开发者开关）。

**依赖**：Phase 0。

### Phase 2 — 传输与安全完善：WebServer + 离线拦截 + 调试覆盖

**范围**

- 移植 `WebServer`（`localhost:6174`、GET、`/pr/db`、`/pr/bs`、`/pr/ex`；`/pr/pr` 移除或适配 ACS 数据源）、`ServerConfig`、启停生命周期（修复 MainActivity 销毁后无回退的问题：app 级持有或 HelpActivity 自启）；接入 `MainActivity`/`IDEApplication`。
- 移植 `OffDeviceRequests`（`block`、`openWithConsent`（ACS 版）、`keepOnDevice`、`setOffline`、`androidx.webkit` 代理覆盖与降级）；在 `HelpActivity`、tooltip WebView 全部接入；引入 `androidx.webkit` 依赖（或先只做 `shouldInterceptRequest` 版并记录降级）。
- 调试覆盖：`/sdcard/Download/documentation.db`（debug 构建/开发者开关）+ `(mtime,size)` 比较 + 日志 + `failed*Timestamp`；调试旗标 `AndroidCodeStudio.*`；`nointercept` 哨兵；`cs0` 清缓存（清两处）。
- `RangeResponse` 完整语义 + `ContentTypeHeaders`（与拦截器共用）。

**完成态**

- 设 `AndroidCodeStudio.nointercept` 后页面仍能通过 `WebServer` 打开；撤掉后回到进程内（日志 `servedSummary` 显示 in-process 计数）。
- 页面引用的站外资源被本地 204 拦截并日志 `Blocked an off-device request to ...`；点击外链弹确认框；拒绝则不打开。
- `adb push` 一个新版本调试库（即使 mtime 旧，若 size/版本变化）或 `touch` 后，ContentSource 与 ToolTipManager 都切到调试库并有日志；损坏调试库不导致崩溃/死循环重试。
- `WebServer` 只监听 localhost；端口被占时启动失败只日志，拦截器路径仍可用。

**禁止半成品检查**

- [ ] 不得两套 MIME/charset 规则（必须共用 `ContentTypeHeaders`）。
- [ ] 不得在错误响应里回显 SQL 文本或数据库绝对路径。
- [ ] 不得让 `OffDeviceRequests` 的代理覆盖在 WebViewFeature 不支持时崩溃（必须降级 + 日志）。
- [ ] 不得保留 `/pr/pr` 的 CoGo 硬编码路径。
- [ ] 调试覆盖不得只比较 mtime（至少 mtime+size；保留 `touch` 文档）。

**依赖**：Phase 1。

### Phase 3 — Tooltip 体系 + 代码补全 tooltip + 内容包更新

**范围**

- 新增 `core/idetooltips`：移植 `ToolTipManager`、`TooltipQuery`、`IDETooltipItem`、`TooltipCategory`、`TooltipTag`（ACS 首批 tag）、`ViewUtils`、布局/字符串/颜色/动画；适配 ACS 主题（亮/暗）。
- 接入：主屏动作、编辑器工具栏/对话框、偏好页等首批控件长按帮助（每个 tag 必须有 seed db 行 + 单测/日志验收）；`TooltipManager` 的链接打开 `HelpActivity`；无 tooltip 时的 fallback（`tooltip_missing_fallback_html` + `docs_url`）。
- 代码补全：`DocumentationReferenceProvider.getTag`（移植）+ `EditorCompletionWindow` 长按改用 `ToolTipManager`（无 tag 时回退 `getUrl` 外部打开）；`DocumentationReferenceProviderTest`。
- 内容包更新：`tools/docdb` 增加发布脚本/说明；`ReleaseAssets`（或新 `DocDbUpdater`）用 `MirrorSources.candidates("docdb-v1", ...)` 下载 + sha256 校验 + `DocumentationDbInstaller.installPackage`；启动/设置页检查更新；版本比较不降级；原子替换 + 重开。
- （可选）Bookshelf：`/pr/bs` + `bookshelf` 模板 + 表数据；若不做，明确列为后续。
- （可选）API 参考 tooltip 内容包（`java`/`kotlin`/`xml` 类别）生成脚本；首批可只 seed 少量（如 `android.widget.TextView`、`java.lang.String`）用于验证代码补全链路。

**完成态**

- 长按任一已接 tag 的控件 → Tier 1 summary 弹出；See more → Tier 2 detail + 链接；点链接进入 `HelpActivity` 对应本地页；无内容 tag 显示 fallback（不崩）。
- 补全列表长按 `TextView` 补全项 → 显示 `java`/`kotlin` 类别 tooltip（若内容包有该 tag）；无内容时回退旧的外部文档链接。
- 设置页/启动检查发现新内容包 → 下载（三源顺序，CN 版 Gitee 优先）→ sha256 校验 → 原子替换 → 无需重启即可看到新页面（或提示重启）；降级包被拒绝并日志。
- 单测覆盖 `TooltipQuery`/`TooltipQueryButtons`/tag 生成/版本比较/安装器（含拒绝降级与坏 sha256）。

**禁止半成品检查**

- [ ] 不得接入没有 db 内容的 tag（要么同时加内容与测试，要么不接；允许清单化 fallback 但必须记录）。
- [ ] 不得让 `ToolTipManager` 在静态初始化读 `Environment.DOC_DB`。
- [ ] 不得把更新做成「只下载不校验」或「校验失败仍替换」。
- [ ] 不得在 release 构建启用 `/sdcard/Download` 调试覆盖（除非开发者开关）。
- [ ] 不得让补全长按回归为「只开外部浏览器」而丢失 tooltip 分支（或反之）。

**依赖**：Phase 1、Phase 2（拦截器/离线拦截已就绪）；01 不阻塞（插件贡献在 Phase 4）。

### Phase 4 — 插件文档贡献与内容生产扩展（依赖 01 插件体系）

**范围**

- `core/plugin-api`：`DocumentationExtension`、`PluginTooltipEntry`、`PluginTooltipButton`、`IdeTooltipService`（保留二进制兼容构造器策略）。
- `core/plugin-manager`（01 落地后）：移植 `PluginDocumentationManager`、`PluginTooltipTables`、`Tier3AssetWalker`、`ExtensionToContentTypeResolver`、`PluginTooltipNaming`；接入插件安装/激活/卸载钩子；`verifyAndRecreate*`。
- 示例插件（`addons` 或示例工程）：贡献 1 条 tooltip + 1 个 Tier 3 页面；端到端验证（安装→出现→卸载→消失）。
- 内容生产扩展：API 参考内容生成（Dokka/kdoc2json 风格或自有脚本）、Help+Manual 导入（如需要）、Bookshelf 数据；CI `.github/workflows/docdb.yml` 与发布脚本。
- 文档：插件作者指南章节（`docs/plugin-api.md` 或 01 文档）、`docs/documentation-database.md`（ACS 版）。

**完成态**

- 插件安装后，其 tooltip 可在对应 UI 触发；Tier 3 页面可通过 `http://localhost:6174/plugin/<pluginId>/...` 在 Help 中打开；卸载后行被清理；重装幂等；数据库版本 < 3 时拒绝写入并日志。
- 示例插件与测试通过；CI 能构建/校验/打包 db。

**禁止半成品检查**

- [ ] 01 未落地前不得合并 Phase 4 代码（或必须以特性开关隔离且不默认启用）。
- [ ] 不得在 App 侧改 schema；所有 DDL 变更只来自 `tools/docdb`。
- [ ] 插件写库不得绕过 `requireKeyedTooltips`、路径规范化、限额、事务。
- [ ] 不得让插件压缩代际逻辑缺失（否则 v2 明文行在 v3 字典库中不可读）。

**依赖**：Phase 0–3 + 01 插件体系。

### 阶段依赖总表

| 阶段 | 依赖 | 可独立交付 | 关键产物 |
|---|---|---|---|
| Phase 0 | 无 | 是 | `tools/docdb/` + seed db + 纯逻辑单测 |
| Phase 1 | Phase 0 | 是 | `core/documentation` + `HelpActivity` + seed 安装 |
| Phase 2 | Phase 1 | 是 | `WebServer` + `OffDeviceRequests` + 调试覆盖 |
| Phase 3 | Phase 1、Phase 2 | 是 | `core/idetooltips` + 补全 tooltip + 内容包更新 |
| Phase 4 | Phase 0–3 + 01 | 否（依赖 01） | 插件文档贡献 + 内容生产扩展 |

---

## 6. 测试与验收标准

### 6.1 测试分层

【设计建议】

- **JVM 单测（JUnit4，ACS 现有风格）**：纯逻辑不碰 Android `SQLiteDatabase`/WebView：
  - `DatabaseVersionResolverLogicTest`（用抽象 `VersionQuery`/fake 游标，或把 SQL 行解析抽成纯函数）：最新行选择（changeTime DESC, rowid DESC）、多行告警、NULL、无版本表、`requireKeyedTooltips` 边界（2/3/null/4）。
  - `RangeResponseTest`（移植 CoGo：单 range、后缀 range、多 range、畸形、不可满足、空内容、206/200、计数）。
  - `ContentTypeHeadersTest`（移植：text/*、+xml、application/json 无 charset、text/text 归一、控制字符拒绝、参数解析/引号）。
  - `DocDbVersionTest` / 安装器决策（纯函数：版本比较、不降级、sha256 相同跳过、changeTime 比较、拒绝 major>3）。
  - `DebugOverrideDecisionTest`（mtime/size/版本比较、失败时间戳去重）。
  - `DocumentationPathTest`（`..` 拒绝、前导 `/`、percent-encoding/`+` 语义、`jstopics` 正则）。
  - `DocumentationReferenceProviderTest`（`getTag`：类/成员/方法参数/嵌套类/非白名单包返回 null）。
  - `TooltipTagCoverageTest`（反射/清单检查 `TooltipTag` 常量都在 `tools/docdb/content/tooltips/` 清单中）。
- **SQLite/模板/压缩测试**：
  - 方案 1（推荐）：在 `core/documentation` 的 `androidTest`（instrumented）用设备上的真实 `SQLiteDatabase` + brotli4j Android native 读 seed db：lookup、分片重组、字典解码、模板渲染（include/extends/cycle）、调试库切换、重开；WebView 拦截器用 `WebView` 真机或 Robolectric（若引入）。
  - 方案 2：引入 Robolectric + MockK（CoGo 用 `mockkStatic(SQLiteDatabase)`，见 `DocumentationContentSourceTest.kt:47-72`）做 JVM 测试；需新增测试依赖。若引入，注意 ACS 当前 `libs.versions.toml` 无 `tests.*`，应集中添加并记录在 07b。
  - Brotli 字典 round-trip 的主机测试：brotli4j 桌面 native（`native-windows-x86_64`/`native-linux-x86_64`）可跑，但需单独接线（CoGo 注释 `common/build.gradle.kts:55-61`）；最小要求是设备测试 + `tools/docdb/verify.py`。
- **设备/UI 测试**（按 ACS 规则用 `android-ui-test` 技能 + 日志验收）：
  - 首装 → 打开文档 → 断言首页标题/正文可见；检查 logcat 有 `Loaded ... in-process totals` 且无外网请求（或日志 `Blocked an off-device request` 仅出现在预期外链测试）。
  - 长按控件 → tooltip PopupWindow 出现（uiautomator2 查文本）；See more → detail；点链接 → HelpActivity。
  - 补全项长按 → tooltip（用 seed 中有的 tag 测）。
  - 调试覆盖：`adb push` + `touch` → 重启/切页 → 日志 `Swapped to the debug database` 或等价；恢复删除后回到安装库。
  - 更新：安装旧包 → 放入新内容包/新 seed → 触发检查 → 版本更新、旧库不降级、坏 sha256 被拒。
- **内容工具链测试**：`tools/docdb/verify.py` 作为 CI 门禁；`test_*.py`（可选）验证示例页面/链接。

### 6.2 单测清单（按阶段）

| 测试 | 阶段 | 覆盖点 |
|---|---|---|
| `DatabaseVersionResolverTest` | 0/1 | 版本表解析、最新行、降级语义、requireKeyedTooltips |
| `ContentTypeHeadersTest` | 0 | charset/MIME/控制字符/参数 |
| `RangeResponseTest` | 0/2 | 206/200/多 range/畸形/空内容 |
| `DocDbVersionAndInstallPolicyTest` | 0/1 | 比较、不降级、sha256、拒绝 major>3 |
| `DocumentationPathTest` | 0 | 路径规范化/编码/jstopics |
| `DocumentationContentSourceTest` | 1 | lookup、分片、字典门控、模板、调试切换（fake 或 instrumented） |
| `DocumentationRequestInterceptorTest` | 1/2 | host/port/GET/`pr/`/sentinel/Range/计数 |
| `OffDeviceRequestsTest` | 2 | isOffDevice 边界、block、consent、keepOnDevice 降级 |
| `WebServerTest` | 2 | 路由、错误不回显、bookshelf JSON、启停/退避（可移植 CoGo 的测试） |
| `TooltipQueryTest` | 3 | 查询键/顺序/版本拒绝/重复/缺失 |
| `ToolTipManagerTest` | 3 | 调试路径决策（不依赖静态初始化）、fallback |
| `DocumentationReferenceProviderTest` | 3 | getTag 形态/白名单 |
| `PluginTooltipTablesTest` | 4 | 写/删/幂等/去重/版本拒绝 |
| `DocumentationDbInstallerTest` | 1/3 | 原子替换、sidecar、坏包拒绝 |
| `tools/docdb/verify.py` | 0+ | schema/引用/完整性/sha256 |

### 6.3 逐阶段验收矩阵

| 阶段 | 验收动作 | 通过标准（可观测） |
|---|---|---|
| 0 | 运行 `build.py`/`verify.py`/`pack.py`；跑纯逻辑单测 | verify 输出 OK + 版本 3.0.0 + sha256；单测全绿 |
| 1 | 黑鲨/真机全新安装 → 点文档 | 本地页渲染；日志有内容源命中；断网可看；升级安装后库可更新（版本更高时） |
| 2 | 建 `AndroidCodeStudio.nointercept` → 重开 Help；测外链/站外资源；push 调试库 | 两种传输均出页；站外请求被 204 且日志；外链弹确认；调试库切换有日志；坏库不崩 |
| 3 | 长按若干控件；长按补全项；模拟内容包更新 | Tier1/2/3 链路完整；补全 tooltip；更新成功且不降级；坏 sha256 拒绝 |
| 4 | 装示例插件 → 触发 tooltip/页面 → 卸载 | tooltip/页面出现且卸载后消失；版本 <3 拒绝写库；幂等重装 |

### 6.4 日志验收点（按项目规则：功能验收以日志触发为准）

【设计建议】关键日志（`LoggerFactory`，与 ACS 现有日志一致）：

- 安装：`docdb: installed '<source>' version=<v> sha256=<...>` / `docdb: bundled version <v> is not newer than installed <v2>; skipping`。
- 内容源：`Swapped to the debug database '<path>'`、`Installed database '<path>' was rewritten in place; reopened it`、`Served '<path>' in-process, N of M bytes`（`servedSummary`）。
- 拦截：`Blocked an off-device request to <host>`。
- 版本拒绝：`documentation.db declares documentation version <v>; its tooltip tables need 3 or later`（CoGo 原文）。
- 模板失败：`Template '<name>' in '<db>' does not decode; the page using it fails`。
- 调试旗标：`Starting WebServer on localhost, port 6174, debugEnabled=..., ...`（CoGo `WebServer.kt:363-373`）。

### 6.5 验收口径（跨阶段）

1. **关闭/降级也要证明**：如离线拦截在 `setOffline(false)` 下只拦 autofill 主机；`nointercept` 下确认走 WebServer（而非静默仍走拦截器）。
2. **真实数据**：至少一条真机路径用 seed db + 真实 WebView/SQLite/brotli native；不能只靠 JVM mock。
3. **不破坏现有**：`openDocs` 外部回退仍可用；现有 LSP hover/completion 行为不回归（长按新增不覆盖点击）。

---

## 7. 风险、取舍与未决问题

### 7.1 风险

1. **内容版权/许可**（高）：CoGo 库内容（Help+Manual、Kotlin/Android 文档）与 `OfflineDocumentationTools` 的许可未核实 → 不照搬；自建内容。若未来导入第三方内容包，必须先做许可审查并在仓库记录。
2. **brotli4j Android 原生库**（高）：CoGo 的 `libs.versions.toml:63-65` 注释说明需为 Android 手编 `libbrotli.so`；ACS 仅 arm64-v8a/armeabi-v7a（`AndroidModuleConf.kt:43,158-192`），必须提供两套 `.so` 并验证 `Brotli4jLoader` 在冷启动/无资产安装路径下可用（CoGo 的 `DocumentationCompression.kt:238-260` 记录了 `UnsatisfiedLinkError` 坑）。
3. **Pebble on Android**（中）：CoGo vendored 4.1.1（BSD-3）并修补 Android 上 `LexerImpl` 的二次方/Matcher 分配问题（`subprojects/pebble/NOTICE`）；直接用 Maven 版可能性能差/不兼容；建议拷贝 vendored 模块并保留 NOTICE。许可为 BSD-3，与 GPL-3.0 兼容（保留版权/许可文本）。
4. **APK 体积 vs 离线首装**（中）：CoGo 库 ~225–298 MB 不可接受；自建核心库需控制体积（目标 < 10–15 MB 压缩后），大内容走按需下载；需实测首装/首次打开体验与包体增量。
5. **`/sdcard/Download` 调试覆盖与分区存储**（中）：targetSdk 28 下可用旧存储权限；Android 11+ 设备（如 PJA110）可能受限；提供 app 专属外部目录备选；release 禁用。
6. **端口 6174 冲突**（低-中）：固定端口可能被其他本地服务占用；`WebServer` 启动失败时拦截器仍工作（Help 页面仍可加载），但 `/pr/*` 与 `nointercept` 回退不可用；可考虑端口可配置 + URL 仍用 6174（或记录失败日志）。
7. **`ToolTipManager` 静态初始化**（低，已规避）：CoGo 在 object 初始化读 `Environment.DOC_DB`（`ToolTipManager.kt:58`）；ACS 必须改为懒解析，否则 `Environment.init` 顺序问题会崩。
8. **版本/降级与未知 major**（中）：必须严格「不降级、拒绝未知更高 major」并在测试覆盖；否则未来 schema 变化会静默误解码。
9. **插件体系依赖**（中）：Phase 4 依赖 01；01 未落地前不能交付插件贡献，Phase 0–3 需保证不依赖插件模块。
10. **内容生产工作量**（中）：自建内容需要持续维护；`TooltipTag` 覆盖与 UI 改动的同步需要机制（覆盖率测试 + CI）。
11. **测试基础设施差异**（低-中）：ACS 无 mockk/robolectric/truth；需决定是否引入或改 fake/纯逻辑拆分；否则 SQLite/WebView 测试只能走设备，反馈慢。
12. **多语言**（低）：`UNIQUE(path)` 不支持同路径多语言；若需要中文，用路径前缀（如 `zh/`）或未来改 schema（需工具+运行时同步）。
13. **CI/发布**：内容包需遵守三源同步（GitHub + Gitee，同名同内容，>100MB 分卷）；Gitee 配额 1GB；发布脚本与 sha256 常量更新需自动化，避免漏更导致 App 拒绝新包。

### 7.2 取舍

| 取舍 | 选择 | 理由 |
|---|---|---|
| 运行时 vs 数据 | 运行时对齐 CoGo v3；数据自建 | 复用成熟语义/测试；规避许可/体积/可达性 |
| 模块位置 | 新 `core/documentation` + `core/idetooltips` | 依赖隔离，不把 brotli/pebble 塞进 `core/common` |
| 随包 seed vs 纯下载 | 随包小型 seed + 可选大包下载 | 离线首装可用；不膨胀 APK |
| 安装时机 | 独立于 JDK/SDK 的幂等安装 | 修复 CoGo 更新不替换的坑 |
| 调试覆盖比较 | `(mtime,size)` + 版本/sha256，不止 mtime | 修复 `adb push` 保留 mtime 坑 |
| WebServer | 保留 `localhost:6174` 与 `/pr/` 调试端点（去 CoGo 硬编码） | 与拦截器 URL 空间一致；便于调试 |
| 插件 | Phase 4 依赖 01 | 不重复造插件框架 |
| 代码补全 | 长按补全项查 tooltip，无内容回退旧外部 URL | 复用现有 `EditorCompletionWindow` 交互；不破坏旧行为 |

### 7.3 未决问题

1. **`OfflineDocumentationTools` 的许可**：未核实；在决定是否复用其任何代码（如 `migrate_tooltip_schema.py`/字典训练思路）前必须确认。可先按文档自写等价脚本。
2. **共享 Brotli 字典的生成方法**：CoGo 的 `remint_dictionary.py` 实现细节不在本仓库；主机端如何训练/编码（brotli CLI 自定义字典 vs Python 绑定）需在 Phase 0 验证；若主机端难以稳定产出，可退化为「无字典 plain brotli」（`MAJOR=2` 语义下 `loadCompressionDictionary` 返回 null 即可）——但需同步版本/工具语义（建议仍设 `MAJOR=3`，无字典表时 `loadCompressionDictionary` 返回 null、`expectsCompressionDictionary` 为 true 会导致插件写入被拒（`PluginDocumentationManager.kt:224-232`）——所以**要么有字典，要么明确采用无字典的 v2 语义**；需在 Phase 0 定案）。
3. **`androidx.webkit` 是否引入**：引入可获得代理覆盖（挡住 preconnect/WebSocket 等）；不引入则只有 `shouldInterceptRequest` 拦截 + 关 Safe Browsing。ACS 当前无该依赖；需评估体积/兼容（minSdk 26 支持 `androidx.webkit`）。
4. **是否做 API 参考 tooltip（java/kotlin/xml 类别）**：内容生成成本高（Android/JDK 参考文档）；可先做少量 seed 验证链路，内容包作为可选。
5. **是否保留 Bookshelf**：schema 有表；是否在 UI 暴露取决于内容计划。
6. **多语言**：是否需要中文帮助；若需要，路径前缀方案还是 schema 变更。
7. **端口可配置性**：是否允许改端口（URL 契约 `localhost:6174` 写死在 tooltip 链接构造与字符串资源中）。
8. **内容包发布渠道**：新 tag（如 `docdb-v1`）还是并入 `components-v1`；`ReleaseAssets` 目前统一拼 `RELEASE_TAG`（`ReleaseAssets.java:103,127`），需要小改或新建下载入口。
9. **测试依赖**：是否引入 robolectric/mockk（影响 `gradle/libs.versions.toml` 与 07b 的测试约定）。
10. **`Environment.DOC_DB` 初始化顺序**：`Environment.init` 在 `BaseApplication.onCreate`（`BaseApplication.java:63`）；`IDEApplication.onCreate` 调 `super.onCreate()` 在其后（`IDEApplication.kt:177-182`），需确认所有访问点都在初始化之后（懒解析可兜底）。

---

## 8. 源码索引

### 8.1 CoGo（相对 `CodeOnTheGo/`）

**文档/契约**

- `docs/documentation-database.md:1-124`（schema、安装/更新策略、调试覆盖与 mtime 坑、5 个消费点、编辑约定、粗糙边缘）
- `docs/adr/0001-prefer-room-for-persistence.md:19-39`（raw SQLite 例外）
- `docs/docdb/ADFA-5088-preference-tooltips.sql`（一次性 SQL 约定）
- `docs/docdb/ADFA-7083/README.md`、`build.py`、`apply.py`（页面内容生产示例）
- `ARCHITECTURE.md:135-145`（dev-assets / OfflineDocumentationTools / documentation.db provenance）

**`common` 运行时**

- `common/src/main/java/org/appdevforall/codeonthego/documentation/DocumentationContentSource.kt:90-908`（核心；常量 `:874-907`）
- `common/src/main/java/org/appdevforall/codeonthego/documentation/DocumentationRequestInterceptor.kt:43-240`
- `common/src/main/java/org/appdevforall/codeonthego/documentation/DatabaseTemplateLoader.kt:52-157`
- `common/src/main/java/org/appdevforall/codeonthego/documentation/RangeResponse.kt:28-150`
- `common/src/main/java/org/appdevforall/codeonthego/documentation/OffDeviceRequests.kt:53-226`
- `common/src/main/java/org/appdevforall/codeonthego/utils/DatabaseVersionResolver.kt:6-187`
- `common/src/main/java/org/appdevforall/codeonthego/utils/DocumentationCompression.kt:21-269`
- `common/src/main/java/org/appdevforall/codeonthego/utils/ContentTypeHeaders.kt:20-...`（`typeAndCharset:66`、`headerValue:225`）
- `common/src/main/java/org/appdevforall/codeonthego/utils/Environment.java:47,96,188`
- `common/src/main/java/org/appdevforall/codeonthego/activities/editor/HelpActivity.kt:46-351`
- `common/build.gradle.kts:52,55-61,69,74-75`（webkit/brotli4j/pebble/gson）

**`app` 传输/安装/入口**

- `app/src/main/java/org/appdevforall/codeonthego/localWebServer/WebServer.kt:29-1414`（`ServerConfig:29-52`、`start:360-418`、`serveRequest:550-601`、`bookshelf:860-1040`）
- `app/src/main/java/org/appdevforall/codeonthego/assets/AssetsInstaller.kt:12-32`
- `app/src/main/java/org/appdevforall/codeonthego/assets/AssetsInstallationHelper.kt:50-408`（`expectedEntries:129-139`）
- `app/src/main/java/org/appdevforall/codeonthego/assets/BundledAssetsInstaller.kt:36-198`（`DOCUMENTATION_DB:143-149,181`）
- `app/src/main/java/org/appdevforall/codeonthego/assets/SplitAssetsInstaller.kt:32-222`（`:144-159,205`）
- `app/src/main/java/org/appdevforall/codeonthego/viewmodel/InstallationViewModel.kt:60-137`
- `app/src/main/java/org/appdevforall/codeonthego/activities/MainActivity.kt:692-714`
- `app/src/main/java/org/appdevforall/codeonthego/activities/editor/FAQActivity.kt:34,83-89`
- `app/src/main/java/org/appdevforall/codeonthego/fragments/IDETooltipWebViewFragment.kt:48-50,88-110`
- `app/src/main/java/org/appdevforall/codeonthego/actions/file/ShowTooltipAction.kt:60-121`
- `app/build.gradle.kts:745-790,1004-1075,1636-1737`

**`idetooltips`**

- `idetooltips/src/main/java/org/appdevforall/codeonthego/idetooltips/ToolTipManager.kt:52-606`
- `idetooltips/src/main/java/org/appdevforall/codeonthego/idetooltips/TooltipQuery.kt:14-101`
- `idetooltips/src/main/java/org/appdevforall/codeonthego/idetooltips/IDETooltipItem.kt:20-29`
- `idetooltips/src/main/java/org/appdevforall/codeonthego/idetooltips/TooltipCategory.kt:3-8`
- `idetooltips/src/main/java/org/appdevforall/codeonthego/idetooltips/TooltipTag.kt`
- `idetooltips/src/main/java/org/appdevforall/codeonthego/utils/ViewUtils.kt:25-140`
- `idetooltips/build.gradle.kts`（Kotlin 2.0 api/language）
- `idetooltips/src/main/res/layout/ide_tooltip_window.xml`

**编辑器/补全**

- `editor/src/main/java/org/appdevforall/codeonthego/editor/ui/EditorCompletionWindow.kt:58-105`
- `lsp/api/src/main/java/org/appdevforall/codeonthego/lsp/util/DocumentationReferenceProvider.kt:31-83`

**插件**

- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/extensions/DocumentationExtension.kt:10-96`
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/services/IdeTooltipService.kt`
- `plugin-manager/src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/documentation/PluginDocumentationManager.kt:27-690`
- `plugin-manager/src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/documentation/PluginTooltipTables.kt:36-189`
- `plugin-manager/src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/documentation/Tier3AssetWalker.kt:31-...`
- `plugin-manager/src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/documentation/ExtensionToContentTypeResolver.kt:17-60`
- `plugin-manager/src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/PluginTooltipNaming.kt`
- `plugin-manager/src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/core/PluginManager.kt:844-875`

**资源/CI/依赖**

- `resources/src/main/res/values/strings.xml:1137,1526,1535`
- `.github/workflows/compress_docdb.yml:104-135,167-214,223-278`
- `.github/workflows/generate_assets.yml:54-112`
- `.github/workflows/release.yml:173,192-360`
- `subprojects/pebble/NOTICE`（BSD-3 + Android LexerImpl 修补）
- `gradle/libs.versions.toml:63-65,196-202`

**测试**

- `common/src/test/java/org/appdevforall/codeonthego/documentation/*Test.kt`
- `common/src/androidTest/java/org/appdevforall/codeonthego/utils/DatabaseVersionResolverTest.kt`
- `app/src/test/java/org/appdevforall/codeonthego/localWebServer/{WebServerTest,BrotliContentSourceTest,BrotliDictionaryDecodeTest}.kt`
- `idetooltips/src/test/java/org/appdevforall/codeonthego/idetooltips/{TooltipQueryTest,GradleTaskTooltipTagTest}.kt`
- `plugin-manager/src/test/kotlin/.../documentation/PluginTooltipTablesTest.kt`
- `plugin-api/src/test/kotlin/.../extensions/{PluginTooltipButtonBinaryCompatTest,PreTooltipTagConstructorsTest}.kt`
- `app/src/test/java/org/appdevforall/codeonthego/preferences/IDEPreferencesTooltipTagsTest.kt`

### 8.2 ACS（相对 `android-acs/`）

**现状（无文档库/无本地文档服务器/无 tooltip 体系）**

- `core/common/src/main/java/com/tom/rv2ide/utils/Environment.java:73`（`init`，无 `DOC_DB`）
- `core/common/src/main/java/com/tom/rv2ide/app/BaseApplication.java:44,60-63,202-204,210-240`
- `core/app/src/main/java/com/tom/rv2ide/activities/MainActivity.kt:118-120`
- `core/app/src/main/java/com/tom/rv2ide/fragments/MainFragment.kt:139`
- `editor/impl/src/main/java/com/tom/rv2ide/editor/ui/EditorCompletionWindow.kt:38,58-80`
- `editor/impl/src/main/java/com/tom/rv2ide/editor/ui/HoverTooltipManager.kt:18,78`
- `editor/impl/src/main/java/com/tom/rv2ide/editor/ui/CompletionTooltipManager.kt:20,37,81`
- `core/lsp-api/src/main/java/com/tom/rv2ide/lsp/util/DocumentationReferenceProvider.kt:31-83`
- `core/lsp-models/src/main/java/com/tom/rv2ide/lsp/models/CompletionData.kt:21-85`
- `core/app/src/main/java/com/tom/rv2ide/artificial/agent/redteam/RedteamStoreImpl.java:52`（SQLite 先例）
- `core/app/src/main/java/com/tom/rv2ide/ubuntu/LocalPortForwarder.kt:29`、`LocalPreview.kt`、`LocalWebPreviewActivity.kt:29`（本地端口/WebView 先例）
- `core/app/src/main/java/com/tom/rv2ide/fragments/GithubLoginWebDialogFragment.kt:61`、`core/app/src/main/java/com/tom/rv2ide/artificial/agent/tool/BrowserTool.java:42`（WebView 先例）

**可复用基础设施**

- `core/common/src/main/java/com/tom/rv2ide/utils/MirrorSources.kt:191,212,225,257,277`
- `core/app/src/main/java/com/tom/rv2ide/utils/ReleaseAssets.java:103,136-178,204,212,455`
- `core/common/src/main/java/com/tom/rv2ide/managers/ToolsManager.java:52,198`
- `composite-builds/build-logic/plugins/src/main/java/com/tom/rv2ide/plugins/AndroidIDEAssetsPlugin.kt:102,143`
- `composite-builds/build-logic/plugins/src/main/java/com/tom/rv2ide/plugins/conf/AndroidModuleConf.kt:43,158-192`
- `composite-builds/build-logic/common/src/main/java/com/tom/rv2ide/build/config/BuildConfig.kt:49,52,67,70`
- `core/app/build.gradle.kts:350-420,643-644`
- `gradle/libs.versions.toml:23,175,181,218`（gson/org.json；无 brotli/pebble/webkit）
- `termux/application/src/main/assets/data/common/{arm,arm64}/idesetup`
- `termux/application/src/main/java/com/tom/rv2ide/terminal/IdesetupSession.kt:58-118`
- `core/app/src/main/java/com/tom/rv2ide/activities/OnboardingActivity.kt:138,165-171,181-188`
- `core/app/src/main/java/com/tom/rv2ide/fragments/onboarding/IdeSetupConfigurationFragment.kt:79,162,184`
- `tools/idesetup/README.md`、`tools/gen-acs-manifests.py`、`tools/publish-optional-components.ps1`
- `core/common/src/test/java/com/tom/rv2ide/utils/MirrorSourcesTest.kt`、`core/app/src/test/java/com/tom/rv2ide/utils/ReleaseAssetsTest.java`（测试风格）
- `settings.gradle.kts:100-200`（新模块登记位置）

**本次新增/修改（设计目标，尚未实现）**

- 新增：`core/documentation/`、`core/idetooltips/`、`tools/docdb/`、`subprojects/pebble/`（可选）、`.github/workflows/docdb.yml`
- 修改：`core/common/.../Environment.java`（`DOC_DB`）、`BaseApplication.java`（本地帮助优先/确认外链）、`MainActivity.kt`/`MainFragment.kt`（入口不变，行为改）、`EditorCompletionWindow.kt`（长按）、`DocumentationReferenceProvider.kt`（`getTag`）、`core/app/build.gradle.kts`（资产/依赖）、`gradle/libs.versions.toml`（brotli4j/pebble/webkit/测试）
