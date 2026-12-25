# doc-contribution-plugin（示例插件）

04 Phase 4 的 `DocumentationExtension` 示例：贡献 1 条 tooltip + 1 个 Tier 3 HTML 页面。

- `getTooltipEntries()` 返回 tag `overview`（按钮 `uri = "index.html"` → 宿主命名空间化为
  `plugin/sample.doc-contribution/index.html`）；
- `getTier3DocsAssetPath()` 返回 `docs`，APK 的 `assets/docs/index.html` 写入 `documentation.db`
  的 `Content` 表（`compression = 'brotli'` 的内容类型按数据库共享字典压缩）；
- 插件加载/卸载时宿主自动写入/清理；数据库版本 < 3 时拒绝写入并记日志。

## 构建

仓库内（已 checkout 本仓库，使用本地 `includeBuild` 的 `plugin-builder`）：

```bash
JAVA_HOME=/path/to/jdk17 ./gradlew -p samples/plugins/doc-contribution-plugin assemblePlugin --offline
```

离线/设备端（使用 `plugin-maven-repo.zip` 解压出的本地仓库）：

1. 在仓库根生成/解压离线仓库（已发布资产也可从 `plugin-api-latest` Release 下载）：

   ```bash
   ./gradlew :plugin-api:createPluginApiJar
   ./gradlew -p plugin-api/plugin-builder publishAllPublicationsToPluginMavenRepoRepository
   python tools/plugin-sdk-package.py
   unzip build/plugin-sdk/plugin-maven-repo.zip -d build/plugin-sdk/plugin-maven-repo
   ```

2. 本示例的 `settings.gradle.kts` 会自动把 `../../../build/plugin-sdk/plugin-maven-repo`
   加入 `pluginManagement` 与 `dependencyResolutionManagement` 的仓库；设备上把
   `plugin-maven-repo.zip` 解压到对应目录或改 `localRepo` 路径即可。
3. 执行：

   ```bash
   JAVA_HOME=/path/to/jdk17 ./gradlew -p samples/plugins/doc-contribution-plugin assemblePlugin --offline
   ```

产出 `samples/plugins/doc-contribution-plugin/build/plugin/doc-contribution-plugin.cgp`。

## 安装与验证

1. 设置 → 工作方式 → 插件管理 → 安装插件，选择上面的 `.cgp` 并启用（需各平台安装的
   `documentation.db` 版本 ≥ 3，首次启动会自动装好 seed 库）。
2. 打开 `HelpActivity`（主页文档入口）或直接访问本地文档 URL 验证 Tier 3 页面：
   `http://localhost:6174/plugin/sample.doc-contribution/index.html`。
3. tooltip 数据可用 `plugin_sample.doc-contribution` 分类、tag `overview` 查询；
   插件内也可通过 `context.services.get(IdeTooltipService::class.java)`
   `showTooltip(anchorView, "overview")` 显示。
4. 示例页面 `DocContributionFragment`（`SettingsExtension` 条目 `tooltip`）提供一个
   「显示插件 tooltip」按钮：点击后以按钮为 anchor 调用
   `IdeTooltipService.showTooltip(anchorView, "overview")`，宿主弹出 `overview` tooltip
   （Level 0 summary →「+ 查看更多」→ Level 1 detail +「Open sample page」→ 打开 Tier 3 页面）。
   宿主当前未在设置页渲染 `SettingsExtension` 行，可经 `PluginScreenActivity` 直接打开：

   ```bash
   adb shell am start -n dev.acs.ide/com.tom.rv2ide.activities.PluginScreenActivity \
     --es org.appdevforall.codeonthego.plugins.extra.PLUGIN_ID sample.doc-contribution \
     --es org.appdevforall.codeonthego.plugins.extra.FRAGMENT_CLASS_NAME com.example.docsample.DocContributionFragment \
     --es org.appdevforall.codeonthego.plugins.extra.TITLE "Doc Contribution"
   ```

5. 卸载插件后该页面与 tooltip 行被清理；日志中搜索 `PluginDocManager` 可见写入/清理记录。
