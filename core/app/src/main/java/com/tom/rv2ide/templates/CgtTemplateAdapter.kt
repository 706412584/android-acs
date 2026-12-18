/*
 *  This file is part of AndroidIDE-ACS.
 *
 *  AndroidIDE-ACS is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE-ACS is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidIDE-ACS.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.tom.rv2ide.templates

import android.content.Context
import com.tom.androidcodestudio.project.manager.builder.LanguageType
import com.tom.rv2ide.templates.android.Template
import com.tom.rv2ide.templates.android.TemplateOptions
import com.tom.rv2ide.templates.preferences.Options
import com.tom.rv2ide.utils.TemplateRecipeExecutor
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 把 `.cgt` 归档中的 [ProjectTemplate] 适配成向导使用的 [Template]（06 阶段 1）。
 *
 * <p>`create` 把 [TemplateOptions] 的单值字段写入模板参数（项目名/包名/语言/minSdk/useKts/
 * 保存位置），再执行 zip 模板 recipe；动态参数仅应用于本次向导提交。
 */
class CgtTemplateAdapter(private val delegate: ProjectTemplate) : Template {
  internal val userParameters get() = delegate.widgets.mapNotNull { widget ->
    (widget as? ParameterWidget<*>)?.parameter?.takeIf {
      it.name == 0 && (it is StringParameter || it is BooleanParameter)
    }
  }

  internal fun withInputs(values: Map<Parameter<*>, Any>): Template = object : Template by this {
    override suspend fun create(context: Context, listener: AtcInterface.TemplateCreationListener?,
        options: TemplateOptions) {
      // 模板由注册表复用。仅在 TemplateProjectCreator 的创建互斥区内写入参数。
      try {
        values.forEach { (param, value) ->
          when (param) {
            is StringParameter -> param.setValue(value as String, notify = false)
            is BooleanParameter -> param.setValue(value as Boolean, notify = false)
          }
        }
        this@CgtTemplateAdapter.create(context, listener, options)
      } finally {
        values.keys.forEach { param ->
          when (param) {
            is StringParameter -> param.setValue(param.default, notify = false)
            is BooleanParameter -> param.setValue(param.default, notify = false)
          }
        }
      }
    }
  }

  override val displayName: String
    get() = delegate.templateNameStr.ifBlank { delegate.templateId }

  override val description: String
    get() = "外部模板 (.cgt)"

  override val templateId: String
    get() = delegate.templateId

  override val templateKind: String
    get() = "android"

  override val templateType: Template.TemplateType
    get() = Template.TemplateType.OTHER

  override fun configureOptions() {
    Options.resetToDefaults()
  }

  override suspend fun create(
      context: Context,
      listener: AtcInterface.TemplateCreationListener?,
      options: TemplateOptions,
  ) {
    withContext(Dispatchers.IO) {
      val projectDir = File(options.saveLocation, options.projectName)
      val existedBefore =
          projectDir.exists() && projectDir.listFiles()?.isNotEmpty() == true
      if (existedBefore) {
        withContext(Dispatchers.Main) {
          listener?.onTemplateCreated(false, "目录已存在且非空: $projectDir")
        }
        return@withContext
      }
      try {
        applyParameters(options)
        val result = delegate.recipe.execute(ContextRecipeExecutor(context))
            ?: error("Template recipe returned no result")
        projectDir.mkdirs()
        val message =
            if (result.hasErrorsWarnings) "Created ${options.projectName} with warnings"
            else "Created ${options.projectName}"
        withContext(Dispatchers.Main) {
          listener?.onTemplateCreated(true, message, projectDir)
        }
      } catch (e: Exception) {
        if (!existedBefore) runCatching { projectDir.deleteRecursively() }
        withContext(Dispatchers.Main) {
          listener?.onTemplateCreated(false, e.message ?: "Template creation failed")
        }
      }
    }
  }

  private fun applyParameters(options: TemplateOptions) {
    val saveLocationId = com.tom.rv2ide.resources.R.string.wizard_save_location
    for (widget in delegate.widgets) {
      val param = (widget as? ParameterWidget<*>)?.parameter ?: continue
      when {
        param.tooltipTag == "setup.project.name" && param is StringParameter ->
            param.setValue(options.projectName, notify = false)
        param.tooltipTag == "setup.package.name" && param is StringParameter ->
            param.setValue(options.packageId, notify = false)
        param.tooltipTag == "setup.project.language" && param is EnumParameter<*> ->
            setEnumValue(
                param,
                if (options.languageType == LanguageType.JAVA) Language.Java else Language.Kotlin,
            )
        param.tooltipTag == "setup.min.sdk" && param is EnumParameter<*> ->
            setEnumValue(
                param,
                Sdk.values().firstOrNull { it.api == options.minSdk } ?: Sdk.Lollipop,
            )
        param.tooltipTag == "setup.use.kts" && param is BooleanParameter ->
            param.setValue(options.useKts, notify = false)
        param.tooltipTag == "setup.init.git" && param is BooleanParameter ->
            param.setValue(false, notify = false)
        param.name == saveLocationId && param is StringParameter ->
            param.setValue(options.saveLocation.absolutePath, notify = false)
      }
    }
  }

  @Suppress("UNCHECKED_CAST")
  private fun <T : Enum<*>> setEnumValue(
      param: EnumParameter<*>,
      value: T,
  ) {
    (param as EnumParameter<T>).setValue(value, notify = false)
  }

  private class ContextRecipeExecutor(private val ctx: Context) : RecipeExecutor {
    private val delegate = TemplateRecipeExecutor()

    override val context: Context
      get() = ctx

    override fun copy(source: File, dest: File) = delegate.copy(source, dest)

    override fun save(source: String, dest: File) = delegate.save(source, dest)

    override fun openAsset(path: String): InputStream = delegate.openAsset(path)

    override fun copyAsset(path: String, dest: File) = delegate.copyAsset(path, dest)

    override fun copyAssetsRecursively(path: String, destDir: File) =
        delegate.copyAssetsRecursively(path, destDir)
  }

  companion object {
    /** 从已安装的 `.cgt` 提供者读取外部模板并适配。 */
    fun loadInstalled(): List<Template> {
      val provider = runCatching { ITemplateProvider.getInstance() }.getOrNull() ?: return emptyList()
      return provider.getTemplates().filterIsInstance<ProjectTemplate>().map(::CgtTemplateAdapter)
    }
  }
}
