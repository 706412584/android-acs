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

package com.tom.rv2ide.services.builder

import java.util.concurrent.atomic.AtomicInteger
import org.slf4j.LoggerFactory

/**
 * Tracks whether an INTERNAL build is running - one the user never asked for that goes through the
 * same Gradle path as a Standard Run (today, Quick Build's proxy app build).
 *
 * An acquire that is never released is silent and permanent: the editor's build listener stays
 * suppressed (see [suppressWhileHeld]) so nothing ever clears "a build is running", and the toolbar
 * keeps the Cancel-build label until the process restarts. That is why [hold] is the only way in -
 * a caller cannot put a statement between the acquire and the try.
 *
 * @param onFirstAcquire runs on the OUTERMOST acquire only.
 * @param onHeldChanged runs with true on the outermost acquire and false on the matching release,
 *   so an observer can show a build the user did not start as "a build is running".
 */
class InternalBuildBracket(
    private val onFirstAcquire: () -> Unit = {},
    private val onHeldChanged: (Boolean) -> Unit = {},
) {
  // A counter rather than a boolean, so a nested internal build cannot leave this stuck on.
  private val depth = AtomicInteger(0)

  /** Whether any internal build is running. Read cross-thread; [AtomicInteger] carries the barrier. */
  val isHeld: Boolean
    get() = depth.get() > 0

  /**
   * The innermost held build's output-line listener, or null when nobody is watching. Volatile:
   * written by the holder, read on the tooling API's thread.
   */
  @Volatile var progressListener: ((String) -> Unit)? = null
    private set

  /**
   * Runs [block] with the bracket held, releasing it however [block] leaves - a value, an
   * exception, or a cancellation, and however the acquire itself leaves. The increment is the last
   * thing before the try, so no callback can throw while the depth is raised.
   *
   * [hold] is the only acquire, so the depth can never go negative and needs no clamp.
   */
  suspend fun <T> hold(
      progressListener: ((String) -> Unit)? = null,
      block: suspend () -> T,
  ): T {
    val outermost = depth.getAndIncrement() == 0
    // Saved and restored rather than nulled: the depth counts nested holds, so a nested build
    // that cleared the listener on its way out would leave the still-running outer build's
    // remaining lines going nowhere.
    val outerListener = this.progressListener
    this.progressListener = progressListener
    try {
      // Inside the try, because a throw from onFirstAcquire would otherwise leave the depth
      // incremented with no matching release - the permanent, silent leak described above.
      // Failing the acquire releases, which un-suppresses rather than staying suppressed.
      if (outermost) {
        onFirstAcquire()
        notifyHeldChanged(true)
      }
      return block()
    } finally {
      this.progressListener = outerListener
      // The release edge fires from the same finally that drops the depth, so every exit
      // path - value, throw, cancellation - clears the observer's view of the build.
      if (depth.decrementAndGet() == 0) {
        notifyHeldChanged(false)
      }
    }
  }

  /** [value], or null while an internal build is running. */
  fun <T> suppressWhileHeld(value: T?): T? = if (isHeld) null else value

  /**
   * The observer is a UI hint, so it may not decide whether the block succeeded: a throw from it
   * would mask the block's own outcome and, on the release edge, strand the observer as held.
   */
  private fun notifyHeldChanged(held: Boolean) {
    try {
      onHeldChanged(held)
    } catch (err: Throwable) {
      log.error("Internal build listener failed for held={}", held, err)
    }
  }

  companion object {
    private val log = LoggerFactory.getLogger(InternalBuildBracket::class.java)
  }
}
