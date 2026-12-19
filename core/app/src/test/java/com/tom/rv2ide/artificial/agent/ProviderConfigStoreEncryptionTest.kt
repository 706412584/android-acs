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
package com.tom.rv2ide.artificial.agent

import android.app.Application
import android.content.Context
import com.tom.rv2ide.ai.protocol.ModelProtocolType
import org.appdevforall.codeonthego.plugins.security.KeystoreSecretStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.security.GeneralSecurityException
import java.util.Base64

/** 服务商密钥加密落盘、旧明文自动迁移、Keystore 四态与保存失败保护。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ProviderConfigStoreEncryptionTest {
  private val context: Context = RuntimeEnvironment.getApplication()

  private val dir: File
    get() = File(File(context.filesDir, "ai"), "providers.json")

  private fun writeProvidersJson(text: String) {
    dir.parentFile?.mkdirs()
    dir.writeText(text)
  }

  @Before
  fun setUp() {
    // 避免 load() 在文件缺失时走旧偏好迁移（生产环境由 BaseApplication 初始化偏好，单测没有）。
    writeProvidersJson("[]")
  }

  private fun multiKeyConfig() =
    ProviderConfig(
      "p1",
      "Provider One",
      ModelProtocolType.OPENAI_COMPATIBLE,
      "https://api.example.com/v1",
      listOf(
        ProviderKey("k1", "sk-alpha", "work", true),
        ProviderKey("k2", "sk-beta", "backup", true),
      ),
      "k2",
      true,
      listOf(401, 429),
      "",
      "",
      arrayOf("model-main", "", "", ""),
    )

  @Test
  fun aliasIsStableAndProviderScoped() {
    assertEquals("acs_ai_provider_deepseek_v1", ProviderConfigStore.aliasFor("deepseek"))
  }

  @Test
  fun saveEncryptsBothMirrorAndKeyListThenReloads() {
    val store = ProviderConfigStore(context) { FakeCipher() }
    val original = multiKeyConfig()
    store.upsert(original)

    val onDisk = dir.readText()
    assertFalse("mirror apiKey must not be plaintext on disk", onDisk.contains("sk-alpha"))
    assertFalse("key list must not be plaintext on disk", onDisk.contains("sk-alpha"))
    assertFalse("key list must not be plaintext on disk", onDisk.contains("sk-beta"))
    assertTrue("ciphertext marker expected", onDisk.contains("enc:v1:"))

    val restored = ProviderConfigStore(context) { FakeCipher() }.load().single()
    assertEquals("k2", restored.activeKeyId)
    assertEquals("sk-beta", restored.apiKey)
    assertEquals(2, restored.apiKeys.size)
    assertEquals("sk-alpha", restored.apiKeys[0].value)
  }

  @Test
  fun legacyPlaintextMigratesOnFirstLoadAndSurvivesRestart() {
    writeProvidersJson(
      """
      [
        {
          "id": "deepseek",
          "label": "DeepSeek",
          "protocol": "OPENAI_COMPATIBLE",
          "baseUrl": "https://api.deepseek.com/v1",
          "apiKey": "sk-legacy-plain",
          "slots": ["deepseek-chat", "", "", ""]
        },
        {
          "id": "multi",
          "label": "Multi",
          "protocol": "OPENAI_COMPATIBLE",
          "baseUrl": "https://api.example.com/v1",
          "apiKey": "sk-mirror-plain",
          "keys": [
            {"id": "k1", "value": "sk-key-one-plain", "enabled": true}
          ],
          "activeKeyId": "k1",
          "slots": ["m", "", "", ""]
        }
      ]
      """.trimIndent(),
    )

    val firstLoad = ProviderConfigStore(context) { FakeCipher() }.load()
    assertEquals("sk-legacy-plain", firstLoad.first { it.id == "deepseek" }.apiKey)
    assertEquals("sk-key-one-plain", firstLoad.first { it.id == "multi" }.apiKey)

    val migratedText = dir.readText()
    assertFalse(migratedText.contains("sk-legacy-plain"))
    assertFalse(migratedText.contains("sk-mirror-plain"))
    assertFalse(migratedText.contains("sk-key-one-plain"))
    assertTrue(migratedText.contains("enc:v1:"))

    // 模拟重启：新实例只从磁盘读，仍能还原全部密钥。
    val afterRestart = ProviderConfigStore(context) { FakeCipher() }.load()
    assertEquals("sk-legacy-plain", afterRestart.first { it.id == "deepseek" }.apiKey)
    assertEquals("sk-key-one-plain", afterRestart.first { it.id == "multi" }.apiKey)
  }

  @Test
  fun unreadableKeyIsReportedAndCiphertextIsKept() {
    val original =
      """
      [
        {
          "id": "broken",
          "label": "Broken",
          "protocol": "OPENAI_COMPATIBLE",
          "baseUrl": "https://api.example.com/v1",
          "apiKey": "enc:v1:UNREADABLE",
          "slots": ["m", "", "", ""]
        }
      ]
      """.trimIndent()
    writeProvidersJson(original)

    val brokenCipher =
      FakeCipher { stored ->
        if (stored.contains("UNREADABLE")) {
          KeystoreSecretStore.Stored.Unreadable
        } else {
          FakeCipher.decode(stored)
        }
      }
    val records = ProviderConfigStore(context) { brokenCipher }.load()
    assertEquals("", records.single().apiKey)
    assertEquals("https://api.example.com/v1", records.single().baseUrl)
    assertEquals(ProviderKeyIssue.UNREADABLE, ProviderConfigStore.keyIssue("broken"))
    // 未丢失的密文必须原样保留（重装/修复密钥库后仍可能恢复）。
    assertEquals(original, dir.readText())
  }

  @Test
  fun unavailableKeyKeepsCiphertextAndClearsIssueAfterRetry() {
    val cipher = FakeCipher()
    val encrypted = cipher.encrypt("sk-live")
    writeProvidersJson(
      """
      [
        {
          "id": "retry",
          "label": "Retry",
          "protocol": "OPENAI_COMPATIBLE",
          "baseUrl": "https://api.example.com/v1",
          "apiKey": "$encrypted",
          "slots": ["m", "", "", ""]
        }
      ]
      """.trimIndent(),
    )

    val downCipher =
      FakeCipher { KeystoreSecretStore.Stored.Unavailable }
    val first = ProviderConfigStore(context) { downCipher }.load()
    assertEquals("", first.single().apiKey)
    assertEquals(ProviderKeyIssue.UNAVAILABLE, ProviderConfigStore.keyIssue("retry"))
    assertTrue("ciphertext must remain on disk", dir.readText().contains(encrypted))

    val afterRecovery = ProviderConfigStore(context) { FakeCipher() }.load()
    assertEquals("sk-live", afterRecovery.single().apiKey)
    assertNull("successful load clears the issue", ProviderConfigStore.keyIssue("retry"))
  }

  @Test
  fun savingWhileKeyUnavailablePreservesCiphertext() {
    val normal = FakeCipher()
    val encryptedAlpha = normal.encrypt("sk-alpha")
    val encryptedBeta = normal.encrypt("sk-beta")
    ProviderConfigStore(context) { normal }.upsert(multiKeyConfig())

    val flaky =
      object : ProviderSecretCipher {
        var down = true
        private val delegate = FakeCipher()

        override fun encrypt(plain: String): String = delegate.encrypt(plain)

        override fun decryptStored(stored: String?): KeystoreSecretStore.Stored = if (down) KeystoreSecretStore.Stored.Unavailable else delegate.decryptStored(stored)
      }
    val store = ProviderConfigStore(context) { flaky }
    val loaded = store.load().single()
    assertEquals("", loaded.apiKey)
    assertEquals(ProviderKeyIssue.UNAVAILABLE, ProviderConfigStore.keyIssue("p1"))

    // 密钥库暂时不可用期间，用户只改模型名后保存：不能把原密文清空。
    val modified =
      ProviderConfig(
        loaded.id,
        loaded.label,
        loaded.protocolType,
        loaded.baseUrl,
        loaded.apiKeys,
        loaded.activeKeyId,
        loaded.isKeyRotationEnabled,
        loaded.rotationStatusCodes,
        loaded.rotationStrategy,
        loaded.userAgent,
        loaded.extraHeaders,
        arrayOf("new-model", "", "", ""),
      )
    store.upsert(modified)

    val onDisk = dir.readText()
    assertTrue("original ciphertext must survive a save while unavailable", onDisk.contains(encryptedAlpha))
    assertTrue("original ciphertext must survive a save while unavailable", onDisk.contains(encryptedBeta))

    flaky.down = false
    val restored = ProviderConfigStore(context) { flaky }.load().single()
    assertEquals("sk-beta", restored.apiKey)
    assertEquals("new-model", restored.mainModel)
    assertNull(ProviderConfigStore.keyIssue("p1"))
  }

  @Test
  fun savingAnotherProviderPreservesUnavailableCiphertext() {
    val normal = FakeCipher()
    val encryptedAlpha = normal.encrypt("sk-alpha")
    val encryptedBeta = normal.encrypt("sk-beta")
    val store = ProviderConfigStore(context) { normal }
    store.upsert(multiKeyConfig())
    store.upsert(
      ProviderConfig(
        "p2",
        "Provider Two",
        ModelProtocolType.OPENAI_COMPATIBLE,
        "https://api.example.com/v1",
        "sk-p2-old",
        arrayOf("m", "", "", ""),
      ),
    )

    val flaky =
      object : ProviderSecretCipher {
        var down = true
        private val delegate = FakeCipher()

        override fun encrypt(plain: String): String = delegate.encrypt(plain)

        override fun decryptStored(stored: String?): KeystoreSecretStore.Stored = if (down) KeystoreSecretStore.Stored.Unavailable else delegate.decryptStored(stored)
      }
    val flakyStore = ProviderConfigStore(context) { flaky }
    val loaded = flakyStore.load().associateBy { it.id }
    val p2 = loaded.getValue("p2").withApiKey("sk-p2-new")
    flakyStore.upsert(p2)

    val onDisk = dir.readText()
    assertTrue("p1 ciphertext must survive saving p2", onDisk.contains(encryptedAlpha))
    assertTrue("p1 ciphertext must survive saving p2", onDisk.contains(encryptedBeta))
    assertFalse("new p2 key must be encrypted", onDisk.contains("sk-p2-new"))

    flaky.down = false
    val reloaded = ProviderConfigStore(context) { FakeCipher() }.load().associateBy { it.id }
    assertEquals("sk-beta", reloaded.getValue("p1").apiKey)
    assertEquals("sk-p2-new", reloaded.getValue("p2").apiKey)
  }

  @Test
  fun savingAnotherProviderPreservesUnreadableCiphertext() {
    val normal = FakeCipher()
    val encryptedP2 = normal.encrypt("sk-p2-old")
    writeProvidersJson(
      """
      [
        {
          "id": "p1",
          "label": "Broken",
          "protocol": "OPENAI_COMPATIBLE",
          "baseUrl": "https://api.example.com/v1",
          "apiKey": "enc:v1:UNREADABLE",
          "slots": ["m", "", "", ""]
        },
        {
          "id": "p2",
          "label": "Provider Two",
          "protocol": "OPENAI_COMPATIBLE",
          "baseUrl": "https://api.example.com/v1",
          "apiKey": "$encryptedP2",
          "slots": ["m", "", "", ""]
        }
      ]
      """.trimIndent(),
    )

    val broken =
      FakeCipher { stored ->
        if (stored.contains("UNREADABLE")) KeystoreSecretStore.Stored.Unreadable else FakeCipher.decode(stored)
      }
    val store = ProviderConfigStore(context) { broken }
    val loaded = store.load().associateBy { it.id }
    assertEquals(ProviderKeyIssue.UNREADABLE, ProviderConfigStore.keyIssue("p1"))

    store.upsert(loaded.getValue("p2").withApiKey("sk-p2-new"))

    val onDisk = dir.readText()
    assertTrue("unreadable p1 ciphertext must survive saving p2", onDisk.contains("enc:v1:UNREADABLE"))
    assertFalse("new p2 key must be encrypted", onDisk.contains("sk-p2-new"))

    val reloaded = ProviderConfigStore(context) { broken }.load().associateBy { it.id }
    assertEquals(ProviderKeyIssue.UNREADABLE, ProviderConfigStore.keyIssue("p1"))
    assertEquals("sk-p2-new", reloaded.getValue("p2").apiKey)
  }

  @Test
  fun stalePlaintextTempFileIsRemoved() {
    writeProvidersJson("[]")
    val tmp = File(dir.parentFile, dir.name + ".tmp")
    tmp.writeText("""[{"apiKey":"sk-old-plaintext"}]""")
    // 真实崩溃残留：tmp 写完、rename 前进程被杀，mtime 反而比正式文件新。
    dir.setLastModified(System.currentTimeMillis() - 20 * 60_000)
    tmp.setLastModified(System.currentTimeMillis() - 10 * 60_000)

    ProviderConfigStore(context) { FakeCipher() }.load()

    assertFalse("stale plaintext temp file must be deleted", tmp.exists())
  }

  @Test
  fun recentTempFileIsKeptForPossibleConcurrentSave() {
    writeProvidersJson("[]")
    val tmp = File(dir.parentFile, dir.name + ".tmp")
    tmp.writeText("""[]""")
    dir.setLastModified(System.currentTimeMillis() - 20 * 60_000)
    tmp.setLastModified(System.currentTimeMillis())

    ProviderConfigStore(context) { FakeCipher() }.load()

    assertTrue("a fresh temp file may belong to a concurrent save", tmp.exists())
  }

  @Test
  fun encryptionFailureAbortsSaveWithoutOverwritingOldFile() {
    ProviderConfigStore(context) { FakeCipher() }.upsert(multiKeyConfig())
    val before = dir.readText()

    val updated = multiKeyConfig().withApiKey("sk-new-value")
    try {
      ProviderConfigStore(context) { FakeCipher(failEncrypt = true) }.upsert(updated)
      fail("save should fail when encryption fails")
    } catch (expected: IllegalStateException) {
      // 预期：不让明文落盘，也不覆盖旧文件。
    }

    assertEquals(before, dir.readText())
    assertEquals(ProviderKeyIssue.UNAVAILABLE, ProviderConfigStore.keyIssue("p1"))
    val reloaded = ProviderConfigStore(context) { FakeCipher() }.load().single()
    assertEquals("sk-beta", reloaded.apiKey)
  }

  private class FakeCipher(
    private val failEncrypt: Boolean = false,
    private val decryptOverride: ((String) -> KeystoreSecretStore.Stored)? = null,
  ) : ProviderSecretCipher {
    override fun encrypt(plain: String): String {
      if (failEncrypt) throw GeneralSecurityException("keystore unavailable")
      val encoded = Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8))
      return "enc:v1:$encoded"
    }

    override fun decryptStored(stored: String?): KeystoreSecretStore.Stored {
      if (stored.isNullOrBlank()) return KeystoreSecretStore.Stored.Absent
      if (decryptOverride != null) return decryptOverride(stored)
      return decode(stored)
    }

    companion object {
      fun decode(stored: String): KeystoreSecretStore.Stored {
        if (!stored.startsWith("enc:v1:")) return KeystoreSecretStore.Stored.Value(stored)
        return try {
          val plain =
            String(
              Base64.getDecoder().decode(stored.removePrefix("enc:v1:")),
              Charsets.UTF_8,
            )
          KeystoreSecretStore.Stored.Value(plain)
        } catch (_: Exception) {
          KeystoreSecretStore.Stored.Unreadable
        }
      }
    }
  }
}
