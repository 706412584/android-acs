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

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.ZipFile
import org.json.JSONObject

/** `.cgt` 归档里一个模板的元数据（只解析，不执行 recipe）。 */
data class TemplateDescriptor(
    val path: String,
    val name: String,
    val version: String?,
    val description: String?,
)

/** [TemplatePackageVerifier.validateArchive] 的结果。 */
data class TemplateValidationReport(
    val collectionName: String?,
    val templates: List<TemplateDescriptor>,
    val totalUncompressedBytes: Long,
)

/**
 * 模板包与目录签名校验（06 阶段 3）。
 *
 * <p>安全边界：sha256/size 必填（防中间人/坏缓存）；签名为 ECDSA P-256；归档只解析元数据，
 * 不执行任何 recipe/代码；限制条目数（防 zip 炸弹）、单条目/总解压上限、路径穿越（`..`、
 * 绝对路径、控制字符）。
 */
object TemplatePackageVerifier {

  const val MAX_ENTRIES = 10_000
  const val MAX_ENTRY_BYTES = 100L * 1024 * 1024
  const val MAX_TOTAL_BYTES = 200L * 1024 * 1024

  /** CoGo 的 `CgtTemplateReader` 对 `template.json` 同样有 1 MiB 上限。 */
  const val MAX_JSON_BYTES = 1024 * 1024

  private const val TEMPLATES_JSON = "templates.json"

  /** 计算 [file] 的 SHA-256（小写十六进制）。 */
  @JvmStatic
  fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buffer = ByteArray(64 * 1024)
      while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        digest.update(buffer, 0, read)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  /**
   * 校验下载好的归档：大小与 sha256 必须都给出且匹配。
   */
  @JvmStatic
  fun verifyArchive(
      file: File,
      expectedSha256: String?,
      expectedSize: Long?,
  ): Result<Unit> =
      runCatching {
        require(file.isFile) { "Template archive '${file.name}' does not exist" }
        require(!expectedSha256.isNullOrBlank()) { "Template archive has no expected sha256" }
        require(expectedSize != null && expectedSize >= 0) {
          "Template archive has no expected size"
        }
        require(file.length() == expectedSize) {
          "Template archive size mismatch: expected $expectedSize, got ${file.length()}"
        }
        val actual = sha256Hex(file)
        require(actual.equals(expectedSha256, ignoreCase = true)) {
          "Template archive sha256 mismatch: expected $expectedSha256, got $actual"
        }
      }

  /**
   * 验证 [canonicalJson]（[TemplateCatalog.canonicalBytesForSignature] 的字节）的 Base64
   * ECDSA 签名。
   *
   * @param keyId 目录的 `keyId`；null 时仅当 [publicKeys] 只有一把钥匙可用。
   */
  @JvmStatic
  fun verifyCatalogSignature(
      canonicalJson: ByteArray,
      signatureBase64: String?,
      keyId: String? = null,
      publicKeys: Map<String, String> = TemplateCatalogKeys.PUBLIC_KEYS,
  ): Boolean {
    if (signatureBase64.isNullOrBlank()) return false
    val keyBase64 =
        when {
          keyId != null -> publicKeys[keyId] ?: return false
          publicKeys.size == 1 -> publicKeys.values.first()
          else -> return false
        }
    return try {
      val publicKey: PublicKey =
          KeyFactory.getInstance("EC")
              .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(keyBase64)))
      val verifier = Signature.getInstance("SHA256withECDSA")
      verifier.initVerify(publicKey)
      verifier.update(canonicalJson)
      verifier.verify(Base64.getDecoder().decode(signatureBase64))
    } catch (e: Exception) {
      false
    }
  }

  /**
   * 解析并校验 `.cgt` 归档（不执行 recipe）。
   *
   * @throws IllegalArgumentException 归档缺少元数据、路径不安全或超出大小上限
   */
  @JvmStatic
  fun validateArchive(
      file: File,
      maxEntryBytes: Long = MAX_ENTRY_BYTES,
      maxTotalBytes: Long = MAX_TOTAL_BYTES,
      maxEntries: Int = MAX_ENTRIES,
  ): Result<TemplateValidationReport> =
      runCatching {
        require(file.isFile) { "Template archive '${file.name}' does not exist" }
        ZipFile(file).use { zip ->
          val entries = zip.entries().toList()
          require(entries.isNotEmpty()) { "Template archive '${file.name}' is empty" }
          require(entries.size <= maxEntries) {
            "Template archive has ${entries.size} entries, above the limit of $maxEntries"
          }
          var total = 0L
          val names = HashSet<String>(entries.size * 2)
          for (entry in entries) {
            val name = entry.name
            require(isSafeEntryName(name)) { "Template archive contains an unsafe path '$name'" }
            require(entry.size <= maxEntryBytes) {
              "Template archive entry '$name' is ${entry.size} bytes, above the limit of $maxEntryBytes"
            }
            if (!entry.isDirectory) total += entry.size
            require(total <= maxTotalBytes) {
              "Template archive expands to more than $maxTotalBytes bytes"
            }
            names += name
          }
          val templatesEntry =
              zip.getEntry(TEMPLATES_JSON)
                  ?: throw IllegalArgumentException("Template archive is missing '$TEMPLATES_JSON'")
          val templatesJson = readCapped(zip.getInputStream(templatesEntry), TEMPLATES_JSON)
          val paths =
              try {
                val array = JSONObject(templatesJson).optJSONArray("templates")
                    ?: throw IllegalArgumentException("'$TEMPLATES_JSON' is missing 'templates'")
                (0 until array.length()).map { i ->
                  val item =
                      array.optJSONObject(i)
                          ?: throw IllegalArgumentException("'$TEMPLATES_JSON' entry #$i is not an object")
                  val path =
                      item.optString("path").takeIf { it.isNotBlank() }
                          ?: throw IllegalArgumentException("'$TEMPLATES_JSON' entry #$i is missing 'path'")
                  require(isSafeRelativePath(path)) {
                    "Template archive contains an unsafe template path '$path'"
                  }
                  path
                }
              } catch (e: IllegalArgumentException) {
                throw e
              } catch (e: Exception) {
                throw IllegalArgumentException("'$TEMPLATES_JSON' is not valid JSON", e)
              }
          require(paths.isNotEmpty()) { "Template archive declares no templates" }
          require(paths.size == paths.toSet().size) { "Template archive declares duplicate templates" }

          val descriptors = ArrayList<TemplateDescriptor>(paths.size)
          for (path in paths) {
            val templateJsonPath = "$path/template/template.json"
            val entry =
                zip.getEntry(templateJsonPath)
                    ?: throw IllegalArgumentException("Template '$path' is missing '$templateJsonPath'")
            val jsonText = readCapped(zip.getInputStream(entry), templateJsonPath)
            val obj =
                try {
                  JSONObject(jsonText)
                } catch (e: Exception) {
                  throw IllegalArgumentException("'$templateJsonPath' is not valid JSON", e)
                }
            val name =
                obj.optString("name").takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("'$templateJsonPath' is missing 'name'")
            descriptors +=
                TemplateDescriptor(
                    path = path,
                    name = name,
                    version = obj.optString("version").takeIf { it.isNotBlank() },
                    description = obj.optString("description").takeIf { it.isNotBlank() },
                )
          }
          TemplateValidationReport(
              collectionName = file.name.removeSuffix(".cgt").takeIf { it.isNotBlank() },
              templates = descriptors,
              totalUncompressedBytes = total,
          )
        }
      }

  /** 归档条目名：无绝对路径、无 `..` 段、无反斜杠、无控制字符。 */
  @JvmStatic
  fun isSafeEntryName(name: String): Boolean {
    if (name.isEmpty() || name.any { it.isISOControl() }) return false
    if (name.startsWith("/") || name.contains('\\')) return false
    val trimmed = name.removeSuffix("/")
    if (trimmed.isEmpty()) return false
    return trimmed.split('/').none { it.isEmpty() || it == "." || it == ".." }
  }

  /** 模板路径（相对归档根）：规则与 [isSafeEntryName] 相同且不能以 `/` 结尾。 */
  @JvmStatic
  fun isSafeRelativePath(path: String): Boolean = isSafeEntryName(path) && !path.endsWith("/")

  /** 目录项是否与当前 ACS 版本兼容（格式版本与最低 versionCode）。 */
  @JvmStatic
  fun isCompatible(entry: TemplateCatalogEntry, acsVersionCode: Int): Boolean =
      entry.minFormat <= TemplateCatalog.CURRENT_FORMAT &&
          entry.minAcsVersionCode <= acsVersionCode

  /**
   * 把用户/目录给的名字变成安全的归档基名（去掉路径部分与 `.cgt` 后缀）；非法返回 null。
   */
  @JvmStatic
  fun sanitizeBaseName(rawName: String): String? {
    val base = rawName.replace('\\', '/').substringAfterLast('/').trim()
    if (base.isEmpty()) return null
    val stripped =
        if (base.endsWith(".cgt", ignoreCase = true)) base.dropLast(4) else base
    if (stripped.isEmpty() || stripped == "." || stripped == "..") return null
    if (stripped.any { it.isISOControl() }) return null
    if (stripped.contains('/') || stripped.contains('\\')) return null
    if (!stripped.all { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }) return null
    return stripped
  }

  private fun readCapped(input: InputStream, name: String): String {
    val out = ByteArrayOutputStream()
    input.use { stream ->
      val buffer = ByteArray(16 * 1024)
      var total = 0
      while (true) {
        val read = stream.read(buffer)
        if (read <= 0) break
        total += read
        require(total.toLong() <= MAX_JSON_BYTES) {
          "'$name' is larger than $MAX_JSON_BYTES bytes"
        }
        out.write(buffer, 0, read)
      }
    }
    return out.toString(Charsets.UTF_8.name())
  }
}
