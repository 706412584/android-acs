# 09 阶段 3 · 安全与设置闭环（非 UI 基础设施部分）· 验证记录

> 日期：2026-12-18（初版），2026-12-19 补齐 `ProviderConfigStore` 加密迁移与设置页提示
> 参考：[09-ai-plugin-interfaces.md](09-ai-plugin-interfaces.md) §4.3.4 / §5 阶段 3
> 范围：`KeystoreSecretStore.decryptStored`（加法）+ `ProviderUrlValidator` +
> `ProviderConfigStore` 密钥加密/旧明文迁移 + 设置页密钥状态提示。

## 产物

- `plugin-api/.../security/KeystoreSecretStore.kt`（加法）：
  - 新增公开方法 `decryptStored(stored: String?): Stored = readStored(stored)`，把四态
    （`Absent` / `Value` / `Unreadable` / `Unavailable`）暴露给用 JSON 文件存密钥的调用方
    （设计 §4.3.4 推荐方案 1）；原 `readStored` 私有实现与 `decrypt` 语义不变。
- `core/app/.../artificial/agent/ProviderUrlValidator.kt`（新文件）：
  - 基于插件契约 `ServerUrl.parse`（不触网、可随输入在主线程调用）：
    - 空白 → `BLANK`；非法/不支持 scheme/缺主机 → `INVALID`（附中文提示）；
    - 明文 `http://` 且 `NetworkLocality.PUBLIC` → `CLEARTEXT_PUBLIC`（默认拒绝，`allowCleartextPublic=true` 放行）；
    - loopback / 私网明文允许；https 一律通过；
  - 返回 `Validation(ok, outcome, message, url)`，供 UI 会话接线到设置页校验。

## 验证

### JVM 单测
`:core:app:testDebugUnitTest --tests "com.tom.rv2ide.artificial.agent.ProviderUrlValidatorTest"`
通过（https 任意主机、loopback/私网明文允许、公网明文默认拒绝/显式放行、空白/畸形/非 http(s) 拒绝）。

### 设备端（黑鲨 9c18cb30，真实 Android Keystore）
`core/app/src/androidTest/kotlin/.../artificial/agent/KeystoreSecretStoreDeviceTest.kt`：
```
am instrument -w -e class com.tom.rv2ide.artificial.agent.KeystoreSecretStoreDeviceTest \
  dev.acs.ide.test/androidx.test.runner.AndroidJUnitRunner
OK (3 tests)
```
覆盖：真实 Keystore 加密（`enc:v1:` 前缀）/解密；`decryptStored` 四态（`Value`、`Absent`、
遗留明文 `Value`、篡改密文 → `Unreadable`）；不同 alias 互不可解（`Unreadable`）；
`ProviderUrlValidator` 设备端结果一致；测试结束删除测试 alias 密钥。

## 补充（2026-12-19）：`ProviderConfigStore` 密钥加密与旧明文迁移

### 产物
- `core/app/.../artificial/agent/ProviderConfigStore.kt`：
  - 每个服务商独立 Keystore alias：`acs_ai_provider_<providerId>_v1`（跨版本稳定，不与插件凭据共用）。
  - `save/upsert/delete` 写盘前逐条加密：`apiKey` 兼容镜像与 `keys[].value` 全部落为
    `enc:v1:` 密文；**加密失败直接让保存失败**（`upsert` 抛错、`save` 记录错误），绝不退化为写明文。
  - `load()` 读取时解密；识别旧明文并整表原子迁移（写锁内重读文件后仅加密明文字段，
    已有密文原样保留），重启后仍可用；写盘仍为 tmp+rename 原子替换。
  - `ProviderKeyIssue`（`UNREADABLE` / `UNAVAILABLE`）按服务商记录并暴露 `keyIssue(id)`：
    密文不可解时返回空密钥但**保留磁盘密文**；`Unreadable` 提示重新输入，`Unavailable`
    提示稍后重试（分别对应 Keystore 永久失效与暂时不可达）。
- `ProviderManageScreen.kt`：编辑弹窗顶部按 `keyIssue` 显示对应中文/英文提示条；
  公网明文 URL 告警沿用既有 `ProviderUrlValidator` 接线。
- 资源：`core/resources` 新增 `manage_provider_key_unreadable` / `manage_provider_key_unavailable`
  （中英）。

### 验证
- JVM 单测 `ProviderConfigStoreEncryptionTest` 11 项（`core/app`，注入内存假 cipher）：
  - `saveEncryptsBothMirrorAndKeyListThenReloads`：磁盘无明文、`enc:v1:` 落盘、重启（新实例）还原多 key；
  - `legacyPlaintextMigratesOnFirstLoadAndSurvivesRestart`：旧 `apiKey` / `keys[].value` 明文首次读取即迁移；
  - `unreadableKeyIsReportedAndCiphertextIsKept` / `unavailableKeyKeepsCiphertextAndClearsIssueAfterRetry`：四态与密文保留；
  - `savingWhileKeyUnavailablePreservesCiphertext` / `savingAnotherProviderPreservesUnavailableCiphertext` / `savingAnotherProviderPreservesUnreadableCiphertext`：Keystore 暂不可用或密文损坏期间保存同一/其它服务商，原密文与 `activeKeyId` 不被清空；
  - `stalePlaintextTempFileIsRemoved` / `recentTempFileIsKeptForPossibleConcurrentSave`：旧版遗留的含明文 `providers.json.tmp`（含崩溃时比正式文件新的情况）被清理，新鲜 tmp 保留以免打断并发写入；
  - `encryptionFailureAbortsSaveWithoutOverwritingOldFile`：加密失败不覆盖旧文件、不落明文；
  - `aliasIsStableAndProviderScoped`：alias 规则。
- 设备端（黑鲨 9c18cb30，覆盖安装 debug APK）：
  - 既有 `providers.json`（4 个服务商、含明文 key）打开「服务商」页后自动迁移：
    文件从 1866 bytes 变为 1853 bytes，`apiKey`/`keys[].value` 均为 `enc:v1:`，无明文；
  - 强杀重启后再打开编辑框，显示出的 key 与迁移前逐字一致（Keystore 解密可用）；
  - 人为写入损坏密文（`enc:v1:AAAA`）→ 编辑框显示「已保存的 API 密钥无法在本机读取……请重新输入」，
    其余字段正常；恢复原文件后提示消失、key 正常；
  - 迁移使用真实 Android Keystore（服务商 alias 在 `keystore` 日志中可见创建/删除记录）。

## 未做（阶段 3 其余部分）
- `ai.ui` 与 `CapabilityStatus` 能力状态展示（UI 会话/后续）。
- 设置页公网明文 URL 拦截的最终视觉验收（逻辑与提示已接线，见 `ProviderUrlValidatorTest`）。
- 旧 AI 路径（`ApiKey.kt` / `agents/*`）仍直接读取 `ai_agent_*_api_key` 明文偏好键——它属于旧版
  助手入口，本阶段只迁移 `ProviderConfigStore` 的新路径；清理旧键需同时迁移旧路径，留待后续。
