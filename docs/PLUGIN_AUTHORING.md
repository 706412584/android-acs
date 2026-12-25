# 插件作者指南（AndroidIDE-ACS）

> 契约参考：[`docs/plugin-api.md`](plugin-api.md)；变更记录：[`PLUGIN_API_CHANGELOG.md`](../PLUGIN_API_CHANGELOG.md)。
> 包名保持 `org.appdevforall.codeonthego.plugins`（与 CodeOnTheGo 插件 ABI 兼容）。

## 1. 插件是什么

`.cgp` 文件就是一个**插件 APK**：宿主用 `DexClassLoader` 加载它，读取 APK 内的 `plugin.json`
（或 `META-INF/plugin.json`）作为清单，按 `main_class` 实例化 `IPlugin`。插件运行在宿主进程内，
**不是**安全沙箱——权限声明是宿主 API 的访问控制，不能阻止反射。

## 2. 最小插件

目录：

```
my-plugin/
  src/main/AndroidManifest.xml
  src/main/java/com/example/myplugin/MyPlugin.kt
  src/main/resources/plugin.json        # 打包进 APK 根目录（或 META-INF/）
  build.gradle.kts
```

`plugin.json`：

```json
{
  "id": "my.plugin",
  "name": "My Plugin",
  "version": "1.0.0",
  "description": "Example plugin",
  "name_zh": "我的插件",
  "description_zh": "示例插件",
  "author": "you",
  "main_class": "com.example.myplugin.MyPlugin",
  "min_ide_version": "1.0.0",
  "permissions": ["filesystem.read"],
  "extensions": []
}
```

`name_zh` / `description_zh` 为可选本地化字段：中文环境下插件管理与插件市场优先显示它们，
缺省回退到 `name` / `description`；市场索引中的键为 `nameZh` / `descriptionZh`。

`MyPlugin.kt`：

```kotlin
package com.example.myplugin

import org.appdevforall.codeonthego.plugins.IPlugin
import org.appdevforall.codeonthego.plugins.PluginContext

class MyPlugin : IPlugin {
  private lateinit var context: PluginContext

  override fun initialize(context: PluginContext): Boolean {
    this.context = context
    return true
  }

  override fun activate(): Boolean {
    context.logger.info("my.plugin activated")
    return true
  }

  override fun deactivate(): Boolean = true
  override fun dispose() {}
}
```

构建（推荐用移植自 CoGo 的 `plugin-builder` Gradle 插件，位于 `plugin-api/plugin-builder`）：

```kotlin
// settings.gradle.kts（开发机 checkout 本仓库时；离线/设备端改用 Maven 坐标，见下）
pluginManagement {
    includeBuild("path/to/android-acs/plugin-api/plugin-builder")
}

// build.gradle.kts
plugins {
    id("com.android.application") version "9.2.0"
    id("org.appdevforall.codeonthego.plugins.build")
}

pluginBuilder {
    pluginName = "my-plugin"   // 输出 build/plugin/my-plugin.cgp
    pluginVersion = "1.0.0"
}
```

- `./gradlew assemblePlugin` / `assemblePluginDebug` 产出 `.cgp`（APK 改名并移出 `outputs/apk/`），
  自动分配 `--package-id`，并在 APK `assets/cgp-build.properties` 写入 provenance
  （`name/version/variant/revision/revision_source/libs_revision/timestamp/timestamp_source`）；
  manifest 可用 `${pluginVersion}` / `${pluginVcsRevision}` / `${pluginBuildTimestamp}` 占位符。
- 离线/设备端按 Maven 坐标构建：`compileOnly("org.appdevforall.codeonthego:plugin-api:1.0.0")`
  与 `org.appdevforall.codeonthego.plugins.build:1.0.0` 从 `plugin-maven-repo.zip` 解出的本地仓库解析
  （资产由 `tools/plugin-sdk-package.py` 打包，手工发布工作流 `.github/workflows/release-plugin-api.yml`
  产出 `plugin-api.jar` / `gradle-plugin.jar` / `plugin-maven-repo.zip` / `checksums.txt` 到
  `plugin-api-latest` Release）。
- 不通过 builder 也可以：直接用 Android Gradle 构建插件 APK，把 `plugin.json` 放进 APK 根
  （或 `META-INF/`），把 APK 改名为 `<id>.cgp`（宿主安装时会按内容重命名为 `<id>-<hash>.cgp`）。

## 3. 安装与调试

1. 设备上打开 **设置 → 工作方式 → 插件管理**（`PluginManagerActivity`）。
2. 「安装插件」选择 `.cgp`；启用后宿主后台 `loadPlugins()` 激活。
3. 日志（`logcat`）中搜索 `PluginManager` / `Plugins`；`plugin.json` 缺必填字段
   （`id/name/version/main_class/min_ide_version`）或权限 key 不在表中会被拒绝。
4. 禁用/卸载会调用 `deactivate()`/`dispose()` 并清理监听器、模板、文档与共享服务。
5. AI 助手内置插件开发工具：`plugin_validate`（清单/兼容性/签名校验，只读）、`plugin_build`
   （`assemblePlugin` / `assemblePluginDebug`）、`plugin_install`（`install/uninstall/enable/disable/status`，
   安装与卸载需逐次确认、失败回滚）、`plugin_logs`（`Plugins` 日志 + loadError/崩溃计数，只读）。
   完整写法与发布规则见 `core/app/src/main/assets/skills/plugin-authoring/SKILL.md`。

## 4. 常用能力

- **宿主服务**：`context.services.get(IdeFileService::class.java)` 等；按权限校验。
- **Ubuntu 命令与本地服务**：`context.services.get(IdeUbuntuService::class.java)` 可在宿主现有
  Ubuntu（proot）环境执行一次性命令（`runCommand`）并管理插件私有常驻服务
  （`startService`/`stopService`/`status`/`list`/`logs`）。清单声明 `ubuntu.services`（除
  `isUbuntuReady` 外所有方法的前提），`startService` 另需 `system.commands`；声明该权限的插件在
  旧宿主会被权限校验以未知 key 拒绝。要求已安装 Ubuntu rootfs 且当前有打开的项目，工作目录必须
  位于项目根内；服务 id 仅在插件内有效，不写入全局 `services.json`、不出现在全局服务列表/AI 工具，
  不持久化也不自动重启；插件禁用或卸载时停止服务并取消进行中的命令（禁用期间调用除
  `isUbuntuReady` 外抛 `CancellationException`），卸载时清理插件日志目录
  `filesDir/ubuntu/plugin-services/<hash>/`。端口只对 `127.0.0.1` 做占用/就绪探测，命令需自行
  `--bind 127.0.0.1`；宿主与插件同 UID，权限是声明式访问控制而非沙箱。完整示例见
  `samples/plugins/ubuntu-python-service-plugin`。
- **工作区事件**：`IdeProjectService.addProjectLifecycleListener(...)`、
  `IdeEditorService.addFileSaveListener(...)`（单后台线程按序回调，注意不要阻塞）。
- **AI 后端**：实现 `LlmInferenceService` 并在 `activate()` 里用 `LlmBackendRegistration.start(backend)`
  注册（可参考 `samples/plugins/ai-echo-backend`）；ACS 宿主会在会话里使用该后端。
  可选能力接口（`instanceof` 询问）：`ToolCallingBackend`、`HistoryCapableBackend`、
  `ReasoningCapableBackend`（`onReasoningDelta` 会显示在助手思考块中；需要结构化原生工具调用时同时实现 `ToolCallingBackend`）。
  **工具来源**：实现 `ToolSourceRegistry.ToolSource` 注册来源（参考 `samples/plugins/ai-echo-tools`），
  宿主会以 `plugin__<provider>__<tool>` 暴露为 agent 工具（默认需用户审批）。
- **语言**：实现 `LanguageExtension`：
  - `grammar = TreeSitterGrammar(...)` 提供 tree-sitter 高亮；
  - `server = LanguageServerDefinition(command = listOf("pylsp"), environment = ..., initializationOptions = ...)`
    提供外部 stdio 语言服务器（需 `system.commands` 权限；命令首项无路径时按 Termux `$PREFIX/bin` 解析）。
    宿主自带的扩展名（java/kt/xml/json/gradle/c/cpp/dart/ts/js 等）拒绝认领。
- **编辑器装饰**：实现 `EditorDecorationProvider.decorate(text, start, end, isDark)` 返回只改前景色的
  `DecorationSpan`（绝对字符下标，落在 `[start,end)`；参考 `samples/plugins/markdown-preview-plugin`）。
- **文件打开接管 / 插件标签页**：实现 `FileOpenExtension.canHandleFileOpen` / `handleFileOpen`，在
  `handleFileOpen` 中优先调用 `context.services.get(IdeUIService::class.java).openEditorTab(pluginId,
  fragmentClassName, title, file = file)` 在编辑器标签栏内打开插件 Fragment 标签（可切换/关闭，
  同文件复用已有标签）；旧宿主返回 false 时回退 `openPluginScreen(...)` 全屏页面（宿主
  `PluginScreenActivity` 负责兜底容器）。参考 `samples/plugins/markdown-render-plugin`（演示 `.md`
  渲染预览；Fragment 需 public 无参构造，依赖 `compileOnly("androidx.fragment:fragment:1.6.2")`）。
- **项目搜索/项目扩展**：实现 `ProjectSearchExtension`（异步返回分区，宿主有界超时、异常隔离）或
  `ProjectExtension`（项目模板/构建动作；宿主以 `plugin.<pluginId>.<id>` 命名空间暴露模板）。
- **文档贡献**：实现 `DocumentationExtension`（tooltip 条目 + 可选 Tier 3 资产目录）；宿主写入
  `documentation.db`，分类 `plugin_<id>`，卸载时清理。Tier 3 资产（`getTier3DocsAssetPath()` 指向
  的 `assets/` 子目录）按 `ContentTypes.compression` 写入：`brotli` 内容类型用数据库
  `CompressionDictionary(id=1)` 共享字典压缩（与离线内容包同一实现，brotli4j q11/w24；
  `text/html` 等在压缩版库为 `brotli`，明文 seed 为 `none`）；数据库声明版本 < 3 时拒绝写入并
  记日志。参考 `samples/plugins/doc-contribution-plugin`（1 条 tooltip + 1 个 Tier 3 页面；
  README 含本地 `plugin-maven-repo` 构建步骤）。可选 `CgtTemplateBuilder` 生成模板并经
  `IdeTemplateService.registerTemplate` 注册（`.cgt` 落到模板目录，向导立即可见，卸载自动清理）。
- **键位**：`UIExtension.getMainMenuItems()` 返回的 `MenuItem.shortcut`（如 `"Ctrl+Shift+P"`）
  作为插件层默认键位；菜单/工具栏动作以 `plugin.<pluginId>.<itemId>` 注册为命令，用户可在
  `~/.androidide/keybindings.json` 中直接绑定或 `-plugin.<pluginId>.<itemId>` 解绑。
- **密钥**：用 `KeystoreSecretStore("acs_plugin_<id>_v1")`（每插件独立 alias）加密 API key；
  不要把明文写入偏好或日志。读取用 `decryptStored` 区分四态。
- **URL 安全**：用 `ServerUrl.parse(baseUrl)` 判断 `locality`/`isCleartext`，公网明文默认拒绝。
- **提示词**：`ai.prompt` 的 `PromptConfig*` / `PromptTemplateEngine`。

## 5. 兼容与限制

- 契约版本 1.0.0；公共面快照 `plugin-api/api/plugin-api.snapshot.txt` 由 CI 校验，作者可据此
  判断可用的 API。破坏性变更会提升 MAJOR 并在 `PLUGIN_API_CHANGELOG.md` 记录。
- `min_ide_version` / `max_ide_version` 由宿主强制校验（宿主版本取 ACS 应用 versionName，
  比较忽略 `+` 构建元数据）；范围外插件加载失败并显示原因。`plugin.dependencies` 中列出的插件
  未启用时，本插件被阻止启用并提示缺失项。
- 宿主已消费：`BuildActionExtension` / manifest `build_actions`（工具栏构建动作，运行中再点取消；
  `toolbarActionsToHide()` 可隐藏 `BUILD_HIDEABLE` 白名单内的内置动作）、`SnippetExtension`、
  `LanguageExtension`（语法 + 外部 LSP）、`EditorDecorationProvider`、`FileOpenExtension`
  （文件打开接管 + `openPluginScreen` 插件页面）、`ProjectSearchExtension`
  数据层、`ProjectExtension` 数据层、`UIExtension` 键位/命令、`IdeTerminalService` 终端桥、
  模板/文档/AI 服务、`QuickBuild` 契约。
- 宿主尚未消费：`EditorExtension`（契约冻结）；`ProjectSearchExtension` 搜索面板分区展示与
  `ProjectExtension` 模板向导 UI 随 UI 会话接入。
- 示例插件：`samples/plugins/ai-echo-backend`、`samples/plugins/ai-echo-tools`、
  `samples/plugins/markdown-preview-plugin`、`samples/plugins/markdown-render-plugin`、
  `samples/plugins/doc-contribution-plugin`（均可 `./gradlew assemblePlugin` 产出 `.cgp`）。
- 插件运行在宿主进程/UID，共享宿主 Keystore 与文件系统；请只安装可信来源的 `.cgp`。

## 6. 投稿到插件市场

- 在 App 内「插件管理 → 插件市场 → 插件投稿」登录 GitHub（Device Flow，统一 scope
  `repo workflow`，与云编译 / AI GitHub 工具共享登录态），
  选择 `.cgp` 后本地预检（id/version/必填字段/≤20MB/zip 路径安全/版本须大于上游已发布版本），
  随后 App 会自动 fork `706412584/android-acs-plugins`、在 `submission/<id>-<version>` 分支上提交
  `plugins/<id>/plugin.json` 与 `plugins/<id>/<name>.cgp`（更新时删除该目录下旧 `.cgp`，保证
  恰好一个 `.cgp`）并创建 PR。
- PR 合并前必须由维护者审核：维护者在 App 内同一入口的「审核投稿」中可通过并合并（可选标记
  「已验证」，即写入 `.github/verified-plugins.txt`）或拒绝（留言说明后关闭）。
- 合并后仓库 CI（`build-index.yml`）自动重新生成 `index.json`、上传 `plugins-v1` Release 资产并
  同步 Gitee；插件市场刷新即可看到新版本。
- 本地预检失败不会提交任何内容；令牌仅保存在独立加密存储（`plugin_submission_auth`），不写入日志。
