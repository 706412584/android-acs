/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.templates.impl.zip

import com.tom.rv2ide.templates.EnumParameter
import com.tom.rv2ide.templates.Language
import com.tom.rv2ide.templates.ModuleTemplateData
import com.tom.rv2ide.templates.ModuleType
import com.tom.rv2ide.templates.ProjectTemplate
import com.tom.rv2ide.templates.ProjectTemplateData
import com.tom.rv2ide.templates.ProjectTemplateRecipeResult
import com.tom.rv2ide.templates.ProjectVersionData
import com.tom.rv2ide.templates.RecipeExecutor
import com.tom.rv2ide.templates.Sdk
import com.tom.rv2ide.templates.StringParameter
import com.tom.rv2ide.templates.impl.R
import com.tom.rv2ide.templates.impl.TemplateWarning
import com.tom.rv2ide.utils.Environment
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pure-JVM end-to-end tests for the `.cgt` template pipeline:
 * [CgtTemplateBuilder] -> [ZipTemplateReader] -> [ZipRecipeExecutor].
 */
class ZipTemplateFlowTest {

  @get:Rule val tmp = TemporaryFolder()

  private lateinit var projectsDir: File
  private lateinit var templatesDir: File
  private var lastExecutor: ZipRecipeExecutor? = null

  @Before
  fun setUp() {
    projectsDir = tmp.newFolder("projects")
    templatesDir = tmp.newFolder("templates")
    Environment.PROJECTS_DIR = projectsDir
    Environment.TEMPLATES_DIR = templatesDir
    lastExecutor = null
  }

  // ---------------------------------------------------------------------------------------------
  // Rendering / identifier substitution
  // ---------------------------------------------------------------------------------------------

  @Test
  fun `cgt built by CgtTemplateBuilder renders with package and class name replacement`() {
    val cgt =
        CgtTemplateBuilder("Test App")
            .description("A test template")
            .version("2.0")
            .tooltipTag("setup.test")
            .thumbnail(byteArrayOf(1, 2, 3))
            .showPackageNameOption()
            .showLanguageOption()
            .showMinSdkOption()
            .addTextParameter("API URL", "API_URL", "https://example.com")
            .addCheckboxParameter("Include tests", "INCLUDE_TESTS", true)
            .addTemplateFile(
                "src/main/PACKAGE_NAME/Main.kt",
                """
                package {{ PACKAGE_NAME }}

                class {{ CLASS_NAME }} {
                  // app={{ APP_NAME }} api={{ API_URL }} tests={{ INCLUDE_TESTS }}
                }
                """
                    .trimIndent(),
            )
            .addStaticFile("src/main/INCLUDE_TESTS/Test.kt", "// test")
            .addTemplateFile("src/main/com/example/app/Plugin.kt", "package {{ PACKAGE_NAME }}")
            .build(tmp.newFolder("out"))

    val warnings = mutableListOf<TemplateWarning>()
    val templates = read(cgt, warnings)

    assertEquals(emptyList<TemplateWarning>(), warnings)
    assertEquals(1, templates.size)

    val template = templates.single()
    assertEquals("Test App", template.templateNameStr)
    assertEquals("setup.test", template.tooltipTag)
    assertTrue(template.thumbData!!.contentEquals(byteArrayOf(1, 2, 3)))
    // Stable id: cgt:<archiveBaseName>:<entryPath>
    assertEquals("cgt:TestApp:TestApp", template.templateId)

    // Metadata-driven parameters
    val textParam = template.parameters.filterIsInstance<StringParameter>().first { it.nameStr == "API URL" }
    assertEquals("https://example.com", textParam.default)
    val checkboxParam = template.parameters.filterIsInstance<com.tom.rv2ide.templates.BooleanParameter>().first {
      it.nameStr == "Include tests"
    }
    assertEquals(true, checkboxParam.default)

    val result = execute(template, "SampleApp") {
      stringParam(R.string.package_name).setValue("com.example.app")
    }

    val projectDir = File(projectsDir, "SampleApp")
    val mainKt = File(projectDir, "src/main/com/example/app/Main.kt")
    assertTrue("Main.kt should be rendered: $mainKt", mainKt.isFile)
    val content = mainKt.readText()
    assertTrue(content.contains("package com.example.app"))
    assertTrue(content.contains("class SampleApp"))
    assertTrue(content.contains("// app=SampleApp api=https://example.com tests=true"))

    // Boolean path switch (true) drops the INCLUDE_TESTS path segment.
    assertTrue(File(projectDir, "src/main/Test.kt").isFile)
    // .peb file whose path already contains the package path still resolves.
    assertTrue(File(projectDir, "src/main/com/example/app/Plugin.kt").isFile)
    assertFalse(result.hasErrorsWarnings)
  }

  @Test
  fun `language option skips files of the other language`() {
    val cgt =
        CgtTemplateBuilder("Lang Test")
            .showLanguageOption()
            .addStaticFile("src/Main.kt", "kt")
            .addStaticFile("src/Main.java", "java")
            .build(tmp.newFolder("out"))

    val kotlinTemplate = read(cgt).single()
    execute(kotlinTemplate, "KotlinApp") {
      languageParam().setValue(Language.Kotlin)
    }
    val kotlinDir = File(projectsDir, "KotlinApp")
    assertTrue(File(kotlinDir, "src/Main.kt").isFile)
    assertFalse(File(kotlinDir, "src/Main.java").exists())

    val javaTemplate = read(cgt).single()
    execute(javaTemplate, "JavaApp") {
      languageParam().setValue(Language.Java)
    }
    val javaDir = File(projectsDir, "JavaApp")
    assertTrue(File(javaDir, "src/Main.java").isFile)
    assertFalse(File(javaDir, "src/Main.kt").exists())
  }

  @Test
  fun `boolean path segment false skips the entry`() {
    val cgt =
        CgtTemplateBuilder("Bool Test")
            .addCheckboxParameter("Include tests", "INCLUDE_TESTS", true)
            .addStaticFile("src/main/INCLUDE_TESTS/Test.kt", "// test")
            .addStaticFile("src/main/Keep.kt", "// keep")
            .build(tmp.newFolder("out"))

    val template = read(cgt).single()
    execute(template, "BoolApp") {
      checkboxParam("Include tests").setValue(false)
    }
    val projectDir = File(projectsDir, "BoolApp")
    assertFalse(File(projectDir, "src/main/Test.kt").exists())
    assertTrue(File(projectDir, "src/main/Keep.kt").isFile)
  }

  // ---------------------------------------------------------------------------------------------
  // Error handling / cleanup
  // ---------------------------------------------------------------------------------------------

  @Test
  fun `pebble parse error terminates execution and removes the project dir`() {
    val cgt =
        CgtTemplateBuilder("Bad Parse")
            .addTemplateFile("good.txt", "Hello {{ APP_NAME }}!")
            .addTemplateFile("zbad.txt", "{% if %}")
            .build(tmp.newFolder("out"))

    val template = read(cgt).single()
    val thrown =
        assertThrows(TemplateExecutionException::class.java) {
          execute(template, "ParseApp")
        }
    assertTrue(thrown.message!!.contains("zbad.txt.peb"))
    assertFalse(File(projectsDir, "ParseApp").exists())
  }

  @Test
  fun `pebble evaluation error terminates execution and removes the project dir`() {
    val cgt =
        CgtTemplateBuilder("Bad Eval")
            .addTemplateFile("good.txt", "Hello {{ APP_NAME }}!")
            .addTemplateFile("zeval.txt", "{{ MISSING_IDENTIFIER }}")
            .build(tmp.newFolder("out"))

    val template = read(cgt).single()
    val thrown =
        assertThrows(TemplateExecutionException::class.java) {
          execute(template, "EvalApp")
        }
    assertTrue(thrown.message!!.contains("zeval.txt.peb"))
    assertFalse(File(projectsDir, "EvalApp").exists())
  }

  @Test
  fun `existing non-empty project dir is left untouched but empty dir is rendered`() {
    val nonEmpty = File(projectsDir, "ExistingApp").apply { mkdirs() }
    val marker = File(nonEmpty, "marker.txt").apply { writeText("keep") }

    val badCgt =
        CgtTemplateBuilder("Existing Test")
            .addTemplateFile("zbad.txt", "{% if %}")
            .build(tmp.newFolder("out1"))
    // baseZipProject rejects a pre-existing non-empty project directory before execution.
    assertThrows(IllegalArgumentException::class.java) {
      execute(read(badCgt).single(), "ExistingApp")
    }
    assertEquals("keep", marker.readText())

    // The executor itself also leaves a non-empty project directory untouched.
    val directDir = File(projectsDir, "DirectApp").apply { mkdirs() }
    val directMarker = File(directDir, "marker.txt").apply { writeText("keep") }
    val directZip =
        zipOf(
            "tpl/template/template.json" to templateJson(withPackageName = false),
            "tpl/zbad.txt.peb" to "\${% if %}",
        )
    val directData =
        ProjectTemplateData(
            "DirectApp",
            directDir,
            ProjectVersionData(),
            Language.Kotlin,
            useKts = false,
        )
    val directModule =
        ModuleTemplateData(
            "app",
            appName = "DirectApp",
            packageName = "com.example.app",
            projectDir = File(directDir, "app"),
            type = ModuleType.AndroidApp,
            language = Language.Kotlin,
            minSdk = Sdk.Lollipop,
        )
    val directExecutor =
        ZipRecipeExecutor(
            { ZipFile(directZip) },
            TemplateJson(name = "Test", description = null, version = null),
            mutableMapOf(),
            "tpl",
            directData,
            directModule,
        )
    val directResult = directExecutor.execute(TestRecipeExecutor())
    assertEquals("keep", directMarker.readText())
    assertFalse(directResult.hasErrorsWarnings)

    val empty = File(projectsDir, "EmptyApp").apply { mkdirs() }
    val goodCgt =
        CgtTemplateBuilder("Empty Test")
            .addTemplateFile("hello.txt", "Hello {{ APP_NAME }}!")
            .build(tmp.newFolder("out2"))
    execute(read(goodCgt).single(), "EmptyApp")
    assertTrue(File(empty, "hello.txt").isFile)
    assertEquals("Hello EmptyApp!", File(empty, "hello.txt").readText())
  }

  // ---------------------------------------------------------------------------------------------
  // Security / warnings
  // ---------------------------------------------------------------------------------------------

  @Test
  fun `path traversal entry is rejected with warning and writes nothing outside project dir`() {
    val cgt =
        zipOf(
            "templates.json" to """{"templates":[{"path":"tpl"}]}""",
            "tpl/template/template.json" to templateJson(withPackageName = false),
            "tpl/hello.txt.peb" to "Hello \${{ APP_NAME }}!",
            "tpl/../evil.txt.peb" to "evil",
        )

    val template = read(cgt).single()
    val result = execute(template, "TraversalApp")

    assertTrue(File(projectsDir, "TraversalApp/hello.txt").isFile)
    assertFalse(File(projectsDir, "evil.txt").exists())
    assertFalse(File(projectsDir.parentFile, "evil.txt").exists())
    assertTrue(result.hasErrorsWarnings)
    val executor = lastExecutor!!
    assertTrue(
        executor.warnings.any { it.resId == R.string.template_exec_warn_suspicious_entry },
    )
  }

  @Test
  fun `extensions jar is explicitly disabled and produces a warning`() {
    val cgt =
        zipOf(
            "templates.json" to """{"templates":[{"path":"tpl"}]}""",
            "tpl/template/template.json" to templateJson(withPackageName = false),
            "extensions.jar" to "not-a-real-jar",
            "tpl/hello.txt.peb" to "Hello \${{ APP_NAME }}!",
        )

    val template = read(cgt).single()
    val result = execute(template, "ExtApp")

    assertTrue(File(projectsDir, "ExtApp/hello.txt").isFile)
    assertTrue(result.hasErrorsWarnings)
    val executor = lastExecutor!!
    assertTrue(
        executor.warnings.any { it.resId == R.string.template_exec_warn_extensions_disabled },
    )
    // Nothing is extracted for dex optimization.
    assertFalse(File(templatesDir, DEX_OPT_FOLDER).exists())
  }

  @Test
  fun `missing packageName only warns when the template references it`() {
    val noRefCgt =
        zipOf(
            "templates.json" to """{"templates":[{"path":"tpl"}]}""",
            "tpl/template/template.json" to templateJson(withPackageName = false),
            "tpl/hello.txt.peb" to "Hello \${{ APP_NAME }}!",
        )
    val noRefResult = execute(read(noRefCgt).single(), "NoRefApp")
    assertFalse(noRefResult.hasErrorsWarnings)

    val contentRefCgt =
        zipOf(
            "templates.json" to """{"templates":[{"path":"tpl"}]}""",
            "tpl/template/template.json" to templateJson(withPackageName = false),
            "tpl/Main.kt.peb" to "package \${{ PACKAGE_NAME }}",
        )
    val contentRefResult = execute(read(contentRefCgt).single(), "ContentRefApp")
    assertEquals(
        "package com.example.myapplication",
        File(projectsDir, "ContentRefApp/Main.kt").readText(),
    )
    assertTrue(contentRefResult.hasErrorsWarnings)

    val pathRefCgt =
        zipOf(
            "templates.json" to """{"templates":[{"path":"tpl"}]}""",
            "tpl/template/template.json" to templateJson(withPackageName = false),
            "tpl/src/PACKAGE_NAME/Main.txt" to "static",
        )
    val pathRefResult = execute(read(pathRefCgt).single(), "PathRefApp")
    assertEquals(
        "static",
        File(projectsDir, "PathRefApp/src/com/example/myapplication/Main.txt").readText(),
    )
    assertTrue(pathRefResult.hasErrorsWarnings)
  }

  @Test
  fun `cgt path and directory identifiers are exposed`() {
    val cgt =
        CgtTemplateBuilder("Cgt Path")
            .addTemplateFile(
                "cgt.txt",
                "{{ COGO_CGT_PATH }}|{{ COGO_CGT_DIRECTORY }}|{{ ACS_CGT_DIRECTORY }}",
            )
            .build(tmp.newFolder("out"))

    execute(read(cgt).single(), "PathApp")
    assertEquals(
        "${cgt.absolutePath}|CgtPath|CgtPath",
        File(projectsDir, "PathApp/cgt.txt").readText(),
    )
  }

  // ---------------------------------------------------------------------------------------------
  // Reader warnings
  // ---------------------------------------------------------------------------------------------

  @Test
  fun `reader warns when templates json is missing`() {
    val zip = zipOf("some/file.txt" to "x")
    val warnings = mutableListOf<TemplateWarning>()
    val templates = read(zip, warnings)
    assertTrue(templates.isEmpty())
    assertTrue(warnings.any { it.resId == R.string.template_read_error_archive_json })
  }

  @Test
  fun `reader warns when archive is corrupt`() {
    val file = tmp.newFile("corrupt.cgt")
    file.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
    val warnings = mutableListOf<TemplateWarning>()
    val templates = read(file, warnings)
    assertTrue(templates.isEmpty())
    assertTrue(warnings.any { it.resId == R.string.template_read_error_archive_load })
  }

  @Test
  fun `reader skips experimental templates and invalid paths`() {
    val zip =
        zipOf(
            "templates.json" to
                """{"templates":[
                  {"path":"normal"},
                  {"path":"experimental","experimental":true},
                  {"path":"../escape"}
                ]}""",
            "normal/template/template.json" to templateJson(),
            "normal/hello.txt.peb" to "hi",
            "experimental/template/template.json" to templateJson(),
            "experimental/x.txt.peb" to "x",
            "../escape/template/template.json" to templateJson(),
        )
    val warnings = mutableListOf<TemplateWarning>()
    val templates = read(zip, warnings)
    assertEquals(1, templates.size)
    assertEquals("cgt:${zip.nameWithoutExtension}:normal", templates.single().templateId)
    assertTrue(
        warnings.any { it.resId == R.string.template_read_error_template_load && it.args.firstOrNull() == "../escape" },
    )
  }

  @Test
  fun `reader warns when template json is missing`() {
    val zip =
        zipOf(
            "templates.json" to """{"templates":[{"path":"tpl"}]}""",
            "tpl/hello.txt.peb" to "hi",
        )
    val warnings = mutableListOf<TemplateWarning>()
    val templates = read(zip, warnings)
    assertTrue(templates.isEmpty())
    assertTrue(
        warnings.any {
          it.resId == R.string.template_read_error_template_load && it.args.firstOrNull() == "tpl"
        },
    )
  }

  // ---------------------------------------------------------------------------------------------
  // Helpers
  // ---------------------------------------------------------------------------------------------

  private fun read(
      zip: File,
      warnings: MutableList<TemplateWarning> = mutableListOf(),
  ): List<ProjectTemplate> =
      ZipTemplateReader.read(zip, warnings) { json, params, path, data, defModule ->
        ZipRecipeExecutor({ ZipFile(zip) }, json, params, path, data, defModule).also {
          lastExecutor = it
        }
      }

  private fun execute(
      template: ProjectTemplate,
      projectName: String,
      configure: ProjectTemplate.() -> Unit = {},
  ): ProjectTemplateRecipeResult {
    template.stringParam(R.string.project_app_name).setValue(projectName)
    template.stringParam(R.string.wizard_save_location).setValue(projectsDir.absolutePath)
    template.configure()
    return requireNotNull(template.recipe.execute(TestRecipeExecutor()))
  }

  private fun ProjectTemplate.stringParam(nameRes: Int): StringParameter =
      parameters.filterIsInstance<StringParameter>().first { it.name == nameRes }

  private fun ProjectTemplate.checkboxParam(nameStr: String): com.tom.rv2ide.templates.BooleanParameter =
      parameters
          .filterIsInstance<com.tom.rv2ide.templates.BooleanParameter>()
          .first { it.nameStr == nameStr }

  @Suppress("UNCHECKED_CAST")
  private fun ProjectTemplate.languageParam(): EnumParameter<Language> =
      parameters.filterIsInstance<EnumParameter<*>>().first { it.name == R.string.wizard_language }
          as EnumParameter<Language>

  private fun zipOf(vararg entries: Pair<String, String>): File {
    val file = tmp.newFile("template-${System.nanoTime()}.cgt")
    ZipOutputStream(file.outputStream()).use { out ->
      entries.forEach { (name, content) ->
        out.putNextEntry(ZipEntry(name))
        out.write(content.toByteArray(Charsets.UTF_8))
        out.closeEntry()
      }
    }
    return file
  }

  private fun templateJson(
      name: String = "Test",
      withPackageName: Boolean = true,
      withLanguage: Boolean = false,
  ): String =
      """
      {
        "name": "$name",
        "description": "desc",
        "version": "1.0",
        "parameters": {
          "required": {
            "appName": {"identifier": "APP_NAME"},
            ${if (withPackageName) """"packageName": {"identifier": "PACKAGE_NAME"},""" else ""}
            "saveLocation": {"identifier": "SAVE_LOCATION"}
          },
          ${if (withLanguage) """"optional": {"language": {"identifier": "LANGUAGE"}},""" else ""}
          "placeholder": null
        },
        "system": {
          "agpVersion": {"identifier": "AGP_VERSION"},
          "kotlinVersion": {"identifier": "KOTLIN_VERSION"},
          "gradleVersion": {"identifier": "GRADLE_VERSION"},
          "compileSdk": {"identifier": "COMPILE_SDK"},
          "targetSdk": {"identifier": "TARGET_SDK"},
          "javaSourceCompat": {"identifier": "JAVA_SOURCE_COMPAT"},
          "javaTargetCompat": {"identifier": "JAVA_TARGET_COMPAT"},
          "javaTarget": {"identifier": "JAVA_TARGET"}
        }
      }
      """
          .trimIndent()

  private class TestRecipeExecutor : RecipeExecutor {
    override fun copy(source: File, dest: File) {
      dest.parentFile?.mkdirs()
      source.copyTo(dest, overwrite = true)
    }

    override fun save(source: String, dest: File) {
      dest.parentFile?.mkdirs()
      dest.writeText(source)
    }

    override fun openAsset(path: String): InputStream = throw UnsupportedOperationException()

    override fun copyAsset(path: String, dest: File) = throw UnsupportedOperationException()

    override fun copyAssetsRecursively(path: String, destDir: File) =
        throw UnsupportedOperationException()
  }
}
