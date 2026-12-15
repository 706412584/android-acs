/*
 * This file is part of AndroidCodeStudio.
 *
 * AndroidCodeStudio is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidCodeStudio is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ubuntuservice

import com.tom.rv2ide.proot.ContainerScripts

/**
 * 独立 Ubuntu 服务 App 里可在线下载安装的组件定义。
 *
 * <p>组件通过内置 Ubuntu rootfs 里的 apt 安装，包名均来自 Ubuntu 26.04 官方仓库；
 * 应用内还支持输入任意 apt 包名进行自定义下载安装。
 */
data class UbuntuComponent(
    val id: String,
    val title: String,
    val category: String,
    val description: String,
    val packages: List<String>,
) {
  fun isInstalled(installedPackages: Set<String>): Boolean =
      packages.isNotEmpty() && packages.all { it in installedPackages }
}

/**
 * 组件目录、dpkg 安装状态解析与 apt 安装/卸载脚本生成（纯 Kotlin，可 JVM 单测）。
 */
object ComponentCatalog {

  private const val MAX_CUSTOM_PACKAGES = 30

  /** 镜像站主机名（不含协议与 /ubuntu-ports），与 ContainerScripts.setup_apt_mirror 协议一致。 */
  const val APT_MIRROR_HOSTS = "mirrors.aliyun.com repo.huaweicloud.com ports.ubuntu.com"

  /** 基础 rootfs 自带、不应作为组件包被卸载的运行时包。 */
  val BASE_RUNTIME_PACKAGES: Set<String> = setOf("php-cli", "ca-certificates")

  /** 包名只允许字母数字开头，后续允许 Debian 包名常见字符；禁止以 `-` 开头以免被当成参数。 */
  private val PACKAGE_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9+._:~=-]{0,199}$")

  private val builtInList: List<UbuntuComponent> =
      listOf(
          UbuntuComponent(
              id = "nginx",
              title = "Nginx",
              category = "Web / 服务",
              description = "轻量高性能 Web 服务器与反向代理。安装后可把 service.properties 的 command 改为 /usr/sbin/nginx -g 'daemon off;'。",
              packages = listOf("nginx"),
          ),
          UbuntuComponent(
              id = "php-fpm",
              title = "PHP-FPM 与 MySQL 扩展",
              category = "Web / 服务",
              description = "PHP FastCGI 进程管理器及 php-mysql 扩展，适合配合 Nginx 运行 PHP 站点。",
              packages = listOf("php-fpm", "php-mysql"),
          ),
          UbuntuComponent(
              id = "python3",
              title = "Python 3",
              category = "运行时",
              description = "Python 3 解释器、pip 与 venv；系统 pip 建议配合 venv 使用，避免 externally-managed 限制。",
              packages = listOf("python3", "python3-pip", "python3-venv"),
          ),
          UbuntuComponent(
              id = "nodejs",
              title = "Node.js / npm",
              category = "运行时",
              description = "Node.js 运行时与 npm 包管理器，可运行本地 Node 服务或前端工具链。",
              packages = listOf("nodejs", "npm"),
          ),
          UbuntuComponent(
              id = "go",
              title = "Go 工具链",
              category = "运行时",
              description = "Go 编译器与标准工具链（golang-go）。",
              packages = listOf("golang-go"),
          ),
          UbuntuComponent(
              id = "rust",
              title = "Rust 工具链",
              category = "运行时",
              description = "rustc 与 cargo。",
              packages = listOf("rustc", "cargo"),
          ),
          UbuntuComponent(
              id = "jdk",
              title = "OpenJDK",
              category = "运行时",
              description = "通过 default-jdk-headless 安装 OpenJDK 运行与编译工具。",
              packages = listOf("default-jdk-headless"),
          ),
          UbuntuComponent(
              id = "redis",
              title = "Redis",
              category = "数据库 / 缓存",
              description = "Redis 内存数据库与缓存服务（redis-server）。",
              packages = listOf("redis-server"),
          ),
          UbuntuComponent(
              id = "mariadb",
              title = "MariaDB",
              category = "数据库 / 缓存",
              description = "MariaDB 数据库服务端与客户端（mariadb-server、mariadb-client）。",
              packages = listOf("mariadb-server", "mariadb-client"),
          ),
          UbuntuComponent(
              id = "postgresql",
              title = "PostgreSQL",
              category = "数据库 / 缓存",
              description = "PostgreSQL 数据库服务。",
              packages = listOf("postgresql"),
          ),
          UbuntuComponent(
              id = "memcached",
              title = "Memcached",
              category = "数据库 / 缓存",
              description = "Memcached 内存缓存服务。",
              packages = listOf("memcached"),
          ),
          UbuntuComponent(
              id = "composer",
              title = "Composer",
              category = "开发工具",
              description = "PHP 依赖管理工具（需要已安装 PHP，内置运行时已包含 php-cli）。",
              packages = listOf("composer", "unzip", "git"),
          ),
          UbuntuComponent(
              id = "devtools",
              title = "常用命令行工具",
              category = "开发工具",
              description = "git、curl、wget、jq、ripgrep、unzip、xz-utils。",
              packages = listOf("git", "curl", "wget", "jq", "ripgrep", "unzip", "xz-utils"),
          ),
          UbuntuComponent(
              id = "sqlite3",
              title = "SQLite CLI",
              category = "数据库 / 缓存",
              description = "SQLite 命令行工具（sqlite3）。",
              packages = listOf("sqlite3"),
          ),
      )

  @JvmStatic fun builtIns(): List<UbuntuComponent> = builtInList

  @JvmStatic
  fun find(id: String?): UbuntuComponent? =
      if (id.isNullOrBlank()) null else builtInList.firstOrNull { it.id == id }

  /** 解析 dpkg 的 `/var/lib/dpkg/status`，返回所有状态为 installed 的包名。 */
  @JvmStatic
  fun parseInstalled(statusText: String): Set<String> {
    val installed = LinkedHashSet<String>()
    var pkg = ""
    var status = ""
    fun flush() {
      if (pkg.isNotEmpty() && status.endsWith(" ok installed")) {
        installed.add(pkg)
        val base = pkg.substringBefore(':')
        if (base.isNotEmpty()) {
          installed.add(base)
        }
      }
      pkg = ""
      status = ""
    }
    for (raw in statusText.lineSequence()) {
      val line = raw.trimEnd('\r')
      if (line.isEmpty()) {
        flush()
        continue
      }
      when {
        line.startsWith("Package:") -> pkg = line.substringAfter("Package:").trim()
        line.startsWith("Status:") -> status = line.substringAfter("Status:").trim()
      }
    }
    flush()
    return installed
  }

  /**
   * 解析用户输入的 apt 包名（空格、逗号、中文逗号分隔）。
   *
   * @return 去重后的包名列表；为空、超限或包含非法字符时返回 null
   */
  @JvmStatic
  fun parsePackageInput(raw: String?): List<String>? {
    if (raw == null) return null
    val tokens =
        raw.trim()
            .split(Regex("[\\s,，]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    if (tokens.isEmpty() || tokens.size > MAX_CUSTOM_PACKAGES) {
      return null
    }
    for (token in tokens) {
      if (!PACKAGE_PATTERN.matches(token)) {
        return null
      }
    }
    return tokens
  }

  @JvmStatic
  fun isValidPackageName(name: String): Boolean = PACKAGE_PATTERN.matches(name)

  /** 校验并过滤包名列表；用于脚本生成前兜底。 */
  @JvmStatic
  fun requireValidPackages(packages: List<String>): List<String> {
    val cleaned = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    require(cleaned.isNotEmpty()) { "组件包列表为空" }
    for (pkg in cleaned) {
      require(PACKAGE_PATTERN.matches(pkg)) { "包名不合法：$pkg" }
    }
    return cleaned
  }

  @JvmStatic
  fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

  /**
   * 生成容器内 apt 安装脚本。
   *
   * <p>会先写入 `policy-rc.d` 阻止包安装脚本自动拉起服务（proot 没有 systemd），并复用
   * [ContainerScripts] 的 apt 网络配置/互斥锁/换源函数；开始前先修复上次被中断的 dpkg 状态，
   * 默认源失败时通过 `setup_apt_mirror` 按阿里云 → 华为云 → Ubuntu ports 顺序切换并验证。
   */
  @JvmStatic
  fun installScript(packages: List<String>): String {
    val valid = requireValidPackages(packages)
    val quoted = valid.joinToString(" ") { shellQuote(it) }
    return buildString {
      appendLine("#!/bin/sh")
      appendLine("export DEBIAN_FRONTEND=noninteractive")
      appendLine("export APT_LISTCHANGES_FRONTEND=none")
      appendLine("export ACS_APT_MIRRORS=" + shellQuote(APT_MIRROR_HOSTS))
      appendLine("mkdir -p /etc/apt/apt.conf.d /usr/sbin")
      appendLine("cat > /etc/apt/apt.conf.d/99-acs-network <<'ACS_NET_CONF'")
      append(ContainerScripts.APT_NET_CONF)
      appendLine("ACS_NET_CONF")
      appendLine("if [ ! -e /usr/sbin/policy-rc.d ]; then")
      appendLine("  printf '#!/bin/sh\\nexit 101\\n' > /usr/sbin/policy-rc.d")
      appendLine("  chmod 755 /usr/sbin/policy-rc.d")
      appendLine("fi")
      appendLine(ContainerScripts.APT_LOCK_ACQUIRE)
      appendLine(ContainerScripts.APT_MIRROR_FUNCS)
      // 上次 apt/dpkg 被中断会留下未配置的包，先自愈再安装，避免只能清数据重来。
      appendLine("dpkg --configure -a || true")
      appendLine("apt-get -f install -y || true")
      appendLine("if ! apt-get update -y; then")
      appendLine("  echo \"默认软件源不可用，尝试切换镜像源…\"")
      appendLine("  setup_apt_mirror || true")
      appendLine("  apt-get update -y || true")
      appendLine("fi")
      appendLine("apt-get install -y --no-install-recommends $quoted")
      appendLine("rc=\$?")
      appendLine("if [ \"\$rc\" -ne 0 ]; then echo \"组件安装失败（apt 退出码 \$rc）\"; fi")
      appendLine(ContainerScripts.APT_LOCK_RELEASE)
      appendLine("exit \$rc")
    }
  }

  /** 生成容器内 apt 卸载脚本。 */
  @JvmStatic
  fun uninstallScript(packages: List<String>): String {
    val valid = requireValidPackages(packages)
    val quoted = valid.joinToString(" ") { shellQuote(it) }
    return buildString {
      appendLine("#!/bin/sh")
      appendLine("export DEBIAN_FRONTEND=noninteractive")
      appendLine("mkdir -p /etc/apt/apt.conf.d")
      appendLine("cat > /etc/apt/apt.conf.d/99-acs-network <<'ACS_NET_CONF'")
      append(ContainerScripts.APT_NET_CONF)
      appendLine("ACS_NET_CONF")
      appendLine(ContainerScripts.APT_LOCK_ACQUIRE)
      appendLine("dpkg --configure -a || true")
      appendLine("apt-get -f install -y || true")
      appendLine("apt-get remove --autoremove -y $quoted")
      appendLine("rc=\$?")
      appendLine("if [ \"\$rc\" -ne 0 ]; then echo \"组件卸载失败（apt 退出码 \$rc）\"; fi")
      appendLine(ContainerScripts.APT_LOCK_RELEASE)
      appendLine("exit \$rc")
    }
  }
}
