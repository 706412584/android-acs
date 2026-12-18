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
 *
 *  Ported from CodeOnTheGo (appdevforall/CodeOnTheGo):
 *  app/src/main/java/org/appdevforall/codeonthego/app/strictmode/StrictModeManager.kt
 */

package com.tom.rv2ide.app.strictmode

import android.os.StrictMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * @author Akash Yadav
 */
object StrictModeManager {
  private val logger = LoggerFactory.getLogger(StrictModeManager::class.java)

  @Volatile private var _config = StrictModeConfig.DEFAULT
  private val mutex = Mutex()

  /**
   * Get the current strict mode configuration.
   */
  val config: StrictModeConfig
    get() = _config

  /** 测试缝：允许测试重新安装配置（应用启动线程可能已先安装 reprieve=true 的配置）。 */
  @androidx.annotation.VisibleForTesting
  internal fun resetForTest() {
    _config = StrictModeConfig.DEFAULT
  }

  /**
   * Install strict mode configuration in the current runtime.
   *
   * @param config The strict mode configuration to install.
   */
  suspend fun install(config: StrictModeConfig) =
      mutex.withLock {
        if (_config !== StrictModeConfig.DEFAULT) {
          logger.warn("Attempt to re-install StrictMode configuration. Ignoring.")
          return@withLock
        }

        this._config = config

        if (!config.enabled) {
          // strict mode is disabled
          return@withLock
        }

        withContext(Dispatchers.Main.immediate) {
          // install strict mode on the main thread, so that the thread policy
          // applies to the main thread only

          StrictMode.setThreadPolicy(
              StrictMode.ThreadPolicy.Builder()
                  .detectAll()
                  .penaltyListener(config.executorService, ViolationDispatcher::onThreadViolation)
                  .build(),
          )

          StrictMode.setVmPolicy(
              StrictMode.VmPolicy.Builder()
                  .detectAll()
                  .penaltyListener(config.executorService, ViolationDispatcher::onVmViolation)
                  .build(),
          )
        }
      }
}
