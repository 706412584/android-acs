# 04 Phase 0 — 契约冻结与内容工具链 · 验证记录

> 日期：2026-12-18
> 参考：[04-documentation-db.md](04-documentation-db.md) §4.3 / §5 Phase 0

## 产物

- `tools/docdb/schema.sql` — schema v3（`Content` / `ContentTypes` / `Languages` / `Templates` /
  `Tooltips` / `TooltipTexts` / `TooltipCategories` / `TooltipButtons` / `TooltipButtonNumbers` /
  `TooltipButtonDescriptions` / `TooltipButtonUris` / `DocumentationDatabaseVersion` /
  `CompressionDictionary` / `Bookshelf` / `BookCategories` / `LastChange`）。
- `tools/docdb/build.py` — 从 `content/` 生成 `documentation.db`（v3.0.0）：
  - `content/pages/*.html` → `Content`（path `i/<name>`，templateId 0）
  - `content/templates/*.peb` → `Templates`（Brotli + 共享字典）
  - `content/tooltips/tooltips.yaml` → `Tooltip*` 表（5 条 + 按钮去重表）
  - `CompressionDictionary`（id=1，确定性派生字典 3642 bytes）
  - `DocumentationDatabaseVersion(3,0,0)` 单行 + `LastChange('wholedb', ...)`
  - 内容 > 1 MiB 分片（`path-1`…，整数倍补空尾块）
- `tools/docdb/verify.py` — integrity_check / foreign_key_check / 版本 / UNIQUE(path) /
  compression 合法 / templateId 引用 / tooltip uri 解析 / 模板与 brotli Content 解码。
- `tools/docdb/pack.py` — 产出 `documentation.db.br` + `.sha256`（>95 MiB 分卷）。
- `core/documentation/` — 纯逻辑类 + 单测（`DocDbVersion`、`ContentTypeHeaders`、`RangeResponse`、
  `DocumentationPaths`）；模块 include 待 07b 阶段 1 的 `settings.gradle.kts` 改动落地后加入。

## 实跑结果

```
python3 tools/docdb/build.py --out build/docdb/documentation.db
  built build\docdb\documentation.db (86016 bytes): pages=4 templates=3 tooltips=5
  dictionary=3642 bytes version=3.0.0
  sha256=a0a97c064550bb418524cc9043aa1df168a7e0002f46144f3626fdbd681c0389

python3 tools/docdb/verify.py build/docdb/documentation.db
  version: 3.0.0
  counts: Content=4, Templates=3, Tooltips=5, TooltipCategories=1, ContentTypes=12
  PASS

python3 tools/docdb/pack.py build/docdb/documentation.db
  packed build\docdb\documentation.db.br (3551 bytes)
  sha256=0ba8c52aa304c37922993d51a45841fe8632a2f12f42cb2ac5e9c7c9e77dc590
  no split needed (< 95 MiB)
```

## 依赖与说明

- `brotli` CLI（支持 `-D` 字典；Python `brotli` 模块无字典接口），`PyYAML`。
- 字典与内容同代：每次 `build.py` 用当前字典重压全部内容；只换字典不重压会让 brotli 行不可解码。
- 设备调试覆盖：`adb push` 后必须 `adb shell touch`（mtime 比较）。
