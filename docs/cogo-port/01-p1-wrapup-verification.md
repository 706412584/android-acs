# 01 P1 · 收尾验证（权限矩阵 / 构建动作桥接 / IdeProjectManipulationService）

> 日期：2026-12-24
> 参考：[01-plugin-system.md](01-plugin-system.md) §5.2 P1

## 1. 服务权限矩阵与未实现方法返回约定（验证）

- `plugin-manager/src/test/.../services/PluginServicePermissionMatrixTest.kt`：7/7 通过
  （`system.commands` 门禁、工作目录越界、`IdeBuildService` 未注入 provider 时回调明确失败）。
- `PluginWorkspaceEventsTest`：24/27 通过（3 项 `aSavedFileHasTheSameFormAsTheProjectDirectory`
  失败为 Windows 无创建符号链接权限的环境限制，与本次改动无关）。
- 同批 `:plugin-manager:testDebugUnitTest` 其余失败（`PluginUninstallTest`/`PluginBuildFilesTest`/
  `IdeCommandServiceImplTest`/`IdeTerminalServiceImplTest`/`PluginTooltipTablesTest` 等）均为
  Windows 环境差异（无符号链接特权、无 bash、chmod 语义不同）。

## 2. 构建动作工具栏桥接（验证）

- 代码：`core/app/.../actions/build/PluginBuildActionItem.kt`（`plugin.build.<pluginId>.<actionId>`，
  运行/取消、输出进 Build Output、`toolbarActionsToHide` 只放行 `BUILD_HIDEABLE`）、
  `EditorActivityActions.refreshPluginBuildActions`（只重建 `plugin.build.*`）、
  `EditorHandlerActivity.refreshPluginToolbarActions`、`PluginHostRuntime` 加载完成后刷新。
- 新增设备测试 `core/app/src/androidTest/kotlin/com/tom/rv2ide/plugins/PluginBuildActionDeviceTest.kt`
  （黑鲨 `9c18cb30`，2 项通过）：
  - manifest `build_actions` 动作注册后出现在 `ActionsRegistry` 的 `EDITOR_TOOLBAR`；
    `cleanupPlugin` + 刷新后消失；
  - `BuildActionExtension` 动作注册进工具栏；`toolbarActionsToHide()` 只接受 `BUILD_HIDEABLE`
    （`QUICK_RUN` 放行、`SAVE` 忽略）；清理后动作与隐藏项均移除。

```
:core:app:assembleDebugAndroidTest --offline → BUILD SUCCESSFUL
adb install -r core/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
am instrument -w -e class com.tom.rv2ide.plugins.PluginBuildActionDeviceTest \
  dev.acs.ide.test/androidx.test.runner.AndroidJUnitRunner
→ OK (2 tests)
```

## 3. `IdeProjectManipulationService` 权限门禁与实现（补齐）

原实现是单例 + 三个 provider（宿主从未注入，永远静默 `false`），也没有 `project.structure` 约束，
不满足 P1 完成态「`IdeProjectManipulationService` 受 `project.structure` 约束」与
「不允许 `return false` 的空实现」。

- `plugin-manager/.../services/IdeProjectManipulationServiceImpl.kt`：改为按插件构造
  `(pluginId, permissions, projectRootProvider)`；三个方法都要求 `PluginPermission.PROJECT_STRUCTURE`
  （缺权限抛 `SecurityException`）；没有打开项目返回 `false` 并记日志。
- 新增 `ProjectManipulationFiles.kt`（纯 JVM）：
  - `addDependency`：把依赖行插入 `build.gradle(.kts)` 的 `dependencies { ... }` 块（跳过注释/字符串
    里的花括号；没有该块时追加一个 `dependencies { ... }` 块；重复依赖幂等）；只接受项目根内
    `build.gradle(.kts)`；
  - `addStringResource`：写入 app 模块 `src/main/res/values/strings.xml`（XML 转义；缺失时创建；
    资源名 `^[a-z][a-z0-9_]*$`；同名已存在返回 false）；
  - `deleteFile`：只删项目根内普通文件（目录、越界路径、符号链接逃逸拒绝）。
- `PluginManager`：`IdeProjectManipulationService` 注册改为传 `pluginId`/`permissions` 与
  `openProjectRoot()`。
- 测试（`:plugin-manager:testDebugUnitTest`）：
  - `IdeProjectManipulationServiceImplTest` 10 项：权限门禁、无项目返回 false 不改文件、
    插入/追加依赖、注释与字符串花括号、非法输入/越界路径、字符串资源转义/重复/非法名/创建/无
    Android 模块、删除文件与越界拒绝；
  - `PluginManagerProjectManipulationTest`（Robolectric）2 项：按插件权限与编辑器当前项目构造；
    无 `project.structure` 抛 `SecurityException`；无打开项目返回 false 且文件不变。
