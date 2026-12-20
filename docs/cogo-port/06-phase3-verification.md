# 06 模板体系 · 阶段 3 — 远程模板目录 / 校验 / 签名 / 更新 / 离线 / CN · 验证记录

> 日期：2026-12-18
> 参考：[06-templates.md](06-templates.md) §4.2.5 / §4.5 流程 5 / §5 阶段 3
> 范围：非 UI 运行时（Manager 里的目录/更新页面属阶段 2 的 UI 工作，留待 UI 确认后接入）

## 产物（`core/app/.../templates/cgt/catalog/`）

- `TemplateCatalog.kt` — 目录模型与解析：
  - `TemplateCatalogEntry`（id/name/description/version/fileName/sha256/size/minFormat/minAcsVersionCode/
    experimental/category）与 `TemplateCatalog`（schema/updatedAt/templates/signature/keyId/fromCache）；
  - `parse(json)` 严格校验：schema 仅 1、必填字段、sha256 64 位十六进制（统一小写）、
    `fileName` 必须纯文件名且以 `.cgt` 结尾（拒绝 `/`、`\`、`..`、控制字符）、size ≥ 0、
    重复 id 拒绝；
  - `canonicalBytesForSignature(json)`：去掉 `signature` 后按键字典序的紧凑 JSON（UTF-8），
    与发布脚本 `json.dumps(..., sort_keys=True, separators=(",", ":"), ensure_ascii=False)` 逐字一致。
- `TemplateCatalogKeys.kt` — 内置签名公钥（ECDSA P-256，`keyId = acs-templates-v1`）。
  私钥不随仓库分发（`D:/android/keys/template-catalog-signing-private.pem`，发布机保管）。
- `TemplatePackageVerifier.kt`：
  - `sha256Hex` / `verifyArchive(file, expectedSha256, expectedSize)`：size + sha256 必填且匹配；
  - `verifyCatalogSignature(canonicalJson, signatureBase64, keyId, publicKeys)`：
    `SHA256withECDSA`（Android Conscrypt / JVM 均可），keyId 匹配、缺签名/坏 Base64 一律 false；
  - `validateArchive(file, ...)`：只解析元数据不执行 recipe；`templates.json` + 每个
    `<path>/template/template.json`（1 MiB 上限）；条目数 ≤ 10 000、单条目 ≤ 100 MiB、
    总解压 ≤ 200 MiB；拒绝绝对路径、`..`、反斜杠、控制字符；
  - `isCompatible(entry, acsVersionCode)`（minFormat / minAcsVersionCode）；
  - `sanitizeBaseName`（去路径与 `.cgt` 后缀，字符白名单）。
- `TemplateVersion.kt` — 数字段版本比较（`1.10 > 1.9`、`1.0 == 1.0.0`）与 `isUpdateAvailable`。
- `TemplateCatalogClient.kt` — 远程目录与下载（阻塞 I/O，调用方切线程）：
  - `fetchCatalog(forceRefresh)`：`MirrorSources.candidates("templates-v1", "catalog.json")`
    渠道顺序（常规版 GitHub 直连 → Gitee → 转发站；CN 版 Gitee 优先）→ 下载到
    `TEMPLATES_CACHE_DIR/catalog.json.tmp` → 2 MiB 上限 → 解析 + 验签 → 原子替换缓存；
    新鲜缓存（24h TTL）直接复用；网络失败回退缓存并标 `fromCache = true`（离线）；
  - `downloadTemplate(entry, dest, onProgress)`：版本兼容门控 → 下载到 `TEMPLATES_STAGING_DIR`
    临时文件 → `verifyArchive`（size + sha256）→ `validateArchive` → 原子改名；
  - 可注入 `candidateProvider`/`downloader`/`publicKeys`/`now`/`acsVersionCode` 供测试。
- `TemplateInstaller.kt` — 安装/卸载/更新（与 CoGo `installCollection` 同语义）：
  - 保留名 `core` 拒绝；非法名拒绝；先 `validateArchive` 再落盘；
  - 同目录暂存 → 已有文件备份 → `renameTo` 原子替换（失败恢复备份）→ `TemplateRegistry.reloadExternal()`；
  - `uninstall` 删除归档并重载；`installedVersion` / `isUpdateAvailable` 供更新判定。

## 测试

### JVM 单测（`:core:app:testDebugUnitTest --tests "com.tom.rv2ide.templates.cgt.catalog.*"`）
- `TemplateCatalogTest`：合法解析、schema/字段/sha/fileName/size/重复 id 拒绝、规范化 JSON
  确定性、ECDSA 签名验签与篡改/错 key/缺签名/坏签名拒绝；
- `TemplatePackageVerifierTest`：合法归档、缺 `templates.json`/`template.json`/name 拒绝、
  路径穿越（条目与 templates.json 内）、条目与大小上限、size/sha256 校验、名字净化、兼容门控；
- `TemplateVersionTest`：数字段比较与更新判定；
- `TemplateInstallerTest`：安装/覆盖/保留名/坏归档拒绝/卸载保护/更新判定；
- `TemplateCatalogClientTest`：联网拉取并缓存、新鲜缓存复用、断网回退缓存、无缓存失败、
  未签名/篡改目录拒绝、下载校验（sha 不匹配不落盘、不兼容不下发下载、进度回调）。
- 全部通过（`BUILD SUCCESSFUL`）。

### 设备端（黑鲨 9c18cb30，Android 10）
`core/app/src/androidTest/kotlin/.../TemplateCatalogDeviceTest.kt`（真实 Conscrypt EC 提供者 +
文件系统 + zip）：

```
am instrument -w -e class com.tom.rv2ide.templates.cgt.catalog.TemplateCatalogDeviceTest \
  dev.acs.ide.test/androidx.test.runner.AndroidJUnitRunner
OK (4 tests)
```
覆盖：设备端 ECDSA 验签（真签名通过、篡改/错 key 拒绝）；归档校验 + 真实 zip 的 sha256/size
与路径穿越拒绝；安装/覆盖/保留名/卸载；`TemplateCatalogClient` 联网拉取 → 缓存复用 → 离线回退。

## 未做 / 留给后续
- Manager 的远程目录/更新/离线状态页面（阶段 2 的 UI 工作，按约定留到 UI 确认后接入）。
- 已下载 `.cgt` 的 LRU 离线缓存（设计中的可选项）未实现；已安装归档与缓存目录本身离线可用。

## 发布记录（2026-12-19）
- `templates-v1` 已发布到 GitHub Release 与 Gitee 镜像 Release（`android-acs-mirror`），资产同名同内容：
  - `HelloTemplate.cgt`（1458 bytes，sha256 `fdff3681…f32414c`）
  - `catalog.json`（686 bytes，sha256 `ba0aa75f…117496b`，`keyId=acs-templates-v1`，使用
    `D:/android/keys/template-catalog-signing-private.pem` 对规范化 JSON 做 ECDSA P-256 签名，
    `openssl dgst -sha256 -verify` 验证通过）
- 已从两侧 Release 下载并按 sha256 核对，与本地产物一致。
