package com.example.docsample

import org.appdevforall.codeonthego.plugins.IPlugin
import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.extensions.DocumentationExtension
import org.appdevforall.codeonthego.plugins.extensions.PluginTooltipButton
import org.appdevforall.codeonthego.plugins.extensions.PluginTooltipEntry

/**
 * 04 Phase 4 示例：通过 [DocumentationExtension] 贡献 1 条 tooltip 与 1 个 Tier 3 HTML 页面。
 *
 * <p>宿主加载后写入 `documentation.db`：
 * - tooltip 分类 `plugin_sample.doc-contribution`，tag `overview`，按钮指向相对路径
 *   `index.html`（宿主解析为 `plugin/sample.doc-contribution/index.html`）；
 * - Tier 3 资产目录 `docs`（APK `assets/docs/`）里的页面写入
 *   `plugin/sample.doc-contribution/index.html`，可由帮助中心/WebView 经
 *   `http://localhost:6174/plugin/sample.doc-contribution/index.html` 打开。
 */
class DocContributionPlugin : IPlugin, DocumentationExtension {
  private var context: PluginContext? = null

  override fun initialize(context: PluginContext): Boolean {
    this.context = context
    return true
  }

  override fun activate(): Boolean {
    context?.logger?.info("Doc contribution sample active")
    return true
  }

  override fun deactivate(): Boolean = true

  override fun dispose() {}

  override fun getTooltipCategory(): String = "plugin_sample.doc-contribution"

  override fun getTooltipEntries(): List<PluginTooltipEntry> =
      listOf(
          PluginTooltipEntry(
              tag = "overview",
              summary = "Doc Contribution sample contributes IDE documentation.",
              detail =
                  "The host writes this tooltip and the linked Tier 3 page into documentation.db " +
                      "and removes both when the plugin is uninstalled.",
              buttons =
                  listOf(
                      PluginTooltipButton(
                          description = "Open sample page",
                          uri = "index.html",
                          order = 1,
                      )),
          ))

  override fun getTier3DocsAssetPath(): String = "docs"
}
