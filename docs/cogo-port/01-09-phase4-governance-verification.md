# 01 P4 / 09 阶段 4 · 兼容治理与文档（非 UI 部分）· 验证记录

> 日期：2026-12-18
> 参考：[01-plugin-system.md](01-plugin-system.md) §5.5 P4、[09-ai-plugin-interfaces.md](09-ai-plugin-interfaces.md) §5 阶段 4

## 产物

- `tools/plugin-api-snapshot.py` + `plugin-api/api/plugin-api.snapshot.txt`：
  `plugin-api/src/main` 的公共声明面源码级快照（712 条；类型与公共成员，忽略函数体局部变量、
  private/internal、注解与注释）。支持 `--check`（CI 用）/`--update`/默认打印。
  离线环境无 binary-compatibility-validator 插件缓存，因此用源码级快照作为契约变更门禁；
  说明与局限写在脚本头注释。
- `.github/workflows/checks.yml`：新增 `Check plugin-api API snapshot` 步骤（Gradle 前执行
  `python3 tools/plugin-api-snapshot.py --check`）。
- `PLUGIN_API_CHANGELOG.md`：契约版本政策（加法/破坏性变更规则、`jvmDefault`/Kotlin 2.0 面）
  与 1.0.0 基线（含本轮加法 `KeystoreSecretStore.decryptStored`）、宿主尚未消费的契约面清单。
- `docs/plugin-api.md`：契约参考（`.cgp` 形态与 `plugin.json`、生命周期、权限表、`PluginContext`、
  宿主服务、扩展点及消费状态、AI 生态、安全/网络、模板、测试）。
- `docs/PLUGIN_AUTHORING.md`：插件作者指南（最小插件与 `plugin.json` 示例、构建/安装/调试、
  常用能力、兼容与限制；注明 `plugin-builder` 尚未移植）。

## 验证

- `python tools/plugin-api-snapshot.py --check` → `plugin-api snapshot OK`。
- 修改公共面时 `--check` 输出 unified diff 并返回 1（人工验证 diff 逻辑）。
- 文档内容与 `plugin-api`/`plugin-manager` 源码核对（`PluginManifest`、`IPlugin`、`PluginPermission`、
  `PluginContext`、扩展/服务接口名、`KeystoreSecretStore`、`ServerUrl`、`CgtTemplateBuilder`）。

## 未做 / 说明

- `plugin-builder` Gradle 插件、`plugin-maven-repo.zip`、`plugin-api` Release 资产三源同步与
  `checksums.txt`、示例插件（`.cgp`）构建/发布：依赖构建工具链与发布窗口，尚未做。
- 性能/崩溃基线（多插件启动耗时/内存）与安全评审签字：待示例插件可用后补。
- 源码级快照不等于字节码 ABI 快照；接入 binary-compatibility-validator 后可替换（脚本保留作
  快速本地检查）。
