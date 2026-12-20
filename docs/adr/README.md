# Architecture Decision Records

本目录记录已接受的重要架构决策。格式遵循 MADR/Nygard 精简版：

- 文件名：`NNNN-kebab-title.md`（四位编号递增）
- 状态生命周期：`Proposed → Accepted → Superseded by NNNN / Deprecated`
- **接受后不改**；决策变化写新 ADR 并在旧 ADR 标注 `Superseded by NNNN`
- 每篇包含：`Status` / `Date` / `Deciders` + `Context` / `Decision` / `Consequences` / `Alternatives considered` / `Related`

## 索引

| # | Decision | Status |
|---|---|---|
| [0001](0001-retain-androidide-namespace.md) | 保留 `com.tom.rv2ide` namespace，安装身份独立为 `dev.acs.ide` | Accepted |
| [0002](0002-multi-source-mirror-order.md) | 多源下载顺序按渠道固定，不按实测速度排序 | Superseded by 0009 |
| [0003](0003-jsonl-conversation-store.md) | AI 会话持久化用 JSONL，不引入 Room/SQLite | Accepted |
| [0004](0004-release-three-source-sync.md) | 组件源发布三源同步、95MB 分卷、资产名不可变 | Accepted |
| [0005](0005-logwire-compile-sdk-pin.md) | `external/logwire` 钉 `compileSdk 36` / Kotlin `languageVersion 2.1` | Accepted |
| [0006](0006-strictmode-whitelist-engine.md) | StrictMode 白名单只豁免 vendor/框架违规，先 reprieve 后 crash | Accepted |
| [0008](0008-spotless-ratchet-kotlin-first.md) | Spotless 采用 ktlint + ratchet，仅覆盖 Kotlin / Gradle 脚本 | Accepted |
| [0009](0009-regular-channel-gitee-before-proxies.md) | 常规版下载顺序：GitHub 直连 → Gitee → GitHub 转发站 | Accepted |

> 后续专题落地后回填的 ADR：Experiment 文件开关（07b 阶段 2）。
