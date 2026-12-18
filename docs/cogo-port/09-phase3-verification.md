# 09 阶段 3 · 安全与设置闭环（非 UI 基础设施部分）· 验证记录

> 日期：2026-12-18
> 参考：[09-ai-plugin-interfaces.md](09-ai-plugin-interfaces.md) §4.3.4 / §5 阶段 3
> 范围：`KeystoreSecretStore.decryptStored`（加法）+ `ProviderUrlValidator`。
> `ProviderConfigStore` 加密迁移与 UI 提示/校验接线属共享文件与 UI 工作（另一会话正在改
> `ProviderConfig*`，按约定不触碰；UI 归 UI 会话）。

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

## 未做（阶段 3 其余部分）
- `ProviderConfigStore` 明文密钥迁移与 `enc:v1:` 落盘（`ProviderConfig*` 正由另一会话修改）。
- 设置页 `Unreadable`/`Unavailable` 提示、公网明文 URL 拦截 UI、`ai.ui` 与 `CapabilityStatus` UI（UI 会话）。
