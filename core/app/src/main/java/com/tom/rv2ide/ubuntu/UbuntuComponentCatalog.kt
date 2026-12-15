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
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ubuntu

import android.content.Context
import com.tom.rv2ide.proot.ContainerScripts
import com.tom.rv2ide.utils.UbuntuAuditLog
import com.tom.rv2ide.utils.UbuntuEnvironment
import com.tom.rv2ide.utils.UbuntuNetworkPolicy
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** 一个 Ubuntu 常用组件栈：一组 apt 包 + 安装后可选命令。 */
data class UbuntuComponent @JvmOverloads constructor(
    val id: String,
    val title: String,
    val description: String,
    val packages: List<String>,
    val postCommands: List<String> = emptyList(),
) {
  /** 所有列出的包都已安装时组件才算装好；空包列表的组件永远算未安装。 */
  fun isInstalled(installedPackages: Set<String>): Boolean =
      packages.isNotEmpty() && packages.all { it in installedPackages }
}

/**
 * Ubuntu 组件目录：内置常用栈 + 可选覆盖文件 `assets/ubuntu-components.json`。
 *
 * <p>解析与合并逻辑是纯函数，JVM 单测覆盖；安装走 Ubuntu 容器里的 apt，
 * 能放在 `apt-get install` 之后执行的配置动作通过 `postCommands` 表达。
 */
object UbuntuComponentCatalog {

  const val ASSET_NAME = "ubuntu-components.json"
  private const val INSTALL_TIMEOUT_MS = 30 * 60 * 1000L
  private const val VERSION_TIMEOUT_MS = 15_000L
  private val ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*$")
  private val PACKAGE_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9+._:~=-]*$")

  @JvmStatic
  fun builtIns(): List<UbuntuComponent> =
      listOf(
          UbuntuComponent(
              id = "python-data",
              title = "Python 数据分析",
              description = "Python 3、pip 与 venv，可安装 numpy/pandas 等数据科学包。",
              packages = listOf("python3", "python3-pip", "python3-venv"),
          ),
          UbuntuComponent(
              id = "node",
              title = "Node.js",
              description = "Node.js 与 npm 运行时。",
              packages = listOf("nodejs", "npm"),
          ),
          UbuntuComponent(
              id = "web-lamp",
              title = "Web（Nginx + PHP CLI）",
              description = "Nginx 与 PHP 命令行/内置服务器，适合本地 Web 预览。",
              packages = listOf("nginx", "php-cli"),
          ),
          UbuntuComponent(
              id = "rust",
              title = "Rust 工具链",
              description = "rustc 与 cargo。",
              packages = listOf("rustc", "cargo"),
          ),
          UbuntuComponent(
              id = "go",
              title = "Go 工具链",
              description = "Go 编译器与标准工具链。",
              packages = listOf("golang-go"),
          ),
          UbuntuComponent(
              id = "devtools",
              title = "常用命令行工具",
              description = "git、curl、wget、jq、ripgrep。",
              packages = listOf("git", "curl", "wget", "jq", "ripgrep"),
          ),
      )

  private fun isValidPackage(pkg: String): Boolean = PACKAGE_PATTERN.matches(pkg)

  private fun readStringList(
      obj: JSONObject,
      camelKey: String,
      snakeKey: String? = null,
  ): List<String> {
    val raw = obj.opt(camelKey) ?: snakeKey?.let { obj.opt(it) } ?: return emptyList()
    val values = ArrayList<String>()
    when (raw) {
      is JSONArray -> {
        for (i in 0 until raw.length()) {
          val item = raw.optString(i, "").trim()
          if (item.isNotEmpty()) values.add(item)
        }
      }
      is String -> {
        for (part in raw.trim().split(Regex("[\\s,]+"))) {
          if (part.isNotEmpty()) values.add(part)
        }
      }
    }
    return values
  }

  private fun parseComponent(obj: JSONObject, fallbackId: String = ""): UbuntuComponent? {
    val id = obj.optString("id", "").trim().ifEmpty { fallbackId }.trim()
    if (id.isEmpty() || !ID_PATTERN.matches(id)) return null
    val packages = readStringList(obj, "packages")
    if (packages.isEmpty() || packages.any { !isValidPackage(it) }) return null
    val title = obj.optString("title", "").trim().ifEmpty { id }
    val description = obj.optString("description", "").trim()
    val postCommands = readStringList(obj, "postCommands", "post_commands")
    return UbuntuComponent(id, title, description, packages, postCommands)
  }

  /**
   * 解析组件 JSON：支持 `{"components":[...]}`、裸数组或 `{ "<id>": {...} }` 映射。
   * 损坏/无效条目跳过。
   */
  @JvmStatic
  fun parseJson(text: String?): List<UbuntuComponent> {
    if (text.isNullOrBlank()) return emptyList()
    val trimmed = text.trim()
    val array: JSONArray =
        try {
          if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
          } else {
            val root = JSONObject(trimmed)
            val explicit = root.optJSONArray("components")
            if (explicit != null) {
              explicit
            } else {
              val built = JSONArray()
              val keys = root.keys()
              while (keys.hasNext()) {
                val key = keys.next()
                val value = root.optJSONObject(key)
                if (value != null) {
                  val comp = parseComponent(value, fallbackId = key)
                  if (comp != null) {
                    built.put(componentToJson(comp))
                  }
                }
              }
              built
            }
          }
        } catch (_: JSONException) {
          return emptyList()
        }
    val out = ArrayList<UbuntuComponent>()
    val seen = HashSet<String>()
    for (i in 0 until array.length()) {
      val item = array.optJSONObject(i) ?: continue
      val comp = parseComponent(item) ?: continue
      if (seen.add(comp.id)) {
        out.add(comp)
      }
    }
    return out
  }

  private fun componentToJson(comp: UbuntuComponent): JSONObject =
      JSONObject().apply {
        put("id", comp.id)
        put("title", comp.title)
        put("description", comp.description)
        put("packages", JSONArray(comp.packages))
        if (comp.postCommands.isNotEmpty()) {
          put("postCommands", JSONArray(comp.postCommands))
        }
      }

  /** 额外项（资源文件）按 id 覆盖内置项并保持内置顺序，新 id 追加到末尾。 */
  @JvmStatic
  fun merge(
      builtIns: List<UbuntuComponent>,
      extra: List<UbuntuComponent>,
  ): List<UbuntuComponent> {
    val out = LinkedHashMap<String, UbuntuComponent>()
    for (comp in builtIns) {
      out[comp.id] = comp
    }
    for (comp in extra) {
      out[comp.id] = comp
    }
    return out.values.toList()
  }

  @JvmStatic fun list(): List<UbuntuComponent> = builtIns()

  @JvmStatic
  fun list(context: Context): List<UbuntuComponent> {
    val app = context.applicationContext
    val extra =
        try {
          app.assets.open(ASSET_NAME).bufferedReader(Charsets.UTF_8).use { it.readText() }
              .let { parseJson(it) }
        } catch (_: Exception) {
          emptyList()
        }
    return merge(builtIns(), extra)
  }

  @JvmStatic fun get(id: String): UbuntuComponent? = builtIns().firstOrNull { it.id == id }

  @JvmStatic
  fun get(context: Context, id: String): UbuntuComponent? =
      list(context).firstOrNull { it.id == id }

  /**
   * 安装一个组件：先 `apt-get update` 再安装包，最后执行 postCommands。
   *
   * <p>网络检查、环境检查与审计都在这里做，UI/工具共用同一条链路。
   *
   * @param onOutput 逐行日志回调（可空）
   * @return 是否安装成功
   */
  @JvmStatic
  @JvmOverloads
  fun install(context: Context, id: String, onOutput: ((String) -> Unit)? = null): Boolean {
    val app = context.applicationContext
    val comp = get(app, id)
    if (comp == null) {
      onOutput?.invoke("未知组件：$id。可用：" + list(app).joinToString(", ") { it.id })
      audit(app, "component_install", "unknown id=$id", false)
      return false
    }
    return install(context, listOf(comp), onOutput)
  }

  /**
   * 一次安装多个组件：合并去重后共用同一条 apt 命令，依赖 apt 自己解决包间依赖。
   *
   * @param components 非空且必须全部是已注册组件
   */
  @JvmStatic
  @JvmOverloads
  fun install(
      context: Context,
      components: List<UbuntuComponent>,
      onOutput: ((String) -> Unit)? = null,
  ): Boolean {
    val app = context.applicationContext
    val known = list(app).associateBy { it.id }
    val unknown = components.filter { it.id !in known.keys }
    if (components.isEmpty() || unknown.isNotEmpty()) {
      val message =
          "未知组件：" + unknown.joinToString(", ") { it.id }.ifEmpty { "<空>" } +
              "。可用：" + known.keys.joinToString(", ")
      onOutput?.invoke(message)
      audit(app, "component_install", "unknown ids=${unknown.joinToString(",") { it.id }}", false)
      return false
    }
    val ids = components.joinToString(",") { it.id }
    val packages = components.flatMap { it.packages }.distinct()
    if (!UbuntuEnvironment.isInstalled(app)) {
      val message =
          "Ubuntu 环境未安装。请先安装 Ubuntu（install_build_tool tool=ubuntu 或 构建环境→工具链）。"
      onOutput?.invoke(message)
      audit(app, "component_install", "$ids: $message", false)
      return false
    }
    try {
      UbuntuNetworkPolicy.requireNetwork(app, "apt install ${components.joinToString(",") { it.id }}")
    } catch (e: Exception) {
      // requireNetwork 抛 IOException（不是 RuntimeException），这里必须一起捕获。
      val message = "网络不可用：${e.message ?: e.javaClass.simpleName}"
      onOutput?.invoke(message)
      audit(app, "component_install", "${components.joinToString(",") { it.id }}: $message", false)
      return false
    }

    val quotedPackages =
        packages.filter { isValidPackage(it) }.joinToString(" ") { UbuntuShell.shellQuote(it) }
    if (quotedPackages.isEmpty()) {
      val message = "组件 $ids 没有有效的包定义"
      onOutput?.invoke(message)
      audit(app, "component_install", "$ids: $message", false)
      return false
    }
    val script =
        buildString {
          appendLine("export DEBIAN_FRONTEND=noninteractive")
          appendLine(ContainerScripts.APT_LOCK_ACQUIRE)
          appendLine("ok=1")
          appendLine("apt-get update -y || ok=0")
          appendLine("if [ \"\$ok\" = \"1\" ]; then")
          appendLine("  apt-get install -y --no-install-recommends $quotedPackages")
          appendLine("  [ \$? -eq 0 ] || ok=0")
          appendLine("fi")
          appendLine(ContainerScripts.APT_LOCK_RELEASE)
          appendLine(
              "if [ \"\$ok\" != \"1\" ]; then echo '组件安装失败（apt 返回非零）'; exit 1; fi")
          if (components.any { it.postCommands.isNotEmpty() }) {
            appendLine("set -e")
          }
          for (component in components) {
            for (command in component.postCommands) {
              val trimmed = command.trim()
              if (trimmed.isNotEmpty()) appendLine(trimmed)
            }
          }
          appendLine("echo '组件安装完成：$ids'")
        }
    val result =
        try {
          UbuntuEnvironment.container(app).runScript(
              script = script,
              timeoutMs = INSTALL_TIMEOUT_MS,
              onOutput = { line -> onOutput?.invoke(line) },
          )
        } catch (e: Exception) {
          val message = "安装异常：${e.message ?: e.javaClass.simpleName}"
          onOutput?.invoke(message)
          audit(app, "component_install", "$ids: $message", false)
          return false
        }
    val success = result.isSuccess
    if (!success) {
      val reason =
          when {
            result.failure != null -> "安装失败：${result.failure}"
            result.timedOut -> "安装超时"
            result.cancelled -> "安装已取消"
            else -> "安装失败，退出码 ${result.exitCode}"
          }
      onOutput?.invoke(reason)
    }
    audit(
        app,
        "component_install",
        "$ids packages=${packages.joinToString(",")} exit=${result.exitCode} success=$success",
        success,
    )
    return success
  }

  /** 查询包在容器里已安装的版本；未安装或环境不可用时返回 null。 */
  @JvmStatic
  fun installedVersion(context: Context, packageName: String): String? {
    val pkg = packageName.trim()
    if (!isValidPackage(pkg)) return null
    val app = context.applicationContext
    if (!UbuntuEnvironment.isInstalled(app)) return null
    val script = "dpkg-query -W -f='\${Version}\\n' " + UbuntuShell.shellQuote(pkg) + " 2>/dev/null | head -n 1"
    val result = runCatching { UbuntuShell.runBash(app, script, VERSION_TIMEOUT_MS) }.getOrNull() ?: return null
    if (!result.isSuccess) return null
    val version = result.stdout.trim()
    return version.ifEmpty { null }
  }

  private fun audit(context: Context, action: String, detail: String, success: Boolean) {
    runCatching { UbuntuAuditLog.record(context, action, detail, success) }
  }
}
