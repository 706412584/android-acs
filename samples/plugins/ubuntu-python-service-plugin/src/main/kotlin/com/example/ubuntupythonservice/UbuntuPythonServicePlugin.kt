package com.example.ubuntupythonservice

import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.extensions.PluginSettingsEntry
import org.appdevforall.codeonthego.plugins.extensions.SettingsExtension

/**
 * 示例插件：在「设置 → 插件」里提供一个页面，通过 `IdeUbuntuService` 在宿主现有
 * Ubuntu（proot）环境执行一次性命令，并启动/查询/停止一个本地 Python HTTP 服务。
 */
class UbuntuPythonServicePlugin : SettingsExtension {
  private var context: PluginContext? = null

  override fun initialize(context: PluginContext): Boolean {
    this.context = context
    contextRef = context
    return true
  }

  override fun activate(): Boolean {
    context?.logger?.info("Ubuntu Python service sample active")
    return true
  }

  override fun deactivate(): Boolean = true

  override fun dispose() {
    context = null
    contextRef = null
  }

  override fun getSettingsEntries(): List<PluginSettingsEntry> =
    listOf(
      PluginSettingsEntry(
        id = "service",
        title = "Ubuntu Python 服务",
        summary = "在 Ubuntu 中执行命令并启动本地 HTTP 服务",
        fragmentClassName = UbuntuPythonServiceFragment::class.java.name,
        order = 500,
      ),
    )

  companion object {
    const val PLUGIN_ID = "sample.ubuntu-python-service"

    /** 供设置页 Fragment（同一插件 ClassLoader）取服务；插件禁用/卸载时清空。 */
    @Volatile internal var contextRef: PluginContext? = null
  }
}
