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

package com.tom.rv2ide.activities

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.tom.rv2ide.activities.editor.EditorActivityKt
import com.tom.rv2ide.deeplink.DeepLinkMetrics
import com.tom.rv2ide.deeplink.DeepLinkOutcome
import com.tom.rv2ide.deeplink.DeepLinkRequest
import com.tom.rv2ide.deeplink.isIdeSetupComplete
import com.tom.rv2ide.resources.R.string
import com.tom.rv2ide.utils.EditorPresence

/**
 * 唯一持有深链 `<intent-filter>` 的无 UI 蹦床：
 * `https://android-acs.dev/device/open/project/...`（`www.` 同义）与 `acs://open/project/...` 回退。
 *
 * <p>只做三件事：初始化门禁 → 解析校验 URI → 根据是否有存活编辑器决定交给
 * [MainActivity] 还是 [EditorActivityKt]，然后立即 finish。不调用 `setContentView`，
 * 使用透明主题。
 */
class DeepLinkActivity : Activity() {

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    // 初始化门禁必须在解析 URI 之前：两个目标都在 SplashActivity/OnboardingActivity 之后，
    // 未初始化时直接进入编辑器会绕过条款/权限/JDK/SDK 安装引导。链接被丢弃而不是延后。
    if (!isIdeSetupComplete()) {
      DeepLinkMetrics.recordWithoutRequest(DeepLinkOutcome.SETUP_INCOMPLETE)
      Toast.makeText(this, getString(string.msg_deeplink_setup_incomplete), Toast.LENGTH_LONG)
          .show()
      // 用 NEW_TASK 启动引导链：发送方可能不带 NEW_TASK，否则引导会运行在调用方的返回栈里。
      startActivity(
          Intent(this, SplashActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          })
      finish()
      return
    }

    val request = DeepLinkRequest.parse(intent?.data)
    if (request == null) {
      DeepLinkMetrics.recordWithoutRequest(DeepLinkOutcome.INVALID_LINK)
      // Toast 而非 flashError：本 Activity 立即 finish，视图窗口来不及渲染 Flashbar。
      Toast.makeText(this, getString(string.msg_deeplink_invalid_link), Toast.LENGTH_LONG).show()
      finish()
      return
    }
    DeepLinkMetrics.record(request, DeepLinkOutcome.RECEIVED)

    // 用存活的编辑器实例判断，而不是 IProjectManager.workspace：同步期间 workspace 为 null，
    // 但编辑器 Activity 已经打开，此时应走 onNewIntent 而不是冷启动 MainActivity。
    val target =
        if (EditorPresence.getLive() != null) {
          EditorActivityKt::class.java
        } else {
          MainActivity::class.java
        }

    startActivity(
        Intent(this, target).apply {
          putExtra(DeepLinkRequest.EXTRA_KEY, request)
          // 刻意不加 CLEAR_TOP：避免清掉返回栈中存活的编辑器、丢弃未保存工作。
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        })
    finish()
  }
}
