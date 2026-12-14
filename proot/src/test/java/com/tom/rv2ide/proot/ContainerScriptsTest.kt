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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContainerScriptsTest {

  private val script = ContainerScripts.INSTALL_BASE_TOOLS

  /**
   * 换源函数必须随脚本一起带上。
   *
   * <p>曾经漏掉过：脚本调用了 `setup_apt_mirror`，正文里却没有它的定义，软件源不通时
   * 换源一步报「command not found」又被 `|| true` 吞掉，用户只看到 apt 失败。
   */
  @Test
  fun mirrorFunctionsDefinedBeforeUse() {
    val definition = script.indexOf("setup_apt_mirror() {")
    val call = script.indexOf("setup_apt_mirror ||")
    assertTrue("脚本里没有 setup_apt_mirror 的定义", definition >= 0)
    assertTrue(call > definition)
    assertTrue(script.contains("resolve_apt_target() {"))
    assertTrue(script.contains("write_apt_sources() {"))
  }

  @Test
  fun installsAllBasePackages() {
    assertTrue(script.contains("apt-get install -y --no-install-recommends ${ContainerScripts.BASE_PACKAGES}"))
    for (pkg in listOf("curl", "git", "ca-certificates", "procps", "tzdata")) {
      assertTrue(pkg, ContainerScripts.BASE_PACKAGES.split(' ').contains(pkg))
    }
  }

  @Test
  fun lockReleasedOnBothPaths() {
    // 成功和失败两条路都要释放 apt 锁，否则下一次 apt 会排队等满超时。
    assertTrue(script.split(ContainerScripts.APT_LOCK_RELEASE).size - 1 >= 2)
    // 比较的是实际调用：前面嵌入的换源函数体里也有 apt-get update，但那只是定义。
    val lock = script.indexOf("mkdir /tmp/acs-apt.lock")
    val firstUpdate = script.indexOf("run_logged apt-get update -y")
    assertTrue(lock >= 0 && firstUpdate >= 0)
    assertTrue("apt 调用必须在取得锁之后", lock < firstUpdate)
  }

  @Test
  fun noUnresolvedKotlinTemplates() {
    // 漏写 ${'$'} 转义时，Kotlin 模板会在编译期展开成空串或报错；这里守住常见漏网之鱼。
    assertFalse(script.contains("\${APT_"))
    assertFalse(script.contains("\${BASE_PACKAGES}"))
  }

  @Test
  fun aptSourcesUsesPortsRepoOverHttp() {
    val text = ContainerScripts.aptSources("mirrors.aliyun.com", "resolute", withSignature = true)
    assertTrue(text.contains("URIs: http://mirrors.aliyun.com/ubuntu-ports/"))
    assertTrue(text.contains("Suites: resolute resolute-updates resolute-backports resolute-security"))
    assertTrue(text.contains("Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg"))
    assertEquals(
        false,
        ContainerScripts.aptSources("h", "resolute", withSignature = false).contains("Signed-By"),
    )
  }
}
