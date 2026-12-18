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

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.security.KeyStore
import org.appdevforall.codeonthego.plugins.security.KeystoreSecretStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 09 阶段 3 设备端验证：真实 Android Keystore 上的加解密与 [KeystoreSecretStore.decryptStored]
 * 四态（Absent / Value / Unreadable），以及 alias 隔离。
 */
@RunWith(AndroidJUnit4::class)
class KeystoreSecretStoreDeviceTest {

  private val aliasA = "acs_test_secret_store_a"
  private val aliasB = "acs_test_secret_store_b"

  @Before
  fun cleanKeys() {
    deleteKey(aliasA)
    deleteKey(aliasB)
  }

  @After
  fun tearDown() {
    deleteKey(aliasA)
    deleteKey(aliasB)
  }

  private fun deleteKey(alias: String) {
    runCatching {
      KeyStore.getInstance("AndroidKeyStore").apply {
        load(null)
        deleteEntry(alias)
      }
    }
  }

  @Test
  fun encryptsDecryptsAndClassifiesStoredValues() {
    val store = KeystoreSecretStore(aliasA)

    val ciphertext = store.encrypt("hunter2")
    assertTrue(ciphertext.startsWith("enc:v1:"))
    assertEquals("hunter2", store.decrypt(ciphertext))

    // decryptStored keeps the four-state outcome instead of collapsing it to null.
    val value = store.decryptStored(ciphertext)
    assertTrue(value is KeystoreSecretStore.Stored.Value)
    assertEquals("hunter2", (value as KeystoreSecretStore.Stored.Value).plain)

    assertEquals(KeystoreSecretStore.Stored.Absent, store.decryptStored(null))
    assertEquals(KeystoreSecretStore.Stored.Absent, store.decryptStored("   "))

    // Legacy plaintext reads back as-is.
    val legacy = store.decryptStored("legacy-key")
    assertEquals("legacy-key", (legacy as KeystoreSecretStore.Stored.Value).plain)

    // Tampered ciphertext fails authentication -> Unreadable.
    val tampered = ciphertext.dropLast(2) + "AA"
    assertEquals(KeystoreSecretStore.Stored.Unreadable, store.decryptStored(tampered))
  }

  @Test
  fun aliasIsolationPreventsCrossStoreDecryption() {
    val storeA = KeystoreSecretStore(aliasA)
    val storeB = KeystoreSecretStore(aliasB)
    val ciphertext = storeA.encrypt("secret-a")

    assertEquals("secret-a", storeA.decrypt(ciphertext))
    // A ciphertext from alias A cannot be opened under alias B's key.
    assertEquals(KeystoreSecretStore.Stored.Unreadable, storeB.decryptStored(ciphertext))
  }

  @Test
  fun providerUrlValidatorWorksOnDevice() {
    assertTrue(ProviderUrlValidator.validate("https://api.deepseek.com/v1").ok)
    assertTrue(ProviderUrlValidator.validate("http://127.0.0.1:11434/v1").ok)
    assertEquals(
        ProviderUrlValidator.Outcome.CLEARTEXT_PUBLIC,
        ProviderUrlValidator.validate("http://api.example.com/v1").outcome)
  }
}
