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

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [StallWatch] 的两级判定：滴速立即放弃、爬行 45 秒放弃、正常/突发不误杀。
 *
 * <p>回归实机问题（2026-12-11，黑鲨装 JDK 25）：GitHub 直连以 36KB/s 爬行，
 * 单窗阈值（13KB/s）抓不住，9.5MB 卡 2 分钟也不换源。连续三窗合计判定要覆盖
 * 这种「高于滴速但换源明显更快」的源，同时不能误伤「歇一会、憋一大口」的正常源。
 */
class StallWatchTest {

  /** 时间的假钟：手动步进，不真等 45 秒。 */
  private var now = 0L

  private fun watch() = StallWatch(windowMs = 15_000, clock = { now })

  /** 推进一个窗口：上报 [bytes] 字节并把时钟拨到窗口边界。 */
  private fun StallWatch.window(bytes: Long): String? {
    // 分几次上报，模拟真实 read 粒度；判定只在跨窗口时发生。
    var left = bytes
    while (left > 0) {
      val chunk = minOf(left, 8_000L).toInt()
      val reason = advance(chunk)
      left -= chunk
      if (reason != null) return reason
    }
    now += 15_000
    return advance(0)
  }

  @Test
  fun trickleIsRejectedWithinASingleWindow() {
    val w = watch()
    w.start()
    // 一个窗口只滴 100KB（<200KB 下限）：立即放弃，无需等满三个窗口。
    val reason = w.window(100_000)
    assertTrue(reason!!.contains("停滞"))
  }

  /** 实测的爬行源：约 36KB/s → 每窗 540KB。单窗高于下限，三窗合计必然低于预算。 */
  @Test
  fun crawlingSourceIsRejectedAfterThreeWindows() {
    val w = watch()
    w.start()
    assertNull(w.window(540_000))
    assertNull(w.window(540_000))
    val reason = w.window(540_000)
    assertTrue("爬行源应被三窗判定放弃：$reason", reason!!.contains("过慢"))
  }

  /** 正常源（每窗 ≥600KB）：永不触发。 */
  @Test
  fun healthySourceIsNeverRejected() {
    val w = watch()
    w.start()
    repeat(10) { assertNull(w.window(900_000)) }
  }

  /**
   * 突发源不误杀：歇两个空窗（低于单窗下限即立即放弃——突发源歇的窗口也得有
   * 200KB 才活得过单窗判定），第三个窗补 3MB。三窗合计 3.4MB > 1.8MB 预算。
   *
   * <p>这正是按「窗口合计」而不是「连续单窗」判定的原因：爬行源偶发的突发
   * （憋一大口）不能让它无限续命——只要 45 秒的总量不达标就换。
   */
  @Test
  fun burstySourceWithAdequateAverageIsKept() {
    val w = watch()
    w.start()
    assertNull(w.window(200_000))
    assertNull(w.window(200_000))
    assertNull(w.window(3_000_000))
    // 三个窗合计 3.4MB > 1.8MB，继续
    assertNull(w.window(1_000_000))
  }

  /** 混合形态：爬行 + 偶发小突发，45 秒总量仍不达标 → 放弃。 */
  @Test
  fun crawlWithSmallBurstsIsStillRejected() {
    val w = watch()
    w.start()
    assertNull(w.window(540_000))
    assertNull(w.window(300_000)) // 小突发
    val reason = w.window(540_000)
    assertTrue("合计 1.38MB < 1.8MB 应放弃：$reason", reason!!.contains("过慢"))
  }

  /** 判定过的实例就作废：调用方换源时重建，不复用旧窗口状态。 */
  @Test
  fun restartClearsWindowHistory() {
    val w = watch()
    w.start()
    assertNull(w.window(540_000))
    assertNull(w.window(540_000))
    // 第三个爬行窗触发放弃（与 crawlingSourceIsRejectedAfterThreeWindows 一致）
    assertTrue(w.window(540_000)!!.contains("过慢"))
    // 重开计时：两个爬行窗的历史不带到新会话里，健康窗不再被旧账拖下水
    w.start()
    assertNull("重开计时后历史清零", w.window(900_000))
    assertNull(w.window(900_000))
    assertNull(w.window(900_000))
  }
}
