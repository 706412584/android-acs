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

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * 02 Quick Build：进程内解析 APK Signing Block（v2 / v3），取签名证书 DER 并算 SHA-256。
 *
 * <p>为什么不用 `PackageManager.getPackageArchiveInfo`：它在 system_server 进程里解析文件，
 * 读不到应用私有目录（Quick Build 构建产物在 `no_backup/gradle-build/...` 下，属 app_data_file），
 * 实测在 Android 10 上返回 null。签名比较必须与已安装包的 `signingInfo` 摘要一致
 * （即证书 DER 的 SHA-256），因此这里按 APK Signature Scheme v2/v3 规范在进程内解析。
 *
 * <p>布局参考 https://source.android.com/docs/security/features/apksigning/v2：
 * ```
 * APK Signing Block:
 *   uint64 size-of-block
 *   pair*: uint64 len, uint32 id, value[len-4]
 *   uint64 size-of-block
 *   magic "APK Sig Block 42" (16 bytes)
 * v2 value (id 0x7109871a): lp(signers) -> lp(signer)*
 * signer: lp(signed data), lp(signatures), lp(public key)
 * signed data: lp(digests), lp(certificates), lp(additional attributes)
 * certificates: lp(cert DER)*
 * ```
 * v3（id 0xf05368c0）的 signer 只是在 signed data 之后多了 minSdk/maxSdk 两个 uint32，
 * 第一个字段仍是长度前缀的 signed data，所以同一解析路径适用。
 */
internal object ApkSigningBlock {
  private val MAGIC = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)
  private const val V2_SCHEME_ID: Int = 0x7109871a
  private const val V3_SCHEME_ID: Int = 0xf05368c0.toInt()
  private const val EOCD_SIGNATURE = 0x06054b50
  private const val EOCD_MIN_SIZE = 22
  private const val EOCD_MAX_COMMENT = 0xffff

  /** SHA-256 (lowercase hex) of the APK's signing cert, or null when no v2/v3 block is readable. */
  fun signingCertSha256(apk: File): String? {
    if (!apk.isFile) return null
    return runCatching {
      RandomAccessFile(apk, "r").use { raf ->
        val block = readSigningBlock(raf) ?: return@use null
        val cert =
            firstCertificate(block, V2_SCHEME_ID)
                ?: firstCertificate(block, V3_SCHEME_ID)
                ?: return@use null
        sha256Hex(cert)
      }
    }.getOrNull()
  }

  private fun readSigningBlock(raf: RandomAccessFile): ByteArray? {
    val fileLength = raf.length()
    val tailSize =
        minOf(EOCD_MAX_COMMENT.toLong() + EOCD_MIN_SIZE, fileLength).toInt()
    if (tailSize < EOCD_MIN_SIZE) return null
    val tail = ByteArray(tailSize)
    raf.seek(fileLength - tailSize)
    raf.readFully(tail)

    var eocd = -1
    for (i in tailSize - EOCD_MIN_SIZE downTo 0) {
      if (le32(tail, i) == EOCD_SIGNATURE) {
        val commentLength = le16(tail, i + 20)
        if (i + EOCD_MIN_SIZE + commentLength == tailSize) {
          eocd = i
          break
        }
      }
    }
    if (eocd < 0) return null

    val centralDirOffset = le32(tail, eocd + 16).toLong() and 0xffffffffL
    if (centralDirOffset < 32 || centralDirOffset > fileLength) return null

    val footer = ByteArray(24)
    raf.seek(centralDirOffset - 24)
    raf.readFully(footer)
    if (!footer.copyOfRange(8, 24).contentEquals(MAGIC)) return null
    val blockSize = le64(footer, 0)
    if (blockSize < 24 || blockSize > centralDirOffset - 8) return null

    val total = (blockSize + 8).toInt()
    val block = ByteArray(total)
    raf.seek(centralDirOffset - total)
    raf.readFully(block)
    if (le64(block, 0) != blockSize) return null
    return block
  }

  private fun firstCertificate(
      block: ByteArray,
      schemeId: Int,
  ): ByteArray? {
    var pos = 8
    // The trailing 24 bytes are the repeated uint64 size + 16-byte magic.
    val end = block.size - 24
    while (pos + 12 <= end) {
      val pairLen = le64(block, pos)
      if (pairLen < 4 || pairLen > (end - pos - 8)) return null
      val id = le32(block, pos + 8)
      val valueStart = pos + 12
      val valueLen = (pairLen - 4).toInt()
      if (id == schemeId) {
        return parseSchemeValue(block, valueStart, valueLen)
      }
      pos = valueStart + valueLen
    }
    return null
  }

  private fun parseSchemeValue(
      data: ByteArray,
      start: Int,
      length: Int,
  ): ByteArray? {
    val end = start + length
    var p = start
    if (p + 4 > end) return null
    val signersLen = le32(data, p).toLong() and 0xffffffffL
    p += 4
    if (signersLen <= 0 || p + signersLen > end) return null

    // First signer: lp(signer); inside it the first field is lp(signed data) for both v2/v3.
    if (p + 4 > end) return null
    val signerLen = le32(data, p).toLong() and 0xffffffffL
    p += 4
    if (signerLen <= 0 || p + signerLen > end) return null
    val signerEnd = p + signerLen.toInt()
    if (p + 4 > signerEnd) return null
    val signedDataLen = le32(data, p).toLong() and 0xffffffffL
    p += 4
    if (signedDataLen <= 0 || p + signedDataLen > signerEnd) return null
    val signedEnd = p + signedDataLen.toInt()

    // signed data: lp(digests), lp(certificates), lp(additional attributes)
    if (p + 4 > signedEnd) return null
    val digestsLen = le32(data, p).toLong() and 0xffffffffL
    p += 4 + digestsLen.toInt()
    if (p + 4 > signedEnd) return null
    val certsLen = le32(data, p).toLong() and 0xffffffffL
    p += 4
    if (certsLen < 4 || p + certsLen > signedEnd) return null
    val certLen = le32(data, p).toLong() and 0xffffffffL
    p += 4
    if (certLen <= 0 || p + certLen > signedEnd) return null
    return data.copyOfRange(p, p + certLen.toInt())
  }

  private fun sha256Hex(bytes: ByteArray): String =
      MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private fun le16(
      b: ByteArray,
      off: Int,
  ): Int = (b[off].toInt() and 0xff) or ((b[off + 1].toInt() and 0xff) shl 8)

  private fun le32(
      b: ByteArray,
      off: Int,
  ): Int =
      (b[off].toInt() and 0xff) or
          ((b[off + 1].toInt() and 0xff) shl 8) or
          ((b[off + 2].toInt() and 0xff) shl 16) or
          ((b[off + 3].toInt() and 0xff) shl 24)

  private fun le64(
      b: ByteArray,
      off: Int,
  ): Long {
    var result = 0L
    for (i in 0 until 8) {
      result = result or ((b[off + i].toLong() and 0xff) shl (8 * i))
    }
    return result
  }
}
