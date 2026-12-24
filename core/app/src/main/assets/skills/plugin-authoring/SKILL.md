---
name: plugin-authoring
description: 要创建、修改、打包或安装 AndroidIDE-ACS 插件（.cgp）时用——工程结构、plugin.json 字段、扩展点写法、构建/签名/离线配置、AI 插件工具闭环（plugin_validate/plugin_build/plugin_install/plugin_logs）与发布市场步骤。
---

# 编写 AndroidIDE-ACS 插件

`.cgp` 就是一个插件 APK：宿主用 `DexClassLoader` 加载它，读取 APK 根目录的 `plugin.json`（或 `META-INF/plugin.json`）。
插件运行在宿主进程/Uid 内，能访问宿主的文件与 Keystore；只安装可信来源的插件。

## 最小工程结构

```
my-plugin/
├── build.gradle.kts
├── settings.gradle.kts
├── gradle/wrapper/...                 # IDE 识别项目需要 gradle-wrapper.properties（或提供 libs/plugin-api.jar）
└── src/main/
    ├── AndroidManifest.xml            # <manifest xmlns:android=...><application/></manifest>
    ├── resources/plugin.json          # 打包后位于 APK 根目录
    ├── assets/                        # 需要用 context.resources.openPluginAsset("路径") 读取
    └── kotlin/com/example/myplugin/MyPlugin.kt
```

资源读取：`src/main/resources/` 用 `openPluginResource()` / `getPluginResource()`；
`src/main/assets/`（如图标、模型、工具链）用 `openPluginAsset("相对路径")`。
`AndroidManifest.xml` 只需空的 `<manifest>` + `<application/>`；**不要**在 manifest 里写 `plugin.*` meta-data
（一旦有 `plugin.main_class` meta-data，宿主会优先按 manifest 解析并忽略 plugin.json，别混用）。

## plugin.json

```json
{
  "id": "example.my-plugin",
  "name": "My Plugin",
  "version": "1.0.0",
  "description": "一句话说明插件做什么",
  "name_zh": "我的插件",
  "description_zh": "一句话说明插件做什么（中文）",
  "author": "your-name",
  "main_class": "com.example.myplugin.MyPlugin",
  "min_ide_version": "1.0.0",
  "permissions": [],
  "extensions": []
}
```

- **宿主必填**：`id`、`name`、`version`、`main_class`、`min_ide_version`（缺任一无法加载）；
  市场还要求 `description`、`author` 非空。
- `id` 规则 `^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$`（市场同此正则；宿主还会拒绝含路径/`oat` 等危险 id）。
- `main_class` 必须是 public、有无参构造的 `IPlugin` 实现类；主类加载失败会被记入 loadError。
- 可选：`max_ide_version`、`dependencies`（插件 id 列表，依赖未启用时阻止激活）、
  `icon_day` / `icon_night`（APK 内路径，如 `assets/icon_day.png`）、
  `name_zh` / `description_zh`（中文环境优先显示，缺省回退英文；市场索引对应 `nameZh`/`descriptionZh`）。
- `permissions` 只能从这 10 个 key 取：`filesystem.read`、`filesystem.write`、`network.access`、
  `system.commands`、`ide.settings`、`project.structure`、`native.code`、`ide.environment.write`、
  `debugger.endpoints`、`ubuntu.services`。**未知 key 会让 PluginSecurityManager 拒绝整个插件加载**。
  常见对应：`system.commands` 控制 shell/带参 Gradle 任务/外部 LSP 进程；
  `native.code` 是打包 `.so` 的必需项（否则加载时拒绝）；`ide.environment.write` 放开 SDK/NDK/缓存目录写入；
  `ubuntu.services` 放开 `IdeUbuntuService`（Ubuntu/proot 一次性命令与插件私有常驻服务；旧宿主会以未知 key 拒绝）。

**在 Ubuntu 里跑命令/本地服务（`IdeUbuntuService`）**：需要 `ubuntu.services`（`startService` 另需
`system.commands`），宿主须已安装 Ubuntu rootfs 且当前有打开的项目：

```kotlin
val ubuntu = context.services.get(IdeUbuntuService::class.java) ?: return
val cmd = ubuntu.runCommand("python3 --version")                 // UbuntuCommandResult
val started = ubuntu.startService(
    id = "http",
    command = "python3 -m http.server 18081 --bind 127.0.0.1",
    port = 18081,                                               // 只探测 127.0.0.1，命令需自行绑定回环
)
val status = ubuntu.status("http")
val logs = ubuntu.logs("http", 50)                              // 轮询；不是流式
ubuntu.stopService("http")
```

- 服务 id 仅在插件内有效；不写入全局 `services.json`、不出现在全局服务列表/AI 工具，不持久化、不自动重启。
- 工作目录默认项目根，相对路径相对项目根且不得越出；未打开项目返回 `Failed(NO_PROJECT)`。
- 插件禁用/卸载时停止服务并取消进行中的命令；禁用期间除 `isUbuntuReady` 外调用抛 `CancellationException`。
- 宿主与插件同 UID，权限是声明式访问控制而非沙箱；完整示例见
  `samples/plugins/ubuntu-python-service-plugin`。

### 扩展点写法（重要）

**`plugin.json` 的 `extensions` 数组当前不被宿主消费**（加载时硬编码为空表）。
要把插件注册为某个扩展，直接让主类同时实现对应接口：

```kotlin
class MyPlugin : IPlugin, SnippetExtension, EditorDecorationProvider { ... }
```

可用扩展接口在 `org.appdevforall.codeonthego.plugins.extensions`（均继承 `IPlugin`）：
`EditorDecorationProvider`、`SnippetExtension`、`LanguageExtension`、`DocumentationExtension`、
`BuildActionExtension`、`ProjectSearchExtension`、`ProjectExtension`、`SettingsExtension`、
`EditorTabExtension`、`FileOpenExtension`、`UIExtension` 等；各扩展当前宿主消费程度见 `docs/plugin-api.md`。
`build_actions` 可以直接写在 `plugin.json` 里由宿主读取（`PluginBuildActionManager`）。

**文件预览/渲染类插件**：实现 `FileOpenExtension`，在 `handleFileOpen` 中优先调用
`context.services.get(IdeUIService::class.java).openEditorTab(pluginId, fragmentClassName, title, file = file)`
在编辑器标签栏内打开插件 Fragment（与代码文件标签共存，可切换/关闭；同一文件复用已有标签）；
旧宿主返回 false 时回退 `openPluginScreen(...)` 全屏页面。插件 Fragment 需 public 无参构造，
工程加 `compileOnly("androidx.fragment:fragment:1.6.2")`；完整示例见 `samples/plugins/markdown-render-plugin`。

### 最小插件类

```kotlin
package com.example.myplugin

import org.appdevforall.codeonthego.plugins.IPlugin
import org.appdevforall.codeonthego.plugins.PluginContext

class MyPlugin : IPlugin {
  private var context: PluginContext? = null

  override fun initialize(context: PluginContext): Boolean {
    this.context = context
    return true
  }

  override fun activate(): Boolean {
    context?.logger?.info("My plugin active")
    return true
  }

  override fun deactivate(): Boolean = true

  override fun dispose() {}
}
```

## settings.gradle.kts

仓库内开发（`includeBuild` 指向 `plugin-api/plugin-builder`）：

```kotlin
pluginManagement {
  includeBuild("../../plugin-api/plugin-builder") // 相对路径按实际位置调整
  repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
  repositories { google(); mavenCentral() }
}
rootProject.name = "my-plugin"
```

离线/设备端（不能 `includeBuild`）：从 GitHub/Gitee `plugin-api-latest` Release 取 `plugin-maven-repo.zip`
（内含 `org.appdevforall.codeonthego:plugin-api:1.0.0` 与 builder Maven 坐标），解压到本地目录，
**同一仓库要同时加进 `pluginManagement.repositories` 和 `dependencyResolutionManagement.repositories`**，
并给 builder 插件补上 version：

```kotlin
pluginManagement {
  repositories {
    maven { url = uri("/path/to/plugin-maven-repo") }
    google(); mavenCentral(); gradlePluginPortal()
  }
}
dependencyResolutionManagement {
  repositories {
    maven { url = uri("/path/to/plugin-maven-repo") }
    google(); mavenCentral()
  }
}
rootProject.name = "my-plugin"
```

```kotlin
plugins {
  id("com.android.application") version "9.2.0"
  id("org.appdevforall.codeonthego.plugins.build") version "1.0.0" // 仅离线/无 includeBuild 时需要 version
}
```

## build.gradle.kts

```kotlin
plugins {
  id("com.android.application") version "9.2.0"
  id("org.appdevforall.codeonthego.plugins.build")
}

android {
  namespace = "com.example.myplugin"
  compileSdk = 37
  compileSdkMinor = 2
  defaultConfig {
    applicationId = "com.example.myplugin"
    minSdk = 26
    targetSdk = 28
    versionCode = 1          // 每次发版 +1
    versionName = "1.0.0"    // 与 plugin.json / pluginVersion 保持一致
  }
  signingConfigs {
    create("plugin") {
      storeFile = file(System.getenv("PLUGIN_KEYSTORE") ?: "plugin.keystore")
      storePassword = System.getenv("PLUGIN_STORE_PASSWORD") ?: ""
      keyAlias = System.getenv("PLUGIN_KEY_ALIAS") ?: "plugin"
      keyPassword = System.getenv("PLUGIN_KEY_PASSWORD") ?: ""
    }
  }
  buildTypes {
    release { signingConfig = signingConfigs.getByName("plugin") }
  }
  lint { checkReleaseBuilds = false; abortOnError = false }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
}

kotlin { jvmToolchain(17) }

dependencies {
  compileOnly("org.appdevforall.codeonthego:plugin-api:1.0.0")
}

pluginBuilder {
  pluginName = "my-plugin"
  pluginVersion = "1.0.0"
}
```

### 签名与版本（必读）

- **必须配置签名**：不配 `signingConfigs` 的 release 包是未签名的，首次可安装，但以后覆盖安装/升级会因
  “签名不一致（取不到签名摘要）”被拒。升级必须用**同一把密钥**；debug 包与 release 包证书不同，不能互相覆盖。
- **三处版本独立、需手动同步**：`src/main/resources/plugin.json` 的 `version`、`android.defaultConfig.versionName`、
  `pluginBuilder.pluginVersion`。builder 只写 `assets/cgp-build.properties` provenance，不改 `plugin.json`。
  市场校验要求包内 `plugin.json.version` 与仓库副本一致。
- **debug 包强制图标**：可调试变体（`assemblePluginDebug` 产物 `<pluginName>-debug.cgp`）必须在 `plugin.json`
  声明 `icon_day`、`icon_night`，且 APK 内存在对应 ZIP 条目（如 `assets/icon_day.png`），否则安装被拒并删除包。

## 构建与 AI 工具闭环

优先用 AI 的插件开发工具（自动定位 `build/plugin` 产物、带校验与确认）：

1. `plugin_validate` `{path}`：校验清单/兼容性/签名/依赖与三处版本一致性，返回 sha256 与大小（只读、免确认）。
2. `plugin_build` `{variant: "release" | "debug"}`：经 Gradle 工具服务执行 `assemblePlugin` / `assemblePluginDebug`，
   返回 `cgpPath`、`sha256` 与清单摘要（需确认）。**不要用 `quick_build` 构建插件工程**（Quick Build 明确拒绝插件工程），
   也无需用 `gradle_build`（它只找 APK 路径，找不到 `.cgp`）。
3. `plugin_install` `{action: "install", path: "<cgpPath>"}`：预检 → 签名一致性 → 备份旧版 → 安装 → 失败自动回滚
   （逐次确认）。`action=status/enable/disable/uninstall` 管理已安装插件（`id` 参数）。
4. `plugin_logs` `{id: "example.my-plugin", level: "info"}`：读取插件日志（logger 为 `Plugins`，消息带 `[id]` 前缀）
   以及启用/加载错误/崩溃计数（只读、免确认）。重装后确认日志出现 `Successfully loaded and activated plugin`。

手动/PC 构建：`./gradlew assemblePlugin`（release）或 `./gradlew assemblePluginDebug`（debug）。
产物只保留在 `build/plugin/<pluginName>.cgp`（debug 为 `-debug.cgp`），`build/outputs/apk/` 下的 APK 会被移走并删除。
新工程没有 `gradlew` 时用仓库根 `gradlew -p <plugin-dir> assemblePlugin --offline` 或直接用 `plugin_build`。
`plugin-builder` 自动分配 `--package-id` 写 `assets/cgp-build.properties`；不用 builder 时需把 `plugin.json`
放 APK **根目录**并自行处理资源和签名。

安装后的状态/日志：手动入口是 设置 → 工作方式 → 插件管理（或 `从文件安装插件`）；
崩溃计数 `files/plugin_crash_counts.properties`（连续 3 次崩溃自动禁用），启用状态 `files/plugin_states.properties`。

示例可参考仓库 `samples/plugins/`：`ai-echo-backend`（LLM 后端）、`ai-echo-tools`（工具来源）、
`markdown-preview-plugin`（编辑器装饰）、`markdown-render-plugin`（编辑器标签内 Markdown 渲染预览）、
`ubuntu-python-service-plugin`（Ubuntu 命令与本地 Python HTTP 服务）。

## 发布到插件市场

仓库：`706412584/android-acs-plugins`（Gitee 镜像 `wu-yongchengsvip_admin/android-acs-plugins`）。

1. 提交 `plugins/<id>/plugin.json`（与包内同一份清单）与 `plugins/<id>/<文件名>.cgp`（目录名必须等于 id，
   目录内恰好一个 `.cgp`；文件名不限）。APK 根目录必须有 `plugin.json`（市场校验不接受仅 `META-INF/plugin.json`）。
2. 市场校验（`tools/validate.py`）：`id` 正则、`name/version/description/author/main_class` 非空、version 为语义化版本、
   包 ≤ 20MB、ZIP 无绝对路径/`..`、包内 `id`/`version` 与目录 `plugin.json` 一致。提交前本地自检：
   `python tools/validate.py plugins/<id>`。当前 CI（`validate.yml`）只跑这一步，**不**自动检查版本单调与 SHA-256。
3. 合并到 master 后 `build_index.py --upload` 生成 `index.json` 与 `checksums.txt`，上传 `.cgp` 到 `plugins-v1` Release；
   `mirror_gitee.py` 同步代码与 Release 附件到 Gitee。客户端市场按 `index.json` 的 sha256/大小校验下载。
4. `trust`：id 写进 `.github/verified-plugins.txt` 为 `verified`，否则 `community`；被举报进黑名单为 `disputed`。
   可选 `category` 与 `name_zh`/`description_zh` 也会进入索引（`nameZh`/`descriptionZh`）。
