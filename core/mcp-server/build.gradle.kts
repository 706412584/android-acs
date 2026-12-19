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
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

@Suppress("JavaPluginLanguageLevel")
plugins {
    id("java-library")
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.kover)
}

dependencies {
    api(projects.core.aiTool)

    // org.json is provided by the Android framework at runtime; see core/ai-tool-api
    // for the rationale behind compileOnly.
    compileOnly(libs.org.json)

    testImplementation(libs.org.json)
    testImplementation(libs.tests.junit.jupiter)
    testRuntimeOnly(libs.tests.junit.platformLauncher)
}

// Source files contain non-ASCII (Chinese) literals asserted on in unit tests. The build
// JVM defaults to GBK on Chinese Windows, which would corrupt them at compile time.
tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

// main 源码编译目标锁到 Java 8 的 API 面（同 core/ai-tool）：本模块最终跑在 Android 上，
// use of Java 9+ APIs（List.of / String.isBlank 等）只有在真机上才会暴露。
tasks.named<JavaCompile>("compileJava") {
    options.release = 8
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    systemProperty("file.encoding", "UTF-8")
}
