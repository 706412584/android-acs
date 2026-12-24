package org.appdevforall.codeonthego.plugins.services

import org.appdevforall.codeonthego.plugins.PluginPermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdeUbuntuServiceContractTest {
  @Test
  fun ubuntuServicesPermissionHasAStableKey() {
    assertEquals("ubuntu.services", PluginPermission.UBUNTU_SERVICES.key)
    assertEquals(
      PluginPermission.entries
        .map { it.key }
        .distinct()
        .size,
      PluginPermission.entries.size,
    )
  }

  @Test
  fun defaultsAndResultTypesAreUsable() {
    assertEquals(60_000L, IdeUbuntuService.DEFAULT_COMMAND_TIMEOUT_MS)
    assertEquals(12_000L, IdeUbuntuService.DEFAULT_START_TIMEOUT_MS)
    assertEquals(200, IdeUbuntuService.DEFAULT_LOG_LINES)

    val completed = UbuntuCommandResult.Completed(exitCode = 0, stdout = "ok", stderr = "")
    assertEquals(false, completed.stdoutTruncated)
    assertEquals(false, completed.stderrTruncated)

    val status = UbuntuServiceStatus("http", UbuntuServiceState.RUNNING, port = 8080, portReady = true)
    assertEquals(8080, status.port)
    assertTrue(status.portReady == true)
    assertNull(status.lastError)

    val failed = UbuntuServiceStartResult.Failed(UbuntuFailure.SERVICE_LIMIT, "too many")
    assertNull(failed.status)
  }
}
