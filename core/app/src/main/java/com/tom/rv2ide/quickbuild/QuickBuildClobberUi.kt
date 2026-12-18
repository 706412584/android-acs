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

package com.tom.rv2ide.quickbuild

import androidx.appcompat.app.AlertDialog
import com.tom.rv2ide.activities.editor.EditorHandlerActivity
import com.tom.rv2ide.activities.editor.QuickBuildClobberConfirmation
import com.tom.rv2ide.activities.editor.quickBuildClobberConfirmation
import com.tom.rv2ide.projects.IProjectManager
import com.tom.rv2ide.resources.R
import com.tom.rv2ide.utils.DialogUtils
import com.tom.rv2ide.utils.resolveAttr
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Quick Build 的占用确认（设计 §4.9）：proxy app 用项目的真实 applicationId 安装，与
 * Standard Run 共享设备上的单一安装槽位。
 *
 * <p>当该槽位当前装的是普通 App（Standard Run 产物）时，先确认再替换；用户拒绝则什么都不
 * 安装。第三方占用（签名不同）由 provisioner 的签名检查权威拒绝，这里只问「换不换」。
 * 移植自 CodeOnTheGo `ProjectHandlerActivity.awaitQuickBuildClobberConfirmed`。
 */
suspend fun EditorHandlerActivity.awaitQuickBuildClobberConfirmed(): Boolean {
  if (!QuickBuildGate.isEnabled()) return true
  val clobberCheck = QuickBuildGraph.clobberCheckOrNull ?: return true
  return when (
      val decision =
          quickBuildClobberConfirmation(
              projectRealApplicationId(),
              clobberCheck::quickBuildNeedsConfirm,
          )
  ) {
    QuickBuildClobberConfirmation.NotNeeded -> true
    QuickBuildClobberConfirmation.NeededForUnknownAppId ->
        awaitBuildTypeSwitchConfirmation(
            getString(R.string.quick_build_switch_unknown_app_title),
            getString(R.string.quick_build_switch_unknown_app_message),
        )
    is QuickBuildClobberConfirmation.Needed ->
        awaitBuildTypeSwitchConfirmation(
            getString(R.string.quick_build_switch_to_quick_title),
            getString(R.string.quick_build_switch_to_quick_message, decision.applicationId),
        )
  }
}

private fun projectRealApplicationId(): String? {
  val manager = runCatching { IProjectManager.getInstance() }.getOrNull() ?: return null
  val module = GradleQuickBuildProvisioner.quickBuildModule(manager) ?: return null
  return module.getSelectedVariant()?.mainArtifact?.applicationId?.takeIf { it.isNotBlank() }
}

private suspend fun EditorHandlerActivity.awaitBuildTypeSwitchConfirmation(
    title: String,
    message: String,
): Boolean =
    suspendCancellableCoroutine { continuation ->
      val dialog =
          showBuildTypeSwitchDialog(title, message) { confirmed ->
            if (continuation.isActive) continuation.resume(confirmed)
          }
      continuation.invokeOnCancellation { runCatching { dialog.dismiss() } }
    }

/** Shows the dialog and reports the answer exactly once - true on confirm, false on dismissal. */
private fun EditorHandlerActivity.showBuildTypeSwitchDialog(
    title: String,
    message: String,
    onAnswer: (Boolean) -> Unit,
): AlertDialog {
  var confirmed = false
  val dialog =
      DialogUtils.newMaterialDialogBuilder(this)
          .setTitle(title)
          .setMessage(message)
          .setPositiveButton(R.string.quick_build_switch_confirm) { d, _ ->
            confirmed = true
            d.dismiss()
          }
          .setNegativeButton(android.R.string.cancel) { d, _ -> d.dismiss() }
          .setOnDismissListener { onAnswer(confirmed) }
          .show()
  // Destructive styling: the confirm action replaces an installed app, so it must not read as
  // the default affirmative.
  dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(resolveAttr(R.attr.colorError))
  return dialog
}
