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

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessTreeTest {

  /** 拼一行 `/proc/<pid>/stat`：第 22 个字段是启动时刻。 */
  private fun stat(pid: Int, comm: String, state: String, ppid: Int, startTicks: Long = 100): String {
    val rest = mutableListOf(state, ppid.toString())
    repeat(17) { rest += "0" }
    rest += startTicks.toString()
    rest += listOf("0", "0")
    return "$pid ($comm) ${rest.joinToString(" ")}"
  }

  // ---------- stat 解析 ----------

  @Test
  fun parsesParentPidEvenWhenCommHasSpacesAndParens() {
    assertEquals(1, ProcessTree.parentPid(stat(42, "bash", "S", 1)))
    assertEquals(7, ProcessTree.parentPid(stat(42, "weird) name (x", "S", 7)))
    assertNull(ProcessTree.parentPid("garbage"))
  }

  @Test
  fun runningStateExcludesZombiesAndMissing() {
    assertTrue(ProcessTree.isRunning(stat(1, "a", "S", 0)))
    assertTrue(ProcessTree.isRunning(stat(1, "a", "R", 0)))
    assertFalse(ProcessTree.isRunning(stat(1, "a", "Z", 0)))
    assertFalse(ProcessTree.isRunning(null))
  }

  @Test
  fun readsStartTimeTicks() {
    assertEquals(12345L, ProcessTree.startTimeTicks(stat(9, "proot (x)", "S", 1, startTicks = 12345)))
    assertEquals(-1L, ProcessTree.startTimeTicks("9 (x) S"))
  }

  // ---------- 子树收集 ----------

  @Test
  fun collectsSubtreeChildrenBeforeRoot() {
    // 10 -> 11 -> 13，10 -> 12；20 是无关进程。
    val stats =
        mapOf(
            10 to stat(10, "proot", "S", 1),
            11 to stat(11, "bash", "S", 10),
            12 to stat(12, "sleep", "S", 10),
            13 to stat(13, "python3", "S", 11),
            20 to stat(20, "other", "S", 1),
        )
    val tree = ProcessTree.collect(10, stats.keys, stats::get)
    assertEquals(setOf(10, 11, 12, 13), tree.toSet())
    assertEquals(10, tree.last())
    // 每个进程都排在它的父进程前面。
    assertTrue(tree.indexOf(13) < tree.indexOf(11))
    assertTrue(tree.indexOf(11) < tree.indexOf(10))
    assertTrue(tree.indexOf(12) < tree.indexOf(10))
  }

  @Test
  fun collectSurvivesCyclesAndUnreadableStats() {
    // 进程号复用可能让父子关系成环；读不到 stat 的进程直接跳过。
    val stats =
        mapOf(
            10 to stat(10, "a", "S", 11),
            11 to stat(11, "b", "S", 10),
        )
    val tree = ProcessTree.collect(10, listOf(10, 11, 99), stats::get)
    assertEquals(listOf(11, 10), tree)
  }

  @Test
  fun collectReturnsRootAloneWhenNoChildren() {
    assertEquals(listOf(5), ProcessTree.collect(5, emptyList()) { null })
  }

  // ---------- 终止 ----------

  private class FakeProcess : Process() {
    var destroyed = false

    override fun getOutputStream(): OutputStream = ByteArrayOutputStream()

    override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))

    override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))

    override fun waitFor(): Int = 0

    override fun exitValue(): Int = 0

    override fun destroy() {
      destroyed = true
    }
  }

  @Test
  fun terminateSendsTermToWholeTreeAndSkipsKillWhenAllExit() {
    val alive = mutableSetOf(10, 11, 12)
    val parents = mapOf(10 to 1, 11 to 10, 12 to 11)
    val signals = mutableListOf<Pair<Int, Int>>()
    val process = FakeProcess()
    ProcessTree.terminate(
        process = process,
        rootPid = 10,
        listPids = { parents.keys.toList() },
        statOf = { pid -> if (pid in alive) stat(pid, "p", "S", parents.getValue(pid)) else null },
        sendSignal = { pid, sig ->
          signals += pid to sig
          if (sig == ProcessTree.SIGTERM) {
            alive -= pid
          }
        },
        sleep = {},
    )
    assertEquals(listOf(12, 11, 10), signals.map { it.first })
    assertTrue(signals.all { it.second == ProcessTree.SIGTERM })
    assertTrue(process.destroyed)
  }

  @Test
  fun terminateKillsProcessesThatIgnoreTerm() {
    // 11 忽略 SIGTERM，等宽限期结束后要补发 SIGKILL；10 和 12 已经退出，不补发。
    val alive = mutableSetOf(10, 11, 12)
    val parents = mapOf(10 to 1, 11 to 10, 12 to 10)
    val signals = mutableListOf<Pair<Int, Int>>()
    ProcessTree.terminate(
        process = FakeProcess(),
        rootPid = 10,
        listPids = { parents.keys.toList() },
        statOf = { pid -> if (pid in alive) stat(pid, "p", "S", parents.getValue(pid)) else null },
        sendSignal = { pid, sig ->
          signals += pid to sig
          if (sig == ProcessTree.SIGKILL || pid != 11) {
            alive -= pid
          }
        },
        sleep = { Thread.sleep(it) },
    )
    val kills = signals.filter { it.second == ProcessTree.SIGKILL }.map { it.first }
    assertEquals(listOf(11), kills)
    assertTrue(alive.isEmpty())
  }

  @Test
  fun terminateWithoutPidOnlyDestroysProcess() {
    val signals = mutableListOf<Pair<Int, Int>>()
    val process = FakeProcess()
    ProcessTree.terminate(
        process = process,
        rootPid = null,
        listPids = { listOf(1, 2, 3) },
        statOf = { null },
        sendSignal = { pid, sig -> signals += pid to sig },
        sleep = {},
    )
    assertTrue(signals.isEmpty())
    assertTrue(process.destroyed)
  }

  @Test
  fun terminateKeepsGoingWhenSignalThrows() {
    // 进程恰好在发信号前退出时 sendSignal 会抛异常，不能因此漏掉其余进程。
    val signals = mutableListOf<Int>()
    val parents = mapOf(10 to 1, 11 to 10)
    val process = FakeProcess()
    ProcessTree.terminate(
        process = process,
        rootPid = 10,
        listPids = { parents.keys.toList() },
        // 两个进程都收到 SIGTERM 之后视为已退出。
        statOf = { pid -> if (signals.size < 2) stat(pid, "p", "S", parents.getValue(pid)) else null },
        sendSignal = { pid, _ ->
          signals += pid
          if (pid == 11) {
            throw RuntimeException("ESRCH")
          }
        },
        sleep = {},
    )
    assertEquals(listOf(11, 10), signals.take(2))
    assertTrue(process.destroyed)
  }
}
