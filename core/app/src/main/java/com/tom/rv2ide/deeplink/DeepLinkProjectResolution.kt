/*
 *  This file is part of AndroidIDE.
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
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.deeplink

import android.app.Activity
import com.tom.rv2ide.resources.R.string
import com.tom.rv2ide.utils.ProjectNameLookup
import com.tom.rv2ide.utils.flashError
import com.tom.rv2ide.utils.lookupValidProjectByName
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("DeepLinkProjectResolution")

/**
 * [resolveDeepLinkProject] 的结果。把“没有这个项目”与“无法判断”分开：确定不存在的结果
 * 调用方可以记住，而瞬时文件系统失败（EACCES/EIO）绝不能把有效链接永久静默。
 */
sealed interface DeepLinkProjectLookup {
  data class Found(val projectDir: File) : DeepLinkProjectLookup

  /** 确定不存在该名字的项目。 */
  data object NotFound : DeepLinkProjectLookup

  /**
   * 通配符链接到达了按名查找路径，但没有打开的项目可用于解析它。确定结果，由调用方提示
   * `msg_deeplink_no_project_open`。
   */
  data object NoProjectOpen : DeepLinkProjectLookup

  /** 查找因与项目存在性无关的原因失败；不要记录为已消费。 */
  data object Unverifiable : DeepLinkProjectLookup
}

/**
 * 在 [projectsRoot] 下按名解析并校验深链目标项目，失败时在主线程用 `flashError` 提示。
 * 调用方需在后台调度器（如 `Dispatchers.IO`）调用；函数内部只为错误提示切到主线程。
 *
 * <p>除 [Found] 外的每种失败都已自行提示；调用方仍需根据具体类型决定是否记录 consumed：
 * [Unverifiable] 不能记录。
 */
suspend fun Activity.resolveDeepLinkProject(
    projectsRoot: File,
    projectName: String,
): DeepLinkProjectLookup {
  // 通配符没有 projectsRoot 下的目录可找——它指当前打开的项目；到达按名查找说明没有打开的项目。
  // 不在这里提示（消息由调用方决定是否展示），因为这是正常状态而非查找失败。
  if (projectName == DeepLinkRequest.WILDCARD_PROJECT) {
    log.warn("Wildcard deep link reached a by-name lookup; no project is open")
    return DeepLinkProjectLookup.NoProjectOpen
  }

  val lookup =
      try {
        lookupValidProjectByName(projectsRoot, projectName)
      } catch (e: CancellationException) {
        throw e
      } catch (e: SecurityException) {
        log.error("Failed to scan {} for deep link", projectsRoot, e)
        flashOnMain(getString(string.msg_deeplink_scan_failed))
        return DeepLinkProjectLookup.Unverifiable
      }

  return when (lookup) {
    is ProjectNameLookup.Found -> DeepLinkProjectLookup.Found(lookup.dir)

    is ProjectNameLookup.Unverifiable -> {
      log.error(
          "Could not determine whether project {} exists under {}",
          projectName,
          projectsRoot,
          lookup.cause,
      )
      // 用“扫描失败”而不是“没有名为 X 的项目”：告诉用户列表里看得见的项目不存在更糟。
      flashOnMain(getString(string.msg_deeplink_scan_failed))
      DeepLinkProjectLookup.Unverifiable
    }

    ProjectNameLookup.NotFound -> {
      flashOnMain(getString(string.msg_deeplink_project_not_found, projectName))
      DeepLinkProjectLookup.NotFound
    }
  }
}

private suspend fun Activity.flashOnMain(message: String) {
  withContext(Dispatchers.Main) {
    // 在切换线程后再次检查：Activity 可能在切换期间开始 finish。
    if (!isFinishing && !isDestroyed) flashError(message)
  }
}
