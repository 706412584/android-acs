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

@Suppress("JavaPluginLanguageLevel")
plugins {
  id("java-library")
  id("org.jetbrains.kotlin.jvm")
}

description =
    "Quick Build warm compile daemon: BTA incremental Kotlin compile + d8 + aapt2, run as an IDE child process on a JDK 21 (ported from CodeOnTheGo ADFA-4128)"

// Kotlin 编译器与 IDE 模板使用的 Kotlin 版本保持一致（gradle/libs.versions.toml 的 `kotlin`）。
// 阶段 1 方案 A：随 daemon zip 分发 BTA 全部依赖（不依赖设备上的 Gradle 发行版）。
val kotlinToolsVersion = "2.3.21"

// The Compose compiler plugin the daemon passes as -Xplugin when the user project uses
// Compose. Its own configuration (not runtimeClasspath): it is compiler INPUT, not a library the
// daemon's JVM loads. :app's quickBuildDaemonZip stages it next to the daemon jar under the
// stable name compose-compiler-plugin.jar.
val composeCompilerPlugin: Configuration by configurations.creating {
  isCanBeConsumed = false
  isTransitive = false
}

// Compose runtime for the compose compile tests' classpath. Resolved as the Android AAR (what a
// real project's compile classpath carries); classes.jar is extracted below. Test-only - never
// shipped.
val composeTestRuntimeAar: Configuration by configurations.creating {
  isCanBeConsumed = false
  isTransitive = false
  attributes {
    attribute(
        Usage.USAGE_ATTRIBUTE,
        objects.named(Usage::class.java, Usage.JAVA_RUNTIME),
    )
  }
}

val stageComposeTestRuntime =
    tasks.register<Sync>("stageComposeTestRuntime") {
      val aars = composeTestRuntimeAar
      from(provider { zipTree(aars.singleFile) }) {
        include("classes.jar")
        rename("classes.jar", "compose-runtime.jar")
      }
      into(layout.buildDirectory.dir("compose-test-runtime"))
    }

tasks.withType<Test>().configureEach {
  useJUnitPlatform()
  // Real inputs, not just dependsOn: a changed plugin or runtime jar must re-run tests.
  inputs.files(stageComposeTestRuntime)
  inputs.files(composeCompilerPlugin)
  systemProperty(
      "quickbuild.test.composeRuntimeJar",
      layout.buildDirectory
          .dir("compose-test-runtime")
          .get()
          .asFile
          .resolve("compose-runtime.jar")
          .absolutePath,
  )
  jvmArgumentProviders.add(
      CommandLineArgumentProvider {
        listOf("-Dquickbuild.test.composePluginJar=${composeCompilerPlugin.singleFile.absolutePath}")
      },
  )

  // Fail-if-skipped switch for the toolchain-gated tests (aapt2/d8/Compose). Opt in with
  // REQUIRE_BUILD_TOOLCHAIN=1 (env) or -PrequireBuildToolchain: TestSdk then throws from its
  // @EnabledIf predicates when the toolchain is absent, failing the tests instead of skipping.
  val requireToolchain =
      providers.environmentVariable("REQUIRE_BUILD_TOOLCHAIN").orNull == "1" ||
          providers.gradleProperty("requireBuildToolchain").isPresent
  systemProperty("quickbuild.test.requireToolchain", requireToolchain.toString())
  if (requireToolchain) {
    ignoreFailures = false
  }
}

dependencies {
  // The wire DTOs/constants, shared with the IDE client so both sides compile against one
  // protocol definition. api: the router/handler signatures expose them.
  api(projects.quickbuild.protocol)

  implementation("org.jetbrains.kotlin:kotlin-build-tools-api:$kotlinToolsVersion")
  implementation("com.google.code.gson:gson:2.13.1")
  // ACC_FINAL stripping on recompiled payload classes (proxies extend user classes).
  implementation("org.ow2.asm:asm:9.9")

  // kotlin-compiler-runner only drives a separate compile-daemon JVM over RMI, which this daemon
  // never does; do not also exclude kotlin-daemon-embeddable or kotlin-reflect, which look just
  // as unused but break every real compile.
  runtimeOnly("org.jetbrains.kotlin:kotlin-build-tools-impl:$kotlinToolsVersion") {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-compiler-runner")
  }
  // Align the transitives the compiler POM drags in (kotlin-reflect 1.6.10, coroutines 1.8.0)
  // with the Kotlin version the daemon is built for, matching the compiler's own runtime.
  runtimeOnly("org.jetbrains.kotlin:kotlin-reflect:$kotlinToolsVersion")
  runtimeOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.10.2")

  // Staged next to the daemon jar on device and passed as -Xplugin when the user project uses
  // Compose.
  composeCompilerPlugin("org.jetbrains.kotlin:kotlin-compose-compiler-plugin-embeddable:$kotlinToolsVersion")
  // The compose compile tests resolve a classpath from this; classes.jar is extracted from the
  // AAR at build time and never shipped.
  composeTestRuntimeAar("androidx.compose.runtime:runtime-android:1.7.6")

  testImplementation(libs.tests.junit.jupiter)
  testImplementation(libs.tests.google.truth)
  // ClassOpener parity pin (the plugin's ClassOpener and the daemon's FinalStripper must
  // produce identical bytes; test-only, and no cycle - the plugin does not depend on the daemon).
  testImplementation(projects.tooling.plugin)
  // Shared offline-guard scanner.
  testImplementation(testFixtures(projects.quickbuild.protocol))
  testRuntimeOnly(libs.tests.junit.platformLauncher)
}

/** Single runnable jar; the runtime classpath is staged next to it on device. */
val daemonJar =
    tasks.register<Jar>("daemonJar") {
      archiveBaseName.set("quickbuild-daemon")
      // No project version suffix: the IDE and the manifest Class-Path refer to the bare name.
      archiveVersion.set("")
      // Not build/libs: the default jar task also writes quickbuild-daemon.jar there, and two
      // tasks sharing one archive path trips Gradle's implicit-dependency validation in any
      // consumer (:app:quickBuildDaemonZip).
      destinationDirectory.set(layout.buildDirectory.dir("daemon-jar"))
      manifest {
        attributes["Main-Class"] = "com.tom.rv2ide.quickbuild.daemon.DaemonMain"
        attributes["Class-Path"] =
            configurations.runtimeClasspath
                .get()
                .files
                .joinToString(" ") { it.name }
      }
      from(sourceSets.main.get().output)
    }

// The manifest Class-Path above names the runtime jars by FILE NAME, resolved relative to the
// jar's own directory. This stages a complete runnable layout (jar + deps side by side) so
// `java -jar build/daemon/quickbuild-daemon.jar` works with no manual copy step.
tasks.register<Sync>("stageDaemon") {
  from(daemonJar)
  from(configurations.runtimeClasspath)
  // Staged next to the daemon jar under a stable name; the daemon passes it as -Xplugin when
  // Compose is enabled.
  from(composeCompilerPlugin) { rename { "compose-compiler-plugin.jar" } }
  into(layout.buildDirectory.dir("daemon"))
}

// Packs the staged daemon layout for on-demand download: not bundled in the APK (≈62 MB, mostly
// kotlin-compiler-embeddable); ReleaseAssets.QUICKBUILD_DAEMON pins this file name and its sha256.
// Upload with tools/publish-optional-components.ps1 (GitHub android-acs + Gitee android-acs).
tasks.register<Zip>("quickBuildDaemonZip") {
  description = "Packs the staged Quick Build daemon as quickbuild-daemon-v1.zip for component release"
  group = "distribution"
  dependsOn("stageDaemon")
  from(layout.buildDirectory.dir("daemon"))
  archiveFileName.set("quickbuild-daemon-v1.zip")
  destinationDirectory.set(layout.buildDirectory.dir("distributions"))
  isPreserveFileTimestamps = false
  isReproducibleFileOrder = true
}
