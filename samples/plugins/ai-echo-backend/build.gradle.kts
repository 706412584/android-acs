plugins {
    id("com.android.application") version "9.2.0"
    id("org.appdevforall.codeonthego.plugins.build")
}

android {
    namespace = "com.example.aiecho"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.example.aiecho"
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
    // 仓库内开发：includeBuild 的 plugin-api 尚未发布到 Maven 时，可改用
    //   compileOnly(project(":plugin-api"))
    // 并把 settings.gradle.kts 的 includeBuild 换成本仓库 plugin-api 工程。
    compileOnly("org.appdevforall.codeonthego:plugin-api:1.0.0")
}

pluginBuilder {
    pluginName = "ai-echo-backend"
    pluginVersion = "1.0.0"
}
