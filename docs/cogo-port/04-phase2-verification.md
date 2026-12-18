# 04 Phase 2 — 传输与安全：WebServer / 离线拦截 / 调试覆盖 · 验证记录

> 日期：2026-12-18
> 参考：[04-documentation-db.md](04-documentation-db.md) §4.6 / §4.11 / §4.13 / §5 Phase 2
> 上游：CodeOnTheGo `documentation/{DocumentationContentSource,DocumentationRequestInterceptor,OffDeviceRequests,RangeResponse}.kt`、
> `utils/{ContentTypeHeaders,DatabaseVersionResolver}.kt`、`app/.../localWebServer/WebServer.kt`（GPL-3.0）

## 产物

### `core/documentation`
- `utils/RangeResponse.kt` — 完整 Range 语义（CoGo 移植）：单 range 206 + `Content-Range`、
  suffix/open range、多 range 200、畸形/不可满足 `rejected` 且 `sentLength=0`、空内容不切。
- `utils/ContentTypeHeaders.kt` — 完整 MIME/charset 规则（CoGo 移植）：`typeAndCharset` /
  `headerValue` / `charsetFor`；`text`→`text/plain`；控制字符整值拒绝（防响应拆分）；
  `application/json` 不带 charset；参数引号/转义解析后重建，两传输共用同一决策。
- `utils/DatabaseVersionResolver.kt` — `resolveDatabaseVersion` / `resolveMajorVersion` /
  `requireKeyedTooltips`（`DocumentationDatabaseVersion` 版本表 + `LastChange` 回退）。
- `DocumentationContentSource.kt` — Phase 2 全量：
  - `DocumentationContent` / `DocumentationLookup{Found,NotFound,Ambiguous,Failed}` / `RequestLookup` /
    `TemplateRenderException`；
  - `lookupRequestPath`（raw 优先，miss 后 percent-decode 回退，保留字面 `+`）；
  - 1 MiB 分片重组（`path-1`…）；`withDatabase`；读写锁（`ReentrantReadWriteLock`）。
  - 调试覆盖：`(lastModified, size)` 比较（`adb push` 保留旧 mtime 但 size 变化也切）、1 s 限频、
    失败时间戳去重、安装库被重写时自动重开、调试库被删后切回安装库。
  - 未接入项（Phase 3）：`brotli` 行（brotli4j 未随包）与 `templateId > 0` 模板渲染返回
    `Failed`（`TemplateRenderException` / `UnsupportedOperationException`）。
- `DocumentationRequestInterceptor.kt` — 完整进程内传输：GET-only、`localhost:6174`（含
  `127.0.0.1`）、`encodedPath` 去前导 `/`、`pr/` 拒绝、`AndroidCodeStudio.nointercept` 哨兵
  （debug 构建，兼认 CoGo 旧名）、Range 206、`servedSummary()`、`shared()` 懒建不缓存 null、
  `clearSharedTemplateCache()`、`resetForTest()`；`catch (Throwable)` 兜底回退服务器。
- `OffDeviceRequests.kt` — 设备内隔离（CoGo 移植）：`isOffDevice`（userinfo/大小写/反斜杠/控制字符
  等绕过形状 fail-closed）、`block`（空 204 + 日志）、`openWithConsent`（AlertDialog 显示 host，
  确认后走 `BaseApplication.openUrl`）、`keepOnDevice`（关 Safe Browsing + 接管 ServiceWorker）、
  `setOffline`、`activityFor`。
  - **降级记录**：`androidx.webkit` 未随包（离线构建无缓存依赖），代理覆盖 `ProxyController` 分支
    降级为日志告警 + 直接放行 `whenBlocked()`；`shouldInterceptRequest` 仍拦截所有可见的站外请求，
    但 preconnect / dns-prefetch / WebSocket 不在覆盖范围（设计 §5 Phase 2 明示的降级路径）。
- `DocDbDebugFlags.kt` — 调试旗标（`/sdcard/Download/`，仅 debug 构建）：
  `AndroidCodeStudio.docdb.debug` / `.exp` / `.docdb.cs0` / `.nointercept`，兼认 `CodeOnTheGo.*` 旧名。

### `core/app`
- `localWebServer/WebServer.kt` — 本地 HTTP 回退（CoGo 移植）：`ServerConfig`（port 6174、
  `localhost`、debug 路径）、仅 GET（其它 501）、`/pr/db`（`LastChange` 最近 20 行 HTML）、
  `/pr/ex`（`.android_code_studio_experiment` CSS 开关）、`/pr/bs` → 501（模板渲染属 Phase 3，
  Pebble 未随包；`/pr/pr` 硬编码 recent-project 端点按设计移除 → 404）、`ContentTypeHeaders.headerValue`、
  accept 失败指数退避（50 ms → 2 s，永不放弃监听）、`stop()` 与 `start()` 生命周期锁、
  错误响应只回显 `TemplateRenderException.message`、成功服务打 info 日志
  `WebServer served '<path>' (<n> bytes, <mime>)`。
- `localWebServer/DocumentationWebServer.kt` — 进程级单例：`ensureStarted(context)` 首次打开
  帮助页（或显式调用）时后台线程启动，不绑 Activity 生命周期（修复 CoGo「MainActivity 销毁后
  无回退」）；端口被占只日志，拦截器路径仍可用。
- `activities/HelpActivity.kt` — 接线：`shouldInterceptRequest` = 拦截器 ?: `OffDeviceRequests.block`；
  `shouldOverrideUrlLoading` 本地 URL 留在 WebView、`mailto/tel/sms` 交系统、站外链接走
  `openWithConsent`；加载前 `keepOnDevice`；`onPageFinished` 打
  `Loaded '<url>' in <ms> ms; in-process totals: <servedSummary>`；`onCreate` 启动 WebServer。

### 测试
- `core/documentation` 单测：`RangeResponseTest`（13 项，CoGo 全量移植）、`ContentTypeHeadersTest`
  （21 项，CoGo 全量移植）、`OffDeviceRequestsTest`（7 项 `isOffDevice` 纯 JVM 用例）、
  `DocumentationUtilsTest`（版本/路径）— `:core:documentation:testDebugUnitTest` 通过。
- `core/app` 单测：`localWebServer/AcceptFailureTest`（12 项，CoGo 移植：退避、衰减、中断、
  client close 抛异常不杀循环）— `:core:app:testDebugUnitTest --tests "com.tom.rv2ide.localWebServer.*"` 通过。

## 实机验证（黑鲨 9c18cb30，debug 包）

### 1. 进程内拦截 + WebServer 启动
```
I/WebServer: Starting WebServer on localhost, port 6174, debugEnabled=false, ...
I/WebServer: WebServer started successfully on 'localhost', port 6174.
D/DocumentationRequestInterceptor: Served '/i/index.html' in-process, 582 of 582 bytes.
I/HelpActivity: Loaded 'http://localhost:6174/i/index.html' in 273 ms; in-process totals: 1 requests, 582 bytes served in-process
W/OffDeviceRequests: This build cannot override the WebView proxy (androidx.webkit is not bundled); ...
```
uiautomator2 页面文本确认：`AndroidIDE-ACS Help` / `served offline` / `Build and run` 可见。

### 2. WebServer 直连（`adb forward tcp:6174 tcp:6174` + curl）
| 请求 | 结果 |
|---|---|
| `GET /i/index.html` | 200，`Content-Type: text/html; charset=utf-8`，`Content-Length: 582`，正文一致 |
| `GET /i/index%2Ehtml` | 200（percent-decode 回退） |
| `GET /pr/db` | 200，`LastChange` 20 行 HTML 表（`wholedb / 1797536061 / acs`） |
| `GET /pr/bs` | 501 `Template rendering (bookshelf) is not available in this build.` |
| `GET /pr/pr` | 404（CoGo 硬编码端点已移除） |
| `GET /i/missing.html` | 404 |

### 3. `nointercept` 哨兵回退
```
I/WebServer: WebServer served 'i/index.html' (582 bytes, text/html)
I/HelpActivity: Loaded 'http://localhost:6174/i/index.html' in 209 ms; in-process totals: in-process serving is off (AndroidCodeStudio.nointercept exists)
```
uiautomator2 确认页面正常渲染（走 WebServer 传输）。

### 4. 调试覆盖（`(mtime,size)` 比较）
`python tools/docdb` 生成修改版库（index 含 `DEBUG-OVERRIDE-MARKER` + 站外图片 + 外链），
`adb push` 到 `/sdcard/Download/documentation.db` + `touch`：
```
I/DocumentationContentSource: Swapped to the debug database '/storage/emulated/0/Download/documentation.db'.
D/DocumentationRequestInterceptor: Served '/i/index.html' in-process, 319 of 319 bytes.
I/OffDeviceRequests: Blocked an off-device request to example.com
```
uiautomator2：`DEBUG-OVERRIDE-MARKER` 可见；点击外链弹出「打开外部链接」确认框（显示
`example.com`），取消后关闭。

删除 `/sdcard/Download/documentation.db` 后重新打开帮助页（同进程）：
```
I/DocumentationContentSource: Debug database '/storage/emulated/0/Download/documentation.db' was removed; switched back to the installed database '/data/user/0/dev.acs.ide/databases/documentation.db'.
D/DocumentationRequestInterceptor: Served '/i/index.html' in-process, 582 of 582 bytes.
```
（WebServer 自己的内容源同样切回，第二行来自 `docdb-webserver` 线程。）

## 未做 / 留给后续
- `androidx.webkit` 代理覆盖（离线无缓存依赖）：已按设计降级并日志告警，preconnect/dns-prefetch/
  WebSocket 未覆盖。
- `brotli` 行解码（brotli4j 原生库）与 Pebble 模板渲染（含 `/pr/bs`）→ Phase 3。
- 端口被占用的失败路径：代码仅日志并继续，未实机造占用（单元层面 `acceptLoop`/`stop` 已覆盖）。
