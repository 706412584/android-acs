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
 * `/proc` 替身文件。
 *
 * <p><b>为什么需要</b>：Android 不允许普通 App 读取 `/proc/stat`、`uptime`、`loadavg`、
 * `mounts`、`swaps`、`version`、`vmstat`，而绑定 `/proc` 会把这些读不了的文件原样递给容器。
 * 程序读到就出错：系统监控类工具在导入阶段读 `/proc/stat`，拿到权限错误后直接崩溃。
 *
 * <p><b>做法</b>：proot 允许用更具体的路径覆盖父级绑定，所以生成一批替身文件，逐个绑定
 * 到对应的 `/proc` 路径上。宿主的 `/proc` 仍然绑着，用来提供 `/proc/self` 这类动态内容。
 *
 * <p><b>为什么要定时刷新</b>：`stat` 和 `uptime` 的内容必须随时间变化，否则两次采样之间
 * 的差值为零，CPU 占用会恒显示 0%。由一个守护线程按固定间隔重写这两个文件，
 * 调用 [close] 后线程退出。
 *
 * <p>每个实例使用自己的目录：并发执行的两条命令各建各的，互不干扰。
 */
class FakeProcFiles private constructor(
    /** 替身文件所在的目录。 */
    private val dir: File,
    private val isAlive: () -> Boolean,
    private val elapsedRealtime: () -> Long,
    private val currentTimeMillis: () -> Long,
    private val processorCount: Int,
    private val refreshIntervalMs: Long,
) {

  companion object {
    /** 需要替换的 `/proc` 文件。 */
    val FILES =
        listOf("stat", "uptime", "loadavg", "mounts", "swaps", "version", "vmstat")

    const val DEFAULT_REFRESH_MS = 2_000L
    private const val MAX_SHOWN_CORES = 16

    /**
     * 创建一组替身文件并开始刷新。
     *
     * @param cacheDir 替身文件的存放位置，各实例在它下面各有自己的子目录
     * @param key 实例标识，同时用于子目录名。必须每个实例唯一
     */
    /**
     * @param isAlive 返回 false 后刷新线程自行退出。终端会话的生命周期由会话决定，
     *   没有显式的 [close] 调用点，靠它让线程随会话结束
     */
    fun open(
        cacheDir: File,
        key: String,
        isAlive: () -> Boolean = { true },
        elapsedRealtime: () -> Long = { android.os.SystemClock.elapsedRealtime() },
        currentTimeMillis: () -> Long = { System.currentTimeMillis() },
        processorCount: Int = Runtime.getRuntime().availableProcessors(),
        refreshIntervalMs: Long = DEFAULT_REFRESH_MS,
    ): FakeProcFiles =
        FakeProcFiles(
            File(cacheDir, "proot-fakeproc/$key"),
            isAlive,
            elapsedRealtime,
            currentTimeMillis,
            processorCount,
            refreshIntervalMs,
        )
  }

  @Volatile
  private var closed = false

  private val thread: Thread?

  /** 可直接拼进 proot 命令行的绑定参数，形如 `宿主路径:/proc/stat`。 */
  val binds: List<String>

  init {
    dir.deleteRecursively()
    dir.mkdirs()
    File(dir, "loadavg").writeText("0.00 0.00 0.00 1/1 1\n")
    File(dir, "mounts").writeText("proc /proc proc rw,relatime 0 0\n")
    File(dir, "swaps").writeText("")
    File(dir, "version").writeText("Linux version 5.15.0-android (AndroidCodeStudio) #1 SMP\n")
    File(dir, "vmstat").writeText("nr_free_pages 0\n")
    refresh()
    binds = FILES.map { "${File(dir, it).absolutePath}:/proc/$it" }
    thread =
        Thread({
              while (!closed && isAlive()) {
                // close() 会中断这次睡眠，中断只用于让线程尽快退出，不是错误。
                runCatching {
                  refresh()
                  Thread.sleep(refreshIntervalMs)
                }
              }
            })
            .apply {
              isDaemon = true
              name = "proot-fakeproc"
              start()
            }
  }

  private fun refresh() {
    val cores = processorCount.coerceIn(1, MAX_SHOWN_CORES)
    // 开机时刻 = 当前时间 - 开机以来的时长。
    val bootEpoch = (currentTimeMillis() - elapsedRealtime()) / 1000
    val up = elapsedRealtime() / 1000
    // 累计的忙碌与空闲时间按 3:97 的比例随开机时长增长，top 和 ps 才能算出非零的占用。
    val busy = up * 3
    val idle = up * 97
    val stat = buildString {
      repeat(cores + 1) { index ->
        append(if (index == 0) "cpu" else "cpu${index - 1}")
        append(" $busy 0 $busy $idle 0 0 0 0 0 0\n")
      }
      append("intr 0\nctxt 0\nbtime $bootEpoch\n")
      append("processes 0\nprocs_running 1\nprocs_blocked 0\n")
      append("softirq 0 0 0 0 0 0 0 0 0 0\n")
    }
    File(dir, "stat").writeText(stat)
    File(dir, "uptime").writeText("$up.00 ${up * 8}.00\n")
  }

  /** 停止刷新并删除替身文件。调用之后不能再使用 [binds]。 */
  fun close() {
    closed = true
    thread?.interrupt()
    dir.deleteRecursively()
  }
}
