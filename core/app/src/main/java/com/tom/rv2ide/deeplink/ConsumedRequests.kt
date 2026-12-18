/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.deeplink

import android.os.Parcelable

/**
 * 本任务已经处理过的深链类请求（[DeepLinkRequest] / [PendingFileRequest]），用于抵抗
 * 进程死亡后系统原样重投递的启动 Intent（ADFA-5067）。
 *
 * <p>`Intent.removeExtra` 只能改变当前进程的 Intent 对象，而进程死亡后重建拿到的是系统
 * Parcel 化的副本、extras 原样保留——所以消费记录必须随 `onSaveInstanceState` 持久化。
 *
 * <p>记住所有已消费请求，而不是只记最近一个：链接 A 消费后链接 B 经 `onNewIntent` 到达，
 * `setIntent` 让 B 成为当前 Intent，但任务里仍保存着 A 作为启动 Intent——进程死亡重建时
 * 系统给的正是 A。只记最近一个会让 A 再次打开项目。
 */
class ConsumedRequests<T : Parcelable> {
  private val requests = LinkedHashSet<T>()

  /**
   * 启动 Intent 的那一条：本集合记录的第一条请求，也是进程死亡后系统原样重放的请求。
   * 按值持有而不是按位置固定，因为 [add] 会重排集合以跟踪最近使用。
   */
  private var pinned: T? = null

  /** 供 `onSaveInstanceState` 使用；与 [restore] 配对。pinned 排第一，以便 restore 重建。 */
  fun toSavedList(): ArrayList<T> {
    val saved = ArrayList<T>(requests.size)
    pinned?.let(saved::add)
    requests.filterTo(saved) { it != pinned }
    return saved
  }

  /**
   * 用 [saved] 替换内容（null 表示没有实例状态可恢复）。
   *
   * <p>这里重新应用 [MAX_REMEMBERED] 上限：上限用于约束保存 Bundle 的大小，防止发送方循环
   * 发链接撑爆 Bundle；不检查直接恢复会让超长列表进入下一次 `onSaveInstanceState`。
   */
  fun restore(saved: List<T>?) {
    requests.clear()
    pinned = saved?.firstOrNull()
    saved?.let(requests::addAll)
    evictExcess()
  }

  operator fun contains(request: T): Boolean = request in requests

  /**
   * 忘记 [request]，使调用方故意重新 arm 的等值请求不会被误认为早先已消费而跳过。
   */
  fun remove(request: T) {
    requests.remove(request)
    if (pinned == request) {
      pinned = null
    }
  }

  /**
   * 记录 [request] 已处理；null 被忽略。
   *
   * <p>超过 [MAX_REMEMBERED] 时淘汰最旧的非 [pinned] 项，但绝不淘汰 pinned——它是任务启动
   * Intent 上的请求，也是进程死亡后系统重放的唯一一条，淘汰它会导致项目被重新打开。
   * 重复 add 刷新位置以跟踪最近使用，pinned 除外。
   */
  fun add(request: T?) {
    request ?: return
    if (pinned == null) {
      pinned = request
    }
    if (request != pinned) {
      requests.remove(request)
    }
    requests += request
    evictExcess()
  }

  /** 淘汰最旧的非 pinned 项直到不超过 [MAX_REMEMBERED]。 */
  private fun evictExcess() {
    while (requests.size > MAX_REMEMBERED) {
      // firstOrNull：集合里只剩 pinned 时没有可淘汰项，用 first() 会抛异常。
      val victim = requests.firstOrNull { it != pinned } ?: return
      requests.remove(victim)
    }
  }

  private companion object {
    const val MAX_REMEMBERED = 32
  }
}
