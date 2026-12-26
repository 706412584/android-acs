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

## 发布（当前 `docdb-v2`）

App 更新入口（帮助中心 →「检查文档更新」）通过 `DocumentationDbUpdater.RELEASE_TAG`（当前 `docdb-v2`）调用 `MirrorSources.candidates(tag, ...)`
按渠道顺序下载，**期望的资产名固定为**：

| 资产 | 说明 |
|---|---|
| `documentation.db.br` | `pack.py` 产出的外层 Brotli 包（无字典；库内行才用共享字典） |
| `documentation.db.br.sha256` | `<sha256>  documentation.db.br`（`pack.py` 生成） |

流程（**尚未发布时不要执行上传，须得到明确授权**）：

```bash
# build.py 把 SOURCE_DATE_EPOCH 写进 changeTime；不固定则每次构建 sha256 都不同，
# 与 PINNED_SHA256 对不上。发布用固定值（2026-12-26 00:00 +0800），见下方当前摘要。
export SOURCE_DATE_EPOCH=1798214400
python tools/docdb/build.py --out build/docdb/documentation.db
python tools/docdb/verify.py build/docdb/documentation.db
python tools/docdb/pack.py build/docdb/documentation.db
# 把 pack.py 输出的 sha256 填入
# core/app/src/main/java/com/tom/rv2ide/documentation/DocumentationDbUpdater.kt 的 PINNED_SHA256
.\tools\publish-docdb.ps1 -DryRun     # 只校验本地文件/sha/常量，不联网
.\tools\publish-docdb.ps1             # 上传 GitHub android-acs 与 Gitee android-acs-mirror
```

当前 `docdb-v2` 发布摘要：`d01badbceb347b4f893e1d2e8f0d36d24e46be857d91e60387b5f88f247ce8f8`
（`SOURCE_DATE_EPOCH=1798257600`，`documentation.db.br` 45654 bytes，内容版本 3.1.0：10 篇双语新手教程）。
历史 `docdb-v1` 摘要：`80d26d48dbbbcb9b75e6bb2f4cda2e13baa417fbb2533039bcc6ea26768273bf`
（`SOURCE_DATE_EPOCH=1798214400`，21900 bytes，版本 3.0.0）；旧附件保留不删。

- 两侧必须**同名同内容**（`CLAUDE.md` 三源同步规则）；默认拒绝覆盖同名附件，确认覆盖加
  `-Replace`。App 的 `DocumentationDbUpdater` 先校验 sha256（`PINNED_SHA256` → 同 tag 的
  `.sha256` 侧车），不匹配/拿不到 sha256 都拒绝安装，再由 `DocumentationDbInstaller` 做完整性、
  版本不降级与原子替换。
- 更新内容包（同 `docdb-v1` 覆盖或新 tag）后必须同步更新 `PINNED_SHA256`（或由发布流程更新
  `.sha256` 资产）；旧版 App 钉着旧摘要，覆盖会让其校验失败，因此建议**新增 tag**并更新
  `DocumentationDbUpdater.RELEASE_TAG`。
- `pack.py` 在超过 95 MiB 时生成 `.part.NN` 分卷；App 当前按单文件下载，发布脚本遇到分卷会
  直接报错，需先扩展分卷下载（`MirrorSources.downloadParts`）。
- `build/docdb/documentation.db.br` 是外层普通 Brotli（`brotli -q 11 -w 24`，无 `-D`）；
  库内 `Content.brotli` / `Templates` 行才按 `CompressionDictionary` 共享字典压缩。
