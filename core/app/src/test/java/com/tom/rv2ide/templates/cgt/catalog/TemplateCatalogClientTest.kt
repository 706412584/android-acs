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

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateCatalogClientTest {

  private val pair = TemplateCatalogTestFixtures.newKeyPair()
  private val publicKeys = mapOf("test-key" to TemplateCatalogTestFixtures.publicKeyBase64(pair))

  private class FakeNet(
      val catalogJson: String,
      val templateBytes: ByteArray? = null,
      var fail: Boolean = false,
  ) {
    var calls = 0
    val requestedTags = mutableListOf<Pair<String, String>>()

    fun candidateProvider(tag: String, fileName: String): List<String> {
      requestedTags += tag to fileName
      return listOf("https://example.invalid/$tag/$fileName")
    }

    fun downloader(
        urls: List<String>,
        dest: File,
        label: String,
        onOutput: (String) -> Unit,
    ): Boolean {
      calls++
      if (fail) return false
      return when {
        dest.name.startsWith("catalog.json") -> {
          dest.writeText(catalogJson)
          true
        }
        templateBytes != null -> {
          dest.writeBytes(templateBytes)
          true
        }
        else -> false
      }
    }
  }

  private fun client(
      dir: File,
      net: FakeNet,
      requireSignature: Boolean = true,
      acsVersionCode: Int = 100,
      now: () -> Long = { System.currentTimeMillis() },
  ) =
      TemplateCatalogClient(
          cacheDir = File(dir, "cache"),
          stagingDir = File(dir, "staging"),
          candidateProvider = net::candidateProvider,
          downloader = net::downloader,
          publicKeys = publicKeys,
          requireSignature = requireSignature,
          acsVersionCode = acsVersionCode,
          now = now,
      )

  private fun catalogJson(entry: JSONObject): String =
      TemplateCatalogTestFixtures.signedCatalogJson(pair, keyId = "test-key", entries = listOf(entry))

  @Test
  fun fetchesCatalogFromNetworkAndCachesIt() {
    val dir = TemplateCatalogTestFixtures.tempDir("tpl-client")
    val net = FakeNet(catalogJson(TemplateCatalogTestFixtures.entryJson()))
    val client = client(dir, net)

    val catalog = client.fetchCatalog().getOrThrow()
    assertFalse(catalog.fromCache)
    assertEquals("demo", catalog.templates.single().id)
    assertEquals(1, net.calls)
    assertEquals("templates-v1" to "catalog.json", net.requestedTags.single())
    assertTrue(File(dir, "cache/catalog.json").isFile)

    // Fresh cache is reused without touching the network.
    val cached = client.fetchCatalog().getOrThrow()
    assertTrue(cached.fromCache)
    assertEquals(1, net.calls)
  }

  @Test
  fun fallsBackToCacheWhenNetworkFails() {
    val dir = TemplateCatalogTestFixtures.tempDir("tpl-client")
    val net = FakeNet(catalogJson(TemplateCatalogTestFixtures.entryJson()))
    val client = client(dir, net)
    client.fetchCatalog().getOrThrow()

    net.fail = true
    val offline = client.fetchCatalog(forceRefresh = true).getOrThrow()
    assertTrue(offline.fromCache)
    assertEquals("demo", offline.templates.single().id)
    assertEquals(2, net.calls)
  }

  @Test
  fun failsWhenOfflineAndNoCache() {
    val dir = TemplateCatalogTestFixtures.tempDir("tpl-client")
    val net = FakeNet(catalogJson(TemplateCatalogTestFixtures.entryJson()), fail = true)
    val client = client(dir, net)
    assertTrue(client.fetchCatalog().isFailure)
  }

  @Test
  fun rejectsUnsignedOrTamperedCatalog() {
    val dir = TemplateCatalogTestFixtures.tempDir("tpl-client")
    val unsigned = """{"schema":1,"updatedAt":"x","templates":[]}"""
    val net = FakeNet(unsigned)
    val client = client(dir, net)
    assertTrue(client.fetchCatalog().isFailure)
    assertFalse(File(dir, "cache/catalog.json").exists())

    // Tampered after signing
    val signed = catalogJson(TemplateCatalogTestFixtures.entryJson())
    val tampered = signed.replace("Demo Template", "Evil Template")
    val net2 = FakeNet(tampered)
    assertTrue(client(dir, net2).fetchCatalog().isFailure)
  }

  @Test
  fun downloadsAndVerifiesTemplate() {
    val dir = TemplateCatalogTestFixtures.tempDir("tpl-client")
    val cgt = TemplateCatalogTestFixtures.writeCgt(File(dir, "demo-1.0.0.cgt"))
    val bytes = cgt.readBytes()
    val entry =
        TemplateCatalogEntry(
            id = "demo",
            name = "Demo",
            description = "",
            version = "1.0.0",
            fileName = "demo-1.0.0.cgt",
            sha256 = TemplatePackageVerifier.sha256Hex(cgt),
            size = cgt.length(),
        )
    val net = FakeNet(catalogJson(JSONObject()), templateBytes = bytes)
    val client = client(dir, net)
    val dest = File(dir, "out/demo-1.0.0.cgt")
    val progress = mutableListOf<Pair<Long, Long>>()

    val result = client.downloadTemplate(entry, dest) { done, total -> progress += done to total }
    assertTrue(result.isSuccess)
    assertTrue(dest.isFile)
    assertEquals(bytes.size.toLong(), dest.length())
    assertEquals(0L to entry.size, progress.first())
    assertEquals(entry.size to entry.size, progress.last())
    assertEquals("templates-v1" to "demo-1.0.0.cgt", net.requestedTags.last())

    // Wrong sha256 rejects and leaves no dest behind.
    val badDest = File(dir, "out/bad.cgt")
    val bad =
        client
            .downloadTemplate(entry.copy(sha256 = "0".repeat(64)), badDest)
    assertTrue(bad.isFailure)
    assertFalse(badDest.exists())

    // Incompatible entry is rejected before any download.
    val callsBefore = net.calls
    val incompatible =
        client.downloadTemplate(entry.copy(minAcsVersionCode = 999), File(dir, "out/inc.cgt"))
    assertTrue(incompatible.isFailure)
    assertEquals(callsBefore, net.calls)
  }
}
