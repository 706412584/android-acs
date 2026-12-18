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

package com.tom.rv2ide.utils

/**
 * 实验性功能清单（07b 阶段 2）。新增实验 = 建跟踪 issue + 加一枚举 + 用
 * `Experiments.isOn(Experiment.X)` 门禁；毕业/移除时删除条目，编译器会在每个 gate 处报错。
 *
 * <p>[tracking] 是 GitHub issue 引用（`#<number>`）；夜间 `stale-experiments.yml` 会检查它
 * 是否已关闭并提醒毕业或删除。
 */
enum class Experiment(
    val label: String,
    val tracking: String,
) {
  ;

  companion object {
    /** 与夜间清理 workflow 的 grep 约定一致。 */
    val TRACKING_PATTERN = Regex("^#[0-9]+$")
  }
}

object Experiments {
  /**
   * 实验总开关（`Download/AndroidIDE-ACS.exp`）。只给「总开关的永久消费者」使用：标题点、
   * 插件 API、experimental 模板；单个功能必须用 [isOn]。
   */
  val enabled: Boolean
    get() = FeatureFlags.isExperimentsEnabled

  @Suppress("UNUSED_PARAMETER")
  fun isOn(experiment: Experiment): Boolean = enabled
}
