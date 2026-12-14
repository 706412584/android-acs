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

import java.io.File

/**
 * 容器进程树的收集与终止。
 *
 * <p><b>为什么必须按子树处理</b>：直接结束 proot 进程只能结束它自己。proot 是追踪者，
 * 它退出后被追踪的客户机进程不会被带走，会变成孤儿进程继续运行——占着端口、占着 CPU，
 * 直到用户重启手机。所以取消或超时时，要把 proot 和它名下的整棵进程树一起结束。
 *
 * <p>进程关系从 `/proc/<pid>/stat` 里读。`java.lang.Process` 在 Android 上没有取 pid 的
 * 公开方法，见 [pidOf]。
 */
object ProcessTree {

  const val SIGTERM = 15
  const val SIGKILL = 9

  /** 发出 SIGTERM 之后留给进程自行退出的时间。 */
  const val TERM_GRACE_MS = 3_000L

  /**
   * `/proc/<pid>/stat` 里的父进程号。
   *
   * <p>进程名（comm）可能含空格和括号，所以字段要从最后一个 `)` 之后开始数。
   */
  fun parentPid(stat: String): Int? =
      stat.substringAfterLast(')').trim().split(' ').filter { it.isNotEmpty() }.getOrNull(1)?.toIntOrNull()

  /** 进程是否仍在运行。读不到 stat 或状态为 Z（已退出、等待回收）都算已结束。 */
  fun isRunning(stat: String?): Boolean {
    if (stat == null) {
      return false
    }
    val state = stat.substringAfterLast(')').trim().split(' ').filter { it.isNotEmpty() }.getOrNull(0)
    return state != null && state != "Z"
  }

  /**
   * 进程的启动时刻（时钟滴答数，`stat` 的第 22 个字段）；读不到返回 -1。
   *
   * <p>用来区分「上一次 App 进程留下的残留」和「当前进程正在执行的命令」：残留一定比
   * 当前 App 进程更早启动。
   */
  fun startTimeTicks(stat: String): Long =
      stat.substringAfterLast(") ").trim().split(' ').filter { it.isNotEmpty() }
          .getOrNull(19)?.toLongOrNull() ?: -1L

  /**
   * 收集以 [rootPid] 为根的进程子树，含根本身。
   *
   * @param pids 当前可见的全部进程号
   * @param statOf 取某个进程的 `stat` 内容；读不到返回 null
   * @return 子树里的全部进程号，**子进程在前、根在后**
   */
  fun collect(rootPid: Int, pids: Collection<Int>, statOf: (Int) -> String?): List<Int> {
    val children = HashMap<Int, MutableList<Int>>()
    for (pid in pids) {
      val ppid = parentPid(statOf(pid) ?: continue) ?: continue
      children.getOrPut(ppid) { mutableListOf() }.add(pid)
    }
    // 广度优先遍历，防止进程号成环时死循环。
    val order = ArrayList<Int>()
    val queue = ArrayDeque<Int>()
    queue.add(rootPid)
    while (queue.isNotEmpty()) {
      val pid = queue.removeFirst()
      if (pid in order) {
        continue
      }
      order.add(pid)
      children[pid]?.let { queue.addAll(it) }
    }
    // 先叶子后根：父进程还活着时会重新拉起子进程，守护进程就是这样工作的。
    return order.asReversed()
  }

  /**
   * 结束 [process] 和它的整棵子进程树。
   *
   * <p>先对整棵子树发 SIGTERM 并等待一小段时间，让程序有机会自行收尾；仍在运行的
   * 再发 SIGKILL。最后对 [process] 本身调用 `destroyForcibly`，保证 Java 侧的进程对象
   * 也被回收。
   *
   * @param rootPid [process] 的进程号。取不到时只能结束 [process] 自己
   */
  fun terminate(
      process: Process,
      rootPid: Int?,
      listPids: () -> List<Int>,
      statOf: (Int) -> String?,
      sendSignal: (Int, Int) -> Unit,
      sleep: (Long) -> Unit,
  ) {
    if (rootPid != null) {
      val tree = collect(rootPid, listPids(), statOf)
      for (pid in tree) {
        runCatching { sendSignal(pid, SIGTERM) }
      }
      val deadline = System.nanoTime() + TERM_GRACE_MS * 1_000_000L
      while (System.nanoTime() < deadline && tree.any { isRunning(statOf(it)) }) {
        sleep(50)
      }
      for (pid in tree) {
        if (isRunning(statOf(pid))) {
          runCatching { sendSignal(pid, SIGKILL) }
        }
      }
    }
    runCatching { process.destroyForcibly() }
  }

  /** 在设备上使用的 [terminate]：从 `/proc` 读取进程关系，用 `android.os.Process` 发信号。 */
  fun terminate(process: Process) {
    val procDir = File("/proc")
    terminate(
        process = process,
        rootPid = pidOf(process),
        listPids = {
          procDir.listFiles { file -> file.name.all { it.isDigit() } }
              ?.mapNotNull { it.name.toIntOrNull() }
              .orEmpty()
        },
        statOf = { pid -> runCatching { File(procDir, "$pid/stat").readText() }.getOrNull() },
        sendSignal = { pid, signal -> android.os.Process.sendSignal(pid, signal) },
        sleep = { Thread.sleep(it) },
    )
  }

  /**
   * 取 [process] 对应的进程号。
   *
   * <p>Android 的 `Process` 没有 `pid()`（那是 Java 9 才有的方法），只能读它的 `pid` 字段。
   * 读不到时返回 null，调用方需要有别的办法或者放弃按子树处理。
   */
  fun pidOf(process: Process): Int? =
      runCatching {
            val field = process.javaClass.getDeclaredField("pid")
            field.isAccessible = true
            field.getInt(process)
          }
          .getOrNull()
}
