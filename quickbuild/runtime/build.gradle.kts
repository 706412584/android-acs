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

import com.tom.rv2ide.build.config.BuildConfig

plugins {
  id("com.android.library")
  id("kotlin-android")
}

description =
  "Quick Build runtime embedded in generated proxy apps: binds to the IDE, receives payload fds, hot-reloads (ported from CodeOnTheGo ADFA-4128)"

// The IDE stages this AAR into its assets and the device reads it by name, so pin the archive
// name instead of inheriting the module name.
base.archivesName.set("quickbuild-runtime")

android {
  namespace = "${BuildConfig.packageName}.quickbuild.runtime"

  defaultConfig {
    // Runs inside apps BUILT WITH the IDE, not inside the IDE itself. Templates default to
    // minSdk 21, so declaring the IDE's minSdk (26) here makes every newly created project
    // fail manifest merge during Quick Build provisioning:
    //   uses-sdk:minSdkVersion 21 cannot be smaller than version 26 declared in library
    // The runtime guards its API 26 dependencies itself (PayloadStore stays inert below O),
    // so the AAR may declare 21 and still be injected into any user project.
    minSdk = 21
    // The AAR is injected into arbitrary user projects (which may compile against older SDKs);
    // keep its AAR metadata compatible instead of inheriting the IDE's compileSdk 37.2.
    aarMetadata {
      minCompileSdk = 26
    }
  }

  compileOptions {
    // Java-only and Java 8, like :logging:logsender - the AAR is injected into user projects and
    // must not drag kotlin-stdlib or any other dependency in.
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
    // The runtime AAR is pure Java 8 with no desugared library calls; requiring core library
    // desugaring in the consuming app would reject every project that does not enable it.
    isCoreLibraryDesugaringEnabled = false
  }

  buildFeatures {
    aidl = true
    viewBinding = false
    buildConfig = false
  }
}

// JVM unit tests for the plain-Java payload logic (generation gate, metadata/component map
// parsing, asset extraction).
tasks.withType<Test>().configureEach {
  useJUnitPlatform()
}

dependencies {
  testImplementation(libs.tests.junit.jupiter)
  testImplementation(libs.tests.google.truth)
  // Shared offline-guard scanner. Test-only: this never reaches the AAR, so the module's
  // no-kotlin-stdlib rule still holds.
  testImplementation(testFixtures(projects.quickbuild.protocol))
  testRuntimeOnly(libs.tests.junit.platformLauncher)
}
