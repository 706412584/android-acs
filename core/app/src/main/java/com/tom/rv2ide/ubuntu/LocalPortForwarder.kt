/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ubuntu

import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections

/**
 * 可选的本地 TCP 转发（`127.0.0.1:localPort` → `host:targetPort`）。
 *
 * <p>proot 服务与宿主共享回环，一般直接访问源端口即可；当需要把容器内端口映射到
 * 其它本地端口（例如避开占用）时使用本类。
 */
class LocalPortForwarder @JvmOverloads constructor(
    private val localPort: Int,
    private val targetPort: Int = localPort,
    private val targetHost: String = "127.0.0.1",
) {
  init {
    require(localPort in 1..65535) { "本地端口必须在 1..65535：$localPort" }
    require(targetPort in 1..65535) { "目标端口必须在 1..65535：$targetPort" }
  }

  @Volatile private var serverSocket: ServerSocket? = null
  @Volatile private var acceptThread: Thread? = null

  @Volatile
  var isRunning: Boolean = false
    private set

  private val sockets: MutableSet<Socket> = Collections.synchronizedSet(HashSet<Socket>())

  @Synchronized
  fun start() {
    if (isRunning) return
    val server = ServerSocket()
    try {
      server.reuseAddress = true
      server.bind(InetSocketAddress("127.0.0.1", localPort))
    } catch (e: IOException) {
      runCatching { server.close() }
      throw e
    }
    serverSocket = server
    isRunning = true
    acceptThread =
        Thread({ acceptLoop(server) }, "ubuntu-port-forward-$localPort").apply {
          isDaemon = true
          start()
        }
  }

  @Synchronized
  fun stop() {
    isRunning = false
    val server = serverSocket
    serverSocket = null
    runCatching { server?.close() }
    acceptThread = null
    val open = synchronized(sockets) { sockets.toList() }
    for (socket in open) {
      runCatching { socket.close() }
    }
    synchronized(sockets) { sockets.clear() }
  }

  private fun acceptLoop(server: ServerSocket) {
    while (isRunning) {
      val client =
          try {
            server.accept()
          } catch (_: IOException) {
            break
          } catch (_: SecurityException) {
            break
          }
      if (!isRunning) {
        runCatching { client.close() }
        break
      }
      synchronized(sockets) { sockets.add(client) }
      Thread({ relay(client) }, "ubuntu-port-forward-$localPort-conn").apply {
        isDaemon = true
        start()
      }
    }
  }

  private fun relay(client: Socket) {
    var upstreamSocket: Socket? = null
    try {
      val upstream = Socket()
      upstreamSocket = upstream
      upstream.connect(InetSocketAddress(targetHost, targetPort), 3_000)
      synchronized(sockets) { sockets.add(upstream) }
      val upstreamToClient =
          Thread({ pipe(upstream, client) }, "ubuntu-port-forward-$localPort-up").apply {
            isDaemon = true
            start()
          }
      pipe(client, upstream)
      runCatching { upstreamToClient.join(1_000) }
    } catch (_: IOException) {
      // 单条连接失败不影响监听线程。
    } finally {
      runCatching { upstreamSocket?.close() }
      runCatching { client.close() }
      synchronized(sockets) {
        sockets.remove(client)
        if (upstreamSocket != null) sockets.remove(upstreamSocket)
      }
    }
  }

  private fun pipe(source: Socket, sink: Socket) {
    try {
      val input = source.getInputStream()
      val output = sink.getOutputStream()
      val buffer = ByteArray(16 * 1024)
      while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        output.write(buffer, 0, read)
        output.flush()
      }
    } catch (_: IOException) {
    } finally {
      runCatching { sink.shutdownOutput() }
    }
  }

  companion object {
    @JvmStatic
    @JvmOverloads
    fun start(
        localPort: Int,
        targetPort: Int = localPort,
        targetHost: String = "127.0.0.1",
    ): LocalPortForwarder {
      val forwarder = LocalPortForwarder(localPort, targetPort, targetHost)
      forwarder.start()
      return forwarder
    }

    @JvmStatic
    @JvmOverloads
    fun forward(
        localPort: Int,
        targetPort: Int = localPort,
        targetHost: String = "127.0.0.1",
    ): LocalPortForwarder = start(localPort, targetPort, targetHost)
  }
}
