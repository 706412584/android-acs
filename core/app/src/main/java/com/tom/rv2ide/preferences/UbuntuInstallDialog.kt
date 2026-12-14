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

package com.tom.rv2ide.preferences

import android.content.Context
import android.content.DialogInterface
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tom.rv2ide.resources.R
import com.tom.rv2ide.utils.UbuntuEnvironment

/**
 * 安装 Ubuntu 环境的对话框，设置页与工具链页共用。
 *
 * <p>安装在后台线程进行，日志逐行显示在对话框里。对话框不可取消：安装中途退出会留下
 * 半成品目录，虽然下次安装会清掉，但用户会以为「已经装了」。
 */
object UbuntuInstallDialog {

  /** 日志最多保留的行数。解压阶段已经节流，这里再兜一层，防止文本无限增长。 */
  private const val MAX_LINES = 300

  /**
   * 先确认再安装。
   *
   * @param onInstalled 安装成功后在主线程调用
   */
  @JvmStatic
  fun confirmAndInstall(context: Context, onInstalled: () -> Unit) {
    if (!UbuntuEnvironment.isSupported(context)) {
      Toast.makeText(context, R.string.ubuntu_env_unsupported, Toast.LENGTH_LONG).show()
      return
    }
    MaterialAlertDialogBuilder(context)
        .setTitle(R.string.ubuntu_env_title)
        .setMessage(R.string.ubuntu_env_need_install)
        .setPositiveButton(R.string.ubuntu_env_install) { _, _ -> install(context, onInstalled) }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
  }

  /**
   * 直接安装并显示日志。
   *
   * @param onInstalled 安装成功后在主线程调用
   */
  @JvmStatic
  fun install(context: Context, onInstalled: () -> Unit) {
    val pad = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 16f, context.resources.displayMetrics).toInt()
    val logView =
        TextView(context).apply {
          setPadding(pad, pad / 2, pad, pad / 2)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
          setTextIsSelectable(true)
        }
    val scroll = ScrollView(context).apply { addView(logView) }
    val dialog =
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.ubuntu_env_installing)
            .setView(scroll)
            .setCancelable(false)
            .setPositiveButton(android.R.string.ok, null)
            .create()
    dialog.show()
    dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.isEnabled = false

    val main = Handler(Looper.getMainLooper())
    val lines = ArrayDeque<String>()
    val append: (String) -> Unit = { line ->
      main.post {
        lines.addLast(line)
        while (lines.size > MAX_LINES) {
          lines.removeFirst()
        }
        runCatching {
          logView.text = lines.joinToString("\n")
          scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
      }
    }

    val appContext = context.applicationContext
    Thread(
            {
              val ok =
                  runCatching { UbuntuEnvironment.install(appContext, append) }
                      .onFailure { append("[Ubuntu] 安装异常：${it.message ?: it.javaClass.simpleName}") }
                      .getOrDefault(false)
              main.post {
                // 对话框可能已随界面销毁，更新失败不影响安装结果。
                runCatching {
                  dialog.setTitle(if (ok) R.string.ubuntu_env_install_done else R.string.ubuntu_env_install_failed)
                  dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.isEnabled = true
                }
                if (ok) {
                  onInstalled()
                }
              }
            },
            "ubuntu-install",
        )
        .start()
  }
}
