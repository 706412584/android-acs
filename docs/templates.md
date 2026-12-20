# 模板（`.cgt`）格式与作者指南

> 设计参考：`docs/cogo-port/06-templates.md`。内核：`utilities/templates-api` + `utilities/templates-impl`；
> 远程目录/校验：`core/app/.../templates/cgt/catalog`；导出工具：`tools/cgt-export/`。

## 1. 归档结构

`.cgt` 是 zip 文件，根目录为索引 `templates.json`：

```
<Name>.cgt
├── templates.json                     # { "templates": [ { "path": "MyTemplate" } ], "displayName": "..." }
└── MyTemplate/
    ├── template/
    │   ├── template.json              # 模板元数据 + 参数声明
    │   └── thumb.png                  # 可选缩略图
    ├── README.md.peb                  # Pebble 渲染的文本文件（渲染后去掉 .peb）
    ├── app/build.gradle.peb
    └── settings.gradle                # 静态文件（原样复制）
```

- 文本模板文件以 `.peb` 结尾，由 `ZipRecipeExecutor` 用 Pebble 渲染后写入同名去掉 `.peb` 的文件。
  普通文本里的 `{{` / `{%` / `{#` 需转义为 `${{` / `${%` / `${#`（`CgtTemplateBuilder.addTemplateFile`
  与 `tools/cgt-export/cgt_export.py` 会自动转义）。
- 路径禁止绝对路径、`..` 穿越与控制字符；归档校验限制条目数（10000）、单条目 100MiB、总解压 200MiB。

## 2. `template.json` 字段

```json
{
  "name": "Hello Template",
  "description": "Minimal Android project",
  "version": "1.0.0",
  "parameters": {
    "required": {
      "appName": { "identifier": "APP_NAME" },
      "packageName": { "identifier": "PACKAGE_NAME" },
      "saveLocation": { "identifier": "SAVE_LOCATION" }
    },
    "optional": {
      "language": { "identifier": "LANGUAGE" },
      "minsdk": { "identifier": "MIN_SDK" }
    },
    "user": {
      "text": [{ "label": "作者", "identifier": "AUTHOR", "default": "you" }],
      "checkbox": [{ "label": "启用日志", "identifier": "ENABLE_LOG", "default": true }]
    }
  },
  "system": {
    "agpVersion": { "identifier": "AGP_VERSION" },
    "kotlinVersion": { "identifier": "KOTLIN_VERSION" },
    "gradleVersion": { "identifier": "GRADLE_VERSION" },
    "compileSdk": { "identifier": "COMPILE_SDK" },
    "targetSdk": { "identifier": "TARGET_SDK" },
    "javaSourceCompat": { "identifier": "JAVA_SOURCE_COMPAT" },
    "javaTargetCompat": { "identifier": "JAVA_TARGET_COMPAT" },
    "javaTarget": { "identifier": "JAVA_TARGET" }
  }
}
```

- `system` 标识符由向导/创建器填入当前 IDE 工具链版本；`user` 参数在创建工程向导中展示。
- ACS 扩展标识符：`ACS_CGT_PATH` / `ACS_CGT_DIRECTORY`（见 `ZipTemplateConstants.kt`）。
- `experimental: true` 的模板条目在实验开关关闭时被跳过。

## 3. 构建模板

### 插件内（`CgtTemplateBuilder`）

```kotlin
val cgt =
    CgtTemplateBuilder("My Template")
        .description("示例")
        .version("1.0.0")
        .showPackageNameOption()
        .showMinSdkOption()
        .addTextParameter("作者", "AUTHOR", "you")
        .addTemplateFile("README.md", "# \${{ APP_NAME }}\n包名: \${{ PACKAGE_NAME }}\n")
        .addStaticFile("settings.gradle", "rootProject.name = 'App'\ninclude ':app'\n")
        .build(outputDir)
// 再通过 IdeTemplateService.registerTemplate(cgt) 注册（禁用/卸载自动清理）
```

### 离线导出示例（`tools/cgt-export`）

```bash
python tools/cgt-export/cgt_export.py --preset hello-kotlin --out samples/templates
python tools/cgt-export/cgt_export.py --preset hello-kotlin --out samples/templates --check
python -m unittest discover -s tools/cgt-export -p "test_*.py"
```

产物 `samples/templates/HelloTemplate.cgt` 是仓库内 golden 示例；时间戳固定 1980-02-01，重复构建逐字节一致。
复杂内置模板（Flutter/RN/CMP/UbuntuService/MCU/QuickDevelop/NativeCpp/GameActivity/LibGdx）含动态依赖/
原生/特殊运行时，不导出，继续内置。

## 4. 安装、目录与发布

- 安装入口：`TemplateInstaller`（原子 staging/backup/替换、保留名 `core` 拒绝、校验归档）；
  数据层仓库：`templates.manager.TemplateRepositoryImpl`（已安装 + 下载目录扫描、`core.cgt` 排除、
  `plugin_` 前缀来源）、`TemplateCollectionRepositoryImpl`（校验/冲突/安装/`installs` 流）、
  `DownloadFilesRepositoryImpl`（下载目录按最新排序，跳过 MediaProvider `.pending-`/`.trashed-` 占位）。
- 远程目录：`templates-v1` 的 `catalog.json`（每项必填 `sha256`/`size`，可选 ECDSA 签名）与同名 `.cgt` 资产；
  客户端经 `MirrorSources` 按渠道选源（常规 GitHub → Gitee → 转发站；CN Gitee 优先），下载后
  `TemplatePackageVerifier` 校验大小/SHA-256/签名/归档安全。
- 发布要求（与 CLAUDE.md 三源同步规则一致）：同一 tag（`templates-v1`）下 GitHub 与 Gitee 资产**同名同内容**，
  `catalog.json` 两处（Gitee raw + 仓库内 GitHub 版）由 `tools/gen-acs-manifests.py` 同步生成。
