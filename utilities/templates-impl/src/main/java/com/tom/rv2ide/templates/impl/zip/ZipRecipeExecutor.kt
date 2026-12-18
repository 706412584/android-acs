/*
 *  This file is part of AndroidIDE.
 *
 *  Ported from CodeOnTheGo `templates-impl/.../impl/zip/ZipRecipeExecutor.kt`
 *  (GPL-3.0, original copyright the AndroidIDE/CodeOnTheGo authors).
 *  Adapted to AndroidIDE-ACS constants/Environment; `extensions.jar` is intentionally never
 *  loaded (arbitrary code execution risk) and produces a warning instead.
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

import android.content.Context
import androidx.annotation.StringRes
import com.tom.rv2ide.templates.ANDROID_GRADLE_PLUGIN_VERSION
import com.tom.rv2ide.templates.KOTLIN_VERSION
import com.tom.rv2ide.templates.Language
import com.tom.rv2ide.templates.ModuleTemplateData
import com.tom.rv2ide.templates.Parameter
import com.tom.rv2ide.templates.ProjectTemplateData
import com.tom.rv2ide.templates.ProjectTemplateRecipeResult
import com.tom.rv2ide.templates.RecipeExecutor
import com.tom.rv2ide.templates.Sdk
import com.tom.rv2ide.templates.TemplateRecipe
import com.tom.rv2ide.templates.impl.R
import com.tom.rv2ide.templates.impl.TemplateWarning
import com.tom.rv2ide.templates.impl.base.ProjectTemplateRecipeResultImpl
import io.pebbletemplates.pebble.PebbleEngine
import io.pebbletemplates.pebble.error.PebbleException
import io.pebbletemplates.pebble.lexer.Syntax
import io.pebbletemplates.pebble.loader.StringLoader
import java.io.File
import java.io.IOException
import java.io.StringWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.slf4j.LoggerFactory

/**
 * Fatal template error: execution terminates, the partially created project directory is removed
 * and project creation is reported as failed.
 */
class TemplateExecutionException(
    message: String,
    cause: Throwable?,
) : RuntimeException(message, cause)

/**
 * Executes a `.cgt` template recipe into [data]'s project directory.
 *
 * The executor works with or without an Android [Context]: when [RecipeExecutor.context] is
 * available, user-facing messages are resolved from resources; otherwise (e.g. pure-JVM unit
 * tests) a deterministic fallback containing the format arguments is used.
 */
class ZipRecipeExecutor(
    private val zipProvider: () -> ZipFile,
    private val metaJson: TemplateJson,
    private val params: MutableMap<String, Parameter<*>>,
    private val basePath: String,
    private val data: ProjectTemplateData,
    private val defModule: ModuleTemplateData,
) : TemplateRecipe<ProjectTemplateRecipeResult> {

  var hasErrorsWarnings: Boolean = false

  /** Warnings/errors recorded while executing this recipe. */
  val warnings: MutableList<TemplateWarning> = mutableListOf()

  companion object {
    private val log = LoggerFactory.getLogger(ZipRecipeExecutor::class.java)
    private val CLASS_NAME_PATTERN = Regex("[^a-zA-Z0-9]")
  }

  override fun execute(executor: RecipeExecutor): ProjectTemplateRecipeResult {
    val ctx = executor.context

    info(ctx, R.string.template_exec_info_basepath, basePath)

    val projectDir = data.projectDir
    // An existing non-empty directory is left untouched (CoGo behaviour). An existing empty
    // directory is allowed: ACS's TemplateProjectCreator pre-creates the project directory.
    if (projectDir.exists() && projectDir.listFiles()?.isNotEmpty() == true) {
      return ProjectTemplateRecipeResultImpl(data, hasErrorsWarnings)
    }

    try {
      renderProject(ctx, projectDir)
    } catch (e: Exception) {
      // A partial project must not survive: the exists() check above would treat it as an
      // already-created project on the next attempt.
      if (!projectDir.deleteRecursively()) {
        warn(ctx, R.string.template_exec_warn_cleanup_failed, projectDir.absolutePath)
      }
      throw TemplateExecutionException(
          formatMessage(
              ctx,
              R.string.template_exec_error_terminated,
              arrayOf(e.message ?: e.toString()),
          ),
          e,
      )
    }

    // Note: AndroidIDE-ACS has no Environment.KEYSTORE_RELEASE / KEYSTORE_PROPERTIES; the
    // release keystore copy is intentionally skipped (see docs/cogo-port/06-templates.md §4.4).

    return ProjectTemplateRecipeResultImpl(data, hasErrorsWarnings)
  }

  private fun renderProject(
      ctx: Context?,
      projectDir: File,
  ) {
    val projectRoot = projectDir.canonicalFile

    val flags: Map<String, Boolean> =
        params
            .mapNotNull { (identifier, param) ->
              (param.value as? Boolean)?.let { identifier to it }
            }
            .toMap()

    zipProvider().use { zip ->

      val customSyntax =
          Syntax.Builder()
              .setPrintOpenDelimiter(DELIM_PRINT_OPEN)
              .setPrintCloseDelimiter(DELIM_PRINT_CLOSE)
              .setExecuteOpenDelimiter(DELIM_EXECUTE_OPEN)
              .setExecuteCloseDelimiter(DELIM_EXECUTE_CLOSE)
              .setCommentOpenDelimiter(DELIM_COMMENT_OPEN)
              .setCommentCloseDelimiter(DELIM_COMMENT_CLOSE)
              .build()

      val builder = PebbleEngine.Builder()

      // `extensions.jar` would require loading arbitrary code from the archive. It is
      // intentionally disabled: warn and continue without loading any extension.
      if (zip.getEntry(META_EXTENSION_JAR) != null) {
        warn(ctx, R.string.template_exec_warn_extensions_disabled, File(zip.name).name)
      }

      val pebbleEngine =
          builder
              .loader(StringLoader())
              .strictVariables(true)
              .syntax(customSyntax)
              .build()

      val className = data.name.replace(CLASS_NAME_PATTERN, "")
      val (baseIdentifiers, identifierWarnings) =
          metaJson.pebbleParams(ctx, data, defModule, params) { identifier ->
            zip.templateReferences(ctx, identifier)
          }
      val identifiers =
          baseIdentifiers +
              mapOf(
                  KEY_CLASS_NAME to className,
                  KEY_CGT_PATH to zip.name,
                  KEY_CGT_DIRECTORY to basePath,
                  KEY_ACS_CGT_PATH to zip.name,
                  KEY_ACS_CGT_DIRECTORY to basePath,
              )

      if (identifierWarnings.isNotEmpty()) {
        warn(
            ctx,
            R.string.template_exec_warn_identifiers,
            identifierWarnings.joinToString(System.lineSeparator()),
        )
      }

      val packageName =
          resolveString(
              metaJson.parameters?.required?.packageName?.identifier,
              KEY_PACKAGE_NAME,
          )

      for (entry in zip.entries()) {
        if (!entry.name.startsWith("$basePath/")) continue
        if (entry.name == "$basePath/") continue
        if (entry.name.startsWith("$basePath/$META_FOLDER/")) continue

        if ((metaJson.parameters?.optional?.language != null) &&
            (data.language != null) &&
            shouldSkipFile(
                entry.name.removeSuffix(TEMPLATE_EXTENSION),
                safeLanguageName(data.language),
            )) {
          continue
        }

        val normalized = filterAndNormalizeZipEntry(entry.name, flags) ?: continue

        val relativePath =
            normalized
                .removePrefix("$basePath/")
                .replace(packageName.value, defModule.packageName.replace(".", "/"))
                .replace(KEY_CLASS_NAME, className)

        val outFile =
            File(projectDir, relativePath.removeSuffix(TEMPLATE_EXTENSION)).canonicalFile

        if (!outFile.toPath().startsWith(projectRoot.toPath())) {
          warn(ctx, R.string.template_exec_warn_suspicious_entry, entry.name)
          continue
        }

        if (entry.isDirectory) {
          outFile.mkdirs()
        } else {
          processEntry(ctx, zip, entry, outFile, pebbleEngine, identifiers)
        }
      }
    }
  }

  private fun ZipFile.templateReferences(
      ctx: Context?,
      identifier: String,
  ): Boolean =
      entries()
          .asSequence()
          .filter {
            it.name.startsWith("$basePath/") && !it.name.startsWith("$basePath/$META_FOLDER/")
          }
          .any { entry ->
            identifier in entry.name ||
                (entry.name.endsWith(TEMPLATE_EXTENSION) &&
                    identifier in readTemplateSource(ctx, entry))
          }

  private fun ZipFile.readTemplateSource(
      ctx: Context?,
      entry: ZipEntry,
  ): String =
      try {
        getInputStream(entry).bufferedReader().use { it.readText() }
      } catch (e: IOException) {
        throw e.wrap(ctx, R.string.template_exec_error_read_fail, entry.name)
      }

  private fun processEntry(
      ctx: Context?,
      zip: ZipFile,
      entry: ZipEntry,
      outFile: File,
      pebbleEngine: PebbleEngine,
      identifiers: Map<String, Any>,
  ) {
    try {
      outFile.parentFile?.mkdirs()

      if (entry.name.endsWith(TEMPLATE_EXTENSION)) {
        renderTemplateEntry(ctx, zip, entry, outFile, pebbleEngine, identifiers)
      } else {
        copyBinaryEntry(ctx, zip, entry, outFile)
      }
    } catch (e: TemplateExecutionException) {
      throw e
    } catch (e: Exception) {
      throw e.wrap(ctx, R.string.template_exec_error_process, entry.name, e.toString())
    }
  }

  private fun renderTemplateEntry(
      ctx: Context?,
      zip: ZipFile,
      entry: ZipEntry,
      outFile: File,
      pebbleEngine: PebbleEngine,
      identifiers: Map<String, Any>,
  ) {
    info(ctx, R.string.template_exec_info_processing, entry.name)

    val content = zip.readTemplateSource(ctx, entry)

    val template =
        try {
          pebbleEngine.getTemplate(content)
        } catch (e: PebbleException) {
          throw e.wrap(
              ctx,
              R.string.template_exec_error_parse_line,
              entry.name,
              e.lineNumber,
              e.message,
          )
        } catch (e: Exception) {
          throw e.wrap(ctx, R.string.template_exec_error_parse, entry.name)
        }

    val writer = StringWriter()
    try {
      template.evaluate(writer, identifiers)
    } catch (e: PebbleException) {
      throw e.wrap(
          ctx,
          R.string.template_exec_error_evaluate_line,
          entry.name,
          e.lineNumber,
          e.message,
      )
    } catch (e: Exception) {
      throw e.wrap(ctx, R.string.template_exec_error_evaluate, entry.name, e.toString())
    }

    try {
      outFile.writeText(writer.toString(), Charsets.UTF_8)
    } catch (e: Exception) {
      throw e.wrap(ctx, R.string.template_exec_error_write, outFile.absolutePath, e.toString())
    }
  }

  private fun copyBinaryEntry(
      ctx: Context?,
      zip: ZipFile,
      entry: ZipEntry,
      outFile: File,
  ) {
    try {
      zip.getInputStream(entry).use { input ->
        outFile.outputStream().use { output -> input.copyTo(output) }
      }
    } catch (e: Exception) {
      throw e.wrap(ctx, R.string.template_exec_error_copy, entry.name, e.toString())
    }
  }

  private fun shouldSkipFile(
      name: String,
      language: String,
  ): Boolean {
    // If language is Kotlin, skip .java files
    // If language is Java, skip .kt files
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (language.lowercase()) {
      LANGUAGE_KOTLIN -> ext == FILE_EXT_JAVA
      LANGUAGE_JAVA -> ext == FILE_EXT_KOTLIN
      else -> false
    }
  }

  private fun safeLanguageName(language: Language?): String = language?.name?.lowercase() ?: ""

  private fun safeMinSdkApi(minSdk: Sdk?): String = minSdk?.api?.toString() ?: ""

  private fun TemplateJson.pebbleParams(
      ctx: Context?,
      data: ProjectTemplateData,
      defModule: ModuleTemplateData,
      params: MutableMap<String, Parameter<*>>,
      templateReferences: (String) -> Boolean,
  ): Pair<Map<String, Any>, List<String>> {
    val identifierWarnings = mutableListOf<String>()

    val appName = resolveString(parameters?.required?.appName?.identifier, KEY_APP_NAME)
    if (appName.usedDefault) {
      identifierWarnings += formatMessage(ctx, R.string.template_exec_warn_map_appname, arrayOf(KEY_APP_NAME))
    }

    val packageName =
        resolveString(parameters?.required?.packageName?.identifier, KEY_PACKAGE_NAME)
    if (packageName.usedDefault && templateReferences(packageName.value)) {
      identifierWarnings +=
          formatMessage(ctx, R.string.template_exec_warn_map_pkgname, arrayOf(KEY_PACKAGE_NAME))
    }

    val saveLocation =
        resolveString(parameters?.required?.saveLocation?.identifier, KEY_SAVE_LOCATION)
    if (saveLocation.usedDefault) {
      identifierWarnings +=
          formatMessage(ctx, R.string.template_exec_warn_map_location, arrayOf(KEY_SAVE_LOCATION))
    }

    val language = resolveString(parameters?.optional?.language?.identifier, KEY_LANGUAGE)

    val minSdk = resolveString(parameters?.optional?.minsdk?.identifier, KEY_MIN_SDK)

    val agpVersion = resolveString(system?.agpVersion?.identifier, KEY_AGP_VERSION)
    if (agpVersion.usedDefault) {
      identifierWarnings +=
          formatMessage(ctx, R.string.template_exec_warn_map_agp, arrayOf(KEY_AGP_VERSION))
    }

    val kotlinVersion = resolveString(system?.kotlinVersion?.identifier, KEY_KOTLIN_VERSION)
    if (kotlinVersion.usedDefault) {
      identifierWarnings +=
          formatMessage(ctx, R.string.template_exec_warn_map_kotlin, arrayOf(KEY_KOTLIN_VERSION))
    }

    val gradleVersion = resolveString(system?.gradleVersion?.identifier, KEY_GRADLE_VERSION)
    if (gradleVersion.usedDefault) {
      identifierWarnings +=
          formatMessage(ctx, R.string.template_exec_warn_map_gradle, arrayOf(KEY_GRADLE_VERSION))
    }

    val compileSdk = resolveString(system?.compileSdk?.identifier, KEY_COMPILE_SDK)
    if (compileSdk.usedDefault) {
      identifierWarnings +=
          formatMessage(ctx, R.string.template_exec_warn_map_compilesdk, arrayOf(KEY_COMPILE_SDK))
    }

    val targetSdk = resolveString(system?.targetSdk?.identifier, KEY_TARGET_SDK)
    if (targetSdk.usedDefault) {
      identifierWarnings +=
          formatMessage(ctx, R.string.template_exec_warn_map_targetsdk, arrayOf(KEY_TARGET_SDK))
    }

    val javaSourceCompat =
        resolveString(system?.javaSourceCompat?.identifier, KEY_JAVA_SOURCE_COMPAT)
    if (javaSourceCompat.usedDefault) {
      identifierWarnings +=
          formatMessage(
              ctx,
              R.string.template_exec_warn_map_javasource_compat,
              arrayOf(KEY_JAVA_SOURCE_COMPAT),
          )
    }

    val javaTargetCompat =
        resolveString(system?.javaTargetCompat?.identifier, KEY_JAVA_TARGET_COMPAT)
    if (javaTargetCompat.usedDefault) {
      identifierWarnings +=
          formatMessage(
              ctx,
              R.string.template_exec_warn_map_javatarget_compat,
              arrayOf(KEY_JAVA_TARGET_COMPAT),
          )
    }

    val javaTarget = resolveString(system?.javaTarget?.identifier, KEY_JAVA_TARGET)
    if (javaTarget.usedDefault) {
      identifierWarnings +=
          formatMessage(ctx, R.string.template_exec_warn_map_javatarget, arrayOf(KEY_JAVA_TARGET))
    }

    val baseMap =
        mapOf(
            appName.value to data.name,
            packageName.value to defModule.packageName,
            saveLocation.value to data.projectDir.toString(),
            language.value to safeLanguageName(data.language),
            minSdk.value to safeMinSdkApi(defModule.versions.minSdk),
            agpVersion.value to ANDROID_GRADLE_PLUGIN_VERSION,
            kotlinVersion.value to KOTLIN_VERSION,
            gradleVersion.value to data.version.gradle,
            compileSdk.value to defModule.versions.compileSdk.api.toString(),
            targetSdk.value to defModule.versions.targetSdk.api.toString(),
            javaSourceCompat.value to defModule.versions.javaSource(),
            javaTargetCompat.value to defModule.versions.javaTarget(),
            javaTarget.value to defModule.versions.javaTarget,
        )

    val map =
        baseMap +
            params.mapValues { (_, param) -> param.value ?: "" }

    return map to identifierWarnings
  }

  data class ResolvedParam<T>(
      val value: T,
      val usedDefault: Boolean,
  )

  private fun resolveString(
      value: String?,
      default: String,
  ): ResolvedParam<String> =
      if (value.isNullOrBlank()) {
        ResolvedParam(default, true)
      } else {
        ResolvedParam(value, false)
      }

  private fun filterAndNormalizeZipEntry(
      entryName: String,
      flags: Map<String, Boolean>,
  ): String? {
    // Zip entry names always use '/' regardless of the host OS separator.
    val parts = entryName.split("/").filter { it.isNotEmpty() }
    if (parts.isEmpty()) return null

    val normalizedParts = mutableListOf<String>()

    for (part in parts) {
      when (flags[part]) {
        null -> normalizedParts.add(part)
        true -> {
          // Drop the segment but keep the entry.
        }
        false -> return null
      }
    }

    return normalizedParts.joinToString("/")
  }

  private fun warn(msg: String) {
    hasErrorsWarnings = true
    log.warn(msg)
  }

  private fun warn(
      context: Context?,
      @StringRes resId: Int,
      vararg args: Any?,
  ) {
    warnings.add(TemplateWarning(resId, args.toList()))
    warn(formatMessage(context, resId, args))
  }

  private fun info(msg: String) {
    log.info(msg)
  }

  private fun info(
      context: Context?,
      @StringRes resId: Int,
      vararg args: Any?,
  ) {
    info(formatMessage(context, resId, args))
  }

  private fun formatMessage(
      context: Context?,
      @StringRes resId: Int,
      args: Array<out Any?>,
  ): String {
    if (context != null) {
      return context.getString(resId, *args)
    }
    // Pure-JVM fallback (no Android Context): keep the arguments so callers/tests can still
    // identify which entry/identifier caused the message.
    val suffix =
        if (args.isEmpty()) ""
        else ": " + args.joinToString(", ") { it?.toString() ?: "null" }
    return "Template message #$resId$suffix"
  }

  private fun Exception.wrap(
      context: Context?,
      @StringRes resId: Int,
      vararg args: Any?,
  ): TemplateExecutionException {
    val msg = formatMessage(context, resId, args)
    return TemplateExecutionException(msg, this)
  }
}
