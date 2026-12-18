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

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateCatalogTest {

  @Test
  fun parsesValidCatalog() {
    val json =
        """
        {
          "schema": 1,
          "updatedAt": "2026-12-18T00:00:00Z",
          "templates": [
            {
              "id": "demo",
              "name": "Demo Template",
              "description": "desc",
              "version": "1.2.3",
              "fileName": "demo-1.2.3.cgt",
              "sha256": "AABBCCDDEEFF00112233445566778899AABBCCDDEEFF00112233445566778899",
              "size": 2048
            }
          ]
        }
        """.trimIndent()
    val catalog = TemplateCatalog.parse(json)
    assertEquals(1, catalog.schema)
    assertEquals("2026-12-18T00:00:00Z", catalog.updatedAt)
    assertNull(catalog.signature)
    assertFalse(catalog.fromCache)
    val entry = catalog.templates.single()
    assertEquals("demo", entry.id)
    assertEquals("Demo Template", entry.name)
    assertEquals("1.2.3", entry.version)
    assertEquals("demo-1.2.3.cgt", entry.fileName)
    assertEquals("aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899", entry.sha256)
    assertEquals(2048L, entry.size)
    assertEquals(1, entry.minFormat)
    assertEquals(0, entry.minAcsVersionCode)
    assertFalse(entry.experimental)
    assertEquals("android", entry.category)
  }

  @Test
  fun rejectsUnsupportedSchemaAndMissingFields() {
    assertThrows(IllegalArgumentException::class.java) {
      TemplateCatalog.parse("""{"schema": 2, "updatedAt": "x", "templates": []}""")
    }
    assertThrows(IllegalArgumentException::class.java) {
      TemplateCatalog.parse("""{"schema": 1, "templates": []}""")
    }
    assertThrows(IllegalArgumentException::class.java) {
      TemplateCatalog.parse("""{"schema": 1, "updatedAt": "x"}""")
    }
    assertThrows(IllegalArgumentException::class.java) { TemplateCatalog.parse("not json") }
  }

  @Test
  fun rejectsInvalidEntries() {
    fun catalogWith(entry: JSONObject): String =
        """{"schema":1,"updatedAt":"x","templates":[${entry}]}"""

    // Bad sha256
    assertThrows(IllegalArgumentException::class.java) {
      TemplateCatalog.parse(catalogWith(TemplateCatalogTestFixtures.entryJson(sha256 = "abc")))
    }
    // Unsafe fileName
    assertThrows(IllegalArgumentException::class.java) {
      TemplateCatalog.parse(
          catalogWith(TemplateCatalogTestFixtures.entryJson(fileName = "../evil.cgt")))
    }
    assertThrows(IllegalArgumentException::class.java) {
      TemplateCatalog.parse(
          catalogWith(TemplateCatalogTestFixtures.entryJson(fileName = "dir/evil.cgt")))
    }
    // Must be .cgt
    assertThrows(IllegalArgumentException::class.java) {
      TemplateCatalog.parse(
          catalogWith(TemplateCatalogTestFixtures.entryJson(fileName = "evil.zip")))
    }
    // Missing size / negative size
    assertThrows(IllegalArgumentException::class.java) {
      TemplateCatalog.parse(catalogWith(JSONObject().apply { put("id", "x") }))
    }
    assertThrows(IllegalArgumentException::class.java) {
      TemplateCatalog.parse(catalogWith(TemplateCatalogTestFixtures.entryJson(size = -1)))
    }
    // Duplicate ids
    assertThrows(IllegalArgumentException::class.java) {
      TemplateCatalog.parse(
          """{"schema":1,"updatedAt":"x","templates":[
            ${TemplateCatalogTestFixtures.entryJson(id = "dup")},
            ${TemplateCatalogTestFixtures.entryJson(id = "dup")}
          ]}""")
    }
  }

  @Test
  fun canonicalJsonSortsKeysAndStripsWhitespace() {
    val a = """{"b": 1, "a": {"z": true, "y": [2, "x"]}}"""
    val b = """{"a":{"y":[2,"x"],"z":true},"b":1}"""
    assertEquals("""{"a":{"y":[2,"x"],"z":true},"b":1}""", TemplateCatalog.canonicalize(JSONObject(a)))
    assertEquals(TemplateCatalog.canonicalize(JSONObject(a)), TemplateCatalog.canonicalize(JSONObject(b)))
  }

  @Test
  fun signatureVerificationAcceptsValidSignatureAndRejectsTampering() {
    val pair = TemplateCatalogTestFixtures.newKeyPair()
    val publicKeys = mapOf("test-key" to TemplateCatalogTestFixtures.publicKeyBase64(pair))
    val json = TemplateCatalogTestFixtures.signedCatalogJson(pair, keyId = "test-key")
    val catalog = TemplateCatalog.parse(json)
    assertEquals("test-key", catalog.keyId)

    val canonical = TemplateCatalog.canonicalBytesForSignature(json)
    assertTrue(
        TemplatePackageVerifier.verifyCatalogSignature(
            canonical, catalog.signature, catalog.keyId, publicKeys))

    // Tamper: change a field after signing
    val tampered = json.replace("Demo Template", "Evil Template")
    val tamperedCanonical = TemplateCatalog.canonicalBytesForSignature(tampered)
    assertFalse(
        TemplatePackageVerifier.verifyCatalogSignature(
            tamperedCanonical, catalog.signature, catalog.keyId, publicKeys))

    // Wrong key id / missing signature / garbage signature
    assertFalse(
        TemplatePackageVerifier.verifyCatalogSignature(
            canonical, catalog.signature, "other-key", publicKeys))
    assertFalse(
        TemplatePackageVerifier.verifyCatalogSignature(canonical, null, catalog.keyId, publicKeys))
    assertFalse(
        TemplatePackageVerifier.verifyCatalogSignature(
            canonical, "not-base64!!", catalog.keyId, publicKeys))
  }
}
