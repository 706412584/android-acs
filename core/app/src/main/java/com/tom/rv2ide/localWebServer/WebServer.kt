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

import android.database.sqlite.SQLiteDatabase
import android.net.TrafficStats
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.annotations.SerializedName
import com.tom.rv2ide.BuildConfig
import com.tom.rv2ide.documentation.DocumentationContent
import com.tom.rv2ide.documentation.DocumentationContentSource
import com.tom.rv2ide.documentation.DocumentationLookup
import com.tom.rv2ide.documentation.DocumentationRequestInterceptor
import com.tom.rv2ide.documentation.TemplateRenderException
import com.tom.rv2ide.documentation.utils.ContentTypeHeaders
import com.tom.rv2ide.documentation.utils.DatabaseVersionResolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import org.slf4j.LoggerFactory

/** The `bookshelf` template's JSON context (explicit names; the template reads them literally). */
internal data class Bookshelf(
    @SerializedName("result") val result: List<BookshelfCategory>,
)

internal data class BookshelfCategory(
    @SerializedName("category") val category: String,
    @SerializedName("description") val description: String?,
    @SerializedName("books") val books: List<BookshelfBook>,
)

private class CategoryGroup(
    val description: String?,
    val books: MutableList<BookshelfBook> = mutableListOf(),
)

internal data class BookshelfBook(
    @SerializedName("title") val title: String,
    @SerializedName("description") val description: String?,
    @SerializedName("link") val link: String,
    /** 1 or 0, not a boolean: the shape the template already expects. */
    @SerializedName("pdf") val pdf: Int,
)

data class ServerConfig(
    val port: Int = 6174,
    val databasePath: String,
    val fileDirPath: String,
    val bindName: String = "localhost",
    val debugDatabasePath: String = "/sdcard/Download/documentation.db",
    val debugEnablePath: String = "/sdcard/Download/AndroidCodeStudio.docdb.debug",
    val experimentsEnablePath: String = "/sdcard/Download/AndroidCodeStudio.exp",
    val clearCacheEnablePath: String = "/sdcard/Download/AndroidCodeStudio.docdb.cs0",
    // How often the sdcard debug database may be stat'ed. It lives on FUSE-backed emulated
    // storage, and it is a developer-only override, so once a second is plenty.
    val debugDatabaseCheckIntervalMs: Long = 1000,
)

/**
 * Local HTTP fallback for documentation pages on `http://localhost:6174/...`.
 *
 * <p>Ported from CodeOnTheGo `localWebServer/WebServer.kt` (GPL-3.0), Phase 2 scope:
 * - The in-process [DocumentationRequestInterceptor] normally answers WebView requests; this
 *   server is the fallback (the `AndroidCodeStudio.nointercept` sentinel forces it, and a
 *   client that reaches the port directly is served too).
 * - Only GET is supported. `/pr/db` and `/pr/ex` are developer endpoints; `/pr/bs` (bookshelf
 *   template rendering) answers 501 until Pebble is bundled; CoGo's hard-coded `/pr/pr` recent
 *   project endpoint is intentionally not ported.
 * - Error responses echo only [TemplateRenderException]'s message: any app on the device can
 *   reach this port, so SQL text and database paths stay out of the body.
 * - Accept failures back off exponentially (50 ms doubling to 2 s) and never stop the listener.
 */
class WebServer(
    private val config: ServerConfig,
    // Seam for the accept-retry tests, which drive thousands of simulated failures and must not
    // actually sleep for them. Production always gets Thread.sleep.
    internal val sleepMs: (Long) -> Unit = { Thread.sleep(it) },
) {
  // Guards serverSocket's creation/bind (in start(), on a background thread) against a
  // concurrent close (in stop(), typically from the main thread).
  private val lifecycleLock = Any()

  // The one pipeline that reads documentation.db. A WebView answers the same paths through its
  // own instance in DocumentationRequestInterceptor.
  private val contentSource =
      DocumentationContentSource(
          File(config.databasePath),
          if (BuildConfig.DEBUG) File(config.debugDatabasePath) else null,
          config.debugDatabaseCheckIntervalMs,
      )

  // @Volatile: written under lifecycleLock by stop(), but read by the accept loop without it.
  // Never cleared, deliberately: a stop that arrives before the socket is bound has to keep
  // start() from binding an orphaned listener. Restarting means a new WebServer.
  @Volatile private var stopRequested = false
  private lateinit var serverSocket: ServerSocket
  private val log = LoggerFactory.getLogger(WebServer::class.java)

  // Frozen at startup; restart the server to pick up a change. Release builds ignore the sdcard
  // developer flags (debug builds only).
  private val debugEnabled: Boolean = BuildConfig.DEBUG && File(config.debugEnablePath).exists()
  private val experimentsEnabled: Boolean =
      BuildConfig.DEBUG && File(config.experimentsEnablePath).exists()
  private val clearCacheEnabled: Boolean =
      BuildConfig.DEBUG && File(config.clearCacheEnablePath).exists()

  // Long enough to stop a descriptor-exhaustion spin starving the connections whose closing would
  // fix it; short enough to be invisible to a user, and never paid on a successful accept.
  private val initialAcceptBackoffMs = 50L

  // Doubling from 50 ms, the interval reaches this in eight failures. A listener that cannot
  // accept now keeps trying: the descriptor pressure that causes this comes from the rest of the
  // process (Gradle, Termux, the editor) and clears on its own timescale.
  private val maxAcceptBackoffMs = 2_000L

  // Retries between heartbeat lines once the interval stops growing: 15 x 2 s is one line every
  // 30 seconds while a failure persists.
  private val acceptHeartbeatRetries = 15L

  private val httpInternalServerError = 500
  private val httpNotFound = 404
  private val httpNotImplemented = 501

  // Required to fix StrictMode.VmPolicy.Builder.detectUntaggedSockets().
  private val socketStatsTag = 0xC0DE

  // Serializes the bookshelf payload only; template contexts read from the database are
  // deserialized by DocumentationContentSource's own gson.
  private val gson: Gson = GsonBuilder().serializeNulls().create()

  /** Where a book whose category row has no label is filed. */
  private val uncategorizedLabel = "General"

  /** Reopens the database immediately after a content package replaces it on disk. */
  fun reloadDatabase() {
    contentSource.reload()
  }

  /** Logs the most recent documentation database change information. */
  fun logDatabaseLastChanged() {
    try {
      log.debug(
          "Database last change: {}.",
          contentSource.withDatabase { DatabaseVersionResolver.resolveDatabaseVersion(it) },
      )
    } catch (e: Exception) {
      log.error("Could not retrieve database last change info: {}", e.message)
    }
  }

  /**
   * Requests server shutdown and closes the listening socket when it is available.
   *
   * Records the shutdown request even if the server has not started, preventing a later startup
   * from binding the socket.
   */
  fun stop() {
    synchronized(lifecycleLock) {
      stopRequested = true
      if (!::serverSocket.isInitialized) return
      try {
        serverSocket.close()
      } catch (e: Exception) {
        log.error("Cannot close server socket: {}", e.message)
      }
    }
  }

  /**
   * Accepts connections on [socket] until it closes.
   *
   * Extracted from [start] so the retry path can be driven by a socket whose accept() fails: the
   * rest of start() needs a live Android runtime -- TrafficStats, SQLite -- and this loop needs
   * neither.
   */
  internal fun acceptLoop(socket: ServerSocket) {
    // 0 means accept() has been succeeding; any other value is the interval the next retry waits.
    var backoffMs = 0L
    // Retries spent at the ceiling, so a failure that never clears keeps saying so.
    var retriesAtCeiling = 0L
    // Checked in the loop head, not only in the catch: stop() logs and swallows a throwing
    // serverSocket.close(), which leaves closed == false, so accept() kept succeeding and the
    // loop served on past a requested shutdown.
    while (!shouldStopAccepting(socket)) {
      val client =
          try {
            if (debugEnabled) log.debug("About to call accept() on the server socket, {}.", socket)
            socket.accept().also {
              // Halved, not zeroed: an intermittent failure keeps most of its interval, and a
              // genuinely recovered one is back to zero within a few accepts.
              backoffMs = if (backoffMs <= initialAcceptBackoffMs) 0L else backoffMs / 2
              retriesAtCeiling = 0L
              if (debugEnabled) log.debug("Returned from accept(), clientSocket is {}.", it)
            }
          } catch (e: IOException) {
            if (debugEnabled) log.debug("Caught IOException from accept().", e)

            if (shouldStopAccepting(socket)) {
              if (debugEnabled) log.debug("WebServer socket closed, shutting down.")
              break
            }

            val previous = backoffMs
            backoffMs =
                if (previous == 0L) {
                  initialAcceptBackoffMs
                } else {
                  minOf(previous * 2, maxAcceptBackoffMs)
                }
            if (previous == 0L) {
              log.error("Accept() failed, retrying in {} ms: {}", backoffMs, e.message, e)
              retriesAtCeiling = 0L
            } else if (backoffMs != previous) {
              log.error("Accept() still failing, backing off to {} ms: {}", backoffMs, e.toString())
            } else {
              retriesAtCeiling++
              if (retriesAtCeiling % acceptHeartbeatRetries == 0L) {
                log.error(
                    "Accept() still failing after {} retries at {} ms: {}",
                    retriesAtCeiling,
                    backoffMs,
                    e.toString(),
                )
              }
            }

            if (!pauseAfterFailedAccept(backoffMs)) {
              log.info("Accept loop interrupted while backing off; shutting down.")
              break
            }
            continue
          }

      // A client cannot be allowed to end the loop: anything escaping here would close the
      // listener and the database for everyone. Throwable, not Exception: one large row can raise
      // OutOfMemoryError, neither is an Exception, both fatal to the listener.
      try {
        serveThenClose(client)
      } catch (e: Throwable) {
        log.error(
            "Serving a client threw past its own handler; the listener stays up: {}",
            e.message,
            e,
        )
      }
    }
  }

  /** Serves one connection and closes it, whatever happened. */
  private fun serveThenClose(client: Socket) {
    try {
      handleClient(client)
    } catch (e: Exception) {
      reportClientFailure(client, e)
    } finally {
      // close() is declared to throw, and a client that reset mid-response makes it do so.
      try {
        client.close()
      } catch (e: IOException) {
        if (debugEnabled) {
          log.debug("Cannot close the client socket; it is being discarded anyway.", e)
        }
      }
      if (debugEnabled) log.debug("clientSocket was {}.", client)
    }
  }

  /** A client that went wrong: a disconnect is unremarkable, anything else earns a 500 if it can. */
  private fun reportClientFailure(
      client: Socket,
      e: Exception,
  ) {
    if (debugEnabled) log.debug("Caught exception while handling a client.", e)

    if (e is java.net.SocketException && e.message?.contains("Closed", ignoreCase = true) == true) {
      if (debugEnabled) log.debug("Client disconnected: {}", e.message)
      return
    }
    log.error("Error handling client: {}", e.message, e)
    try {
      val output = client.outputStream
      sendError(PrintWriter(output, true), output, httpInternalServerError, "Internal Server Error 1")
    } catch (e2: Exception) {
      log.error("Error sending error response: {}", e2.message, e2)
    }
  }

  /**
   * Starts the server, accepts client connections, and serves requests until shutdown.
   *
   * Opens the documentation source and binds the configured address. If startup fails, the error
   * is logged and allocated resources are released.
   */
  fun start() {
    runCatching { TrafficStats.setThreadStatsTag(socketStatsTag) }
    try {
      log.info(
          "Starting WebServer on {}, port {}, debugEnabled={}, debugEnablePath='{}', " +
              "debugDatabasePath='{}', experimentsEnabled={}, experimentsEnablePath='{}'.",
          config.bindName,
          config.port,
          debugEnabled,
          config.debugEnablePath,
          config.debugDatabasePath,
          experimentsEnabled,
          config.experimentsEnablePath,
      )

      try {
        contentSource.open()
      } catch (e: Exception) {
        log.error("Cannot open database: {}", e.message)
        return
      }

      if (debugEnabled) logDatabaseLastChanged()

      synchronized(lifecycleLock) {
        if (stopRequested) {
          log.info("WebServer start() aborted: stop() was called before the socket could be bound.")
          return
        }
        serverSocket = ServerSocket().apply { reuseAddress = true }
        serverSocket.bind(InetSocketAddress(config.bindName, config.port))
      }
      log.info("WebServer started successfully on '{}', port {}.", config.bindName, config.port)

      acceptLoop(serverSocket)
    } catch (e: Exception) {
      log.error("WebServer stopped on an unhandled exception: {}", e.message, e)
    } finally {
      if (::serverSocket.isInitialized) {
        try {
          serverSocket.close()
        } catch (e: IOException) {
          log.error("Cannot close the server socket: {}", e.message, e)
        }
      }

      // The source is opened before the stopRequested check that can abort start() early (and
      // before the accept loop on every other exit path), so it has to be closed here too.
      contentSource.close()
      runCatching { TrafficStats.clearThreadStatsTag() }
      log.info("WebServer stopped.")
    }
  }

  /**
   * Whether an accept failure means the server is shutting down rather than having hit something
   * transient. `ServerSocket.accept()` is declared to throw `IOException`, of which
   * `SocketException` is one subtype, so only the listening socket closing ends the loop.
   */
  internal fun shouldStopAccepting(socket: ServerSocket): Boolean =
      stopRequested || socket.isClosed

  /**
   * Waits [delayMs] before the next accept() attempt, so a persistent failure cannot spin this
   * loop at full tilt while it clears. Only the failure path ever waits.
   *
   * Returns false if the wait was interrupted, which the caller must treat as shutdown.
   */
  private fun pauseAfterFailedAccept(delayMs: Long): Boolean =
      try {
        sleepMs(delayMs)
        true
      } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        false
      }

  /**
   * Reads an HTTP header line from the input stream.
   *
   * @return The line decoded as ISO-8859-1 without its line terminator, or `null` if the stream
   *   ends before any data is read.
   */
  private fun readLineFromStream(input: InputStream): String? {
    val baos = ByteArrayOutputStream()
    while (true) {
      val b = input.read()
      if (b == -1) {
        return if (baos.size() == 0) null else baos.toString(Charsets.ISO_8859_1).trimEnd('\r')
      }
      if (b == '\n'.code) break
      baos.write(b)
    }
    val bytes = baos.toByteArray()
    val len =
        if (bytes.isNotEmpty() && bytes[bytes.size - 1] == '\r'.code.toByte()) bytes.size - 1
        else bytes.size
    return String(bytes, 0, len, Charsets.ISO_8859_1)
  }

  /**
   * Parses an HTTP request and routes supported GET requests to the appropriate handler.
   *
   * Malformed request lines receive a 400 response, while unsupported methods receive a 501.
   */
  private fun handleClient(clientSocket: Socket) {
    if (debugEnabled) log.debug("In handleClient(), socket is {}.", clientSocket)

    val input = clientSocket.getInputStream()
    val output = clientSocket.getOutputStream()
    val writer = PrintWriter(output, true)

    // Read the request method line, it is always the first line of the request.
    var requestLine = readLineFromStream(input)
    if (requestLine == null) {
      if (debugEnabled) log.debug("requestLine is null. Returning from handleClient() early.")
      return
    }
    if (debugEnabled) log.debug("Request is {}", requestLine)

    // Request line should look like "GET /a/b/c.html HTTP/1.1"
    val parts = requestLine.split(" ")
    if (parts.size != 3) {
      return sendError(writer, output, 400, "Bad Request")
    }

    val method = parts[0]
    var path = parts[1].split("?")[0] // Discard any HTTP query parameters.
    path = path.substring(1)

    // Read all headers until the blank line.
    val headers = mutableMapOf<String, String>()
    while (true) {
      requestLine = readLineFromStream(input) ?: break
      if (requestLine.isEmpty()) break
      if (debugEnabled) log.debug("Header: {}", requestLine)
      val colon = requestLine.indexOf(':')
      if (colon > 0) {
        headers[requestLine.substring(0, colon).trim().lowercase()] =
            requestLine.substring(colon + 1).trim()
      }
    }

    // Only GET is supported, return an error page for anything else.
    if (method != "GET") {
      return sendError(writer, output, httpNotImplemented, "Not Implemented")
    }

    // The content source applies a pending sdcard debug-database swap inside lookup()/withDatabase(),
    // so a request reaching neither -- an unknown /pr/ target -- does not poll for one.
    serveRequest(writer, output, path)
  }

  /**
   * Serves a parsed request using the appropriate diagnostic endpoint or documentation content.
   *
   * @param path The normalized request path.
   */
  private fun serveRequest(
      writer: PrintWriter,
      output: java.io.OutputStream,
      path: String,
  ) {
    if (path.startsWith("pr/", false)) {
      if (debugEnabled) log.debug("Found a pr/ path, '{}'.", path)

      return when (path) {
        "pr/bs" -> handleBsEndpoint(writer, output)
        "pr/db" -> handleDbEndpoint(writer, output)
        "pr/ex" -> handleExEndpoint(writer, output)
        else -> sendError(writer, output, httpNotFound, "Not Found", "Path requested: '$path'.")
      }
    }

    // Raw target first, percent-decoded on a miss -- the shared fallback in the content source,
    // so this transport and the in-process interceptor cannot disagree about which pages exist.
    val (queriedPath, lookup) = contentSource.lookupRequestPath(path)
    when (lookup) {
      is DocumentationLookup.Found -> {
        log.info(
            "WebServer served '{}' ({} bytes, {})",
            queriedPath,
            lookup.content.bytes.size,
            lookup.content.mimeType,
        )
        sendContent(writer, output, lookup.content)
      }

      is DocumentationLookup.NotFound -> {
        sendError(writer, output, httpNotFound, "Not Found")
      }

      is DocumentationLookup.Ambiguous -> {
        sendError(
            writer,
            output,
            httpInternalServerError,
            "Corrupt database - ${lookup.rowCount} records found when unique record expected, Path queried: '$queriedPath'.",
        )
      }

      is DocumentationLookup.Failed -> {
        log.error("Cannot serve the documentation request", lookup.cause)
        // Only a template failure names a template, and only its message is safe to send: a
        // SQLiteException carries SQL text and withDatabase's check() carries the database's
        // filesystem path, and any app on the device can GET this port.
        val detail = (lookup.cause as? TemplateRenderException)?.message ?: "Internal Server Error"
        sendError(writer, output, httpInternalServerError, "Internal Server Error", detail)
      }
    }
  }

  /** Sends the supplied content as an HTTP 200 response. */
  private fun sendContent(
      writer: PrintWriter,
      output: java.io.OutputStream,
      content: DocumentationContent,
  ) {
    val bytes = content.bytes

    // Built before the status line goes out: the writer autoflushes, so everything after the
    // first println is already on the wire, and a throw past that point would make sendError
    // append a second status line to a response that already claimed 200.
    val contentTypeHeader = ContentTypeHeaders.headerValue(content.mimeType)

    try {
      writer.println("HTTP/1.1 200 OK")
      writer.println("Content-Type: $contentTypeHeader")
      writer.println("Content-Length: ${bytes.size}")
      writer.println("Connection: close")
      writer.println()
      writer.flush()
      output.write(bytes)
      output.flush()
    } catch (e: Exception) {
      log.error("Error processing request: {}", e.message, e)
      sendError(
          writer,
          output,
          httpInternalServerError,
          "Internal Server Error",
          e.message ?: "",
          outputStarted = true,
      )
    }
  }

  /**
   * Serve an HTML page showing the 20 most recent rows of the `LastChange` table.
   *
   * Queries the table schema to determine column names, selects the latest 20 rows ordered by
   * `changeTime`, escapes cell values for HTML, and writes a normal 200 HTML response.
   */
  private fun handleDbEndpoint(
      writer: PrintWriter,
      output: java.io.OutputStream,
  ) {
    if (debugEnabled) log.debug("Entering handleDbEndpoint().")

    val html: String

    try {
      html = contentSource.withDatabase { database -> lastChangeTableHtml(database) }
      if (debugEnabled) log.debug("html is '{}'.", html)
    } catch (e: Exception) {
      log.error("Error creating output for /pr/db endpoint: {}", e.message)
      sendError(
          writer,
          output,
          httpInternalServerError,
          "Internal Server Error 4.1",
          "Error creating output.",
      )
      return
    }

    try {
      writeNormalToClient(writer, output, html)
      if (debugEnabled) log.debug("Leaving handleDbEndpoint().")
    } catch (e: Exception) {
      log.error("Error handling /pr/db endpoint: {}", e.message)
      sendError(
          writer,
          output,
          httpInternalServerError,
          "Internal Server Error 4",
          "Error generating database table.",
          true,
      )
    }
  }

  /** Builds an HTML table containing the 20 most recent rows from the `LastChange` table. */
  private fun lastChangeTableHtml(database: SQLiteDatabase): String {
    var html = getTableHtml("LastChange Table", "LastChange Table (20 Most Recent Rows)")

    val schemaCursor = database.rawQuery("PRAGMA table_info(LastChange)", arrayOf())
    var columnCount: Int
    var selectColumns: String

    try {
      columnCount = schemaCursor.count
      val columnNames = mutableListOf<String>()

      while (schemaCursor.moveToNext()) {
        // Values come from schema introspection, therefore not subject to a SQL injection attack.
        columnNames.add(schemaCursor.getString(1)) // Column name is at index 1
      }

      if (debugEnabled) {
        log.debug("LastChange table has {} columns: {}", columnCount, columnNames)
      }

      selectColumns = columnNames.joinToString(", ")

      html += """<tr>"""
      for (columnName in columnNames) {
        html += """<th>${escapeHtml(columnName)}</th>"""
      }
      html += """</tr>"""
    } finally {
      schemaCursor.close()
    }

    val dataQuery = "SELECT $selectColumns FROM LastChange ORDER BY changeTime DESC LIMIT 20"
    val dataCursor = database.rawQuery(dataQuery, arrayOf())

    try {
      if (debugEnabled) log.debug("Retrieved {} rows from LastChange table", dataCursor.count)

      while (dataCursor.moveToNext()) {
        html += """<tr>"""
        for (i in 0 until columnCount) {
          html += """<td>${escapeHtml(dataCursor.getString(i) ?: "")}</td>"""
        }
        html += """</tr>"""
      }

      html += """</table></body></html>"""
    } finally {
      dataCursor.close()
    }

    return html
  }

  /**
   * The `/pr/bs` bookshelf endpoint renders the `bookshelf` template through Pebble against the
   * `Bookshelf` / `BookCategories` / `Content` tables (ported from CodeOnTheGo `WebServer.kt`).
   *
   * Error responses echo only [TemplateRenderException]'s message (it names a template); any
   * other failure keeps the generic text because a `SQLiteException` carries SQL and a closed
   * database error carries its path.
   */
  private fun handleBsEndpoint(
      writer: PrintWriter,
      output: java.io.OutputStream,
  ) {
    if (clearCacheEnabled) {
      // The in-app WebViews are served by the shared interceptor's own source, not this server's,
      // so the developer sentinel must clear both caches.
      contentSource.clearTemplateCache()
      DocumentationRequestInterceptor.clearSharedTemplateCache()
    }
    try {
      val result =
          contentSource.renderNamedTemplate("bookshelf", "/bookshelf") { database ->
            bookshelfJson(database)
          }
      writeNormalToClient(writer, output, String(result, Charsets.UTF_8))
    } catch (e: Exception) {
      log.error("Error handling /pr/bs endpoint: {}", e.message)
      val detail = (e as? TemplateRenderException)?.message ?: "Error generating bookshelf HTML."
      sendError(writer, output, httpInternalServerError, "Internal Server Error 6", detail)
    }
  }

  /** The exact bytes the `bookshelf` template is rendered against. */
  internal fun bookshelfJson(database: SQLiteDatabase): ByteArray {
    val bookshelf = readBookshelf(database)
    return gson.toJson(bookshelf).toByteArray(Charsets.UTF_8)
  }

  /**
   * The bookshelf, grouped into categories, for the `bookshelf` template's JSON context.
   * Assembled with a relational query + gson rather than SQLite's JSON1 functions (absent on some
   * devices).
   */
  internal fun readBookshelf(database: SQLiteDatabase): Bookshelf {
    val query =
        """
        SELECT BC.category,
            BC.description,
            B.title,
            B.description,
            C.path,
            C.id
        FROM Content AS C,
            Bookshelf AS B,
            BookCategories AS BC
        WHERE C.id = B.contentID
        AND   B.bookCategoryID = BC.id
        ORDER BY BC.category,
            COALESCE(B.title, C.path) COLLATE NOCASE
        """.trimIndent()

    val categories = LinkedHashMap<String?, CategoryGroup>()
    database.rawQuery(query, arrayOf()).use { cursor ->
      while (cursor.moveToNext()) {
        val path = cursor.getString(4)
        if (path == null) {
          if (debugEnabled) {
            log.warn("Bookshelf row for content id {} has no path; skipping it.", cursor.getString(5))
          }
          continue
        }
        val category = cursor.getString(0)
        categories
            .getOrPut(category) { CategoryGroup(cursor.getString(1)) }
            .books
            .add(
                BookshelfBook(
                    title = cursor.getString(2) ?: path,
                    description = cursor.getString(3),
                    link = path,
                    pdf = if (path.endsWith(".pdf", ignoreCase = true)) 1 else 0,
                ))
      }
    }

    return Bookshelf(
        categories.map { (category, group) ->
          BookshelfCategory(
              category = category ?: uncategorizedLabel,
              description = group.description,
              books = group.books.toList(),
          )
        })
  }

  /**
   * Writes a small CSS response that shows or hides elements with the
   * `.android_code_studio_experiment` class depending on the experiments flag.
   */
  private fun handleExEndpoint(
      writer: PrintWriter,
      output: java.io.OutputStream,
  ) {
    val flag = if (experimentsEnabled) "{}" else "{display: none;}"
    if (debugEnabled) log.debug("Experiment flag='{}'.", flag)
    sendCSS(writer, output, ".android_code_studio_experiment $flag")
  }

  /** Get HTML for table response page. */
  private fun getTableHtml(
      title: String,
      tableName: String,
  ): String =
      """<!DOCTYPE html>
<html>
<head>
<title>${escapeHtml(title)}</title>
<style>
table { border-collapse: collapse; width: 100%; }
th, td { border: 1px solid #ddd; padding: 8px; text-align: left; }
th { background-color: #f2f2f2; }
</style>
</head>
<body>
<h1>${escapeHtml(tableName)}</h1>
<table width='100%'>"""

  /** Tail of writing table data back to client. */
  private fun writeNormalToClient(
      writer: PrintWriter,
      output: java.io.OutputStream,
      html: String,
  ) {
    if (debugEnabled) log.debug("Entering writeNormalToClient(), html='{}'.", html.take(200))

    val htmlBytes = html.toByteArray(Charsets.UTF_8)

    // println() is intentional: the triple-quoted string ends with a single '\n' (after
    // "Connection: close"), and println() appends the second '\n' to form the required blank-line
    // HTTP header terminator ("\n\n").
    writer.println(
        """HTTP/1.1 200 OK
Content-Type: text/html; charset=utf-8
Content-Length: ${htmlBytes.size}
Connection: close
""",
    )

    output.write(htmlBytes)
    output.flush()
  }

  /** Escapes HTML special characters to prevent XSS attacks. */
  private fun escapeHtml(text: String): String =
      text
          .replace("&", "&amp;") // Must be first to avoid double-escaping
          .replace("<", "&lt;")
          .replace(">", "&gt;")
          .replace("\"", "&quot;")
          .replace("'", "&#x27;")

  private fun sendError(
      writer: PrintWriter,
      output: java.io.OutputStream,
      code: Int,
      message: String,
      details: String = "",
      outputStarted: Boolean = false,
  ) {
    if (debugEnabled) {
      log.debug(
          "Entering sendError(), code={}, message='{}', details='{}', outputStarted={}.",
          code,
          message,
          details,
          outputStarted,
      )
    }

    val messageString = "$code $message" + if (details.isEmpty()) "" else "\n$details"
    val bodyBytes = messageString.toByteArray(Charsets.UTF_8)

    if (!outputStarted) {
      writer.println(
          """HTTP/1.1 $code $message
Content-Type: text/plain; charset=utf-8
Content-Length: ${bodyBytes.size}
Connection: close
""",
      )
      output.write(bodyBytes)
      output.flush()
    }
    if (debugEnabled) log.debug("Leaving sendError().")
  }

  private fun sendCSS(
      writer: PrintWriter,
      output: java.io.OutputStream,
      message: String,
  ) {
    if (debugEnabled) log.debug("Entering sendCSS(), message='{}'.", message)

    val bodyBytes = message.toByteArray(Charsets.UTF_8)

    writer.println(
        """HTTP/1.1 200 OK
Content-Type: text/css; charset=utf-8
Content-Length: ${bodyBytes.size}
Cache-Control: no-store
Connection: close
""",
    )

    output.write(bodyBytes)
    output.flush()

    if (debugEnabled) log.debug("Leaving sendCSS().")
  }
}
