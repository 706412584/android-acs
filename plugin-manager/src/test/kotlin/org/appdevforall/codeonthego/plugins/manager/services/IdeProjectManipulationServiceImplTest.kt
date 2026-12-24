package org.appdevforall.codeonthego.plugins.manager.services

import com.google.common.truth.Truth.assertThat
import org.appdevforall.codeonthego.plugins.PluginPermission
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 01 P1：`IdeProjectManipulationService` 的权限门禁与项目文件修改（依赖/字符串资源/删除）。 */
class IdeProjectManipulationServiceImplTest {
  @get:Rule val tmp = TemporaryFolder()

  private lateinit var project: File

  @Before
  fun setUp() {
    project = tmp.newFolder("project")
  }

  private fun service(
    permissions: Set<PluginPermission> = setOf(PluginPermission.PROJECT_STRUCTURE),
    root: File? = project,
  ) = IdeProjectManipulationServiceImpl("test.plugin", permissions) { root }

  @Test
  fun `every method requires the project structure permission`() {
    val denied = service(permissions = setOf(PluginPermission.FILESYSTEM_WRITE))

    assertThrows(SecurityException::class.java) {
      denied.addDependency("implementation(\"a:b:1\")", "app/build.gradle.kts")
    }
    assertThrows(SecurityException::class.java) { denied.addStringResource("hello", "Hello") }
    assertThrows(SecurityException::class.java) { denied.deleteFile("app/build.gradle.kts") }
  }

  @Test
  fun `no open project returns false and leaves files untouched`() {
    val buildFile =
      File(project, "app/build.gradle.kts").apply {
        parentFile.mkdirs()
        writeText("dependencies {\n}\n")
      }
    val service = service(root = null)

    assertThat(service.addDependency("implementation(\"a:b:1\")", "app/build.gradle.kts")).isFalse()
    assertThat(service.addStringResource("hello", "Hello")).isFalse()
    assertThat(service.deleteFile("app/build.gradle.kts")).isFalse()
    assertThat(buildFile.readText()).isEqualTo("dependencies {\n}\n")
  }

  @Test
  fun `add dependency inserts into the dependencies block once`() {
    val buildFile =
      File(project, "app/build.gradle.kts").apply {
        parentFile.mkdirs()
        writeText(
          "plugins { id(\"com.android.application\") }\n\n" +
            "dependencies {\n" +
            "    implementation(\"a:b:1\")\n" +
            "}\n",
        )
      }
    val service = service()

    assertThat(service.addDependency("implementation(\"c:d:2\")", "app/build.gradle.kts")).isTrue()
    assertThat(buildFile.readText())
      .isEqualTo(
        "plugins { id(\"com.android.application\") }\n\n" +
          "dependencies {\n" +
          "    implementation(\"a:b:1\")\n" +
          "    implementation(\"c:d:2\")\n" +
          "}\n",
      )

    // 同一条依赖再调一次：幂等，不重复写入。
    assertThat(service.addDependency("implementation(\"c:d:2\")", "app/build.gradle.kts")).isTrue()
    assertThat(buildFile.readText().split("implementation(\"c:d:2\")")).hasSize(2)
  }

  @Test
  fun `add dependency appends a block when the build file has none`() {
    val buildFile =
      File(project, "app/build.gradle.kts").apply {
        parentFile.mkdirs()
        writeText("plugins {\n    id(\"com.android.application\")\n}\n")
      }

    assertThat(service().addDependency("implementation(\"c:d:2\")", "app/build.gradle.kts")).isTrue()
    assertThat(buildFile.readText()).endsWith("dependencies {\n    implementation(\"c:d:2\")\n}\n")
  }

  @Test
  fun `add dependency skips braces inside comments and strings`() {
    val buildFile =
      File(project, "app/build.gradle.kts").apply {
        parentFile.mkdirs()
        writeText(
          "// } not a brace\n" +
            "val s = \"}\"\n" +
            "dependencies {\n" +
            "    /* } */ implementation(\"a:b:1\")\n" +
            "}\n",
        )
      }

    assertThat(service().addDependency("implementation(\"c:d:2\")", "app/build.gradle.kts")).isTrue()
    assertThat(buildFile.readText())
      .endsWith("    /* } */ implementation(\"a:b:1\")\n    implementation(\"c:d:2\")\n}\n")
  }

  @Test
  fun `add dependency rejects invalid input and paths outside the project`() {
    val buildFile =
      File(project, "app/build.gradle.kts").apply {
        parentFile.mkdirs()
        writeText("dependencies {\n}\n")
      }
    val manifest =
      File(project, "app/src/main/AndroidManifest.xml").apply {
        parentFile.mkdirs()
        writeText("<manifest/>")
      }
    val outside = tmp.newFolder("outside")
    val service = service()

    assertThat(service.addDependency("", "app/build.gradle.kts")).isFalse()
    assertThat(service.addDependency("implementation(\"a:b:1\")\napply", "app/build.gradle.kts")).isFalse()
    assertThat(service.addDependency("implementation(\"a:b:1\")", "../outside/build.gradle.kts")).isFalse()
    assertThat(service.addDependency("implementation(\"a:b:1\")", "app/src/main/AndroidManifest.xml")).isFalse()
    assertThat(service.addDependency("implementation(\"a:b:1\")", File(outside, "build.gradle.kts").absolutePath))
      .isFalse()
    assertThat(buildFile.readText()).isEqualTo("dependencies {\n}\n")
    assertThat(manifest.readText()).isEqualTo("<manifest/>")
  }

  @Test
  fun `add string resource writes escaped value into strings xml`() {
    val strings =
      File(project, "app/src/main/res/values/strings.xml").apply {
        parentFile.mkdirs()
        writeText("<resources>\n    <string name=\"app_name\">Demo</string>\n</resources>\n")
      }
    val service = service()

    assertThat(service.addStringResource("hello_world", "Hello & <World>")).isTrue()
    assertThat(strings.readText())
      .contains("    <string name=\"hello_world\">Hello &amp; &lt;World&gt;</string>\n</resources>")
    assertThat(service.addStringResource("hello_world", "again")).isFalse()
    assertThat(service.addStringResource("Bad-Name", "x")).isFalse()
    assertThat(service.addStringResource("good_name", "x")).isTrue()
    assertThat(strings.readText()).contains("    <string name=\"good_name\">x</string>\n</resources>")
  }

  @Test
  fun `add string resource creates strings xml when the values folder has none`() {
    File(project, "app/src/main/res").mkdirs()

    assertThat(service().addStringResource("welcome", "Welcome")).isTrue()

    val strings = File(project, "app/src/main/res/values/strings.xml")
    assertThat(strings.isFile).isTrue()
    assertThat(strings.readText()).contains("<string name=\"welcome\">Welcome</string>")
  }

  @Test
  fun `add string resource returns false without an Android module`() {
    assertThat(service().addStringResource("welcome", "Welcome")).isFalse()
  }

  @Test
  fun `delete file removes files inside the project and rejects the rest`() {
    val file =
      File(project, "app/src/main/java/Main.kt").apply {
        parentFile.mkdirs()
        writeText("class Main")
      }
    val outside =
      File(tmp.root, "outside.txt").apply {
        writeText("keep")
      }
    val service = service()

    assertThat(service.deleteFile("app/src/main/java")).isFalse()
    assertThat(service.deleteFile("../outside.txt")).isFalse()
    assertThat(service.deleteFile(outside.absolutePath)).isFalse()
    assertThat(outside.exists()).isTrue()

    assertThat(service.deleteFile("app/src/main/java/Main.kt")).isTrue()
    assertThat(file.exists()).isFalse()
    assertThat(service.deleteFile("app/src/main/java/Main.kt")).isFalse()
  }
}
