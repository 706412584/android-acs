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

package com.tom.rv2ide.proot

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/** 一次容器内命令的执行结果。 */
class ProotResult(
    /** 进程的退出码；进程被取消、超时或没能启动时为 -1。 */
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
    val cancelled: Boolean,
    /** 命令根本没能跑起来的原因（例如 proot 启动失败）；正常执行时为 null。 */
    val failure: String? = null,
) {
  val isSuccess: Boolean
    get() = failure == null && exitCode == 0
}

/**
 * 启动一个 proot 进程并等待它结束。
 *
 * <p>这里只负责进程层面的事：读走输出、轮询取消与超时、结束时清理整棵进程树。
 * 启动参数与环境变量由 [ProotLayout] 拼装。
 */
object ProotProcess {

  private const val POLL_MS = 250L
  private const val DRAIN_JOIN_MS = 2_000L

  /** 保留的输出上限（字符数）。超过后继续读走但不再保存，避免一条刷屏的命令把内存吃光。 */
  const val OUTPUT_CAP_CHARS = 8 * 1024 * 1024

  /**
   * 执行 [argv] 并等待结束。
   *
   * @param env 进程的完整环境。不会继承当前进程的环境，见 [ProotLayout.containerEnvironment]
   * @param timeoutMs 最长等待时间；到期后结束进程树并返回 [ProotResult.timedOut] 为 true 的结果
   * @param isCancelled 每次轮询时调用，返回 true 表示用户要求停止
   * @param onOutput 每读到一行标准输出就调用一次，用于把输出实时写进后台任务的日志
   * @param onErrorOutput 每读到一行标准错误就调用一次；默认丢弃，apt/dpkg 等工具的错误走 stderr
   */
  fun run(
      argv: List<String>,
      env: Map<String, String>,
      timeoutMs: Long,
      isCancelled: (() -> Boolean)? = null,
      onOutput: ((String) -> Unit)? = null,
      onErrorOutput: ((String) -> Unit)? = null,
  ): ProotResult {
    val process =
        try {
          ProcessBuilder(argv)
              .apply {
                environment().clear()
                environment().putAll(env)
              }
              .start()
        } catch (e: IOException) {
          return ProotResult(-1, "", "", timedOut = false, cancelled = false, failure = "启动 proot 失败：${e.message}")
        }

    // 必须持续读走输出：进程往管道写满缓冲后会永久阻塞，表现为命令「卡住不动」。
    val stdout = Drain(process.inputStream, onOutput)
    val stderr = Drain(process.errorStream, onErrorOutput)
    stdout.start()
    stderr.start()

    var timedOut = false
    var cancelled = false
    try {
      val deadline = System.currentTimeMillis() + timeoutMs
      while (true) {
        if (isCancelled?.invoke() == true) {
          cancelled = true
          break
        }
        if (process.waitFor(POLL_MS, TimeUnit.MILLISECONDS)) {
          break
        }
        if (System.currentTimeMillis() >= deadline) {
          timedOut = true
          break
        }
      }
    } catch (e: InterruptedException) {
      // 工作线程被中断等同于取消：不留下还在跑的进程。
      Thread.currentThread().interrupt()
      cancelled = true
    }

    if (timedOut || cancelled) {
      ProcessTree.terminate(process)
    }
    stdout.join(DRAIN_JOIN_MS)
    stderr.join(DRAIN_JOIN_MS)

    val exitCode = runCatching { process.exitValue() }.getOrDefault(-1)
    return ProotResult(
        exitCode = exitCode,
        stdout = stdout.text(),
        stderr = stderr.text(),
        timedOut = timedOut,
        cancelled = cancelled,
    )
  }

  /** 把一个输出流逐行读进内存，同时转发给 [sink]。 */
  private class Drain(private val stream: InputStream, private val sink: ((String) -> Unit)?) :
      Thread("proot-output") {

    private val text = StringBuilder()

    init {
      isDaemon = true
    }

    override fun run() {
      try {
        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
          while (true) {
            val line = reader.readLine() ?: break
            sink?.invoke(line)
            synchronized(text) {
              if (text.length < OUTPUT_CAP_CHARS) {
                text.append(line)
                text.append('\n')
              }
            }
          }
        }
      } catch (_: IOException) {
        // 进程被结束时流会关闭，属于正常情况。
      }
    }

    fun text(): String = synchronized(text) { text.toString() }
  }
}
