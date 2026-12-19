package org.appdevforall.codeonthego.plugins.manager.loaders

import android.content.Context
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A `.cgp` whose AndroidManifest has no `plugin.*` meta-data (the plugin-builder output:
 * metadata lives in `plugin.json`) must still resolve its manifest through the JSON fallback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PluginJsonManifestFallbackTest {
  @get:Rule val tempFolder = TemporaryFolder()

  @Test
  fun aCgpWithOnlyPluginJsonResolvesItsManifest() {
    val cgp = tempFolder.newFile("sample-plugin.cgp")
    ZipOutputStream(cgp.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("plugin.json"))
      zip.write(
        """
        {
          "id": "sample.json-only",
          "name": "JSON Only",
          "version": "1.0.0",
          "description": "manifest in plugin.json",
          "author": "AndroidIDE-ACS",
          "main_class": "com.example.JsonOnlyPlugin",
          "min_ide_version": "1.0.0",
          "permissions": []
        }
        """.trimIndent().toByteArray(Charsets.UTF_8),
      )
      zip.closeEntry()
    }

    val context: Context = RuntimeEnvironment.getApplication()
    val manifest = PluginLoader(context, cgp).getPluginMetadata()

    assertThat(manifest).isNotNull()
    assertThat(manifest!!.id).isEqualTo("sample.json-only")
    assertThat(manifest.mainClass).isEqualTo("com.example.JsonOnlyPlugin")
    assertThat(manifest.name).isEqualTo("JSON Only")
  }
}
