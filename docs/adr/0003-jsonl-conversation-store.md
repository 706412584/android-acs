# 0003. AI 会话持久化用 JSONL，不引入 Room/SQLite

- **Status:** Accepted
- **Date:** 2026-12-18
- **Deciders:** ACS maintainers

## Context

ACS 全仓库没有数据库设施；AI 会话需要 append-only 记录、可恢复、可压缩，并能在 JVM 上单测。
引入 Room/SQLite 会增加构建依赖、迁移负担与 Android 依赖，而会话访问模式以追加与整段读取为主。

## Decision

- `core/ai-agent` 的 `ConversationStore` 使用 **append-only JSONL**（`filesDir/ai/conversations`）。
- 会话日志按行追加（用户消息、助手消息、工具执行/结果、压缩、标题、工作区绑定等 entry 类型），
  启动/读取时重放；压缩结果写回为新的 compaction entry。
- 不引入 Room/SQLite；偏好等非关系数据继续用现有 prefs/文件存储。

## Consequences

**Positive**
- 零数据库依赖、纯 JVM 可测；文件可读、可导出、易排查。
- 追加写入简单，崩溃后可从已有行恢复。

**Negative / costs**
- 无法做复杂关系查询；会话多了需要按目录/元数据管理。
- 需要自行处理编码/截断/压缩（已有 `ConversationCodec`/`ConversationReducer`/`ConversationCompaction`）。

## Alternatives considered

- **Room/SQLite** — 引入 Android 依赖与迁移成本，与现有无数据库架构冲突；拒绝。
- **单个 JSON 文件覆盖写** — 崩溃/并发易损坏且非追加；拒绝。

## Related

- `core/ai-agent/.../conversation/`
- `CLAUDE.md`（AI Agent 关键陷阱）
