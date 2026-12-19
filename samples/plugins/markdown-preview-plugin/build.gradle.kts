plugins {
    id("com.android.application") version "9.2.0"
    id("org.appdevforall.codeonthego.plugins.build")
}

android {
    namespace = "com.example.markdownpreview"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.example.markdownpreview"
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
}

pluginBuilder {
    pluginName = "markdown-preview-plugin"
    pluginVersion = "1.0.0"
}
