# tools/docdb — 离线文档数据库工具链

构建、校验并打包 `documentation.db`（schema v3，与 CoGo v3 兼容）。设计见
`docs/cogo-port/04-documentation-db.md`。App 运行时只读该库；内容由本工具链生成，不复制
CoGo 的数据/代码。

## 依赖

- Python 3（标准库 `sqlite3`）
- `PyYAML`（解析 tooltips）
- `brotli` CLI（**必须**支持 `-D` 字典；Python `brotli` 模块没有字典接口）。可用
  `BROTLI_CLI=/path/to/brotli` 指定。

## 命令

```bash
python tools/docdb/gen_api_reference.py           # 从 plugin-api 快照生成 API 参考页
python tools/docdb/gen_api_reference.py --check   # CI 用：页面与快照不一致时退出 1
python tools/docdb/build.py --out build/docdb/documentation.db
python tools/docdb/verify.py build/docdb/documentation.db
python tools/docdb/pack.py build/docdb/documentation.db
```

## Plugin API 参考页（gen_api_reference.py）

输入 `plugin-api/api/plugin-api.snapshot.txt`（`tools/plugin-api-snapshot.py` 生成的源码级
公共声明快照，712 条），生成 `content/pages/api-reference.html`（包索引）与
`content/pages/api-<包名>.html`（每个包一页，按源文件分节列出类型与公共成员）。输出是确定性
的；`--check` 在页面缺失/过期/多余时退出 1。CI 的 `docdb.yml` 在构建数据库前先跑 `--check`，
且 `plugin-api/api/plugin-api.snapshot.txt` 变更也会触发该工作流。

API 参考页是 `Content` 行（path `i/api-reference.html`、`i/api-<包名>.html`），`index.html`
里有入口链接；页面内链接用同目录相对路径（`api-reference.html` / `index.html`）。

产物：`build/docdb/documentation.db`、`documentation.db.br`、`documentation.db.br.sha256`
（>95 MiB 时额外生成 `*.part.NN`，两侧同名同步）。

## 内容格式

- `content/pages/` 下的 HTML 和 CSS 写入 `Content` 的 `i/<文件名>`。中文指南用 `*.zh.html`（`zh-CN`），旧库缺少该页时回退同名英文页。
- APK 内置库用 `python tools/docdb/build.py --plain --out core/app/src/main/assets/data/common/docdb/documentation.db` 生成；同版本更新依赖 `LastChange` 中较新的 `wholedb` 时间。下述 Brotli 校验针对压缩库。
- `content/templates/*.peb` → `Templates` 行（v3 起用同一字典 Brotli 压缩）。
- `content/tooltips/*.yaml` → `TooltipCategories` / `TooltipTexts` / `Tooltips` / `TooltipButtons`
  与去重表；`buttons[].uri` 必须指向存在的 `Content.path`（或外部 `://` URL）。
- `content/bookshelf.yaml` → `BookCategories` / `Bookshelf` 种子数据（`/pr/bs` 的 bookshelf
  模板上下文）；每本书的 `path` 必须指向存在的 `Content.path`。`content/templates/bookshelf.peb`
  是 `/pr/bs` 渲染使用的模板。
- 字典：默认从内容派生（确定性，≤4 KiB）；可放 `content/dictionary.bin` 或 `--dict` 指定。
  **字典与压缩数据必须同代**——只换字典不重压内容会让所有 brotli 行不可解码；`build.py`
  每次都用当前字典重新压缩全部内容。

## 版本与压缩

- `DocumentationDatabaseVersion` 恰好一行：当前 `3.0.0`（major 3 = keyed tooltips + 模板压缩；
  major ≥ 2 = `Content` 的 brotli 行用共享字典）。
- 文本类型（`text/html`、`text/css`、`application/javascript`、`text/plain`、
  `application/json`、`image/svg+xml`）压缩方式为 `brotli`；图片/字体/PDF 为 `none`。
- 超过 1 MiB 的内容按 1 MiB 分片，续行 path 为 `path-1`、`path-2`…；长度恰为整数倍时补一个
  空尾块（与 CoGo 行为一致）。读取端重组后再解码。

## 校验（verify.py）

`PRAGMA integrity_check` / `foreign_key_check`；版本单行且 major=3；`Content.path` 有 UNIQUE
索引；`ContentTypes.compression` 合法；`templateId` 引用存在；tooltip 按钮 uri 能在
`Content.path` 找到；`LastChange` 非空；所有 brotli `Content`（按分片重组）与 `Templates`
都能用库内字典解码。输出行数/版本/大小/sha256。

## 调试覆盖（设备）

```bash
adb push build/docdb/documentation.db /sdcard/Download/documentation.db
adb shell touch /sdcard/Download/documentation.db   # adb push 保留源 mtime，必须 touch
```

App 侧调试覆盖仅 debug 构建/开发者开关启用，比较 `(mtime, size)`；详见 04 专题 Phase 2。

## 发布

小包（几 MB）直接上传 GitHub `android-acs` 与 Gitee `android-acs-mirror` 同名同内容；
按 `CLAUDE.md` 三源同步规则执行，sha256 钉死在 `ReleaseAssets` 或 manifest 中。
