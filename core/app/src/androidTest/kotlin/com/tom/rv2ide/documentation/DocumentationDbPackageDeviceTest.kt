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

package com.tom.rv2ide.documentation

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom.rv2ide.documentation.DocumentationDbInstaller.InstallStatus
import com.tom.rv2ide.documentation.utils.BrotliDictionaryCodec
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 04 Phase 3 设备端验证：内容包安装（sha256/完整性/版本比较/不降级/原子替换）与更新器下载流程。
 */
@RunWith(AndroidJUnit4::class)
class DocumentationDbPackageDeviceTest {

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val workDir: File by lazy {
    File(context.cacheDir, "docdb-package-test").apply {
      deleteRecursively()
      mkdirs()
    }
  }

  private lateinit var seedFile: File
  private lateinit var brFile: File
  private lateinit var brSha: String

  @Before
  fun copySeed() {
    seedFile = File(workDir, "seed.db")
    context.assets.open("data/common/docdb/documentation.db").use { input ->
      seedFile.outputStream().use { output -> input.copyTo(output) }
    }
    // The release asset is the outer plain Brotli wrapper produced by tools/docdb/pack.py.
    brFile = File(workDir, "${DocumentationDbUpdater.ASSET_NAME}")
    brFile.writeBytes(BrotliDictionaryCodec(null).compress(seedFile.readBytes()))
    brSha = DocumentationDbInstaller.sha256Hex(brFile)
  }

  @Test
  fun installsPackageAndSkipsOlderOrSameVersion() {
    val target = File(workDir, "installed/documentation.db")
    val sha = DocumentationDbInstaller.sha256Hex(seedFile)

    // Fresh install.
    val first = DocumentationDbInstaller.installPackage(seedFile, target, sha)
    assertTrue(first.installed)
    assertEquals("3.1.0", first.version)
    assertTrue(target.isFile)
    assertEquals("3.1.0", DocumentationDbInstaller.installedVersion(target))

    // Same package again: same version and same changeTime -> skipped, existing file kept.
    val again = DocumentationDbInstaller.installPackage(seedFile, target, sha)
    assertFalse(again.installed)
    assertEquals(InstallStatus.UP_TO_DATE, again.status)
    assertEquals("3.1.0", again.version)
    assertTrue(target.isFile)

    // Bad sha256 rejected, existing file untouched.
    val badSha = DocumentationDbInstaller.installPackage(seedFile, target, "0".repeat(64))
    assertFalse(badSha.installed)
    assertTrue(target.isFile)

    // Downgrade rejected: candidate declares 2.0.0.
    val older = File(workDir, "older.db")
    seedFile.copyTo(older, overwrite = true)
    SQLiteDatabase.openDatabase(older.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
      db.execSQL("UPDATE DocumentationDatabaseVersion SET major = 2, minor = 0, patch = 0")
    }
    val downgrade = DocumentationDbInstaller.installPackage(older, target, null)
    assertFalse(downgrade.installed)
    assertEquals("3.1.0", DocumentationDbInstaller.installedVersion(target))

    // Corrupt package rejected.
    val corrupt = File(workDir, "corrupt.db").apply { writeBytes(ByteArray(128) { 7 }) }
    assertFalse(DocumentationDbInstaller.installPackage(corrupt, target, null).installed)
  }

  @Test
  fun updaterDownloadsCompressedAssetVerifiesAndInstalls() {
    val target = File(workDir, "updated/documentation.db")
    var requestedAsset: String? = null
    var requestedSidecar = false
    val download = { _: List<String>, dest: File, _: String, _: (String) -> Unit ->
      when (dest.name) {
        "${DocumentationDbUpdater.ASSET_NAME}.download" -> {
          brFile.copyTo(dest, overwrite = true)
          true
        }
        "${DocumentationDbUpdater.SHA256_ASSET_NAME}.download" -> {
          requestedSidecar = true
          dest.writeText("$brSha  ${DocumentationDbUpdater.ASSET_NAME}\n")
          true
        }
        else -> false
      }
    }
    val result =
        DocumentationDbUpdater.downloadAndInstall(
            expectedSha256 = brSha,
            target = target,
            stagingDir = File(workDir, "staging"),
            candidates = { tag, name ->
              if (tag == DocumentationDbUpdater.RELEASE_TAG &&
                  name == DocumentationDbUpdater.ASSET_NAME) {
                requestedAsset = name
              }
              listOf("https://example.invalid/$tag/$name")
            },
            download = download,
        )
    assertEquals(DocumentationDbUpdater.ASSET_NAME, requestedAsset)
    assertFalse(requestedSidecar)
    assertTrue(result.installed)
    assertEquals(InstallStatus.INSTALLED, result.status)
    assertEquals("3.1.0", result.version)
    assertTrue(target.isFile)
    assertEquals("3.1.0", DocumentationDbInstaller.installedVersion(target))

    // Without a pinned sha, the .sha256 sidecar is downloaded and verified.
    val sidecarTarget = File(workDir, "updated-sidecar/documentation.db")
    requestedSidecar = false
    val sidecarResult =
        DocumentationDbUpdater.downloadAndInstall(
            pinnedSha256 = "",
            target = sidecarTarget,
            stagingDir = File(workDir, "staging-sidecar"),
            candidates = { tag, name -> listOf("https://example.invalid/$tag/$name") },
            download = download,
        )
    assertTrue(requestedSidecar)
    assertTrue(sidecarResult.installed)
    assertEquals(InstallStatus.INSTALLED, sidecarResult.status)
    assertEquals("3.1.0", sidecarResult.version)

    // A mismatching expected sha256 is rejected before decompression/install.
    val badTarget = File(workDir, "bad-sha/documentation.db")
    val badSha =
        DocumentationDbUpdater.downloadAndInstall(
            expectedSha256 = "0".repeat(64),
            target = badTarget,
            stagingDir = File(workDir, "staging-bad"),
            candidates = { tag, name -> listOf("https://example.invalid/$tag/$name") },
            download = download,
        )
    assertFalse(badSha.installed)
    assertEquals(InstallStatus.VERIFY_FAILED, badSha.status)
    assertFalse(badTarget.exists())

    // Download failure surfaces as failure and installs nothing.
    val failingTarget = File(workDir, "failed/documentation.db")
    val failed =
        DocumentationDbUpdater.downloadAndInstall(
            target = failingTarget,
            stagingDir = File(workDir, "staging2"),
            candidates = { _, _ -> listOf("https://example.invalid/x") },
            download = { _, _, _, _ -> false },
        )
    assertFalse(failed.installed)
    assertEquals(InstallStatus.DOWNLOAD_FAILED, failed.status)
    assertFalse(failingTarget.exists())
  }

  @Test
  fun compareVersionsAndSha256Helpers() {
    assertTrue(DocumentationDbInstaller.compareVersions("3.0.0", "2.9.9") > 0)
    assertEquals(0, DocumentationDbInstaller.compareVersions("3.0", "3.0.0"))
    assertTrue(DocumentationDbInstaller.compareVersions("1.0.0", "1.0.1") < 0)
    assertEquals(64, DocumentationDbInstaller.sha256Hex(seedFile).length)
  }
}
