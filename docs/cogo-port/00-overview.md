# CoGo → ACS 完整体系移植 · 总览

> 来源：`appdevforall/CodeOnTheGo`（branch `stage`，本地浅克隆 `d:\android\projecet_iade\CodeOnTheGo`）
> 目标：`android-acs`（namespace `com.tom.rv2ide`，applicationId `dev.acs.ide`）
> 许可证：双方均为 GPL-3.0，移植代码保留版权头与出处。
> 本文是 9 份专题设计（编号 1–7、9）的索引与跨专题路线；细节以各专题文档为准。

---

## 1. 文档索引

| # | 专题 | 文档 |
|---|---|---|
| 1 | 插件体系（`.cgp`） | [01-plugin-system.md](01-plugin-system.md) |
| 2 | Quick Build（免 Gradle 热重载） | [02-quick-build.md](02-quick-build.md) |
| 3 | 命令与键位系统 | [03-commands-keybindings.md](03-commands-keybindings.md) |
| 4 | 离线文档数据库与应用内帮助 | [04-documentation-db.md](04-documentation-db.md) |
| 5 | Deep Link | [05-deeplinks.md](05-deeplinks.md) |
| 6 | 模板体系（`.cgt` 热更新） | [06-templates.md](06-templates.md) |
| 7a | 构建与性能工程 | [07a-build-performance.md](07a-build-performance.md) |
| 7b | 工程化实践 | [07b-engineering-practices.md](07b-engineering-practices.md) |
| 9 | AI 插件化接口 | [09-ai-plugin-interfaces.md](09-ai-plugin-interfaces.md) |

（原对比清单中的 #8「架构模式（UDF/Koin/Compose）」本次未立项，仅在 07b 中作为工程约定提及。）

---

## 2. 一句话总览

CoGo 与 ACS 同源（AndroidIDE），CoGo 在**可扩展性（插件/模板/文档/命令）**、**构建体验（Quick Build）**、**工程化（ADR/测试/实验开关）**上更成体系；ACS 在 **AI Agent 深度、Ubuntu proot/Termux、MCU、Flutter/RN、双渠道发布**上更强。

本次移植的目标不是逐项抄功能，而是把 CoGo 的**体系骨架**完整落到 ACS：契约、模块边界、接入点、分阶段闭环、验收标准。每份专题文档都包含「完成态」与「禁止半成品」清单——**要么整条链路可用，要么不做**。

---

## 3. 跨专题依赖图

```
                     ┌──────────────────────────────┐
                     │ 01 插件体系 (core/plugin-api │
                     │    + plugin-manager + .cgp)  │
                     └──────────────┬───────────────┘
                                    │ SharedServices / PluginContext / 权限 / 生命周期
        ┌───────────────┬───────────┼───────────────┬───────────────┐
        ▼               ▼           ▼               ▼               ▼
   09 AI 插件化     06 模板体系   03 命令键位     04 离线文档      05 Deep Link
   (强依赖 01)      (IdeTemplate  (插件命令接入   (插件文档贡献    (独立；可与
                      Service)      01；主体独立)   01；主体独立)   03 的 CreateLink 对接)

   07a 构建与性能   07b 工程化实践   02 Quick Build
   (独立，改动      (独立，测试/     (依赖运行/构建
    build-logic)    实验开关/文档)    链路与 07a 工具链)
```

**无前置、可立即开工**：01（最小闭环）、03、05、07a、07b
**依赖 01**：09、06、04（插件侧部分）
**后置**：02（复杂度最高，建议在 01/07a 稳定后单独立项）

---

## 4. 公共基础设施（跨专题复用）

| 基础设施 | 归属 | 被谁复用 |
|---|---|---|
| `core/plugin-api` 契约模块 | 01（AI 契约放 09） | 09 / 06 / 03 / 04 |
| `plugin-manager`（加载、权限、生命周期、设置、`PluginContext`、`SharedServices`） | 01 | 09 / 06 / 03 / 04 |
| `core/actions` 命令层（`Command`/`CommandRegistry`/`KeyShortcutDispatcher`） | 03 | 01 的 `IdeCommandService` |
| `build-logic` 约定（ABI flavors、kapt 资源、产物重定向、native 压缩） | 07a | 所有模块 |
| 测试 harness（`testing/*` 或现有模块测试约定） | 07b | 所有专题验收 |
| 实验开关（`Experiment` 枚举 + 文件旗标 + CI 报告） | 07b | 02 / 09 等灰度功能 |
| 文档/ADR 体系（`ARCHITECTURE.md`、`docs/adr/`） | 07b | 所有专题 |

> 建议：01 的 `core/plugin-api` 先落地「契约 + 加载 + 权限 + 生命周期 + 一个示例插件」最小闭环，再按 09 → 06 → 03 → 04 的顺序接入各自扩展点；03/05/07a/07b 可并行。

---

## 5. 推荐实施波次

### Wave A — 基础与独立项（可并行）
| 专题 | 理由 |
|---|---|
| 07a 构建与性能 | 改动只涉及 build 配置，收益立即可量化（构建产物重定向、native 库压缩、kapt 资源、ABI） |
| 07b 工程化 | 测试/实验开关/StrictMode/文档模板，先铺好支撑后续验收 |
| 03 命令与键位 | 基于现有 `core/actions` 增量做，低成本 |
| 05 Deep Link | 独立、实现量小 |
| 01 插件体系（阶段 0–1） | 所有插件化专题的前置，先做最小闭环 |

### Wave B — 插件化扩展点（依赖 01）
| 专题 | 依赖 |
|---|---|
| 09 AI 插件化接口 | 强依赖 01；弱依赖 03/04/06 |
| 06 模板体系 | 依赖 01 的 `IdeTemplateService`；模板格式与下载可先独立 |
| 04 离线文档数据库 | 主体独立；插件文档贡献依赖 01 |

### Wave C — 体验型大工程
| 专题 | 说明 |
|---|---|
| 02 Quick Build | 依赖构建/运行链路与 07a 工具链；复杂度最高，建议单独立项、实验开关灰度 |

---

## 6. 全局风险登记（跨专题）

1. **插件信任边界**：AI/工具/模板插件能访问文件、网络、命令——依赖 01 的权限模型与用户授权；第三方工具默认 `requiresApproval = true`（09）。
2. **Classloader 隔离**：插件独立 `DexClassLoader`，跨边界只用 JDK 值类型；ACS 的 `org.json` 类型必须在适配层转换（09）。
3. **契约演化**：CoGo 自己也未冻结插件 API；ACS 需建立 API 快照 + 兼容测试 + 变更日志（01/09）。
4. **双轨并存**：内置能力与插件能力（Provider、模板、工具）同屏展示，需明确来源与错误语义，避免体验分裂。
5. **构建兼容**：ACS 的 AGP 9.2.0 + `builtInKotlin=false` + `newDsl=false`、`external/logwire` 钉 `compileSdk 36`/`languageVersion 2.1` 等约束在改 build-logic 时必须保留（07a）。
6. **许可与归属**：GPL-3.0 可移植；保留文件头与出处注释，addons 仓库代码同许可证；CoGo vendored 的 Pebble 为 BSD-3-Clause，需保留 LICENSE/NOTICE。
7. **不做半成品**：每个专题的「完成态」是验收口径；未列入当前阶段的组件明确不做，禁止残留半截实现。
8. **ACS 现状假设**：默认 JDK 17（Quick Build daemon 需 ≥21）、测试机黑鲨为 API 29（Quick Build 资源热换只走 legacy）、无随包 Gradle 发行版（Quick Build Kotlin 工具链来源待定）、无 CI 测试兜底（07b 先补）、无插件 SDK 包名决策（01 待拍板）。
9. **安全**：CoGo `.cgt` 的 `extensions.jar` 会加载任意 Pebble 扩展（RCE）；ACS 设计默认禁用，模板需加签名/哈希校验（06）。

---

## 7. 「完整体系移植」的完成态定义

一个专题算「完整移植」需同时满足：

1. **契约完整**：对外接口/数据模型/格式/权限有明确签名与语义（源码级），关键论断有 `file:line` 依据。
2. **接入闭环**：与 ACS 现有模块的接入点明确到文件/类/方法，有端到端流程（从用户操作到结果）。
3. **可运行验收**：至少一条真机/单测验收路径（按 ACS 惯例：日志触发为准，UI 用 `android-ui-test`）。
4. **阶段可交付**：每阶段自身是闭环（可独立上线/灰度），不是「先搭架子后补洞」。
5. **文档与治理**：插件/用户文档、兼容政策、变更记录、示例齐全。

---

## 8. 各专题摘要（已按代理调研结果回填）

> 每份专题文档均含：0 摘要 / 1 边界 / 2 CoGo 架构 / 3 ACS 对照 / 4 移植设计 / 5 分阶段（含完成态与禁止半成品清单）/ 6 测试验收 / 7 风险 / 8 源码索引。

### 01 插件体系（1237 行）
- **完整闭环五层**：`plugin-api` 契约（12 个扩展接口 + ~20 个 `Ide*Service` + 跨插件 `SharedServices`）→ `plugin-manager` 运行时（`DexClassLoader` 加载、权限/路径/工作目录、崩溃 3 次自动禁用、`PluginBuildFiles`、Manager 仓库）→ `.cgp`/`plugin-builder` 工具链（`assemblePlugin`、`plugin-api` Maven 坐标 + `plugin-maven-repo.zip` + `plugin-api-latest`）→ App 集成（Manager 页、编辑器/侧栏/设置/模板/语言/装饰/崩溃）→ 治理（`plugin-api.api` 2584 行 ABI 快照、`apiCheck`、兼容政策、ADR 0018/0019）。
- **首期纵向切片**：`UIExtension`/`EditorTabExtension`/`FileOpenExtension`/`SettingsExtension` + 最小 `Ide*Service` + 安装/启停/卸载/崩溃隔离 + Manager 页 + 示例插件 + builder；禁止在 `plugin-api` 里先声明没有宿主消费方的接口。
- **关键决策点**：建议保留 CoGo 插件 SDK 包名 `org.appdevforall.codeonthego.plugins.*` 作为独立 ABI 命名空间（与 ACS 内部 `com.tom.rv2ide` 隔离），以便直接复用 CoGo 示例插件与 `.cgp` 生态。
- **主要风险**：Android 10 资源加载、AGP 9 设备端插件构建、R8 keep 规则、Termux 终端桥、外部 LSP 适配器；另发现 CoGo 的 `min_ide_version`/`plugin.dependencies` 并未强制实现（源码漂移）。

### 02 Quick Build（975 行）
- **六部分闭环**：`quickbuild/protocol`（行 JSON 线协议）、`quickbuild/core`（watch/classify/session/reload/deploy）、`quickbuild/daemon`（独立 JVM：Kotlin BTA + javac + d8 + aapt2）、`quickbuild/runtime`（纯 Java AAR：AIDL + 换类/换资源）、`gradle-plugin`（proxy 组件、gen-0 dex、`setup.json`）、`:app` 集成（闪电按钮、会话、安装、实验门控、指标）。
- **可复用底座**：`BuildService.executeTasks(tasks, arguments)`、init script 注入、`Aapt2Selector`、JDK/SDK 管理、`ApkInstaller`/`InstallationResultReceiver`/EventBus。
- **关键风险**：ACS 默认 JDK 17 vs daemon 需 Java 21；ACS 无随包 Gradle 发行版 → Kotlin 工具链来源待定（需走三源同步下载或随包）；黑鲨 API 29 资源热换只能走 legacy 路径；安装确认链路需改为可 await 的会话通道；无 Koin 需重写装配。

### 03 命令与键位（1290 行）
- **两层体系**：`Command`/`CommandContext`/`CommandRegistry`/`ActionItemCommand`（`core/actions` 增量）+ `KeymapStore` 分层 / `keybindings.json` / `KeyShortcutDispatcher` / `DefaultKeymap` / Esc `DismissCommand`（`core/app`）。
- **ACS 现状**：只有 `ActionItem` 体系；无命令层、无键位、无 Activity 级 `dispatchKeyEvent`；可复用 6 个同 ID action，缺 `replace.inProject`、主屏 action、文件树搜索、终端侧栏；底部面板 6 tab。
- **首期（Phase 1）**：命令 + 键位 + 文件 + 重载 + Esc 完整可用；键位文件位置 `~/.androidide/keybindings.json`（`<filesDir>/home/.androidide/keybindings.json`）。
- **主要风险**：sora-editor 抢占 Ctrl 组合键、Compose 输入焦点判断、物理键盘稀缺、插件层依赖 01。

### 04 离线文档数据库（1301 行）
- **完整链路**：预构建 `documentation.db`（v3：`Content` + `Tooltips`/`TooltipTexts`/`TooltipButtons` 等 + 字典 Brotli + 1MB 分片 + Pebble 模板）→ `DocumentationContentSource` 唯一读取管线 → `DocumentationRequestInterceptor`（WebView 内应答）+ `WebServer(localhost:6174)` 回退 → `ToolTipManager` 查询 → 资产安装/调试覆盖 → 插件 `PluginDocumentationManager` 写库。
- **ACS 设计**：新增 `core/documentation`、`core/idetooltips`，`WebServer`/`HelpActivity` 放 `core/app`；**内容自建**（`tools/docdb/` 产出同 schema v3 的小型核心库，不照搬 CoGo 数百 MB 数据）；修复 CoGo 已知坑（更新不替换、mtime 比较、静态初始化读 `Environment.DOC_DB`）。
- **主要风险**：内容版权/许可、brotli4j Android 原生库、Pebble 移植、APK 体积、`/sdcard/Download` 权限、插件贡献依赖 01。

### 05 Deep Link（1000 行）
- **完整链路**：`CreateLinkAction` 生成链接 → App Links `intent-filter` → `DeepLinkActivity` 无 UI 跳板 → `DeepLinkRequest.parse`（项目 + 文件/行/列，`<*>` 通配）→ 路由到 `MainActivity` 或存活编辑器 → `ConsumedRequests` 抗进程死亡重投递、`PendingDeepLinkOpen` 延迟交接、`ContainedPathResolver` 三层路径校验、`DeepLinkMetric`。
- **ACS 适配**：沿用 CoGo 链接形状并加 `acs://open/...` 回退；路由适配 ACS **多标签会话**（已开项目=切换标签，未开=新建会话，不照搬「关闭当前项目再打开」）；新增 `PathTraversal.kt` 与共享 `ProjectValidations.kt`。
- **首期闭环**：生成链接 + 打开 + 路由 + 路径安全 + 行列跳转 + 通配 + 测试/真机验收。
- **主要风险**：`assetlinks.json` 域名未定、`singleTop` 可能新建编辑器实例、会话 LRU 淘汰无提示、`initializeProject` 提前 return 漏 drain。

### 06 模板体系（1052 行）
- **两层**：`templates-api/impl` 通用内核（`TemplateProviderImpl` 扫描 `TEMPLATES_DIR`、`ZipTemplateReader`、`ZipRecipeExecutor`、`ConstraintVerifier`、`TemplateWidgetViewProviderImpl`）+ App 侧 Manager/仓库/Compose `ManagerScreen`/向导 + 插件 `IdeTemplateService` + `CgtTemplateBuilder`。
- **`.cgt` 格式**：zip；根 `templates.json`；`<path>/template/template.json` + `thumb.png`；`.peb` 用 Pebble（自定义分隔符、strictVariables）；路径/标识符替换；`PACKAGE_NAME`/`CLASS_NAME`。
- **CoGo 缺口（设计需补齐）**：无格式版本号、无最低 IDE 版本校验、无签名/哈希、**无远程目录拉取**（addons 只是外链）；`extensions.jar` 经 `DexClassLoader` 加载任意 Pebble `Extension`，存在 **RCE 风险**（ACS 设计默认禁用）。
- **ACS 设计**：保留 17 个编译态内置模板（Flutter/RN/CMP/MCU/UbuntuService/QuickDevelop 等），升级 `utilities/templates-api/impl` 加 `.cgt` 解析执行；新增 `CgtTemplateAdapter`/`TemplateCatalog` 并入 ATC 向导与 AI 模板工具；新增 Templates Manager、远程目录 + sha256/签名 + 离线/CN 镜像（ACS 增量）。
- **首期（阶段 1）**：导入 `.cgt` → 安装到 `TEMPLATES_DIR` → 向导可见 → 创建可打开工程。
- **关键风险/冲突**：`ZipRecipeExecutor` 假定项目目录不存在，与 ACS `TemplateProjectCreator` 预创建空目录冲突；需 vendored Pebble 4.1.1；内置模板迁移只做共存与可选导出。

### 07a 构建与性能工程（1161 行）
- **六块**：① 产物重定向（CoGo ADFA-4930，ACS **完全缺失**，**优先移植**；需自建自包含 init script——ACS 现有 `AndroidIDEInitScriptPlugin` 实际未注入）；② 原生库压缩——ACS `AndroidModuleConf.kt:156` 已设 `useLegacyPackaging=true`，现有 APK 的 `.so` 已 deflate（实测 5.9MB→2.69MB），只需补守护/recompress 可选；③ AGP 9 kapt 资源——ACS 用 `kotlin-kapt`，APK 已有 33 个 `META-INF/services`，**不受影响**，仅留迁移预案；④ ABI——ACS 已有 `splits.abi`，**不迁 v7/v8 flavors**；⑤ 工具链选择性对齐（KSP 2.3.14、插件 AGP `compileOnly`、`tooling.parallel`；AGP 9.3.1 升级高风险单独验证）；⑥ 高性价比：`kapt.include.compile.classpath=false`、BuildInfo 去常量 + 可复现 jar、`:core:app` 自生成 BuildConfig。
- **推荐顺序**：P0 基线测量与回归守护 → P1 产物重定向 → P2 原生库/recompress → P3 kapt 回归守护 → P4 ABI 决策留档 → P5 工具链对齐 → P6 其他构建性能点。
- **主要风险**：旧 model 迁移引导与多会话读取、slim 的 `--project-cache-dir` 冲突、Groovy/Kotlin key 算法一致性、BuildInfo 去常量影响。

### 07b 工程化实践（1324 行）
- **六组**：① StrictMode 白名单引擎（9 源文件 + 5 测试，`FrameMatcher`/`StackMatcher`，只豁免第三方，未命中可 reprieve→log→crash）——ACS 目前仅 debug `penaltyLog`，**直接移植**；② Experiment 开关（`Experiment` 枚举 + `Download/CodeOnTheGo.exp` 哨兵 + 标题点 + 夜间 `stale-experiments.yml`）——移植并适配（Jira→GitHub Issue）；③ 测试体系（`testing:{unit,android,lsp,tooling,common}` + JUnit5/Truth/MockK/Robolectric/Espresso/UiAutomator）——**ACS 最大缺口是 CI 无测试任务**，先建 harness + CI；④ flox——**不支持 Windows，不引入**，只吸收环境即代码做法；⑤ 文档/ADR 体系（`ARCHITECTURE.md`、19 篇 ADR、features/process）——建模板 + 种子 ADR；⑥ Spotless/钩子/CI——**选择性引入**（ktlint 2 空格，不强制 tabs；不抄 Jira/Sonar/Firebase/CODEOWNERS）。
- **推荐顺序**：测试基座 → 实验开关 → StrictMode → 文档/ADR → 格式与钩子 → 扩展测试设施。
- **主要风险**：ACS 无 CI 测试兜底；StrictMode 真机噪声需先 log 后 crash；Spotless 照搬 tabs/LF 会重排 ACS 的 2 空格 Kotlin 与 CRLF Java；AGP 9.2 下 JUnit Platform + Robolectric 兼容性待实跑。

### 09 AI 插件化接口（719 行）
- **契约层**：`LlmInferenceService` + `LlmBackend` + 10 个可选能力接口（`instanceof` 声明能力）、`ToolSourceRegistry`（分组/状态/默认审批）、`ai.prompt` 引擎（严格模板 + YAML include + 未知键拒绝 + 缓存）、`KeystoreSecretStore`（AES/GCM + alias 隔离 + 四态 + 明文迁移）、`ServerUrl`/`NetworkLocality`、`LlmBackendRegistration`。
- **ACS 设计**：不推翻 `AgentSession`/`ToolRegistry`；`core/plugin-api` 放契约，宿主提供 `HostLlmInferenceService`/`HostToolSourceRegistry`；`core/ai-protocol` 加 `PluginBackendProtocol`；`core/ai-tool` 加 `PluginToolSourceAdapter` + 命名空间 + 审批策略；`core/app` 合并 `ProviderPresets` 与插件后端（`ProviderConfig.source`）、API key 加密迁移、URL 校验。
- **4 阶段闭环**：后端闭环 → 工具来源闭环 → 安全与设置闭环 → 生态/兼容治理闭环。
- **主要风险**：classloader 隔离（只用 JDK 值类型）、reasoning 增量缺口（加法式 `ReasoningCapableBackend`）、双轨 UX、密钥迁移失效态、插件信任边界、无 Koin 装配。

---

## 9. 代理调研对初版判断的修正

1. **07a**：初版称「native 库压缩未设」——实际 ACS `AndroidModuleConf.kt:156` 已设 `useLegacyPackaging=true` 且 `.so` 已 deflate，只需补守护；初版称「AGP 9 kapt 资源可能有问题」——ACS 用 `kotlin-kapt` 不受影响；初版建议的 v7/v8 flavors **不迁**，保留 `splits.abi`。
2. **07b**：flox 不支持 Windows，**不引入**；Spotless 需适配 ACS 现有格式（2 空格 Kotlin / CRLF Java），不能照搬 tabs。
3. **01**：插件 SDK 包名需要拍板（建议保留 CoGo 的 `org.appdevforall.codeonthego.plugins.*` 作为独立 ABI 命名空间，便于复用 addons 生态）；CoGo 的 `min_ide_version`/`plugin.dependencies` 实际未强制，ACS 可补齐。
4. **06**：CoGo 模板**没有**远程拉取/签名/格式版本，`extensions.jar` 有 RCE 风险——ACS 设计需要补齐这些能力而不是照搬。
5. **04**：CoGo 的文档数据在 Google Drive 且许可复杂，ACS 应**自建工具链 + 同 schema 内容**，不照搬数据。
6. **05**：ACS 是多标签会话模型，Deep Link 路由需**有意偏离** CoGo 的「关闭当前项目」语义（改为切标签/新建会话）。
7. **02**：ACS 默认 JDK 17、无随包 Gradle 发行版、测试机 API 29 只支持 legacy 资源热换——Quick Build 的 daemon JDK 与 Kotlin 工具链来源是首要待决问题。

