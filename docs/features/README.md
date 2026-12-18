# 特性规格（features）

本目录存放面向实现者的特性规格文档（可选）。模板：

```markdown
# <特性名>

- **Ticket:** <GitHub issue / 内部文档链接>
- **Status:** Draft | Accepted | Implemented | Superseded
- **Modules:** <涉及模块，如 core/app、core/ai-tool>
- **Related ADR:** <docs/adr/NNNN-*.md 或「无」>

## Vocabulary
- **术语** — 一句话定义。

## Scope
### In scope
- …
### Out of scope
- …

## Requirements
- **R1** 系统必须 …
- **R2** …

## Design notes
（数据流、接口/状态、错误与边界）

## Verification
（单测 / 真机日志 / 验收步骤）
```

## 现有特性文档

- AI Agent 工具循环 — 见 `ARCHITECTURE.md`「AI Agent」与 `docs/ai-agent-port/`
- Ubuntu proot 后端 — 见 `docs/assistant-standalone/`、`ubuntuservice/`
- 构建产物重定向（ADFA-4930）— 见 `docs/cogo-port/07a-build-performance.md` 与 `07a-p1-verification.md`
- 其余 CoGo 移植专题 — `docs/cogo-port/`
