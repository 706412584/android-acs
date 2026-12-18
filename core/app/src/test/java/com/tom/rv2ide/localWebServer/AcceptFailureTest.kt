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

import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ported from CodeOnTheGo `localWebServer/AcceptFailureTest.kt` (GPL-3.0).
 *
 * ADFA-5242: one failed accept() must not take documentation down for the rest of the session.
 * `ServerSocket.accept()` is declared to throw `IOException`; `SocketException` is one subtype.
 * The loop must retry every IOException until the socket closes, with exponential backoff.
 */
class AcceptFailureTest {

  @After
  fun clearInterrupt() {
    Thread.interrupted()
  }

  // Every delay the loop asked for, in order. Recording instead of sleeping keeps a test that
  // drives hundreds of failures instant, and makes the backoff itself assertable.
  private val delays = mutableListOf<Long>()

  private fun server(onSleep: (Long) -> Unit = {}) =
      WebServer(
          sleepMs = {
            delays += it
            onSleep(it)
          },
          config =
              ServerConfig(
                  port = 0,
                  databasePath = "/nonexistent/test.db",
                  fileDirPath = "/tmp",
                  debugDatabasePath = "/nonexistent/debug.db",
                  debugEnablePath = "/nonexistent/debug-flag",
                  experimentsEnablePath = "/nonexistent/exp-flag",
                  clearCacheEnablePath = "/nonexistent/cs0-flag",
              ),
      )

  @Test
  fun aClosedSocketIsWhatStopsAccepting() {
    val server = server()
    ServerSocket().use { open ->
      assertFalse(server.shouldStopAccepting(open))
      open.close()
      assertTrue(server.shouldStopAccepting(open))
    }
  }

  @Test
  fun aRequestedStopIsHonouredBeforeTheSocketCloses() {
    val server = server()
    server.stop()

    ServerSocket().use { open -> assertTrue(server.shouldStopAccepting(open)) }
  }

  @Test
  fun aClosedSocketEndsTheAcceptLoopAtOnce() {
    val socket = ScriptedServerSocket(failures = 0)
    socket.use { server().acceptLoop(it) }

    assertEquals(1, socket.acceptCalls)
  }

  @Test
  fun aRetryableFailureDoesNotEndTheAcceptLoop() {
    val socket = ScriptedServerSocket(failures = 2)
    socket.use { server().acceptLoop(it) }

    // Three: two failures retried, then the close that ends it. One would mean the first failure
    // escaped the loop -- the ADFA-5242 bug.
    assertEquals(3, socket.acceptCalls)
  }

  @Test
  fun aClosedSoundingMessageFromALiveSocketIsRetried() {
    val socket = ScriptedServerSocket(failures = 30, error = { SocketException("Socket closed") })
    socket.use { server().acceptLoop(it) }

    assertEquals(31, socket.acceptCalls)
  }

  @Test
  fun aTransientFailureIsRetriedWhateverItsType() {
    val socket =
        ScriptedServerSocket(failures = 5, error = { SocketTimeoutException("Accept timed out") })
    socket.use { server().acceptLoop(it) }

    assertEquals(6, socket.acceptCalls)
  }

  @Test
  fun aPersistentFailureIsRetriedPastAnyCapUntilTheSocketCloses() {
    val socket = ScriptedServerSocket(failures = 500)
    socket.use { server().acceptLoop(it) }

    assertEquals(501, socket.acceptCalls)
  }

  @Test
  fun theRetryIntervalDoublesFrom50MsAndStopsAt2Seconds() {
    val socket = ScriptedServerSocket(failures = 20)
    socket.use { server().acceptLoop(it) }

    assertEquals(listOf(50L, 100L, 200L, 400L, 800L, 1600L, 2000L), delays.take(7))
    assertEquals(2000L, delays.distinct().max())
  }

  @Test
  fun aSuccessDecaysTheRetryIntervalInsteadOfClearingIt() {
    val socket = ScriptedServerSocket(failures = 12, succeedAt = setOf(5))
    socket.use { server().acceptLoop(it) }

    // Four failures walk 50..400; the success halves 400 to 200, so the next failure doubles to 400.
    assertEquals(listOf(50L, 100L, 200L, 400L), delays.take(4))
    assertEquals(400L, delays[4])
  }

  @Test
  fun enoughCleanAcceptsReturnTheIntervalToItsStartingPoint() {
    val socket = ScriptedServerSocket(failures = 20, succeedAt = setOf(2, 3, 4, 5))
    socket.use { server().acceptLoop(it) }

    // One failure (50), then four successes decay 50 -> 0, so the next failure starts at 50 again.
    assertEquals(listOf(50L), delays.take(1))
    assertEquals(50L, delays[1])
  }

  @Test
  fun anInterruptEndsTheAcceptLoopInsteadOfSpinning() {
    val socket = ScriptedServerSocket(failures = 500)
    socket.use {
      server(onSleep = { throw InterruptedException("shutting down") }).acceptLoop(it)
    }

    assertEquals(1, socket.acceptCalls)
    assertTrue(Thread.interrupted())
  }

  @Test
  fun aClientWhoseCloseFailsDoesNotEndTheAcceptLoop() {
    val socket =
        ScriptedServerSocket(
            failures = 1,
            succeedAt = setOf(1),
            client = {
              object : Socket() {
                override fun close() {
                  throw IOException("Broken pipe")
                }
              }
            },
        )
    socket.use { server().acceptLoop(it) }

    // Two: the client whose close() threw, then the close that ends the loop. One would mean the
    // throw escaped.
    assertEquals(2, socket.acceptCalls)
  }

  /**
   * Fails accept() [failures] times, then closes itself and reports it.
   *
   * Closing before throwing is what makes [WebServer.shouldStopAccepting]'s `isClosed` arm fire
   * here. A real libcore [ServerSocket.close] is the other way round -- `impl.close()` runs
   * before the closed flag is set -- which is why the production path leans on `stopRequested`,
   * set by [WebServer.stop] before it closes.
   */
  private class ScriptedServerSocket(
      private val failures: Int,
      private val succeedAt: Set<Int> = emptySet(),
      private val error: () -> IOException = { IOException("Too many open files") },
      private val client: () -> Socket = { Socket().apply { close() } },
  ) : ServerSocket() {
    var acceptCalls = 0
      private set

    override fun accept(): Socket {
      acceptCalls++
      // A returned socket would send the loop into handleClient, which needs a database; the loop
      // only needs one to hand on, so a closed one counts as a success (its stream throws and is
      // treated as a disconnected client).
      if (acceptCalls in succeedAt) return client()
      if (acceptCalls <= failures) throw error()
      close()
      throw SocketException("Socket closed")
    }
  }
}
