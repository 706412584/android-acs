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
package com.tom.rv2ide.artificial.agent.tool

import android.content.Context
import com.tom.rv2ide.ai.tool.BaseTool
import com.tom.rv2ide.ai.tool.IdeLogSource
import com.tom.rv2ide.ai.tool.ToolContext
import com.tom.rv2ide.ai.tool.api.ToolCategory
import com.tom.rv2ide.ai.tool.api.ToolDisplayCategory
import com.tom.rv2ide.ai.tool.api.ToolNames
import com.tom.rv2ide.ai.tool.api.ToolResult
import com.tom.rv2ide.logging.IdeLogBufferHolder
import com.tom.rv2ide.plugins.host.PluginHostRuntime
import com.tom.rv2ide.plugins.repository.PluginRepositoryImpl
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.appdevforall.codeonthego.plugins.PluginPermission
import org.appdevforall.codeonthego.plugins.manager.core.PluginCompatibility
import org.appdevforall.codeonthego.plugins.manager.core.PluginManager
import org.appdevforall.codeonthego.plugins.manager.loaders.PluginLoader
import org.appdevforall.codeonthego.plugins.manager.loaders.PluginManifest
import org.appdevforall.codeonthego.plugins.manager.loaders.PluginManifestParser
import org.json.JSONArray
import org.json.JSONObject
import org.slf4j.LoggerFactory

private val pluginDevLog = LoggerFactory.getLogger("PluginDevTools")

/**
 * 插件开发工具共用的纯逻辑：路径解析、.cgp 查找、sha256、清单/兼容性/签名校验。
 *
 * <p>与工具类分开是为了能在 JVM/Robolectric 单测里直接验证；这里不持有 Android 状态。
 */
internal object PluginDevSupport {
  private val ID_RE = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
  private val SEMVER_RE = Regex("^\\d+(?:\\.\\d+)*(?:[-+][0-9A-Za-z.-]+)?$")
  const val MAX_MARKET_BYTES = 20L * 1024 * 1024

  fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buffer = ByteArray(1 shl 16)
      while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  fun hostVersion(context: Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
      .getOrNull() ?: "1.0.0"

  /** 把工具参数里的 path 解析成文件：相对路径按会话项目根解析，空串回落到当前项目。 */
  fun resolveTarget(context: ToolContext?, raw: String): File? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
      val home = context?.homePath?.trim().orEmpty()
      if (home.isEmpty()) return null
      return File(home)
    }
    val direct = File(trimmed)
    if (direct.isAbsolute) return direct
    val base = context?.homePath?.trim().orEmpty().ifEmpty { context?.openProjectPath?.trim().orEmpty() }
    return if (base.isEmpty()) direct else File(base, trimmed)
  }

  /** 在工程目录下查找 plugin-builder 的产物（build/plugin 目录下的 .cgp，限深，避免扫进 .gradle/.git）。 */
  fun findBuiltPackages(root: File): List<File> {
    val found = LinkedHashMap<String, File>()
    val queue = ArrayDeque<Pair<File, Int>>()
    queue.add(root to 0)
    while (queue.isNotEmpty()) {
      val (dir, depth) = queue.removeFirst()
      val pluginDir = File(dir, "build/plugin")
      if (pluginDir.isDirectory) {
        pluginDir.listFiles { file -> file.isFile && file.name.endsWith(".cgp", ignoreCase = true) }
          ?.forEach { found[it.absolutePath] = it }
      }
      if (depth >= 4) continue
      dir.listFiles()?.forEach { child ->
        if (!child.isDirectory) return@forEach
        val name = child.name
        if (name == ".git" || name == ".gradle" || name == ".idea" || name == "build" || name == "src" || name == "node_modules") {
          return@forEach
        }
        queue.add(child to depth + 1)
      }
    }
    return found.values.sortedByDescending { it.lastModified() }
  }

  fun readSourceManifest(root: File): PluginManifest? {
    val file = File(root, "src/main/resources/plugin.json").takeIf { it.isFile } ?: return null
    return runCatching { PluginManifestParser.parseFromString(file.readText()) }.getOrNull()
  }

  /** build.gradle(.kts) 中的 versionName / pluginVersion，用于提醒三处版本需同步。 */
  fun readGradleVersions(root: File): List<Pair<String, String>> {
    val buildFile = listOf(File(root, "build.gradle.kts"), File(root, "build.gradle"))
      .firstOrNull { it.isFile } ?: return emptyList()
    val text = runCatching { buildFile.readText() }.getOrDefault("")
    val out = mutableListOf<Pair<String, String>>()
    Regex("versionName\\s*=?\\s*\"([^\"]+)\"").find(text)?.groupValues?.getOrNull(1)
      ?.let { out.add("versionName" to it) }
    Regex("pluginVersion\\s*=?\\s*\"([^\"]+)\"").find(text)?.groupValues?.getOrNull(1)
      ?.let { out.add("pluginVersion" to it) }
    return out
  }

  fun manifestJson(manifest: PluginManifest): JSONObject =
    JSONObject().apply {
      put("id", manifest.id)
      put("name", manifest.name)
      put("version", manifest.version)
      put("description", manifest.description)
      if (!manifest.nameZh.isNullOrBlank()) put("name_zh", manifest.nameZh)
      if (!manifest.descriptionZh.isNullOrBlank()) put("description_zh", manifest.descriptionZh)
      put("author", manifest.author)
      put("main_class", manifest.mainClass)
      put("min_ide_version", manifest.minIdeVersion)
      put("max_ide_version", manifest.maxIdeVersion ?: "")
      put("permissions", JSONArray(manifest.permissions))
      put("dependencies", JSONArray(manifest.dependencies))
      put("icon_day", manifest.iconDay ?: "")
      put("icon_night", manifest.iconNight ?: "")
    }

  /** 校验一个 .cgp 包；返回结构化 JSON（valid/errors/warnings/sha256/manifest/signature）。 */
  fun validatePackage(
    context: Context,
    file: File,
    sourceManifest: PluginManifest?,
    gradleVersions: List<Pair<String, String>>,
  ): JSONObject {
    val errors = JSONArray()
    val warnings = JSONArray()
    val out = JSONObject()
    out.put("file", file.absolutePath)
    if (!file.isFile || !file.canRead()) {
      errors.put("文件不存在或不可读：${file.absolutePath}")
      out.put("valid", false)
      out.put("errors", errors)
      out.put("warnings", warnings)
      return out
    }
    val size = file.length()
    out.put("sizeBytes", size)
    out.put("sha256", runCatching { sha256Hex(file) }.getOrDefault(""))
    if (size > MAX_MARKET_BYTES) warnings.put("文件 $size 字节，超过市场 20MB 上限")
    val name = file.name.lowercase(Locale.US)
    if (!name.endsWith(".cgp") && !name.endsWith(".apk")) {
      warnings.put("扩展名不是 .cgp/.apk；插件市场要求 .cgp")
    }

    try {
      ZipFile(file).use { zip ->
        val names = mutableListOf<String>()
        val entries = zip.entries()
        while (entries.hasMoreElements()) names.add(entries.nextElement().name)
        val unsafe = names.filter { it.startsWith("/") || it.split('/').contains("..") }
        if (unsafe.isNotEmpty()) errors.put("APK 内含不安全路径：${unsafe.take(3).joinToString()}")
        if ("plugin.json" !in names) {
          if ("META-INF/plugin.json" in names) {
            warnings.put("APK 根目录缺少 plugin.json（市场校验要求根目录；宿主可回退 META-INF/plugin.json）")
          } else {
            errors.put("APK 根目录缺少 plugin.json")
          }
        }
      }
    } catch (e: Exception) {
      errors.put("不是有效的 APK/ZIP：${e.message}")
    }

    if (errors.length() == 0) {
      val manifest = runCatching { PluginManifestParser.parseFromJar(file) }.getOrNull()
      if (manifest == null) {
        errors.put("plugin.json 解析失败（不是合法 JSON 或为空）")
      } else {
        val required =
          listOf(
            "id" to manifest.id,
            "name" to manifest.name,
            "version" to manifest.version,
            "main_class" to manifest.mainClass,
            "min_ide_version" to manifest.minIdeVersion,
          )
        required.filter { it.second.isBlank() }.forEach { errors.put("缺少必填字段：${it.first}") }
        val id = manifest.id.trim()
        if (id.isNotEmpty() && !ID_RE.matches(id)) {
          errors.put("id 不合法（需 ^[A-Za-z0-9][A-Za-z0-9._-]{0,63}\$）：$id")
        }
        if (manifest.version.isNotBlank() && !SEMVER_RE.matches(manifest.version.trim())) {
          warnings.put("version 不是语义化版本（市场校验会拒绝）：${manifest.version}")
        }
        val unknownPerms = manifest.permissions.filter { p -> PluginPermission.entries.none { it.key == p } }
        if (unknownPerms.isNotEmpty()) {
          errors.put("未知权限 key（宿主 PluginSecurityManager 会拒绝加载）：${unknownPerms.joinToString()}")
        }
        val host = hostVersion(context)
        when (val compat = PluginCompatibility.checkHost(manifest, host)) {
          is PluginCompatibility.Result.Incompatible -> errors.put("与当前 IDE ($host) 不兼容：${compat.reason}")
          else -> Unit
        }

        val loader = runCatching { PluginLoader(context, file) }.getOrNull()
        val isDebug = runCatching { loader?.isDebuggable() ?: false }.getOrDefault(false)
        val iconDayEntry = manifest.iconDay?.let { entry ->
          runCatching { loader?.hasEntry(entry) ?: false }.getOrDefault(false)
        } ?: false
        val iconNightEntry = manifest.iconNight?.let { entry ->
          runCatching { loader?.hasEntry(entry) ?: false }.getOrDefault(false)
        } ?: false
        if (isDebug && (manifest.iconDay.isNullOrBlank() || manifest.iconNight.isNullOrBlank() || !iconDayEntry || !iconNightEntry)) {
          errors.put("debug 包无法安装：必须在 plugin.json 声明 icon_day/icon_night 且 APK 内存在对应条目")
        }
        val sig = runCatching { loader?.getSignatureHash() }.getOrNull()
        val signed = sig != null && sig.isNotEmpty()
        out.put("signature", if (signed) "signed:${sha256Hex(sig!!).take(16)}" else "unsigned")
        if (!signed) warnings.put("未签名：可首次安装，但覆盖安装/升级会被签名一致性校验拒绝")

        val manager = PluginHostRuntime.getManager()
        if (manager != null && manifest.dependencies.isNotEmpty()) {
          val enabled =
            manager.getAllPlugins().filter { it.isEnabled && it.loadError == null }.map { it.metadata.id }.toSet()
          val missing = PluginCompatibility.missingDependencies(manifest, enabled)
          if (missing.isNotEmpty()) warnings.put("缺少依赖（启用会被阻止）：${missing.joinToString()}")
        }

        out.put("debuggable", isDebug)
        out.put("manifest", manifestJson(manifest))
        if (sourceManifest != null) {
          if (sourceManifest.id != manifest.id) {
            warnings.put("源码 plugin.json 的 id (${sourceManifest.id}) 与构建产物 (${manifest.id}) 不一致")
          }
          if (sourceManifest.version != manifest.version) {
            warnings.put(
              "源码 plugin.json 的 version (${sourceManifest.version}) 与构建产物 (${manifest.version}) 不一致，" +
                "可能构建产物过期，请重新 plugin_build",
            )
          }
        }
        gradleVersions.forEach { (label, value) ->
          if (value.isNotBlank() && value != manifest.version) {
            warnings.put("$label = $value 与清单 version = ${manifest.version} 不一致；三处版本需同步（plugin.json / versionName / pluginBuilder.pluginVersion）")
          }
        }
      }
    }
    out.put("valid", errors.length() == 0)
    out.put("errors", errors)
    out.put("warnings", warnings)
    return out
  }

  /** 尚未构建 .cgp 时校验插件工程源码里的清单与版本一致性。 */
  fun validateSource(context: Context, root: File): JSONObject {
    val errors = JSONArray()
    val warnings = JSONArray()
    val out = JSONObject().put("kind", "source").put("target", root.absolutePath)
    val manifestFile = File(root, "src/main/resources/plugin.json")
    var version: String? = null
    if (!manifestFile.isFile) {
      errors.put("未找到 build/plugin/*.cgp，也未找到 src/main/resources/plugin.json")
    } else {
      val manifest = runCatching { PluginManifestParser.parseFromString(manifestFile.readText()) }.getOrNull()
      if (manifest == null) {
        errors.put("plugin.json 解析失败")
      } else {
        version = manifest.version.trim()
        val required =
          listOf(
            "id" to manifest.id,
            "name" to manifest.name,
            "version" to manifest.version,
            "main_class" to manifest.mainClass,
            "min_ide_version" to manifest.minIdeVersion,
          )
        required.filter { it.second.isBlank() }.forEach { errors.put("缺少必填字段：${it.first}") }
        if (manifest.id.isNotBlank() && !ID_RE.matches(manifest.id.trim())) errors.put("id 不合法：${manifest.id}")
        if (manifest.version.isNotBlank() && !SEMVER_RE.matches(manifest.version.trim())) {
          warnings.put("version 不是语义化版本：${manifest.version}")
        }
        val unknownPerms = manifest.permissions.filter { p -> PluginPermission.entries.none { it.key == p } }
        if (unknownPerms.isNotEmpty()) {
          errors.put("未知权限 key（宿主安全校验会失败）：${unknownPerms.joinToString()}")
        }
        when (val compat = PluginCompatibility.checkHost(manifest, hostVersion(context))) {
          is PluginCompatibility.Result.Incompatible -> errors.put("与当前 IDE 不兼容：${compat.reason}")
          else -> Unit
        }
        out.put("manifest", manifestJson(manifest))
      }
    }
    readGradleVersions(root).forEach { (label, value) ->
      if (version != null && value.isNotBlank() && value != version) {
        warnings.put("$label = $value 与清单 version = $version 不一致；三处版本需同步（plugin.json / versionName / pluginBuilder.pluginVersion）")
      }
    }
    out.put("valid", errors.length() == 0)
    out.put("errors", errors)
    out.put("warnings", warnings)
    return out
  }
}

/**
 * 校验插件包 / 插件工程（只读）：清单必填字段、id 与版本、权限 key、兼容性、debug 图标、路径安全、
 * 签名状态与三处版本一致性；也返回市场发布所需的 sha256 与大小。
 */
class PluginValidateTool(appContext: Context) : BaseTool() {
  private val appContext: Context = appContext.applicationContext

  override fun getName(): String = ToolNames.PLUGIN_VALIDATE

  override fun getDescription(): String =
    "校验插件工程或插件包（只读）：检查 plugin.json 必填字段、id/版本、权限 key、min/max_ide_version 兼容性、" +
      "debug 包图标要求、APK 路径安全、签名状态与依赖；同时报告源码清单/构建产物/gradle 版本的同步问题、" +
      "sha256 与大小。path 可以是 .cgp 文件或插件工程目录（缺省为当前会话项目）。发布市场前先跑一次。"

  override fun getCategory(): ToolCategory = ToolCategory.READ

  override fun isAllowedInReadonlyMode(): Boolean = true

  override fun isConcurrencySafe(): Boolean = true

  override fun getParameters(): JSONObject =
    JSONObject()
      .put("type", "object")
      .put(
        "properties",
        JSONObject().put(
          "path",
          JSONObject()
            .put("type", "string")
            .put("description", "插件工程目录或 .cgp 文件；相对路径按会话项目根解析，缺省为当前会话项目"),
        ),
      )
      .put("required", JSONArray())

  override fun execute(input: JSONObject, context: ToolContext?): ToolResult {
    val target =
      PluginDevSupport.resolveTarget(context, input.optString("path", ""))
        ?: return error("当前会话未绑定项目，请传入 path（插件工程目录或 .cgp 文件）")
    if (!target.exists()) return error("路径不存在：${target.absolutePath}")
    if (!target.isDirectory) {
      val source = target.parentFile?.let { PluginDevSupport.readSourceManifest(it) }
      return ok(PluginDevSupport.validatePackage(appContext, target, source, emptyList()).toString(2))
    }
    val packages = PluginDevSupport.findBuiltPackages(target)
    if (packages.isEmpty()) {
      return ok(PluginDevSupport.validateSource(appContext, target).toString(2))
    }
    val source = PluginDevSupport.readSourceManifest(target)
    val gradleVersions = PluginDevSupport.readGradleVersions(target)
    val results = JSONArray()
    packages.forEach { results.put(PluginDevSupport.validatePackage(appContext, it, source, gradleVersions)) }
    var allValid = true
    for (index in 0 until results.length()) {
      if (!results.getJSONObject(index).optBoolean("valid", false)) allValid = false
    }
    val out =
      JSONObject()
        .put("kind", "packages")
        .put("target", target.absolutePath)
        .put("valid", allValid)
        .put("packages", results)
    return ok(out.toString(2))
  }
}

/**
 * 构建插件工程：委托给 [GradleBuildTool] 执行 assemblePlugin / assemblePluginDebug，再从
 * `build/plugin` 目录下的 .cgp 取回产物（gradle_build 只认识 APK 路径，不适用于插件工程）。
 */
class PluginBuildTool(private val buildServiceProvider: GradleBuildTool.BuildServiceProvider) : BaseTool() {

  override fun getName(): String = ToolNames.PLUGIN_BUILD

  override fun getDescription(): String =
    "构建插件工程并产出 .cgp：variant=release（默认）执行 assemblePlugin，variant=debug 执行 assemblePluginDebug。" +
      "需要先在 IDE 中打开并同步该插件工程；Quick Build 不支持插件工程。成功后返回 cgpPath、sizeBytes、sha256 与清单摘要，" +
      "失败时返回 Gradle 错误。随后可用 plugin_validate 与 plugin_install 安装到当前 IDE。"

  override fun getCategory(): ToolCategory = ToolCategory.SYSTEM

  override fun getDisplayCategory(): ToolDisplayCategory = ToolDisplayCategory.GENERIC

  override fun needsConfirmation(): Boolean = true

  override fun getParameters(): JSONObject =
    JSONObject()
      .put("type", "object")
      .put(
        "properties",
        JSONObject()
          .put(
            "variant",
            JSONObject()
              .put("type", "string")
              .put("enum", JSONArray(listOf("release", "debug")))
              .put("description", "release=assemblePlugin（默认），debug=assemblePluginDebug"),
          )
          .put(
            "project",
            JSONObject()
              .put("type", "string")
              .put("description", "可选：插件工程目录，必须与会话/编辑器当前项目一致；缺省用当前项目"),
          )
          .put(
            "timeoutMs",
            JSONObject().put("type", "number").put("description", "可选：构建超时毫秒数（默认 10 分钟，最大 30 分钟）"),
          ),
      )
      .put("required", JSONArray())

  override fun execute(input: JSONObject, context: ToolContext?): ToolResult {
    val variant = input.optString("variant", "release").trim().lowercase(Locale.US).ifEmpty { "release" }
    val task =
      when (variant) {
        "release" -> "assemblePlugin"
        "debug" -> "assemblePluginDebug"
        else -> return error("未知 variant '$variant'；可用 release / debug")
      }
    val home = context?.homePath?.trim().orEmpty()
    val openPath = context?.openProjectPath?.trim().orEmpty()
    val effective = home.ifEmpty { openPath }
    val projectParam = input.optString("project", "").trim()
    if (projectParam.isNotEmpty() && effective.isNotEmpty() && !samePath(projectParam, effective)) {
      return error("project=$projectParam 与会话绑定项目 ($effective) 不一致；plugin_build 只构建会话/编辑器当前项目")
    }
    val root = File(projectParam.ifEmpty { effective })
    if (!root.isDirectory) {
      return error("项目目录不存在：${root.absolutePath}（请先在 IDE 中打开并同步插件工程；当前会话未绑定项目时请传 project）")
    }
    val gradleFiles =
      listOf(
        File(root, "settings.gradle.kts"),
        File(root, "settings.gradle"),
        File(root, "build.gradle.kts"),
        File(root, "build.gradle"),
      )
    if (gradleFiles.none { it.isFile }) {
      return error("目录不是 Gradle 工程：${root.absolutePath}")
    }

    val args = JSONObject().put("tasks", JSONArray().put(task))
    if (input.has("timeoutMs")) args.put("timeoutMs", input.optDouble("timeoutMs", 0.0))
    context?.reportProgress("构建插件: $task")

    val gradle = GradleBuildTool(buildServiceProvider)
    val result = gradle.execute(args, context)
    if (result.isError) {
      return error("插件构建失败（$task）：\n${result.content}")
    }

    val packages = PluginDevSupport.findBuiltPackages(root)
    val wantDebug = variant == "debug"
    val picked =
      packages.filter { it.name.contains("-debug", ignoreCase = true) == wantDebug }.maxByOrNull { it.lastModified() }
        ?: packages.maxByOrNull { it.lastModified() }
        ?: return error(
          "Gradle 构建成功，但未在 ${root.absolutePath}/build/plugin/ 找到 .cgp 产物；" +
            "请确认 plugin.json 位于 src/main/resources 且 build.gradle.kts 配置了 pluginBuilder { ... }",
        )
    val manifest =
      runCatching { PluginManifestParser.parseFromJar(picked) }.getOrNull()
        ?: return error("已生成 ${picked.absolutePath}，但无法读取其中的 plugin.json；请检查构建产物")
    val out =
      JSONObject()
        .put("success", true)
        .put("task", task)
        .put("cgpPath", picked.absolutePath)
        .put("sizeBytes", picked.length())
        .put("sha256", runCatching { PluginDevSupport.sha256Hex(picked) }.getOrDefault(""))
        .put("manifest", PluginDevSupport.manifestJson(manifest))
    return ok(out.toString(2))
  }

  private fun samePath(a: String, b: String): Boolean {
    val left = runCatching { File(a).canonicalPath }.getOrElse { File(a).absolutePath }
    val right = runCatching { File(b).canonicalPath }.getOrElse { File(b).absolutePath }
    return left == right
  }
}

/**
 * 插件安装/管理：install 先做清单/兼容性/签名/权限预检并备份旧版，失败自动回滚；
 * enable/disable/uninstall/status 管理已安装插件。安装与卸载为敏感操作（逐次确认）。
 */
class PluginInstallTool(appContext: Context) : BaseTool() {
  private val appContext: Context = appContext.applicationContext
  private val log = LoggerFactory.getLogger(PluginInstallTool::class.java)

  override fun getName(): String = ToolNames.PLUGIN_INSTALL

  override fun getDescription(): String =
    "管理当前 IDE 的已安装插件：action=install（安装 .cgp 插件包，预检清单/兼容性/签名后安装；覆盖安装要求签名一致，" +
      "失败自动回滚旧版；插件与宿主同进程，安装/卸载每次都要用户确认）、uninstall（按 id 卸载）、enable、disable、" +
      "status（查询安装/启用/加载错误/崩溃次数，可传 id；省略 id 列出全部）。安装前建议先 plugin_build / plugin_validate。"

  override fun getCategory(): ToolCategory = ToolCategory.SYSTEM

  override fun getDisplayCategory(): ToolDisplayCategory = ToolDisplayCategory.GENERIC

  override fun needsConfirmation(): Boolean = true

  override fun isSensitiveCall(args: JSONObject): Boolean {
    val action = args.optString("action", "").trim().lowercase(Locale.US)
    return action == "install" || action == "uninstall"
  }

  override fun getParameters(): JSONObject =
    JSONObject()
      .put("type", "object")
      .put(
        "properties",
        JSONObject()
          .put(
            "action",
            JSONObject()
              .put("type", "string")
              .put("enum", JSONArray(listOf("install", "uninstall", "enable", "disable", "status")))
              .put("description", "install / uninstall / enable / disable / status（默认 status）"),
          )
          .put("path", JSONObject().put("type", "string").put("description", "action=install 时的 .cgp 文件路径（通常来自 plugin_build 的 cgpPath）"))
          .put("id", JSONObject().put("type", "string").put("description", "插件 id（uninstall/enable/disable/status 使用）")),
      )
      .put("required", JSONArray())

  override fun execute(input: JSONObject, context: ToolContext?): ToolResult {
    val action = input.optString("action", "status").trim().lowercase(Locale.US).ifEmpty { "status" }
    val manager = PluginHostRuntime.getManager() ?: return error("插件管理器尚未初始化")
    val repository = PluginRepositoryImpl({ PluginHostRuntime.getManager() }, File(appContext.filesDir, "plugins"))
    return try {
      when (action) {
        "status" -> status(manager, input)
        "install" -> install(manager, repository, input, context)
        "uninstall" -> uninstall(manager, repository, input)
        "enable" -> toggle(manager, input, enable = true)
        "disable" -> toggle(manager, input, enable = false)
        else -> error("未知 action '$action'；可用 install / uninstall / enable / disable / status")
      }
    } catch (e: Exception) {
      log.error("plugin_install failed: action={}", action, e)
      error("插件操作失败：${e.message ?: e.javaClass.simpleName}")
    }
  }

  private fun status(manager: PluginManager, input: JSONObject): ToolResult {
    val id = input.optString("id", "").trim()
    val all = manager.getAllPlugins()
    if (id.isNotEmpty()) {
      val info = all.firstOrNull { it.metadata.id == id }
      val loadError = info?.loadError ?: manager.getLoadError(id)
      if (info == null && loadError == null && manager.getInstalledPluginFile(id) == null) {
        return ok(JSONObject().put("id", id).put("installed", false).put("hint", "未找到该插件；可省略 id 查看全部").toString(2))
      }
      return ok(statusJson(manager, id, info, loadError).toString(2))
    }
    val array = JSONArray()
    all.forEach { info ->
      array.put(statusJson(manager, info.metadata.id, info, info.loadError ?: manager.getLoadError(info.metadata.id)))
    }
    return ok(JSONObject().put("count", array.length()).put("plugins", array).toString(2))
  }

  private fun statusJson(
    manager: PluginManager,
    id: String,
    info: org.appdevforall.codeonthego.plugins.PluginInfo?,
    loadError: String?,
  ): JSONObject =
    JSONObject()
      .put("id", id)
      .put("installed", true)
      .put("name", info?.metadata?.name ?: "")
      .put("version", info?.metadata?.version ?: "")
      .put("enabled", info?.isEnabled ?: false)
      .put("loaded", info?.isLoaded ?: false)
      .put("loadError", loadError ?: "")
      .put("crashCount", runCatching { manager.crashTracker.getCrashCount(id) }.getOrDefault(0))

  private fun install(
    manager: PluginManager,
    repository: PluginRepositoryImpl,
    input: JSONObject,
    context: ToolContext?,
  ): ToolResult {
    val raw = input.optString("path", "").trim()
    if (raw.isEmpty()) return error("path 不能为空（.cgp 文件路径，通常来自 plugin_build 的 cgpPath）")
    val source =
      PluginDevSupport.resolveTarget(context, raw)
        ?: return error("无法解析插件路径：$raw")
    if (!source.isFile) return error("插件文件不存在：${source.absolutePath}")
    if (!source.name.endsWith(".cgp", ignoreCase = true) && !source.name.endsWith(".apk", ignoreCase = true)) {
      return error("只支持 .cgp / .apk 插件包：${source.name}")
    }

    val validation =
      manager.getPluginValidation(source).getOrElse {
        return error("插件包校验失败：${it.message ?: it.javaClass.simpleName}")
      }
    val manifest = validation.manifest
    val required =
      listOf(
        "id" to manifest.id,
        "name" to manifest.name,
        "version" to manifest.version,
        "main_class" to manifest.mainClass,
        "min_ide_version" to manifest.minIdeVersion,
      )
    required.filter { it.second.isBlank() }.let { missing ->
      if (missing.isNotEmpty()) return error("plugin.json 缺少必填字段：${missing.joinToString { it.first }}")
    }
    val unknownPerms = manifest.permissions.filter { p -> PluginPermission.entries.none { it.key == p } }
    if (unknownPerms.isNotEmpty()) {
      return error("插件声明了未知权限：${unknownPerms.joinToString()}（宿主安全校验会拒绝加载）")
    }
    val host = PluginDevSupport.hostVersion(appContext)
    when (val compat = PluginCompatibility.checkHost(manifest, host)) {
      is PluginCompatibility.Result.Incompatible -> return error("插件与当前 IDE ($host) 不兼容：${compat.reason}")
      else -> Unit
    }
    if (validation.isDebug) {
      val missing =
        listOfNotNull(
          "icon_day".takeIf { manifest.iconDay.isNullOrBlank() || !validation.iconDayEntryExists },
          "icon_night".takeIf { manifest.iconNight.isNullOrBlank() || !validation.iconNightEntryExists },
        )
      if (missing.isNotEmpty()) {
        return error("debug 插件安装被拒：必须在 plugin.json 声明 ${missing.joinToString(" 和 ")} 且 APK 内存在对应资源")
      }
    }

    val existing =
      manager.getAllPlugins().any { it.metadata.id == manifest.id } ||
        manager.getInstalledPluginFile(manifest.id) != null
    if (existing) {
      val matches = runBlocking { repository.haveMatchingSignatures(source, manifest.id).getOrDefault(false) }
      if (!matches) {
        return error(
          "无法覆盖安装 ${manifest.id}：新旧包签名不一致（或其中一方未签名）。" +
            "请用同一签名密钥重新构建，或先 action=uninstall 卸载旧版（会清除插件状态/数据）再安装。",
        )
      }
    }

    val oldFile = manager.getInstalledPluginFile(manifest.id)
    val backup =
      oldFile?.let { old ->
        runCatching { File(appContext.cacheDir, "plugin-backup-${System.nanoTime()}.cgp").also { old.copyTo(it, true) } }
          .getOrNull()
      }
    val temp = File(appContext.cacheDir, "plugin-install-${System.nanoTime()}.cgp")
    try {
      source.copyTo(temp, true)
      context?.reportProgress("安装插件: ${manifest.id}")
      runBlocking { repository.installPluginFromFile(temp).getOrThrow() }
    } catch (e: Exception) {
      temp.delete()
      if (backup != null && backup.isFile) {
        val restored = runCatching { runBlocking { repository.installPluginFromFile(backup).getOrThrow() } }.isSuccess
        backup.delete()
        val suffix = if (restored) "已自动回滚到旧版本" else "回滚旧版本也失败，请到插件管理页检查"
        return error("安装 ${manifest.id} 失败：${e.message ?: e.javaClass.simpleName}；$suffix")
      }
      return error("安装 ${manifest.id} 失败：${e.message ?: e.javaClass.simpleName}")
    } finally {
      temp.delete()
      backup?.delete()
    }

    val info = manager.getAllPlugins().firstOrNull { it.metadata.id == manifest.id }
    val loadError = info?.loadError ?: manager.getLoadError(manifest.id)
    val out =
      JSONObject()
        .put("success", true)
        .put("id", manifest.id)
        .put("name", manifest.name)
        .put("version", manifest.version)
        .put("enabled", info?.isEnabled ?: false)
        .put("loaded", info?.isLoaded ?: false)
        .put("loadError", loadError ?: "")
    if (loadError != null) out.put("warning", "插件已写入但加载失败：$loadError")
    return ok(out.toString(2))
  }

  private fun toggle(manager: PluginManager, input: JSONObject, enable: Boolean): ToolResult {
    val id = input.optString("id", "").trim()
    if (id.isEmpty()) return error("id 不能为空")
    val known =
      manager.getAllPlugins().any { it.metadata.id == id } ||
        manager.getInstalledPluginFile(id) != null ||
        manager.getLoadError(id) != null
    if (!known) return error("未找到插件：$id")
    val ok = if (enable) manager.enablePlugin(id) else manager.disablePlugin(id)
    if (!ok) {
      val loadError = manager.getLoadError(id)
      return error((if (enable) "启用" else "停用") + "插件 $id 失败" + if (loadError != null) "：$loadError" else "")
    }
    val info = manager.getAllPlugins().firstOrNull { it.metadata.id == id }
    val loadError = info?.loadError ?: manager.getLoadError(id)
    val out =
      JSONObject()
        .put("success", true)
        .put("id", id)
        .put("enabled", enable)
        .put("loaded", info?.isLoaded ?: false)
        .put("loadError", loadError ?: "")
    if (enable && loadError != null) out.put("warning", "已调用启用但插件加载失败：$loadError")
    return ok(out.toString(2))
  }

  private fun uninstall(manager: PluginManager, repository: PluginRepositoryImpl, input: JSONObject): ToolResult {
    val id = input.optString("id", "").trim()
    if (id.isEmpty()) return error("id 不能为空")
    val known =
      manager.getAllPlugins().any { it.metadata.id == id } ||
        manager.getInstalledPluginFile(id) != null ||
        manager.getLoadError(id) != null
    if (!known) return error("未找到插件：$id")
    val result = runBlocking { repository.uninstallPlugin(id) }
    val uninstalled =
      result.getOrElse { return error("卸载插件 $id 失败：${it.message ?: it.javaClass.simpleName}") }
    if (!uninstalled) return error("卸载插件 $id 返回失败")
    return ok(JSONObject().put("success", true).put("id", id).put("uninstalled", true).toString(2))
  }
}

/**
 * 读取插件日志与状态：IDE 日志缓冲里 logger=Plugins 的记录（消息带 `[pluginId]` 前缀），
 * 加上 manager 的启用/加载错误与崩溃计数，用来确认安装后插件是否激活。
 */
class PluginLogsTool(appContext: Context) : BaseTool() {
  private val appContext: Context = appContext.applicationContext

  override fun getName(): String = ToolNames.PLUGIN_LOGS

  override fun getDescription(): String =
    "读取插件运行日志与状态（只读，免确认）：从 IDE 日志缓冲取 logger=Plugins 的插件日志（传 id 只看该插件，默认 level=info、" +
      "lines=80），并返回安装/启用/加载错误/崩溃计数。plugin_install 后用它确认插件是否激活或排查加载失败；" +
      "要读被测应用日志请用 logcat_read。"

  override fun getCategory(): ToolCategory = ToolCategory.READ

  override fun isAllowedInReadonlyMode(): Boolean = true

  override fun isConcurrencySafe(): Boolean = true

  override fun getParameters(): JSONObject =
    JSONObject()
      .put("type", "object")
      .put(
        "properties",
        JSONObject()
          .put("id", JSONObject().put("type", "string").put("description", "插件 id；省略则列全部已加载插件与全部 Plugins 日志"))
          .put(
            "level",
            JSONObject()
              .put("type", "string")
              .put("description", "最低级别 error/warn/info/debug/trace，默认 info（插件启动日志是 info）"),
          )
          .put("lines", JSONObject().put("type", "integer").put("description", "返回条数，默认 80，最大 500")),
      )
      .put("required", JSONArray())

  override fun execute(input: JSONObject, context: ToolContext?): ToolResult {
    val id = input.optString("id", "").trim()
    val lines = input.optInt("lines", 80).coerceIn(1, 500)
    val minLevel = parseLevel(input.optString("level", "info"))
    val out = JSONObject()

    val manager = PluginHostRuntime.getManager()
    if (manager != null) {
      out.put("managerReady", true)
      if (id.isNotEmpty()) {
        val info = manager.getAllPlugins().firstOrNull { it.metadata.id == id }
        val loadError = info?.loadError ?: manager.getLoadError(id)
        out.put("installed", info != null || manager.getInstalledPluginFile(id) != null || loadError != null)
        out.put("enabled", info?.isEnabled ?: false)
        out.put("loaded", info?.isLoaded ?: false)
        out.put("loadError", loadError ?: "")
        out.put("crashCount", runCatching { manager.crashTracker.getCrashCount(id) }.getOrDefault(0))
      } else {
        val arr = JSONArray()
        manager.getAllPlugins().forEach { info ->
          arr.put(
            JSONObject()
              .put("id", info.metadata.id)
              .put("enabled", info.isEnabled)
              .put("loaded", info.isLoaded)
              .put("loadError", info.loadError ?: manager.getLoadError(info.metadata.id) ?: ""),
          )
        }
        out.put("plugins", arr)
      }
    } else {
      out.put("managerReady", false)
    }

    val source: IdeLogSource = context?.ideLog ?: IdeLogBufferHolder.get()
    if (!source.isAvailable()) {
      out.put("logsAvailable", false)
      out.put("logs", JSONArray())
      out.put("hint", "IDE 日志源不可用：${source.unavailableReason()}")
      return ok(out.toString(2))
    }
    val entries = source.read(lines, minLevel, "Plugins", id)
    val logs = JSONArray()
    val format = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    entries?.forEach { entry ->
      val item =
        JSONObject()
          .put("time", format.format(Date(entry.timestampMs)))
          .put("level", entry.levelName())
          .put("logger", entry.logger)
          .put("message", entry.message)
      if (entry.hasThrowable()) item.put("throwable", entry.throwable.take(1200))
      logs.put(item)
    }
    out.put("logsAvailable", true)
    out.put("count", logs.length())
    out.put("logs", logs)
    if (logs.length() == 0) {
      out.put("hint", "没有匹配日志：可增大 lines 或 level=debug；插件日志的 logger 为 Plugins、消息带 [pluginId] 前缀")
    }
    return ok(out.toString(2))
  }

  private fun parseLevel(raw: String?): Int =
    when (raw?.trim()?.lowercase(Locale.US)) {
      "error", "e" -> IdeLogSource.LEVEL_ERROR
      "warn", "warning", "w" -> IdeLogSource.LEVEL_WARN
      "info", "i", "" -> IdeLogSource.LEVEL_INFO
      "debug", "d" -> IdeLogSource.LEVEL_DEBUG
      "trace", "t" -> IdeLogSource.LEVEL_TRACE
      else -> IdeLogSource.LEVEL_INFO
    }
}
