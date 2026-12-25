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
import com.google.common.truth.Truth.assertThat
import com.tom.rv2ide.documentation.DocumentationDbInstaller.InstallStatus
import java.io.File
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 04 Phase 3: update orchestration for the `.br` content package and its `.sha256` sidecar, plus
 * the status classification the Help center shows. The real brotli decoder needs Android's
 * native library, so [DocumentationDbUpdater.installDownloadedPackage] takes the decompression
 * step as a seam; the `.br` download and verify path (including failures) is exercised without
 * native code.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28], application = android.app.Application::class)
class DocumentationDbUpdaterTest {

  @get:Rule val temp = TemporaryFolder()

  private lateinit var workDir: File
  private lateinit var packageDb: File
  private lateinit var compressed: File
  private lateinit var sha: String

  @Before
  fun setUp() {
    workDir = temp.newFolder("docdb-update")
    packageDb = createDatabase(File(workDir, "package.db"), major = 3, minor = 0, patch = 0)
    compressed = File(workDir, "documentation.db.br")
    compressed.writeBytes("pretend-brotli-package".toByteArray())
    sha = DocumentationDbInstaller.sha256Hex(compressed)
  }

  @Test
  fun parseSha256SidecarAcceptsSha256SumLinesOnly() {
    assertThat(DocumentationDbUpdater.parseSha256Sidecar("$sha  documentation.db.br\n")).isEqualTo(sha)
    assertThat(DocumentationDbUpdater.parseSha256Sidecar("  ${sha.uppercase()}\tdocumentation.db.br  "))
        .isEqualTo(sha)
    assertThat(DocumentationDbUpdater.parseSha256Sidecar("abc123  documentation.db.br")).isNull()
    assertThat(DocumentationDbUpdater.parseSha256Sidecar("z".repeat(64) + "  documentation.db.br"))
        .isNull()
    assertThat(DocumentationDbUpdater.parseSha256Sidecar("")).isNull()
  }

  @Test
  fun installDownloadedPackageVerifiesShaDecompressesAndInstalls() {
    val target = File(workDir, "installed/documentation.db")
    var decompressions = 0

    val result =
        DocumentationDbUpdater.installDownloadedPackage(compressed, target, sha) { _, out ->
          decompressions++
          packageDb.copyTo(out, overwrite = true)
          true
        }

    assertThat(result.installed).isTrue()
    assertThat(result.status).isEqualTo(InstallStatus.INSTALLED)
    assertThat(result.version).isEqualTo("3.0.0")
    assertThat(decompressions).isEqualTo(1)
    assertThat(target.isFile).isTrue()
    assertThat(DocumentationDbInstaller.installedVersion(target)).isEqualTo("3.0.0")
    // The temporary decompressed copy is cleaned up.
    assertThat(File(workDir, "${compressed.name}.db").exists()).isFalse()
  }

  @Test
  fun installDownloadedPackageRejectsMismatchAndDecompressFailure() {
    val target = File(workDir, "installed/documentation.db")
    var decompressions = 0

    val mismatch =
        DocumentationDbUpdater.installDownloadedPackage(compressed, target, "0".repeat(64)) { _, _ ->
          decompressions++
          true
        }
    assertThat(mismatch.installed).isFalse()
    assertThat(mismatch.status).isEqualTo(InstallStatus.VERIFY_FAILED)
    assertThat(mismatch.message).isEqualTo("sha256 mismatch")
    assertThat(decompressions).isEqualTo(0)
    assertThat(target.exists()).isFalse()

    val broken =
        DocumentationDbUpdater.installDownloadedPackage(compressed, target, sha) { _, _ -> false }
    assertThat(broken.installed).isFalse()
    assertThat(broken.status).isEqualTo(InstallStatus.VERIFY_FAILED)
    assertThat(broken.message).contains("decompress")
    assertThat(target.exists()).isFalse()
  }

  @Test
  fun installDownloadedPackageReportsUpToDateWithoutReplacingInstalled() {
    val target = File(workDir, "installed/documentation.db")
    val decompress: (File, File) -> Boolean = { _, out ->
      packageDb.copyTo(out, overwrite = true)
      true
    }
    assertThat(DocumentationDbUpdater.installDownloadedPackage(compressed, target, sha, decompress).installed)
        .isTrue()
    val before = target.readBytes()

    val again = DocumentationDbUpdater.installDownloadedPackage(compressed, target, sha, decompress)
    assertThat(again.installed).isFalse()
    assertThat(again.status).isEqualTo(InstallStatus.UP_TO_DATE)
    assertThat(again.version).isEqualTo("3.0.0")
    assertThat(target.readBytes()).isEqualTo(before)
  }

  @Test
  fun downloadAndInstallFailsGracefullyWithoutMirrorsOrDownload() {
    val target = File(workDir, "installed/documentation.db")
    val staging = File(workDir, "staging")

    val noMirrors =
        DocumentationDbUpdater.downloadAndInstall(
            target = target,
            stagingDir = staging,
            candidates = { _, _ -> emptyList() },
        )
    assertThat(noMirrors.installed).isFalse()
    assertThat(noMirrors.status).isEqualTo(InstallStatus.DOWNLOAD_FAILED)
    assertThat(noMirrors.message).contains("mirrors")
    assertThat(target.exists()).isFalse()

    val downloadFailed =
        DocumentationDbUpdater.downloadAndInstall(
            target = target,
            stagingDir = staging,
            candidates = { _, _ -> listOf("https://example.invalid/docdb") },
            download = { _, _, _, _ -> false },
        )
    assertThat(downloadFailed.installed).isFalse()
    assertThat(downloadFailed.status).isEqualTo(InstallStatus.DOWNLOAD_FAILED)
    assertThat(downloadFailed.message).isEqualTo("Download failed")
    assertThat(target.exists()).isFalse()
    assertThat(staging.listFiles().orEmpty()).isEmpty()
  }

  @Test
  fun downloadAndInstallRequiresShaBeforeDecompressing() {
    val target = File(workDir, "installed/documentation.db")
    val staging = File(workDir, "staging")
    var requestedSidecar = false

    // No expected sha and no pinned sha, and the .sha256 sidecar is missing on the mirrors.
    val noSha =
        DocumentationDbUpdater.downloadAndInstall(
            pinnedSha256 = "",
            target = target,
            stagingDir = staging,
            candidates = { _, name -> listOf("https://example.invalid/$name") },
            download = { _, dest, _, _ ->
              if (dest.name.endsWith(".sha256.download")) {
                requestedSidecar = true
                false
              } else {
                compressed.copyTo(dest, overwrite = true)
                true
              }
            },
        )
    assertThat(requestedSidecar).isTrue()
    assertThat(noSha.installed).isFalse()
    assertThat(noSha.status).isEqualTo(InstallStatus.VERIFY_FAILED)
    assertThat(noSha.message).isEqualTo("sha256 unavailable")
    assertThat(target.exists()).isFalse()

    // A pinned/expected sha that does not match is rejected before decompression.
    val mismatch =
        DocumentationDbUpdater.downloadAndInstall(
            expectedSha256 = "0".repeat(64),
            target = target,
            stagingDir = staging,
            candidates = { _, name -> listOf("https://example.invalid/$name") },
            download = { _, dest, _, _ ->
              compressed.copyTo(dest, overwrite = true)
              true
            },
        )
    assertThat(mismatch.installed).isFalse()
    assertThat(mismatch.status).isEqualTo(InstallStatus.VERIFY_FAILED)
    assertThat(mismatch.message).isEqualTo("sha256 mismatch")
    assertThat(target.exists()).isFalse()
  }

  @Test
  fun sidecarShaMismatchIsRejected() {
    val target = File(workDir, "installed/documentation.db")
    val staging = File(workDir, "staging")

    val result =
        DocumentationDbUpdater.downloadAndInstall(
            pinnedSha256 = "",
            target = target,
            stagingDir = staging,
            candidates = { _, name -> listOf("https://example.invalid/$name") },
            download = { _, dest, _, _ ->
              if (dest.name.endsWith(".sha256.download")) {
                dest.writeText("0".repeat(64) + "  documentation.db.br\n")
              } else {
                compressed.copyTo(dest, overwrite = true)
              }
              true
            },
        )

    assertThat(result.installed).isFalse()
    assertThat(result.status).isEqualTo(InstallStatus.VERIFY_FAILED)
    assertThat(result.message).isEqualTo("sha256 mismatch")
    assertThat(target.exists()).isFalse()
    assertThat(staging.listFiles().orEmpty()).isEmpty()
  }

  @Test
  fun unparseableOrOversizedSidecarIsRejected() {
    val target = File(workDir, "installed/documentation.db")
    val staging = File(workDir, "staging")

    for (sidecarText in listOf("not a sha256 sidecar\n", "a".repeat(5000))) {
      val result =
          DocumentationDbUpdater.downloadAndInstall(
              pinnedSha256 = "",
              target = target,
              stagingDir = staging,
              candidates = { _, name -> listOf("https://example.invalid/$name") },
              download = { _, dest, _, _ ->
                if (dest.name.endsWith(".sha256.download")) {
                  dest.writeText(sidecarText)
                } else {
                  compressed.copyTo(dest, overwrite = true)
                }
                true
              },
          )
      assertThat(result.installed).isFalse()
      assertThat(result.status).isEqualTo(InstallStatus.VERIFY_FAILED)
      assertThat(result.message).isEqualTo("sha256 unavailable")
      assertThat(target.exists()).isFalse()
      assertThat(staging.listFiles().orEmpty()).isEmpty()
    }
  }

  @Test
  fun pinnedShaIsWellFormed() {
    assertThat(DocumentationDbUpdater.PINNED_SHA256).matches("[0-9a-f]{64}")
  }

  private fun createDatabase(
      file: File,
      major: Int,
      minor: Int,
      patch: Int,
  ): File {
    file.parentFile?.mkdirs()
    SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
      db.execSQL(
          "CREATE TABLE DocumentationDatabaseVersion (" +
              "major INTEGER NOT NULL, minor INTEGER NOT NULL, patch INTEGER NOT NULL, " +
              "who TEXT, comment TEXT, changeTime INTEGER NOT NULL)")
      db.execSQL(
          "INSERT INTO DocumentationDatabaseVersion VALUES (?, ?, ?, 'test', '', 1)",
          arrayOf(major, minor, patch))
      db.execSQL(
          "CREATE TABLE LastChange (documentationSet TEXT NOT NULL, changeTime INTEGER NOT NULL, who TEXT)")
      db.execSQL("INSERT INTO LastChange VALUES ('wholedb', 1000, 'test')")
    }
    return file
  }
}
