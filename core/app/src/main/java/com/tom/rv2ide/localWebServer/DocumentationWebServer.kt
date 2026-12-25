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

package com.tom.rv2ide.localWebServer

import android.content.Context
import com.tom.rv2ide.documentation.DocDbDebugFlags
import com.tom.rv2ide.utils.Environment
import java.io.File
import org.slf4j.LoggerFactory

/**
 * App-level holder for the documentation fallback [WebServer] (04 Phase 2).
 *
 * <p>Fixes CoGo's "no fallback after MainActivity is destroyed" problem: the server lives for the
 * process, started lazily the first time a documentation WebView opens (or explicitly), and is
 * not tied to any Activity's lifecycle. Binding on `localhost:6174` happens on a background
 * thread; if the port is taken, the failure is only logged and the in-process interceptor path
 * keeps working.
 */
object DocumentationWebServer {

  private val log = LoggerFactory.getLogger(DocumentationWebServer::class.java)

  @Volatile private var started = false

  @Volatile private var server: WebServer? = null

  /** Starts the server once, on a background thread. No-op until the database is installed. */
  @JvmStatic
  fun ensureStarted(context: Context) {
    if (started) return
    val db = Environment.DOC_DB
    if (db == null || !db.isFile) return
    synchronized(this) {
      if (started) return
      started = true
      val download = DocDbDebugFlags.downloadDir() ?: File("/sdcard/Download")
      val config =
          ServerConfig(
              databasePath = db.absolutePath,
              fileDirPath = context.applicationContext.filesDir.absolutePath,
              debugDatabasePath = File(download, DocDbDebugFlags.DEBUG_DATABASE).absolutePath,
              debugEnablePath = File(download, DocDbDebugFlags.DEBUG_FLAG).absolutePath,
              experimentsEnablePath = File(download, DocDbDebugFlags.EXPERIMENTS_FLAG).absolutePath,
              clearCacheEnablePath = File(download, DocDbDebugFlags.CLEAR_CACHE_FLAG).absolutePath,
          )
      val created = WebServer(config)
      server = created
      Thread(
              {
                runCatching { created.start() }
                    .onFailure { log.error("Documentation WebServer failed", it) }
              },
              "docdb-webserver")
          .start()
    }
  }

  /** Whether the server has been started (the port may still be bound asynchronously). */
  @JvmStatic
  fun isStarted(): Boolean = started

  /** Reopens the documentation database after a content package was installed. */
  @JvmStatic
  fun reload() {
    server?.reloadDatabase()
  }

  /** Stops the server and allows a later [ensureStarted] to create a new one. */
  @JvmStatic
  fun stop() {
    synchronized(this) {
      server?.stop()
      server = null
      started = false
    }
  }
}
