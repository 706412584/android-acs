/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
*/

import com.tom.rv2ide.build.config.AGP_VERSION_MINIMUM
import com.tom.rv2ide.build.config.BuildConfig
import com.tom.rv2ide.build.config.ProjectConfig

plugins {
    id("java-gradle-plugin")
    id("org.jetbrains.kotlin.jvm")
    id("maven-publish")
}

description = "Gradle Plugin for projects that are built with AndroidCS"

dependencies {
    implementation(projects.tooling.pluginConfig)
    implementation(projects.utilities.buildInfo)

    // AGP 只在编译期需要：用户工程运行时由 Gradle/AGP 提供，不随插件 JAR 分发
    // （避免把 AGP 及其传递依赖带进插件运行时/测试 classpath；07a P5 / CoGo 同做法）。
    //
    // 02 Quick Build：QuickBuildPlugin 用到 ScopedArtifacts / ApplicationVariantImpl 等
    // AGP 9.2 API，因此编译面取仓库 AGP 版本；旧 AGP 工程不受影响——QuickBuildPlugin 只在
    // `-Pacs.quickbuild.enabled=true` 时按类名反射 apply（见 AndroidIDEGradlePlugin）。
    compileOnly(libs.android.gradle.plugin)

    // ClassOpener（ACC_FINAL 清除）用到 ASM；与 daemon 的 FinalStripper 逐字节一致。
    implementation(libs.asm)

    testImplementation(gradleTestKit())
    testImplementation(libs.tests.junit.jupiter)
    testImplementation(libs.tests.google.truth)
    testRuntimeOnly(libs.tests.junit.platformLauncher)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

gradlePlugin {
    website.set(ProjectConfig.REPO_URL)
    vcsUrl.set(ProjectConfig.REPO_URL)

    plugins {
        create("gradlePlugin") {
            id = BuildConfig.packageName
            implementationClass = "${BuildConfig.packageName}.gradle.AndroidIDEGradlePlugin"
        }
        create("logsenderPlugin") {
          id = "${BuildConfig.packageName}.logsender"
          implementationClass = "${BuildConfig.packageName}.gradle.LogSenderPlugin"
          displayName = "AndroidIDE LogSender Gradle Plugin"
          description = "Gradle plugin for applying LogSender-specific configuration to projects that are built with AndroidIDE"
          tags.set(setOf("androidide", "logsender"))
        }
    }
    
}

// Ensure normal JAR task runs
tasks.named<Jar>("jar") {
    archiveBaseName.set("androidide-plugin")
}

/**
 * 02 Quick Build：打进 APK assets 的 Quick Build Gradle 插件 fat jar（插件类 + 依赖，
 * 含 ASM 与 plugin-config / build-info）。设备上由 Quick Build 专用 init script 加入
 * root buildscript classpath，不依赖 Maven Central 的不可变 1.0.0 构件。
 */
val quickBuildPluginJar by tasks.registering(Jar::class) {
    archiveBaseName.set("acs-quickbuild-plugin")
    archiveVersion.set("")
    destinationDirectory.set(layout.buildDirectory.dir("quickbuild-plugin"))
    from(sourceSets.main.get().output)
    from(provider {
        configurations.runtimeClasspath.get().map { zipTree(it) }
    })
    // The runtime classpath holds project outputs (plugin-config, build-info): declare the
    // producing tasks so Gradle does not flag an implicit dependency.
    dependsOn(configurations.runtimeClasspath)
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}
