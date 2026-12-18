# 06 · CoGo 模板体系（`.cgt` 热更新）— 完整体系移植设计

> 来源：`appdevforall/CodeOnTheGo`（branch `stage`，本地浅克隆 `d:\android\projecet_iade\CodeOnTheGo`）
> 目标：`android-acs`（namespace `com.tom.rv2ide`，applicationId `dev.acs.ide`）
> 许可证：双方均为 GPL-3.0；CoGo 的 `templates-*`、`CgtTemplateBuilder` 等文件保留原版权头，移植时补充出处注释。CoGo vendored 的 Pebble 4.1.1 为 BSD-3-Clause，移植需保留其 `LICENSE` / `NOTICE`。
> 路径约定：未特别说明时，CoGo 路径相对 `CodeOnTheGo/`，ACS 路径相对 `android-acs/`。
> 标记约定：**源码事实** 表示直接读自源码并有 `file:line` 依据；**设计建议** 表示 ACS 侧新增/改造方案，不是 CoGo 现有行为；**未决** 表示需产品/实现确认。

---

## 0. 摘要

CoGo 的模板体系由两层组成：

1. **通用模板内核（`templates-api/` + `templates-impl/`）**：`Template` / `ProjectTemplate` / `ModuleTemplate` / `FileTemplate` 模型，`Parameter` / `ParameterConstraint` / `Widget` 表单模型，`RecipeExecutor` 执行抽象，`ITemplateProvider`（`ServiceLoader` 单例）与 `ITemplateWidgetViewProvider`。`TemplateProviderImpl` 扫描 `Environment.TEMPLATES_DIR` 下所有 `.cgt`（zip）文件，通过 `ZipTemplateReader` 读取 `<path>/template/template.json`、`thumb.png`，用 `baseZipProject` 生成参数表单，并把真正的工程生成交给 `ZipRecipeExecutor`（**源码事实**：`templates-impl/.../TemplateProviderImpl.kt:51-75`、`.../zip/ZipTemplateReader.kt:29-161`、`.../zip/ZipRecipeExecutor.kt:42-674`）。
2. **App 侧管理与创建**：`templates/manager` 元数据解析（`CgtTemplateReader`、`CgtFileItem`）、两个仓库（`TemplateRepository` 负责 Downloads↔`TEMPLATES_DIR` 的列出/安装/卸载/删除；`TemplateCollectionRepository` 负责外部文件的校验、冲突重命名、原子安装、reload 与 `installs` 事件流）、Compose `ManagerScreen`（Plugins / Templates 两个 tab）、`TemplateManagerViewModel`、外部文件 `ExternalFileInstallActivity`、创建向导（`TemplateListFragment` → `TemplateDetailsFragment` → `ProjectCreationManager`）。**源码事实**：`app/src/main/java/.../repositories/TemplateRepositoryImpl.kt:27-201`、`.../TemplateCollectionRepositoryImpl.kt:33-237`、`.../ui/compose/ManagerScreen.kt:159-367`、`.../ui/compose/templates/TemplateManagerScreen.kt:105-275`、`.../viewmodels/TemplateManagerViewModel.kt:26-212`。
3. **插件贡献**：`plugin-api` 暴露 `IdeTemplateService`（`createTemplateBuilder` / `registerTemplate` 等），`plugin-manager` 的 `IdeTemplateServiceImpl` 以 `plugin_<pluginId>_<file>.cgt` 前缀写入 `TEMPLATES_DIR`，`PluginProjectManager` 在插件加载/卸载时提取/清理捆绑模板；`CgtTemplateBuilder` 是插件生成 `.cgt` 的构建器（**源码事实**：`plugin-api/src/main/kotlin/.../services/IdeTemplateService.kt:6-26`、`plugin-manager/src/main/kotlin/.../services/IdeTemplateServiceImpl.kt:13-137`、`plugin-manager/src/main/kotlin/.../project/PluginProjectManager.kt:29-109`、`plugin-api/src/main/kotlin/.../templates/CgtTemplateBuilder.kt:14-398`）。

**`.cgt` 格式（源码事实）**：zip 包；根 `templates.json` 索引（`templates: [{path, experimental}]`，管理端另读可选 `displayName`）；每个模板在 `<path>/template/template.json` + 可选 `thumb.png`；模板文件分两类——`*.peb` 用 Pebble 渲染（自定义分隔符 `${{ }}`、`${% %}`、`${# #}`，`strictVariables=true`），其余按二进制拷贝；路径段可被布尔参数控制增删；`PACKAGE_NAME` 标识符在路径中替换为包路径、`CLASS_NAME` 替换为清理后的工程名；`parameters.required/optional` 与 `system` 提供标识符映射，缺省时回退 IDE 常量并产生警告（`ZipTemplateConstants.kt:3-42`、`ZipJson.kt:3-70`、`ZipRecipeExecutor.kt:98-195,342-481,509-533`）。**CoGo 没有**：格式版本号、最低 IDE 版本校验、签名/哈希校验、远程模板目录拉取与缓存（`addons.appdevforall.org` 只是 Plugins tab 的外链；模板来源是 Downloads 文件夹或系统文件选择器）。`extensions.jar` 会经 `DexClassLoader` 加载任意 Pebble `Extension`，存在 RCE 风险（`ZipRecipeExecutor.kt:119-125,580-673`）。

**ACS 现状（源码事实）**：当前创建入口是 `AtcInterface` → `AtcWizardDialog` → `TemplateProjectCreator`，模板是编译进 APK 的 Kotlin 类（`TemplateRegistry` 注册 17 个：Android 系 11 个 + UbuntuService 1 个、跨平台 3 个、单片机 2 个），资源在 `core/app/src/main/assets/<TemplateName>/`（`core/app/.../templates/android/TemplateRegistry.kt:24-93`、`.../TemplateProjectCreator.kt:45-291`、`core/app/.../templates/AtcWizardDialog.kt:46-931`）。`utilities/templates-api` + `utilities/templates-impl` 是旧 AndroidIDE 平行栈（9 个内置模板、`ProjectTemplateBuilder` / `AndroidModuleTemplateBuilder` / `baseProject`），仍被 `core/app` 依赖但**未接入 ATC 向导**（`core/app/build.gradle.kts:623-624`、`utilities/templates-impl/.../TemplateProviderImpl.kt:41-64`、`core/app/.../fragments/TemplateDetailsFragment.kt:34-99`）。ACS 没有 `Environment.TEMPLATES_DIR`、没有 `.cgt` 解析、没有模板 Manager UI、没有插件系统（无 `plugin-api`/`plugin-manager`）。

**移植策略（设计建议）**：保留内置模板为编译态（不推翻 Flutter/RN/CMP/MCU/UbuntuService/QuickDevelop 等带动态逻辑与资产的实现），把 `utilities/templates-api/impl` 升级为 CoGo 兼容的通用模板内核并加入 `.cgt` 解析/执行；在 `core/app` 增加 `CgtTemplateAdapter` 与 `TemplateCatalog`，把外部 `.cgt` 模板并入 ATC 向导、`TemplateProjectCreator` 和 AI 的 `list_project_templates`/`create_project`；新增 Templates Manager（先单 tab，后与 01 插件体系的 Plugins tab 合并）；新增远程目录 + sha256/签名校验 + 更新 + 离线/CN 镜像（ACS 增量，CoGo 无此能力）。**首期（阶段 1）即可完成「导入 `.cgt` → 安装到 `TEMPLATES_DIR` → 向导可见 → 创建出可打开的工程」闭环**。阶段划分为 0 内核 → 1 安装+创建 → 2 Manager 完整 → 3 远程目录/校验/签名/离线/CN → 4 插件贡献与内置模板导出。

---

## 1. 系统边界与目标

### 1.1 完整体系包含（本专题范围）

| 组件 | CoGo 位置（源码事实） | 职责 |
|---|---|---|
| 模板契约 API | `templates-api/` | `Template`/`ProjectTemplate`/`ModuleTemplate`/`FileTemplate`、`Parameter`/`ParameterConstraint`、`Widget`、`RecipeExecutor`、`ITemplateProvider`、`ITemplateWidgetViewProvider` |
| 模板实现与 `.cgt` 引擎 | `templates-impl/` | `TemplateProviderImpl`（加载 `TEMPLATES_DIR`）、`ZipTemplateReader`/`ZipRecipeExecutor`/`ZipJson`/`ZipTemplateConstants`、`ConstraintVerifier`、`TemplateWarning`、`TemplateWidgetViewProviderImpl` |
| `.cgt` 构建器 | `plugin-api/.../CgtTemplateBuilder.kt` | 生成 zip 结构、`templates.json`、`template.json`、`.peb`/静态/二进制文件、可复现时间戳 |
| 插件贡献接口 | `plugin-api/.../IdeTemplateService.kt`、`plugin-manager/.../IdeTemplateServiceImpl.kt`、`PluginProjectManager.kt` | 插件注册/注销 `.cgt`、`plugin_` 前缀隔离、卸载清理、重载通知 |
| App 数据层 | `app/.../templates/manager/`、`repositories/TemplateRepository*`、`TemplateCollectionRepository*`、`AddonFiles.kt` | `.cgt` 元数据解析、`TEMPLATES_DIR`/Downloads 扫描、安装/卸载/删除、冲突与原子替换 |
| App 管理 UI | `app/.../ui/compose/ManagerScreen.kt`、`templates/*`、`viewmodels/TemplateManagerViewModel.kt`、`activities/PluginManagerActivity.kt`、`ExternalFileInstall*` | Compose Plugins/Templates 双 tab、卡片/详情/多模板子列表、安装/卸载/删除确认、下载文件选择、外部 `.cgt` 安装 |
| 创建向导 | `fragments/TemplateListFragment.kt`、`TemplateDetailsFragment.kt`、`utils/ProjectCreationManager.kt`、`utils/TemplateRecipeExecutor.kt` | 列出模板、渲染 widget、校验、执行 recipe、git init、登记 RecentProject |
| 内置模板 | `app/build.gradle.kts` 注入的 `core.cgt`（外部 `appdevforall/addons` 构建）→ `Environment.TEMPLATES_DIR` | 首次启动由资产安装器落盘 |
| 运行目录 | `common/.../Environment.java` | `TEMPLATES_DIR = ANDROIDIDE_HOME/templates` |

### 1.2 非目标（本专题不做）

- 不把 ACS 全部内置模板立即改写为 `.cgt` 并删除 Kotlin 实现（见 §4.9，只做共存与可选的简单模板导出）。
- 不实现 Android Studio / IntelliJ 插件兼容（与 CoGo ADR 0018 结论一致；见 `docs/PLUGIN_AUTHORING.md:394` 的 `.cgt` 对应关系）。
- 不在本专题实现完整插件加载器/权限系统（依赖 01 号专题）；本专题只定义并接入 `IdeTemplateService` 契约与宿主实现。
- 不默认执行 `.cgt` 内的 `extensions.jar`（任意代码执行）；默认禁用，信任策略见 §4.8。
- 不做后台自动静默更新模板；远程更新由用户确认（可提供“检查更新”入口）。
- 不引入 Koin/Room；ACS 保持现有手动单例/构造注入与 JSONL/文件存储风格。
- 不改变内置模板的生成内容与既有 ATC 向导主流程（只做增量接入）。

---

## 2. CoGo 现状架构（源码事实）

### 2.1 模块与依赖关系

```
templates-api (契约/模型/参数/Widget/RecipeExecutor/ITemplateProvider/ITemplateWidgetViewProvider/baseZipProject)
        ▲
        │ api
templates-impl (TemplateProviderImpl / ConstraintVerifier / TemplateWarning / TemplateWidgetViewProviderImpl
                / zip: ZipTemplateConstants, ZipJson, ZipTemplateReader, ZipRecipeExecutor)
        ▲
        │ implementation
app
 ├─ templates/manager/{models/CgtFileItem, parsing/CgtTemplateReader}
 ├─ repositories/{TemplateRepository(+Impl), TemplateCollectionRepository(+Impl), AddonFiles, DownloadFilesRepository(+Impl)}
 ├─ ui/compose/{ManagerScreen, templates/TemplateManagerScreen, TemplateListItem, TemplateManagerDialogs}
 ├─ viewmodels/{TemplateManagerViewModel, ExternalFileInstallViewModel, DownloadPickerViewModel}
 ├─ activities/{PluginManagerActivity, ExternalFileInstallActivity}
 ├─ fragments/{TemplateListFragment, TemplateDetailsFragment}
 ├─ utils/{TemplateRecipeExecutor, ProjectCreationManager, InstallTempFiles, UriFileImporter}
 └─ actions/file/InstallFileAction

plugin-api (IdeTemplateService, CgtTemplateBuilder)
        ▲
plugin-manager (IdeTemplateServiceImpl, PluginProjectManager, PluginManager)
common (Environment.TEMPLATES_DIR)
composite-builds/build-deps-common/constants (TEMPLATE_ARCHIVE_EXTENSION / TEMPLATE_CORE_ARCHIVE)
subprojects/pebble (vendored Pebble 4.1.1，Android lexer 修复)
```

### 2.2 `templates-api` 契约

- **`ITemplateProvider`**（`templates-api/src/main/java/org/appdevforall/codeonthego/templates/ITemplateProvider.kt:27-76`）：
  - `companion object.getInstance(reload: Boolean = false)` 经 `ServiceLoader` 取第一个实现并缓存；`reload=true` 时调用 `reload()`（`:37-43`）。
  - 方法：`getTemplates(): List<Template<*>>`、`getTemplate(templateId): Template<*>?`、`reload()`、`release()`（`:57-75`）。
- **模板模型**（`.../templates/template.kt`）：
  - `Template<R : TemplateRecipeResult>(templateName: Int, thumb: Int, tooltipTag: String?, widgets, recipe, templateNameStr, thumbData)`（`:235-259`）；`templateId` 是**每次加载随机生成的 UUID**（`:243-245`）——CoGo 自己在 `CgtFileItem.kt:19-22` 注释承认「没有稳定模板 ID」。
  - `ProjectTemplate(moduleTemplates, ...)` 合并子模块的 `parameters`/`widgets`/`recipe`（`:261-290`）。
  - `ModuleTemplate`（`:297-300`）、`FileTemplate`（`:305-306`）。
  - `TemplateBuilder`（`:316-351`）：`build()` 要求 `templateName`、`thumb`、`recipe`、`templateNameStr` 均非空（`:339-348`）。
  - 数据类：`BaseTemplateData(name, projectDir, language, useKts, useToml, initGit)`（`:112-121`）、`ProjectVersionData`（`:163-166`）、`ModuleVersionData(minSdk, targetSdk, compileSdk, javaSource, javaTarget, composeSdk)`（`:174-193`）、`ProjectTemplateData`（`:200-201`）、`ModuleTemplateData`（`:214-226`）。
- **参数与约束**（`.../templates/parameters.kt`）：
  - `ParameterConstraint`：`UNIQUE`、`PACKAGE`、`CLASS`、`CLASS_NAME`、`MODULE_NAME`、`NONEMPTY`、`LAYOUT`、`FILE`、`DIRECTORY`、`EXISTS`（`:36-87`）。
  - `Parameter<T>(name, description, default, tooltipTag, constraints, id, nameStr)` 带值观察者、`beforeCreateView`/`afterCreateView`（`:89-257`）；`StringParameter`（`:334`）、`BooleanParameter`（`:283`）、`EnumParameter`（`:378`）。
  - 标准参数工厂：`projectNameParameter`、`packageNameParameter`、`projectLanguageParameter`、`minSdkParameter`、`useKtsParameter`、`initGitParameter`（`:443-525`）。
- **Widget**（`.../templates/widget.kt:28-60`）：`Widget<T>`、`ParameterWidget<T>`、`TextFieldWidget`、`CheckBoxWidget`、`SpinnerWidget`。
- **`RecipeExecutor`**（`.../templates/RecipeExecutor.kt:29-89`）：`context: Context?`、`projectData()`、`copy`、`save`、`openAsset`、`copyAsset`、`copyAssetsRecursively`。
- **`ITemplateWidgetViewProvider`**（`.../templates/ITemplateWidgetViewProvider.kt:29-59`）：`createView(context, widget)` + `applyCallTooltip`。
- **`baseZipProject`**（`.../templates/base/base.kt:56-168`）：zip 模板的统一表单/数据装配器。默认显示 `projectName`、`packageName`、`saveLocation`、`language`、`minSdk`、`initGit`（`showInitGit` 默认 true），`useKts` 默认不显示（`showUseKts=false`，`preRecipe` 强制 `useKts=true`，`:117-135`）；`preRecipe` 构造 `ProjectTemplateData` 与默认 `ModuleTemplateData(":app", ...)`，并拒绝已存在的非空目录（`:126-163`）。

### 2.3 `templates-impl`

- **`TemplateProviderImpl`**（`templates-impl/src/main/java/.../impl/TemplateProviderImpl.kt:39-91`）：
  - 持有 `templates: MutableMap<String, Template<*>>` 与公开的 `warnings: MutableList<TemplateWarning>`（`:44-45`）。
  - `init` 调用 `reload()`（`:47-49`）。
  - `initializeTemplates()` 列出 `Environment.TEMPLATES_DIR` 下扩展名为 `cgt`（忽略大小写）的文件；逐个 `ZipTemplateReader.read(zipFile, warnings) { ... ZipRecipeExecutor(...) }`；异常时追加 `TemplateWarning(R.string.template_read_error_archive_load, ...)` 并记日志（`:51-75`）。
  - `reload()` 清空并重载；`release()` 释放每个模板（`:81-90`）。
  - 加载失败不阻断其他 `.cgt`。
- **`ConstraintVerifier`**（`.../impl/ConstraintVerifier.kt:43-207`）：
  - `isValid` / `verify(input, constraints)`（`:49-97`）；支持 `NONEMPTY`、`PACKAGE`、`CLASS`、`CLASS_NAME`、`MODULE_NAME`、`LAYOUT`、`EXISTS`、`FILE`、`DIRECTORY`。
  - `UNIQUE` 未在 `verify` 中实现，会走 `else` 抛 `IllegalArgumentException`（`:87-89`）——**源码事实**，移植需决定补实现或移除该约束。
  - `validatePackageName` 用 `AndroidUtils.validatePackageName` + `SourceVersion.isName`（`:99-108`）；`validateLayoutName` 正则 `[a-z][a-z0-9_]+`（`:110-123`）；`validateClassName` 支持带点全限定名（`:176-198`）；文件/目录/存在性会访问磁盘（`:125-157`）。
- **`TemplateWarning`**（`.../impl/TemplateWarning.kt:3-6`）：`data class TemplateWarning(val resId: Int, val args: List<Any?>)`。
- **`TemplateWidgetViewProviderImpl`**（`.../impl/TemplateWidgetViewProviderImpl.kt:68-430`）：
  - `createView` 对 `TextFieldWidget` / `CheckBoxWidget` / `SpinnerWidget` 分别生成 `TextInputLayout` / Material CheckBox / 自绘下拉（`:97-123,125-354`）。
  - 文本参数校验做了 150ms 防抖并切 `Dispatchers.IO`，避免 `EXISTS`/`FILE`/`DIRECTORY` 在主线程 stat 触发 StrictMode（`:73,185-205`）；表单提交前 `ProjectCreationManager` 会再统一校验（`ProjectCreationManager.kt:26-32`）。
  - `applyCallTooltip` 支持长按提示（`:93-95`）；文本/下拉控件的 tooltip 由 `tooltipTag` 触发（`:113-121`）。

### 2.4 `.cgt` zip 结构与契约

**常量**（`templates-impl/src/main/java/.../impl/zip/ZipTemplateConstants.kt:3-42`）：

| 常量 | 值 | 说明 |
|---|---|---|
| `ARCHIVE_JSON` | `templates.json` | 归档根索引，必需（`ZipTemplateReader.kt:46`） |
| `META_FOLDER` | `template` | 每模板元数据目录 |
| `META_JSON` | `template.json` | 模板元数据 |
| `META_THUMBNAIL` | `thumb.png` | 缩略图字节 |
| `META_EXTENSION_JAR` | `extensions.jar` | 可选，归档根；Pebble `Extension`（`ZipRecipeExecutor.kt:119-125`） |
| `DEX_OPT_FOLDER` | `dex_opt` | `TEMPLATES_DIR/dex_opt/<basePath>`（`:608-617`） |
| `TEMPLATE_EXTENSION` | `.peb` | 需要 Pebble 渲染的模板文件后缀 |
| 分隔符 | `${{` `}}`、`${%` `%}`、`${#` `#}` | 自定义 Pebble 语法（`:106-115`） |
| 固定键 | `CLASS_NAME`、`COGO_CGT_PATH`、`COGO_CGT_DIRECTORY` | 执行时注入（`:139-145`） |
| 标准键默认 | `APP_NAME`、`PACKAGE_NAME`、`SAVE_LOCATION`、`AGP_VERSION`、`KOTLIN_VERSION`、`GRADLE_VERSION`、`LANGUAGE`、`COMPILE_SDK`、`MIN_SDK`、`TARGET_SDK`、`JAVA_SOURCE_COMPAT`、`JAVA_TARGET_COMPAT`、`JAVA_TARGET` | 缺省标识符回退（`:21-36`） |

**zip 布局**：

```
<archive>.cgt
├── templates.json                         # 必需（loader）
│   {
│     "templates": [
│       {"path": "BasicActivity", "experimental": false}
│     ],
│     "displayName": "Core Templates"     # 可选，仅管理端 CgtTemplateReader 读取
│   }
├── extensions.jar                         # 可选，归档根；Pebble Extension（默认禁用，见风险）
└── <path>/                                # 每个 templates.json 条目一个
    ├── template/
    │   ├── template.json                  # 必需，元数据 + 参数声明
    │   └── thumb.png                      # 可选
    ├── src/main/java/PACKAGE_NAME/Main.kt.peb
    ├── app/src/main/res/...
    └── <静态/二进制文件>
```

**`template.json`（`ZipJson.kt:12-70`）**：

```json
{
  "name": "Basic Activity",
  "description": "带 AppBar 的示例",
  "version": "1.0",
  "tooltipTag": "",
  "defaultSaveLocation": null,
  "defaultAppName": "My Application",
  "parameters": {
    "required": {
      "appName": {"identifier": "APP_NAME"},
      "packageName": {"identifier": "PACKAGE_NAME"},
      "saveLocation": {"identifier": "SAVE_LOCATION"}
    },
    "optional": {
      "language": {"identifier": "LANGUAGE"},
      "minsdk": {"identifier": "MIN_SDK"}
    },
    "user": {
      "text": [{"label": "API URL", "identifier": "API_URL", "default": "https://example.com"}],
      "checkbox": [{"label": "Include tests", "identifier": "INCLUDE_TESTS", "default": true}]
    }
  },
  "system": {
    "agpVersion": {"identifier": "AGP_VERSION"},
    "kotlinVersion": {"identifier": "KOTLIN_VERSION"},
    "gradleVersion": {"identifier": "GRADLE_VERSION"},
    "compileSdk": {"identifier": "COMPILE_SDK"},
    "targetSdk": {"identifier": "TARGET_SDK"},
    "javaSourceCompat": {"identifier": "JAVA_SOURCE_COMPAT"},
    "javaTargetCompat": {"identifier": "JAVA_TARGET_COMPAT"},
    "javaTarget": {"identifier": "JAVA_TARGET"}
  }
}
```

> **关键语义（源码事实）**：`identifier` 是模板文件里使用的**变量名/占位符**，不是实际值。`ZipRecipeExecutor.pebbleParams` 把 `identifier` 作为 map key 映射到实际值（如 `APP_NAME` → `data.name`、`PACKAGE_NAME` → `defModule.packageName`、系统项 → IDE 常量、user 参数 → 用户输入）；若字段缺省，则用常量键（如 `APP_NAME`）兜底并产生 warning（`ZipRecipeExecutor.kt:342-481`）。`parameters.required.packageName` 为 null 时表单不显示包名，`PACKAGE_NAME` 使用默认 `com.example.myapplication`（通过 `ModuleTemplateData` 默认值），路径替换仍按标识符进行（`:151-158,177-181`）。

**渲染与路径规则（源码事实）**：

1. `ZipTemplateReader.read` 读 `templates.json`；每个 `TemplateRef`：
   - `experimental && !Experiments.enabled` 跳过（`:66-69`）；`Experiments.enabled` 由 `Download/CodeOnTheGo.exp` 文件开关控制（`EXPERIMENTS.md`；`common/.../Experiment.kt:23-35`）。
   - 读取 `$basePath/template/template.json`，缺失则跳过该模板；读取 `thumb.png` 字节（`:71-81`）。
   - 用 `parameters.user.text/checkbox` 构造 `StringParameter`/`BooleanParameter` + `TextFieldWidget`/`CheckBoxWidget`（`:87-107`）。
   - 调用 `baseZipProject(projectName, showLanguage = optional.language != null, showMinSdk = optional.minsdk != null, showPackageName = required.packageName != null, defaultSaveLocation = ...)`（`:109-118`）；`templateNameStr = name`、`tooltipTag`、`thumbData`（`:120-122`）；`recipe` 在执行时再创建 `ZipRecipeExecutor`（`:131-135`）。
2. `ZipRecipeExecutor.execute`（`:57-90`）：
   - 需要 `executor.context`；**若 `projectDir.exists()` 直接返回成功（不写入）**（`:62-65`）——与 ACS `TemplateProjectCreator` 预创建目录的行为冲突，ACS 移植必须调整（见 §4.4）。
   - `renderProject` 抛异常时删除整个项目目录并抛 `TemplateExecutionException`（`:67-79`）；随后复制 release keystore（失败只记错误、置 `hasErrorsWarnings`，不丢项目，`:81-87,310-322`）。
3. `renderProject`（`:92-197`）：
   - 从布尔参数构造 `flags`（用于路径段开关）；Pebble 引擎使用自定义分隔符、`StringLoader`、`strictVariables(true)`；若归档根有 `extensions.jar`，用 `DexClassLoader` 加载 `io.pebbletemplates.pebble.extension.Extension` 并注册（`:98-132,580-673`）。
   - `className = data.name.replace(Regex("[^a-zA-Z0-9]"), "")`（`:134`）。
   - `identifiers` = `pebbleParams` + `CLASS_NAME` + `COGO_CGT_PATH`（zip 绝对路径）+ `COGO_CGT_DIRECTORY`（`basePath`）（`:139-145`）。
   - 遍历 zip 条目：只处理 `$basePath/` 下、排除 `$basePath/template/`；若声明了 `optional.language` 且 `data.language != null`，按语言跳过 `.java`/`.kt`（`:160-173,324-336`）。
   - `filterAndNormalizeZipEntry` 按 `flags` 处理路径段：某段是 `true` 则删掉该段（保留文件），是 `false` 则整条跳过，否则保留（`:509-533`）。
   - 相对路径替换：`PACKAGE_NAME`（标识符串）→ `defModule.packageName.replace(".", "/")`；`CLASS_NAME` → `className`；去掉 `.peb` 后缀（`:177-183`）。
   - 规范化路径必须仍在 `projectRoot` 内，否则警告并跳过（`:183-188`）。
   - `.peb` 文件用 Pebble 渲染并 UTF-8 写出；其他文件二进制复制（`:221-308`）。
   - 警告：required/system 标识符缺省时写入 warning（`APP_NAME` 总是警告；`PACKAGE_NAME` 仅在模板引用它时警告；`SAVE_LOCATION`、`AGP_VERSION`、`KOTLIN_VERSION`、`GRADLE_VERSION`、`COMPILE_SDK`、`TARGET_SDK`、`JAVA_*` 各自警告），`hasErrorsWarnings` 随结果返回（`:342-481`）。

**版本/兼容检查（源码事实）**：
- `template.json` 的 `version` 只是展示字段（管理端 `versionLabel` 渲染，`CgtFileItem.kt:78-82`），**不参与任何比较或拦截**。
- `TemplateRef.experimental` 是唯一的加载门控（全局实验开关）。
- `system` 参数只是把 IDE 常量注入模板；缺失时回退并警告，**没有 `min_ide_version` / `formatVersion` 检查**。
- 没有哈希/签名校验；zip 内 `templates.json` 缺失会导致 `requireNotNull` 抛异常并产生重复 warning（`ZipTemplateReader.kt:45-54` 外层 `:150-158` 再捕获）。
- 安全边界：输出路径 canonical containment（`:183-188`）、`dex_opt` 目录 canonical containment（`:608-617`）、管理端 `template.json` 读取上限 1 MiB（`CgtTemplateReader.kt:25,70-84`）；没有 zip 炸弹/条目数/总解压大小上限。

### 2.5 创建流程（向导 → 生成工程）

1. `MainActivity.showCreateProject()` 切到 `SCREEN_TEMPLATE_LIST`（`app/.../activities/MainActivity.kt:296-297`）。
2. `TemplateListFragment.reloadTemplates()` 在 IO 线程调用 `ITemplateProvider.getInstance(reload = true)`，预热 `ITemplateWidgetViewProvider.getInstance()`，过滤 `ProjectTemplate`，读取 `(provider as? TemplateProviderImpl)?.warnings` 并用 `flashError` 展示（`app/.../fragments/TemplateListFragment.kt:122-170`）。
3. `TemplateDetailsFragment` 绑定 `template.widgets`，`bindWithTemplate` 在 IO 线程预执行参数 `beforeCreateView`，再挂 `TemplateWidgetsListAdapter`（`app/.../fragments/TemplateDetailsFragment.kt:201-225`）；`ProjectCreationManager` 在提交前用 `ConstraintVerifier.isValid` 校验全部 `StringParameter`（`app/.../utils/ProjectCreationManager.kt:22-32`）。
4. `ProjectCreationManager.execute` 后台执行 `template.recipe.execute(TemplateRecipeExecutor(context.applicationContext))`；若结果 `ProjectTemplateRecipeResult.data.initGit` 为真则 `GitRepositoryManager.initRepository`；成功构造 `RecentProject` 并回调（`:41-76`）。
5. `TemplateDetailsFragment.handleProjectCreation` 成功后回到主屏并打开新项目，`hasErrorsWarnings` 传入 `MainActivity.openProject(...)` 用于提示模板警告（`TemplateDetailsFragment.kt:170-199`；字符串 `msg_template_warnings` 在 `resources/src/main/res/values/strings.xml:1409`）。

### 2.6 App 侧 Manager 数据层与 UI

- **元数据解析**（`app/.../templates/manager/parsing/CgtTemplateReader.kt:16-103`）：
  - 纯解析器（无 Android/IDE 依赖，`org.json`）；遍历 zip 流：根 `templates.json` 读 `displayName`（`:49-51`）；每个以 `/template/template.json` 结尾的条目解析 `name`/`description`/`version` + `parameters.optional` 标签（格式 `key (identifier)`，`:52-62,90-102`）；单条目读取上限 1 MiB（`:25,70-84`）；支持宽松 JSON（未加引号的内层 key，core.cgt 实测，见测试 `CgtTemplateReaderTest.kt:100-115`）。
  - 模型 `TemplateMetadata`、`TemplateProvenance`（`PLUGIN`/`USER`，按文件名 `plugin_` 前缀推断）、`CgtFileItem`（`file`/`name`/`templates`/`installed`/`provenance`/`manifestDisplayName`）；派生 `primaryTemplate`、`effectiveDisplayName`（manifest displayName > 首个模板名 > 文件名）、`hasMultipleTemplates`、`displayName`、`versionLabel`（`.../models/CgtFileItem.kt:10-82`）。
- **`TemplateRepository` / `TemplateRepositoryImpl`**（`app/.../repositories/TemplateRepository.kt:13-34`、`TemplateRepositoryImpl.kt:27-201`）：
  - `listTemplateFiles()`：扫描 `templatesDir`（installed）与 `downloadDir`（not installed），按小写文件名去重（installed 优先），过滤 core.cgt 与 MediaStore 占位文件（`.pending-`/`.trashed-`），跳过无法解析的归档；按文件名排序（`:37-118`；`AddonFiles.kt:20-32`）。
  - `installTemplate`：从 Downloads 复制到 `TEMPLATES_DIR`（保留源文件），`CREATE_NEW` 原子创建、失败删除半成品、`ITemplateProvider.getInstance(reload = true)`、拒绝覆盖已存在（`:120-159`）。
  - `uninstallTemplate`：删除 `TEMPLATES_DIR` 内文件并 reload；禁止卸载 `core.cgt`；不恢复 Downloads（`:161-182`）。
  - `deleteDownloadFile`：仅允许删除未安装项（`:184-201`）。
- **`TemplateCollectionRepository` / `TemplateCollectionRepositoryImpl`**（`TemplateCollectionRepository.kt:9-46`、`TemplateCollectionRepositoryImpl.kt:33-237`）：
  - `inspectCollection`：用 `ZipTemplateReader.read` + 空 recipe 校验归档，至少 1 个模板，否则失败（`:75-96`）——注意它会构造 `ProjectTemplate`（`baseZipProject` 在 `defaultSaveLocation == null` 时会创建 `Environment.PROJECTS_DIR`），ACS 设计应改为纯元数据校验避免副作用。
  - `findExistingCollision`：大小写不敏感匹配已安装集合名（`:98-108`）。
  - `installCollection(candidateFile, targetBaseName, overwrite)`：保留名 `core` 拒绝；拒绝空名、`/`、`\`、`.`、`..`；目标必须在 `TEMPLATES_DIR` 直接子级（canonical 检查）；同目录 staging 临时文件 + 已有文件备份 + `moveFile`（rename 失败退回复制+删除）+ 失败恢复备份；reload provider（失败仅记日志不判安装失败）；成功后删除源临时文件并 `_installs.tryEmit(Unit)`；按小写 baseName 加 `Mutex` 串行（`:115-234`）。
  - `isTemplatesFeatureAvailable()`：`Environment.TEMPLATES_DIR != null`（`:236`）。
- **UI / ViewModel**：
  - `PluginManagerActivity` 承载 Compose `ManagerScreen`（`activities/PluginManagerActivity.kt:20-120`）。
  - `ManagerScreen`：`HorizontalPager` 2 页（`TAB_PLUGINS=0`、`TAB_TEMPLATES=1`），共享 TopAppBar/Scaffold；FAB 打开 `DownloadPickerDialog`（按当前 tab 过滤 `.cpg`/`.cgt`）；系统选择器 `OpenDocument` 接受 `application/octet-stream`/`application/zip`/`*/*`，按扩展名路由并切到对应 tab；`discover` 图标只在 Plugins tab 且在线时显示，打开 `url_discover_plugins`；`ExternalFileInstallDialogs` 处理 `.cgt` 确认/冲突/重命名（`ui/compose/ManagerScreen.kt:159-367`；字符串 `resources/src/main/res/values/strings.xml:1367`）。
  - `TemplateManagerScreen`：空态、`LazyColumn` 卡片、`LinearProgressIndicator`、各类确认/详情/多模板弹窗；状态用 `rememberSaveable` + 文件绝对路径键（避免 Parcelable 化 `File`）（`ui/compose/templates/TemplateManagerScreen.kt:105-275`）；`TemplateListItem` 卡片 + 溢出菜单；`TemplateManagerDialogs` 安装（含“安装后删除源”）、卸载、删除、单模板详情、多模板列表（`TemplateListItem.kt:48-182`、`TemplateManagerDialogs.kt:28-260`）。
  - `TemplateManagerViewModel`：UDF（`StateFlow<TemplateManagerUiState>` + `Channel<TemplateManagerUiEffect>`）；`loadTemplates` 取消旧扫描；收集 `TemplateCollectionRepository.installs` 自动刷新；安装/卸载/删除确认流程（`viewmodels/TemplateManagerViewModel.kt:26-212`）。
  - `DownloadFilesRepositoryImpl` 使用 `addonFilesIn`，按 `lastModified` 倒序（`repositories/DownloadFilesRepositoryImpl.kt:7-16`）。
  - `ExternalFileInstallViewModel`：处理外部 VIEW Intent / 选择器文件；轮询 setup 可用性（20 次 × 400ms）；复制到 `filesDir/temp`；`inspectCollection` → 无冲突显示确认，有冲突显示重命名/覆盖对话框；`installCollection`；`LastValueGate` 防重复处理（`viewmodels/ExternalFileInstallViewModel.kt:38-360`）。
  - `InstallFileAction`：编辑器文件 tab 对 `.apk`/`.cgp`/`.cgt` 显示安装动作，`.cgt` 走 `templateInstallIntent` 启动 `ExternalFileInstallActivity`（`actions/file/InstallFileAction.kt:31-130`）。
  - `AndroidManifest.xml:221-244`：`ExternalFileInstallActivity` 声明 `VIEW` intent-filter，匹配 `content://` 与 `file://` 的 `.cgp`/`.CGP`/`.cgt`/`.CGT`。

### 2.7 模板目录、远程拉取/缓存/离线（源码事实与缺口）

- **CoGo 没有应用内远程模板目录拉取**：全仓没有“下载模板/catalog”代码；模板来源是 `Environment.TEMPLATES_DIR` 与 `DOWNLOAD_DIR`（`/sdcard/Download`）的 `.cgt` 文件，或系统文件选择器/外部 VIEW Intent。
- `appdevforall/addons`（公开仓库，未在本地克隆）持有 `plugins/` 与 `templates/`，其 `publish-addons.yml` 构建并发布到 `https://addons.appdevforall.org`（`ARCHITECTURE.md:137`、`CLAUDE.md:59`）；App 的“发现插件”按钮仅打开该 URL，且只在 Plugins tab、离线/离线模式下隐藏（`ManagerScreen.kt:144-146,279-295`）。
- 内置 `core.cgt` 来自 dev-assets（`app/build.gradle.kts:1028,1673-1674,1713-1714`），首次安装由 `SplitAssetsInstaller`/`BundledAssetsInstaller` 写入 `Environment.TEMPLATES_DIR`（`SplitAssetsInstaller.kt:100,219`、`BundledAssetsInstaller.kt:107`）；`core.cgt` 被管理端排除（`AddonFiles.kt:15-30`、`TemplateRepositoryImpl.kt:63-66`），字符串注释称其自带 9 个模板（`resources/.../strings.xml:1395-1396`）。
- **离线**：仅依赖本地文件；没有目录缓存/离线目录列表的概念。

### 2.8 插件贡献机制

- **`IdeTemplateService`**（`plugin-api/.../services/IdeTemplateService.kt:6-26`）：`createTemplateBuilder(name): CgtTemplateBuilder`、`registerTemplate(cgtFile): Boolean`、`unregisterTemplate(fileName): Boolean`、`isTemplateRegistered(fileName): Boolean`、`getRegisteredTemplates(): List<String>`、`reloadTemplates()`。
- **`CgtTemplateBuilder`**（`plugin-api/.../templates/CgtTemplateBuilder.kt:14-398`）：
  - 生成 `<outputDir>/<name>.cgt`（`dirName = templateName` 仅保留字母/数字，`:137-139`；路径清理拒绝绝对路径与 `..`，`:160-165`）。
  - 写 `templates.json`（`{"templates":[{"path":"<dirName>"}]}`，`:191-204`）、`<dirName>/template/template.json`（`:206-303`）、可选 `thumb.png`（`:305-313`）、模板文件以 `<path>.peb` 写入（`:315-322`）、静态/二进制文件（`:324-342`）。
  - `addTemplateFile` 把普通 `{{`/`{%`/`{#` 转成 `${{`/`${%`/`${#`，并处理 `$${{` 转义（`:182-190`）。
  - zip entry 时间固定为 1980-02-01，保证可复现构建；相同内容不重写（`:135-158,356,396`）。
- **`IdeTemplateServiceImpl`**（`plugin-manager/.../services/IdeTemplateServiceImpl.kt:13-137`）：
  - `registerTemplate` 需要 `PluginPermission.FILESYSTEM_WRITE`，校验文件存在且扩展名为 `cgt`，目标 `File(Environment.TEMPLATES_DIR, "plugin_${pluginId}_$fileName")`；内容相同则跳过，否则复制并调用 `onTemplatesChanged`（`:30-58`）。
  - `unregisterTemplate` 删除对应前缀文件并通知（`:60-73`）；`getRegisteredTemplates` 只列本插件前缀且排除前缀冲突的其他插件（`:78-85`；`isTemplateOf` 见 `PluginProjectManager.kt:101-109`）；`cleanupAllTemplates` 在插件禁用/卸载时清理（`:124-136`）。
- **`PluginProjectManager`**（`plugin-manager/.../project/PluginProjectManager.kt:29-92`）：`extractBundledCgtTemplates(pluginId, classLoader)` 从 classpath 的 `templates/` 与 `assets/templates/` 读取 `.cgt` 列表并复制到 `TEMPLATES_DIR/plugin_<id>_<entry>`；`cleanupPluginTemplates` 删除本插件模板。
- **接线现状**：`PluginManager` 在 949-951、1321-1322 清理模板，在 1731-1736 注册服务；`setTemplateReloadListener` 只有定义（`PluginManager.kt:348,365-368`），**全仓没有调用点**——插件注册模板后不会主动通知 provider；实际依赖下次进入向导时 `TemplateListFragment` 的 `reload=true` 重新扫描。ACS 移植应显式接线（设计建议）。

### 2.9 配置、权限、安全与测试

- **目录**：`Environment.TEMPLATES_DIR = mkdirIfNotExists(new File(ANDROIDIDE_HOME, "templates"))`（`common/.../Environment.java:123,151,199`）；`ANDROIDIDE_HOME` 在 `filesDir/home/.androidide`（`Environment.java:39,151`）；`PROJECTS_DIR` 在外部存储 `CodeOnTheGoProjects`（`:38`）。
- **权限**：`.cgt` 安装本身不需要额外 Android 权限（写 app 私有 `TEMPLATES_DIR`；扫描 Downloads 依赖应用已有存储访问能力）；插件注册模板要求 `FILESYSTEM_WRITE`。
- **安全控制（源码事实）**：
  - 输出路径 canonical containment（`ZipRecipeExecutor.kt:183-188`）。
  - `dex_opt` canonical containment（`:608-617`）。
  - 管理端解析 `template.json` 1 MiB 上限（`CgtTemplateReader.kt:25,70-84`）。
  - 安装名路径穿越检查、保留名、canonical parent 检查（`TemplateCollectionRepositoryImpl.kt:123-161`）。
  - 安装原子替换/备份恢复/失败不删源（`:163-228`）。
  - 未做：签名/哈希、zip 解压总量限制、`extensions.jar` 信任门控、模板内容与 IDE 版本兼容检查。
- **测试**（源码事实）：
  - `templates-impl/src/test/.../zip/ZipRecipeExecutorTest.kt`（渲染、`COGO_CGT_PATH`/`COGO_CGT_DIRECTORY`、Pebble 错误清理目录、keystore 失败不丢项目、`dex_opt` 路径逃逸、缺失 packageName 警告、已有目录不动）。
  - `templates-impl/src/test/.../UtilTest.kt` 等（模板生成/工具）。
  - `app/src/test/.../templates/manager/parsing/CgtTemplateReaderTest.kt`（单/多模板、displayName、optional tags、宽松 JSON、1 MiB 限制）。
  - `app/src/test/.../templates/manager/models/CgtFileItemTest.kt`。
  - `app/src/test/.../repositories/TemplateCollectionRepositoryImplTest.kt`（inspect/冲突/安装/备份恢复/保留名/路径穿越/事件流）。
  - `app/src/test/.../repositories/TemplateRepositoryImplTest.kt`（复制/失败清理/冲突/卸载/core 保护/下载文件/扫描过滤）。
  - `app/src/test/.../viewmodels/TemplateManagerViewModelTest.kt`、`.../actions/file/InstallFileActionTest.kt`、`plugin-api/src/test/.../templates/CgtTemplateBuilderTest.kt`。

---

## 3. ACS 现状对照

### 3.1 已有能力（源码事实）

**A. ATC 模板体系（当前实际生效路径）**

- **`Template` 接口**（`core/app/src/main/java/com/tom/rv2ide/templates/android/Template.kt:30-127`）：
  - 元数据：`displayName`（`:31`）、`description`（`:37`）、`isCrossPlatform`（`:50`）、`templateId`（默认类 simpleName，`:60`）、`templateKind`（默认 `"android"`，`:69`）、`supportedLanguages`（`:73`）、`needsPackageName`（`:77`）、`needsNdk`（`:81`）、`requiresAcsHomeProjectsDir`（`:85`）、`templateType`（`:88`）。
  - 行为：`configureOptions()`（默认 `Options.resetToDefaults()`）、`suspend fun create(context, listener, options)`（`:99-103`）。
  - `TemplateOptions(projectName, packageId, languageType, minSdk, useKts, saveLocation, appDisplayName, cmakeVersion)`（`:113-127`）。
- **`TemplateRegistry`**（`.../android/TemplateRegistry.kt:24-93`）：静态注册 17 个模板（`:29-47`），`getAllTemplates()` 按 `sortForDisplay` 稳定排序（跨平台置后，`:69,93-94`），`getTemplateByName`/`getTemplateById`（`:71-85`）。
- **17 个内置模板**：
  - Android：`NoActivity`、`BasicActivity`、`EmptyActivity`、`ComposeEmptyActivity`、`BottomNavigationActivity`、`NavigationDrawerActivity`、`ResponsiveActivity`、`GameActivity`（需 NDK/CMake、强制 ACS 主目录）、`NativeCpp`（需 NDK/CMake）、`LibGdx`（预置 `.so`，零 NDK）、`QuickDevelop`（强制 Java，中文组件）、`UbuntuServiceTemplate`（Kotlin，自带 proot/rootfs）。
  - 跨平台：`ComposeMultiplatform`、`ReactNative`、`Flutter`（`isCrossPlatform=true`）。
  - 单片机：`McuEsp32Template`、`McuStm32Template`（`templateKind="firmware"`，纯 C，无 Gradle）。
- **`AtcWizardDialog`**（`.../templates/AtcWizardDialog.kt:46-931`）：BottomSheet 两页；模板列表带搜索 + 分类 chips（All/Android/Native/MCU/Cross，`:261-297,741-760`）；选项页包含工程名、应用显示名、包名、保存位置（SAF 文件夹选择）、语言、minSdk、compileSdk（仅列已装平台）、useKts、CMake/NDK（原生）；`createProject` 校验（`TemplateNames.isValidDirectoryName`/`isValidDisplayName`、`PackageHelper.isValidPackageId`、目录存在判定，`:512-660`）；GameActivity 主目录约束、NativeCpp CMake 检查（`:552-620`）。
- **`TemplateProjectCreator`**（`.../templates/TemplateProjectCreator.kt:45-291`）：
  - 进程级 `Mutex` 串行化 `Options` 应用 + 生成（`:50,143-206`）。
  - 检查/创建项目目录：拒绝已存在的非空目录，允许空目录（`:108-130`）；记录 `WizardPreferences` 上次保存位置/最近项目（`:131-132`）；快照/恢复 `Options`（`:53-71,168-206`）。
  - 成功后在 IO 线程执行：跨平台依赖安装（`:178-183`）、精简打包配置导出（`exportSlimConfig`，`:185,218-230`）、Gradle wrapper 镜像换源（`applyGradleMirror`，`:186,236-260`）；失败删除项目目录（`:168-171,203`）。
  - `resolveLanguage` 强制规则：Compose/RN/Flutter/UbuntuService → Kotlin，QuickDevelop → Java（`:72-82`）。
- **`AtcInterface`**（`.../templates/AtcInterface.kt:16-40`）：`create(ctx, listener)` 直接展示 `AtcWizardDialog`。
- **入口**：`MainFragment.showCreateProject()` 调 `AtcInterface().create(...)`（`core/app/.../fragments/MainFragment.kt:843-879`）；`MainActivity` 的 `SCREEN_TEMPLATE_LIST` 也调用 `AtcInterface().create(this)`（`core/app/.../activities/MainActivity.kt:270-272`）。
- **编译进 App 的方式**：模板生成逻辑是 Kotlin 类（`core/app/src/main/java/com/tom/rv2ide/templates/android/*` + `external/atc` 的 `ProjectStructBuilder`/`ActivityWriter`/`ProjectManager` 等，`settings.gradle.kts:134`、`core/app/build.gradle.kts:498`），模板静态资源（wrapper、图标、res、Flutter/RN 平台文件等）在 `core/app/src/main/assets/<TemplateName>/`（如 `EmptyActivity.kt:459-537` 复制 `assets/EmptyActivity/gradle` 与 `resources`）；`core/app/build.gradle.kts:371` 将 `src/main/assets` 打入 APK，`:283-405` 另有 whatsnew/Ubuntu 模块的生成资源任务；APK 依赖 `utilities/templates-api`/`impl`（`:623-624`）以及 Compose（`:446-462`）。
- **AI 创建端口**：`TemplateProjectCreationPort`（`core/app/.../artificial/agent/tool/TemplateProjectCreationPort.kt:49-...`）实现 `ProjectCreationPort`（`core/ai-tool/.../ProjectCreationPort.java:17-140`）：`listTemplates()` 映射 `TemplateRegistry.getAllTemplates()` 的 `TemplateInfo`；`create()` 按 `templateId` 取模板、校验参数、`TemplateProjectCreator.create`、返回结果。`list_project_templates`/`create_project` 工具（`core/ai-tool/.../ListProjectTemplatesTool.java`、`CreateProjectTool.java`）依赖此端口。

**B. 旧 `utilities/templates-api` + `utilities/templates-impl` 平行栈**

- 模块存在于 `settings.gradle.kts:188-189` 且被 `core/app` 依赖（`core/app/build.gradle.kts:623-624`），但 ATC 向导不读取 `ITemplateProvider`。
- `utilities/templates-api`：`ITemplateProvider.kt:27`、`Template`（`template.kt:222-340`，无 `templateNameStr`/`thumbData`/`tooltipTag`，`templateId` 随机 UUID `:233`）、`parameters.kt`（无 `nameStr`/`tooltipTag`/`id`）、`ProjectTemplateBuilder.kt:41`、`AndroidModuleTemplateBuilder.kt:34`、`ModuleTemplateBuilder.kt:40`、`FileTemplateBuilder.kt:31`、`base.kt:142` 的 `baseProject`、`Sdk.kt`、`constants.kt:37-93`（AGP 9.2.0 / Gradle 9.6.1 / Kotlin 2.3.21）。
- `utilities/templates-impl`：`TemplateProviderImpl.kt:41-64` 硬编码 9 个模板（noActivity、emptyActivity、withCpp、basicActivity、navDrawer、bottomNav、tabbed、noAndroidX、composeActivity）；`ConstraintVerifier.kt:43`、`TemplateWidgetViewProviderImpl.kt:51`；assets 在 `utilities/templates-api/src/main/assets/templates/base/...` 与 `utilities/templates-impl/src/main/assets/templates/{bottomNav,navDrawer,tabbed}/...`。
- 旧 UI 残留在 `core/app/src/main/java/com/tom/rv2ide/fragments/TemplateListFragment.kt:42-110`（现在 `reloadTemplates()` 实际打开 ATC 向导，不再列 `ITemplateProvider`）与 `TemplateDetailsFragment.kt:34-99`（仍调用 `ITemplateProvider` 的 recipe 与 `ConstraintVerifier`，但当前无主入口直达 `SCREEN_TEMPLATE_DETAILS`）。`TemplateWidgetsListAdapter.kt:34` 仍在。
- 旧 `TemplateRecipeExecutor`（`core/app/.../utils/TemplateRecipeExecutor.kt:31-60`）没有 `context` 字段。

**C. 环境与基础设施**

- `Environment.java`（`core/common/src/main/java/com/tom/rv2ide/utils/Environment.java:41-123`）：`ANDROIDIDE_HOME = filesDir/home/.androidide`（`:77`）、`PROJECTS_DIR` 外部 `AndroidIDEProjects`（`:82`）、`AT_ACSHOME_PROJECTS = filesDir/home/ACSProjects`（`:83`）；**没有 `TEMPLATES_DIR`**。
- `MirrorSources`（`core/common/src/main/java/com/tom/rv2ide/utils/MirrorSources.kt:52-...`）：`GITEE_RELEASE_BASE`（`:55`）、`GITHUB_RELEASE_BASE`（`:59`）、`orderedBases`（`:191`）、`candidates(tag, fileName)`（`:212,225`）、`download(urls, dest, label, onOutput)`（`:257`）；`IDEApplication` 启动时 `setCnMirror(BuildConfig.CN_MIRROR)`（`core/app/.../app/IDEApplication.kt:187`）；三源同步规则见 `CLAUDE.md`。
- `AndroidManifest.xml`：已声明 `READ/WRITE_EXTERNAL_STORAGE`、`MANAGE_EXTERNAL_STORAGE`（`:15-22`）、`FileProvider`（`:205-223`）；没有 `.cgt` intent-filter、没有模板管理 Activity。
- Compose 依赖已存在（`core/app/build.gradle.kts:446-462`）；无 Koin/Hilt；日志使用 slf4j/`LoggerFactory`（模板代码已如此）。
- 无 `plugin-api` / `plugin-manager` / `IdeTemplateService` / `CgtTemplateBuilder`（全仓检索无结果；01 号专题负责）。

### 3.2 差距矩阵

| 能力 | CoGo（源码事实） | ACS 现状（源码事实） | 差距/影响 |
|---|---|---|---|
| `.cgt` zip 加载/执行 | `TemplateProviderImpl` + `ZipTemplateReader`/`ZipRecipeExecutor` + Pebble | 无（只有旧 templates-api/impl 的代码生成型模板） | 需移植 zip 引擎 + Pebble |
| `TEMPLATES_DIR` | `Environment.TEMPLATES_DIR` | 无 | 需新增并初始化 |
| 模板稳定 ID | `Template.templateId` 随机 UUID（`template.kt:243-245`），管理端按文件名识别 | ATC `templateId` = 类 simpleName（稳定） | 外部模板需设计稳定 ID，否则 AI/持久化会漂移 |
| 元数据（名称/描述/版本/缩略图） | `TemplateJson` + `CgtTemplateReader` + `thumbData` | ATC `Template` 有名称/描述，无版本/缩略图；templates-api 无 `templateNameStr`/`thumbData`/`tooltipTag` | 需扩展模型 + ATC 卡片 |
| 参数化表单/约束 | `Parameter`/`Widget` + `ConstraintVerifier` + 动态 `TemplateJson.parameters.user` | ATC 固定字段（工程名/显示名/包名/语言/minSdk/useKts 等）；旧 `TemplateWidgetsListAdapter` 存在但未接入 ATC | 需在 ATC 选项页接入动态字段 |
| 安装/卸载/更新 | 两条安装路径（Manager 复制 / 外部 staged 原子安装）；无“更新”概念（靠重装覆盖/改名） | 无 | 需新增 Manager + 更新流程 |
| Manager UI | Compose `ManagerScreen`（Plugins/Templates 双 tab）+ `TemplateManagerScreen` | 无 | 需新增（先 Templates 单 tab） |
| Downloads/外部 Intent | 扫描 Downloads（过滤占位/core）、`.cgt` VIEW intent、编辑器安装动作 | 无 | 需新增 + manifest intent-filter |
| 模板目录/远程/缓存/离线 | **无**（外链 `addons.appdevforall.org` 仅在 Plugins tab；本地文件即离线） | 无 | ACS 需新增远程 catalog/校验/签名/缓存/离线/CN 镜像 |
| 插件贡献 | `IdeTemplateService` + `IdeTemplateServiceImpl` + `PluginProjectManager` + `CgtTemplateBuilder` | 无插件系统（依赖 01） | 阶段 4 接入 01 契约 |
| 版本/兼容校验 | 仅 `version` 展示 + `experimental` 开关；无格式/IDE 版本/签名校验 | 无 | 设计新增可选 `formatVersion`/`minAcsVersion` + 签名 |
| 模板构建器 | `CgtTemplateBuilder`（可复现 zip） | 无 | 需移植（可放 templates-api/impl 供插件复用） |
| 内置模板与外部模板共存 | `core.cgt` 是唯一内置来源（全部走 zip） | 17 个 Kotlin 内置模板 + assets | ACS 设计需合并两套模型与向导 |
| Pebble 引擎 | vendored `subprojects/pebble`（BSD-3，Android lexer 修复） | 无 | 需 vendored 移植 + `unbescape` 依赖 |

### 3.3 可复用资产

- **`MirrorSources`**（`core/common/.../MirrorSources.kt:52-`）：远程目录/`.cgt` 下载与 CN 渠道顺序直接复用，不新写 HTTP 循环（遵循 `CLAUDE.md` 三源同步规则）。
- **`TemplateProjectCreator`**（`core/app/.../TemplateProjectCreator.kt:45-291`）：外部模板创建直接走同一条串行化链路，复用失败清理、slim 导出、Gradle 镜像、Options 快照、最近项目记录。
- **`TemplateNames`**（`core/app/.../TemplateNames.kt:9-47`）：目录名/显示名校验与 XML 转义，复用到外部模板校验。
- **`ConstraintVerifier` / `TemplateWidgetViewProviderImpl` / `TemplateWidgetsListAdapter`**：已有旧版实现，升级为 CoGo 形状后可复用于外部模板表单与校验。
- **`ProjectManager`**（`external/atc/.../ProjectManager.kt:62-310`）：`createTemplateProjectInfo`/`addProjectBlocking` 用于外部模板创建后登记最近项目。
- **`AtcInterface` / `AtcWizardDialog` / `TemplateRegistry` / `TemplateProjectCreationPort`**：接入外部模板的现成入口。
- **Compose 依赖**（`core/app/build.gradle.kts:446-462`）与 Material 主题：Manager UI 可直接使用 Compose。
- **`SigningManager` / `SigningStore`**（`core/app/.../services/builder/`）：可复用来决定 `.cgt` 的 keystore 复制策略（CoGo `ZipRecipeExecutor.keystore()` 的 ACS 对应物）。

---

## 4. 移植设计（设计建议）

### 4.1 模块与包划分（ACS）

| 模块/位置 | 内容 | 备注 |
|---|---|---|
| `utilities/templates-api`（升级） | 模型对齐 CoGo：`Template` 增加 `tooltipTag`/`templateNameStr`/`thumbData`（带默认值）；`Parameter` 增加 `nameStr`/`tooltipTag`/`id`；`BaseTemplateData`/`ProjectTemplateData`/`ModuleTemplateData` 增加 `useToml`/`initGit`，`language`/`minSdk` 允许 nullable；`RecipeExecutor` 增加 `context`；新增 `base/baseZipProject`；新增 `zip/CgtTemplateBuilder`（或放 `templates-impl`） | 保持现有 9 个旧模板构造兼容（默认参数）；包名仍 `com.tom.rv2ide.templates` |
| `utilities/templates-impl`（升级） | 新增 `com.tom.rv2ide.templates.impl.zip`：`ZipTemplateConstants`、`ZipJson`、`ZipTemplateReader`、`ZipRecipeExecutor`；`TemplateWarning`；`TemplateProviderImpl` 增加 `.cgt` 加载 + `warnings`；`ConstraintVerifier` 对齐 CoGo（含 `UNIQUE` 处理） | 新增依赖：`projects.subprojects.pebble`（或 `external/pebble`）、`google-gson`、`unbescape`；保留 GPL 头 |
| `subprojects/pebble` 或 `external/pebble`（新增） | 从 CoGo 复制 Pebble 4.1.1 源码（含 Android lexer 修复）与 `LICENSE`/`NOTICE` | BSD-3-Clause，保留 NOTICE；`settings.gradle.kts` include |
| `core/app`：`com.tom.rv2ide.templates.cgt`（新增） | `CgtTemplateDescriptor`、`CgtTemplateHandle`、`CgtTemplateAdapter`、`TemplateCatalog`、`CgtTemplateStore`；`manager/`：`CgtTemplateReader`、`CgtFileItem`、`TemplateProvenance`；`repository/`：`TemplateRepository(+Impl)`、`TemplateCollectionRepository(+Impl)`、`AddonFiles`；`catalog/`：`TemplateCatalogClient`、`TemplatePackageVerifier`、`TemplateCatalog` 数据类 | 无 Koin，用 object/工厂注入；日志 slf4j |
| `core/app`：`com.tom.rv2ide.templates.manager`（新增） | Compose `ManagerScreen`（先 Templates 单 tab，01 落地后 Plugins+Templates）、`TemplateManagerScreen`、`TemplateListItem`、`TemplateManagerDialogs`、`TemplateManagerViewModel`、`TemplateManagerActivity`、`DownloadPickerDialog`/`ExternalFileInstallActivity`（可复用/改造现有 Activity 命名） | 复用 Compose 依赖；主题适配 ACS |
| `core/app`：`templates/AtcWizardDialog.kt`、`TemplateProjectCreator.kt`、`TemplateRegistry.kt`、`TemplateProjectCreationPort.kt`（改造） | 合并外部模板、动态字段、外部创建适配、AI 列表/创建 | 见 §4.4 |
| `core/plugin-api` / `plugin-manager`（阶段 4，依赖 01） | `IdeTemplateService`、`CgtTemplateBuilder` 暴露、`IdeTemplateServiceImpl`、`PluginProjectManager` 模板提取/清理 | 与 CoGo 同形；权限 `FILESYSTEM_WRITE` |
| `tools/cgt-export`（阶段 4，可选） | 将简单内置模板导出为 `.cgt` 的离线工具 + golden diff | 不改变运行时内置模板 |

**Pebble 移植要点（设计建议）**：CoGo 的 `subprojects/pebble/build.gradle.kts` 仅依赖 `unbescape` 与 `slf4j`，源码 229 文件约 1.1 MB；ACS 的 `gradle/libs.versions.toml` 无 `unbescape`，需新增 `unbescape = "org.unbescape:unbescape:1.1.6.RELEASE"`；slf4j 可用现有 `tooling-slf4j`。不要直接引入 Maven 上的 Pebble 4.1.1——CoGo 的 `NOTICE` 记录了 Android 上 `LexerImpl` 的二次复杂度修复（`:1-30`），缺少它大模板渲染会卡顿。

### 4.2 接口与数据模型签名草案

> 以下为设计建议；标 `// port` 的类/字段直接对应 CoGo 源码，保持语义，只改包名/依赖。

**4.2.1 环境目录（`core/common/.../Environment.java`）**

```java
public static File TEMPLATES_DIR;          // filesDir/home/.androidide/templates
public static File TEMPLATES_STAGING_DIR;  // filesDir/template-staging（导入/下载临时）
public static File TEMPLATES_CACHE_DIR;    // filesDir/home/.androidide/template-cache

// init(Context) 内：
TEMPLATES_DIR = mkdirIfNotExits(new File(ANDROIDIDE_HOME, "templates"));
TEMPLATES_STAGING_DIR = mkdirIfNotExits(new File(ROOT, "template-staging"));
TEMPLATES_CACHE_DIR = mkdirIfNotExits(new File(ANDROIDIDE_HOME, "template-cache"));
```

**4.2.2 模板模型扩展（`utilities/templates-api`）**

```kotlin
// port: templates-api/.../templates/template.kt
open class Template<R : TemplateRecipeResult>(
    @StringRes open val templateName: Int,
    @DrawableRes open val thumb: Int,
    open val widgets: List<Widget<*>>,
    open val recipe: TemplateRecipe<R>,
    open val tooltipTag: String? = null,
    open val templateNameStr: String = "",
    open val thumbData: ByteArray? = null,
) {
    /** 稳定 ID：旧模板保持随机 UUID 兼容；zip 模板覆盖为 cgt:<archiveBase>:<entryPath> */
    open val templateId: String by lazy { UUID.randomUUID().toString() }
}

// RecipeExecutor 增加（port: RecipeExecutor.kt:30）
interface RecipeExecutor {
    val context: Context? get() = null
    // 既有方法不变
}

// Parameter 增加 nameStr / tooltipTag / id（默认 null），
// BaseTemplateData/ProjectTemplateData/ModuleTemplateData 增加 useToml/initGit 与 nullable language/minSdk。
```

**4.2.3 `.cgt` 元数据与描述符（`core/app/.../templates/cgt`）**

```kotlin
// port: templates-impl/.../zip/ZipJson.kt:3-70
// 注：CoGo 的 TemplatesIndex 只有 templates；displayName 为 ACS 扩展（CoGo 管理端 CgtTemplateReader 单独读取）
data class TemplatesIndex(val templates: List<TemplateRef>, val displayName: String? = null)
data class TemplateRef(val path: String, val experimental: Boolean = false)
data class TemplateJson(
    val name: String,
    val description: String? = null,
    val version: String? = null,
    val tooltipTag: String = "",
    val defaultSaveLocation: String? = null,
    val defaultAppName: String? = null,
    val parameters: ParametersJson? = null,
    val system: SystemParametersJson? = null,
)
// ParametersJson / RequiredParametersJson / OptionalParametersJson / SystemParametersJson /
// IdentifierJson / UserParametersJson / TextParameterJson / CheckboxParameterJson 同 ZipJson.kt

data class CgtTemplateDescriptor(
    val id: String,                 // "cgt:<archiveBaseName>:<entryPath>"（稳定）
    val archiveFile: File,
    val entryPath: String,
    val name: String,
    val description: String,
    val version: String?,
    val tooltipTag: String?,
    val experimental: Boolean,
    val showPackageName: Boolean,
    val showLanguage: Boolean,
    val showMinSdk: Boolean,
    val showInitGit: Boolean = true,
    val userParams: List<UserParamDescriptor>,
    val thumbnail: ByteArray?,
    val supportedLanguages: List<String>, // optional.language 声明 -> ["kotlin","java"]；否则 emptyList()
)

sealed class UserParamDescriptor { /* Text(label, identifier, default); Checkbox(label, identifier, default) */ }
```

**4.2.4 ATC 适配器（`core/app/.../templates/cgt/CgtTemplateAdapter.kt`）**

```kotlin
class CgtTemplateAdapter(
    val descriptor: CgtTemplateDescriptor,
    private val projectTemplate: ProjectTemplate, // 由 ZipTemplateReader 生成（含 widgets/recipe）
) : com.tom.rv2ide.templates.android.Template {
    override val templateId = descriptor.id
    override val displayName = descriptor.name
    override val description = descriptor.description
    override val templateKind = "android" // 可选：template.json 扩展 category/kind
    override val supportedLanguages = descriptor.supportedLanguages
    override val isCrossPlatform = false
    override val needsPackageName = descriptor.showPackageName
    override val needsNdk = false
    override val requiresAcsHomeProjectsDir = false
    override val templateType = Template.TemplateType.OTHER
    override fun configureOptions() {
        Options.resetToDefaults()
        Options.OPT_USE_GRADLE_KTS = true   // zip baseZipProject 强制 useKts=true
        Options.OPT_IS_NATIVE_CPP = false
        Options.OPT_IS_NATIVE_GAME_ACTIVITY = false
        Options.OPT_BUILD_SYSTEM_USE_CMAKE = false
    }
    override suspend fun create(context: Context, listener: AtcInterface.TemplateCreationListener?, options: TemplateOptions) {
        // 1) 把 options + options.userParams 写入 projectTemplate.widgets 的 Parameter 值
        // 2) 在 Dispatchers.IO 执行 projectTemplate.recipe.execute(AcsTemplateRecipeExecutor(context))
        // 3) 成功：ProjectManager.createTemplateProjectInfo/addProjectBlocking；回调 3 参重载
        // 4) 失败：回调 (false, message)
    }
}
```

**4.2.5 目录/仓库/远程契约**

```kotlin
interface TemplateRepository { // port: TemplateRepository.kt:13-34
    suspend fun listTemplateFiles(): Result<List<CgtFileItem>>
    suspend fun installTemplate(item: CgtFileItem): Result<Unit>
    suspend fun uninstallTemplate(item: CgtFileItem): Result<Unit>
    suspend fun deleteDownloadFile(item: CgtFileItem): Result<Unit>
}

interface TemplateCollectionRepository { // port: TemplateCollectionRepository.kt:9-46
    val installs: Flow<Unit>
    suspend fun inspectCollection(candidateFile: File): Result<CollectionInfo>
    suspend fun findExistingCollision(baseName: String): String?
    suspend fun installCollection(candidateFile: File, targetBaseName: String, overwrite: Boolean): Result<Unit>
    fun isTemplatesFeatureAvailable(): Boolean
}

data class TemplateCatalogEntry( // ACS 新增
    val id: String, val name: String, val description: String, val version: String,
    val fileName: String, val sha256: String, val size: Long,
    val minFormat: Int = 1, val minAcsVersionCode: Int = 0,
    val experimental: Boolean = false, val category: String = "android",
)
data class TemplateCatalog( // ACS 新增
    val schema: Int = 1, val updatedAt: String,
    val templates: List<TemplateCatalogEntry>, val signature: String? = null,
)
interface TemplateCatalogClient {
    suspend fun fetchCatalog(forceRefresh: Boolean = false): Result<TemplateCatalog>
    suspend fun downloadTemplate(entry: TemplateCatalogEntry, dest: File, onProgress: (Long, Long) -> Unit): Result<File>
}
object TemplatePackageVerifier {
    fun verifyArchive(file: File, expectedSha256: String?, expectedSize: Long?): Result<Unit>
    fun verifyCatalogSignature(canonicalJson: ByteArray, signatureBase64: String?): Boolean
    fun validateArchive(file: File): Result<TemplateValidationReport> // 只解析，不执行 recipe
}
```

**4.2.6 `TemplateOptions` / AI 请求扩展**

```kotlin
data class TemplateOptions(
    /* 既有字段 */,
    val userParams: Map<String, Any> = emptyMap(), // 外部模板 user.text/user.checkbox
    val initGit: Boolean = false,                  // 对应 initGit 参数（默认 false）
)
```

`ProjectCreationPort.Request`（`core/ai-tool/.../ProjectCreationPort.java:75-138`）建议增加可选 `extraParams`（`Map<String,String>`，checkbox 用 `"true"/"false"`），并在 `CreateProjectTool` JSON schema 增加 `extra_params` 对象；不传时使用 `template.json` 的 default（阶段 1 可先支持默认值）。

### 4.3 `.cgt` 格式定义（ACS 采用）

**设计建议**：**完全兼容 CoGo `.cgt` v1**（同一套 zip 布局、`templates.json`、`template.json`、`.peb` 分隔符、标识符语义、路径开关、语言过滤），以便直接复用 CoGo/addons 模板并保留 `CgtTemplateBuilder`。ACS 只做**向后兼容的可选扩展**：

| 扩展点 | 字段 | 行为 |
|---|---|---|
| 显示名 | `templates.json.displayName` | 与 CoGo 管理端一致；loader 忽略也不影响加载 |
| 格式版本 | `templates.json.formatVersion`（默认 1）或 `template.json.formatVersion` | > 支持版本时跳过该模板/归档并产生 warning（不崩溃） |
| 最低 IDE 版本 | `templates.json.minAcsVersionCode` / `template.json.minAcsVersionCode`（默认 0） | 低于当前 `BuildInfo.VERSION_CODE` 时跳过并 warning；用于兼容性提示 |
| 分类 | `template.json.category`（默认 `"android"`） | 仅用于 ATC 分类 chips；缺省按 Android 处理 |
| 路径变量别名 | 除 `COGO_CGT_PATH`/`COGO_CGT_DIRECTORY` 外额外注入 `ACS_CGT_PATH`/`ACS_CGT_DIRECTORY` | 旧模板不受影响；新模板可用 ACS 名 |
| 显示名占位 | 可选 `APP_DISPLAY_NAME` 标识符（默认 = `APP_NAME`/projectName） | 对齐 ATC 的 `appDisplayName` 字段（CoGo 无） |
| 资源限制 | zip 条目数 ≤ 4096、单条目解压 ≤ 64 MiB、总解压 ≤ 256 MiB（建议值） | 超限拒绝加载并 warning |

**`extensions.jar` 策略（设计建议）**：默认**不加载**（存在时记 warning 并跳过），阶段 4 再评估是否仅对“已签名且来自第一方 catalog”的归档加载，并把 `dex_opt` 放到 app 私有 `codeCacheDir/template-dex/<sha256>` 而非 `TEMPLATES_DIR`。若需与 CoGo 完全兼容，可提供显式设置开关（默认关）。

**`CgtTemplateBuilder`（设计建议）**：把 CoGo `plugin-api` 的实现下沉到 `utilities/templates-api`（或 `templates-impl`）的 `com.tom.rv2ide.templates.zip.CgtTemplateBuilder`，保留：
- `sanitizePath`（拒绝绝对路径与 `..`）、`toPebbleSyntax`、固定 1980-02-01 时间、相同内容不重写；
- `addTextParameter` / `addCheckboxParameter` / `showLanguageOption` / `showMinSdkOption` / `showPackageNameOption` / `addTemplateFile` / `addStaticFile` / `thumbnail` 等 API；
- Android 相关的 `thumbnailFromAssets` / `addTemplateFromAssets` 接收 `Context`（ACS 无 `PluginContext`）；阶段 4 的 `plugin-api` 可直接包装/转发，不重复实现。

### 4.4 接入点（文件/类/方法）

| 接入点 | 文件/位置 | 改动（设计建议） |
|---|---|---|
| 目录初始化 | `core/common/.../utils/Environment.java:77,82-83,123` | 新增 `TEMPLATES_DIR`/`TEMPLATES_STAGING_DIR`/`TEMPLATES_CACHE_DIR` 并在 `init()` 创建 |
| 模板内核 | `utilities/templates-api`、`utilities/templates-impl` | 按 §4.1/§4.2 升级；新增 `zip` 包与 `TemplateWarning`；`TemplateProviderImpl` 加载 `.cgt` 并暴露 `warnings` |
| Pebble 构建 | `settings.gradle.kts:118-...`、`gradle/libs.versions.toml`、`utilities/templates-impl/build.gradle.kts` | include pebble 模块；增加 `unbescape`；templates-impl 依赖 pebble + gson |
| 模板目录合并 | `core/app/.../templates/android/TemplateRegistry.kt:24-93` | 新增 `TemplateCatalog`（或让 `TemplateRegistry` 委托它）：`getAllTemplates()`/`getTemplateById()` 合并 `builtIns + external`；新增 `reloadExternal()`；外部模板排在对应分类内，保留现有 `sortForDisplay` 规则 |
| 向导列表 | `core/app/.../templates/AtcWizardDialog.kt:261-297,732-843` | 外部模板卡片显示来源徽标/缩略图（`thumbData`）；`TemplateAdapter.filter` 分类支持 `category`；选择外部模板时切到动态字段 |
| 向导选项页 | `AtcWizardDialog.kt:164-360`（layout `core/app/src/main/res/layout/dialog_atc_wizard.xml:164-365`） | 按 `CgtTemplateDescriptor` 显示/隐藏 package、language、minSdk、useKts（外部模板强制 KTS 可隐藏）、initGit；新增用户 text/checkbox 动态容器；`validateInputs`（`:621`）按模板条件校验；`generateProject`（`:552`）把 `userParams`/`initGit` 传入 `TemplateProjectCreator.Request` |
| 创建链路 | `core/app/.../templates/TemplateProjectCreator.kt:45-291` | `Request` 增加 `userParams`/`initGit`；外部模板 `create` 走 `ZipRecipeExecutor`；`resolveLanguage` 不强制外部模板；保留 slim/Gradle 镜像/跨平台安装钩子（外部模板 `isCrossPlatform=false` 时照常执行 slim 与镜像） |
| 外部创建目录语义 | `ZipRecipeExecutor.kt:62-65` + `TemplateProjectCreator.kt:108-130` | **必须**：允许 `projectDir` 已存在但为空时继续渲染（非空才拒绝/不动）；失败时 `TemplateProjectCreator` 删除项目目录；或渲染到临时目录后原子移动（符合 `ProjectCreationPort.java:14-16` 的临时目录契约，建议阶段 2 改为临时目录+move） |
| Keystore 复制 | `ZipRecipeExecutor.kt:310-322` | ACS `Environment` 无 `KEYSTORE_RELEASE`/`KEYSTORE_PROPERTIES`；默认跳过，若 `SigningStore` 有 release 配置可复制（失败仅 warning，不丢项目） |
| 外部模板登记 | `core/app/.../templates/cgt/CgtTemplateAdapter.kt` | 创建成功后调用 `ProjectManager.createTemplateProjectInfo(...)` + `addProjectBlocking`（与 `EmptyActivity.kt:431-438` 一致），并回调 3 参 `onTemplateCreated(true, "", projectDir)` |
| AI 端口 | `core/app/.../artificial/agent/tool/TemplateProjectCreationPort.kt:49-...`、`core/ai-tool/.../ProjectCreationPort.java:17-140` | `listTemplates()` 使用合并后的目录（外部模板返回稳定 id、kind、languages、needsPackage）；`create()` 用稳定 id 找到 `CgtTemplateAdapter`，透传默认/extra 参数；校验/清理/Options 快照复用现有链路 |
| 模板管理入口 | `core/app/.../fragments/MainFragment.kt`、`activities/MainActivity.kt`、`AndroidManifest.xml` | 新增 `TemplateManagerActivity`（Compose）并从主页/设置入口进入；`AndroidManifest` 增加 `.cgt` VIEW intent-filter（参照 CoGo `AndroidManifest.xml:221-244`，scheme `content` + `file`，大小写扩展名） |
| Manager 数据层 | `core/app/.../templates/manager/`、`repositories/` | 移植 `CgtTemplateReader`/`CgtFileItem`/`TemplateRepository(+Impl)`/`TemplateCollectionRepository(+Impl)`/`AddonFiles`；`inspectCollection` 改为纯元数据解析（不执行 `baseZipProject`） |
| Manager UI | `core/app/.../templates/manager/`、`ui/...` | 移植 Compose `TemplateManagerScreen`/`TemplateListItem`/`TemplateManagerDialogs`/`TemplateManagerViewModel`；入口先单 Templates tab，01 落地后接 `ManagerScreen` 双 tab |
| 远程目录 | `core/app/.../templates/cgt/catalog/` | 新增 `TemplateCatalogClient`，用 `MirrorSources.candidates("templates-v1", fileName)` + `MirrorSources.download(...)`；缓存到 `TEMPLATES_CACHE_DIR`；校验 `TemplatePackageVerifier` |
| 插件贡献 | `core/plugin-api`、`plugin-manager`（阶段 4） | 移植 `IdeTemplateService`/`IdeTemplateServiceImpl`/`PluginProjectManager` 模板逻辑；`PluginManager.setTemplateReloadListener { TemplateCatalog.reloadExternal() }` 真正接线 |
| 旧平行栈 | `core/app/.../fragments/TemplateListFragment.kt`、`TemplateDetailsFragment.kt`、`utilities/templates-impl` | 保持编译；不把它们作为外部模板入口；旧 `TemplateRecipeExecutor` 补 `context` 或仅保留兼容 |

### 4.5 关键流程（设计）

**流程 1：本地导入 `.cgt`（阶段 1 最小闭环）**

1. 用户在 Manager 页点 `+` → 系统选择器（`ACTION_OPEN_DOCUMENT`，MIME 接受 `application/octet-stream`/`application/zip`/`*/*`）或 DownloadPicker（阶段 2）选择 `.cgt`。
2. `UriFileImporter` 复制到 `TEMPLATES_STAGING_DIR/<uuid>.cgt`（失败清理）。
3. `TemplateCollectionRepository.inspectCollection`：用 `CgtTemplateReader`/`ZipTemplateReader` 解析（不执行 recipe），确认至少 1 个模板且 `formatVersion`/`minAcsVersion` 兼容；失败提示“无效或损坏的模板集合”。
4. `findExistingCollision(baseName)`：无冲突 → 显示安装确认（可选“安装后删除源”）；有冲突 → 显示重命名/覆盖对话框（`overwrite=true` 时走原子替换）。
5. `installCollection`：staging 临时文件 → 备份旧文件 → 同目录 move → reload `ITemplateProvider` + `TemplateCatalog.reloadExternal()` → 删除 staging 源 → `installs` 事件通知 UI。
6. Manager 列表刷新；向导下次打开（或立即）可见。

**流程 2：外部 Intent / 编辑器安装（阶段 2）**

- `ExternalFileInstallActivity`（`exported=true`，`singleTask`，`VIEW` intent-filter 匹配 `.cgt`）接收 `content://`/`file://`，复用流程 1 的 inspect/冲突/重命名/install；编辑器 `InstallFileAction` 对 `.cgt` 文件通过 FileProvider 发起同样的 VIEW Intent（ACS 已有 `${applicationId}.fileprovider`）。

**流程 3：向导创建外部模板工程（阶段 1）**

1. `TemplateRegistry.getAllTemplates()`（或 `TemplateCatalog.all()`）返回内置 + 外部模板；`AtcWizardDialog` 卡片显示名称/描述/来源/缩略图。
2. 选中外部模板 → 选项页：标准字段按 `CgtTemplateDescriptor` 显示；用户 text/checkbox 渲染在动态容器；点击创建前 `validateInputs` 校验目录名/显示名/包名（仅 `showPackageName`）/保存位置。
3. `TemplateProjectCreator.create`：
   - 目录检查/创建（空目录允许）；`WizardPreferences` 记录；
   - `resolveLanguage`：外部模板不强制，按 `showLanguage` 决定是否使用用户语言；
   - `applyOptions`：外部适配器 `configureOptions` + `useKts=true` + minSdk；
   - `CgtTemplateAdapter.create`（IO）：
     - 设置 `ProjectTemplate` 各 widget/参数值（projectName/packageName/saveLocation/language/minSdk/initGit/userParams）；
     - 构造/使用 `ZipRecipeExecutor` 渲染到 `projectDir`（修复空目录提前返回；`strictVariables=true`；Pebble 自定义分隔符；路径 containment）；
     - 警告通过 `hasErrorsWarnings`/消息回传；
     - `ProjectManager.addProjectBlocking` 登记；回调 3 参 `onTemplateCreated`。
   - 成功后的 `exportSlimConfig`、`applyGradleMirror` 照常执行（外部模板为普通 Gradle 工程）。
4. 向导关闭并打开新项目；若 `hasErrorsWarnings`，提示模板警告（复用 `msg_template_warnings` 文案）。

**流程 4：卸载 / 更新**

- **卸载**：Manager 卡片菜单 → 确认 → `uninstallTemplate` 删除 `TEMPLATES_DIR/<name>.cgt` → reload provider/catalog；`core.cgt`（或 ACS 保留的 `core`）禁止卸载；不恢复 Downloads。
- **更新（ACS 新增）**：catalog 中的 `version` 与已安装归档内 `template.json.version` 比较（简单数字段比较）；有更新时卡片显示“可更新”；确认后下载/校验新 `.cgt` 到 staging，走 `installCollection(..., overwrite=true)` 原子替换；更新只影响后续新建项目，不修改已创建工程。

**流程 5：远程目录 / 缓存 / 离线 / CN（阶段 3）**

1. `TemplateCatalogClient.fetchCatalog`：按 `MirrorSources.candidates("templates-v1", "catalog.json")` 顺序尝试（常规版 GitHub 直连 → gh-proxy → Gitee；CN 版 Gitee 优先，`MirrorSources.setCnMirror` 已在 `IDEApplication.kt:187` 注入）；下载到 `TEMPLATES_CACHE_DIR/catalog.json.tmp`，成功后原子替换。
2. 校验：JSON schema、`updatedAt`、可选签名（`signature` 字段；用内嵌公钥验证规范化 JSON，算法建议 ECDSA P-256/SHA256withECDSA 或 RSA/SHA256withRSA，兼容 minSdk 26；公钥与 `keyId` 内置）。
3. 展示 catalog 列表（名称/描述/版本/大小/分类/是否已安装/可更新/实验性）；`experimental` 项在实验开关关闭时隐藏或标记不可安装（复用 ACS 的开关/偏好，若 07b 的 `Experiment` 尚未落地则用独立偏好）。
4. 下载 `.cgt`：`MirrorSources.candidates("templates-v1", entry.fileName)` → `MirrorSources.download` 到 `TEMPLATES_STAGING_DIR` → `verifyArchive`（size + sha256；不匹配删除并报错）→ `validateArchive`（解析 + 兼容性 + 安全限制）→ `installCollection(overwrite=...)`。
5. 离线：catalog 请求失败时使用 `TEMPLATES_CACHE_DIR/catalog.json`（若有）并显示“离线/缓存”；已安装 `.cgt` 与内置模板始终可用；可选缓存已下载 `.cgt`（LRU，上限可配置）以支持离线安装。
6. CN 渠道：不额外写镜像逻辑，全部走 `MirrorSources`；catalog 与 `.cgt` 资产在 GitHub/Gitee 同名同步（遵循 `CLAUDE.md` 三源同步；`templates-v1` tag；Gitee 附件 ≤100MB，超限按 95MB 分卷并在 catalog 记录分卷名）。

**流程 6：插件贡献（阶段 4，依赖 01）**

- 插件 `activate()` 中 `context.services.get(IdeTemplateService::class.java).registerTemplate(cgtFile)` 或 `createTemplateBuilder(...).build(dir)` + `registerTemplate`。
- 宿主以 `plugin_<pluginId>_<fileName>.cgt` 写入 `TEMPLATES_DIR`；内容相同跳过；`onTemplatesChanged` 调 `TemplateCatalog.reloadExternal()`（**接线修复 CoGo 无调用点的问题**）；插件禁用/卸载时 `cleanupAllTemplates` 删除本插件模板并 reload。
- `PluginProjectManager.extractBundledCgtTemplates` 支持插件打包的 `templates/*.cgt` 资源；`CgtTemplateBuilder` 通过 `createTemplateBuilder` 暴露。

### 4.6 UI 设计

- **Manager 页**：
  - 阶段 1–3：`TemplateManagerActivity` 承载 Compose `TemplateManagerScreen`（单 Templates 内容）；阶段 4/01 落地后改为 `ManagerScreen` 的 `HorizontalPager` 双 tab（Plugins / Templates），共享 TopAppBar/FAB，FAB 按当前 tab 过滤 `.cgp`/`.cgt`（CoGo `ManagerScreen.kt:159-367`）。
  - 卡片：`effectiveDisplayName`、描述（2 行省略）、版本 chip（`versionLabel`）、文件名、模板数量（多模板）、安装状态（Installed/Not installed）、来源（Built-in / Imported / From plugin / Remote）、可更新标记；溢出菜单（Install/Uninstall/Details/View templates/Delete/Update）。
  - 弹窗：安装确认（列出模板名 + 删除源 checkbox）、卸载确认（说明不恢复）、删除下载文件确认、单模板详情（文件名/状态/路径/版本/描述/可选参数 tags）、多模板子列表（每项可看详情）。
  - 空态、加载进度条、错误/成功 snackbar（可复制错误文本）；长按 tooltip 可按 ACS 现有能力取舍。
  - 远程 catalog 区域（阶段 3）：可放 Manager 顶部的“模板目录”入口或单独页面，显示刷新/更新/离线状态与来源主机日志。
- **ATC 向导**：
  - 模板卡片保留现有列表样式，外部模板增加来源标签与缩略图（`thumbData` 解码 Bitmap；无则默认图标）；分类沿用 All/Android/Native/MCU/Cross，外部模板按 `category`（默认 Android）归类；搜索匹配名称+描述。
  - 选项页按元数据裁剪字段：`showPackageName=false` 隐藏包名；`showLanguage=false` 隐藏语言；`showMinSdk=false` 隐藏 minSdk；`useKts` 对外部模板强制 true 可隐藏；`showInitGit` 默认显示（对齐 CoGo `baseZipProject` 默认）；动态用户参数容器（`TextInputLayout` + Material CheckBox；无约束的用户文本仅校验非空可选）。
  - 错误提示：模板解析/执行警告在创建后以 snackbar/对话框展示；失败清理后明确告知原因。
- **兼容性**：保留 ATC `BottomSheetDialogFragment` 与现有 XML 布局风格；Manager 使用 Compose（ACS 已有 material3/activity-compose 依赖），主题需接入 ACS 现有主题颜色。

### 4.7 存储与迁移

- **目录**：
  - 已安装：`Environment.TEMPLATES_DIR`（`filesDir/home/.androidide/templates`），文件 `<name>.cgt`；保留 `core.cgt`（如未来打包内置 `.cgt`）不可卸载/不可被同名覆盖。
  - 暂存：`Environment.TEMPLATES_STAGING_DIR`（app 私有），下载/导入临时文件，启动/定期清理过期文件。
  - 缓存：`Environment.TEMPLATES_CACHE_DIR`（catalog JSON + 可选 `.cgt` 缓存 + 元数据）。
  - 外部 Downloads：`Environment.getExternalStoragePublicDirectory(DIRECTORY_DOWNLOADS)`（ACS targetSdk 28 + 已有存储权限；用 `addonFilesIn` 同样过滤 `.pending-`/`.trashed-` 占位与 `core.cgt`）。
  - `extensions.jar` 的 dex 输出（若启用）：`context.codeCacheDir/template-dex/<sha256>`，不放 `TEMPLATES_DIR`。
- **偏好**：沿用 `WizardPreferences`（`atc_wizard_prefs`，`last_save_location`/`recent_projects`）；catalog 缓存元数据可存 `TEMPLATES_CACHE_DIR/catalog.meta.json`；不新增数据库。
- **迁移**：ACS 之前没有 `.cgt` 与 `TEMPLATES_DIR`，无需数据迁移；首次启动创建目录为空。内置模板继续从 APK assets/代码提供，不受影响。若将来把 `core.cgt` 作为内置资产打包，首次启动由 `TemplateCatalog`/资产安装器落盘，并纳入保留名保护。

### 4.8 权限与安全

| 威胁 | CoGo 现状（源码事实） | ACS 设计控制 |
|---|---|---|
| zip 路径穿越（`..`、绝对路径、符号链接） | 输出 canonical containment（`ZipRecipeExecutor.kt:183-188`）；`dex_opt` containment（`:608-617`）；安装名检查（`TemplateCollectionRepositoryImpl.kt:123-161`） | 保留全部；`templates.json.path` 额外拒绝空/绝对/`..`；逐条目校验；拒绝可疑条目并 warning |
| zip 炸弹/超大条目 | 仅管理端 `template.json` 1 MiB 上限（`CgtTemplateReader.kt:25`） | 增加条目数/单条目/总解压大小上限；流式读写不整包缓冲（模板 JSON 仍上限 1 MiB） |
| 任意代码执行（`extensions.jar`） | `DexClassLoader` + `ServiceLoader` 加载（`ZipRecipeExecutor.kt:580-673`） | **默认禁用**；阶段 4 仅信任已签名第一方归档；dex 目录放 app 私有 cache 并做 containment |
| 恶意/损坏归档导致崩溃 | 管理端跳过不可解析文件；loader 捕获异常并 warning | 保留；加载器隔离每个归档；UI 显示警告；`inspect` 不执行 recipe |
| 远程包被替换/中间人 | 无远程下载 | catalog/资产 HTTPS；sha256 + size 必填；catalog 可选签名（第一方要求签名）；`MirrorSources` 复用现有超时/停滞检测 |
| 同名覆盖/覆盖安装 | 大小写不敏感冲突检查 + 原子替换/备份（`TemplateCollectionRepositoryImpl.kt:41-67,146-205`） | 保留；远程更新必须显式确认；保留名（`core`）禁止覆盖/卸载 |
| 插件越权写模板 | `FILESYSTEM_WRITE` 权限校验（`IdeTemplateServiceImpl.kt:30-39`）；`plugin_` 前缀隔离（`PluginProjectManager.kt:101-109`） | 01 插件权限模型下复用；清理只删本插件前缀；前缀冲突保护 |
| 模板生成内容注入（Gradle/XML/代码） | 模板即内容，作者可控；`CgtTemplateBuilder.sanitizePath` 仅约束构建器（`CgtTemplateBuilder.kt:160-165`） | 远程模板第一方签名/审核；执行前 `strictVariables`；项目路径仍受 `TemplateNames` 与目录 containment 约束；保留 `TemplateProjectCreator` 失败清理 |
| 存储权限 | CoGo 扫描 Downloads 依赖自身存储权限 | ACS 已有 `READ/WRITE_EXTERNAL_STORAGE`、`MANAGE_EXTERNAL_STORAGE` 等（`AndroidManifest.xml:17-21`）；优先 SAF 选择器，扫描失败降级不影响 app 私有目录安装 |

### 4.9 内置模板共存与导出/迁移

**结论（设计建议）**：**短期共存，不整体迁移**。ACS 17 个内置模板保持 Kotlin 实现 + assets（编译进 APK），因为：
- Flutter/RN/CMP 依赖 `CrossPlatformDependencyInstaller` 与模板专属资源（`TemplateProjectCreator.kt:178-183`）；
- UbuntuService 依赖 `UbuntuServiceRuntimePacks`、`proot`/`ubuntuservice` 模块源码注入（`core/app/build.gradle.kts:319-405`）；
- MCU 是纯 C 非 Gradle 工程；QuickDevelop 是中文组件源码生成；NativeCpp/GameActivity 有 NDK/CMake 校验与 `requiresAcsHomeProjectsDir` 约束；
- 内置模板有稳定的 `templateId`（simpleName），AI 工具与历史偏好已依赖。

**共存机制**：
- `TemplateCatalog` 合并 `TemplateRegistry` 内置列表与 `CgtTemplateAdapter` 外部列表；ATC 卡片标注来源（内置/外部）；排序保留内置顺序，外部模板按分类追加（可按名称排序）。
- 名称/ID 冲突：外部模板 `templateId` 使用 `cgt:` 前缀，不与内置 simpleName 冲突；Manager 只展示外部 `.cgt`（内置模板不列或单独分区展示，不参与卸载）。
- `TemplateProjectCreationPort.listTemplates()` 同时返回内置与外部；`create()` 两者都支持（外部使用默认/extra 参数）。
- 旧 `utilities/templates-impl` 的 9 个模板保持不进入 ATC（避免与内置 EmptyActivity/BasicActivity 重名），仅在旧 `TemplateDetailsFragment` 路径存在；后续可随旧栈整体退役。

**可选导出/迁移工具（阶段 4）**：
- 目标：把“结构简单、纯静态输出”的内置模板导出为 `.cgt`，用于示例/社区分发/格式验证，不替换内置实现。候选：`EmptyActivity`、`BasicActivity`、`NoActivity`、`ComposeEmptyActivity`、`BottomNavigationActivity`、`NavigationDrawerActivity`、`ResponsiveActivity`（无动态依赖安装/原生/特殊运行时）。
- 方式（离线构建工具 `tools/cgt-export`，非 app 运行时）：
  1. 以固定规范参数（工程名 `SampleApp`、包名 `com.example.sampleapp`、Kotlin/Java 各一份、minSdk 固定、useKts）运行内置模板生成到临时目录；
  2. 生成 `templates.json` 与 `template/template.json`（required/optional/system 标识符）；
  3. 对生成文件做占位符替换：包路径/包名 → `PACKAGE_NAME`（路径中为目录段、内容中为 `${{ PACKAGE_NAME }}`）、工程名 → `${{ APP_NAME }}`、应用显示名 → `${{ APP_NAME }}`、版本号 → `${{ AGP_VERSION }}` 等 system 标识符；文本源码/资源转为 `.peb`，二进制原样复制；
  4. 打包后用 `ZipTemplateReader` + `ZipRecipeExecutor` 对同一规范参数重建，与内置模板输出做逐文件 golden diff（允许差异仅限时间戳/无关空白）；
  5. 产物作为示例 `.cgt` 进入 `templates-v1` Release（三源同步），并在 CI 跑校验测试。
- 复杂模板（Flutter/RN/CMP/UbuntuService/MCU/QuickDevelop/NativeCpp/GameActivity/LibGdx）**不导出**，继续内置；若未来要迁移，需先把其动态逻辑改写为 `.peb` + 静态资产，属于独立工程。

### 4.10 与 01 / 09 的关系

- **01 插件体系**：`core/plugin-api` 的 `IdeTemplateService` 契约与 `plugin-manager` 的 `IdeTemplateServiceImpl` 归属 01 的基础设施；本专题阶段 4 接入。Manager 的 Plugins tab 在 01 落地后复用同一 `ManagerScreen`；未落地前 Templates 单 tab。
- **09 AI 插件接口**：无直接代码依赖；`create_project`/`list_project_templates` 通过 `ProjectCreationPort` 复用本专题的模板目录。若 09 的插件工具要创建项目，同样走该端口。
- **07b 工程化**：`experimental` 开关可复用 `Experiment` 枚举/文件旗标（CoGo 已有 `EXPERIMENTS.md`）；若尚未落地，先用独立偏好并在 07b 落地后迁移。

---

## 5. 分阶段实施计划

> 每阶段都必须自身可运行、可验收；未列入本阶段的组件明确不做，禁止留下半截实现。

### 阶段依赖

```
阶段 0（内核：解析/执行/测试）
   │
   ▼
阶段 1（首期闭环：安装 .cgt + 向导创建工程）
   │
   ├──────────────┐
   ▼              ▼
阶段 2（Manager 完整 + 外部 Intent/Downloads）
   │
   ▼
阶段 3（远程 catalog + 校验/签名/更新/离线/CN）
   │
   ▼
阶段 4（插件贡献 + 导出工具 + extensions 策略）← 依赖 01 插件体系
```

### 阶段 0 — 模板内核与 `.cgt` 解析执行（可测试闭环）

- **交付**：
  1. `Environment` 增加 `TEMPLATES_DIR`/`TEMPLATES_STAGING_DIR`/`TEMPLATES_CACHE_DIR`。
  2. 移植 Pebble 4.1.1（含 Android lexer 修复与 NOTICE）、`unbescape` 依赖。
  3. 升级 `utilities/templates-api` 模型（§4.2.2，向后兼容旧 9 模板编译）；增加 `baseZipProject`（或适配 ACS 版本的 `ZipRecipeExecutor`）。
  4. `utilities/templates-impl` 新增 `zip` 包：`ZipTemplateConstants`/`ZipJson`/`ZipTemplateReader`/`ZipRecipeExecutor`/`TemplateWarning`；`TemplateProviderImpl` 加载 `.cgt` 并暴露 `warnings`；`ConstraintVerifier` 对齐（明确处理 `UNIQUE`）。
  5. `CgtTemplateBuilder`（纯 zip 生成，供测试/后续插件复用）。
  6. 单测覆盖（见 §6.1）。
- **完成态**：JVM/Robolectric 测试可构造 `.cgt`、解析元数据/参数、执行 recipe 到临时目录，断言渲染内容/路径替换/语言过滤/布尔路径开关/错误清理/路径穿越拦截/警告；旧模块单测全绿。
- **禁止半成品**：不得只解析不执行（或反之）；不得保留未接线的 `zip` 类；`extensions.jar` 必须显式禁用并产生 warning（或明确不做加载）；不得修改旧模板输出。
- **依赖**：无。

### 阶段 1 — 首期闭环：导入 `.cgt` 并创建工程

- **交付**：
  1. `CgtTemplateDescriptor`/`CgtTemplateAdapter`/`TemplateCatalog`；`TemplateRegistry.getAllTemplates()`/`getTemplateById()` 合并外部模板；`reloadExternal()`；稳定 ID `cgt:<archiveBase>:<entryPath>`。
  2. 最小 `TemplateManagerActivity` + Compose Templates 页：列出已安装外部 `.cgt`、通过 SAF 选择器导入、安装确认（含冲突覆盖/重命名最小实现）、卸载、空态/错误提示；安装后 reload provider + catalog。
  3. ATC 向导接入外部模板：卡片/搜索/分类；选项页动态字段与用户 text/checkbox；`validateInputs` 按模板裁剪；`TemplateProjectCreator.Request` 支持 `userParams`/`initGit`；`CgtTemplateAdapter.create` 走 `ZipRecipeExecutor`（修复空目录早退）；创建后登记 `ProjectManager`、复用 slim/Gradle 镜像、警告展示。
  4. AI 端口：`list_project_templates` 包含外部模板（稳定 ID/元数据），`create_project` 能创建外部模板（使用默认 user 参数）；或阶段 1 明确不把外部模板放进 AI 列表（二选一，**禁止列表有但创建失败**）。
  5. 设备验收路径（见 §6.2）。
- **完成态**：黑鲨实机：从 SAF 导入一个 `.cgt` → Manager 显示已安装 → 打开创建项目向导能看到该模板 → 选它、填参数、创建成功 → 打开工程且文件内容正确（含包名/类名/用户参数替换）→ 内置模板创建不回归；卸载后向导不再显示；损坏/路径穿越 `.cgt` 被拒且不产生工程目录外文件。
- **禁止半成品**：
  - 不允许“安装成功但向导看不到”（安装必须 reload 且 catalog 合并生效）；
  - 不允许“向导看得到但创建失败/空工程”（创建链路必须打通并清理失败目录）；
  - 不允许外部模板出现在 AI `list_project_templates` 却无法 `create_project`；
  - 不允许动态字段只显示不传值，或隐藏字段仍被强制校验；
  - 不允许跳过 `TemplateNames`/路径安全校验。
- **依赖**：阶段 0。

### 阶段 2 — Manager 完整功能与文件来源

- **交付**：
  1. 完整 Compose `TemplateManagerScreen`/`TemplateListItem`/`TemplateManagerDialogs`（卡片、多模板子列表、详情、安装/卸载/删除确认、删除源选项、加载态、可复制错误）；`TemplateManagerViewModel`（取消旧扫描、收集 `installs` 流）。
  2. `TemplateRepositoryImpl`（扫描 `TEMPLATES_DIR` + Downloads、去重、过滤 `.pending-`/`.trashed-`/`core.cgt`、跳过损坏文件、provenance）；`TemplateCollectionRepositoryImpl`（inspect 纯元数据化、冲突/保留名/路径检查、staging+backup+原子替换、reload、事件流）；`AddonFiles`。
  3. `DownloadPickerDialog`/`DownloadFilesRepositoryImpl`（按 tab 过滤 `.cgt`，最新优先）；`ExternalFileInstallActivity` + `AndroidManifest` `.cgt` intent-filter（content/file，大小写）；`InstallFileAction` 对 `.cgt` 的安装动作；重命名建议与并发请求 generation 防护（可简化但需保证不串请求）。
  4. `ExternalFileInstallViewModel` 的最小可用实现（setup 可用性轮询/复制到 staging/校验/冲突/确认/安装/清理）。
  5. 若 01 的 `ManagerScreen` 已存在：改为双 tab；否则保持 Templates 单 tab，预留 `ManagerScreen` 包装。
- **完成态**：三种入口（Manager 下载列表、SAF 选择器、外部 VIEW Intent / 编辑器安装动作）走同一套校验/冲突/安装语义；安装/卸载/删除后列表无需重启刷新；MediaStore 占位文件不展示；`core.cgt` 不可卸载/不可安装副本；旋转/进程重建不丢对话框状态（按路径键恢复）。
- **禁止半成品**：不得出现两套安装语义；不得保留不工作的菜单项（如“更新”未实现则阶段 3 再加）；不得让不可解析归档导致列表崩溃或显示假卡片；不得把 staging 临时文件留在 `TEMPLATES_DIR`。
- **依赖**：阶段 1。

### 阶段 3 — 远程模板目录、校验/签名、更新、离线与 CN

- **交付**：
  1. `templates-v1` 目录格式（`catalog.json` + `.cgt` 资产，GitHub/Gitee 同名同步；三源同步脚本/流程说明）；`TemplateCatalogClient` 使用 `MirrorSources.candidates("templates-v1", ...)` + `MirrorSources.download(...)`；缓存 `TEMPLATES_CACHE_DIR/catalog.json`。
  2. `TemplatePackageVerifier`：size/sha256 必校验；catalog 可选签名（内嵌公钥、`keyId`，`SHA256withECDSA`/`SHA256withRSA`）；归档解析/兼容性（`formatVersion`/`minAcsVersionCode`）/安全限制校验。
  3. 更新流程：版本比较、卡片“可更新”、确认覆盖安装（复用原子替换）、安装后 reload；不自动后台更新。
  4. 离线：catalog 缓存读取、离线状态提示、可选 `.cgt` 缓存；无网时已安装/内置模板可用。
  5. CN 渠道：`MirrorSources` 已按 `BuildConfig.CN_MIRROR` 排序（`IDEApplication.kt:187`），验证 Gitee 优先与 gh-proxy 回退；日志记录实际源主机。
  6. 实验性模板门控：`experimental` 项在开关关闭时隐藏/禁装（复用 07b `Experiment` 或独立偏好）。
  7. 单测：sha256/大小不匹配、签名有效/无效、版本比较、离线缓存、CN 顺序（注入假 prober/下载器）。
- **完成态**：实机联网：刷新目录 → 安装远程 `.cgt`（校验失败被拒、签名/哈希正确成功）→ 新版本出现可更新 → 覆盖安装生效 → 开飞行模式仍能看已安装模板与缓存目录；CN 构建日志显示优先 Gitee 源；`MirrorSources` 日志能正面证明源顺序。
- **禁止半成品**：不得有没有 sha256/大小的目录条目；不得下载校验失败后残留 `.part`/半成品；不得在签名校验失败时仍安装；不得更新后不 reload；不得为 CN 另写一套下载循环。
- **依赖**：阶段 1（可与阶段 2 并行推进，但上线需阶段 2 的 Manager 列表/安装语义）。

### 阶段 4 — 插件贡献、导出工具与生态

- **交付**：
  1. 依赖 01：`core/plugin-api` 增加 `IdeTemplateService` 契约；`plugin-manager` 增加 `IdeTemplateServiceImpl`（`plugin_<id>_` 前缀、`FILESYSTEM_WRITE`、内容相同跳过、`onTemplatesChanged`）与 `PluginProjectManager` 的捆绑模板提取/清理；`PluginManager` 注册服务并在禁用/卸载时清理；**显式调用** `setTemplateReloadListener { TemplateCatalog.reloadExternal() }`（修复 CoGo 无调用点）。
  2. `CgtTemplateBuilder` 通过 `IdeTemplateService.createTemplateBuilder` 暴露给插件（底层复用阶段 0 实现）。
  3. 可选 `tools/cgt-export`：简单内置模板导出 `.cgt` + golden diff 测试（见 §4.9）。
  4. `extensions.jar` 策略落地：默认禁用并 warning；如支持，则仅签名/第一方信任 + 私有 dex 目录 + 文档说明。
  5. 文档：`.cgt` 格式规范（含 ACS 扩展字段）、模板作者指南、addons 发布/三源同步说明；示例 `.cgt`（至少一个手工模板 + 一个 `CgtTemplateBuilder` 生成模板）与测试。
- **完成态**：实机安装一个测试插件（01 体系）→ 插件 `activate()` 注册 `.cgt` → 向导/Manager 立即（或下次打开）可见且无需重启 → 插件禁用/卸载后模板消失；插件用 `CgtTemplateBuilder` 生成的 `.cgt` 可安装并创建工程；示例 `.cgt` 在 GitHub/Gitee 三源同名可下载（常规/CN 均可）。
- **禁止半成品**：不得只定义 `IdeTemplateService` 接口无实现；不得插件卸载后残留 `plugin_` 模板；不得未接线重载监听；不得默认执行 `extensions.jar`；不得把导出工具产物当作内置模板替换品。
- **依赖**：阶段 1/2 + 01 插件体系（阶段 3 可并行/在其后）。

---

## 6. 测试与验收标准

### 6.1 单元测试（JVM/Robolectric，可直接移植 CoGo 用例）

| 测试对象 | 用例要点 | 参考 CoGo 测试 |
|---|---|---|
| `ZipTemplateReader` / `ZipJson` | `templates.json` 缺失/非法、`template.json` 缺失、多模板、`experimental` 跳过、缩略图、user text/checkbox 生成、warning 收集、`formatVersion`/`minAcsVersion`（ACS 新增） | `templates-impl/src/test/.../zip/ZipRecipeExecutorTest.kt`（读取部分可新增） |
| `ZipRecipeExecutor` | 正常渲染；`APP_NAME`/`PACKAGE_NAME`/`CLASS_NAME`/`COGO_CGT_PATH`/`COGO_CGT_DIRECTORY`/system/user 标识符；`.peb` 语法与 `strictVariables`；二进制拷贝；路径包名替换；布尔路径段开关；语言跳过 `.java`/`.kt`；Pebble 解析/求值错误 → `TemplateExecutionException` 且项目目录删除；已有非空目录不动；可疑路径跳过 warning；keystore 失败不丢项目；缺省标识符 warning；`extensions.jar` 禁用 warning | `ZipRecipeExecutorTest.kt`（现有 8 个用例 + 新增空目录/限制/兼容性用例） |
| `ConstraintVerifier` | `NONEMPTY`/`PACKAGE`/`CLASS`/`CLASS_NAME`/`MODULE_NAME`/`LAYOUT`/`FILE`/`DIRECTORY`/`EXISTS` 正反例；`UNIQUE` 明确行为 | `templates-impl/src/test/.../UtilTest.kt`（如适用） |
| `CgtTemplateReader` / `CgtFileItem` | 单/多模板元数据、`displayName`、optional tags、宽松 JSON、1 MiB 上限、派生显示名/版本 chip/多模板判断 | `app/src/test/.../CgtTemplateReaderTest.kt`、`CgtFileItemTest.kt` |
| `TemplateRepositoryImpl` | 扫描分区/去重/跳过损坏/占位过滤/core 排除；安装复制保留源/失败清理/CREATE_NEW 竞争；冲突拒绝；卸载 core 保护；删除仅未安装 | `TemplateRepositoryImplTest.kt` |
| `TemplateCollectionRepositoryImpl` | inspect 成功/损坏/空模板；大小写不敏感冲突；保留名；非法名/路径穿越/canonical parent；staging/backup/替换/恢复；reload 失败不判安装失败；源文件成功后删除；`installs` 事件；并发锁 | `TemplateCollectionRepositoryImplTest.kt` |
| `TemplateManagerViewModel` | 初始加载、install 事件触发重载、安装/卸载/删除成功/失败 effects、取消旧扫描 | `TemplateManagerViewModelTest.kt` |
| `TemplateCatalog` / adapter | 内置+外部合并、稳定 ID、`getTemplateById`、元数据映射（needsPackage/languages）、reload | 新增 |
| 远程校验 | sha256/size 不匹配、签名有效/无效、版本比较、离线缓存、CN 候选顺序（注入假 prober） | 新增（参考 `MirrorSourcesTest.kt` 模式） |
| `CgtTemplateBuilder` | 可复现时间戳、路径清理、`.peb` 语法转换、相同内容不重写、生成归档可被 reader/executor 消费 | `plugin-api/src/test/.../CgtTemplateBuilderTest.kt` |
| ATC/AI 集成 | `TemplateProjectCreationPort.listTemplates` 含外部稳定 id；`create` 外部模板成功/失败清理；内置回归 | 新增（纯逻辑部分） |
| 旧模块回归 | 旧 `utilities/templates-api/impl` 单测与编译；`sortForDisplay`、`TemplateNames`、`parsePlatformDir` | 既有测试 |

### 6.2 真机验收（黑鲨 `9c18cb30`，Android 10 / SDK 29；UI 用 `android-ui-test` 技能）

1. **导入安装**：把测试 `.cgt` 放到 Downloads/通过 SAF 选择 → Manager 安装 → 日志出现安装路径与 provider reload（或 `TemplateCatalog.reloadExternal`）→ 卡片状态变为 Installed；卸载后文件从 `TEMPLATES_DIR` 消失且向导不再显示。
2. **向导创建**：打开创建项目 → 模板列表出现外部模板（名称/描述/来源）→ 选项页显示动态字段 → 创建成功 → 工程目录文件齐全（包名目录/类名/用户参数替换正确）→ 工程能打开/同步；`hasErrorsWarnings` 时提示可见。
3. **内置回归**：用 `EmptyActivity`（或 `BasicActivity`）创建项目，流程与输出不变。
4. **安全**：构造含 `../evil`、绝对路径、超大 `template.json`、损坏 zip 的 `.cgt` → 拒绝/跳过且项目目录外无文件、应用不崩溃；`extensions.jar` 存在时不执行（有日志 warning）。
5. **外部 Intent**（阶段 2）：文件管理器打开 `.cgt` → 进入安装确认/冲突重命名 → 安装成功；编辑器文件 tab 的 Install 动作同样生效。
6. **远程/离线/CN**（阶段 3）：联网刷新目录 → 安装/更新 → 校验失败样本被拒 → 飞行模式仍显示已安装与缓存目录；CN 包日志确认优先 Gitee。
7. **插件**（阶段 4）：测试插件注册/注销模板，无需重启即可在向导/Manager 看到/消失；插件卸载后无残留 `plugin_` 文件。

> 按 `MEMORY.md` 的验收约定：注入/开关类能力以实机日志触发为准，关闭也要证明不触发；UI 操作优先 `android-ui-test`（uiautomator2），不手写坐标脚本。

### 6.3 验收总表

| 阶段 | 必须有的证据 | 判定 |
|---|---|---|
| 0 | 单测全绿（解析/执行/安全/警告）；旧模板编译通过 | 内核闭环 |
| 1 | 实机日志：安装 reload、向导加载外部模板、创建成功/失败清理；工程文件断言；内置回归 | 首期闭环 |
| 2 | 三种安装入口日志/UI 截图；Downloads 过滤/冲突/重命名/卸载/删除；旋转恢复 | Manager 闭环 |
| 3 | 校验失败/成功日志；签名验证；更新；离线缓存；CN 源主机日志 | 远程闭环 |
| 4 | 插件注册/卸载日志；`CgtTemplateBuilder` 产物创建工程；示例 `.cgt` 三源可下载 | 生态闭环 |

---

## 7. 风险、取舍与未决问题

### 7.1 关键风险与取舍

1. **`extensions.jar` 任意代码执行**：CoGo 允许模板归档携带 dex jar 并通过 `DexClassLoader` 加载 Pebble 扩展（`ZipRecipeExecutor.kt:580-673`）。对远程/第三方模板这是 RCE。**取舍**：默认禁用并 warning；仅阶段 4 评估“签名第一方才加载”，或永久不加载（多数模板不需要 Pebble 扩展）。这是与 CoGo 功能对等的有意偏离。
2. **两套模板模型并存**：ATC `Template`（编译态）与 templates-api `Template`（zip/旧栈）字段不一致（`templateNameStr`/`thumbData`/`tooltipTag`/`useToml`/`initGit`/nullable language 等）。需要薄适配器 `CgtTemplateAdapter`，长期维护成本；不建议现在合并两套模型（会牵动 17 个内置模板与 AI 工具）。风险是字段漂移，需单测钉住元数据映射。
3. **CoGo `.cgt` 的隐含假设**：`ZipRecipeExecutor` 假定 `projectDir` 不存在（`:62-65`），而 ACS `TemplateProjectCreator` 预创建空目录（`TemplateProjectCreator.kt:108-130`）——必须适配，否则所有 `.cgt` 创建都会“成功但空工程”。此外 `baseZipProject` 默认 `showInitGit=true`、`showUseKts=false` 强制 KTS、`inspectCollection` 有创建 `PROJECTS_DIR` 的副作用、`Template.templateId` 随机 UUID、`templates.json` 缺失时重复 warning、`ConstraintVerifier.UNIQUE` 抛异常——都需要在移植时修正或明确兼容策略。
4. **版本/兼容性**：CoGo 无 `formatVersion`/`minAcsVersion`；ACS 与 CoGo 的默认 AGP/SDK 常量不同（ACS AGP 9.2.0、targetSdk 35；CoGo AGP 9.3.1、targetSdk 36，见各自 `constants.kt`）。通过 `system` 标识符注入可避免硬编码，但作者若在 `.peb` 里写死版本仍可能生成不可同步的工程。设计增加可选 `minAcsVersionCode`/`formatVersion` 并在创建/安装时提示；同时文档明确推荐使用 `${{ AGP_VERSION }}` 等标识符。
5. **Pebble 移植成本/兼容**：必须使用 CoGo vendored 的 Android 修复版（BSD-3-Clause，保留 NOTICE），不能直接用 Maven 版；`unbescape` 依赖需新增。Pebble 自定义分隔符与 `strictVariables=true` 会拒绝未知变量——对模板作者是好事，但 CoGo 模板可能依赖默认值回退，移植测试要覆盖。
6. **远程目录信任模型**：签名公钥内嵌、签名密钥在发布 CI；未签名模板是否允许安装需要产品决策（设计建议：远程第一方 catalog 强制签名；本地导入允许未签名但明确提示来源“未验证”）。Gitee 附件 1GB 配额与 100MB 单附件限制、三源同名同步需纳入发布流程。
7. **内置模板与外部模板的体验分裂**：外部模板走动态字段，内置模板走固定字段/特殊校验（NDK/CMake、跨平台依赖、MCU）；ATC 向导需要按模板类型分支，测试需覆盖两种路径。外部模板的 `isCrossPlatform=false`，不会触发 `CrossPlatformDependencyInstaller`，若外部模板想生成 RN/Flutter 工程需自行在 `.peb` 中处理依赖（文档说明）。
8. **插件依赖**：阶段 4 强依赖 01 插件体系；若 01 延期，阶段 1–3 不受影响（本地/远程 `.cgt` 可用），但插件贡献与 `IdeTemplateService` 不得以半成品形式提前暴露。
9. **旧 `utilities/templates-impl` 9 模板**：与内置模板功能重叠且未接入 ATC；保留编译可接受，但不应在 Manager/向导中暴露，避免用户看到重复的 Empty/Basic Activity。后续可单独清理。

### 7.2 未决问题

1. ACS 是否打包一个内置 `core.cgt`（例如把简单内置模板导出后作为 `core.cgt` 随 APK 资产落盘），还是完全依赖 17 个编译态模板？——**建议**：阶段 1–3 不打包，保留 `core` 为保留名；阶段 4 视导出工具结果决定。
2. `extensions.jar` 是否永久禁用，还是签名信任后支持？——**建议**：默认永久禁用；如需支持另立安全评审。
3. 远程 catalog 是仅第一方（本仓库 Release）还是支持第三方仓库 URL？——**建议**：阶段 3 仅第一方；第三方仓库需要单独的信任/权限设计。
4. AI `create_project` 是否需要支持外部模板的用户 text/checkbox 参数？——**建议**：阶段 1 用默认值，阶段 2 增加 `extra_params`（JSON 对象）到工具 schema 与 `ProjectCreationPort.Request`。
5. 外部模板的 `appDisplayName` 映射：CoGo 的 `APP_NAME` 实际是工程名；ATC 有独立显示名。**建议**：保持 CoGo 兼容（`APP_NAME`=工程名），额外注入 `APP_DISPLAY_NAME` 供新模板使用。
6. Manager 入口放在主页、设置还是独立菜单？——**建议**：设置/主页均可，阶段 1 放主页“模板管理”入口；阶段 4 与插件管理合并后统一到 `ManagerScreen`。
7. 更新时是否保留旧版本 `.cgt` 备份？——**建议**：原子替换成功即删备份（与 CoGo 一致）；失败保留原文件；不保留历史版本。

---

## 8. 源码索引

### 8.1 CoGo（相对 `CodeOnTheGo/`）

**模板契约与内核**
- `templates-api/src/main/java/org/appdevforall/codeonthego/templates/ITemplateProvider.kt:27-76`
- `templates-api/src/main/java/org/appdevforall/codeonthego/templates/ITemplateWidgetViewProvider.kt:29-59`
- `templates-api/src/main/java/org/appdevforall/codeonthego/templates/template.kt:43-351`
- `templates-api/src/main/java/org/appdevforall/codeonthego/templates/parameters.kt:36-525`
- `templates-api/src/main/java/org/appdevforall/codeonthego/templates/widget.kt:28-60`
- `templates-api/src/main/java/org/appdevforall/codeonthego/templates/RecipeExecutor.kt:29-89`
- `templates-api/src/main/java/org/appdevforall/codeonthego/templates/base/base.kt:56-168`
- `templates-api/src/main/java/org/appdevforall/codeonthego/templates/base/ProjectTemplateBuilder.kt:31-60`
- `templates-api/src/main/java/org/appdevforall/codeonthego/templates/base/templateBuilders.kt:29-75`

**`.cgt` 实现**
- `templates-impl/src/main/java/org/appdevforall/codeonthego/templates/impl/TemplateProviderImpl.kt:39-91`
- `templates-impl/src/main/java/org/appdevforall/codeonthego/templates/impl/ConstraintVerifier.kt:43-207`
- `templates-impl/src/main/java/org/appdevforall/codeonthego/templates/impl/TemplateWarning.kt:3-6`
- `templates-impl/src/main/java/org/appdevforall/codeonthego/templates/impl/TemplateWidgetViewProviderImpl.kt:68-430`
- `templates-impl/src/main/java/org/appdevforall/codeonthego/templates/impl/zip/ZipTemplateConstants.kt:3-42`
- `templates-impl/src/main/java/org/appdevforall/codeonthego/templates/impl/zip/ZipJson.kt:3-70`
- `templates-impl/src/main/java/org/appdevforall/codeonthego/templates/impl/zip/ZipTemplateReader.kt:24-161`
- `templates-impl/src/main/java/org/appdevforall/codeonthego/templates/impl/zip/ZipRecipeExecutor.kt:37-674`
- `subprojects/pebble/build.gradle.kts`、`subprojects/pebble/NOTICE`（Pebble 4.1.1 + Android lexer 修复）

**App 数据层 / Manager / 安装**
- `app/src/main/java/org/appdevforall/codeonthego/templates/manager/models/CgtFileItem.kt:10-82`
- `app/src/main/java/org/appdevforall/codeonthego/templates/manager/parsing/CgtTemplateReader.kt:16-103`
- `app/src/main/java/org/appdevforall/codeonthego/repositories/TemplateRepository.kt:13-34`
- `app/src/main/java/org/appdevforall/codeonthego/repositories/TemplateRepositoryImpl.kt:27-201`
- `app/src/main/java/org/appdevforall/codeonthego/repositories/TemplateCollectionRepository.kt:9-46`
- `app/src/main/java/org/appdevforall/codeonthego/repositories/TemplateCollectionRepositoryImpl.kt:33-237`
- `app/src/main/java/org/appdevforall/codeonthego/repositories/AddonFiles.kt:20-32`
- `app/src/main/java/org/appdevforall/codeonthego/repositories/DownloadFilesRepositoryImpl.kt:7-16`
- `app/src/main/java/org/appdevforall/codeonthego/ui/models/TemplateManagerUiState.kt:6-69`
- `app/src/main/java/org/appdevforall/codeonthego/viewmodels/TemplateManagerViewModel.kt:26-212`
- `app/src/main/java/org/appdevforall/codeonthego/ui/compose/ManagerScreen.kt:159-367`
- `app/src/main/java/org/appdevforall/codeonthego/ui/compose/templates/TemplateManagerScreen.kt:105-275`
- `app/src/main/java/org/appdevforall/codeonthego/ui/compose/templates/TemplateListItem.kt:48-182`
- `app/src/main/java/org/appdevforall/codeonthego/ui/compose/templates/TemplateManagerDialogs.kt:28-260`
- `app/src/main/java/org/appdevforall/codeonthego/activities/PluginManagerActivity.kt:20-120`
- `app/src/main/java/org/appdevforall/codeonthego/viewmodels/ExternalFileInstallViewModel.kt:38-360`
- `app/src/main/java/org/appdevforall/codeonthego/actions/file/InstallFileAction.kt:31-130`
- `app/src/main/AndroidManifest.xml:221-244`（`.cgt`/`.cgp` VIEW intent-filter）

**创建流程**
- `app/src/main/java/org/appdevforall/codeonthego/activities/MainActivity.kt:296-297,818`
- `app/src/main/java/org/appdevforall/codeonthego/fragments/TemplateListFragment.kt:48-170`
- `app/src/main/java/org/appdevforall/codeonthego/fragments/TemplateDetailsFragment.kt:58-279`
- `app/src/main/java/org/appdevforall/codeonthego/utils/ProjectCreationManager.kt:15-76`
- `app/src/main/java/org/appdevforall/codeonthego/utils/TemplateRecipeExecutor.kt:35-81`

**插件贡献**
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/services/IdeTemplateService.kt:6-26`
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/templates/CgtTemplateBuilder.kt:14-398`
- `plugin-manager/src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/services/IdeTemplateServiceImpl.kt:13-137`
- `plugin-manager/src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/project/PluginProjectManager.kt:29-109`
- `plugin-manager/src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/core/PluginManager.kt:348,365-368,949-951,1321-1322,1731-1736`

**内置 `core.cgt` / 目录 / 文档**
- `common/src/main/java/org/appdevforall/codeonthego/utils/Environment.java:38-45,123,151,199`
- `composite-builds/build-deps-common/constants/src/main/java/org/adfa/constants/constants.kt:92-94`
- `app/src/main/java/org/appdevforall/codeonthego/assets/SplitAssetsInstaller.kt:100,219`
- `app/src/main/java/org/appdevforall/codeonthego/assets/BundledAssetsInstaller.kt:107`
- `app/build.gradle.kts:1028,1673-1674,1713-1714`
- `EXPERIMENTS.md`、`common/src/main/java/org/appdevforall/codeonthego/utils/Experiment.kt:11-36`
- `ARCHITECTURE.md:135-137`（addons/dev-assets）
- `docs/PLUGIN_AUTHORING.md:394`、`docs/plugin-api.md:27`、`docs/PLUGIN_API_CHANGELOG.md:684`
- `resources/src/main/res/values/strings.xml:1367,1386-1409,1570-1601,1765-1795`

**测试**
- `templates-impl/src/test/java/org/appdevforall/codeonthego/templates/impl/zip/ZipRecipeExecutorTest.kt`
- `templates-impl/src/test/java/org/appdevforall/codeonthego/templates/UtilTest.kt`
- `app/src/test/java/org/appdevforall/codeonthego/templates/manager/parsing/CgtTemplateReaderTest.kt`
- `app/src/test/java/org/appdevforall/codeonthego/templates/manager/models/CgtFileItemTest.kt`
- `app/src/test/java/org/appdevforall/codeonthego/repositories/TemplateCollectionRepositoryImplTest.kt`
- `app/src/test/java/org/appdevforall/codeonthego/repositories/TemplateRepositoryImplTest.kt`
- `app/src/test/java/org/appdevforall/codeonthego/viewmodels/TemplateManagerViewModelTest.kt`
- `app/src/test/java/org/appdevforall/codeonthego/actions/file/InstallFileActionTest.kt`
- `plugin-api/src/test/kotlin/org/appdevforall/codeonthego/plugins/templates/CgtTemplateBuilderTest.kt`

### 8.2 ACS（相对 `android-acs/`）

**ATC 模板体系**
- `core/app/src/main/java/com/tom/rv2ide/templates/android/Template.kt:30-127`
- `core/app/src/main/java/com/tom/rv2ide/templates/android/TemplateRegistry.kt:24-94`
- `core/app/src/main/java/com/tom/rv2ide/templates/AtcInterface.kt:16-40`
- `core/app/src/main/java/com/tom/rv2ide/templates/AtcWizardDialog.kt:46-931`（模板网格 `:261-297`、分类 `:741-760`、创建 `:512-660`）
- `core/app/src/main/java/com/tom/rv2ide/templates/TemplateProjectCreator.kt:45-291`
- `core/app/src/main/java/com/tom/rv2ide/templates/TemplateNames.kt:9-47`
- `core/app/src/main/java/com/tom/rv2ide/templates/SlimTemplateExport.kt:30-38`
- `core/app/src/main/java/com/tom/rv2ide/templates/GradleMirror.kt:35,182,275,452`
- `core/app/src/main/java/com/tom/rv2ide/templates/preferences/Options.kt:31-185`
- `core/app/src/main/java/com/tom/rv2ide/templates/preferences/WizardPreferences.kt:27-...`
- `core/app/src/main/java/com/tom/rv2ide/templates/android/*.kt`（17 个模板实现；例如 `EmptyActivity.kt:44-537`、`Flutter.kt:67-...`、`ReactNative.kt:75-...`、`McuEsp32Template.kt:39-...`、`McuStm32Template.kt:34-...`、`QuickDevelop.kt:81-...`、`UbuntuServiceTemplate.kt:44-...`）
- `core/app/src/main/assets/<TemplateName>/`（各模板 wrapper/res/资源；`assets/EmptyActivity/gradle`、`assets/Flutter/...` 等）
- `core/app/src/main/res/layout/dialog_atc_wizard.xml:72-365`
- `core/app/src/main/java/com/tom/rv2ide/fragments/MainFragment.kt:843-879`
- `core/app/src/main/java/com/tom/rv2ide/activities/MainActivity.kt:270-272`

**AI 创建端口**
- `core/app/src/main/java/com/tom/rv2ide/artificial/agent/tool/TemplateProjectCreationPort.kt:49-...`
- `core/ai-tool/src/main/java/com/tom/rv2ide/ai/tool/ProjectCreationPort.java:17-140`
- `core/ai-tool/src/main/java/com/tom/rv2ide/ai/tool/ListProjectTemplatesTool.java`、`CreateProjectTool.java`

**旧 `templates-api` / `templates-impl` 平行栈**
- `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/ITemplateProvider.kt:27-...`
- `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/ITemplateWidgetViewProvider.kt`
- `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/template.kt:84-340`
- `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/parameters.kt`
- `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/widget.kt`
- `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/RecipeExecutor.kt`
- `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/base/base.kt:142-...`
- `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/base/ProjectTemplateBuilder.kt:41-193`
- `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/base/AndroidModuleTemplateBuilder.kt:34-...`
- `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/base/ModuleTemplateBuilder.kt:40-...`
- `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/base/FileTemplateBuilder.kt:31-...`
- `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/constants.kt:37-93`
- `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/Sdk.kt`
- `utilities/templates-impl/src/main/java/com/tom/rv2ide/templates/impl/TemplateProviderImpl.kt:41-64`
- `utilities/templates-impl/src/main/java/com/tom/rv2ide/templates/impl/ConstraintVerifier.kt:43-...`
- `utilities/templates-impl/src/main/java/com/tom/rv2ide/templates/impl/TemplateWidgetViewProviderImpl.kt:51-...`
- `core/app/src/main/java/com/tom/rv2ide/fragments/TemplateListFragment.kt:42-110`
- `core/app/src/main/java/com/tom/rv2ide/fragments/TemplateDetailsFragment.kt:34-99`
- `core/app/src/main/java/com/tom/rv2ide/adapters/TemplateWidgetsListAdapter.kt:34`
- `core/app/src/main/java/com/tom/rv2ide/utils/TemplateRecipeExecutor.kt:31-60`

**环境 / 镜像 / 构建 / 签名 / 入口**
- `core/common/src/main/java/com/tom/rv2ide/utils/Environment.java:41-123`
- `core/common/src/main/java/com/tom/rv2ide/utils/MirrorSources.kt:52-...`（`:55,59,191,212,225,257`）
- `core/app/src/main/java/com/tom/rv2ide/app/IDEApplication.kt:184-187`
- `core/app/build.gradle.kts:176,283-405,446-462,498,623-624`
- `core/app/src/main/AndroidManifest.xml:17-21,194-223`
- `external/atc/src/main/kotlin/com/tom/androidcodestudio/project/manager/ProjectManager.kt:62,111,310`
- `external/atc/src/main/kotlin/com/tom/androidcodestudio/project/manager/builder/ProjectStructureBuilder.kt:30`
- `core/app/src/main/java/com/tom/rv2ide/services/builder/SigningManager.kt`、`SigningStore.kt`
- `settings.gradle.kts:118-...`（`:utilities:templates-api`/`templates-impl` 在 188-189，`:external:atc` 在 134）

**测试**
- `core/app/src/test/java/com/tom/rv2ide/templates/PlatformSdkParseTest.java`
- `core/common/src/test/java/com/tom/rv2ide/utils/MirrorSourcesTest.kt`
- `core/ai-tool/src/test/java/com/tom/rv2ide/ai/tool/CreateProjectToolTest.java`

---

## 附：移植检查清单（打印版）

- [ ] `Environment.TEMPLATES_DIR` 已创建并用于所有安装/加载路径。
- [ ] Pebble vendored 4.1.1（含 Android 修复 + NOTICE）已接入，`unbescape` 已加。
- [ ] `ZipTemplateReader`/`ZipRecipeExecutor`/`ZipJson`/`ZipTemplateConstants`/`TemplateWarning` 已移植，`extensions.jar` 默认禁用。
- [ ] `TemplateProviderImpl` 加载 `.cgt` 并暴露 `warnings`；坏归档不阻断其他归档。
- [ ] `TemplateCatalog` 合并内置 + 外部；外部模板稳定 ID 为 `cgt:<archive>:<entry>`。
- [ ] `AtcWizardDialog` 支持外部模板卡片/动态字段/条件校验；`TemplateProjectCreator` 支持 `userParams`/`initGit`；修复空目录渲染。
- [ ] `TemplateProjectCreationPort`（AI）列表与创建对内置/外部一致。
- [ ] Manager（Templates tab）完成安装/卸载/删除/多模板详情/冲突重命名/下载源删除选项。
- [ ] 外部 VIEW Intent + 编辑器 Install 动作可用（manifest + Activity）。
- [ ] 远程 catalog：sha256/大小/签名校验、缓存、离线、CN 镜像（`MirrorSources`）、更新确认。
- [ ] 插件 `IdeTemplateService`（01 落地后）：`plugin_` 前缀、权限、清理、reload 监听真正接线。
- [ ] 内置模板导出工具（可选）与 `.cgt` 格式/作者文档。
- [ ] 所有阶段验收证据齐备；无未接线接口、无半成品 UI。
