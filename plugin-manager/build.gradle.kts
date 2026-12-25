import com.tom.rv2ide.build.config.BuildConfig

plugins {
  id("com.android.library")
  id("kotlin-android")
}

android {
  namespace = "org.appdevforall.codeonthego.plugins.manager"

  lint { abortOnError = false }
}

kotlin {
  compilerOptions {
    optIn.add("org.appdevforall.codeonthego.plugins.base.InternalPluginApi")
  }
}

dependencies {
  api(projects.pluginApi)

  implementation(projects.core.actions)
  implementation(projects.core.common)
  implementation(projects.core.documentation)
  implementation(projects.core.idetooltips)
  implementation(projects.logging.logger)
  implementation(projects.utilities.lookup)
  implementation(projects.utilities.preferences)
  implementation(projects.core.resources)
  implementation(projects.utilities.shared)
  implementation(projects.core.projects)
  implementation(project(":event:eventbus"))
  implementation(project(":event:eventbus-events"))

  implementation(libs.androidx.appcompat)
  implementation(libs.google.gson)
  implementation("org.apache.commons:commons-compress:1.27.1")
  implementation("org.tukaani:xz:1.9")

  testImplementation(libs.tests.junit)
  testImplementation(libs.tests.google.truth)
  testImplementation(libs.tests.robolectric)
}
