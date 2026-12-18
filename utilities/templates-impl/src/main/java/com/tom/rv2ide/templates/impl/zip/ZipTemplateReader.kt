/*
 *  This file is part of AndroidIDE.
 *
 *  Ported from CodeOnTheGo `templates-impl/.../impl/zip/ZipTemplateReader.kt`
 *  (GPL-3.0, original copyright the AndroidIDE/CodeOnTheGo authors).
 *  Adapted to AndroidIDE-ACS package names, resources and `Experiments`.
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

package com.tom.rv2ide.templates.impl.zip

import com.google.gson.Gson
import com.tom.rv2ide.templates.CheckBoxWidget
import com.tom.rv2ide.templates.ModuleTemplateData
import com.tom.rv2ide.templates.Parameter
import com.tom.rv2ide.templates.ProjectTemplate
import com.tom.rv2ide.templates.ProjectTemplateData
import com.tom.rv2ide.templates.ProjectTemplateRecipeResult
import com.tom.rv2ide.templates.TemplateRecipe
import com.tom.rv2ide.templates.TextFieldWidget
import com.tom.rv2ide.templates.Widget
import com.tom.rv2ide.templates.base.baseZipProject
import com.tom.rv2ide.templates.booleanParameter
import com.tom.rv2ide.templates.impl.R
import com.tom.rv2ide.templates.impl.TemplateWarning
import com.tom.rv2ide.templates.projectNameParameter
import com.tom.rv2ide.templates.stringParameter
import com.tom.rv2ide.utils.Experiments
import java.io.File
import java.util.zip.ZipFile
import org.slf4j.LoggerFactory

/**
 * Reads `.cgt` template archives.
 *
 * A `.cgt` archive is a zip file with a root `templates.json` index. Each entry in the index
 * references `<path>/template/template.json` (template metadata + parameters) and optionally
 * `<path>/template/thumb.png`.
 */
object ZipTemplateReader {
  private val log = LoggerFactory.getLogger(ZipTemplateReader::class.java)

  private val gson = Gson()

  /**
   * Reads all templates declared by [zipFile].
   *
   * Non-fatal problems are appended to [warnings]; a broken archive or entry never prevents the
   * remaining archives/templates from loading.
   */
  fun read(
      zipFile: File,
      warnings: MutableList<TemplateWarning>,
      recipeFactory:
          (
              TemplateJson,
              MutableMap<String, Parameter<*>>,
              String,
              ProjectTemplateData,
              ModuleTemplateData,
          ) -> TemplateRecipe<ProjectTemplateRecipeResult>,
  ): List<ProjectTemplate> {
    val templates = mutableListOf<ProjectTemplate>()

    try {
      ZipFile(zipFile).use { zip ->
        val indexEntry = zip.getEntry(ARCHIVE_JSON)
        if (indexEntry == null) {
          warnings.add(
              TemplateWarning(
                  R.string.template_read_error_archive_json,
                  listOf(zip.name, ARCHIVE_JSON),
              )
          )
          return templates
        }

        val indexJson =
            zip.getInputStream(indexEntry).bufferedReader().use {
              gson.fromJson(it, TemplatesIndex::class.java)
            }

        val refs = indexJson?.templates
        if (refs == null) {
          warnings.add(
              TemplateWarning(
                  R.string.template_read_error_archive_json,
                  listOf(zip.name, ARCHIVE_JSON),
              )
          )
          return templates
        }

        for (templateRef in refs) {
          try {
            val basePath = templateRef.path.replace('\\', '/')
            log.debug("basePath: $basePath")

            if (basePath.isBlank() || !isValidTemplatePath(basePath)) {
              warnings.add(
                  TemplateWarning(
                      R.string.template_read_error_template_load,
                      listOf(templateRef.path, "invalid template path"),
                  )
              )
              log.warn("Skipping template with invalid path: ${templateRef.path}")
              continue
            }

            if (templateRef.experimental && !Experiments.enabled) {
              log.debug("Skipping experimental template: $basePath")
              continue
            }

            val metaEntry = zip.getEntry("$basePath/$META_FOLDER/$META_JSON")
            if (metaEntry == null) {
              warnings.add(
                  TemplateWarning(
                      R.string.template_read_error_template_load,
                      listOf(basePath, "missing $META_FOLDER/$META_JSON"),
                  )
              )
              continue
            }

            val metaJsonString =
                zip.getInputStream(metaEntry).bufferedReader().use { reader -> reader.readText() }

            val metaJson =
                gson.fromJson(metaJsonString, TemplateJson::class.java)
                    ?: throw IllegalArgumentException("Empty $META_JSON")

            val thumbEntry = zip.getEntry("$basePath/$META_FOLDER/$META_THUMBNAIL")
            val thumbData = thumbEntry?.let { zip.getInputStream(it).use { s -> s.readBytes() } }

            val rawName: String? = metaJson.name
            val templateName = rawName?.takeIf { it.isNotBlank() } ?: basePath

            val userWidgets = mutableListOf<Widget<*>>()
            val params = mutableMapOf<String, Parameter<*>>()

            // Gson ignores Kotlin nullability, so a parameter without a label leaves `label` null.
            metaJson.parameters?.user?.text?.forEach { textParam ->
              val param =
                  stringParameter {
                    name = 0
                    nameStr = textParam.label.orEmpty()
                    default = textParam.default ?: ""
                  }
              userWidgets.add(TextFieldWidget(param))
              params[textParam.identifier] = param
            }

            metaJson.parameters?.user?.checkbox?.forEach { checkboxParam ->
              val param =
                  booleanParameter {
                    name = 0
                    nameStr = checkboxParam.label.orEmpty()
                    default = checkboxParam.default ?: false
                  }
              userWidgets.add(CheckBoxWidget(param))
              params[checkboxParam.identifier] = param
            }

            val project =
                baseZipProject(
                    projectName =
                        projectNameParameter {
                          metaJson.defaultAppName?.let { default = it }
                        },
                    showLanguage = (metaJson.parameters?.optional?.language != null),
                    showMinSdk = (metaJson.parameters?.optional?.minsdk != null),
                    showPackageName = (metaJson.parameters?.required?.packageName != null),
                    defaultSaveLocation = metaJson.defaultSaveLocation,
                ) {
                  this.templateNameStr = templateName
                  this.tooltipTag = metaJson.tooltipTag
                  this.thumbData = thumbData
                  this.templateId = "cgt:${zipFile.nameWithoutExtension}:$basePath"

                  this.templateName = 0
                  this.thumb = R.drawable.ic_android

                  for (widget in userWidgets) {
                    widgets(widget)
                  }

                  this.recipe =
                      TemplateRecipe { executor ->
                        val innerRecipe =
                            recipeFactory(metaJson, params, basePath, data, defModule)
                        innerRecipe.execute(executor)
                      }
                }

            templates.add(project)
          } catch (e: Exception) {
            warnings.add(
                TemplateWarning(
                    R.string.template_read_error_template_load,
                    listOf(templateRef.path, e.message),
                )
            )
            log.error("Failed to load template at ${templateRef.path}", e)
          }
        }
      }
    } catch (e: Exception) {
      warnings.add(
          TemplateWarning(
              R.string.template_read_error_archive_load,
              listOf(zipFile, e.message),
          )
      )
      log.error("Failed to read zip file $zipFile", e)
    }

    return templates
  }

  /**
   * Validates a `templates.json` path. Accepts only non-empty relative paths made of ordinary
   * segments (rejects absolute paths, drive letters and `..` traversal).
   */
  private fun isValidTemplatePath(path: String?): Boolean {
    if (path.isNullOrBlank()) return false
    if (path.startsWith("/") || path.startsWith("\\") || path.contains(':')) return false
    val segments = path.replace('\\', '/').split('/')
    return segments.none { it.isEmpty() || it == "." || it == ".." }
  }
}
