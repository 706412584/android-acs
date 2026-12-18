# tools/cgt-export

06 阶段 4 的离线 `.cgt` 导出/打包工具（非 app 运行时）：

```bash
python tools/cgt-export/cgt_export.py --preset hello-kotlin --out samples/templates
python tools/cgt-export/cgt_export.py --preset hello-kotlin --out samples/templates --check
python -m unittest discover -s tools/cgt-export -p "test_*.py"
```

- 输出与 `CgtTemplateBuilder` 相同的归档结构：`templates.json` +
  `<dirName>/template/template.json` + `<path>.peb`（Pebble 渲染模板）+ 静态文件。
- 时间戳固定 1980-02-01、条目顺序固定，重复构建逐字节一致；`--check` 用于 CI golden 校验。
- 示例产物 `samples/templates/HelloTemplate.cgt` 作为 `templates-v1` 的示例资产来源；
  发布时需按仓库三源同步规则同时上传 GitHub 与 Gitee（tag 与资产名一致）。
- 复杂内置模板（Flutter/RN/CMP/UbuntuService/MCU/QuickDevelop/NativeCpp/GameActivity/LibGdx）
  含动态安装/原生/特殊运行时逻辑，不在此导出，继续以内置 Kotlin 模板存在。
