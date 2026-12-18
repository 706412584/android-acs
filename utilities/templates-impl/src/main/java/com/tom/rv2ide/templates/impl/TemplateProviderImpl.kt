/*
 *  This file is part of AndroidIDE.
 *
 *  `.cgt` loading adapted from CodeOnTheGo `templates-impl/.../impl/TemplateProviderImpl.kt`
 *  (GPL-3.0, original copyright the AndroidIDE/CodeOnTheGo authors).
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.templates.impl

import com.google.auto.service.AutoService
import com.google.common.collect.ImmutableList
import com.tom.rv2ide.templates.ITemplateProvider
import com.tom.rv2ide.templates.Template
import com.tom.rv2ide.templates.impl.basicActivity.basicActivityProject
import com.tom.rv2ide.templates.impl.bottomNavActivity.bottomNavActivityProject
import com.tom.rv2ide.templates.impl.composeActivity.composeActivityProject
import com.tom.rv2ide.templates.impl.emptyActivity.emptyActivityProject
import com.tom.rv2ide.templates.impl.navDrawerActivity.navDrawerActivityProject
import com.tom.rv2ide.templates.impl.noActivity.noActivityProjectTemplate
import com.tom.rv2ide.templates.impl.noAndroidXActivity.noAndroidXActivityProject
import com.tom.rv2ide.templates.impl.tabbedActivity.tabbedActivityProject
import com.tom.rv2ide.templates.impl.withCpp.withCppProject
import com.tom.rv2ide.templates.impl.zip.TEMPLATE_ARCHIVE_EXTENSION
import com.tom.rv2ide.templates.impl.zip.ZipRecipeExecutor
import com.tom.rv2ide.templates.impl.zip.ZipTemplateReader
import com.tom.rv2ide.utils.Environment
import java.util.zip.ZipFile
import org.slf4j.LoggerFactory

/**
 * Default implementation of the [ITemplateProvider].
 *
 * Provides the legacy built-in templates plus all `.cgt` archives found in
 * [Environment.TEMPLATES_DIR]. A broken archive is recorded in [warnings] and never prevents the
 * remaining archives or built-in templates from loading.
 *
 * @author Akash Yadav
 */
@Suppress("unused")
@AutoService(ITemplateProvider::class)
class TemplateProviderImpl : ITemplateProvider {

  companion object {
    private val log = LoggerFactory.getLogger(TemplateProviderImpl::class.java)
  }

  private val templates = mutableMapOf<String, Template<*>>()

  /** Non-fatal problems encountered while loading `.cgt` archives. */
  val warnings: MutableList<TemplateWarning> = mutableListOf()

  init {
    reload()
  }

  private fun builtInTemplates() =
      // @formatter:off
      arrayOf(
          noActivityProjectTemplate(),
          emptyActivityProject(),
          withCppProject(),
          basicActivityProject(),
          navDrawerActivityProject(),
          bottomNavActivityProject(),
          tabbedActivityProject(),
          noAndroidXActivityProject(),
          composeActivityProject(),
      )

  private fun initializeTemplates() {
    builtInTemplates().forEach { template -> templates[template.templateId] = template }

    val folder = Environment.TEMPLATES_DIR ?: return
    val list =
        folder.listFiles { file ->
          file.extension.equals(TEMPLATE_ARCHIVE_EXTENSION, ignoreCase = true)
        } ?: return

    for (zipFile in list) {
      try {
        val zipTemplates =
            ZipTemplateReader.read(zipFile, warnings) { json, params, path, data, defModule ->
              ZipRecipeExecutor({ ZipFile(zipFile) }, json, params, path, data, defModule)
            }

        for (t in zipTemplates) {
          templates[t.templateId] = t
        }
      } catch (e: Exception) {
        warnings.add(
            TemplateWarning(
                R.string.template_read_error_archive_load,
                listOf(zipFile, e.message),
            )
        )
        log.error("Failed to load template from archive: $zipFile", e)
      }
    }
  }

  // @formatter:on

  override fun getTemplates(): List<Template<*>> {
    return ImmutableList.copyOf(templates.values)
  }

  override fun getTemplate(templateId: String): Template<*>? {
    return templates[templateId]
  }

  override fun reload() {
    release()
    warnings.clear()
    initializeTemplates()
  }

  override fun release() {
    templates.forEach { it.value.release() }
    templates.clear()
  }
}
