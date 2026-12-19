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

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageInstaller
import com.tom.rv2ide.quickbuild.service.provision.InstallBroadcast
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** API 30+ 非 MIUI 设备需要 receiver 主动启动 `EXTRA_INTENT` 安装确认界面（PJA110 实测）。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class QuickBuildInstallReceiverTest {
  private class RecordingContext(
    base: Context,
  ) : ContextWrapper(base) {
    var started: Intent? = null

    override fun startActivity(intent: Intent?) {
      started = intent
    }
  }

  private fun statusIntent(
    status: Int,
    confirm: Intent? = null,
  ) = Intent().apply {
    putExtra(PackageInstaller.EXTRA_STATUS, status)
    putExtra(PackageInstaller.EXTRA_SESSION_ID, 7)
    if (confirm != null) putExtra(Intent.EXTRA_INTENT, confirm)
  }

  @Test
  fun pendingUserActionLaunchesConfirmationIntentAndEmitsPendingStatus() =
    runBlocking {
      val context = RecordingContext(RuntimeEnvironment.getApplication())
      val confirm = Intent("test.CONFIRM_INSTALL")
      val broadcast =
        async(start = CoroutineStart.UNDISPATCHED) {
          QuickBuildInstallBroadcasts.broadcasts.first()
        }

      QuickBuildInstallReceiver()
        .onReceive(
          context,
          statusIntent(PackageInstaller.STATUS_PENDING_USER_ACTION, confirm),
        )

      val started = context.started
      assertNotNull("confirmation intent must be launched", started)
      assertTrue((started!!.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
      val emitted: InstallBroadcast = broadcast.await()
      assertEquals(InstallBroadcast.Status.PENDING_USER_ACTION, emitted.status)
      assertEquals(7, emitted.sessionId)
    }

  @Test
  fun nonPendingStatusDoesNotStartAnyActivity() {
    val context = RecordingContext(RuntimeEnvironment.getApplication())

    QuickBuildInstallReceiver()
      .onReceive(context, statusIntent(PackageInstaller.STATUS_SUCCESS))

    assertNull(context.started)
  }

  @Test
  fun receiverMapsSuccessAbortedAndFailureStatusesForTheSession() =
    runBlocking {
      val context = RecordingContext(RuntimeEnvironment.getApplication())
      val collected =
        async(start = CoroutineStart.UNDISPATCHED) {
          QuickBuildInstallBroadcasts.broadcasts.take(3).toList()
        }

      val receiver = QuickBuildInstallReceiver()
      receiver.onReceive(
        context,
        Intent().apply {
          putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS)
          putExtra(PackageInstaller.EXTRA_SESSION_ID, 11)
          putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, "dev.acs.proxy")
        },
      )
      receiver.onReceive(
        context,
        Intent().apply {
          putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_ABORTED)
          putExtra(PackageInstaller.EXTRA_SESSION_ID, 12)
          putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "user declined")
        },
      )
      receiver.onReceive(
        context,
        Intent().apply {
          putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
          putExtra(PackageInstaller.EXTRA_SESSION_ID, 13)
          putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "signature mismatch")
        },
      )

      val events = withTimeout(2_000) { collected.await() }
      assertEquals(InstallBroadcast.Status.SUCCESS, events[0].status)
      assertEquals(11, events[0].sessionId)
      assertEquals("dev.acs.proxy", events[0].packageName)
      assertEquals(InstallBroadcast.Status.ABORTED, events[1].status)
      assertEquals("user declined", events[1].message)
      assertEquals(InstallBroadcast.Status.FAILURE, events[2].status)
      assertEquals("signature mismatch", events[2].message)
      assertNull(context.started)
    }
}
