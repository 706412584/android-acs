plugins {
  id("com.android.application") version "9.2.0"
  id("org.appdevforall.codeonthego.plugins.build")
}

android {
  namespace = "com.example.ubuntupythonservice"
  compileSdk = 37
  compileSdkMinor = 2

  defaultConfig {
    applicationId = "com.example.ubuntupythonservice"
    minSdk = 26
    targetSdk = 28
    versionCode = 1
    versionName = "1.0.0"
  }

  lint {
    checkReleaseBuilds = false
    abortOnError = false
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  compileOnly("org.appdevforall.codeonthego:plugin-api:1.0.0")
  // Fragment 运行时由宿主提供（plugin-api 对 fragment-ktx 同样是 compileOnly）。
  compileOnly("androidx.fragment:fragment:1.6.2")
  // 协程运行时由宿主提供；plugin-api 以 api 依赖了 kotlinx-coroutines-core。
  compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
}

configurations.all {
  resolutionStrategy {
    // 仓库离线缓存对齐：fragment 1.6.2 默认传递的旧版 AAR 未缓存，提升到已缓存版本。
    force(
      "androidx.core:core:1.13.1",
      "androidx.core:core-ktx:1.13.1",
      "androidx.annotation:annotation:1.3.0",
      "androidx.annotation:annotation-experimental:1.4.0",
    )
  }
}

pluginBuilder {
  pluginName = "ubuntu-python-service-plugin"
  pluginVersion = "1.0.0"
}
