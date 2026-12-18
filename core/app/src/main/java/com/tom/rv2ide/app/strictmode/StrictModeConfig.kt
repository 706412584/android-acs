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
 *  app/src/main/java/org/appdevforall/codeonthego/app/strictmode/StrictModeConfig.kt
 */

package com.tom.rv2ide.app.strictmode

import com.tom.rv2ide.utils.FeatureFlags
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Configuration for strict mode.
 *
 * @property enabled Whether strict mode should be enabled or not.
 * @property isReprieveEnabled Whether to enable reprieve or not.
 * @property executorService The executor service on which the violation listener is invoked.
 * @author Akash Yadav
 */
data class StrictModeConfig(
    val enabled: Boolean,
    val isReprieveEnabled: Boolean = FeatureFlags.isReprieveEnabled,
    val executorService: ExecutorService = Executors.newSingleThreadExecutor(),
) {
  companion object {
    /**
     * The default strict mode configuration.
     */
    val DEFAULT = StrictModeConfig(enabled = true)
  }
}
