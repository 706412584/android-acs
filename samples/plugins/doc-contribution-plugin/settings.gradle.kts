// 独立示例插件工程：仓库内用 includeBuild 解析 plugin-builder；
// 离线/设备端把 plugin-maven-repo.zip 解压后的本地仓库放到 build/plugin-sdk/plugin-maven-repo
// （或改下面的路径），即可解析 org.appdevforall.codeonthego:plugin-api:1.0.0 与 builder marker。
pluginManagement {
  includeBuild("../../../plugin-api/plugin-builder")
  repositories {
    val localRepo = file("../../../build/plugin-sdk/plugin-maven-repo")
    if (localRepo.isDirectory) maven { url = uri(localRepo) }
    google()
    mavenCentral()
    gradlePluginPortal()
  }
}

dependencyResolutionManagement {
  repositories {
    val localRepo = file("../../../build/plugin-sdk/plugin-maven-repo")
    if (localRepo.isDirectory) maven { url = uri(localRepo) }
    google()
    mavenCentral()
  }
}

rootProject.name = "doc-contribution-plugin"
