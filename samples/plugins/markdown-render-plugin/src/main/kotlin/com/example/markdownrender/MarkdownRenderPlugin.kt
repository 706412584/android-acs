package com.example.markdownrender

import java.io.File
import java.util.Locale
import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.extensions.FileOpenExtension
import org.appdevforall.codeonthego.plugins.services.IdeUIService

/**
 * 示例插件：通过 [FileOpenExtension] 接管 Markdown 文件，并调用
 * [IdeUIService.openPluginScreen] 在宿主提供的全屏容器里打开渲染预览。
 *
 * <p>宿主侧只负责通用的「询问打开扩展 → 启动插件页面宿主 → 按插件 ClassLoader
 * 挂载 Fragment」；Markdown 转 HTML、主题样式和 WebView 全部由本插件自己实现。
 */
class MarkdownRenderPlugin : FileOpenExtension {

  private var context: PluginContext? = null

  override fun initialize(context: PluginContext): Boolean {
    this.context = context
    return true
  }

  override fun activate(): Boolean {
    context?.logger?.info("Markdown render plugin active")
    return true
  }

  override fun deactivate(): Boolean = true

  override fun dispose() {
    pendingFile = null
    context = null
  }

  override fun canHandleFileOpen(file: File): Boolean {
    if (!file.isFile) return false
    return file.extension.lowercase(Locale.ROOT) in MARKDOWN_EXTENSIONS
  }

  override fun handleFileOpen(file: File): Boolean {
    if (!canHandleFileOpen(file)) return false
    val uiService = context?.services?.get(IdeUIService::class.java) ?: return false
    pendingFile = file
    val fragmentClassName = MarkdownRenderFragment::class.java.name
    // 优先在编辑器标签栏内打开渲染预览；旧宿主不支持 openEditorTab 时回退全屏页面。
    var opened =
        uiService.openEditorTab(
            PLUGIN_ID,
            fragmentClassName,
            file.name,
            file = file,
        )
    if (!opened) {
      opened = uiService.openPluginScreen(PLUGIN_ID, fragmentClassName, file.name)
    }
    if (!opened) {
      pendingFile = null
      context?.logger?.warn("Unable to open markdown preview tab for ${file.name}")
    }
    return opened
  }

  companion object {
    const val PLUGIN_ID = "sample.markdown-render"

    private val MARKDOWN_EXTENSIONS = setOf("md", "markdown", "mdown", "mkd")

    /** Fragment 与插件主类由同一个插件 ClassLoader 加载，静态字段可安全共享。 */
    @Volatile
    internal var pendingFile: File? = null
  }
}
