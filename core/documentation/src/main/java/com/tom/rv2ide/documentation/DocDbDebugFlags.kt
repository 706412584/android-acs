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

package com.tom.rv2ide.documentation

import java.io.File

/**
 * 文档库调试旗标（04 Phase 2）：`/sdcard/Download/` 下文件存在即开，沿用 CoGo 习惯，文件名
 * 改为 ACS 身份 `AndroidCodeStudio.*`，同时识别 CoGo 旧名（方便复用既有调试脚本）。
 *
 * <p>仅在 debug 构建生效：release 包不读 `/sdcard/Download` 的调试覆盖或旗标（设计 §4.12）。
 * 旗标在服务器/拦截器构造时读取并冻结，改后需重启进程。
 */
object DocDbDebugFlags {

  const val DEBUG_FLAG = "AndroidCodeStudio.docdb.debug"
  const val EXPERIMENTS_FLAG = "AndroidCodeStudio.exp"
  const val CLEAR_CACHE_FLAG = "AndroidCodeStudio.docdb.cs0"
  const val NO_INTERCEPT_FLAG = "AndroidCodeStudio.nointercept"
  const val DEBUG_DATABASE = "documentation.db"

  private const val LEGACY_DEBUG_FLAG = "CodeOnTheGo.webserver.debug"
  private const val LEGACY_EXPERIMENTS_FLAG = "CodeOnTheGo.exp"
  private const val LEGACY_CLEAR_CACHE_FLAG = "CodeOnTheGo.webserver.cs0"
  private const val LEGACY_NO_INTERCEPT_FLAG = "CodeOnTheGo.nointercept"

  /** `/sdcard/Download`，取不到时返回 null（JVM 单测或存储未就绪）。 */
  @JvmStatic
  fun downloadDir(): File? =
      runCatching {
        File(android.os.Environment.getExternalStorageDirectory(), "Download")
      }.getOrNull()

  /** 调试覆盖数据库路径；非 debug 构建返回 null。 */
  @JvmStatic
  fun debugDatabaseFile(): File? {
    if (!BuildConfig.DEBUG) return null
    return downloadDir()?.let { File(it, DEBUG_DATABASE) }
  }

  /** WebServer 详细日志。 */
  @JvmStatic
  fun debugEnabled(): Boolean = flagExists(DEBUG_FLAG, LEGACY_DEBUG_FLAG)

  /** `/pr/ex` 实验样式开关。 */
  @JvmStatic
  fun experimentsEnabled(): Boolean = flagExists(EXPERIMENTS_FLAG, LEGACY_EXPERIMENTS_FLAG)

  /** 清模板缓存（WebServer 与共享拦截器两处）。 */
  @JvmStatic
  fun clearCacheEnabled(): Boolean = flagExists(CLEAR_CACHE_FLAG, LEGACY_CLEAR_CACHE_FLAG)

  /** 关闭进程内拦截，回退到 WebServer（对照两种传输）。 */
  @JvmStatic
  fun noInterceptEnabled(): Boolean = flagExists(NO_INTERCEPT_FLAG, LEGACY_NO_INTERCEPT_FLAG)

  private fun flagExists(name: String, legacyName: String): Boolean {
    if (!BuildConfig.DEBUG) return false
    val dir = downloadDir() ?: return false
    return runCatching { File(dir, name).exists() || File(dir, legacyName).exists() }
        .getOrDefault(false)
  }
}
