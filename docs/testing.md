# 测试指南

> 07b 阶段 1（测试基座与 CI 检查闭环）。与根 `build.gradle.kts`、各模块
> `build.gradle.kts` 及 `.github/workflows/checks.yml` 保持一致；改配置时同步改本文。

## 分层

| 层 | 运行器 / 工具 | 测什么 |
|---|---|---|
| Unit（纯 JVM） | JUnit Jupiter (5)；存量 JUnit 4 由 `junit-vintage-engine` 兼容；断言用 Google Truth；Mock 用 MockK | ViewModel / 状态持有者、repository、parser、builder 等无 Android 依赖逻辑；不上设备 |
| JVM + Android 框架 | Robolectric | 需要 `Context` / 资源 / SQLite 的代码 |
| Instrumented / UI | 设备端（阶段 6 的 `testing/android`；当前用 `.claude/skills/android-ui-test`） | 端到端 IDE 流程（建/构/装、编辑器、终端） |

## 约定

- **不强制统一测试框架**：存量 JUnit 4 测试保持不动（`core/app`、`core/common` 等），由
  `junit-vintage-engine` 在 JUnit Platform 上运行；**新测试优先 JUnit 5（`org.junit.jupiter`）**。
- 断言优先 `assertThat(x).isEqualTo(...)`（Truth）；新代码 mock 用 MockK（`io.mockk`）。
- 状态持有者测试（UDF）：用 fake/mock repository 驱动事件或方法调用，收集 `StateFlow`
  断言 `UiState` 序列、收集 `SharedFlow` 断言副作用；不要只断言最终状态。
- 测试放 `src/test/java`（或 `src/test/kotlin`），命名 `*Test`。不要提交测试运行会改写的文件。

## 共享测试模块

- `testing/common`（纯 JVM）：`CIOnlyTestRule`（仅 `CI` 环境变量为真时执行）、`NoOpStatement`。
- `testing/unit`（Android library，namespace `com.tom.rv2ide.testing.unit`）：统一导出
  `androidx.test:core`、Robolectric、JUnit 4/5 + vintage、Truth、MockK、`core:common`、
  `testing:common`；新模块可 `testImplementation(projects.testing.unit)`。
- `testing/android`、`testing/tooling`、`testing/lsp`、`testing/resources` 留待阶段 6。

## 根构建统一测试配置

根 `build.gradle.kts` 对所有 `Test` 任务统一设置：

- `maxHeapSize = "1g"`、`timeout = 10 分钟`（防单个测试 JVM 挂起烧光 CI 预算）；
- `--add-opens` 六项（Robolectric / 反射测试在 JDK 17+ 必需）；
- `-XX:+ExitOnOutOfMemoryError`、`-XX:+HeapDumpOnOutOfMemoryError`，堆转储落到
  `build/test-heapdumps/<task>.hprof`（不污染源码树）。

`core:app` / `core:common` 已启用 `useJUnitPlatform()` 并补齐 jupiter + vintage +
Truth/MockK/Robolectric 依赖；`core:ai-*`、`assistant:engine`、`tooling:impl` 原本即为 JUnit 5。
`testOptions.unitTests.isIncludeAndroidResources = true` 由 `AndroidModuleConf` 统一设置。

`org.gradle.test-retry` 全局重试 ≤2 次仍保留：**重试通过不算真通过**，PR 中需说明 flake。

## 如何运行

本地（Windows 按 `CLAUDE.md` 设 `JAVA_HOME`；离线加 `--offline`；中文控制台过 `iconv -f GBK -t UTF-8 -c`）：

```bash
./gradlew \
  :core:ai-tool-api:test :core:ai-protocol:test :core:ai-tool:test :core:ai-agent:test \
  :assistant:engine:testDebugUnitTest :tooling:impl:test \
  :core:common:testDebugUnitTest :core:app:testDebugUnitTest \
  :plugin-api:testDebugUnitTest \
  :testing:common:test :build-logic:plugins:test
```

只跑单个测试类：`./gradlew :core:app:testDebugUnitTest --tests "com.tom.rv2ide.…"`。

### Python 工具自检（无 Gradle / Android SDK 依赖）

```bash
python -m unittest discover -s tools/cgt-export -p "test_*.py"          # 06 阶段 4 .cgt 导出
python -m unittest discover -s tools -p "test_plugin_sdk_package.py"    # 01 P4 离线 Maven 仓库
python tools/plugin-api-snapshot.py --check                             # plugin-api 源码级公共面
python tools/plugin-api-abi-dump.py --check --jar <classes.jar>         # plugin-api 二进制 ABI
```

`checks.yml` 在 CI 中运行上述 Python 自检与快照检查；`tools/twoyi/test_audit.py` 为独立
审计工具测试，不在 checks 范围内。

## CI 检查（`.github/workflows/checks.yml`）

- 触发：`push` / `pull_request` 到 `dev`，以及 `workflow_dispatch`；`ubuntu-latest` + JDK 21。
- 一次 Gradle 调用（`--continue --no-daemon --max-workers=2`）跑上述全部任务；
  失败时按任务名逐个输出 `::error::`，并点名依赖模块的编译/配置失败。
- **零测试守卫**：解析各模块 `build/test-results/**/TEST-*.xml` 统计 `tests - skipped`，
  任一模块为 0 直接失败（防「任务静默跑空」）。
- **Python 工具自检**：`tools/cgt-export` 与 `tools/test_plugin_sdk_package.py` 的 unittest；
  `plugin-api` 源码快照与二进制 ABI 快照分别用 `tools/plugin-api-snapshot.py` /
  `tools/plugin-api-abi-dump.py --check` 校验。
- 已知环境依赖：`core/ai-tool` 的 `RedteamSchemaTest` 需要本机路径
  `D:/android/libs/sqlite-jdbc-3.45.0.0.jar`（不入库）；CI 在运行前按相对路径下载到
  `core/ai-tool/D:/android/libs/`。
- `:core:app:testDebugUnitTest` **在 CI 中运行、不排除**；如出现既有失败，需在此处显式
  记录原因并修复，不得静默跳过。
- `asm_build.yml` 保持只负责构建/发布，不改动。

## 设备 / UI 测试

- UI 交互验证优先 `.claude/skills/android-ui-test`（uiautomator2，按文本定位，不猜坐标）；
  AI 工具链端到端用 `.claude/skills/local-mock-ai-test`。
- 功能验收以 `adb logcat` 触发证据为准；每次编译后 `./gradlew --stop` 释放 daemon。
- 夹具（`testing/resources`）与 `testing/android` 的 Espresso/UiAutomator harness 在阶段 6 引入。
