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

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Exercises [ApkSigningBlock] against a synthetic APK container: an EOCD pointing at a central
 * directory preceded by an APK Signing Block carrying a v2 scheme with one fake certificate.
 */
class ApkSigningBlockTest {

  @get:Rule val temp = TemporaryFolder()

  private fun le16(v: Int) = byteArrayOf((v and 0xff).toByte(), ((v ushr 8) and 0xff).toByte())

  private fun le32(v: Int) =
      byteArrayOf(
          (v and 0xff).toByte(),
          ((v ushr 8) and 0xff).toByte(),
          ((v ushr 16) and 0xff).toByte(),
          ((v ushr 24) and 0xff).toByte(),
      )

  private fun le64(v: Long) =
      ByteArray(8) { i -> ((v ushr (8 * i)) and 0xff).toByte() }

  private fun lp(bytes: ByteArray): ByteArray =
      le32(bytes.size) + bytes

  private fun schemeValue(cert: ByteArray): ByteArray {
    val certs = lp(lp(cert))
    val signedData = lp(ByteArray(0)) + certs + lp(ByteArray(0))
    val signer = lp(signedData) + lp(ByteArray(0)) + lp(ByteArray(0))
    val signers = lp(signer)
    return lp(signers)
  }

  private fun buildApk(schemeId: Int, cert: ByteArray): File {
    val value = schemeValue(cert)
    val pair = le64((4 + value.size).toLong()) + le32(schemeId) + value
    val blockSize = pair.size + 8 + 16
    val block = le64(blockSize.toLong()) + pair + le64(blockSize.toLong()) + MAGIC

    val prefix = ByteArray(64) { 0x11 }
    val centralDir = ByteArray(16) { 0x22 }
    val cdOffset = prefix.size + block.size
    val eocd =
        le32(0x06054b50) +
            le16(0) +
            le16(0) +
            le16(0) +
            le16(0) +
            le32(centralDir.size) +
            le32(cdOffset) +
            le16(0)
    val out = ByteArrayOutputStream()
    out.write(prefix)
    out.write(block)
    out.write(centralDir)
    out.write(eocd)
    return temp.newFile().also { it.writeBytes(out.toByteArray()) }
  }

  private fun sha256(bytes: ByteArray): String =
      MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  @Test
  fun readsTheCertificateFromAV2SigningBlock() {
    val cert = ByteArray(120) { i -> (i * 7 + 3).toByte() }
    val apk = buildApk(0x7109871a, cert)

    assertEquals(sha256(cert), ApkSigningBlock.signingCertSha256(apk))
  }

  @Test
  fun readsTheCertificateFromAV3SigningBlock() {
    val cert = ByteArray(90) { i -> (i * 11 + 5).toByte() }
    val apk = buildApk(0xf05368c0.toInt(), cert)

    assertEquals(sha256(cert), ApkSigningBlock.signingCertSha256(apk))
  }

  @Test
  fun returnsNullWhenThereIsNoSigningBlock() {
    val plain = temp.newFile()
    plain.writeBytes(ByteArray(256) { 0x33 })
    assertNull(ApkSigningBlock.signingCertSha256(plain))
  }

  @Test
  fun returnsNullForANonApkFile() {
    val missing = File(temp.root, "does-not-exist.apk")
    assertNull(ApkSigningBlock.signingCertSha256(missing))
  }

  private companion object {
    val MAGIC = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)
  }
}
