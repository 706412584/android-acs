# Experiments（实验开关）

实验性功能默认关闭，由公共 `Download/` 目录下的一个哨兵文件统一开启（07b 阶段 2）。

## 开启 / 关闭

```bash
# 开启（改完必须 force-stop 再冷启；从最近任务重开不算，旗标每进程只读一次）
adb shell touch /storage/emulated/0/Download/AndroidIDE-ACS.exp
adb shell am force-stop dev.acs.ide

# 关闭
adb shell rm /storage/emulated/0/Download/AndroidIDE-ACS.exp
adb shell am force-stop dev.acs.ide
```

开启后：主页问候语/非主屏标题末尾出现 `.`，点主页标题列出所有实验与跟踪 issue；
日志出现 `Feature flags: experiments=true ...`（`logcat | grep "Feature flags"`）。

其他旗标文件（同目录）：

| 文件 | 作用 |
|---|---|
| `AndroidIDE-ACS.exp` | 实验总开关 |
| `AndroidIDE-ACS.logd` | 调试日志上报 |
| `AndroidIDE-ACS.a3s19` | StrictMode reprieve（只 log 不崩） |
| `AndroidIDE-ACS.a2s2` | StrictMode pardon（完全不安装） |

## 新增实验

1. 建 GitHub issue（跟踪是否毕业/移除）。
2. 在 `core/common/src/main/java/com/tom/rv2ide/utils/Experiment.kt` 加一枚举条目：
   `MY_FEATURE("用户可见名称", "#<issue>")`（`tracking` 必须匹配 `^#[0-9]+$`，单测守卫）。
3. 用 `Experiments.isOn(Experiment.MY_FEATURE)` 门禁代码；**禁止直接读
   `FeatureFlags.isExperimentsEnabled`**（它是 `internal`，只对 `core/common` 可见）。
4. `Experiments.enabled` 只给总开关的永久消费者：标题点、插件 API（`IdeFeatureFlagService`）、
   `experimental` 模板。

## 毕业 / 移除

删除枚举条目——编译器会在每个 gate 报错：

- **毕业**：保留 on 分支、删除 off 分支；
- **移除**：连同 gate 删掉。

一个 PR 完成并关闭 issue。

## 清理 CI

`.github/workflows/stale-experiments.yml` 每晚（06:30 UTC）与手动触发：从 `Experiment.kt`
提取全部 `#<number>`，用 GitHub API 查 issue 状态；已关闭的条目输出 `::warning::` 并写入 job
summary。**只报告，不失败构建**。无凭据/查不到时跳过并警告。

## 注意

- 旗标文件每进程只读一次；测试/调试可调用 `FeatureFlags.refresh()` 重读。
- 文件前缀用 `AndroidIDE-ACS.`，避免与 CoGo（`CodeOnTheGo.exp`）或旧版共存时误触发。
- `targetSdk=28` 下读取公共 Download 需要存储权限；真机验证时确认权限已授予。
