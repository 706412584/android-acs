# 仓库内本地 Maven 仓库

`settings.gradle.kts` 的 `dependencyResolutionManagement.repositories` 把本目录作为
maven 仓库（在 google()/mavenCentral() 之前）。

## com.tom.rv2ide.patched:compose-foundation:1.7.6-patched

`androidx.compose.foundation:foundation:1.7.6`（Google Maven，sha256 `5ccb96ba…f597c`）
的方法级补丁版。由 `tools/compose-foundation-patch/PatchFoundation.java` 生成
（产物 sha256 `fb563db7…6b62b9c8`，见该目录 README）。

**为什么**：1.7.6 的 `MultiSelectionLayout.createSubSelections` 在选区两端落在同一个
selectable、且 `handlesCrossed` 与 offset 顺序不一致时 `check` 抛
`IllegalStateException: unexpectedly miss-crossed selection`（r13 用户崩溃，拖动手柄
选字时触发）。上游修复 `androidx/androidx 35f4013a95`（b/595191399）尚未进任何发布版，
先把该分支改为与 `SingleSelectionLayout` 相同的 uncross normalize。

**为什么放在本地 maven 而不是 `libs/*.aar` + `files(...)`**：`:assistant:ui` 是 Android
library 模块，AGP 不允许 library 直接依赖本地 `.aar` 文件（`bundle*Aar` 报
"Direct local .aar file dependencies are not supported when building an AAR"）。
发布成 maven 坐标后三个模块（core/app、assistant/ui、assistant/app）都用同一行
`implementation("com.tom.rv2ide.patched:compose-foundation:1.7.6-patched")`。

**使用**：三个模块的 `build.gradle.kts` 用上述坐标，并在 `configurations` 里
`exclude` 掉 Maven 的 `foundation` / `foundation-android`（否则类重复）；因排除了
foundation，显式补回了它原本传递来的 `foundation-layout:1.7.6`、`animation:1.7.6`、
`collection:1.4.0`。

**移除**：Compose 升级到包含该修复的版本后，删掉本目录的 `com/tom/`、settings 里的
maven 仓库条目和三处坐标/exclude，恢复 Maven 的 foundation 依赖。
