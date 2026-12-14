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

package com.tom.rv2ide.proot

/**
 * 在容器内执行的脚本片段。
 *
 * <p>这些脚本在 Ubuntu 的 `/bin/sh` 下运行，由宿主拼装后通过 proot 执行。
 * 参数一律经环境变量传入（`ACS_APT_MIRRORS`、`ACS_TZ`），不拼进脚本文本。
 */
object ContainerScripts {

  /** 镜像站列表所在的环境变量，空格分隔，按优先级排列。 */
  const val ENV_APT_MIRRORS = "ACS_APT_MIRRORS"

  /** 时区（IANA 名）所在的环境变量。 */
  const val ENV_TIME_ZONE = "ACS_TZ"

  /**
   * 「安装基础工具」会装的包。
   *
   * <p>`iputils-ping` 提供 `ping`；`procps` 提供 `ps`、`top`；`tzdata` 提供时区数据。
   * 混进非必需的包会让整条安装在部分镜像上失败，所以只列必需的。
   */
  const val BASE_PACKAGES = "curl wget git ca-certificates xz-utils procps iputils-ping python3-pip tzdata"

  /**
   * apt 的网络配置，写入 `/etc/apt/apt.conf.d/99-acs-network`。
   *
   * <p>强制 IPv4：手机网络的 IPv6 常常配了路由却出不去，是 apt 卡住的头号原因。
   * 只下载英文索引：每次更新能省下几十 MB。
   */
  const val APT_NET_CONF =
      """Acquire::ForceIPv4 "true";
Acquire::Languages "en";
Acquire::Retries "3";
Acquire::http::Timeout "60";
Acquire::https::Timeout "60";
"""

  /**
   * 等待并取得 apt 互斥锁。执行完命令后用 [APT_LOCK_RELEASE] 释放。
   *
   * <p>apt 自己的锁只保护写操作，`install` 解析包名时读索引是不加锁的。与另一条 apt
   * 命令并发时会读到正在重建的索引，报「Unable to locate package」——看起来像包名写错，
   * 实际是竞态。锁目录里记着持有者的进程号，持有者已经退出时立即破锁，不必干等。
   */
  val APT_LOCK_ACQUIRE =
      """i=0
until mkdir /tmp/acs-apt.lock 2>/dev/null; do
  held=${'$'}(cat /tmp/acs-apt.lock/pid 2>/dev/null)
  if [ -n "${'$'}held" ] && ! kill -0 "${'$'}held" 2>/dev/null; then
    echo "持锁进程已退出，清除残留锁"
    rm -rf /tmp/acs-apt.lock
    continue
  fi
  [ "${'$'}i" -eq 0 ] && echo "检测到其他 apt 任务正在运行，排队等待…"
  i=${'$'}(( i + 1 ))
  if [ "${'$'}i" -gt 150 ]; then
    if [ -z "${'$'}held" ]; then
      age=${'$'}(( ${'$'}(date +%s) - ${'$'}(stat -c %Y /tmp/acs-apt.lock 2>/dev/null || echo 0) ))
      if [ "${'$'}age" -gt 300 ]; then rm -rf /tmp/acs-apt.lock; fi
    fi
    i=0
  fi
  sleep 2
done
echo ${'$'}${'$'} > /tmp/acs-apt.lock/pid
"""

  const val APT_LOCK_RELEASE = "rm -rf /tmp/acs-apt.lock"

  /**
   * 生成 `/etc/apt/sources.list.d/ubuntu.sources` 的内容（deb822 格式）。
   *
   * @param host 镜像站的主机名，例如 `mirrors.aliyun.com`
   * @param codename 发行版代号，例如 `resolute`
   */
  fun aptSources(host: String, codename: String, withSignature: Boolean): String =
      buildString {
        appendLine("Types: deb")
        appendLine("URIs: http://$host/${UbuntuBase.APT_REPO}/")
        appendLine("Suites: $codename $codename-updates $codename-backports $codename-security")
        appendLine("Components: main restricted universe multiverse")
        if (withSignature) {
          appendLine("Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg")
        }
      }

  /**
   * 容器内换源的 shell 函数，不含调用。
   *
   * <p>按 `/etc/os-release` 里的代号与 `dpkg --print-architecture` 的架构整份重写软件源，
   * 不用 sed 打补丁。逐个镜像试 `apt-get update`，成功即停；全部失败时恢复原来的软件源。
   *
   * <p>用 http 而不是 https：少一层证书依赖，初始镜像没装 `ca-certificates` 时也能工作。
   */
  const val APT_MIRROR_FUNCS =
      """# 写入指定镜像的 apt 软件源。只改自己管理的 ubuntu.sources，不动用户添加的其他源文件。
write_apt_sources() {
  rm -f /etc/apt/sources.list
  rm -f /etc/apt/sources.list.d/ubuntu.sources
  mkdir -p /etc/apt/sources.list.d
  {
    echo "Types: deb"
    echo "URIs: http://${'$'}1/${'$'}repo/"
    echo "Suites: ${'$'}suites"
    echo "Components: ${'$'}comps"
    [ -n "${'$'}signed_by" ] && echo "${'$'}signed_by"
  } > /etc/apt/sources.list.d/ubuntu.sources
}

# 解析发行版代号与架构，设置 repo、suites、comps、signed_by。
resolve_apt_target() {
  . /etc/os-release 2>/dev/null
  code="${'$'}{VERSION_CODENAME:-}"
  case "${'$'}{ID:-}" in
    ubuntu|debian) ;;
    *) echo "仅支持 Ubuntu/Debian 容器"; return 1 ;;
  esac
  [ -z "${'$'}code" ] && return 1
  arch=${'$'}(dpkg --print-architecture 2>/dev/null || uname -m)
  # arm64 与 armhf 的包在 ubuntu-ports，只有 amd64 和 i386 在 ubuntu。
  case "${'$'}arch" in
    amd64|i386) repo="ubuntu" ;;
    *) repo="ubuntu-ports" ;;
  esac
  suites="${'$'}code ${'$'}code-updates ${'$'}code-backports ${'$'}code-security"
  comps="main restricted universe multiverse"
  signed_by=""
  [ -f /usr/share/keyrings/ubuntu-archive-keyring.gpg ] && signed_by="Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg"
  return 0
}

# 逐个镜像写入软件源并验证，成功即停；全部失败时恢复原软件源。
# 镜像列表取自环境变量 ACS_APT_MIRRORS。
setup_apt_mirror() {
  if ! resolve_apt_target; then
    echo "无法识别发行版代号，跳过换源"
    return 1
  fi
  bak=/etc/apt/acs-mirror-backup
  rm -rf "${'$'}bak"; mkdir -p "${'$'}bak"
  [ -f /etc/apt/sources.list ] && cp /etc/apt/sources.list "${'$'}bak/" 2>/dev/null
  [ -d /etc/apt/sources.list.d ] && cp -a /etc/apt/sources.list.d "${'$'}bak/" 2>/dev/null
  for host in ${'$'}ACS_APT_MIRRORS; do
    write_apt_sources "${'$'}host"
    if apt-get update -y >/tmp/acs-mirror.log 2>&1; then
      echo "已换源：${'$'}host/${'$'}repo"
      rm -rf "${'$'}bak"
      return 0
    fi
    echo "镜像 ${'$'}host 不可用，尝试下一个…"
  done
  echo "所有镜像不可用，恢复原软件源"
  rm -f /etc/apt/sources.list
  rm -rf /etc/apt/sources.list.d
  [ -f "${'$'}bak/sources.list" ] && cp "${'$'}bak/sources.list" /etc/apt/sources.list 2>/dev/null
  [ -d "${'$'}bak/sources.list.d" ] && mv "${'$'}bak/sources.list.d" /etc/apt/sources.list.d 2>/dev/null
  rm -rf "${'$'}bak"
  return 1
}
"""

  /**
   * 「安装基础工具」的完整脚本：检查软件源（不通就换源）、修复中断的安装、安装基础包、
   * 设置时区。每条命令的输出同时显示在界面上并写入 `/tmp/acs-base-tools.log`。
   */
  val INSTALL_BASE_TOOLS =
      """#!/bin/sh
# 由 AndroidCodeStudio 生成：在 Ubuntu 容器里安装基础工具。
export DEBIAN_FRONTEND=noninteractive
log=/tmp/acs-base-tools.log
: > "${'$'}log"
rc=/tmp/acs-base-tools.rc

# 管道里的 ${'$'}? 是 tee 的退出码，所以让子 shell 把命令自身的状态写进文件再取回。
run_logged() {
  rm -f "${'$'}rc"
  { "${'$'}@" 2>&1; echo ${'$'}? > "${'$'}rc"; } | tee -a "${'$'}log"
  s=${'$'}(cat "${'$'}rc" 2>/dev/null)
  [ -n "${'$'}s" ] && return "${'$'}s"
  return 1
}

fail() {
  ${APT_LOCK_RELEASE}
  echo ""
  echo "安装失败，日志尾部："
  tail -n 25 "${'$'}log" 2>/dev/null
  exit 1
}

# 下面的换源要用到 setup_apt_mirror，函数定义必须随脚本一起带上。
${APT_MIRROR_FUNCS}
mkdir -p /etc/apt/apt.conf.d
cat > /etc/apt/apt.conf.d/99-acs-network <<'ACS_NET_CONF'
${APT_NET_CONF}ACS_NET_CONF
${APT_LOCK_ACQUIRE}
if ! run_logged apt-get update -y; then
  echo "当前软件源不可用，正在尝试切换镜像…"
  setup_apt_mirror || true
  run_logged apt-get update -y || fail
fi
# 上次 apt 被中断会留下未配置的包，不先修复的话后面的安装会直接报错。
run_logged dpkg --configure -a || true
run_logged apt-get install -y --no-install-recommends ${BASE_PACKAGES} || fail
${APT_LOCK_RELEASE}
if [ -n "${'$'}ACS_TZ" ] && [ -f "/usr/share/zoneinfo/${'$'}ACS_TZ" ]; then
  ln -sf "/usr/share/zoneinfo/${'$'}ACS_TZ" /etc/localtime
  echo "${'$'}ACS_TZ" > /etc/timezone
fi
echo ""
echo "基础工具安装完成。"
exit 0
"""
}
