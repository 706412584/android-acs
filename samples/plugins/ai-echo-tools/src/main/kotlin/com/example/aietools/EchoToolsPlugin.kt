package com.example.aietools

import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import org.appdevforall.codeonthego.plugins.IPlugin
import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.PluginLifecycleListener
import org.appdevforall.codeonthego.plugins.services.SharedServices
import org.appdevforall.codeonthego.plugins.services.ToolSourceRegistry

/**
 * 09 阶段 4 示例：通过 ToolSourceRegistry 贡献一个 echo 工具。
 *
 * <p>只依赖 `plugin-api` 公共面。工具参数/返回值全部是 JDK 类型（String/Map/List），
 * 符合跨插件类加载器边界的值类型约束。宿主未启用 ai-core 路由器时等待其激活回调再注册，
 * 停用时注销并移除监听器。
 */
class EchoToolsPlugin : IPlugin {
  private var context: PluginContext? = null
  private val registered = AtomicBoolean(false)
  private val source = EchoToolSource()

  private val lifecycle =
      object : PluginLifecycleListener {
        override fun onPluginActivated(pluginId: String) {
          if (pluginId == AI_CORE_PLUGIN_ID) registerIfPossible()
        }

        override fun onPluginDeactivated(pluginId: String) {
          if (pluginId == AI_CORE_PLUGIN_ID) registered.set(false)
        }

        override fun onPluginUninstalled(pluginId: String) {
          if (pluginId == AI_CORE_PLUGIN_ID) registered.set(false)
        }
      }

  override fun initialize(context: PluginContext): Boolean {
    this.context = context
    return true
  }

  override fun activate(): Boolean {
    val ctx = context ?: return false
    ctx.addPluginLifecycleListener(lifecycle)
    registerIfPossible()
    return true
  }

  override fun deactivate(): Boolean {
    val ctx = context
    runCatching { ctx?.removePluginLifecycleListener(lifecycle) }
    val registry = resolveRegistry()
    if (registry != null && registered.compareAndSet(true, false)) {
      runCatching { registry.unregisterToolSource(source) }
    }
    return true
  }

  override fun dispose() {
    deactivate()
  }

  private fun registerIfPossible() {
    val registry = resolveRegistry()
    if (registry == null) {
      context?.logger?.info("Echo tools waiting for the AI router plugin")
      return
    }
    if (registered.compareAndSet(false, true)) {
      runCatching { registry.registerToolSource(source) }
          .onFailure {
            registered.set(false)
            context?.logger?.error("Failed to register echo tool source", it)
          }
    }
  }

  private fun resolveRegistry(): ToolSourceRegistry? =
      runCatching {
            SharedServices.get(ToolSourceRegistry::class.java)
                ?: context?.getPluginService(AI_CORE_PLUGIN_ID, ToolSourceRegistry::class.java)
          }
          .getOrNull()

  private class EchoToolSource : ToolSourceRegistry.ToolSource {
    override fun getProviderId(): String = "sample.ai-echo-tools"

    override fun getDisplayName(): String = "Echo Tools (Sample)"

    override fun listTools(): List<ToolSourceRegistry.ToolSpec> = listOf(EchoTool())

    override fun invoke(invocation: ToolSourceRegistry.ToolInvocation): CompletableFuture<ToolSourceRegistry.ToolOutcome> {
      val text = (invocation.arguments["text"] as? String).orEmpty()
      val output = "Echo: $text"
      return CompletableFuture.completedFuture(
          object : ToolSourceRegistry.ToolOutcome {
            override fun getOutput(): String = output

            override fun isSuccess(): Boolean = true
          },
      )
    }
  }

  private class EchoTool : ToolSourceRegistry.ToolSpec {
    override fun getName(): String = "echo"

    override fun getDescription(): String = "Echoes the given text back to the model (sample tool)."

    override fun getParametersSchema(): Map<String, Any> =
        mapOf(
            "type" to "object",
            "properties" to mapOf("text" to mapOf("type" to "string", "description" to "Text to echo")),
            "required" to listOf("text"),
        )

    override fun isReadOnly(): Boolean = true

    override fun requiresApproval(): Boolean = false
  }

  private companion object {
    const val AI_CORE_PLUGIN_ID = "org.appdevforall.codeonthego.plugins.aicore"
  }
}
