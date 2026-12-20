// 独立示例插件工程：在仓库内可直接构建；离线/设备端改为从 plugin-maven-repo.zip 解析坐标。
pluginManagement {
    includeBuild("../../../plugin-api/plugin-builder")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // 设备端/离线：把 plugin-maven-repo.zip 解压到本地仓库后加入 maven(url = ...)。
    }
}

rootProject.name = "markdown-render-plugin"
