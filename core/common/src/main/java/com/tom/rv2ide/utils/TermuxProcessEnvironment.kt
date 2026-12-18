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
package com.tom.rv2ide.utils

import java.io.File

/**
 * 把 Termux 运行环境注入子进程环境变量（PATH/LD_LIBRARY_PATH/HOME/TMPDIR/LANG/PREFIX）。
 *
 * <p>移植自 CoGo 的 `TermuxProcessEnvironment`；供插件命令与终端服务启动 shell 时使用。
 */
object TermuxProcessEnvironment {
  @JvmStatic
  fun applyTo(
      env: MutableMap<String, String>,
      termuxRoot: File,
  ) {
    val termuxBase = termuxRoot.absolutePath
    val termuxBin = "$termuxBase/usr/bin"
    val termuxLib = "$termuxBase/usr/lib"

    val existingPath = env["PATH"] ?: ""
    if (!existingPath.contains(termuxBin)) {
      env["PATH"] = "$termuxBin:$existingPath"
    }

    val existingLdPath = env["LD_LIBRARY_PATH"] ?: ""
    if (!existingLdPath.contains(termuxLib)) {
      env["LD_LIBRARY_PATH"] = "$termuxLib:$existingLdPath"
    }

    env.putIfAbsent("HOME", "$termuxBase/home")
    env.putIfAbsent("TMPDIR", "$termuxBase/usr/tmp")
    env.putIfAbsent("LANG", "en_US.UTF-8")
    env.putIfAbsent("PREFIX", "$termuxBase/usr")
  }
}
