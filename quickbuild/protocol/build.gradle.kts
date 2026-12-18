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
  // Publishes src/testFixtures as a variant consumable by the other quickbuild modules' tests.
  id("java-test-fixtures")
}

description =
    "Quick Build daemon wire-protocol model: request/response DTOs and protocol constants shared by the daemon and the IDE client (ported from CodeOnTheGo ADFA-4128)"

dependencies {
  testImplementation(libs.tests.junit.jupiter)
  testImplementation(libs.tests.google.truth)
  testRuntimeOnly(libs.tests.junit.platformLauncher)
}

tasks.withType<Test>().configureEach {
  useJUnitPlatform()
}
