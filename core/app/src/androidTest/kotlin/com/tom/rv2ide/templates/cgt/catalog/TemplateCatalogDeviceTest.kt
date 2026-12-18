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

package com.tom.rv2ide.templates.cgt.catalog

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 06 阶段 3 的设备端验证（真实 Android Conscrypt EC / 文件系统 / zip）。
 */
@RunWith(AndroidJUnit4::class)
class TemplateCatalogDeviceTest {

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val workDir: File by lazy {
    File(context.cacheDir, "tpl-catalog-device-test").apply {
      deleteRecursively()
      mkdirs()
    }
  }

  @Test
  fun catalogSignatureVerifiesOnDevice() {
    val pair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
    val publicKeys = mapOf("device-key" to Base64.getEncoder().encodeToString(pair.public.encoded))
    val root =
        JSONObject().apply {
          put("schema", 1)
          put("updatedAt", "2026-12-18T00:00:00Z")
          put("keyId", "device-key")
          put(
              "templates",
              JSONArray().put(
                  JSONObject().apply {
                    put("id", "demo")
                    put("name", "Demo")
                    put("description", "d")
                    put("version", "1.0.0")
                    put("fileName", "demo.cgt")
                    put("sha256", "a".repeat(64))
                    put("size", 10)
                  }))
        }
    val canonical = TemplateCatalog.canonicalBytesForSignature(root.toString())
    val signer = Signature.getInstance("SHA256withECDSA")
    signer.initSign(pair.private)
    signer.update(canonical)
    val signature = Base64.getEncoder().encodeToString(signer.sign())

    assertTrue(TemplatePackageVerifier.verifyCatalogSignature(canonical, signature, "device-key", publicKeys))
    assertFalse(
        TemplatePackageVerifier.verifyCatalogSignature(
            canonical + " ".toByteArray(), signature, "device-key", publicKeys))
    assertFalse(
        TemplatePackageVerifier.verifyCatalogSignature(canonical, signature, "other", publicKeys))
  }

  @Test
  fun archiveValidationAndSha256WorkOnDevice() {
    val cgt = File(workDir, "Demo.cgt")
    ZipOutputStream(cgt.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("templates.json"))
      zip.write("""{"templates": [{"path": "Demo"}]}""".toByteArray())
      zip.closeEntry()
      zip.putNextEntry(ZipEntry("Demo/template/template.json"))
      zip.write("""{"name": "Demo Template", "version": "1.2"}""".toByteArray())
      zip.closeEntry()
    }
    val report = TemplatePackageVerifier.validateArchive(cgt).getOrThrow()
    assertEquals("Demo Template", report.templates.single().name)
    assertEquals("1.2", report.templates.single().version)
    val sha = TemplatePackageVerifier.sha256Hex(cgt)
    assertTrue(TemplatePackageVerifier.verifyArchive(cgt, sha, cgt.length()).isSuccess)
    assertTrue(
        TemplatePackageVerifier.verifyArchive(cgt, "0".repeat(64), cgt.length()).isFailure)

    val traversal = File(workDir, "Traversal.cgt")
    ZipOutputStream(traversal.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("templates.json"))
      zip.write("""{"templates": [{"path": "../evil"}]}""".toByteArray())
      zip.closeEntry()
    }
    assertTrue(TemplatePackageVerifier.validateArchive(traversal).isFailure)
  }

  @Test
  fun installerInstallsOverwritesAndUninstallsOnDevice() {
    val templates = File(workDir, "templates")
    val cgt = File(workDir, "Demo.cgt")
    ZipOutputStream(cgt.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("templates.json"))
      zip.write("""{"templates": [{"path": "Demo"}]}""".toByteArray())
      zip.closeEntry()
      zip.putNextEntry(ZipEntry("Demo/template/template.json"))
      zip.write("""{"name": "Demo Template", "version": "1.0"}""".toByteArray())
      zip.closeEntry()
    }
    var reloads = 0
    val installed =
        TemplateInstaller.install(cgt, "Demo.cgt", templates, overwrite = false) { reloads++ }
            .getOrThrow()
    assertEquals("Demo.cgt", installed.name)
    assertEquals("1.0", TemplateInstaller.installedVersion(installed))
    assertTrue(TemplateInstaller.install(cgt, "Demo", templates, overwrite = false) {}.isFailure)
    assertTrue(TemplateInstaller.install(cgt, "Demo", templates, overwrite = true) { reloads++ }.isSuccess)
    assertEquals(2, reloads)
    assertTrue(TemplateInstaller.install(cgt, "core", templates) {}.isFailure)
    assertTrue(TemplateInstaller.uninstall(installed) { reloads++ }.isSuccess)
    assertFalse(installed.exists())
    assertEquals(3, reloads)
  }

  @Test
  fun catalogClientFetchesCachesAndFallsBackOfflineOnDevice() {
    val pair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
    val publicKeys = mapOf("k" to Base64.getEncoder().encodeToString(pair.public.encoded))
    val root =
        JSONObject().apply {
          put("schema", 1)
          put("updatedAt", "2026-12-18T00:00:00Z")
          put("keyId", "k")
          put("templates", JSONArray().put(TemplateCatalogTestDeviceFixtures.entry()))
        }
    val canonical = TemplateCatalog.canonicalBytesForSignature(root.toString())
    val signer = Signature.getInstance("SHA256withECDSA")
    signer.initSign(pair.private)
    signer.update(canonical)
    root.put("signature", Base64.getEncoder().encodeToString(signer.sign()))
    val catalogJson = root.toString()

    var fail = false
    var calls = 0
    val client =
        TemplateCatalogClient(
            cacheDir = File(workDir, "cache"),
            stagingDir = File(workDir, "staging"),
            candidateProvider = { tag, name -> listOf("https://example.invalid/$tag/$name") },
            downloader = { _, dest, _, _ ->
              calls++
              if (fail) {
                false
              } else {
                dest.writeText(catalogJson)
                true
              }
            },
            publicKeys = publicKeys,
            acsVersionCode = 100,
        )
    val fetched = client.fetchCatalog().getOrThrow()
    assertFalse(fetched.fromCache)
    assertEquals("demo", fetched.templates.single().id)
    val cached = client.fetchCatalog().getOrThrow()
    assertTrue(cached.fromCache)
    assertEquals(1, calls)
    fail = true
    val offline = client.fetchCatalog(forceRefresh = true).getOrThrow()
    assertTrue(offline.fromCache)
    assertEquals(2, calls)
  }

  private object TemplateCatalogTestDeviceFixtures {
    fun entry(): JSONObject =
        JSONObject().apply {
          put("id", "demo")
          put("name", "Demo")
          put("description", "d")
          put("version", "1.0.0")
          put("fileName", "demo.cgt")
          put("sha256", "a".repeat(64))
          put("size", 10)
        }
  }
}
