# 插件投稿（#70）：GitHub Device Flow + PR + App 内审核 · 验证记录

> 日期：2026-12-21
> 来源：从 `D:/app/android/android` 的 `ai/plugin/publish/{GitHubAuth,GitHubAuthStore,GitHubApi,PluginPublisher,PluginReview}.kt`
> 移植，适配 `android-acs-plugins` 的 `plugins/<id>/plugin.json` + `plugins/<id>/<name>.cgp` 结构。

## 产物

### 核心（`core/app/src/main/java/com/tom/rv2ide/plugins/publish/`）
- `GitHubAuth.kt`：设备流授权封装。复用云编译已注册的 OAuth App
  （`CloudBuildTokenStore.GITHUB_OAUTH_CLIENT_ID`）与 `GitHubActionsClient` 的设备流端点，
  scope = `public_repo`；`requestDeviceCode()` / `pollAccessToken(onTick)`（`pending` / `slow_down` +5s /
  `expired_token` / `access_denied`，网络抖动下一轮重试）。令牌只在返回值出现一次。
- `GitHubAuthStore.kt`：独立的 `plugin_submission_auth` -> `EncryptedSharedPreferences`
  （Android Keystore 主密钥）存 token/login/scopes；不与云编译/ Git 凭据槽位混用。
- `GitHubApi.kt`：GitHub REST 封装（自参考项目移植）：whoAmI / repoInfo / ensureFork / awaitForkReady /
  syncFork / commitFiles（Git Data API blob→tree→commit→ref，带 `base_tree`；新增
  `deletedPaths` 删除条目，用于更新时删旧 `.cgp`）/ fileText / dirFileNames（新增）/
  findPull / createPull / listPulls / prFiles / fileBase64 / mergePull / commentOnPull / closePull /
  addVerifiedPlugin / getFile / putFile / deleteDirectory 等；`parsePulls` 只以 `merged_at` 判合并；
  404 文案提示 token 权限。令牌只在发送层出现，不写日志/异常消息。
- `PluginPublisher.kt`：
  - `PluginSubmissionManifest.parse`（id/name/version/description/author/main_class/可选中文名）。
  - `readPackage`：zip 根 `plugin.json` 必填；拒绝绝对路径/`..` 条目；≤20MB（与
    `tools/validate.py` 的 `MAX_BYTES` 一致）；文件名净化为安全 `.cgp` 名。
  - `preflight`：id 正则 `^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$`、semver、必填字段、目标路径安全、
    版本须大于上游已发布版本（`isNewerVersion`）。
  - `publish`：读包 → 预检 → `whoAmI` → 确保 fork 就绪并同步 → 单个提交
    `plugins/<id>/plugin.json`（包内原文）+ `plugins/<id>/<name>.cgp`，并用
    `deletedPaths` 删除该目录下其它旧 `.cgp`（仓库 `validate.py` 要求有且只有一个 `.cgp`）
    → 复用/创建 PR（分支 `submission/<id>-<version>`，标题「插件投稿：<名称> <版本>」）。
- `PluginReview.kt`：`canReview`（上游仓库 `permissions.push`）；`queue`（开放 PR → 改动文件
  → `plugins/<id>/plugin.json` → 用 PR **head sha** 读内容，解析失败保留原因）；`approve`
  （合并 PR，可选把 id 追加 `.github/verified-plugins.txt`）；`reject`（先评论后关闭）；
  `history`；`takeDown`（Contents API 递归删除 `plugins/<id>/` + 移出 verified 名单）；
  `restore`（用 PR head sha 取回文件提交回 master）；`pathToPluginId` /
  `pluginIdOf`（从 `submission/<id>-<version>` 反推，版本可含 `-` 预发布）。

### UI
- `PluginSubmissionActivity`：从插件市场顶栏「插件投稿」图标进入。
  - GitHub 账号行：未登录点按走设备流——申请设备码 → 复用 `GithubLoginWebDialogFragment`
    加载 GitHub 授权页 → `GitHubAuth.pollAccessToken` 轮询 → `whoAmI` 保存 token/login；
    WebView 关闭取消轮询；失败 toast 显示原因。
  - 已登录点按可退出（清除加密存储）。
  - 底部「选择 .cgp 文件并提交」：未登录提示；选择后复制到私有缓存 → 读包 → 预检
    （失败显示原因 sheet）→ 确认 sheet（插件名/ID/作者/文件/大小/首次发布或已发布版本）
    → 进度对话框（`PluginPublisher.publish` 阶段文案 + 不确定进度条）→ 结果 sheet（PR URL，
    「在浏览器打开 PR」经 `OffDeviceRequests.openWithConsent`）。
  - 登录且有 push 权限时显示「审核投稿」入口 → `PluginReviewActivity`。
- `PluginReviewActivity`：TabLayout「待审核 / 历史」；待审核列表读取
  `PluginReview.queue`，条目 sheet：插件详情、PR 链接、「通过并合并」「通过并标记已验证」
  「拒绝」（原因输入可留空）「在 GitHub 查看」；历史列表（已合并/已拒绝）sheet：详情、
  「恢复上架」「在 GitHub 查看」。加载/失败/空态。
- `PluginMarketActivity`：顶栏新增「插件投稿」入口。
- 资源：`core/resources` `strings.xml` / `values-zh-rCN/strings.xml` 增加
  `plugin_submission_*` / `plugin_review_*`（en + zh）。

### 测试
`core/app/src/test/java/com/tom/rv2ide/plugins/publish/PluginPublishTest.kt`（6 项）：
- `targetPath` 仅接受 `plugin.json` / 单层 `.cgp`，拒绝 `..`、绝对路径、反斜杠、嵌套；
- `packageFileName` 净化与回退 `<id>.cgp`；
- `preflight` 拒绝非法 id/版本/缺字段/缺 `.cgp`/重复版本，接受更高版本；
- `readPackage` 正常读取，缺 plugin.json / 非法路径 / 非 zip 均失败；
- Review 路径解析与分支名反推（含以 `-` 连接的 id 与带 `-` 的预发布版本）；
- `GitHubApi.parsePulls`（只按 `merged_at` 判已合并）、`parseDirFileNames`、`deletionEntry`。

```
:core:app:testDebugUnitTest --tests "com.tom.rv2ide.plugins.publish.PluginPublishTest" → 6 tests OK
:core:app:compileDebugKotlin → BUILD SUCCESSFUL
```

## 黑鲨实机验证（9c18cb30，Android 10；APK 1.0.0+gh.r10-local / versionCode 1060）
- 插件管理 → 插件市场 → 顶栏「插件投稿」图标存在；进入 `PluginSubmissionActivity`：
  标题「插件投稿」、`GitHub 账号` 行（`未登录，点击登录 GitHub`）、底部
  `选择 .cgp 文件并提交`。
- 未登录点底部按钮 → toast「请先登录 GitHub」，不打开选择器。
- 点 GitHub 账号行 → 申请设备码（真实请求 github.com/login/device/code）→ 设备当前到
  GitHub 网络不稳定，约 75 s 后 toast「GitHub 登录失败：unexpected end of stream on
  com.android.okhttp.Address@…」，页面停留在投稿页、无崩溃（错误处理已实机确认；
  GitHub 网络可达时才会进入授权 WebView，本次未走到）。

## 未在实机验证 / 限制
- 设备到 github.com 当前不稳定（同一时段插件市场下载也先等 GitHub 超时才回退 Gitee），
  未能在实机完成真实 GitHub 登录、fork、建 PR 与审核合并；这些路径由
  `GitHubApi` 纯函数单测 + 参考项目真实使用过的端点语义覆盖，首次可用网络时需实机复验。
- `PluginReviewActivity` 需要 `canReview=true` 才会出现入口，未在实机点开；其 UI 与
  `PluginSubmissionActivity` 同一 WorkspacePage 模式并已编译通过。

## 代码审查修复（2026-12-21）
按 code-reviewer 代理结论 `CHANGES_NEEDED` 修复并复跑测试（27 项全绿）：
- **M1（高）**：`PluginReview.approve` 合并前用 `prFiles` 校验 PR 改动路径只能是
  `plugins/<id>/plugin.json` 与恰好一个 `plugins/<id>/<name>.cgp`（`isSubmissionPath`，测试覆盖）；
  并调用 `GitHubApi.pullHeadSha` 核对 PR 头未在审核期间变化（防 force-push 换内容），
  不满足时拒绝合并并给出原因。
- **M3（中）**：`PluginPublisher` 更新时删除旧 `.cgp` 改为逐字比较 `it != pkg.packageName`，
  大小写变体（`MyPlugin.cgp` vs `myplugin.cgp`）也会被删除，保证目录里恰好一个 `.cgp`。
- **Minor 3**：登录成功/失败关闭 `GithubLoginWebDialogFragment` 前先清空 `onDismissAction`，
  不再触发自我取消；失败路径同理会关闭授权弹窗。
- **Minor 4**：`PluginSubmissionActivity` 增加 `pickInFlight`，确认弹窗期间不可重复选包发起第二次投稿。
- **Minor 6**：`GitHubAuthStore.save` 返回是否成功；失败时提示 `plugin_submission_save_failed`。
- 未处理（记录为已知限制）：`addVerifiedPlugin`/`getFile` 固定 master、下架逐文件提交的中间态、
  staging 目录启动清扫、安装中丢弃第二个 intent 的提示、`listPulls` 50 条截断、预发布版本比较语义。

## 审查修复后复验（2026-12-21 22:38，黑鲨 9c18cb30）
重新 `assembleDebug`（versionCode 1060，含 M1/M3/Minor3/4/6 修复）覆盖安装后回归：
设置 → 插件管理 → 插件市场，顶栏「插件投稿」图标存在；进入 `PluginSubmissionActivity`
显示 `GitHub 账号` / `未登录，点击登录 GitHub` / 底部 `选择 .cgp 文件并提交`；
未登录点击底部按钮 → toast「请先登录 GitHub」，不打开选择器。logcat 无 FATAL。

## PC 代理转发到黑鲨实测（2026-12-21 22:44–22:54）
用 `adb reverse tcp:7887 tcp:7887` + `settings put global http_proxy 127.0.0.1:7887`
（PC 127.0.0.1:7887 代理）让黑鲨走通 GitHub（测试后已还原 `http_proxy=:0` 并移除 reverse）：
- Device Flow 第一步成功：`POST github.com/login/device/code` 经代理拿到设备码 `5185-678C`，
  `GithubLoginWebDialogFragment` 加载 github.com 登录页（`return_to=…/login/device?user_code=…`）。
- 外置浏览器（UME，已登录 `@706412584`）打开验证页 → 输入设备码 → 进入
  `github.com/login/device/confirmation`「Authorize application」页。
- 卡点（非代理、非 root）：
  - 登录后 GitHub 要求 device verification（GitHub Mobile 推送 / 邮箱验证码），设备未装 GitHub Mobile；
  - 黑鲨 Android 10 系统 WebView 为 **81.0.4044.138**，GitHub 前端 module 脚本报
    `Uncaught TypeError: Failed to resolve module specifier "@github/wp-runtime"`
    （import map 需 Chrome 89+），授权页 `Authorize 706412584` 按钮 `enabled=false` 点击无效，
    外置浏览器同样使用系统 WebView 81，一样卡在最后一步。
- 结论：代理链路通畅（设备码申请、页面加载均成功）；真机完成 GitHub 登录需更新的
  WebView/浏览器内核（或换 WebView 较新的设备）。清理：`force-stop` 后重开投稿页显示未登录。

## 登录态统一为 GitHubTokenStore（2026-12-21）
- 新增 `core/app/.../github/GitHubTokenStore.kt`：全应用唯一 GitHub 令牌存储
  `EncryptedSharedPreferences("github_auth")`（`token`/`login`/`scopes`）。云编译、插件投稿、
  AI 的 6 个 GitHub 工具（`github_actions_build/status`、`github_issue(_write)`、
  `github_pr(_write)`，经 `AgentOrchestrator` 注入 `GitHubTokenStore.token(appContext)`）
  共用同一登录态。
- 删除 `CloudBuildTokenStore` 与 `GitHubAuthStore`；`GitHubAuth.SCOPE` 改为统一 scope
  `repo workflow`（= `GitHubTokenStore.GITHUB_OAUTH_SCOPE`），任一处登录即可用所有功能。
- 旧存储兼容：读取顺序 `github_auth` → 旧云编译 `cloud_build_credentials`（`github_pat`；
  login 为空、scopes 记 `repo workflow`）→ 旧插件投稿 `plugin_submission_auth`
  （`oauth_token`/`login`/`scopes`）；读到旧令牌时原子回填 `github_auth`，旧文件保留；
  `clear` 同时清理新旧存储，避免旧令牌被回退读出「复活」。`PluginSubmissionActivity`
  对无 login 的统一令牌（云编译来源）按需 `whoAmI` 补全并回存；退出文案改为
  「退出本机所有 GitHub 登录」。
- 测试：`GitHubTokenStoreTest`（8 项，Robolectric）：读写、旧投稿回退+回填、旧云编译回退、
  两者并存取云编译、统一存储优先、`saveToken` 清旧 login、`clear` 清新旧、Keystore 不可用
  时内存降级；`PluginPublishTest` 6 项仍通过。
