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

import android.os.Environment
import androidx.annotation.VisibleForTesting
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 文件旗标（07b 阶段 2 / 对应 CoGo `FeatureFlags`）。哨兵文件放在公共 `Download/` 目录：
 *
 * - `AndroidIDE-ACS.exp`：实验总开关（见 [Experiments]）
 * - `AndroidIDE-ACS.logd`：调试日志上报
 * - `AndroidIDE-ACS.a3s19`：StrictMode reprieve（只 log 不崩）
 * - `AndroidIDE-ACS.a2s2`：StrictMode pardon（完全不安装）
 *
 * <p>每进程只读一次（[initialize]）；改文件后需 force-stop 再冷启。读取失败保留旧快照且不
 * 置闩锁（下次重试）。direct-boot 下外部存储不可见时得到全 false 快照，凭证存储可用后可调
 * [refresh] 重读。
 */
object FeatureFlags {
  private const val EXPERIMENTS_FILE_NAME = "AndroidIDE-ACS.exp"
  private const val LOGD_FILE_NAME = "AndroidIDE-ACS.logd"
  private const val REPRIEVE_FILE_NAME = "AndroidIDE-ACS.a3s19"
  private const val PARDON_FILE_NAME = "AndroidIDE-ACS.a2s2"

  private data class FlagsCache(
      val experimentsEnabled: Boolean = false,
      val debugLoggingEnabled: Boolean = false,
      val reprieveEnabled: Boolean = false,
      val pardonEnabled: Boolean = false,
  ) {
    companion object {
      val DEFAULT = FlagsCache()
    }
  }

  @Volatile private var flags = FlagsCache.DEFAULT
  private var loaded = false
  private val mutex = Mutex()

  @Suppress("DEPRECATION")
  private val downloadsDir: File by lazy {
    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
  }

  /** 测试缝：JVM 单测可指向临时目录或抛异常。 */
  @VisibleForTesting internal var flagFileResolver: (String) -> File = { File(downloadsDir, it) }

  @VisibleForTesting
  internal fun resetForTest() {
    flags = FlagsCache.DEFAULT
    loaded = false
  }

  internal val isExperimentsEnabled: Boolean
    get() = flags.experimentsEnabled

  val isDebugLoggingEnabled: Boolean
    get() = flags.debugLoggingEnabled

  val isReprieveEnabled: Boolean
    get() = flags.reprieveEnabled

  val isPardonEnabled: Boolean
    get() = flags.pardonEnabled

  /** 幂等：已加载后不再读盘。 */
  suspend fun initialize() {
    mutex.withLock {
      if (loaded) return
      loadLocked()
    }
  }

  /** 强制重读，替换已闩锁快照（例如凭证存储可用后或测试）。 */
  suspend fun refresh() {
    mutex.withLock { loadLocked() }
  }

  private suspend fun loadLocked() {
    withContext(Dispatchers.IO) {
      runCatching {
            FlagsCache(
                experimentsEnabled = flagFileResolver(EXPERIMENTS_FILE_NAME).isFile,
                debugLoggingEnabled = flagFileResolver(LOGD_FILE_NAME).isFile,
                reprieveEnabled = flagFileResolver(REPRIEVE_FILE_NAME).isFile,
                pardonEnabled = flagFileResolver(PARDON_FILE_NAME).isFile,
            )
          }
          .onSuccess {
            flags = it
            loaded = true
          }
      // 失败：保留旧快照且不置 loaded，下次 initialize 重试。
    }
  }
}
