/*
 * This file is part of AndroidCodeStudio.
 *
 * AndroidCodeStudio is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidCodeStudio is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.utils

/**
 * 下载停滞/过慢检测：按时间窗统计收到的字节数，判定「这源不值得继续等，换下一个」。
 *
 * <p><b>为什么读超时不够</b>：读超时只在「完全没数据」时触发。实机有两类故障它接不住：
 * <ul>
 *   <li><b>滴速</b>：每秒只滴几百字节——每次 read 都有返回，读超时永远不触发；
 *   <li><b>爬行</b>（2026-12-11 黑鲨装 JDK 25 实测）：GitHub 直连以 36KB/s 均速爬，
 *       9.5MB 卡 2 分钟、19MB 又卡 3 分钟。高于「滴速」阈值，但换个源（Gitee 实测
 *       332KB/s）能快近十倍。
 * </ul>
 *
 * <p><b>两级判定</b>（默认窗口 15 秒）：
 * <ol>
 *   <li><b>单窗停滞</b>：一个窗口收到不足 [STALL_MIN_BYTES]（≈13KB/s）→ 立即放弃；
 *   <li><b>连续过慢</b>：最近 [SLOW_WINDOWS] 个窗口合计低于 [SLOW_WINDOWS] ×
 *       [SLOW_MIN_BYTES]（≈40KB/s 持续 45 秒）→ 放弃换源。按窗口**合计**而不是
 *       连续单窗判断，是因为爬行源常「歇很久、憋一大口」——偶发突发能把个别窗口撑高，
 *       拉长到 45 秒的平均就现形；而真正的慢源（36KB/s ≈ 540KB/窗 × 3 = 1.62MB
 *       &lt; 1.8MB）必然触发。
 * </ol>
 *
 * <p>判定只发生在读到数据时：完全静默的连接由各调用方的读超时兜底，不归这里管。
 * 返回过原因的实例即视为作废（调用方换源重建）。
 */
class StallWatch(
    private val windowMs: Long = WINDOW_MS,
    private val stallMinBytes: Long = STALL_MIN_BYTES,
    private val slowMinBytes: Long = SLOW_MIN_BYTES,
    private val slowWindows: Int = SLOW_WINDOWS,
    private val clock: () -> Long = System::currentTimeMillis,
) {

  private var windowStart = 0L
  private var windowBytes = 0L
  private val windowTotals = ArrayDeque<Long>()

  /** 开始计时；在拿到响应、即将读正文前调用。 */
  fun start() {
    windowStart = clock()
    windowBytes = 0L
    windowTotals.clear()
  }

  /**
   * 上报一次收到的字节数；跨过窗口边界时做一次判定。
   *
   * @return null = 继续；非空 = 放弃该源的原因描述（调用方拼进异常/日志）
   */
  fun advance(count: Int): String? {
    windowBytes += count
    val at = clock()
    if (at - windowStart < windowMs) return null
    if (windowBytes < stallMinBytes) {
      return "下载停滞（${windowMs / 1000} 秒内仅收到 ${MirrorSources.sizeText(windowBytes)}）"
    }
    windowTotals.addLast(windowBytes)
    if (windowTotals.size > slowWindows) windowTotals.removeFirst()
    if (windowTotals.size == slowWindows) {
      val received = windowTotals.sum()
      val budget = slowWindows * slowMinBytes
      if (received < budget) {
        val seconds = slowWindows * windowMs / 1000
        return "连续 $seconds 秒过慢（收到 ${MirrorSources.sizeText(received)}，低于 ${MirrorSources.sizeText(budget)}）"
      }
    }
    windowStart = at
    windowBytes = 0L
    return null
  }

  companion object {
    /** 判定窗口：15 秒。正常源实测 300KB/s 以上，一个窗口至少收到几 MB。 */
    const val WINDOW_MS = 15_000L

    /** 单窗下限 ≈13KB/s：低于即滴速/停滞，立即换源。 */
    const val STALL_MIN_BYTES = 200_000L

    /** 慢窗下限 ≈40KB/s：单窗不低于此不算停滞，但连续三个窗都低就换源。 */
    const val SLOW_MIN_BYTES = 600_000L

    /** 参与慢速判定的窗口数：3 × 15s = 45 秒。 */
    const val SLOW_WINDOWS = 3
  }
}
