# 05 — CoGo Deep Link 体系移植设计（ACS）

> 主题：CoGo 的 Deep Link（App Links / 深链打开项目与文件）
> 编写日期：2026-12-17
> 参考仓库：`D:/android/projecet_iade/CodeOnTheGo/`（branch `stage`，HEAD `1f38bfd`）
> 目标仓库：`D:/android/projecet_iade/android-acs/`（branch `dev`）
> 约定：下文 `file:line` 均相对各自仓库根；带 `[事实]` 的为源码直读结论，带 `[建议]` 的为设计建议，带 `[未决]` 的为待确认事项。

---

## 0. 摘要

CoGo 的 Deep Link 是一套**完整闭环**：编辑器文件标签菜单生成链接（`CreateLinkAction`）→ 链接经 `AndroidManifest.xml` 的 App Links `intent-filter` 进入唯一导出蹦床 `DeepLinkActivity` → `DeepLinkRequest.parse` 严格校验并解析为 `DeepLinkRequest`（项目名 + 可选文件/行/列，支持 `<*>` 通配当前项目）→ 根据“是否有存活编辑器”路由到 `MainActivity`（冷启动/无编辑器）或 `EditorActivityKt`（`onNewIntent`）→ 解析项目目录、切换/确认关闭项目、解析文件并跳转到 1-based 行/列；全程用 `ConsumedRequests` 持久化已消费请求以抵抗进程死亡重投递，用 `PendingDeepLinkOpen` 在旧编辑器真正 `onDestroy` 后延迟交接跨项目切换，用 `ContainedPathResolver` 做三层路径包含校验，并配有 `DeepLinkMetric` 埋点与较完整的单测/Robolectric 测试（`app/src/test/...`）。

ACS 当前**完全没有 Deep Link 代码**（全仓检索 `DeepLink|deeplink` 无结果）。ACS 的对应基础是：`MainActivity.openProject`（多项目会话表 `ProjectSessionRegistry`，上限 3，LRU 淘汰）、`EditorActivityKt`（`launchMode="singleTop"`）、`BaseEditorActivity.onNewIntent` → `switchProjectTab`、`ProjectHandlerActivity.postProjectInit` / `confirmProjectClose`、`EditorHandlerActivity.openFileAndSelect`、`FileTabAction`/`EditorActivityActions` 动作体系、`EditorSessionRegistry`（弱引用编辑器实例）、`GeneralPreferences.recordOpenedProject` / `WizardPreferences.addRecentProject`、`SplashActivity`→`OnboardingActivity` 的初始化门禁。ACS **没有 Koin**（用 `getInstance()`/`Lookup`/Kotlin `object`），**没有** `ContainedPathResolver`，**没有** Firebase 埋点，`core/app` 单测目前也未声明 Robolectric。

移植设计结论：

- 在 `core/app` 新增 `com.tom.rv2ide.deeplink` 包（`DeepLinkRequest` / `PendingFileRequest` / `DeepLinkOpenRequest` / `ConsumedRequests` / `PendingDeepLinkOpen` / `DeepLinkProjectResolution` / `DeepLinkMetrics`）与 `activities/DeepLinkActivity`、`actions/file/CreateLinkAction`；
- 在 `core/common` 新增 `PathTraversal.kt`（`ContainedPathResolver` + `resolveWithinDirectory`）与共享的 `ProjectValidations.kt`（含从 `MainFragment.isValidAndroidProject` 提取的 ACS 项目有效性判定）；
- 链接契约沿用 CoGo 形状：`https://android-acs.dev/device/open/project/{project}[/file/{path}[/line/{n}[/column/{n}]]]`（`www.` 同义），并增加自定义 scheme 回退 `acs://open/project/...`；`CreateLinkAction` 只生成 HTTPS 规范链接；
- 路由适配 ACS 的**多标签会话**语义：链接到已打开项目=切换标签（`switchProjectTab`），未打开=新建会话（受 3 会话上限/LRU 约束），**不**照搬 CoGo 的“关闭当前项目再打开”；仅当编辑器处于 finishing / 空路径 / 绑定已销毁等无法原地切换的状态时，用 `PendingDeepLinkOpen` 延迟交接；
- 首期（Phase 1）必须闭环可用：生成链接 + 打开链接 + 路由 + 路径安全 + 行/列跳转 + 通配符 + 测试与真机验收；Phase 2 补进程死亡/交接/并发守卫/埋点/assetlinks 验证；Phase 3 为体验与扩展。

---

## 1. 系统边界与目标

### 1.1 完整体系包含的组件

| # | 组件 | 作用 | CoGo 对应物 |
|---|---|---|---|
| 1 | 链接生成 | 从当前编辑器文件/光标生成可分享 URL 并写剪贴板 | `CreateLinkAction`、`DeepLinkRequest.buildUrl`、`projectRelativePathOrNull`、`oneBasedCursorPosition` |
| 2 | 链接入口 | 唯一 `exported=true` 的 `ACTION_VIEW` 蹦床，无 UI | `DeepLinkActivity`、Manifest `intent-filter` |
| 3 | 请求模型与解析 | 解析/校验 URL，承载项目、文件、行、列、通配符 | `DeepLinkRequest`、`PendingFileRequest`、`DeepLinkOpenRequest` |
| 4 | 路由 | 判断去 `MainActivity` 还是存活的编辑器；处理冷启动、已开同项目、不同项目、通配符、同步中 | `DeepLinkActivity` 路由、`MainActivity.handleDeepLinkRequest`、`EditorHandlerActivity.onNewIntent` / `switchToProject` / `navigateWithinOpenProject` |
| 5 | 待办与交接 | 已消费请求去重（抗进程死亡）；关闭后重开的延迟交接 | `ConsumedRequests`、`PendingDeepLinkOpen`、`DeepLinkProjectResolution` |
| 6 | 身份与路径校验 | 项目名解析（NFC/NFD、直系子目录、canonical parent）、路径包含（防穿越/符号链接） | `ProjectValidations.kt`、`ContainedPathResolver`、`resolveWithinDirectory` |
| 7 | 初始化门禁 | 未完成初始化时丢弃链接并引导去初始化 | `isIdeSetupComplete`（`SetupState.kt`） |
| 8 | 可观测性 | 接收/终态结果埋点（深度、选择器、哈希项目名） | `DeepLinkMetric`、`DeepLinkDepth/Selector/Outcome` |
| 9 | 测试 | 解析/构建往返、路径、校验、Consumed、Manifest 一致性、路由行为 | `app/src/test/...`、`common/src/test/...` |

### 1.2 非目标

- 不实现 CoGo 的 Firebase 埋点体系，不引入 Koin；不引入数据库。
- 不实现“浏览器打开任意网页”或 `http` 明文 scheme；不做通用 Intent 路由器。
- 不把 Deep Link 扩展成“任意 Activity/工具入口”（终端、AI、设置等不在本期范围）。
- 不改变 ACS 安装身份 `dev.acs.ide` / namespace `com.tom.rv2ide`。
- 不要求 100% 行为对等：ACS 多标签会话模型与 CoGo 单项目模型不同，**有意**不做“链接导致关闭当前项目”的确认关闭语义（见 §4.4 / §7）。
- 不提供 Web 后端；`assetlinks.json` 托管是部署前提，不是代码交付物（Phase 2 验收项）。

---

## 2. CoGo 现状架构

### 2.1 模块与文件

| 文件（相对 CoGo 根） | 角色 |
|---|---|
| `app/src/main/AndroidManifest.xml:114-134` | `DeepLinkActivity` 声明：`exported=true`、`excludeFromRecents=true`、`noHistory=true`、`taskAffinity=""`、透明主题、`autoVerify=true` 的 `VIEW/DEFAULT/BROWSABLE` intent-filter，两个 host `www.appdevforall.org` / `appdevforall.org`，`pathPrefix="/device/open/project/"` |
| `app/src/main/AndroidManifest.xml:100-104`、`135-139` | `MainActivity` `exported=false`；`EditorActivityKt` `launchMode="singleTask"`、无 exported（默认 false） |
| `app/src/main/java/org/appdevforall/codeonthego/activities/DeepLinkActivity.kt` | 唯一 intent-filter 持有者与无 UI 蹦床 |
| `app/src/main/java/org/appdevforall/codeonthego/models/DeepLinkRequest.kt` | `PendingFileRequest`、`DeepLinkRequest`、`DeepLinkOpenRequest`；`parse` / `buildUrl` / `isLinkableProjectName` / `WILDCARD_PROJECT` |
| `app/src/main/java/org/appdevforall/codeonthego/models/EditorIntentExtras.kt` | 跨 Activity extra 常量（`PROJECT_PATH`、`PREVIOUS_PROJECT_PATH`、`REFORWARDED_DEEP_LINK` 等） |
| `app/src/main/java/org/appdevforall/codeonthego/deeplink/ConsumedRequests.kt` | 已消费请求集合（`LinkedHashSet` + 启动项 pin + 上限 32） |
| `app/src/main/java/org/appdevforall/codeonthego/deeplink/PendingDeepLinkOpen.kt` | 进程内一次性交接（owner 身份令牌 + `@Volatile`） |
| `app/src/main/java/org/appdevforall/codeonthego/utils/DeepLinkProjectResolution.kt` | `DeepLinkProjectLookup` 与 `Activity.resolveDeepLinkProject`（IO + 错误消息） |
| `app/src/main/java/org/appdevforall/codeonthego/utils/ProjectValidations.kt` | 项目名/目录校验与 Deep Link 目标判断 |
| `common/src/main/java/org/appdevforall/codeonthego/utils/PathTraversal.kt` | `ContainedPathResolver`（三层）与 `resolveWithinDirectory` |
| `app/src/main/java/org/appdevforall/codeonthego/actions/file/CreateLinkAction.kt` | 文件标签菜单“Create link”动作 |
| `app/src/main/java/org/appdevforall/codeonthego/activities/editor/BaseEditorActivity.kt` | 编辑器侧已消费集合、`onCreate` 深链读取/回退、`onSaveInstanceState` 持久化 |
| `app/src/main/java/org/appdevforall/codeonthego/activities/editor/EditorHandlerActivity.kt` | `onNewIntent` 深链路由、`switchToProject`、`navigateWithinOpenProject`、`applyDeepLinkFileRequest`、`postProjectInit`、`confirmProjectClose` 并发守卫、`onDestroy` 交接 drain |
| `app/src/main/java/org/appdevforall/codeonthego/activities/MainActivity.kt` | 冷启动/无编辑器路径：`onCreate`、`onNewIntent`、`handleDeepLinkRequest`、`handleOpenProject`、`askProjectOpenPermission`、`openProject` |
| `app/src/main/java/org/appdevforall/codeonthego/activities/SetupState.kt` | `Context.isIdeSetupComplete()` 及冷启动路径回退 |
| `app/src/main/java/org/appdevforall/codeonthego/api/ActionContextProvider.kt` | 存活编辑器实例弱引用（`getLiveActivity` 过滤 finishing/destroyed） |
| `app/src/main/java/org/appdevforall/codeonthego/di/AppModule.kt:97` | Koin `single { PendingDeepLinkOpen() }` |
| `app/src/main/java/org/appdevforall/codeonthego/analytics/DeepLinkMetric.kt` | `DeepLinkMetric` 及 `depth()` / `selector()` 扩展 |
| `resources/src/main/res/values/strings.xml:152-164,322` | Deep Link 文案 |

### 2.2 关键类与数据流

**事实：`DeepLinkActivity`（`DeepLinkActivity.kt:47-138`）**

1. `onCreate` 先做初始化门禁（`DeepLinkActivity.kt:63`）：`isIdeSetupComplete()` 为 false → 记 `SETUP_INCOMPLETE` 埋点（67）、Toast `msg_deeplink_setup_incomplete`（68）、以 `FLAG_ACTIVITY_NEW_TASK` 启动 `SplashActivity`（74-78）、`finish()`（79）。门禁在解析 URI 之前执行（63-67 注释说明）。
2. `DeepLinkRequest.parse(intent?.data)`（83）；null → 记 `INVALID_LINK`（87）、Toast（90）、`finish()`（91）。
3. 记 `RECEIVED` 埋点（98-105），带 `depth()`、`selector()`、非通配符时的项目名。
4. 目标选择（112-117）：`ActionContextProvider.getLiveActivity() != null` → `EditorActivityKt::class.java`，否则 `MainActivity::class.java`。注释（107-111）说明：用存活编辑器实例而非 `IProjectManager.workspace`（同步期间 workspace 为 null 但编辑器已打开）。
5. 启动目标（119-135）：`putExtra(DeepLinkRequest.EXTRA_KEY, request)`，加 `FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_SINGLE_TOP`；**刻意不加 `CLEAR_TOP`**（122-129 注释：避免清掉栈中存活编辑器丢弃未保存工作；`EditorActivityKt` 是 `singleTask`，本来就会复用实例）。
6. `finish()`（136）。

**事实：`DeepLinkRequest` 契约（`DeepLinkRequest.kt`）**

- `PendingFileRequest(filePath, lineRaw, columnRaw, viaWildcard)`（40-50），`EXTRA_KEY = "org.appdevforall.codeonthego.PENDING_FILE_REQUEST"`（48）。`lineRaw`/`columnRaw` 保留原始字符串，区分“URL 无该段（null）”与“有但非法（非 null 且 `toIntOrNull` 失败或 <=0）”（27-34 注释）。
- `DeepLinkRequest(projectName, fileRequest)`（64-71），`EXTRA_KEY = "org.appdevforall.codeonthego.DEEP_LINK_REQUEST"`（74），`isCurrentProject`（70-71），`WILDCARD_PROJECT = "<*>"`（80）。
- URL 形态（53-55 注释）：`https://appdevforall.org/device/open/project/{projectName}[/file/{filename}[/line/{n}[/column/{n}]]]`，`www.` 同义（97）。
- `parse(uri)`（181-283）：
  - scheme 必须 `https`（忽略大小写，185-186）；host ∈ `{www.appdevforall.org, appdevforall.org}`（187，忽略大小写）；path 必须以 `/device/open/project/` 开头（188）。
  - 拒绝含 `//` 的 path（197-199，因为 `Uri.pathSegments` 会静默丢空段）。
  - `MAX_LINK_PATH_LENGTH = 512`（110、209-211）：上限按 Binder 预算设计（99-109 注释：`ConsumedRequests` 最多 32 条 × 3 个集合 × UTF-16 × 512 ≈ 96KB）。
  - 从 segments 中找 `project` 段及其后名称（215-219）；`<...>` 形状但非 `<*>` 的 selector 直接拒绝（223-225）。
  - 从 `file` 段后取文件路径；`column`、`line` 作为**尾部修饰**从末尾向前剥离（先 column 再 line，257-261；`peelTrailingKeyword` 152-166 支持悬空关键字返回 `""`）。文件路径为空则 `fileRequest = null`（270-271，退化为纯项目链接）。
  - `viaWildcard = projectName == WILDCARD_PROJECT`（277）。
- `isLinkableProjectName(name)`（305-310）：非空、非 `<...>`、不以 `.` 开头、不含 `/` 或 `\`。
- `buildUrl(projectName, filePath?, line?, column?)`（343-453）：
  - 拒绝非 linkable 名（349-351）；有 line/column 却无 file（355-357）；有 column 无 line（363-365）；`<=0`（369-371）。
  - `filePath` 先过 `ContainedPathResolver.isLexicallyRejected`（385-387），再逐段拒绝空段、`.`、`..` 及解码后的 `.`/`..`（400-402），再 `Paths.get` 试解析（409-411）。
  - `appendPath` 逐组件追加（423），使 `/` 保持可读分隔符；`line`/`column` 总是成对写出（430-431）。
  - 从**字符串**重新 `parse(Uri.parse(url))` 做往返自校验（443-450）：项目名、文件、lineRaw、columnRaw 必须完全回读一致，否则返回 null。
  - `line`/`column` 是 **1-based**（316-320 注释），编辑器内部 0-based，读取侧再减 1。
- `DeepLinkOpenRequest(projectRoot, fileRequest, bookkeepingAlreadyRecorded, previousProjectPath)`（462-486）：跨 Activity 交接用；`bookkeepingAlreadyRecorded` 防止重复记 Recents/分析（467-475）；`previousProjectPath` 在请求时快照，避免全局指针已被覆盖导致 same-project 误判（477-485）。

**事实：`ConsumedRequests<T : Parcelable>`（`ConsumedRequests.kt:39-131`）**

- 内部 `LinkedHashSet<T>` + `pinned: T?`（启动 Intent 的第一条，进程死亡后系统原样重投递，必须保住）。
- `MAX_REMEMBERED = 32`（130）；`toSavedList()` 让 pinned 排第一（51-56）；`restore(saved)` 重放上限（65-70）；`add` 重新插入以跟踪最近使用、但 pinned 保持稳定（104-117）；淘汰时跳过 pinned（120-127）；`remove` 同时清 pin（79-87）。

**事实：`PendingDeepLinkOpen`（`PendingDeepLinkOpen.kt:34-75`）**

- `@Volatile request` + `@Volatile owner: Any?`（35-44）；`arm(owner, request)`（47-53）覆盖旧值；`drainArmedBy(owner)`（66-74）仅当 `owner ===` 调用者才返回并清空。
- 通过 Koin `single`（`di/AppModule.kt:97`）保持进程级单例，便于测试替换。

**事实：`DeepLinkProjectResolution.kt`**

- `DeepLinkProjectLookup`（37-54）：`Found(projectDir)` / `NotFound` / `NoProjectOpen`（通配符到了按名查找路径）/ `Unverifiable`（与存在性无关的文件系统错误，如 EACCES/EIO）。
- `Activity.resolveDeepLinkProject(projectsRoot, projectName)`（65-110）：通配符 → `NoProjectOpen`（74-77）；调用 `lookupValidProjectByName`（81）；`SecurityException` → 扫描失败消息 + `Unverifiable`（84-89）；`Unverifiable` → 扫描失败消息 + `Unverifiable`（96-103）；`NotFound` → 项目不存在消息 + `NotFound`（105-108）。`flashOnMain`（112-118）切主线程并重新检查 `isFinishing/isDestroyed`。

**事实：`ProjectValidations.kt`**

- `File.isProjectCandidateDir()`（11）：目录、可读、非隐藏、不以 `.` 开头。
- `ProjectNameLookup`（36-51）：`Found/NotFound/Unverifiable`。
- `lookupValidProjectByName(projectsRoot, name)`（66-110）：拒绝空、`.`、含 `/` 或 `\`（75-77）；`projectsRoot` 必须 candidate（78）；候选名去重 `name / NFC / NFD`（85）；每个候选走 `ContainedPathResolver(projectsRoot).resolve`（89-91）；`Contained` 且 candidate + `isValidProjectDirectory` → `Found`（92-97）；`Unverifiable` 记住原因（99-101）；`Rejected` 视为不存在（104-106）；最终 `Unverifiable ?: NotFound`（109）。
- `projectNamesMatch(a, b)`（124-130）：NFC 归一化比较。
- `isDeepLinkTargetOfOpenProject(openProjectPath, projectName, projectsRoot)`（148-175）：通配符 → `openProjectPath.isNotBlank()`（157）；先走无 IO 判断（159）；否则比较 `parent` 与 `projectsRoot` 的 `canonicalOrAbsolute`（173-174）。
- `deepLinkTargetOfOpenProjectOrNull`（188-201）：严格可空版本，供会缓存答案的调用方（`CreateLinkAction`）区分“不确定”与“否”。
- `deepLinkTargetOfOpenProjectWithoutIo`（212-230）：空 → false；名字 NFC 不匹配 → false；父目录绝对路径字符串相等 → true；否则 null（需要 canonical 才能判断）。
- `isValidProjectDirectory`（235-245）：插件工程或 `app/build.gradle(.kts)` 存在。

**事实：`PathTraversal.kt`**

- `ContainedPathResolver(baseDir)`（70-279）三层：
  1. 词法拒绝 `isLexicallyRejected`（259-265）：空串、以 `/` 或 `\` 开头、按 `/` 与 `\` 切分后存在 `..` 段。
  2. `lexicalResolve`（119-138）：`base.resolve(relativePath).normalize()`，必须严格在 base 内（`startsWith(base)` 且不等于 base）；`InvalidPathException`（NUL 等）→ null。
  3. `resolve`（146-244）：对 base 与“最近的已存在祖先”做 `toRealPath()`（符号链接）并重新验证包含；base 确认不存在时用最近祖先 real path 判断；无法判定 → `Unverifiable`；拒绝 → `Rejected(lexicalTarget)`。
- `resolveWithinDirectory(baseDir, relativePath): File?`（291-294）：单次调用便捷包装，只返回 `Contained`。

**事实：`CreateLinkAction`（`CreateLinkAction.kt`）**

- 继承 `FileTabAction`，`id = "ide.editor.fileTab.createLink"`（57）；在 `EditorActivityActions.kt:133` 注册到 `EDITOR_FILE_TABS`。
- `prepare`（187-213）：`super.prepare` 后若 `visible`，取 `data.getActivity()`，若 `urlFor(activity) == null` 则 `markInvisible()`（只做廉价判断，真正构建在 `urlFor` 内缓存一次，见 232-265 注释）。
- `doAction`（215-230）：重新计算 URL；null → `flashError(msg_deeplink_cannot_create)`；否则 `copyToClipboard(url, label = clipLabel)`（clipLabel 来自 `clip_label_deeplink`，180）+ `flashSuccess(msg_deeplink_copied)`。
- `linkTarget`（289-335）：`getCurrentEditor()` → `editor` → `file`；`IProjectManager.getInstance().projectDirPath` 为空则 null；`DeepLinkRequest.isLinkableProjectName(projectDir.name)`；`projectRelativePathOrNull`；`linkableProject(projectPath)` 必须为 true；`editor.cursor.leftLine/leftColumn` 经 `oneBasedCursorPosition` 加 1（368-371）。
- `linkableProject`（98-170）：`ConcurrentHashMap<String, Boolean>` 按项目路径缓存并裁剪到当前项目；同步先走 `deepLinkTargetOfOpenProjectWithoutIo`（125）；需要 canonical 的残余走 `actionScope.launch(Dispatchers.IO)` 调 `deepLinkTargetOfOpenProjectOrNull`（145），`canonicalisationsInFlight` 原子去重（132），`invokeOnCompletion` 释放（168）。不缓存的 null（不确定）不会永久隐藏菜单项（139-142 注释）。
- `projectRelativePathOrNull`（348-357）：`relativeToOrNull` 后拒绝空、`..`、`../` 前缀。
- `copyToClipboard` 来自 CoGo `utils`（`copyToClipboard(url, label=...)`）。

**事实：编辑器侧路由（`EditorHandlerActivity.kt`）**

- `onNewIntent`（3040-3211）：
  - 取 `DeepLinkRequest` extra（3043-3044）。
  - 计算 `previousProjectPath`（优先 `EXTRA_PREVIOUS_PROJECT_PATH`，否则全局 `projectDirPath`，3068-3069）；`isProjectSwitchIntent`（3070-3081）：命名深链且不是当前打开项目，或 `EXTRA_PROJECT_PATH != previous`。
  - 携带未消费 `PendingFileRequest` 前移（3091-3096）；若是项目切换则先捕获原项目的 `pendingFileRequestBeforeSwitch` / `stayingProjectPathBeforeSwitch`（3106-3111）。
  - `setIntent(intent)`（3112）；非深链 → `handlePlainProjectSwitch(intent)`（3120）。
  - 深链：`consumedDeepLinkRequests.add(request)` + `intent.removeExtra(EXTRA_KEY)`（3133-3134）；`latestDeepLinkRequest = request`（3138）。
  - 通配符：若不在关闭对话框则 `restoreIntentToStayingProject()`，再 `openInCurrentProject(request)`（3143-3151）。
  - 命名项目：`lifecycleScope.launch(Dispatchers.IO)` 调 `resolveDeepLinkProject`（3154-3155）；失败记 `PROJECT_NOT_FOUND` / `PROJECT_UNVERIFIABLE` 埋点（3160-3170），主线程按条件 `restoreIntentToStayingProject()`（3193-3195）；成功且未 finishing/destroyed 且未被更新请求取代（3199-3207）→ `switchToProject(lookup.projectDir.absolutePath, request.fileRequest)`（3208）。
- `switchToProject`（3306-3378）四分支：
  1. `isFinishing` → `pendingDeepLinkOpen.arm(handoffOwner, DeepLinkOpenRequest(newProjectPath, fileRequest, bookkeepingAlreadyRecorded, previousProjectPath))`（3322-3332）；
  2. `currentProjectPath.isBlank() || contentOrNull == null` → arm + `finish()`（3340-3351）；
  3. `newProjectPath == currentProjectPath` → `navigateWithinOpenProject(fileRequest)`（3357-3359）；
  4. 不同项目 → `confirmProjectClose { pendingDeepLinkOpen.arm(...) }`（3361-3376）。
- `navigateWithinOpenProject`（3386-3429）：`projectReady = IProjectManager.getInstance().workspace != null`；`confirmCloseInProgress` → 报“项目关闭进行中”并只丢弃匹配的自身 extra（3393-3408）；`projectReady` → `applyDeepLinkFileRequest` + `drainPendingFileRequest`（3409-3418）；同步中 → `armPendingFileRequest(intent, fileRequest)`（3419-3428）。
- `applyDeepLinkFileRequest`（3441-3512）：主线程读 `projectDirPath`（3445）；IO `resolveWithinDirectory(projectDir, request.filePath)?.takeIf { it.isFile }`（3448-3450）；`SecurityException` → 扫描失败（3453-3463）；回主线程检查 finishing/destroyed 与项目是否已切换（3471-3474）；file null → `msg_deeplink_file_not_found(_in_project)`（3475-3484）；`zeroBasedOrInvalid` 转换 line/column（3487-3488、3520-3524）；最多一条 Flashbar 报非法行/列（3495-3498）；`openFileAndSelect(file, Range.pointRange(Position(line, column)))`（3503）；`viaWildcard` 时 `hideBottomSheet()`（3509）。
- `postProjectInit`（3235-3257）：`drainPendingFileRequest() ?: return`（3254），失败也 drain（注释 3244-3252），成功才 `applyDeepLinkFileRequest`（3255-3256）。
- `confirmProjectClose`（2812-3038）：`confirmCloseInProgress` 守卫（2814-2823；携带回调的请求可覆盖 `pendingCloseCallback`，普通关闭不可）；对话框三选项；`cancelOrDecline` 可递归显示被取代请求（2838-2858）；“Save and close”保存失败中止并恢复（2917-2945）；在 teardown / 配置变更重建窗口中显式调用回调与 `drainPendingDeepLinkOpen`（2972-3032）。
- `onDestroy`（591-663）：`ActionContextProvider.clearActivity(this)`（594）；未回答的关闭对话框调用 `declineInFlightProjectClose()` 并 dismiss（608-614）；`isFinishing && closeCommitted` 时执行 `pendingCloseCallback`（625-644）；**在 `isFinishing` 守卫之外**调用 `drainPendingDeepLinkOpen()`（646-662，注释说明必须等真正 `onDestroy` 才启动新 Activity，避免新 Intent 被重投递到垂死实例）。
- `performPendingDeepLinkOpen`（546-581）：必要时补记 bookkeeping（554-556）；`startActivity(EditorActivityKt)` 带 `EXTRA_PROJECT_PATH`、`EXTRA_PREVIOUS_PROJECT_PATH`、`PendingFileRequest`、`FLAG_ACTIVITY_NEW_TASK`（566-580）。
- `onResume`（665-674）：重新 `ActionContextProvider.setActivity(this)`。

**事实：`BaseEditorActivity.kt`**

- `consumedDeepLinkRequests` / `consumedFileRequests` 字段（321-322）；`armPendingFileRequest`（331-337，先 `remove` 再 put，允许同值重新 arm）；`drainPendingFileRequest`（345-353，返回值已消费时为 null）。
- `onCreate`（832-934）：先 restore 两个 consumed 集合（836-845）；读取 `DeepLinkRequest` extra 并 `takeUnless { it in consumedDeepLinkRequests }`（856-859）；项目路径恢复顺序：`savedInstanceState KEY_PROJECT_PATH` > `intent EXTRA_PROJECT_PATH` >（仅当无深链时）`GeneralPreferences.lastOpenedProject`（866-876）；若 `projectDirPath.isBlank() || deepLinkTargetsAnotherProject`（`!isDeepLinkTargetOfOpenProject(...)`，896-899）→ 以 `DeepLinkRequest` + `EXTRA_REFORWARDED_DEEP_LINK` + `CLEAR_TOP|SINGLE_TOP` 回到 `MainActivity` 并 `finish()`（902-919）；否则 `armPendingFileRequest(intent, fileRequest)`（926）、`consumedDeepLinkRequests.add(it)` + `intent.removeExtra`（931-934）。
- `onSaveInstanceState`（1327-1329）：持久化两个 consumed 集合（`KEY_CONSUMED_DEEP_LINK_REQUESTS` / `KEY_CONSUMED_FILE_REQUESTS`，565 附近定义）。

**事实：`MainActivity.kt`**

- `onCreate`（206-237）：restore 两个 consumed 集合（`consumedDeepLinkRequests` 与 `unresolvedDeepLinkRequests`，208-217）；若启动 Intent 带深链且不在 consumed → `handleDeepLinkRequest`（233-234）；否则 `savedInstanceState == null` 时 `openLastProject()`（235-237）。
- `onNewIntent`（714-733）：`setIntent(intent)`；仅对**回传**（`EXTRA_REFORWARDED_DEEP_LINK=true`）应用 consumed 门禁；若在 `unresolvedDeepLinkRequests` 中则允许重试（725-731）；否则 `handleDeepLinkRequest`。
- `handleDeepLinkRequest`（750-814）：`unresolved.remove(request)`、`latest = request`；IO `resolveDeepLinkProject`；主线程检查 finishing/destroyed（763）；非 `Found` → 埋点（768-780）、`NoProjectOpen` 时 `flashError(msg_deeplink_no_project_open)`（781-783）、仅当非 `Unverifiable` 且仍是最新请求时 `consumed.add` + `unresolved.add`（793-798）；`Found` 且仍是最新 → `handleOpenProject(projectDir, request.fileRequest, request)`（801-811）。
- `handleOpenProject`（575-588）：若 `GeneralPreferences.confirmProjectOpen` → `askProjectOpenPermission`；否则 `consumedDeepLinkRequests.add(deepLinkRequest)` 后 `openProject`。
- `askProjectOpenPermission`（605-655）：对话框；被新对话框取代时把旧请求记为 consumed（626-628）；确认 → consumed + openProject（636-644）；拒绝 → 也 consumed（646-653）；非深链的自动打开不会顶掉深链对话框（610-619）。
- `openProject`（657-690）：快照 `previousProjectPath`（668）；`recordProjectOpenedBookkeeping`（672）；`isFinishing` 返回（674-676）；启动 `EditorActivityKt` 带 `EXTRA_PROJECT_PATH`、`EXTRA_PREVIOUS_PROJECT_PATH`、`PendingFileRequest`、`FLAG_ACTIVITY_NEW_TASK|SINGLE_TOP`（678-689）。
- `onSaveInstanceState`（828-832）：持久化 consumed / unresolved 两个集合。

**事实：`SetupState.kt`**

- `Context.isIdeSetupComplete()`（53-56）= `isJdkInstalled()`（`lib/jvm` 目录存在且非空，75-78） && `androidSdkHome().exists()`（104） && `PermissionsHelper.areAllPermissionsGranted(this)`（56）。
- `jdkInstallPrefix()` / `androidSdkHome()` / `projectsRoot()`（93-120）在 `Environment.*` 尚未赋值时回退到常量路径（冷启动 loader 协程未完成导致 null 的竞态修复）。

**事实：`DeepLinkMetric`（`analytics/DeepLinkMetric.kt`）**

- `DeepLinkDepth { UNKNOWN, PROJECT, FILE, LINE, COLUMN }`（27-34）；`DeepLinkSelector { NAME, CURRENT }`（37-43）；`DeepLinkOutcome { RECEIVED, SETUP_INCOMPLETE, INVALID_LINK, PROJECT_NOT_FOUND, PROJECT_UNVERIFIABLE, NO_PROJECT_OPEN }`（46-68）。
- `asBundle`（91-101）：`depth`、`outcome`、`selector` 小写；`project_hash = projectName.hashCode().toLong()`（不传原始项目名）；`timestamp`。事件名 `deep_link`（104）。
- `selector()`（109）、`depth()`（112-119）。

### 2.3 格式与契约（汇总）

| 项 | 契约（事实） |
|---|---|
| URL 语法 | `https://appdevforall.org/device/open/project/{project}[/file/{path}[/line/{n}[/column/{n}]]]`；`www.` 同义 |
| Scheme/Host/前缀 | `https`；`{appdevforall.org, www.appdevforall.org}`（大小写不敏感）；`/device/open/project/` |
| 项目名 | 单段；拒绝空、`.`、`/`、`\`、以 `.` 开头、`<...>` 形状；`<*>` 为通配（URL 编码 `%3C%2A%3E`） |
| 文件路径 | 多段 `/` 拼接；尾部 `line`/`column` 关键字从末尾剥离（先 column 后 line）；空路径→无文件请求；`..`/`.`/空段/绝对路径被拒 |
| 行列 | URL 1-based；编辑器 0-based；缺失=null 不报错；存在但非正整数 → 报错并把行列置 0 |
| 长度 | `uri.path` 长度 ≤ 512（Binder/Parcel 预算） |
| 特殊拒绝 | path 含 `//`；`<...>` 非已知 selector；scheme/host/path 不匹配 |
| 生成自校验 | `buildUrl` 从字符串重新 `parse` 回读，四项必须逐字一致 |
| Extra 键 | `DeepLinkRequest.EXTRA_KEY`、`PendingFileRequest.EXTRA_KEY`、`PROJECT_PATH`、`PREVIOUS_PROJECT_PATH`、`REFORWARDED_DEEP_LINK` |
| 已消费集合 | 值相等去重；启动 Intent 项 pinned；上限 32；随 `onSaveInstanceState` 持久化 |
| 交接对象 | `DeepLinkOpenRequest(projectRoot, fileRequest, bookkeepingAlreadyRecorded, previousProjectPath)`，owner 身份令牌匹配 |
| 文案 | `strings.xml:152-164`（无效链接、未初始化、项目不存在、文件不存在、无项目、非法行列、扫描失败、已复制、无法生成、剪贴板标签）与 `:322 action_create_link` |

### 2.4 路由状态机（CoGo，源码事实）

| # | 场景 | 入口 | 行为 | 终态 |
|---|---|---|---|---|
| 1 | 未完成初始化 | `DeepLinkActivity.onCreate`（`DeepLinkActivity.kt:63`） | Toast + `SplashActivity`（NEW_TASK）+ finish；埋点 `SETUP_INCOMPLETE` | 丢弃链接 |
| 2 | URI 非法 | `DeepLinkActivity.kt:83-93` | Toast + finish；埋点 `INVALID_LINK` | 丢弃 |
| 3 | 冷启动，无存活编辑器 | `DeepLinkActivity.kt:112-117` → `MainActivity` | `MainActivity.onCreate` 读 extra（`MainActivity.kt:206-234`）→ `handleDeepLinkRequest`（750）→ IO 解析（756）→ `handleOpenProject`（575）→ 可选确认框（605）→ `openProject`（657）→ `EditorActivityKt`（678） | 打开项目；`PendingFileRequest` 经 `postProjectInit` 应用 |
| 4 | `MainActivity` 已存在，收到回传 | `MainActivity.onNewIntent`（714-733） | 仅回传且已消费则忽略；`unresolved` 允许重试；否则 `handleDeepLinkRequest` | 同上 |
| 5 | 存活编辑器，同项目，已就绪 | `EditorActivityKt.onNewIntent`（3040）→ `switchToProject`（3306）分支 3 → `navigateWithinOpenProject`（3386） | `applyDeepLinkFileRequest`（3441）→ `openFileAndSelect`（3503） | 打开文件并定位行列 |
| 6 | 存活编辑器，同项目，同步中 | `navigateWithinOpenProject` 分支 3（3419-3428） | `armPendingFileRequest(intent, fileRequest)` | `postProjectInit`（3235）成功时应用；失败也 drain |
| 7 | 存活编辑器，不同项目 | `onNewIntent` → `switchToProject` 分支 4（3361-3376） | `confirmProjectClose { pendingDeepLinkOpen.arm(...) }`（2812）→ 用户选 Close without saving / Save and close → `closeProject` → `onDestroy`（591）→ `drainPendingDeepLinkOpen`（587）→ 启动新 `EditorActivityKt`（546-580） | 旧实例销毁后新实例打开目标项目 + 文件 |
| 8 | 存活编辑器，通配符 `<*>` | `onNewIntent`（3143-3151）→ `openInCurrentProject`（3223） | 不切换项目；若 finishing/路径空/绑定空 → `NO_PROJECT_OPEN` 消息（3226-3230）；否则 `navigateWithinOpenProject` | 在当前项目打开文件 |
| 9 | 存活编辑器，finishing / 路径空 / binding 空 | `switchToProject` 分支 1/2（3322-3351） | arm 交接 +（分支 2）`finish()`；`onDestroy` drain | 新实例打开目标项目 |
| 10 | 存活判断过期，系统新建编辑器实例 | `BaseEditorActivity.onCreate`（832-934） | restore consumed；读深链；若目标不同 → 回 `MainActivity`（带 `REFORWARDED_DEEP_LINK` + `CLEAR_TOP|SINGLE_TOP`）；同项目 → arm pending file + consumed + removeExtra | 回退或就地应用 |
| 11 | 进程死亡重建 | `BaseEditorActivity`/`MainActivity` `onCreate` | restore consumed（`836-845` / `208-217`），重投递的启动 Intent 命中 consumed 即跳过 | 不重复导航 |
| 12 | 两个链接重叠 | 各处 `latestDeepLinkRequest`（`MainActivity.kt:139`、`EditorHandlerActivity.kt:2740`） | 慢解析结果按引用身份丢弃（`EditorHandlerActivity.kt:3207`、`MainActivity.kt:805`） | 后到者生效 |
| 13 | 链接指向不存在的项目 | `resolveDeepLinkProject`（65-110） | `NotFound` → 消息 + 埋点；`Unverifiable` → 扫描失败消息 + 埋点，**不**记 consumed | 可重试（`unresolved` 集合） |
| 14 | 通配符但无项目 | `resolveDeepLinkProject` 74-77 / `openInCurrentProject` 3225 | `NO_PROJECT_OPEN` 消息 + 埋点 | 无操作 |
| 15 | 关闭对话框显示中收到通配符 | `onNewIntent` 3091、`openInCurrentProject` | 不继承挂起的切换文件请求；`confirmCloseInProgress` 时拒绝（3393-3408） | 拒绝并提示 |
| 16 | 用户拒绝/取消切换 | `confirmProjectClose` 2838-2858、`restoreIntentToStayingProject` 2765-2810 | 恢复原项目 intent、全局指针、原 pending file request；被取代的请求重新弹框 | 留在原项目 |
| 17 | 两次关闭请求并发 | `confirmProjectClose` 2814-2823 | 后到且带回调的请求覆盖 `pendingCloseCallback`；普通关闭不覆盖；提示“关闭进行中” | 后到者优先 |
| 18 | 保存失败 | `confirmProjectClose` 2917-2945 | 中止关闭、提示保存失败、恢复原项目状态 | 不切换 |
| 19 | 行列非法 | `applyDeepLinkFileRequest` 3487-3498 | 文件仍打开，行列置 0，Flashbar 报非法值（最多一条） | 打开文件头 |
| 20 | 文件不存在/越界 | `applyDeepLinkFileRequest` 3450、3475-3484 | Flashbar 报文件不存在（通配符带项目名） | 不打开 |

### 2.5 权限与安全（CoGo，源码事实）

- **导出面**：只有 `DeepLinkActivity` 导出（`AndroidManifest.xml:116`）；`MainActivity` 显式 `exported=false`（100-104），`EditorActivityKt` 无 intent-filter 且未导出（135-139）。`DeepLinkTargetsNotExportedTest.kt` 用 Robolectric 断言两个目标 Activity 不可导出、`DeepLinkActivity` 可导出。
- **显式 Intent 绕过**：`DeepLinkActivity` 导出意味着任何同装应用可直接带任意 `Uri` 启动它；`DeepLinkRequest.parse` 因此重新校验 scheme/host/path 前缀（`DeepLinkRequest.kt:174-180` 注释、185-191）。
- **路径穿越**：项目名经 `lookupValidProjectByName`（`ProjectValidations.kt:66-110`）与 `ContainedPathResolver`（`PathTraversal.kt:146-244`）；文件名经 `resolveWithinDirectory`（291-294）；`isFile` 二次确认（`EditorHandlerActivity.kt:3450`）；三层校验含符号链接 `toRealPath`；`Unverifiable` 与 `Rejected` 分开。
- **通配符边界**：`<*>` 让**任意网页**可以打开“当前打开项目中的某个文件”（`DeepLinkRequest.kt:57-62` 注释明说用于课程内容等无法知道项目名的场景）；限制为项目内已存在文件、只读打开、不写盘、不切换项目；失败消息包含被搜索的项目名（`EditorHandlerActivity.kt:3477-3481`）。
- **名称安全**：项目必须是 `projectsRoot` 的直系子目录（父目录 canonical 比对，`ProjectValidations.kt:132-175`）；`../`、`.`、隐藏目录、含分隔符名字被拒；NFC/NFD 归一化查找（85）。
- **长度与资源上限**：URL path 512 字符（`DeepLinkRequest.kt:110`）；`ConsumedRequests` 上限 32 且启动项 pinned（`ConsumedRequests.kt:39-131`）。
- **书签式重放**：`ConsumedRequests` 随 `onSaveInstanceState` 持久化，防进程死亡重投递再次触发导航（`BaseEditorActivity.kt:313-322`、`MainActivity.kt:141-153`）。
- **交接所有权**：`PendingDeepLinkOpen` 只让 arm 它的实例 drain（`PendingDeepLinkOpen.kt:66-74`），避免误触发。
- **冷启动竞态**：`SetupState.kt` 避免在 `Environment.*` 未初始化时误判/崩溃（81-120 注释）。

### 2.6 配置

- Manifest：`DeepLinkActivity` 属性见 §2.1；`taskAffinity=""` + `excludeFromRecents` 防止蹦床所在任务把整个 IDE 会话从最近任务隐藏（`AndroidManifest.xml:105-113` 注释）。
- Koin：`PendingDeepLinkOpen` 单例（`AppModule.kt:97`）。
- 资源：`strings.xml:152-164`、`:322`。
- 无偏好项开关（Deep Link 默认开启）；`GeneralPreferences.confirmProjectOpen` 控制打开确认框（`MainActivity.kt:580`）。

### 2.7 测试（CoGo，事实）

| 测试文件（相对 CoGo 根） | 覆盖 |
|---|---|
| `app/src/test/java/org/appdevforall/codeonthego/models/DeepLinkRequestTest.kt` | parse：project/file/line/column、关键字同名、空段、`//`、scheme/host/path 大小写、通配符、未知 selector、malformed 行列、悬空关键字等 35 例 |
| `.../models/DeepLinkBuildUrlTest.kt` | buildUrl：编码、`#`/`?`、NFC/NFD、目录名 `line`、拒绝 `.`/`..`/空段/列无行/越界名/超长（512 边界）、通配符永不写出、往返一致 |
| `.../models/DeepLinkManifestPrefixTest.kt` | Manifest `<data>` 的 host/scheme/pathPrefix 与 `buildUrl` 输出一致（防两处漂移） |
| `.../deeplink/ConsumedRequestsTest.kt` | 识别、多请求、保存/恢复、上限、pinned 保护、重加刷新位置、restore 重新限流 |
| `.../activities/DeepLinkSetupGateTest.kt` | 未初始化路由到 Splash（含通配符）；门禁谓词读盘、`Environment` 未赋值回退、空 `lib/jvm` |
| `.../activities/DeepLinkTargetsNotExportedTest.kt` | 目标 Activity 不导出、蹦床导出 |
| `.../actions/file/CreateLinkActionTest.kt` | 相对路径、项目外拒绝、隐藏文件允许、0→1 基转换、通配符同名项目无链接、生成链接不含通配符 |
| `.../activities/editor/SameProjectDeepLinkMidSyncTest.kt` | 同步中同项目请求保持 armed 并覆盖前一个携带值 |
| `.../activities/editor/WildcardDeepLinkEditorTest.kt` | 通配符：同步中 arm、无文件无操作、关闭对话框拒绝、finishing 报无项目、空路径报无项目、绑定空报无项目、不继承切换请求、清除捕获 |
| `.../analytics/DeepLinkMetricTest.kt` | 深度、非数字行仍计 LINE、只带 hash、大小写、无项目无 hash、selector |
| `.../utils/ProjectValidationsTest.kt` | 按名查找、NFC/NFD、遍历拒绝、无 IO 捷径、canonical、通配符目标 |
| `common/src/test/.../utils/PathTraversalTest.kt` | 三层包含、`..`、前导斜杠、NUL、符号链接内外、base 不存在/悬空/循环、`Unverifiable` 等 28 例 |

---

## 3. ACS 现状对照

| 组件 | ACS 现状（事实） | 差异 / 缺口 |
|---|---|---|
| Deep Link 入口 | **无**。全仓 `DeepLink|deeplink` 检索为空。Manifest 无 `ACTION_VIEW` App Links filter | 需新增 `DeepLinkActivity` + intent-filter + 常量 |
| Activity 路由 | `SplashActivity`（launcher，仅转发 `OnboardingActivity`，`SplashActivity.kt:25-32`）；`MainActivity` `exported=false`（`AndroidManifest.xml:86-89`）；`EditorActivityKt` `launchMode="singleTop"`（`:90-93`），无 `exported`；`AssistantFullscreenActivity` `exported=true` 仅供 adb 调试（`:112-117`，`ai_prompt/ai_autosend` 仅 Debug） | 需要 `DeepLinkActivity`（导出、透明、`taskAffinity=""`、`noHistory`、`excludeFromRecents`）；`EditorActivityKt` 为 `singleTop` 而非 CoGo 的 `singleTask`（见 §7 风险） |
| 主界面打开项目 | `MainActivity.openProject(root)`（`MainActivity.kt:362-377`）：`ProjectManagerImpl.isSessionOpen(root)` → `switchTo(root)`，否则 `openSession(root)`；启动 `EditorActivityKt` 带 `EXTRA_PROJECT_PATH` + `FLAG_ACTIVITY_SINGLE_TOP`。`hasExplicitProjectNavigation` 防止更新检查延迟回调抢开旧项目（`MainActivity.kt:130-134`、`:300-306`、`:363`；`MainViewModel.kt:80-81`）。`askProjectOpenPermission` 仅用于上次项目自动打开（`:339-349`），`openProject` 本身不弹确认框 | 需给 `openProject` 增加 `pendingFileRequest` 参数；深链打开要走确认框（若 `confirmProjectOpen` 开启）并记入最近项目（`WizardPreferences.addRecentProject`，当前只有 `MainFragment.openProject` 调用，`:892-895`） |
| 项目会话模型 | `ProjectSessionRegistry`：canonical key、上限 3（`ProjectManagerImpl.DEFAULT_MAX_SESSIONS = 3`，`ProjectManagerImpl.kt:522`）、`activate` 超限按 LRU 淘汰非活跃会话（`ProjectSessionRegistry.kt:96-117`）、`switchTo` 不新建（`:129-135`）、`close` 活跃标签后切到最近使用（`:146-155`）；`ProjectSession` 持有 `workspace`/`projectInitialized`/`cachedInitResult`（`ProjectSession.kt:38-72`） | CoGo 单项目 + 关闭确认；ACS 是多标签、不关闭旧项目。深链到已打开项目应**切标签**，不应触发“关闭当前项目”；到新项目会新建会话，满 3 时淘汰 LRU（可能无提示关闭另一标签会话） |
| 编辑器 Activity | `BaseEditorActivity`：`onCreate` 按 `EXTRA_PROJECT_PATH` > `KEY_PROJECT_PATH` 调 `openProjectSession`（`BaseEditorActivity.kt:764-783`、`:1608-1614`）；`onNewIntent` 读 `EXTRA_PROJECT_PATH` → `switchProjectTab`（`:1122-1131`）；`switchProjectTab`（`:1641-1683`）先 `saveOpenedFiles`、`doCloseAll`（可能弹未保存确认）再 `applyProjectSwitch`（`:1685-1755`）；`applyProjectSwitch` 已同步则 `finishProjectSwitch`（`:1763-1800`），未同步则 `initializeProject`；`isDisplayingProject` 做 canonical 比较（`:1625-1632`）；`isSwitchingProjectTab` 防重入（`:189`、`:1671`）；`onTabReselected` 显示文件标签菜单（`:1246`）；`onSaveInstanceState` 存 `KEY_PROJECT_PATH`（`:1207-1216`） | 需接入：consumed 集合、深链 onCreate/onNewIntent 分支、pending file arm/drain、`switchProjectTab` 可见性/钩子（目前 private）、切换完成后应用 pending file 的钩子 |
| 项目初始化 | `ProjectHandlerActivity.initializeProject`（`:369-505`）多处提前 `return`：`!projectDir.exists()`（372）、`isInitializing`（377）、`isBuildInProgress`（382）、`isFromSavedInstance && initialized && !shouldInitialize`（390）、`buildService == null`（398）——这些路径**不会**调 `postProjectInit`；`postProjectInit` 是 `protected open`（`:821-847`）；`onProjectInitialized`（`:605-758`）在同步成功后仅当目标会话仍活跃才调 `postProjectInit(true)`；`EditorHandlerActivity` 目前**没有** override `postProjectInit` | 需 override `postProjectInit` 并在所有提前 return 路径 drain pending file；`alreadySynced` 的标签切换路径（`finishProjectSwitch`）也需应用 pending file |
| 关闭项目 | `ProjectHandlerActivity.confirmProjectClose`（`:1048-1058`）：简单 yes/no 对话框 → `closeProject(true)`（`:1019-1046`，`saveOpenedFiles` + `doCloseAll { finish() }`）；无“关闭进行中”守卫；`closeProjectTab`（`BaseEditorActivity.kt:1937+`）关闭活跃标签（>1 会话时）会 `doCloseAll` 后切到下一会话；`onPause` 当 `isDestroying` 调 `ProjectManagerImpl.destroy()`（`ProjectHandlerActivity.kt:168-182`） | 需加并发守卫（对话框在显示时拒绝深链并提示）；深链**不**应调用 `confirmProjectClose` 做跨项目切换（多标签语义），仅在交接路径使用 `PendingDeepLinkOpen` |
| 编辑器实例存活检测 | `EditorSessionRegistry`（`core/app/.../artificial/agent/EditorSessionRegistry.kt`）：弱引用 `IEditorHandler`，`bind` 在 `EditorHandlerActivity.onCreate`（`:113`），`unbind` 在 `preDestroy`（`:100`），`get()` 只判 `isDestroyed`，不判 `isFinishing`，无 `onResume` 重申 | 需 `getLive()`（过滤 `isFinishing`/`isDestroyed`）并在 `onResume` 重申；或新增中立的 `EditorPresence`；当前位于 `artificial.agent` 包，耦合不理想 |
| 文件打开/定位 | `EditorHandlerActivity.openFileAndSelect(file, selection)`（`:338-352`）、`openFile`（`:354+`）、`getCurrentEditor()`（`:328-332`）、`getEditorForFile`、`findIndexOfEditorByFile`；`Range.pointRange(Position)` 位于 `utilities/shared/.../models/Locations.kt:109-114`；`editor.cursor.leftLine/leftColumn`（`CodeEditorView.kt:257` 等） | 可直接复用；注意 `openFileAndSelect` 对已打开文件会切 tab 并 `postInLifecycle` 应用选区 |
| 动作/菜单 | `FileTabAction`（`core/app/.../actions/file/FileTabAction.kt`，`prepare` 要求有打开文件）；`EditorActivityAction.getActivity()` 把 `ActionData[Context]` 强转为 `EditorHandlerActivity`（`EditorActivityAction.kt:50`）；`ActionMenuUtils.createMenu`（`ActionMenuUtils.kt:34-48`）；文件标签菜单在 `BaseEditorActivity.onTabReselected`（`:1246`）以 `EDITOR_FILE_TABS` 弹出；动作在 `EditorActivityActions.register`（`:76-121`）注册，`onCreate/onResume` 重新注册、`onPause` 清空（`EditorActivityLifecyclerObserver.kt:49,62,67`） | 需新增 `CreateLinkAction : FileTabAction` 并注册到 `EDITOR_FILE_TABS`（`EditorActivityActions.kt:109-111` 附近）；`FileTabAction` 与 `EditorActivityAction` 已有 `actionScope` 可用于后台 canonical 判断 |
| 剪贴板 | 无统一 helper；`ProjectHandlerActivity.kt:751-753` 等直接 `ClipboardManager.setPrimaryClip` | 建议新增小工具 `copyToClipboard(context, text, label)`（或直接用 `ClipboardManager`） |
| 路径安全 | **无** `ContainedPathResolver` / `resolveWithinDirectory`。`Environment.PROJECTS_DIR` 为 public static `File`（`Environment.java:50`，`Environment.init` 在 `BaseApplication.onCreate` 同步调用 `:63`）；`FileUtil.getExternalStorageDir()`（`FileUtil.java:305`）；`UbuntuRootfsRegistry.kt:419` 有零散 canonical 判断但不可复用 | 需从 CoGo 移植 `ContainedPathResolver`（可放 `core/common`，纯 `java.io`/`java.nio`，minSdk 26 支持 `java.nio.file`） |
| 项目有效性判定 | `MainFragment.isValidAndroidProject(dir)` 为 **private**（`MainFragment.kt:773-801`），支持：ESP32 `platformio.ini`、STM32 `ld/`、`android/build.gradle(.kts)`（Flutter/RN/CMP）、Gradle wrapper + 根 `build.gradle(.kts)`；`ProjectHelper.isValidAndroidProjectPath`（`ProjectHelper.kt:164-177`）是模板路径判断，无关 | 需抽出共享的 `isValidProjectDirectory`（含 ACS 特有工程类型），深链查找必须与项目列表用同一判据，否则会误报“项目不存在” |
| 初始化门禁 | `SplashActivity` 只转发 `OnboardingActivity`；`OnboardingActivity.isSetupCompleted()` 为 **private**（`:186-190`）= `checkToolsIsInstalled()`（`:181-184`，内存中 `IJdkDistributionProvider.installedDistributions` 非空 + `Environment.ANDROID_HOME.exists()`）&& `StatPreferences.statConsentDialogShown` && `PermissionsFragment.areAllPermissionsGranted(this)`（`PermissionsFragment.kt:99-100`）；另有 CPU ABI 检查与 `finishAffinity()`（`:150-165`）；`Environment.init` 在 `BaseApplication.onCreate` 同步完成（`BaseApplication.java:63`） | 需新增 `isIdeSetupComplete()`（建议读盘判断 JDK：`Environment.PREFIX/lib/jvm` 非空；`Environment.ANDROID_HOME` 存在；权限；是否含 `StatPreferences` 见 §7 未决），未完成时路由到 `SplashActivity`（或 `OnboardingActivity`） |
| 偏好/记录 | `GeneralPreferences.recordOpenedProject(path)`（`GeneralPreferences.kt:143-149`）、`lastOpenedProject`、`confirmProjectOpen`、`autoOpenProjects`；`WizardPreferences.addRecentProject`（`WizardPreferences.kt`）；`ProjectHandlerActivity.initialSetup` 调 `recordOpenedProject`（`:995-997`） | 深链经 `MainActivity` 打开时需补 `WizardPreferences.addRecentProject`；`recordOpenedProject` 由 `initialSetup` 在同步成功后自动完成 |
| 埋点 | 无 Firebase；`AndroidIDEStats` + `StatUploadWorker` 周期上传匿名统计（`logging/idestats`）；日志用 SLF4J | 设计轻量 `DeepLinkMetrics`（日志 sink，可选挂接统计），不引入 Firebase |
| DI/单例 | 无 Koin；`IProjectManager.getInstance()` / `ProjectManagerImpl.getInstance()`（`ProjectManagerImpl.kt:527`）、`Lookup.getDefault()`、Kotlin `object`（如 `EditorSessionRegistry`） | `PendingDeepLinkOpen` 用进程级 `object`（或带可替换实例的 class），`@Volatile` + owner 令牌 |
| 测试设施 | `core/app` 仅 `testImplementation(libs.tests.junit)`（`core/app/build.gradle.kts:643`）与 `org.json`，无 Robolectric/MockK；`core/common` 有 JUnit；版本目录已声明 `tests-robolectric = 4.11.1`、`tests-mockk = 1.13.10`（`gradle/libs.versions.toml:235-236`）但未在 app 启用；示例：`AcsManifestSourceTest.kt` | 纯 JVM 单测覆盖解析/路径/校验/集合；Activity 路由测试需引入 Robolectric（注意离线缓存）或抽取纯状态机测试 |
| 可复用 | `Range.pointRange(Position)`、`openFileAndSelect`、`flashError/flashSuccess`（`FlashbarActivityUtils.kt:78-99`）、`DialogUtils`、`EditorTabsViewModel`、`ProjectSessionRegistry`、`EditorActivityActions`、`EditorSessionRegistry` | 全部可复用，需补深链专属胶水 |

---

## 4. 移植设计

### 4.1 ACS 侧模块/包划分

**新增（`core/common`，纯 JVM 逻辑，可单测）**

| 文件 | 内容 |
|---|---|
| `core/common/src/main/java/com/tom/rv2ide/utils/PathTraversal.kt` | 移植 `ContainedPathResolver`（三层：词法拒绝、normalize+startsWith、`toRealPath` 祖先验证）、`Resolution`（`Contained`/`Rejected`/`Unverifiable`）、`resolveWithinDirectory(baseDir, relativePath): File?`、`isLexicallyRejected`、`namesBase` |
| `core/common/src/main/java/com/tom/rv2ide/utils/ProjectValidations.kt` | `File.isProjectCandidateDir()`；`ProjectNameLookup`（`Found`/`NotFound`/`Unverifiable`）；`lookupValidProjectByName(projectsRoot, name)`（NFC/NFD + `ContainedPathResolver`）；`projectNamesMatch`；`isDeepLinkTargetOfOpenProject` / `deepLinkTargetOfOpenProjectOrNull` / `deepLinkTargetOfOpenProjectWithoutIo`；`isValidProjectDirectory`（合并 `MainFragment.isValidAndroidProject` 的 ACS 判据：`platformio.ini`、`ld/`、`android/build.gradle(.kts)`、`gradle/wrapper/gradle-wrapper.properties` + 根 `build.gradle(.kts)`；另保留 `isPluginProject` 兼容 CoGo 的插件工程） |

**新增（`core/app`）**

| 文件 | 内容 |
|---|---|
| `core/app/src/main/java/com/tom/rv2ide/deeplink/DeepLinkRequest.kt` | `PendingFileRequest`、`DeepLinkRequest`、`DeepLinkOpenRequest`（`@Parcelize`）、常量、`parse`、`buildUrl`、`isLinkableProjectName`、`WILDCARD_PROJECT` |
| `core/app/src/main/java/com/tom/rv2ide/deeplink/ConsumedRequests.kt` | 移植（与 CoGo 相同语义） |
| `core/app/src/main/java/com/tom/rv2ide/deeplink/PendingDeepLinkOpen.kt` | 进程级交接；无 Koin，用 `object`（或 `class` + `companion object { var instance }` 便于测试） |
| `core/app/src/main/java/com/tom/rv2ide/deeplink/DeepLinkProjectResolution.kt` | `DeepLinkProjectLookup` + `Activity.resolveDeepLinkProject` |
| `core/app/src/main/java/com/tom/rv2ide/deeplink/DeepLinkMetrics.kt` | `DeepLinkDepth/Selector/Outcome`、`DeepLinkMetric`、`DeepLinkMetricsSink`（默认 SLF4J 实现） |
| `core/app/src/main/java/com/tom/rv2ide/activities/DeepLinkActivity.kt` | 导出蹦床（无 UI） |
| `core/app/src/main/java/com/tom/rv2ide/actions/file/CreateLinkAction.kt` | 文件标签“Create link”动作 |
| `core/app/src/main/java/com/tom/rv2ide/utils/EditorPresence.kt` | 存活编辑器弱引用；`set/clear/getLive`（过滤 `isFinishing`/`isDestroyed`），由 `EditorHandlerActivity` 在 `onCreate`/`onResume` 设置、`preDestroy` 清除；避免深链依赖 `artificial.agent` 包 |

**修改（`core/app`）**

- `activities/MainActivity.kt`：新增 `onNewIntent`、`handleDeepLinkRequest`、`handleOpenProject`、深链确认框；`openProject` 增加 `pendingFileRequest`；`onSaveInstanceState` 持久化 consumed 集合；深链打开时 `WizardPreferences.addRecentProject`。
- `activities/editor/BaseEditorActivity.kt`：`consumedDeepLinkRequests`/`consumedFileRequests` 字段与 `armPendingFileRequest`/`drainPendingFileRequest`；`onCreate` 深链读取/回退/同项目 arm；`onSaveInstanceState` 持久化；`onNewIntent` 增加深链分支（或提供 protected hook 供 `EditorHandlerActivity` 重写）；把 `switchProjectTab`/`isSwitchingProjectTab`/`applyProjectSwitch`/`finishProjectSwitch` 改为 `protected` 或增加深链专用入口。
- `activities/editor/EditorHandlerActivity.kt`：深链 `onNewIntent` 路由（`switchToProject` 适配多标签、`navigateWithinOpenProject`、`applyDeepLinkFileRequest`、`openInCurrentProject`）；override `postProjectInit`；`onDestroy` 后 drain `PendingDeepLinkOpen`；`onResume` 重申 `EditorPresence`；深链切换与 `doCloseAll`/未保存确认/`isSwitchingProjectTab` 的协调；`finishProjectSwitch` 后应用 pending file。
- `activities/editor/ProjectHandlerActivity.kt`：`confirmProjectClose` 增加 `projectCloseInProgress` 守卫（对话框显示时拒绝深链并提示）；`initializeProject` 所有提前 return 处 drain pending file；`postProjectInit` 保持 `protected open`。
- `utils/EditorActivityActions.kt`：在 `EDITOR_FILE_TABS` 注册 `CreateLinkAction`。
- `core/app/src/main/AndroidManifest.xml`：新增 `DeepLinkActivity`；`EditorActivityKt` 显式 `android:exported="false"`（清晰化）。
- `core/resources/src/main/res/values/strings.xml`：新增 Deep Link 文案（见 §4.7）。

**可选（Phase 3）**：文件树 `CreateLinkAction`（`EDITOR_FILE_TREE`，生成文件链接或项目链接）、`EditorSessionRegistry` 迁移到中立包。

### 4.2 接口与数据模型签名草案（Kotlin）

```kotlin
package com.tom.rv2ide.deeplink

@Parcelize
data class PendingFileRequest(
    val filePath: String,
    val lineRaw: String?,
    val columnRaw: String?,
    val viaWildcard: Boolean = false,
) : Parcelable {
    companion object {
        const val EXTRA_KEY = "com.tom.rv2ide.PENDING_FILE_REQUEST"
    }
}

@Parcelize
data class DeepLinkRequest(
    val projectName: String,
    val fileRequest: PendingFileRequest? = null,
) : Parcelable {
    val isCurrentProject: Boolean get() = projectName == WILDCARD_PROJECT

    companion object {
        const val EXTRA_KEY = "com.tom.rv2ide.DEEP_LINK_REQUEST"
        const val WILDCARD_PROJECT = "<*>"

        const val SCHEME = "https"
        val HOSTS: Set<String> = setOf("android-acs.dev", "www.android-acs.dev")
        // 自定义 scheme 回退：acs://open/project/...
        const val CUSTOM_SCHEME = "acs"
        private val PATH_SEGMENTS = listOf("device", "open", "project")
        private val CUSTOM_PATH_SEGMENTS = listOf("open", "project")
        private const val MAX_LINK_PATH_LENGTH = 512

        fun parse(uri: Uri?): DeepLinkRequest?
        fun isLinkableProjectName(projectName: String): Boolean
        fun buildUrl(
            projectName: String,
            filePath: String? = null,
            line: Int? = null,
            column: Int? = null,
        ): String?
    }
}

@Parcelize
data class DeepLinkOpenRequest(
    val projectRoot: String,
    val fileRequest: PendingFileRequest?,
    val bookkeepingAlreadyRecorded: Boolean = false,
    val previousProjectPath: String? = null,
) : Parcelable

class ConsumedRequests<T : Parcelable> {
    fun toSavedList(): ArrayList<T>
    fun restore(saved: List<T>?)
    operator fun contains(request: T): Boolean
    fun remove(request: T)
    fun add(request: T?)
}

object PendingDeepLinkOpen {
    fun arm(owner: Any, request: DeepLinkOpenRequest)
    fun drainArmedBy(owner: Any): DeepLinkOpenRequest?
    @VisibleForTesting internal fun reset()
}

sealed interface DeepLinkProjectLookup {
    data class Found(val projectDir: File) : DeepLinkProjectLookup
    data object NotFound : DeepLinkProjectLookup
    data object NoProjectOpen : DeepLinkProjectLookup
    data object Unverifiable : DeepLinkProjectLookup
}

suspend fun Activity.resolveDeepLinkProject(
    projectsRoot: File,
    projectName: String,
): DeepLinkProjectLookup
```

`core/common`：

```kotlin
package com.tom.rv2ide.utils

class ContainedPathResolver(baseDir: File) {
    sealed interface Resolution {
        data class Contained(val file: File) : Resolution
        data class Rejected(val lexicalTarget: Path?) : Resolution
        data class Unverifiable(val cause: IOException) : Resolution
    }
    fun resolve(relativePath: String): Resolution
    companion object {
        fun isLexicallyRejected(relativePath: String): Boolean
        fun namesBase(relativePath: String): Boolean
    }
}

fun resolveWithinDirectory(baseDir: File, relativePath: String): File?

sealed interface ProjectNameLookup {
    data class Found(val dir: File) : ProjectNameLookup
    data object NotFound : ProjectNameLookup
    data class Unverifiable(val cause: IOException) : ProjectNameLookup
}

fun File.isProjectCandidateDir(): Boolean
fun lookupValidProjectByName(projectsRoot: File, name: String): ProjectNameLookup
fun projectNamesMatch(a: String, b: String): Boolean
fun isDeepLinkTargetOfOpenProject(openProjectPath: String, projectName: String, projectsRoot: File): Boolean
fun deepLinkTargetOfOpenProjectOrNull(openProjectPath: String, projectName: String, projectsRoot: File): Boolean?
fun deepLinkTargetOfOpenProjectWithoutIo(openProjectPath: String, projectName: String, projectsRoot: File): Boolean?
fun isValidProjectDirectory(selectedDir: File): Boolean
```

**设计说明（建议）**

- `DeepLinkRequest.parse(uri)` 保留 `Uri` 入口以兼容 `DeepLinkActivity`；内部把 `(scheme, host, path, pathSegments)` 提取为可纯 JVM 测试的 `parseParts(...)`（或 `parseRaw(scheme, host, path, segments)`），避免 `core/app` 单测必须依赖 Robolectric 的 `android.net.Uri`。
- `DeepLinkRequest` 常量使用 `com.tom.rv2ide.*` 前缀（ACS 代码命名空间）；不沿用 CoGo 的 `org.appdevforall.*`，无需迁移。
- `PendingDeepLinkOpen` 用 `object`；`arm`/`drainArmedBy` 与 CoGo 一致；`@VisibleForTesting internal fun reset()` 供单测隔离。
- `DeepLinkMetricsSink` 默认 `LoggerFactory.getLogger("DeepLink")`；`DeepLinkMetric.asLogLine()` 只输出 `depth/outcome/selector/project_hash/timestamp`，**绝不**输出文件路径或原始项目名。
- `ProjectValidations` 放 `core/common` 后，`MainFragment.isValidAndroidProject` 改为调用 `isValidProjectDirectory`（行为等价，保留 ACS 的 ESP32/STM32/Flutter/RN/CMP 分支）。
- `projectsRoot()` 帮助函数：`Environment.PROJECTS_DIR ?: File(FileUtil.getExternalStorageDir(), Environment.PROJECTS_FOLDER)`（ACS `Environment.init` 同步调用，运行时通常非空；回退用于测试/异常启动）。

### 4.3 ACS 的 host / scheme / 路径与 Manifest

**建议：链接契约**

| 项 | 取值 |
|---|---|
| 规范 scheme | `https` |
| 规范 host | `android-acs.dev`（主）与 `www.android-acs.dev`（同义）；**域名是部署前提**，见 §7 |
| 路径前缀 | `/device/open/project/` |
| 完整形态 | `https://android-acs.dev/device/open/project/{project}[/file/{path}[/line/{n}[/column/{n}]]]` |
| 自定义 scheme 回退 | `acs://open/project/{project}[/file/...]`（`host` 为空或任意；`parse` 只校验 scheme 与 path 前缀 `/open/project/`） |
| 通配符 | `{project}` 可为 `<*>`（URL 中 `%3C%2A%3E`） |
| 生成链接 | `buildUrl` 只输出规范 HTTPS；`CreateLinkAction` 只用 `buildUrl`；永不写出通配符 |
| 额外接受 | `parse` 接受 `https`（host ∈ HOSTS + 前缀 `/device/open/project/`）或 `acs`（前缀 `/open/project/`）；其余 scheme/host/path 一律 null |

**建议：Manifest（`core/app/src/main/AndroidManifest.xml`）**

```xml
<activity
  android:name=".activities.DeepLinkActivity"
  android:exported="true"
  android:excludeFromRecents="true"
  android:noHistory="true"
  android:taskAffinity=""
  android:theme="@android:style/Theme.Translucent.NoTitleBar">
  <intent-filter android:autoVerify="true">
    <action android:name="android.intent.action.VIEW" />
    <category android:name="android.intent.category.DEFAULT" />
    <category android:name="android.intent.category.BROWSABLE" />
    <data android:scheme="https"
          android:host="android-acs.dev"
          android:pathPrefix="/device/open/project/" />
    <data android:scheme="https"
          android:host="www.android-acs.dev"
          android:pathPrefix="/device/open/project/" />
  </intent-filter>
  <!-- 回退：无需域名验证；用于 adb/应用内 WebView/尚未发布 assetlinks 的阶段 -->
  <intent-filter>
    <action android:name="android.intent.action.VIEW" />
    <category android:name="android.intent.category.DEFAULT" />
    <category android:name="android.intent.category.BROWSABLE" />
    <data android:scheme="acs" android:pathPrefix="/open/project/" />
  </intent-filter>
</activity>
```

同时把 `EditorActivityKt` 显式标 `android:exported="false"`（当前无 `exported` 属性；`MainActivity` 已是 false，`:86-89`）。`DeepLinkActivity` 的 `taskAffinity=""` + `excludeFromRecents` 必须成对保留（CoGo `AndroidManifest.xml:105-113` 注释：否则冷启动时蹦床成为任务根，整场 IDE 会话从最近任务消失）。

**App Links 验证（Phase 2 前提）**

- `https://android-acs.dev/.well-known/assetlinks.json` 与 `https://www.android-acs.dev/.well-known/assetlinks.json` 均需 200、`Content-Type: application/json`、无重定向，内容至少包含：
  ```json
  [{
    "relation": ["delegate_permission/common.handle_all_urls"],
    "target": {
      "namespace": "android_app",
      "package_name": "dev.acs.ide",
      "sha256_cert_fingerprints": ["<release cert SHA-256>", "<debug cert SHA-256>"]
    }
  }]
  ```
- 设备验证：`adb shell pm get-app-links dev.acs.ide`、`adb shell cmd package verify-app-links --package dev.acs.ide`（`targetSdk=28` 下 App Links 行为见 §7）。
- 未发布 assetlinks 时：HTTPS 链接仍会进入选择器/可显式 `am start` 打开，且 `acs://` 回退始终可用；Phase 1 验收用 `acs://` 或 `am start` 即可。

### 4.4 ACS 路由状态机（适配多标签/无 Koin/`singleTop`）

**前置判断（`DeepLinkActivity.onCreate`）**

1. `!isIdeSetupComplete()` → Toast `msg_deeplink_setup_incomplete`；`startActivity(SplashActivity, NEW_TASK)`；`finish()`；埋点 `SETUP_INCOMPLETE`。
   - 建议的 `isIdeSetupComplete()`：`isJdkInstalledOnDisk()`（`File(Environment.PREFIX ?: File(Environment.HOME, "usr"), "lib/jvm").list()?.isNotEmpty() == true`，参照 CoGo `SetupState.kt:75-78` 的读盘思路，避免 `IJdkDistributionProvider` 冷启动尚未 load 的竞态）&& `androidSdkHome().exists()` && `PermissionsFragment.areAllPermissionsGranted(this)`。
2. `DeepLinkRequest.parse(intent?.data) == null` → Toast `msg_deeplink_invalid_link`；`finish()`；埋点 `INVALID_LINK`。
3. 埋点 `RECEIVED`。
4. `EditorPresence.getLive() != null` → 目标 `EditorActivityKt`，否则 `MainActivity`；Intent 带 `DeepLinkRequest.EXTRA_KEY`，flags `NEW_TASK | SINGLE_TOP`（不加 `CLEAR_TOP`）；`finish()`。

**ACS 状态表（命名链接 + 通配符）**

| # | 状态 | 触发/入口 | 行为 | 结果 |
|---|---|---|---|---|
| S1 | 未初始化 | `DeepLinkActivity` | Toast + `SplashActivity`（NEW_TASK）+ finish；埋点 `SETUP_INCOMPLETE` | 丢弃链接 |
| S2 | URI 非法 | `DeepLinkActivity` | Toast + finish；埋点 `INVALID_LINK` | 丢弃 |
| S3 | 无存活编辑器（冷启动/回桌面） | `DeepLinkActivity` → `MainActivity` | `MainActivity.onCreate`/`onNewIntent` → `handleDeepLinkRequest` → IO `resolveDeepLinkProject`：`Found` → `handleOpenProject`（`confirmProjectOpen` 时弹确认框）→ `openProject(root, pendingFileRequest = request.fileRequest)`：`isSessionOpen` ? `switchTo` : `openSession`；`WizardPreferences.addRecentProject`；`hasExplicitProjectNavigation = true`；启动 `EditorActivityKt`（`EXTRA_PROJECT_PATH` + `PendingFileRequest` + `SINGLE_TOP`）→ 编辑器 `onCreate` → 项目就绪后应用文件 | 打开/切换项目并定位文件 |
| S4 | `MainActivity` 已存在，收到回传 | `MainActivity.onNewIntent` | 仅当 `EXTRA_REFORWARDED_DEEP_LINK=true` 且命中 `consumed` 且不在 `unresolved` 时忽略；新点击（无 flag）即使值相等也处理；否则 `handleDeepLinkRequest` | 同 S3 |
| S5 | 存活编辑器，同项目（当前活跃且已就绪） | `EditorActivityKt.onNewIntent` → `switchToProject` 同项目分支 → `navigateWithinOpenProject` | IO `resolveWithinDirectory(projectDir, filePath)?.takeIf { isFile }` → 主线程 `openFileAndSelect(file, Range.pointRange(Position(line, column)))`；非法行列 → 0 + Flashbar；通配符 `viaWildcard` 时可收起底部面板（ACS 无 CoGo 的 LLM 课程面板，可省略） | 打开文件并定位 |
| S6 | 存活编辑器，同项目，同步中（`session.workspace == null` 或 `editorViewModel.isInitializing`） | 同上 | `armPendingFileRequest(intent, fileRequest)`；`postProjectInit(true)` 时 drain 并应用；失败也 drain；`alreadySynced` 的 `finishProjectSwitch` 后也 drain | 同步完成后定位 |
| S7 | 存活编辑器，目标项目已打开但非活跃标签 | `onNewIntent` → `switchToProject` 分支“已开标签” | 调 `switchProjectTab(targetPath)`（内部 `doCloseAll` 可能弹未保存确认；用户取消则中止，不切会话、不应用文件并给出提示）；切换完成（`finishProjectSwitch` 或 `postProjectInit`）后应用 `fileRequest` | 切标签并定位 |
| S8 | 存活编辑器，目标项目未打开 | `onNewIntent` → `switchToProject` 分支“新项目” | `openSession(targetPath)`（若已有 3 个会话，`ProjectSessionRegistry.activate` 按 LRU 淘汰非活跃会话；记录日志/可选提示）；`switchProjectTab` 流程；就绪后应用文件 | 新标签并定位 |
| S9 | 存活编辑器，finishing / 项目路径空 / `contentOrNull == null` | `switchToProject` 分支 1/2 | `PendingDeepLinkOpen.arm(handoffOwner, DeepLinkOpenRequest(targetPath, fileRequest, previousProjectPath))`；分支 2 `finish()`；`EditorHandlerActivity.onDestroy` 调 `drainArmedBy(owner)` → 启动 `EditorActivityKt` 带 `EXTRA_PROJECT_PATH`、`EXTRA_PREVIOUS_PROJECT_PATH`、`PendingFileRequest`、`NEW_TASK` | 旧实例销毁后新实例打开 |
| S10 | 存活判断过期，系统新建 `EditorActivityKt` 实例 | `BaseEditorActivity.onCreate` | 先 restore consumed；读 `DeepLinkRequest` extra（`takeUnless consumed`）；项目路径优先级 `EXTRA_PROJECT_PATH` > `KEY_PROJECT_PATH`；若 `projectDirOrNull == null` 或 `!isDeepLinkTargetOfOpenProject(openPath, target, projectsRoot())` → 回 `MainActivity`（带 `DeepLinkRequest` + `EXTRA_REFORWARDED_DEEP_LINK` + `CLEAR_TOP|SINGLE_TOP`）并 finish；否则 `armPendingFileRequest(intent, fileRequest)` + `consumed.add` + `removeExtra` | 回退或就地应用 |
| S11 | 进程死亡后重建（`MainActivity`/编辑器） | `onCreate` | restore consumed 集合（`onSaveInstanceState` 持久化）；启动 Intent 重投递的请求若在 consumed 中则跳过；`PendingDeepLinkOpen` 为进程内存，重建后为 null（不会误触发） | 不重复导航 |
| S12 | 两个链接重叠 | `latestDeepLinkRequest` 引用比较 | 旧解析结果丢弃（IO 回调后比对 `latest === request`）；旧请求不写 consumed | 后到者生效 |
| S13 | 命名项目不存在 | `resolveDeepLinkProject` | `NotFound`：Flashbar `msg_deeplink_project_not_found` + 埋点；记 `consumed` + `unresolved`；`Unverifiable`：`msg_deeplink_scan_failed` + 埋点，不记 consumed | 不存在/不可判定分别处理 |
| S14 | 通配符，无存活编辑器 | `MainActivity.handleDeepLinkRequest` / `resolveDeepLinkProject` | `NoProjectOpen`：Flashbar `msg_deeplink_no_project_open`；不打开任何项目 | 无操作 |
| S15 | 通配符，存活编辑器，当前项目就绪 | `EditorHandlerActivity.onNewIntent` → `openInCurrentProject` | 不调用 `switchToProject`、不切换会话；直接 `navigateWithinOpenProject(fileRequest)` | 当前项目内定位 |
| S16 | 通配符，编辑器 finishing/路径空/绑定空 | `openInCurrentProject` | Flashbar `msg_deeplink_no_project_open`；埋点 `NO_PROJECT_OPEN`；不 finish | 无操作 |
| S17 | 通配符，项目关闭对话框显示中 | `onNewIntent`/`openInCurrentProject` | 拒绝（`msg_project_close_in_progress`）；不继承挂起切换的文件请求；不 arm | 拒绝并提示 |
| S18 | 同项目，项目关闭/切换对话框显示中 | `navigateWithinOpenProject` | 拒绝并提示；仅当 intent 上挂的是本次请求时 drain 掉它，不动更早的待应用请求 | 拒绝并提示 |
| S19 | 命名项目，用户拒绝 `confirmProjectOpen` | `askProjectOpenPermission` 否定按钮 | `consumed.add(request)`；不打开项目 | 留在当前界面 |
| S20 | 命名项目，确认框被新请求取代 | `askProjectOpenPermission` 被调用且旧框显示中 | 旧请求记 `consumed`（防重建后重现）；新框显示 | 后到者优先 |
| S21 | 同一链接在失败后再次点击 | `onNewIntent` / `handleDeepLinkRequest` | 新点击（非回传）不因值相等被吞；`unresolved` 中的请求在回传门禁中放行重试；成功后 `unresolved.remove` | 可重试 |
| S22 | 多个链接并发导致文件定位竞争 | `applyDeepLinkFileRequest` | 主线程读 `projectDirPath`，IO 返回后检查项目未变、未 finishing/destroyed；否则放弃 | 不串项目 |
| S23 | 会话上限已满（3） | `openSession` | `ProjectSessionRegistry.activate` 淘汰 LRU 非活跃会话；不弹确认（与从项目列表打开一致） | 新标签打开，旧非活跃会话被关闭 |
| S24 | 文件不存在/路径穿越 | `applyDeepLinkFileRequest` | `resolveWithinDirectory` 返回 null 或非 `isFile` → Flashbar 文件不存在（通配符带项目名）；不打开 | 拒绝 |
| S25 | 行列非法（`abc`/`0`/`-1`/悬空关键字） | `applyDeepLinkFileRequest` | 文件仍打开在 `Position(0,0)`；最多一条 Flashbar 报非法行或列 | 打开文件头 |
| S26 | 编辑器 `onDestroy` 交接 | `EditorHandlerActivity.onDestroy` | 仅 `drainArmedBy(handoffOwner)` 非空时启动新 `EditorActivityKt`；owner 不匹配则什么都不做 | 一次性交接 |

**关键差异（设计建议）**

- **不照搬 CoGo 的“不同项目 → confirmProjectClose 关闭再重开”**：ACS 是多标签，S7/S8 直接切/开标签。CoGo 的 `confirmProjectClose` 并发守卫在 ACS 映射为两点：(a) `ProjectHandlerActivity.confirmProjectClose` 增加 `projectCloseInProgress` 标志（对话框显示期间深链到达 → 拒绝并提示）；(b) 深链切换期间用 `isSwitchingProjectTab` / `deepLinkSwitchInProgress` 防止多个切换重叠，后到请求按 `latestDeepLinkRequest` 取代（S12）。
- **`singleTop` 差异**：ACS `EditorActivityKt` 是 `singleTop`（`AndroidManifest.xml:92`），当编辑器不是任务栈顶（例如上面叠了一个 `MainActivity` 实例）时，`DeepLinkActivity` 的 `NEW_TASK|SINGLE_TOP` 会新建一个编辑器实例而不是走 `onNewIntent`。CoGo 已在 `BaseEditorActivity.onCreate` 处理了“存活判断过期/新建实例”的情况（S10），ACS 必须同样实现；不改成 `singleTask`（会改变现有任务栈行为，风险更大）。
- **`PendingDeepLinkOpen` 使用场景收窄**：ACS 只在 S9（finishing/空路径/绑定空）与 S26 使用；正常跨项目切换不经过它。`bookkeepingAlreadyRecorded`/`previousProjectPath` 仍保留：`previousProjectPath` 用于判断是否同一项目；`bookkeepingAlreadyRecorded` 用于 `MainActivity` 打开路径已记过 recent 的场景。
- **通配符**：与 CoGo 一致，`<*>` 只对“当前存活编辑器”生效；没有编辑器时即便 `ProjectManagerImpl` 有活跃会话也不自动打开（保持 CoGo 语义，避免链接在无 UI 时隐式打开项目）。[未决] 是否改为“有活跃会话则打开编辑器”可在 Phase 2 评估。

### 4.5 ACS 接入点（精确到文件/方法）

| 接入点 | 具体改动（建议） |
|---|---|
| `core/app/.../activities/DeepLinkActivity.kt`（新） | 参照 CoGo `DeepLinkActivity.kt:47-138`；无 UI；`Theme.Translucent.NoTitleBar`；setup gate → parse → 埋点 → `EditorPresence.getLive()` 选目标 → `startActivity(NEW_TASK|SINGLE_TOP)` → `finish()` |
| `MainActivity.kt` | 字段：`consumedDeepLinkRequests`、`unresolvedDeepLinkRequests`、`latestDeepLinkRequest`。`onCreate`：restore 集合；若启动 Intent 带 `DeepLinkRequest` 且未消费 → `handleDeepLinkRequest`，否则保留现有 `openLastProject`（注意更新检查回调 `hasExplicitProjectNavigation`）。新增 `onNewIntent`（`setIntent` + 回传门禁 + `handleDeepLinkRequest`）。新增 `handleDeepLinkRequest`（IO 解析；`Found` → `handleOpenProject`；`NotFound`/`Unverifiable` 消息与埋点；consumed/unresolved 记录规则同 CoGo `MainActivity.kt:750-814`）。新增 `handleOpenProject`（`confirmProjectOpen` → 复用/扩展 `askProjectOpenPermission`；否则 `consumed.add` + `openProject`）。`openProject(root, pendingFileRequest = null)`：在现有会话逻辑后，Intent 加 `PendingFileRequest.EXTRA_KEY`；深链路径调用 `WizardPreferences.addRecentProject(this, root.absolutePath)`；保持 `viewModel.hasExplicitProjectNavigation = true`（现有 `openProject` 已置位 `:363`）。`onSaveInstanceState`：持久化两个集合（键名如 `consumedDeepLinkRequests` / `unresolvedDeepLinkRequests`）。 |
| `BaseEditorActivity.kt` | 新增 `consumedDeepLinkRequests`/`consumedFileRequests` 与 `armPendingFileRequest`/`drainPendingFileRequest`（照 CoGo `BaseEditorActivity.kt:313-353`）。`onCreate`：在 `ProjectHandlerActivity.onCreate` 之后、读取项目路径前 restore 集合；读取 `DeepLinkRequest` extra（`takeUnless consumed`）；保持现有 `intentProjectPath`/`savedProjectPath` 逻辑；若深链存在且（当前项目为空或 `!isDeepLinkTargetOfOpenProject(openPath, target, projectsRoot())`）→ 转发 `MainActivity`（`DeepLinkRequest` + `EXTRA_REFORWARDED_DEEP_LINK` + `CLEAR_TOP|SINGLE_TOP`）并 `finish()`；否则 `armPendingFileRequest(intent, fileRequest)` + `consumed.add` + `removeExtra`。`onSaveInstanceState`：持久化两个集合。`onNewIntent`：保留 `EXTRA_PROJECT_PATH` → `switchProjectTab`；若带 `DeepLinkRequest` extra 则调用新增的 `protected open fun handleDeepLinkNewIntent(intent): Boolean`（由 `EditorHandlerActivity` 实现），或直接在基类调用 `EditorHandlerActivity` 路由钩子。可见性：`switchProjectTab`、`applyProjectSwitch`、`finishProjectSwitch`、`isSwitchingProjectTab` 改为 `protected` 或提供 `protected fun switchProjectForDeepLink(path, onReady)`。 |
| `EditorHandlerActivity.kt` | 新增：`onNewIntent` 深链路由（或 override `handleDeepLinkNewIntent`）：读请求、计算 `isProjectSwitchIntent`、捕获/恢复 `pendingFileRequestBeforeSwitch` 与 `stayingProjectPathBeforeSwitch`、`setIntent`、`consumed.add` + `removeExtra`、`latestDeepLinkRequest`、通配符分支、IO `resolveDeepLinkProject` 分支。新增 `switchToProject` 的 ACS 版四分支：finishing / 路径空或绑定空 → `PendingDeepLinkOpen.arm(handoffOwner, ...)` + finish；同项目 → `navigateWithinOpenProject`；已打开标签 → `switchProjectTab`（等待完成）；未打开 → `openSession` + `switchProjectTab`。新增 `navigateWithinOpenProject`：判断 `session.workspace != null` 或 `editorViewModel.isInitializing`；关闭对话框/切换中 → 拒绝；已就绪 → `applyDeepLinkFileRequest` + `drainPendingFileRequest`；同步中 → `armPendingFileRequest`。新增 `applyDeepLinkFileRequest`（IO `resolveWithinDirectory(projectDir, filePath)?.takeIf { it.isFile }`；主线程校验；`zeroBasedOrInvalid`；`openFileAndSelect(file, Range.pointRange(Position(line, column)))`）。新增 `postProjectInit` override：`val req = drainPendingFileRequest() ?: return; if (isSuccessful) applyDeepLinkFileRequest(req)`。新增 `onDestroy` override：`super.onDestroy()` 后 `pendingDeepLinkOpen.drainArmedBy(handoffOwner)?.let(::performPendingDeepLinkOpen)`。`onResume`：`EditorPresence.set(this)`。新增 `performPendingDeepLinkOpen`：启动 `EditorActivityKt` 带 `EXTRA_PROJECT_PATH`、`EXTRA_PREVIOUS_PROJECT_PATH`、`PendingFileRequest`、`NEW_TASK`。在 `finishProjectSwitch` / `onProjectSwitched` 后调用 `drainPendingFileRequest()` 并应用（若该路径未经过 `postProjectInit`）。 |
| `ProjectHandlerActivity.kt` | `confirmProjectClose`（`:1048-1058`）：增加 `projectCloseInProgress`（显示前 true、回答/取消后 false）；深链路由检查该标志并拒绝（提示 `msg_project_close_in_progress`）。`initializeProject`（`:369-505`）：所有提前 `return`（`:372,377,382,390,398`）前调用 `(this as? EditorHandlerActivity)?.drainPendingDeepLinkFileRequest()`（drain 不应用，失败丢弃，避免挂起请求在之后某次成功同步时误触发）。`postProjectInit` 保持 `protected open`；`closeProject` 不需要改（交接由 `onDestroy` 驱动）。 |
| `EditorActivityActions.kt` | 在 `EDITOR_FILE_TABS` 注册 `CreateLinkAction(context, order++)`（`:109-111` 附近）。 |
| `utils/EditorPresence.kt`（新） | `@Volatile WeakReference<EditorHandlerActivity>`；`set(activity)`、`clear(activity)`、`getLive()`（`!isFinishing && !isDestroyed`）；在 `EditorHandlerActivity.onCreate`（`:113` 附近）与 `onResume`（`:176`）调用；`preDestroy`（`:98-100`）清除。也可给现有 `EditorSessionRegistry` 增加 `getLive()` 并重申（但包位于 `artificial.agent`，建议新建中立对象）。 |
| `utils/EditorActivityActions` / `FileTabAction` | `CreateLinkAction : FileTabAction`，`id = "ide.editor.fileTab.createLink"`；`prepare` 用 `data.getActivity()` 与 `urlFor` 隐藏不可链接状态；`doAction` 写剪贴板 + `flashSuccess`/`flashError`。 |
| `AndroidManifest.xml` | 新增 `DeepLinkActivity` + intent-filter（§4.3）；`EditorActivityKt` 显式 `exported="false"`。 |
| `core/resources/src/main/res/values/strings.xml` | 新增文案（§4.7）。 |
| `MainFragment.kt` | `isValidAndroidProject`（`:773-801`）改为委托 `isValidProjectDirectory`（共享判据），避免深链与项目列表判定漂移。 |

### 4.6 关键流程（时序）

**A. 冷启动打开命名项目 + 文件行**

1. 外部 `ACTION_VIEW` → `DeepLinkActivity`（导出、透明、独立 task）→ setup 通过 → `parse` 成功 → 记 `RECEIVED` → `EditorPresence.getLive() == null` → 启动 `MainActivity`（`DeepLinkRequest` extra，`NEW_TASK|SINGLE_TOP`）→ `finish()`。
2. `MainActivity.onCreate`：restore consumed；启动 Intent 有 `DeepLinkRequest` 且未消费 → `handleDeepLinkRequest`；若 `confirmProjectOpen` 开 → 确认框（确认/拒绝都记 consumed）。
3. IO 线程 `resolveDeepLinkProject(projectsRoot(), name)`：`lookupValidProjectByName`（NFC/NFD、`ContainedPathResolver`、`isValidProjectDirectory`）→ `Found(dir)`。
4. 主线程 `handleOpenProject` → `openProject(dir, request.fileRequest)`：`viewModel.hasExplicitProjectNavigation = true`；`WizardPreferences.addRecentProject`；`isSessionOpen ? switchTo : openSession`；启动 `EditorActivityKt`（`EXTRA_PROJECT_PATH`、`PendingFileRequest`、`SINGLE_TOP`）。
5. `EditorActivityKt.onCreate`：`BaseEditorActivity.onCreate` 读 `EXTRA_PROJECT_PATH` → `openProjectSession`；`ProjectHandlerActivity.onCreate` 设置 `shouldInitialize`；`ProjectHandlerActivity.initializeProject` 发起同步。
6. 同步成功 → `onProjectInitialized` → `postProjectInit(true)` → `drainPendingFileRequest()` → `applyDeepLinkFileRequest`：IO `resolveWithinDirectory(projectDir, filePath)?.takeIf { it.isFile }` → 主线程 `zeroBasedOrInvalid` → `openFileAndSelect(file, Range.pointRange(Position(line, column)))`。
7. 失败路径：解析 `NotFound` → Flashbar + consumed/unresolved；`Unverifiable` → Flashbar + 不记 consumed；文件不存在/越界 → Flashbar；行列非法 → 打开在 (0,0) + Flashbar。

**B. 存活编辑器同项目（含同步中）**

1. `DeepLinkActivity` 发现 `EditorPresence.getLive() != null` → 启动 `EditorActivityKt`（`DeepLinkRequest` extra）。
2. 若编辑器在栈顶：`EditorActivityKt.onNewIntent`（`BaseEditorActivity.onNewIntent` → 深链钩子）→ 读请求 → `consumed.add` + `removeExtra` → `latestDeepLinkRequest = request`。
3. 同项目且 `session.workspace != null` 且非同步中 → `applyDeepLinkFileRequest` 直接打开并定位。
4. 同步中 → `armPendingFileRequest(intent, fileRequest)`，`postProjectInit(true)` 时应用；`postProjectInit(false)` 也 drain。
5. 若编辑器不在栈顶（`singleTop` 不命中）→ 新 `EditorActivityKt` 实例走 `onCreate` 的 S10：同项目 → arm pending file + consume；不同项目 → 回 `MainActivity`。

**C. 跨项目（多标签）**

1. `EditorHandlerActivity.onNewIntent`：`isProjectSwitchIntent` 为真；捕获 `pendingFileRequestBeforeSwitch` / `stayingProjectPathBeforeSwitch`；`setIntent`。
2. 命名项目 IO 解析 → `Found`。
3. 目标项目：
   - 已打开标签（`ProjectManagerImpl.isSessionOpen(path)`）：调 `switchProjectTab(path)`（`BaseEditorActivity.kt:1641-1683`）；它先 `saveOpenedFiles`，再 `doCloseAll`（有未保存文件时弹 `notifyFilesUnsaved`，用户取消则回调不执行 → 深链中止并丢弃本次请求）；成功后 `applyProjectSwitch` → 已同步则 `finishProjectSwitch` 并应用 pending file，未同步则 `initializeProject` → `postProjectInit` 应用。
   - 未打开：`openSession(path)`（可能触发 LRU 淘汰）再走同一 `switchProjectTab` 流程。
4. 并发：`latestDeepLinkRequest` 取代旧请求；`isSwitchingProjectTab` 期间新请求只更新 `pendingDeepLinkRequest`（last-wins），切换完成后按最新请求处理。

**D. 交接（finishing / 空路径 / 绑定空）**

1. `switchToProject` 命中 finishing 或 `currentProjectPath.isBlank() || contentOrNull == null` → `PendingDeepLinkOpen.arm(handoffOwner, DeepLinkOpenRequest(targetPath, fileRequest, previousProjectPath))`；分支 2 调 `finish()`。
2. `EditorHandlerActivity.onDestroy`（在 `super.onDestroy()` 之后，`isDestroyed` 已为 true）→ `drainArmedBy(handoffOwner)` → `performPendingDeepLinkOpen`：`startActivity(EditorActivityKt)` 带 `EXTRA_PROJECT_PATH`、`EXTRA_PREVIOUS_PROJECT_PATH`、`PendingFileRequest`、`NEW_TASK`。
3. 新实例 `onCreate` 重新 `openSession`/`switchTo`，同步后应用文件；`previousProjectPath` 防止“已在新项目”误判。

**E. 生成链接（`CreateLinkAction`）**

1. 用户长按/再点文件标签 → `BaseEditorActivity.onTabReselected`（`:1246`）`ActionMenuUtils.createMenu(this, tab.view, EDITOR_FILE_TABS, true).show()`。
2. `ActionsRegistry.fillMenu` 调 `CreateLinkAction.prepare(data)`：`FileTabAction.prepare` 检查有打开文件；`data.getActivity()` 为 `EditorHandlerActivity`；`urlFor(activity)` 为空则 `markInvisible()`。
3. `urlFor` → `linkTarget`：`getCurrentEditor()` → `editor.file`；项目目录取 `editorViewModel.projectDir ?: IProjectManager.getInstance().projectDirOrNull`（多标签下优先编辑器自身项目）；`DeepLinkRequest.isLinkableProjectName(projectDir.name)`；`projectRelativePathOrNull`；`linkableProject(projectPath)`（先 `deepLinkTargetOfOpenProjectWithoutIo`，必要时 `actionScope` 后台 canonical）；`editor.cursor.leftLine/leftColumn` → `oneBasedCursorPosition`（+1）；`DeepLinkRequest.buildUrl`。
4. 点击动作 → 重新 `urlFor`（菜单可能已过期）；null → `flashError(msg_deeplink_cannot_create)`；否则 `copyToClipboard(url, label = clipLabel)` + `flashSuccess(msg_deeplink_copied)`。

### 4.7 UI 与文案

- `DeepLinkActivity`：无 `setContentView`；`Theme.Translucent.NoTitleBar`；错误用 `Toast`（蹦床立即 finish，Flashbar 来不及渲染，CoGo `DeepLinkActivity.kt:88-90` 注释）。
- 编辑器/主界面：`flashError`/`flashSuccess`（ACS `FlashbarActivityUtils.kt:78-99`）。
- 确认框：复用 `DialogUtils.newMaterialDialogBuilder`；`askProjectOpenPermission` 扩展为支持深链（确认/拒绝都记 consumed；深链对话框可取代旧对话框，非深链不顶掉深链）。
- 剪贴板标签：`clip_label_deeplink`（Android 13+ 预览标签）。
- 建议新增字符串（`core/resources/src/main/res/values/strings.xml`，文案对齐 CoGo `strings.xml:152-164,322`）：

| key | 文案（建议） |
|---|---|
| `action_create_link` | `Create link` |
| `clip_label_deeplink` | `%1$s link` |
| `msg_deeplink_invalid_link` | `This link could not be opened.` |
| `msg_deeplink_setup_incomplete` | `Finish setting up AndroidIDE-ACS, then open this link again.` |
| `msg_deeplink_project_not_found` | `No project named "%s" was found.` |
| `msg_deeplink_file_not_found` | `File "%s" was not found in the project.` |
| `msg_deeplink_file_not_found_in_project` | `File "%1$s" was not found in project "%2$s".` |
| `msg_deeplink_no_project_open` | `No project is open. Open a project, then try this link again.` |
| `msg_deeplink_invalid_line` | `"%s" is not a valid line number.` |
| `msg_deeplink_invalid_column` | `"%s" is not a valid column number.` |
| `msg_deeplink_no_value` | `(no value given)` |
| `msg_deeplink_scan_failed` | `Could not scan projects for this link.` |
| `msg_deeplink_copied` | `Link copied to the clipboard.` |
| `msg_deeplink_cannot_create` | `Could not create a link for this file.` |
| `msg_project_close_in_progress` | `A project is being closed. Try again in a moment.`（复用/新增） |

### 4.8 存储

- **Intent extras**：`DeepLinkRequest.EXTRA_KEY`、`PendingFileRequest.EXTRA_KEY`、`EXTRA_PROJECT_PATH`（现有 `BaseEditorActivity.EXTRA_PROJECT_PATH`）、新增 `EXTRA_PREVIOUS_PROJECT_PATH`、`EXTRA_REFORWARDED_DEEP_LINK`。全部 `Parcelable`（`kotlin-parcelize` 已在 `core/app/build.gradle.kts:38` 启用）。
- **`savedInstanceState`**：`MainActivity` 存 `consumedDeepLinkRequests` / `unresolvedDeepLinkRequests`；`BaseEditorActivity` 存 `consumedDeepLinkRequests` / `consumedFileRequests`（用 `ArrayList<T>`，与 CoGo `ConsumedRequests.toSavedList()` 对应）。键名自定（如 `"saved_consumedDeepLinkRequests"`）。
- **进程内存**：`PendingDeepLinkOpen`（`@Volatile`）；进程死亡即丢失（正确，因为重建由 Intent/saved state 驱动）。
- **偏好**：`GeneralPreferences.lastOpenedProject` / `recordOpenedProject` / `confirmProjectOpen` / `autoOpenProjects`（现有）；`WizardPreferences` 最近项目（现有）。无新增数据库、无新偏好。
- **`DeepLinkActivity` 不持久化**；其任务属性（`taskAffinity=""`、`noHistory`）确保不污染 Recents。

### 4.9 权限与安全（ACS 设计）

1. **导出面最小化**：只有 `DeepLinkActivity` 导出；`MainActivity` 保持 `exported=false`（`AndroidManifest.xml:86-89`）；`EditorActivityKt` 显式 `exported=false`。测试（`DeepLinkTargetsNotExportedTest` 等价物）断言三者。
2. **入口重新校验**：`DeepLinkRequest.parse` 不信任 Manifest；校验 scheme/host/path 前缀（忽略大小写）、拒绝 `//`、拒绝 `path.length > 512`、拒绝未知 `<...>` selector。
3. **路径包含**：`ContainedPathResolver` 三层（词法、normalize、`toRealPath`）；`resolveWithinDirectory` 只返回 `Contained`；`isFile` 二次确认；`Unverifiable` 不当作“存在”也不当作“遍历”；拒绝 `..`（含中间段）、绝对路径、NUL、`.` 段、`%2e%2e` 解码后的点段。
4. **项目身份**：只接受 `projectsRoot` 的直系子目录；父目录 canonical 比对（防同叶名不同父目录）；NFC/NFD；拒绝隐藏目录/`.`/`..`/分隔符。
5. **通配符边界**：`<*>` 允许任意网页打开当前打开项目中的已存在文件（CoGo 的既定产品边界）；仅读、仅 `openFileAndSelect`，不写盘、不切项目、不执行代码；失败消息显示项目名；`viaWildcard` 标记用于文案与可选的 UI 行为。**建议**：在设置中评估是否提供通配符开关（默认开，见 §7）。
6. **不可伪造的 extra**：`MainActivity`/`EditorActivityKt` 不导出，`DeepLinkRequest`/`PendingFileRequest` 只能由 `DeepLinkActivity`（校验后）或应用内 `CreateLinkAction` 产生；`EXTRA_REFORWARDED_DEEP_LINK` 仅用于回传门禁，不能绕过解析（因为回传路径的请求本身来自已解析的 `DeepLinkRequest`）。
7. **长度/上限**：`MAX_LINK_PATH_LENGTH=512`；`ConsumedRequests` 上限 32 且 pinned；`PendingDeepLinkOpen` 单槽且 owner 校验。
8. **进程死亡**：`ConsumedRequests` 随 `savedInstanceState` 持久化；`intent.removeExtra` 只清当前进程副本，不能单独作为去重依据（CoGo `ConsumedRequests.kt:22-38` 注释）。
9. **`EditorPresence`**：弱引用 + `isFinishing`/`isDestroyed` 过滤，避免向垂死实例交接（CoGo `ActionContextProvider.kt:42-59` 教训）。
10. **assetlinks**：HTTPS App Links 的信任边界是域名与签名证书；`package_name` 必须 `dev.acs.ide`；`sha256_cert_fingerprints` 同时列 release/debug（ACS 本机调试密钥与 CI release 密钥不同，见 CLAUDE.md）。
11. **`AssistantFullscreenActivity` 隔离**：它 `exported=true` 且读取 `ai_prompt`/`ai_autosend`（仅 Debug 生效），不得读取 `DeepLinkRequest.EXTRA_KEY`；新增测试断言其不处理该 extra（或至少代码审查确认）。
12. **无写操作**：Deep Link 不创建/修改/删除文件，不触发构建；只打开已存在文件并定位。

### 4.10 兼容性与迁移

- 无历史 Deep Link，无数据迁移；新增 extra 键使用 `com.tom.rv2ide.` 前缀，不影响旧数据。
- `EditorActivityKt` 保持 `singleTop`（不改 `singleTask`），通过 `onCreate` 回退分支兼容。
- `ProjectSessionRegistry` 现有 `maxSessions=3` 与 LRU 行为不变；深链打开新项目触发 LRU 淘汰与从项目列表打开一致。
- `Environment.init` 在 ACS 是同步的（`BaseApplication.onCreate`，`BaseApplication.java:63`），但仍提供 `projectsRoot()` 回退以兼容单测/异常启动。
- `java.nio.file` 在 minSdk 26 可用（`Path.toRealPath`、`Files.readAttributes`）。
- `ProjectValidations.isValidProjectDirectory` 必须包含 ACS 的 ESP32/STM32/Flutter/RN/CMP 判据，否则这些项目上的深链会“找不到项目”。
- `EditorSessionRegistry` 仍在 `artificial.agent` 包；深链使用新建的中立 `EditorPresence`，不依赖 AI 包。
- 测试依赖：若引入 Robolectric，`gradle/libs.versions.toml:236` 已有 `tests-robolectric = 4.11.1`，需确认离线缓存可用；纯逻辑测试（解析、路径、校验、集合、manifest 前缀）可不依赖 Robolectric。

### 4.11 指标（metrics）

- 新增 `DeepLinkMetrics`（`core/app/.../deeplink/DeepLinkMetrics.kt`）：
  - 枚举：`DeepLinkDepth { UNKNOWN, PROJECT, FILE, LINE, COLUMN }`、`DeepLinkSelector { NAME, CURRENT }`、`DeepLinkOutcome { RECEIVED, SETUP_INCOMPLETE, INVALID_LINK, PROJECT_NOT_FOUND, PROJECT_UNVERIFIABLE, NO_PROJECT_OPEN }`（与 CoGo 一致）。
  - `DeepLinkMetric(depth, outcome, selector, projectNameHash?, timestamp)`；只输出 `project_hash = projectName.hashCode().toLong()`，**不**输出原始项目名或文件路径。
  - `DeepLinkMetricsSink`：默认 `LogDeepLinkMetricsSink`（SLF4J `info` 一行 JSON/键值）；可选实现转发到 `AndroidIDEStats`/`StatUploadWorker`（若产品需要，Phase 3 评估；注意 ACS 统计需用户同意）。
  - 埋点位置与 CoGo 一致：`DeepLinkActivity` 记 `SETUP_INCOMPLETE`/`INVALID_LINK`/`RECEIVED`；`MainActivity` 与 `EditorHandlerActivity` 的解析失败/无项目/通配符无项目处记终态。
  - 可选：`CreateLinkAction` 成功时记 `link_created`（不包含路径）；`DeepLinkActivity` 记 `RECEIVED` 与终态配对，用于观察“接收后静默失败”的缺口。

---

## 5. 分阶段实施计划

> 原则：每个阶段都必须是**可运行闭环**（可编译、可安装、可演示、有测试）；不允许“先搬一半类、没有调用点”的半成品。

### Phase 1 — 首期端到端闭环（必须完整可用）

**范围**

1. `core/common`：`PathTraversal.kt`（`ContainedPathResolver` + `resolveWithinDirectory`）、`ProjectValidations.kt`（`isProjectCandidateDir`、`lookupValidProjectByName`、`projectNamesMatch`、`isDeepLinkTargetOfOpenProject`/`...OrNull`/`...WithoutIo`、`isValidProjectDirectory`；`MainFragment.isValidAndroidProject` 改为委托）。
2. `core/app` `deeplink`：`DeepLinkRequest.kt`（`PendingFileRequest`/`DeepLinkRequest`/`DeepLinkOpenRequest`、`parse`、`buildUrl`、`isLinkableProjectName`、常量）、`ConsumedRequests.kt`、`DeepLinkProjectResolution.kt`。
3. `activities/DeepLinkActivity.kt` + `AndroidManifest.xml` intent-filter（https + `acs://` 回退）+ `isIdeSetupComplete()` 共享函数（`core/app/.../deeplink/SetupGate.kt` 或 `utils`）。
4. `MainActivity`：`onNewIntent`、`handleDeepLinkRequest`、`handleOpenProject`、确认框（扩展 `askProjectOpenPermission`）、`openProject(root, pendingFileRequest)`、`onSaveInstanceState`、`WizardPreferences.addRecentProject`、`hasExplicitProjectNavigation`。
5. `BaseEditorActivity`：consumed 集合、`armPendingFileRequest`/`drainPendingFileRequest`、`onCreate` 深链读取/回退/同项目 arm、`onSaveInstanceState`、`onNewIntent` 深链钩子、`switchProjectTab` 等改为 `protected` 或提供深链入口。
6. `EditorHandlerActivity`：`onNewIntent` 深链路由（同项目、跨标签、新会话、通配符）、`navigateWithinOpenProject`、`applyDeepLinkFileRequest`、`postProjectInit` override、`finishProjectSwitch` 后应用 pending file；`ProjectHandlerActivity.initializeProject` 提前 return drain。
7. `CreateLinkAction.kt` + `EditorActivityActions` 注册 + `strings.xml` 文案；`EditorPresence`（供 `DeepLinkActivity` 判断存活）。
8. 测试：解析/构建、路径、校验、Consumed、Manifest 前缀一致性、目标不导出、`CreateLinkAction` 纯函数、`DeepLinkActivity` 基本路由（若引入 Robolectric；否则用纯逻辑 + 真机）。

**完成态定义（Definition of Done）**

- 在编辑器打开文件，长按/再点文件标签出现“Create link”；点击后剪贴板得到形如 `https://android-acs.dev/device/open/project/<项目>/file/<相对路径>/line/<n>/column/<n>` 的 URL；不可链接状态（项目不在 `projectsRoot`、隐藏/非法名、超长、通配符同名）菜单项隐藏。
- 通过 `adb shell am start -a android.intent.action.VIEW -d "acs://open/project/<项目>/file/<路径>/line/<n>/column/<n>"`（或 HTTPS 链接）可冷启动/切回编辑器打开目标文件并定位到 1-based 行列对应的 0-based 位置。
- 命名项目不存在、文件不存在、路径穿越（`..`/`%2e%2e`/绝对路径/符号链接逃逸）、超长 URL、非法行列均有明确提示且不崩溃。
- 通配符 `<*>` 在当前项目内打开文件；无项目时提示无项目。
- 未完成初始化时链接被引导到 `SplashActivity`。
- 存活编辑器同项目走 `onNewIntent`；不同项目走 `switchProjectTab`/`openSession`（多标签）；`EditorActivityKt` 被新实例创建时 `onCreate` 回退到 `MainActivity`。
- 进程死亡后重投递的启动 Intent 不重复导航（consumed 持久化生效）。
- `./gradlew :core:common:testDebugUnitTest :core:app:testDebugUnitTest --offline` 通过（在 `JAVA_HOME` 按 CLAUDE.md 设置后）；真机（黑鲨 `9c18cb30`）验收通过。

**“禁止半成品”检查清单（Phase 1）**

- [ ] 每个新增类都有生产调用点（无死代码）：`ContainedPathResolver` 被 `resolveWithinDirectory`/`lookupValidProjectByName` 使用；`DeepLinkRequest.parse/buildUrl` 被 `DeepLinkActivity`/`CreateLinkAction` 使用；`ConsumedRequests` 被 `MainActivity`/`BaseEditorActivity` 使用。
- [ ] Manifest `<data>` 的 scheme/host/pathPrefix 与 `DeepLinkRequest` 常量由测试绑定（`DeepLinkManifestPrefixTest` 等价物）。
- [ ] `MainActivity`、`EditorActivityKt` 不可导出；`DeepLinkActivity` 可导出；测试断言。
- [ ] 所有外部输入（project name、file path、line/column）都走解析/校验/`ContainedPathResolver`，没有裸 `File(projectDir, path)`。
- [ ] `buildUrl` 有从字符串回读的往返自校验；永不输出通配符。
- [ ] `CreateLinkAction` 在不可链接状态隐藏而非显示后失败；光标 0-based → 1-based 转换有测试。
- [ ] `postProjectInit` 失败与 `initializeProject` 所有提前 return 都 drain pending file，不遗留会在下次同步误触发的 extra。
- [ ] `EditorActivityKt` 无项目/路径空时不崩（`projectDirOrNull` / `runCatching`），回退 `MainActivity`。
- [ ] 字符串资源齐全（无硬编码英文文案）。
- [ ] 没有修改安装身份/namespace/签名配置；没有引入 Koin/数据库。

### Phase 2 — 健壮性、交接与埋点

**范围**

1. `PendingDeepLinkOpen` + `DeepLinkOpenRequest`（`previousProjectPath`/`bookkeepingAlreadyRecorded`）+ `EditorHandlerActivity.onDestroy` drain + `performPendingDeepLinkOpen`。
2. `confirmProjectClose` 并发守卫（`projectCloseInProgress`）与深链拒绝提示；`isSwitchingProjectTab`/`deepLinkSwitchInProgress` 与 `latestDeepLinkRequest` 取代逻辑；`restoreIntentToStayingProject` 等价物（拒绝/取消切换时恢复原项目 intent 与 pending file）。
3. 通配符边界（关闭对话框、finishing、空路径、绑定空）；`unresolvedDeepLinkRequests` 重试与回传门禁；`EXTRA_REFORWARDED_DEEP_LINK`。
4. `DeepLinkMetrics` + 埋点接入（`DeepLinkActivity`/`MainActivity`/`EditorHandlerActivity`）。
5. 域名与 `assetlinks.json` 发布（若采用 `android-acs.dev`）；设备验证 `pm get-app-links`；必要时调整 HTTPS host 常量与 Manifest。
6. Robolectric 测试（若离线可用）：`DeepLinkActivity` 路由（setup gate/invalid/cold/live）、`DeepLinkTargetsNotExportedTest`、`SameProjectDeepLinkMidSyncTest`、`WildcardDeepLinkEditorTest`、`DeepLinkSetupGateTest` 等价物。
7. 会话上限/LRU 淘汰的日志与（可选）提示；`previousProjectPath` 在 `MainActivity.openProject` 中快照传递。

**完成态定义**

- 所有 CoGo 状态表中的 ACS 场景（S1–S26）有对应实现与测试/真机验证；进程死亡、配置变更、finishing 交接、并发链接、关闭对话框竞争均不丢请求、不重复导航、不崩溃。
- 埋点能区分 `RECEIVED` 与终态（`PROJECT_NOT_FOUND`/`PROJECT_UNVERIFIABLE`/`NO_PROJECT_OPEN`/`SETUP_INCOMPLETE`/`INVALID_LINK`），不包含原始项目名/文件路径。
- 若域名就绪，HTTPS App Links 通过 `autoVerify` 验证；未就绪则 `acs://` 回退验收通过并在文档标注。

**“禁止半成品”检查清单（Phase 2）**

- [ ] `PendingDeepLinkOpen` 只在 `onDestroy`（`super.onDestroy()` 之后）drain，且 owner 匹配；不把 Activity 引用存进进程级对象（只存身份令牌 `Any()`）。
- [ ] `confirmProjectClose` 的对话框/保存失败/取消/配置变更路径都不误触发交接（参考 CoGo `closeDialogAnswered`/`closeCommitted` 语义）。
- [ ] 拒绝/取消切换时恢复原项目状态（intent、全局 active 会话、pending file），不留下“会话指针指向被拒项目”。
- [ ] `consumed` 只在确定性结果（已打开/已拒绝/NotFound/NoProjectOpen）时记录；`Unverifiable` 不记录。
- [ ] `unresolved` 允许同值重试，但成功后必须移除（防回传循环）。
- [ ] 所有埋点字段只含 hash/枚举/时间戳。
- [ ] 无 `CLEAR_TOP` 误清编辑器栈（回退 MainActivity 分支除外，且带 `SINGLE_TOP`）。

### Phase 3 — 体验与扩展（可选）

**范围**

- 文件树动作（在 `EDITOR_FILE_TREE` 增加“Create link”/“Copy link”，复用 `buildUrl`）。
- 设置项：通配符开关（若决定提供）；链接复制后的 Toast/预览体验。
- 统计挂接：`AndroidIDEStats`/`StatUploadWorker` 汇总 deep link 结果（仅聚合，无 PII）。
- 文档：用户可见说明（分享链接/跨设备打开）、`docs/cogo-port/05-deeplinks.md` 更新、ADB 调试命令。
- `EditorSessionRegistry` 迁移到中立包（如 `com.tom.rv2ide.utils`），减少 `artificial.agent` 耦合。

**完成态定义**：扩展功能可用且有测试；不影响 Phase 1/2 的验收路径。

### 阶段依赖

```
Phase 1（模型/路径/入口/路由/生成/测试）
   └──> Phase 2（交接/并发/边界/埋点/assetlinks/Activity 测试）
          └──> Phase 3（文件树/设置/统计/文档/重构）
```

Phase 2 依赖 Phase 1 的 `DeepLinkRequest`/`ConsumedRequests`/`EditorPresence`/`CreateLinkAction`；Phase 3 可选且不阻塞发布。

---

## 6. 测试与验收标准

### 6.1 单元测试（纯 JVM，优先）

| 测试类（建议路径 `core/common/src/test/...` 或 `core/app/src/test/...`） | 用例（对齐 CoGo 测试名/语义） |
|---|---|
| `PathTraversalTest`（core/common） | 相对路径解析、`..` 拒绝（首/中/尾）、空串拒绝、归一化为 base 拒绝、前导 `/`/`\` 拒绝、NUL 拒绝、文件名含 `..` 允许、`%2e%2e` 双编码普通文件名、符号链接内/外、base 不存在/悬空/循环、`Unverifiable`、`isLexicallyRejected`、`namesBase`（28 例，见 CoGo `PathTraversalTest.kt`） |
| `ProjectValidationsTest`（core/common） | 按名解析、未知项目、NFC/NFD、`..` 遍历拒绝、`.` 拒绝、`Found/NotFound/Unverifiable`、`findValidProjectByName`、无 IO 捷径、canonical 变体、通配符目标、`deepLinkTargetOfOpenProjectWithoutIo` 不把通配符当项目名（见 CoGo `ProjectValidationsTest.kt`） |
| `DeepLinkRequestTest`（core/app） | 解析：project/file/line/column、多段文件、关键字同名（project=file/line）、目录名 `line`/`column`、仅 `line/5` 无文件 → 纯项目链接、空路径段、`//`、null/错 scheme/错 host/错前缀、大小写、通配符（`%3C%2A%3E`）、未知 selector、悬空关键字、非法行列保留 raw、`viaWildcard`（对齐 CoGo `DeepLinkRequestTest.kt` 35 例） |
| `DeepLinkBuildUrlTest`（core/app） | 编码（空格、`#`、`?`、NFC/NFD）、目录名 `line`、拒绝 `.`/`..`/空段/绝对路径/列无行/行无文件/<=0/非 linkable 名/超长 512 边界、通配符永不写出、往返自校验（对齐 CoGo `DeepLinkBuildUrlTest.kt` 21 例） |
| `ConsumedRequestsTest`（core/app） | 识别、多请求、保存/恢复、上限 32、pinned 保护、重加刷新位置、remove 清 pin、restore 重新限流（对齐 CoGo `ConsumedRequestsTest.kt` 13 例） |
| `CreateLinkActionTest`（core/app） | `projectRelativePathOrNull`（项目内/根/项目外/目录本身/隐藏文件/无关绝对路径）、`oneBasedCursorPosition`、通配符同名项目无链接、生成链接不含通配符（对齐 CoGo `CreateLinkActionTest.kt` 10 例） |
| `DeepLinkMetricTest`（core/app） | 深度、非数字行仍计 LINE、只带 hash、大小写、无项目无 hash、selector |
| `DeepLinkManifestPrefixTest`（core/app，纯文本读 `AndroidManifest.xml`） | `buildUrl` 输出的 host/scheme/path 与 manifest `<data>` 一致；`acs://` 前缀与常量一致（对齐 CoGo `DeepLinkManifestPrefixTest.kt`） |

**实现建议**：`DeepLinkRequest.parse` 内部拆出 `parseParts(scheme, host, path, segments)` 纯函数，`buildUrl` 内部拆出 `buildUrlString` 纯函数，这样上述测试无需 Robolectric/`android.net.Uri`。若坚持测试 `parse(Uri)` 本身，需引入 Robolectric。

### 6.2 Activity/路由测试（Robolectric 或抽取状态机）

| 测试类 | 用例 |
|---|---|
| `DeepLinkActivityTest` | 未初始化 → `SplashActivity` + finish + `SETUP_INCOMPLETE`；非法 URI → Toast + finish + `INVALID_LINK`；无存活编辑器 → `MainActivity`（extra 正确、flags `NEW_TASK|SINGLE_TOP`）；存活编辑器 → `EditorActivityKt`；`taskAffinity`/`exported` 等 manifest 属性断言 |
| `DeepLinkTargetsNotExportedTest` | `MainActivity`、`EditorActivityKt` `exported=false`；`DeepLinkActivity` `exported=true` |
| `DeepLinkSetupGateTest` | 门禁谓词：无工具链 false；仅磁盘 JDK + SDK + 权限 true；`Environment` 未赋值回退；空 `lib/jvm` false |
| `SameProjectDeepLinkMidSyncTest`（ACS 版） | 同步中同项目请求 arm 到 intent，`postProjectInit(true)` 应用、`postProjectInit(false)` 丢弃；新请求覆盖旧携带值 |
| `WildcardDeepLinkEditorTest`（ACS 版） | 通配符：同步中 arm；无文件无操作；关闭对话框拒绝；finishing/空路径/绑定空报 `NO_PROJECT_OPEN` 且不 finish；不继承切换请求；清除捕获 |
| `DeepLinkHandoffTest`（ACS 版） | finishing/空路径 → arm `PendingDeepLinkOpen`；`onDestroy` 按 owner drain 并启动新 `EditorActivityKt`（带 `EXTRA_PROJECT_PATH`、`EXTRA_PREVIOUS_PROJECT_PATH`、`PendingFileRequest`）；非 owner 不 drain |
| `DeepLinkProcessDeathTest` | `onSaveInstanceState` 后 restore consumed；同一请求再次到达不触发；`unresolved` 可重试 |
| `DeepLinkRouterStateMachineTest`（建议） | 若不想为 Activity 引入 Robolectric，可把路由决策抽成纯 Kotlin `DeepLinkRouter.decide(input): Route`（状态表 S1–S26）做单测 |

### 6.3 真机验收（黑鲨 `9c18cb30`，Android 10/SDK 29）

> 按 CLAUDE.md：UI 操作使用 `.claude/skills/android-ui-test`（uiautomator2），不要手写坐标；`adb` 路径含 `/sdcard` 时设 `MSYS_NO_PATHCONV=1`。

| # | 操作 | 期望 |
|---|---|---|
| 1 | `adb shell am start -a android.intent.action.VIEW -d "acs://open/project/<项目名>"`（冷启动，无存活编辑器） | 进入 `MainActivity` → 打开/切到项目 → 编辑器；无崩溃 |
| 2 | 链接带 `file/<相对路径>/line/<n>/column/<m>` | 打开目标文件，光标在 1-based 行/列对应位置（0-based 行/列 = n-1/m-1） |
| 3 | 编辑器已开项目 A，链接指向 A 的另一文件 | 走 `onNewIntent`，不重建 Activity，文件打开并定位 |
| 4 | 编辑器已开项目 A，链接指向已打开的标签 B | 切到标签 B，打开文件；无关闭项目确认 |
| 5 | 编辑器已开项目 A，链接指向未打开项目 C | 新建标签 C（若已有 3 会话，观察 LRU 淘汰），同步后打开文件 |
| 6 | 链接使用通配符 `project/%3C%2A%3E/file/<路径>`（当前项目打开） | 在当前项目打开文件 |
| 7 | 通配符链接但无项目打开 | Flashbar “No project is open...” |
| 8 | 在编辑器文件标签菜单点 “Create link” | 剪贴板得到规范 HTTPS URL；Toast “Link copied...” |
| 9 | 将剪贴板 URL 交给浏览器/`am start` 打开 | 已安装时进入 ACS（未验证 App Links 时可能先出选择器） |
| 10 | 非法链接（错 host/前缀/超长/`..`/`%2e%2e`/未知 selector） | Toast “This link could not be opened.”，无崩溃、不打开文件 |
| 11 | 链接指向不存在项目 / 不存在文件 / 非法行列 | 对应 Flashbar；非法行列文件仍打开在 (0,0) |
| 12 | 未完成初始化（新装/清数据；或 mock 门禁）点链接 | Toast “Finish setting up...” → `SplashActivity`/Onboarding |
| 13 | 进程死亡：`adb shell am kill dev.acs.ide` 后回到任务 | 不重复导航到旧链接文件；当前状态保持 |
| 14 | 链接到达时项目关闭确认框显示中 | 提示“项目关闭进行中”，不叠框、不切换 |
| 15 | 连续发送两条不同链接 | 后到者生效，前一个慢解析结果不覆盖 |
| 16 | App Links 验证（域名就绪后） | `adb shell pm get-app-links dev.acs.ide` 显示 verified；浏览器点 HTTPS 链接直接进 ACS |

### 6.4 验收总标准

- [ ] Phase 1 完成态全部满足，真机 1–12、15 通过；Phase 2 完成态满足，13、14、16 通过。
- [ ] 单元测试全部通过；Robolectric（若启用）全部通过；无新增 lint 阻断。
- [ ] 未修改安装身份/namespace/签名；未引入 Koin/数据库；未触碰其他模块行为。
- [ ] 文档 §7 的未决项有明确结论或已记录为已知限制。

---

## 7. 风险、取舍与未决问题

### 7.1 风险

1. **域名与 `assetlinks.json`（最高风险）**：ACS 没有自控域名；`https://android-acs.dev` 是建议占位。若域名不可用，HTTPS App Links 无法 `autoVerify`，浏览器点链接可能落到浏览器/选择器。缓解：`acs://` 回退（Phase 1 即可用）、`adb am start` 验收；Phase 2 前确定域名并托管 `assetlinks.json`（含 release 与 debug 证书 SHA-256）。
2. **`EditorActivityKt` 是 `singleTop` 而非 `singleTask`**：编辑器不在栈顶时 `DeepLinkActivity` 的 `SINGLE_TOP` 会新建实例。缓解：`BaseEditorActivity.onCreate` 的 S10 回退/就地应用分支（CoGo 已有先例）；不改 `singleTask` 以免影响现有任务栈与返回行为。风险：可能短暂出现两个编辑器实例（CoGo 注释也承认类似冗余）。
3. **多标签语义差异**：CoGo 的“关闭当前项目再打开目标项目”在 ACS 映射为“切/开标签”；用户可能期望保留当前项目（ACS 默认行为），但也意味着会话上限 3 时新链接可能淘汰另一个非活跃会话且无确认。缓解：与项目列表打开保持一致；日志/可选提示；[未决] 是否在淘汰时弹确认。
4. **无 Koin**：`PendingDeepLinkOpen` 用 `object` 单例，测试隔离需 `reset()`；`@Volatile` 只保证可见性，`arm`/`drain` 的原子性需仔细设计（单线程主线程调用为主；`drainArmedBy` 用 owner 身份校验；必要时加 `@Synchronized`）。
5. **`ProjectHandlerActivity.initializeProject` 的提前 return**：5 处 return 不调 `postProjectInit`；若不在这些路径 drain，pending file 会挂到下一次同步。缓解：Phase 1 清单强制 drain；单测覆盖。
6. **ACS 项目有效性判据**：`MainFragment.isValidAndroidProject` 是 private 且包含 ESP32/STM32/Flutter/RN/CMP；若不提取共享，深链会误报这些项目不存在。缓解：抽取 `isValidProjectDirectory` 并让 `MainFragment` 委托。
7. **测试基础设施**：`core/app` 当前无 Robolectric/MockK；离线构建下新增依赖可能缺缓存。缓解：纯逻辑与 `parseParts` 单测不依赖 Robolectric；Activity 测试在 Phase 2 视缓存情况引入；真机验收兜底。
8. **`EditorSessionRegistry` 包耦合**：位于 `artificial.agent`；新建 `EditorPresence` 避免深链依赖 AI 包；若后续迁移注意引用。
9. **通配符安全边界**：`<*>` 允许任意网页打开当前项目中的文件（CoGo 明确设计为课程内容场景）。缓解：仅只读打开、仅项目内 `isFile`、不写不构建；考虑设置开关。
10. **冷启动门禁**：ACS `Environment.init` 同步（风险低），但 `IJdkDistributionProvider.installedDistributions` 仍是内存态；门禁必须读盘判断 JDK，否则冷启动误判“未初始化”丢弃有效链接（CoGo ADFA-5067 教训）。
11. **`MainActivity` 更新检查竞态**：`tomIDEUpdater.checkForUpdates` 回调可能延迟 `openLastProject`；深链打开必须确保 `hasExplicitProjectNavigation=true`（现有 `openProject` 已置位，深链路径需在解析前/打开时置位，避免回调抢开旧项目）。
12. **Binder 限制**：`MAX_LINK_PATH_LENGTH=512` 可能拒绝极深路径（合理，Linux 单名 255 字节）；`ConsumedRequests` 上限 32 防恶意循环。
13. **配置变更**：ACS `EditorActivityKt` 只声明 `orientation|screenSize`；深色模式/字体缩放会重建，consumed 集合通过 `savedInstanceState` 持久化；`PendingDeepLinkOpen` 在配置变更时 `onDestroy` 可能被调用但 `isFinishing=false`——必须按 owner/`isFinishing` 语义区分，避免误交接（参考 CoGo `EditorHandlerActivity.kt:616-624`）。
14. **`MainActivity` 无 `onNewIntent` 先例**：新增时需注意 `setIntent(intent)`、`hasExplicitProjectNavigation`、`pendingProjectOpen` LiveData 与 `savedInstanceState` 恢复顺序。

### 7.2 取舍

- **不照搬“关闭当前项目”确认流程**：保留 ACS 多标签产品语义，减少破坏性操作；代价是与 CoGo 状态机不是一一对应，需要在 ACS 状态表（S7/S8/S9）单独验收。
- **保留通配符 `<*>`**：为了完整体系闭环（内容/课程链接场景）；代价是安全边界变宽，需文档与测试明确。
- **HTTPS 规范链接 + `acs://` 回退**：兼顾分享场景与无域名阶段的可用性；代价是解析器需接受两种前缀（实现简单）。
- **用 `object` 而非 DI**：符合 ACS 无 Koin 现状；代价是测试需显式 reset/替换。
- **metrics 用日志 sink 而非 Firebase**：符合 ACS 现状与隐私；代价是没有现成聚合看板（Phase 3 可接统计）。
- **不改 `EditorActivityKt` 的 `launchMode`**：降低回归风险；代价是依赖 `onCreate` 回退分支覆盖 `singleTop` 不命中场景。

### 7.3 未决问题（需产品/维护者确认）

1. **正式域名**：`android-acs.dev` 是否可获得并托管 `assetlinks.json`？若不能，是否接受“仅 `acs://` + 未验证 HTTPS”或改用 GitHub Pages（如 `706412584.github.io`，需确认该用户站点可控且不与其它项目冲突）。
2. **通配符开关**：是否提供设置项关闭 `<*>`（默认开）？
3. **会话上限淘汰**：深链打开第 4 个项目触发 LRU 淘汰时是否需要用户确认/提示？
4. **初始化门禁口径**：`isIdeSetupComplete()` 是否包含 `StatPreferences.statConsentDialogShown` 与 CPU ABI 检查（`OnboardingActivity.isSetupCompleted` 含这两项，CoGo 的门禁不含）？建议只含“JDK on disk + SDK + 权限”，其余交给 `SplashActivity`/`OnboardingActivity`；需确认。
5. **`bookkeepingAlreadyRecorded` 的 ACS 对应**：ACS 的记录由 `ProjectHandlerActivity.initialSetup`（`GeneralPreferences.recordOpenedProject`）与 `MainFragment`/`MainActivity` 的 `WizardPreferences.addRecentProject` 分散完成；深链路径是否需要单独去重（避免重复 recent）需在实现时核对调用链。
6. **`acs://` 是否进入正式产品**：若仅用于测试，可在 Phase 2 移除 manifest 中的自定义 scheme filter，仅保留 HTTPS。
7. **链接指向 `projectsRoot` 之外的项目**：CoGo 不支持按名链接（只能通配符）；ACS 是否接受同样限制？（建议接受，保持安全边界。）

---

## 8. 源码索引

### 8.1 CoGo（相对 `D:/android/projecet_iade/CodeOnTheGo/`）

| 路径 | 关键行/内容 |
|---|---|
| `app/src/main/AndroidManifest.xml` | `DeepLinkActivity` 114-134；`MainActivity` 100-104；`EditorActivityKt` 135-139 |
| `app/src/main/java/org/appdevforall/codeonthego/activities/DeepLinkActivity.kt` | 47（类）、63-81（setup gate）、83-93（parse/非法）、98-105（RECEIVED）、112-117（目标选择）、119-136（启动/flags/finish） |
| `app/src/main/java/org/appdevforall/codeonthego/models/DeepLinkRequest.kt` | 40-50（PendingFileRequest）、64-71（DeepLinkRequest）、80（WILDCARD）、110（512）、128-129（PATH_SEGMENTS/PREFIX）、152-166（peelTrailingKeyword）、181-283（parse）、305-310（isLinkableProjectName）、343-453（buildUrl）、462-486（DeepLinkOpenRequest） |
| `app/src/main/java/org/appdevforall/codeonthego/models/EditorIntentExtras.kt` | 30-56（EXTRA_PROJECT_PATH/PREVIOUS_PROJECT_PATH/REFORWARDED_DEEP_LINK/HAS_TEMPLATE_ISSUES） |
| `app/src/main/java/org/appdevforall/codeonthego/deeplink/ConsumedRequests.kt` | 39-131（pinned/上限 32/restore/evict） |
| `app/src/main/java/org/appdevforall/codeonthego/deeplink/PendingDeepLinkOpen.kt` | 34-75（arm/drainArmedBy） |
| `app/src/main/java/org/appdevforall/codeonthego/utils/DeepLinkProjectResolution.kt` | 37-54（Lookup）、65-110（resolve）、112-118（flashOnMain） |
| `app/src/main/java/org/appdevforall/codeonthego/utils/ProjectValidations.kt` | 11（candidate）、36-51（ProjectNameLookup）、66-110（lookupValidProjectByName）、124-130（projectNamesMatch）、148-175（isDeepLinkTargetOfOpenProject）、188-201（OrNull）、212-230（WithoutIo）、235-245（isValidProjectDirectory） |
| `common/src/main/java/org/appdevforall/codeonthego/utils/PathTraversal.kt` | 70-279（ContainedPathResolver）、119-138（lexicalResolve）、146-244（resolve）、259-265（isLexicallyRejected）、276-277（namesBase）、291-294（resolveWithinDirectory） |
| `app/src/main/java/org/appdevforall/codeonthego/actions/file/CreateLinkAction.kt` | 50-82（id/缓存）、98-170（linkableProject）、187-213（prepare）、215-230（doAction）、254-265（urlFor）、289-335（linkTarget）、348-357（projectRelativePathOrNull）、368-371（oneBasedCursorPosition） |
| `app/src/main/java/org/appdevforall/codeonthego/activities/editor/BaseEditorActivity.kt` | 313-353（consumed/arm/drain）、565（KEY 常量）、832-934（onCreate）、1327-1329（onSaveInstanceState） |
| `app/src/main/java/org/appdevforall/codeonthego/activities/editor/EditorHandlerActivity.kt` | 546-589（perform/drain handoff）、591-663（onDestroy）、665-674（onResume）、2677-2740（守卫字段/latest）、2753-2810（decline/restore）、2812-3038（confirmProjectClose）、3040-3211（onNewIntent）、3223-3233（openInCurrentProject）、3235-3257（postProjectInit）、3264-3292（handlePlainProjectSwitch）、3306-3378（switchToProject）、3386-3429（navigateWithinOpenProject）、3441-3512（applyDeepLinkFileRequest）、3520-3524（zeroBasedOrInvalid） |
| `app/src/main/java/org/appdevforall/codeonthego/activities/MainActivity.kt` | 137-169（字段）、206-237（onCreate）、569-588（handleOpenProject）、596-655（askProjectOpenPermission）、657-690（openProject）、714-733（onNewIntent）、750-814（handleDeepLinkRequest）、828-832（onSaveInstanceState） |
| `app/src/main/java/org/appdevforall/codeonthego/activities/SetupState.kt` | 53-56（isIdeSetupComplete）、75-120（路径回退） |
| `app/src/main/java/org/appdevforall/codeonthego/api/ActionContextProvider.kt` | 10-60（getActivity/getLiveActivity） |
| `app/src/main/java/org/appdevforall/codeonthego/analytics/DeepLinkMetric.kt` | 27-119 |
| `app/src/main/java/org/appdevforall/codeonthego/di/AppModule.kt` | 97（PendingDeepLinkOpen single） |
| `resources/src/main/res/values/strings.xml` | 152-164、322 |
| 测试 | `app/src/test/java/org/appdevforall/codeonthego/models/DeepLinkRequestTest.kt`、`DeepLinkBuildUrlTest.kt`、`DeepLinkManifestPrefixTest.kt`；`deeplink/ConsumedRequestsTest.kt`；`activities/DeepLinkSetupGateTest.kt`、`DeepLinkTargetsNotExportedTest.kt`；`activities/editor/SameProjectDeepLinkMidSyncTest.kt`、`WildcardDeepLinkEditorTest.kt`；`actions/file/CreateLinkActionTest.kt`；`analytics/DeepLinkMetricTest.kt`；`utils/ProjectValidationsTest.kt`；`common/src/test/.../PathTraversalTest.kt` |

### 8.2 ACS（相对 `D:/android/projecet_iade/android-acs/`）

| 路径 | 关键行/内容 |
|---|---|
| `core/app/src/main/AndroidManifest.xml` | 74-93（Splash/Onboarding/Main/EditorActivityKt；EditorActivityKt `singleTop` 90-93；Main `exported=false` 86-89）；112-117（AssistantFullscreenActivity exported） |
| `core/app/src/main/java/com/tom/rv2ide/activities/MainActivity.kt` | 102-169（onCreate/updater/pendingProjectOpen）、300-337（openLastProject/tryOpenLastProject）、339-349（askProjectOpenPermission）、362-377（openProject） |
| `core/app/src/main/java/com/tom/rv2ide/viewmodel/MainViewModel.kt` | 80-81（pendingProjectOpen/hasExplicitProjectNavigation） |
| `core/app/src/main/java/com/tom/rv2ide/activities/editor/BaseEditorActivity.kt` | 248-263（返回键）、764-783（onCreate 项目路径）、1122-1131（onNewIntent → switchProjectTab）、1207-1216（onSaveInstanceState）、1246（onTabReselected 文件标签菜单）、1608-1614（openProjectSession）、1625-1632（isDisplayingProject）、1641-1683（switchProjectTab）、1685-1755（applyProjectSwitch）、1763-1800（finishProjectSwitch）、189/1671（isSwitchingProjectTab）、1937+（closeProjectTab） |
| `core/app/src/main/java/com/tom/rv2ide/activities/editor/ProjectHandlerActivity.kt` | 130-153（onCreate）、168-182（onPause 销毁全部会话）、185-260（preDestroy）、369-505（initializeProject 与提前 return 372/377/382/390/398）、605-758（onProjectInitialized）、821-847（postProjectInit）、995-997（initialSetup recordOpenedProject）、1019-1046（closeProject）、1048-1058（confirmProjectClose） |
| `core/app/src/main/java/com/tom/rv2ide/activities/editor/EditorHandlerActivity.kt` | 78（类）、98-100（preDestroy/unbind）、113（bind）、166/176（onPause/onResume）、192-215（onProjectSwitched/restoreOpenedFilesForCurrentProject）、328-352（getCurrentEditor/openFileAndSelect）、354-390（openFile）、660-692（closeAll） |
| `core/app/src/main/java/com/tom/rv2ide/activities/editor/EditorActivityKt.kt` | 23（`class EditorActivityKt : EditorHandlerActivity()`） |
| `core/app/src/main/java/com/tom/rv2ide/artificial/agent/EditorSessionRegistry.kt` | 对象、`bind/unbind/get()`（`isDestroyed` 检查） |
| `core/projects/src/main/java/com/tom/rv2ide/projects/ProjectSessionRegistry.kt` | 43-170（sessions/order/keyOf/activate/switchTo/close） |
| `core/projects/src/main/java/com/tom/rv2ide/projects/internal/ProjectManagerImpl.kt` | 84（sessions）、136-165（openSession/switchTo/isSessionOpen/activeSession/allSessions）、246-278（destroy/closeSession）、522（DEFAULT_MAX_SESSIONS=3）、527（getInstance） |
| `core/projects/src/main/java/com/tom/rv2ide/projects/ProjectSession.kt` | 38-72（workspace/projectInitialized/cachedInitResult/clear） |
| `core/app/src/main/java/com/tom/rv2ide/activities/editor/EditorTabsViewModel.kt` | 项目标签 StateFlow/open/switchTo/close |
| `core/app/src/main/java/com/tom/rv2ide/actions/file/FileTabAction.kt` | `prepare`/`doAction`/`EDITOR_FILE_TABS` |
| `core/app/src/main/java/com/tom/rv2ide/actions/EditorActivityAction.kt` | 45-55（getActivity/hasRequiredData） |
| `core/app/src/main/java/com/tom/rv2ide/utils/ActionMenuUtils.kt` | 34-48（createMenu） |
| `core/app/src/main/java/com/tom/rv2ide/utils/EditorActivityActions.kt` | 76-121（注册；file tab 109-111） |
| `core/app/src/main/java/com/tom/rv2ide/actions/filetree/CopyPathAction.kt` | 文件树复制路径（可参考） |
| `core/common/src/main/java/com/tom/rv2ide/utils/Environment.java` | 36（PROJECTS_FOLDER）、50（PROJECTS_DIR）、82（init）、96（ANDROID_HOME） |
| `core/common/src/main/java/com/tom/rv2ide/utils/FileUtil.java` | 305（getExternalStorageDir） |
| `core/common/src/main/java/com/tom/rv2ide/app/BaseApplication.java` | 63（Environment.init 同步调用） |
| `core/app/src/main/java/com/tom/rv2ide/fragments/MainFragment.kt` | 773-801（isValidAndroidProject）、892-895（openProject → addRecentProject） |
| `core/app/src/main/java/com/tom/rv2ide/utils/ProjectHelper.kt` | 164-177（isValidAndroidProjectPath，模板路径判断，与项目有效性无关） |
| `core/app/src/main/java/com/tom/rv2ide/activities/SplashActivity.kt` | 25-32（转发 OnboardingActivity） |
| `core/app/src/main/java/com/tom/rv2ide/activities/OnboardingActivity.kt` | 181-190（checkToolsIsInstalled/isSetupCompleted）、150-178（onDonePressed/ABI/IDE setup） |
| `core/app/src/main/java/com/tom/rv2ide/fragments/onboarding/PermissionsFragment.kt` | 99-100（areAllPermissionsGranted） |
| `utilities/preferences/src/main/java/com/tom/rv2ide/preferences/internal/GeneralPreferences.kt` | 110-161（lastOpenedProject(s)/recordOpenedProject(142-150)/forgetOpenedProject） |
| `core/app/src/main/java/com/tom/rv2ide/templates/preferences/WizardPreferences.kt` | addRecentProject/getRecentProjects |
| `utilities/shared/src/main/java/com/tom/rv2ide/models/Locations.kt` | 109-114（Range.pointRange） |
| `core/common/src/main/java/com/tom/rv2ide/utils/FlashbarActivityUtils.kt` | 78-99（flashSuccess/flashError） |
| `core/app/src/main/java/com/tom/rv2ide/handlers/EditorActivityLifecyclerObserver.kt` | 49/62/67（动作注册/清理） |
| `logging/idestats/src/main/java/com/tom/rv2ide/stats/AndroidIDEStats.kt` | 匿名统计（可选的指标挂接点） |
| `gradle/libs.versions.toml` | 235-236（tests-mockk / tests-robolectric 已有条目） |
| `core/app/build.gradle.kts` | 38（kotlin-parcelize）、643（testImplementation junit） |
| `core/app/src/test/java/com/tom/rv2ide/activities/AcsManifestSourceTest.kt` | 现有 manifest 相关单测风格 |
| `core/resources/src/main/res/values/strings.xml` | 现有动作/提示文案（新增 Deep Link 文案位置） |

---

### 附：建议的新增文件清单（Phase 1）

```
core/common/src/main/java/com/tom/rv2ide/utils/PathTraversal.kt
core/common/src/main/java/com/tom/rv2ide/utils/ProjectValidations.kt
core/app/src/main/java/com/tom/rv2ide/deeplink/DeepLinkRequest.kt
core/app/src/main/java/com/tom/rv2ide/deeplink/ConsumedRequests.kt
core/app/src/main/java/com/tom/rv2ide/deeplink/PendingDeepLinkOpen.kt        (Phase 2 使用，Phase 1 可先建)
core/app/src/main/java/com/tom/rv2ide/deeplink/DeepLinkProjectResolution.kt
core/app/src/main/java/com/tom/rv2ide/deeplink/DeepLinkMetrics.kt            (Phase 2)
core/app/src/main/java/com/tom/rv2ide/deeplink/SetupGate.kt                  (或放 utils)
core/app/src/main/java/com/tom/rv2ide/activities/DeepLinkActivity.kt
core/app/src/main/java/com/tom/rv2ide/actions/file/CreateLinkAction.kt
core/app/src/main/java/com/tom/rv2ide/utils/EditorPresence.kt
core/common/src/test/java/com/tom/rv2ide/utils/PathTraversalTest.kt
core/common/src/test/java/com/tom/rv2ide/utils/ProjectValidationsTest.kt
core/app/src/test/java/com/tom/rv2ide/deeplink/DeepLinkRequestTest.kt
core/app/src/test/java/com/tom/rv2ide/deeplink/DeepLinkBuildUrlTest.kt
core/app/src/test/java/com/tom/rv2ide/deeplink/DeepLinkManifestPrefixTest.kt
core/app/src/test/java/com/tom/rv2ide/deeplink/ConsumedRequestsTest.kt
core/app/src/test/java/com/tom/rv2ide/actions/file/CreateLinkActionTest.kt
core/app/src/test/java/com/tom/rv2ide/deeplink/DeepLinkMetricTest.kt          (Phase 2)
```
