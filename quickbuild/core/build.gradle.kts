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

android {
  namespace = "${BuildConfig.packageName}.quickbuild"

  buildFeatures {
    aidl = true
  }

  // AndroidProjectWatcherTest constructs the real watcher on the JVM: FileObserver's stubs then
  // no-op (inotify inert) while the poll/coalesce pipeline runs for real.
  testOptions.unitTests.isReturnDefaultValues = true

  sourceSets {
    named("main") {
      // The deploy-channel AIDL lives in :quickbuild:runtime (the proxy app side). Compile the
      // SAME .aidl here instead of depending on that module: its manifest declares the proxy
      // app's keep-alive service and queries, which must never merge into the IDE's own APK.
      aidl.srcDir("../runtime/src/main/aidl")
    }
  }
}

tasks.withType<Test>().configureEach {
  useJUnitPlatform()
}

dependencies {
  // Wire DTOs/constants shared with the daemon (single protocol definition). api, not
  // implementation: CompileOutput.stats, DexOutput.stats and DaemonReply.BuildFailed.stats put
  // its types on this module's public surface.
  api(projects.quickbuild.protocol)

  implementation(libs.common.kotlin.coroutines.android)
  implementation(libs.google.gson)
  // slf4j-api: binding is provided by :logging:logger (logback-android) in the app.
  implementation(libs.tooling.slf4j)

  testImplementation(libs.tests.junit.jupiter)
  testImplementation(libs.tests.google.truth)
  testImplementation(libs.tests.kotlinx.coroutines)
  // Shared offline-guard scanner (OfflineNetworkGuardTest).
  testImplementation(testFixtures(projects.quickbuild.protocol))
  testRuntimeOnly(libs.tests.junit.platformLauncher)
}
