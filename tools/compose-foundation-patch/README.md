# Compose Foundation 1.7.6 选择区崩溃补丁

给 `androidx.compose.foundation:foundation:1.7.6` 的
`MultiSelectionLayout.createSubSelections` 打方法级补丁，产出仓库内本地 maven 制品
`gradle/local-maven/com/tom/rv2ide/patched/compose-foundation/1.7.6-patched/compose-foundation-1.7.6-patched.aar`
（坐标 `com.tom.rv2ide.patched:compose-foundation:1.7.6-patched`），替换 Maven 上的原制品。
`core/app`、`assistant/ui`、`assistant/app` 三个模块都使用它。

## 修什么

用户崩溃（r13，Xiaomi 23113RKC6C）：

```
java.lang.IllegalStateException: unexpectedly miss-crossed selection:
  Selection(start=AnchorInfo(direction=Ltr, offset=97, selectableId=14),
            end=AnchorInfo(direction=Ltr, offset=81, selectableId=14),
            handlesCrossed=false)
  at ...MultiSelectionLayout.createSubSelections(SelectionLayout.kt:221)
  at ...SelectionManager.selectionChanged(SelectionManager.kt:890)
  at ...SelectionManager$handleDragObserver$1.onDrag(SelectionManager.kt:711)
```

拖动选择手柄时，`MultiSelectionLayout` 的两个 anchor 落在同一个 selectable
（selectableId 相同），但 `handlesCrossed` 与 offset 的顺序不一致：1.7.6 在这个分支
只做 `check(...)` 并抛异常。同版本的 `SingleSelectionLayout.createSubSelections`
在同一位置做的是「uncross handles」normalize，Multi 没做。

上游修复：`androidx/androidx` 提交 `35f4013a95`（2026-12-11，
"Fix selection crash when both handles map to one box in MultiSelectionLayout"，
Fixes: 595191399）。截至 2026-12-31 的已发布版本（1.10.1 / 1.12.0 / 1.13.1 /
1.14.0-alpha03）都还没包含该修复（1.14.0-alpha03 的 `crossStatus` 仍按 slot 顺序，
`createSubSelections` 也没有 normalize）。项目钉在 1.7.6，所以自行打补丁。

## 补丁内容

在 `MultiSelectionLayout.createSubSelections(selection)` 方法开头前插：

```kotlin
if (selection.start.selectableId == selection.end.selectableId) {
    val shouldBeCrossed = selection.start.offset > selection.end.offset
    val normalized =
        if (selection.handlesCrossed == shouldBeCrossed) selection
        else Selection(selection.start, selection.end, shouldBeCrossed)
    return longObjectMapOf(selection.start.selectableId, normalized)
}
```

原方法里同 selectable 的 check 分支因此不可达（保留无害），其它多 selectable 逻辑不动。

## 重新生成

输入：Google Maven `androidx.compose.foundation:foundation-android:1.7.6` 的 AAR
（`foundation-release.aar`，sha256 `5ccb96bab040a70f7fdd577faaad75343261c006d42fcc5723a38f50a82f597c`）。

```bash
ASM=<gradle 发行版自带的 asm-9.x.jar>
javac -cp "$ASM" -d build tools/compose-foundation-patch/PatchFoundation.java
java -cp "build;$ASM" PatchFoundation foundation-release.aar \
  gradle/local-maven/com/tom/rv2ide/patched/compose-foundation/1.7.6-patched/compose-foundation-1.7.6-patched.aar
```

同目录的 `compose-foundation-1.7.6-patched.pom` 声明坐标与 packaging=aar（手工维护，改版本时同步）。
产物 sha256：`fb563db76a1459e35fc91ea880ecf65cd8c9a201464f3f9157a749ca6b62b9c8`
（重新生成后若字节不同，更新本文件与 `gradle/local-maven/README.md` 的摘要）。

## 验证

`VerifyPatch.java` 用反射在 JVM 上直接调 `MultiSelectionLayout.createSubSelections`
（`SelectableInfo` 用 `Unsafe.allocateInstance` 绕过构造，避免需要 `TextLayoutResult`）：

- 原版 1.7.6：上述 Selection 抛 `IllegalStateException: unexpectedly miss-crossed selection`
  （与用户崩溃逐字一致）；
- 补丁版：返回 `handlesCrossed=true`（start=97 / end=81 不变）；正常选区
  （start<end, crossed=false）不变；反向不一致（start<end, crossed=true）normalize 为 false。

## 何时移除

升级 Compose 到包含 `35f4013a95` 的版本后：删掉补丁 AAR、三处 `build.gradle.kts`
的 `exclude(group = "androidx.compose.foundation", module = "foundation" / "foundation-android")`
与 `implementation(files(...))`，恢复正常的 Maven 坐标依赖（并删掉为此补加的
`foundation-layout` / `animation` / `collection` 显式依赖——若其它处仍需要可保留）。
