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

package com.tom.rv2ide.quickbuild

import android.content.Context
import com.tom.rv2ide.quickbuild.service.session.QuickBuildSessionManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import org.slf4j.LoggerFactory

/**
 * Where main-thread code gets the Quick Build session manager from.
 *
 * <p>The first resolve builds the whole graph ([QuickBuildGraph.build]) - it reads shared
 * preferences and noBackupFilesDir, and the manager's init block starts a thread and several
 * collectors - so it must run off the main thread, and only one place may be the first:
 * [warmUp], which the editor runs on the IO dispatcher at project start. Everything on the main
 * thread reads [sessionManagerOrNull] - the manager once the warm-up has built it, else null -
 * so no main-thread call can be the one that builds the graph. A caller that must reach the
 * manager rather than skip when it is not built yet [await]s it.
 *
 * <p>Ported from CodeOnTheGo `QuickBuildGraphWarmUp`, adapted from Koin resolution to
 * [QuickBuildGraph] and from `Experiments` to [QuickBuildGate].
 */
class QuickBuildGraphWarmUp internal constructor(
    private val isEnabled: () -> Boolean,
    private val resolve: (Context) -> QuickBuildSessionManager?,
) {
  private val built = MutableStateFlow<QuickBuildSessionManager?>(null)

  /**
   * The manager once [warmUp] has built it, else null - also null when the feature is off.
   * Never resolves, so it is safe on the main thread.
   */
  val sessionManagerOrNull: QuickBuildSessionManager?
    get() = if (isEnabled()) built.value ?: QuickBuildGraph.sessionManagerOrNull else null

  /**
   * Resolves the manager, building the graph on the first call. Call off the main thread.
   * Null when the feature is off or the resolve failed; a failed resolve is not cached, so the
   * next call retries it.
   */
  fun warmUp(context: Context): QuickBuildSessionManager? {
    if (!isEnabled()) {
      return null
    }
    built.value?.let { return it }
    return resolve(context)?.also { built.value = it }
  }

  /**
   * Suspends until [warmUp] has built the manager. Returns null at once when the feature is
   * off; while a failed resolve is awaiting its retry this waits, bounded by the caller's scope.
   */
  suspend fun await(): QuickBuildSessionManager? {
    if (!isEnabled()) {
      return null
    }
    return built.filterNotNull().first()
  }

  companion object {
    private val log = LoggerFactory.getLogger("QB-GraphWarmUp")

    /** The one instance production code shares, fronting [QuickBuildGraph]. */
    val INSTANCE =
        QuickBuildGraphWarmUp(
            isEnabled = { QuickBuildGate.isEnabled() },
            resolve = { context ->
              runCatching { QuickBuildGraph.build(context).sessionManager }
                  .onFailure { log.error("Quick Build session manager unavailable", it) }
                  .getOrNull()
            },
        )
  }
}
