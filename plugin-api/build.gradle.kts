import com.tom.rv2ide.build.config.BuildConfig

plugins {
  id("com.android.library")
  id("kotlin-android")
  id("kotlin-parcelize")
}

android {
  namespace = "org.appdevforall.codeonthego.plugins.api"
}

kotlin {
  compilerOptions {
    // Emit metadata every supported on-device Kotlin compiler can read (<= 2.0.0), so a
    // device still on an older bundled toolchain keeps working after a KOTLIN_VERSION bump.
    apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_0)
    languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_0)
    jvmDefault.set(org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.ENABLE)
  }
}

dependencies {
  compileOnly(libs.androidx.appcompat)
  compileOnly(libs.androidx.fragment.ktx)
  compileOnly(libs.google.material)

  api(libs.common.kotlin.coroutines.core)

  implementation(libs.tooling.slf4j)
  implementation(libs.snakeyaml.engine)

  testImplementation(libs.tests.junit)
  testImplementation(libs.tests.robolectric)
  testImplementation(libs.tests.google.truth)
  testImplementation(libs.androidx.fragment.ktx)
  // 离线测试版本对齐：fragment-ktx 1.6.2 默认解析到 core 1.8.0 / activity-ktx 1.5.1 /
  // concurrent-futures 1.0.0 / annotation-experimental 1.1.0，这些版本的二进制未进离线缓存；
  // 显式提升到已缓存二进制的版本（collection 1.1.0 由 fragment 图带入），避免 `--offline` 解析失败。
  testImplementation(libs.androidx.core)
  testImplementation("androidx.activity:activity-ktx:1.7.2")
  testImplementation("androidx.concurrent:concurrent-futures:1.1.0")
}

tasks.register<Copy>("createPluginApiJar") {
  dependsOn("assembleRelease")
  from(layout.buildDirectory.file("intermediates/aar_main_jar/release/syncReleaseLibJars/classes.jar"))
  into(layout.buildDirectory.dir("libs"))
  rename { "plugin-api-1.0.0.jar" }
}
