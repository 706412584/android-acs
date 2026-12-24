# 06 模板体系 · 阶段 2 — Manager 完整功能与文件来源 · 验证记录

> 日期：2026-12-21
> 参考：[06-templates.md](06-templates.md) §4.5 流程 1/2、§4.6 UI、§5 阶段 2
> 前置：06 阶段 1 首期闭环（外部 `.cgt` 安装 + 向导创建）、阶段 2 非 UI 数据层
> （`TemplateRepositoriesTest` 11 项），阶段 3 目录/校验/安装（`TemplateInstaller` 等）。

## 产物

### 共享安装流程（唯一语义）
- `core/app/.../templates/manager/TemplateInstallFlow.kt`：新增
  `TemplateCollectionRepository.prepareInstall(candidate, rawName)` —— 名称规范化 →
  `inspectCollection` → `findExistingCollision` → `suggestUniqueBaseName`。
  外部 `ExternalFileInstallActivity`、Manager 的 SAF 导入 / 下载列表 / 目录下载/更新 **全部**
  走这条流程，随后统一 `installCollection(...)`（底层 `TemplateInstaller` 原子替换 + 重载）。
  `TemplateManagerActivity` 不再直接调用 `TemplateInstaller.install`。
- `core/app/.../templates/manager/TemplateCollectionNaming.kt`：严格名称规范化/校验与
  有上限的唯一名建议（`name-2`、`name-3` …）。
- `core/app/.../templates/manager/TemplateItemDisplay.kt`：显示名回退、版本 chip、
  目录条目与已安装归档匹配（文件名/归档基名/显示名/模板名）、模板详情文本。

### Manager UI（`TemplateManagerActivity`，WorkspacePage 视图风格）
- 数据层改为 `TemplateRepositoryImpl` + `TemplateCollectionRepositoryImpl` +
  `DownloadFilesRepositoryImpl`；仓储回调 `TemplateRegistry.reloadExternal()`，
  监听 `installs` 流并在 `onResume`/操作后刷新。
- 已安装 tab：显示名、来源（用户导入 / 来自插件 `plugin_` 前缀）、模板数量/版本/文件名；
  点卡片打开详情 sheet：文件路径、来源、每个模板的名称/版本/描述、卸载（确认 sheet；
  `core.cgt` 保留名拒绝）。
- 下载文件 tab：`DownloadFilesRepositoryImpl` 最新优先；点击安装进入共享流程；
  ⋮/详情提供「安装」「删除下载」（`deleteDownloadFile`）。
- 模板目录 tab：远程目录（`TemplateCatalogClient`，缓存/离线提示保留）；用
  `TemplateInstaller.isUpdateAvailable` 标「可更新」；下载后进入同一确认/覆盖安装流程
  （已安装时走冲突覆盖确认）。
- SAF 导入（`OpenDocument`）→ 临时副本 → `prepareInstall` → 确认 / 冲突重命名或覆盖。
- 空态、加载态、错误提示与可复制错误沿用 WorkspacePage。

### 外部安装入口
- `core/app/.../activities/ExternalFileInstallActivity.kt`（exported、`singleTask`）：
  接收 `ACTION_VIEW` 的 `content://` / `file://` `.cgt`；复制到 app 私有 staging →
  `prepareInstall` → 无冲突显示确认 sheet（模板集合名/文件名/`包含模板：…`）→
  `installCollection` → toast「模板已安装」；冲突时提供「覆盖安装」或输入新名称后
  「重命名安装」（校验非法/已存在名称）；generation 计数防并发 Intent 串请求，
  取消/失败/损坏归档/缺 uri 均清理临时文件并安全结束。
- `AndroidManifest.xml`：`ExternalFileInstallActivity` 的 `ACTION_VIEW` filters：
  `content`/`file` scheme、`.cgt`/`.CGT` pathPattern、带/不带 mime 的兜底
  （含 `application/octet-stream` / `application/zip`）；损坏/缺少文件名后仍会按
  DISPLAY_NAME 重新校验。
- `core/app/.../actions/filetree/InstallFileAction.kt`：文件树中仅 `.cgt` 可见的
  「安装模板」动作；通过 FileProvider（`${applicationId}.fileprovider`，回退
  `${applicationId}.providers.fileprovider`）以 content URI 启动同一 Activity；
  `EditorActivityActions` 注册到文件树动作组。
- 资源：`core/app/src/main/res/values/workspace_strings.xml` 与 `values-zh-rCN` 新增文案
  （`ws_install_template*`、`ws_template_*`、`ws_rename_install`、`ws_overwrite` 等）。

### 测试
- `TemplateCollectionNamingTest`（3 项）
- `TemplateInstallFlowTest`（3 项）
- `TemplateItemDisplayTest`（4 项）
- 既有 `TemplateRepositoriesTest`（11 项）

```
./gradlew :core:app:testDebugUnitTest \
  --tests "com.tom.rv2ide.templates.manager.*" --offline
→ 21 tests, 0 failures
```

## 黑鲨实机验证（9c18cb30，Android 10；APK 1.0.0+gh.r10-local / versionCode 1060）

1. **Manager 渲染**：设置 → 模板管理：三 tab「已安装 / 模板目录 / 下载文件」；
   已安装列表显示 `Demo Template`（`用户导入 · v1.0`，`Demo.cgt`）、计数与引导文案。
2. **外部 VIEW Intent 安装**：
   `am start -a android.intent.action.VIEW -d file:///sdcard/Download/HelloTemplate.cgt`
   → 打开 `ExternalFileInstallActivity`，确认 sheet 显示
   「安装模板集合？」/ `external-*.cgt` / `包含模板：Hello Template` / 备注；
   点「确认安装」→ toast「模板已安装」→ 返回管理页自动刷新为「已安装 · 2 个模板」，
   新增 `Hello Template`（`用户导入 · v1.0.0` / `HelloTemplate.cgt`）；
   `files/home/.androidide/templates/HelloTemplate.cgt` 存在（1458 B）。
3. **详情与卸载**：点 `Hello Template` → sheet 显示绝对路径、`用户导入`、
   `Hello Template / v1.0.0 / Minimal Android project generated from a .cgt archive (sample).`、
   「卸载」→ 确认 sheet「卸载「Hello Template」？」→ 卸载后模板目录仅剩 `Demo.cgt`，
   列表回到「已安装 · 1 个模板」。
4. **向导创建外部模板工程**：管理页「去创建项目」→ 搜索 `Hello` → `Hello Template`
   （外部模板 (.cgt)）→ 下一步（外部模板配置页）→ 创建 →
   `AndroidIDEProjects/MyProject152376` 生成 `README.md` / `settings.gradle` / `app/build.gradle`；
   README 渲染 `MyProject152376` 与包名 `com.example.myapp152376`，`build.gradle` 的
   `namespace` / `applicationId` 同为该包名、minSdk/targetSdk 已代入标识符；
   卸载模板后工程仍在（符合「卸载外部模板不会删除已创建的项目」）。
5. **损坏归档**：`file:///sdcard/Download/bad.cgt`（9 字节非 zip）→ 安装 Activity
   提示后自动结束，已安装列表不变，无崩溃（logcat 无 FATAL）。
6. **模板目录**：点开目录 tab 后设备当前到 GitHub/Gitee 网络极慢，等待窗口内仍显示
   「正在加载…」，本次未复验完成；阶段 3 已于 2026-12-19 在黑鲨验证目录拉取 / 校验 / 下载
   （见 [06-phase3-verification.md](06-phase3-verification.md)），且本次目录 UI 代码路径
   与之相同（`loadCatalog`）。

## 未做 / 备注
- 旋转 / 进程重建后 Manager 对话框状态按路径键恢复未实现（阶段 2 完成态的一项，简化保留）。
- 目录条目与已安装归档的匹配是启发式（文件名/显示名/模板名），改名的归档可能不被标为「可更新」。
- 编辑器文件树动作 `InstallFileAction` 的设备端点击未在本次走查（入口注册、URI 授权与 Activity
  走查均由外部 VIEW Intent 的同路径验证覆盖）。

## 代码审查修复（2026-12-21）
- **M2（高）**：`ExternalFileInstallActivity.stageIncoming` 增加大小硬上限 `MAX_INCOMING_BYTES = 200 MB`：
  复制前先查 `OpenableColumns.SIZE` 拒绝超大文件，复制循环内累计超限立即中止并删除临时文件
  （防任意 App 通过导出的 VIEW intent 反复投递打满私有存储）。
- **Minor 5**：目录下载安装改用 `File.createTempFile("download-<name>-", ".cgt", stagingDir)` 唯一临时名，
  避免确认弹窗挂起期间重复下载共用同一 `dest`。
- **Minor 11**：`TemplateCollectionNaming.suggestUniqueBaseName` 的循环下界改为 `coerceAtLeast(2)`，
  `maxAttempts=1` 不再把已知被占用的原名作为建议返回（测试补充）。
- 其余审查项（目录匹配启发式、旋转恢复、目录网络复验等）保留为已知限制。

## 审查修复后复验（2026-12-21 22:39，黑鲨 9c18cb30）
重新 `assembleDebug`（versionCode 1060）覆盖安装后回归：
`file:///sdcard/Download/HelloTemplate.cgt` VIEW → 确认 sheet →「确认安装」→ toast
「模板已安装」，`files/home/.androidide/templates/HelloTemplate.cgt` 1458 B；模板管理页
显示「已安装 · 2 个模板」/ `Hello Template`，详情 sheet 完整；卸载后回到「已安装 · 1 个模板」、
仅剩 `Demo.cgt`。logcat 无 FATAL。
