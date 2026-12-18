# 05 Deep Link · Phase 2 & 3 验证记录

## Phase 2 变更
- `DeepLinkMetrics.kt`：`DeepLinkDepth` / `DeepLinkSelector` / `DeepLinkOutcome` / `DeepLinkMetric` /
  `DeepLinkMetricsSink`（默认 `LogDeepLinkMetricsSink`，只输出项目名 hash，不含原始项目名与路径）。
- 埋点接入：
  - `DeepLinkActivity`：`SETUP_INCOMPLETE` / `INVALID_LINK` / `RECEIVED`。
  - `MainActivity.handleDeepLinkRequest`：`NO_PROJECT_OPEN` / `PROJECT_NOT_FOUND` / `PROJECT_UNVERIFIABLE`。
  - `EditorHandlerActivity`：通配符无项目 `NO_PROJECT_OPEN`、按名解析失败 `PROJECT_NOT_FOUND` /
    `PROJECT_UNVERIFIABLE`。
- 并发守卫：`ProjectHandlerActivity.projectCloseInProgress`（对话框显示期间为 true，任意 dismiss 清掉）；
  `EditorHandlerActivity.handleDeepLinkNewIntent` 在守卫期间 Toast `msg_project_close_in_progress`
  并拒绝导航。
- 已有 Phase 2 骨架（Phase 1 已落地并在本次回归验证）：`PendingDeepLinkOpen` + `onDestroy` drain、
  `latestDeepLinkRequest` 后到取代、`unresolvedDeepLinkRequests` 重试门禁、
  `EXTRA_REFORWARDED_DEEP_LINK`。
- `assetlinks.json`：HTTPS `autoVerify` 需在 `android-acs.dev/.well-known/assetlinks.json` 发布
  应用签名证书指纹；域名侧尚未托管，当前以 `acs://` 回退验收（与 Phase 1 一致）。

## Phase 3 变更
- `actions/filetree/CreateFileLinkAction.kt`（`ide.editor.fileTree.createLink`）：文件树上下文菜单
  「创建链接」，复用 `DeepLinkRequest.buildUrl` 与可链接性判定（不可链接时 `prepare` 隐藏）；
  已在 `EditorActivityActions` 注册。

## 单测
```
:core:app:testDebugUnitTest --offline --tests "com.tom.rv2ide.deeplink.*" --tests "com.tom.rv2ide.actions.file.*"
→ BUILD SUCCESSFUL
```
新增 `DeepLinkMetricTest`（深度/selector/hash/无请求）。

## 黑鲨实机验收（Android 10 / 9c18cb30）
- 深链 `acs://open/project/UbuntuSvcTest3/file/README.md/line/1/column/1` 打开成功；
  logcat `DeepLinkMetrics: deeplink outcome=RECEIVED depth=COLUMN selector=NAME project_hash=-38809720`
  （无原始项目名/路径）。
- 编辑器关闭项目确认框显示期间发送 `acs://open/project/UbuntuSvcTest3`：确认框仍在、未切换项目、
  未崩溃；守卫拒绝路径命中（Toast 提示）。
