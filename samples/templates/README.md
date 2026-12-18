# 示例 `.cgt` 模板

- `HelloTemplate.cgt` 由 `tools/cgt-export/cgt_export.py --preset hello-kotlin` 生成，
  用于格式验证、CI golden diff 与 `templates-v1` 示例发布。
- 手工模板示例（`CgtTemplateBuilder` 生成）：见 `utilities/templates-impl/src/test` 的
  `CgtTemplateBuilderTest` / `ZipTemplateFlowTest`，以及仓库 `docs/templates.md` 的模板作者指南。
- 三源同步：发布时同一资产名 `HelloTemplate.cgt` 同时上传 GitHub Release（`templates-v1`）与
  Gitee 镜像；目录 `catalog.json` 记录 sha256/size，客户端经 `MirrorSources` 按渠道选源。
