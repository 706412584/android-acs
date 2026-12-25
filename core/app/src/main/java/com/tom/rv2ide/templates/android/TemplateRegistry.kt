/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.templates.android

/*
 * @author Mohammed-baqer-null @ https://github.com/Mohammed-baqer-null
 */

object TemplateRegistry {
  private val templates = mutableListOf<Template>()

  init {
    // Register all templates here
    register(NoActivity())
    register(BasicActivity())
    register(EmptyActivity())
    register(ComposeEmptyActivity())
    register(BottomNavigationActivity())
    register(NavigationDrawerActivity())
    register(ResponsiveActivity())
    register(GameActivity())
    register(NativeCpp())
    register(LibGdx())
    register(QuickDevelop())
    register(ComposeMultiplatform())
    register(ReactNative())
    register(Flutter())
    // 独立 Ubuntu 服务 App：自带 proot + 最小 Ubuntu/PHP rootfs，不依赖 ACS 运行
    register(UbuntuServiceTemplate())
    // 单片机固件工程：纯 C + 烧录指引（无 Gradle），烧录走 AI 助手 mcu_* 工具族
    register(McuEsp32Template())
    register(McuStm32Template())
    // register(FullscreenActivity())
    // register(TabbedActivity())
    // register(ScrollingActivity())
    // register(EmptyComposeActivity())
    // register(BlankFragment())
    // register(ListFragment())
    // register(CppProject())
  }

  private fun register(template: Template) {
    templates.add(template)
  }

  /**
   * 全部模板，**跨平台模板排最后**。
   *
   * <p>排序放在这里而不是注册处：注册顺序表达的是「代码组织顺序」，而展示顺序是
   * 产品决策。两者分开后，将来调整展示顺序不必动注册表。
   *
   * <p>稳定排序：跨平台组内与其余组内都保持注册顺序。
   */
  fun getAllTemplates(): List<Template> =
      sortForDisplay(templates + externalTemplates())

  fun getTemplateByName(displayName: String): Template? {
    return templates.find { it.displayName == displayName }
        ?: externalTemplates().find { it.displayName == displayName }
  }

  /**
   * 按 id 取模板（AI 创建项目工具的 template_id 入口）。
   *
   * <p>id 即实现类 simpleName（见 [Template.templateId]），与向导的模板判定逻辑同一套
   * 命名。取 null 表示模板不存在，调用方应报错并引导先 list 模板。
   */
  fun getTemplateById(templateId: String): Template? {
    return templates.find { it.templateId == templateId }
        ?: externalTemplates().find { it.templateId == templateId }
  }

  /** 重新加载已安装的 `.cgt` 外部模板（导入/卸载后调用）。 */
  fun reloadExternal() {
    runCatching { com.tom.rv2ide.templates.ITemplateProvider.getInstance(true) }
  }

  private fun externalTemplates(): List<Template> {
    val cgt =
        runCatching { com.tom.rv2ide.templates.CgtTemplateAdapter.loadInstalled() }
            .getOrDefault(emptyList())
    // 01 P2：已启用插件通过 ProjectExtension 贡献的项目模板（命名空间 `plugin.<id>.<templateId>`）。
    val plugin =
        runCatching {
              com.tom.rv2ide.plugins.host.PluginProjectExtensionBridge.listTemplates(
                  com.tom.rv2ide.plugins.host.PluginHostRuntime.getManager()
              ).map { com.tom.rv2ide.templates.PluginTemplateAdapter(it) }
            }
            .getOrDefault(emptyList())
    return cgt + plugin
  }
}

/**
 * 向导列表的展示排序：跨平台模板置底，其余保持原序（稳定）。
 *
 * <p>抽成顶层函数是为了可 JVM 单测——[TemplateRegistry] 是 object 且注册的模板
 * 都依赖 Android Context 构造，测试无法直接驱动它；而排序规则本身是纯函数，
 * 值得被钉住（它是用户可见的产品决策，不是实现细节）。
 */
internal fun sortForDisplay(templates: List<Template>): List<Template> =
    templates.sortedBy { if (it.isCrossPlatform) 1 else 0 }
