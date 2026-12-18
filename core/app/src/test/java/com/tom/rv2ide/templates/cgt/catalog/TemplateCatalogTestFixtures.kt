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
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject

/** 测试用夹具：生成 ECDSA P-256 密钥对、签名目录、构建最小 `.cgt` 归档。 */
object TemplateCatalogTestFixtures {

  fun newKeyPair(): KeyPair =
      KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
          .generateKeyPair()

  fun publicKeyBase64(pair: KeyPair): String =
      Base64.getEncoder().encodeToString(pair.public.encoded)

  fun sign(
      canonical: ByteArray,
      privateKey: java.security.PrivateKey,
  ): String {
    val signer = Signature.getInstance("SHA256withECDSA")
    signer.initSign(privateKey)
    signer.update(canonical)
    return Base64.getEncoder().encodeToString(signer.sign())
  }

  /** 生成带签名的 catalog JSON。 */
  fun signedCatalogJson(
      pair: KeyPair,
      keyId: String = TemplateCatalogKeys.KEY_ID,
      entries: List<JSONObject> = listOf(entryJson()),
      updatedAt: String = "2026-12-18T00:00:00Z",
  ): String {
    val root =
        JSONObject().apply {
          put("schema", 1)
          put("updatedAt", updatedAt)
          put("keyId", keyId)
          put("templates", org.json.JSONArray(entries))
        }
    val canonical = TemplateCatalog.canonicalBytesForSignature(root.toString())
    root.put("signature", sign(canonical, pair.private))
    return root.toString()
  }

  fun entryJson(
      id: String = "demo",
      name: String = "Demo Template",
      version: String = "1.0.0",
      fileName: String = "demo-1.0.0.cgt",
      sha256: String = "a".repeat(64),
      size: Long = 1234,
      minAcsVersionCode: Int = 0,
  ): JSONObject =
      JSONObject().apply {
        put("id", id)
        put("name", name)
        put("description", "demo description")
        put("version", version)
        put("fileName", fileName)
        put("sha256", sha256)
        put("size", size)
        put("minFormat", 1)
        put("minAcsVersionCode", minAcsVersionCode)
        put("experimental", false)
        put("category", "android")
      }

  /** 写一个最小合法 `.cgt`（`templates.json` + 每个模板的 `template/template.json`）。 */
  fun writeCgt(
      file: File,
      templatePath: String = "Demo",
      templateName: String = "Demo Template",
      version: String = "1.0",
      extraEntries: Map<String, ByteArray> = emptyMap(),
      templatesJson: String = """{"templates": [{"path": "$templatePath"}]}""",
      includeTemplateJson: Boolean = true,
  ): File {
    file.parentFile?.mkdirs()
    ZipOutputStream(file.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("templates.json"))
      zip.write(templatesJson.toByteArray(Charsets.UTF_8))
      zip.closeEntry()
      if (includeTemplateJson) {
        zip.putNextEntry(ZipEntry("$templatePath/template/template.json"))
        zip.write(
            """{"name": "$templateName", "description": "test", "version": "$version"}"""
                .toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        zip.putNextEntry(ZipEntry("$templatePath/README.md"))
        zip.write("hello".toByteArray(Charsets.UTF_8))
        zip.closeEntry()
      }
      for ((name, bytes) in extraEntries) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
      }
    }
    return file
  }

  fun tempDir(prefix: String): File =
      java.nio.file.Files.createTempDirectory(prefix).toFile().apply { deleteOnExit() }
}
