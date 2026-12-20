# 07b · CoGo 工程化实践 — 完整体系移植设计

> 专题：CoGo（`appdevforall/CodeOnTheGo`，branch `stage`，本地浅克隆 `d:\android\projecet_iade\CodeOnTheGo`）
> 目标仓库：ACS（`android-acs`，namespace `com.tom.rv2ide`，applicationId `dev.acs.ide`）
> 路径约定：未特别说明时，CoGo 路径相对 `CodeOnTheGo/`，ACS 路径相对 `android-acs/`。
> 许可证：两边均为 GPL-3.0，可复用代码并保留版权头与出处说明。
> 标注约定：**【事实】** = 直接读源码/配置得到；**【建议】** = 本设计提出的方案；**【未验证】** = 需要实机/构建确认。

---

## 0. 摘要

CoGo 的「工程化实践」不是单一功能，而是 6 组互相咬合的开发基础设施。本专题只做**设计**（不改源码），目标是把这套体系以「闭环」方式落到 ACS，而不是零散抄几个文件。

| # | 子系统 | CoGo 机制（源码事实） | ACS 现状 | 结论 |
|---|---|---|---|---|
| 1 | StrictMode 白名单引擎 | 9 个主源文件 + 5 个测试；`StrictModeManager` 一次性安装 `detectAll()` + `penaltyListener`；`WhitelistEngine` 用 `FrameMatcher`/`StackMatcher` 规则匹配，命中 `Allow(reason)`、未命中有 reprieve 则 `Log`、否则 `Crash`；政策「只豁免第三方/框架」（ADR 0007） | `IDEApplication.kt:243-248` 仅 debug 下 `VmPolicy.penaltyLog().detectAll()`；无 ThreadPolicy、无白名单、无 crash 策略 | **直接移植**（改包名/规则集） |
| 2 | Experiment 开关体系 | 单个 `Experiment` 枚举（`label`+`jiraKey`）+ 单个哨兵文件 `Download/CodeOnTheGo.exp`；`FeatureFlags` 每进程读一次（`loaded` 闩锁 + `refresh()` 处理 direct-boot + `flagFileResolver` 测试缝）；标题点提示 + 实验列表；`stale-experiments.yml` 夜间报告 Jira 已 Done 的条目；插件只暴露总开关 | `com.tom.rv2ide.experimental` 只是一个无门禁的包；无 `FeatureFlags`；无标题点/列表；无 CI 清理 | **移植并适配**（哨兵改名、Jira 换 GitHub Issue） |
| 3 | 测试体系 | `testing:{unit,android,lsp,tooling,common}` 5 个共享模块 + `testing/resources` 夹具；JUnit Jupiter(5) + vintage 引擎、Truth、MockK、Robolectric、Espresso、UiAutomator、Test Orchestrator（**当前被注释**）；UDF ViewModel 状态序列断言约定；CI 只跑指定单测任务（非全量） | 352 个单测文件（`core/app` 120 个 JUnit4、`ai-*` 194 个 JUnit5、其余分散）；无 `testing/*` 模块、无 androidTest 源码；`test-retry` 全局重试 ≤2；有 kover；**无 CI 测试任务** | **建共享 harness + 补 CI 检查**（不整体改测试框架） |
| 4 | 开发环境（flox） | `flox/base`（jdk21、android-studio-tools、gh、awscli2；激活钩子设 `ANDROID_HOME`/`GRADLE_USER_HOME`、自动装 SDK 包）+ `flox/local`（include base；写 `local.properties`、装 git hook 垫片）；`CLAUDE.md` 统一 `flox activate -d flox/local -- ./gradlew …` | Windows 宿主；`CLAUDE.md` 约定 `JAVA_HOME=…` + `--offline` + 编译后 `./gradlew --stop`；无 flox；**flox 的 manifest 系统列表不含 Windows** | **不引入 flox**；只吸收其“环境即代码/命令单一来源”的做法写进文档 |
| 5 | 文档与决策体系 | `ARCHITECTURE.md`（258 行，单一事实源）+ `docs/adr/` 19 篇（MADR/Nygard：Status/Date/Deciders + Context/Decision/Consequences/Alternatives + 索引表）+ `docs/features/` + `docs/process/{learnings,retrospective,build-ci-glossary}.md` + `REVIEW.md`（证据台账）+ `SECURITY.md` + `CLAUDE.md`/`AGENTS.md` | 有丰富的 `CLAUDE.md` 与按专题的 `docs/<topic>/{PLAN,PROGRESS,…}.md` 先例；**无** `ARCHITECTURE.md`、无 ADR、无 REVIEW/SECURITY；`docs/en|zh-cn/{README,BUILD,CONTRIBUTING}.md` 是 0 字节占位 | **建立模板 + 流程**（先补 ARCHITECTURE + ADR 骨架 + 种子 ADR） |
| 6 | 其他工程化 | Spotless（`ratchetFrom=origin/stage`；Java=Eclipse formatter、Kotlin/Gradle=ktlint、XML=Eclipse WTP、tabs + LF）+ `.githooks`（分支名校验、pre-push spotless、架构提醒）+ build-logic 插件与测试 + 21 个 CI workflow + CODEOWNERS/SECURITY/REVIEW | 无 spotless、无 `.githooks`、无 build-logic 测试；仅 1 个 `asm_build.yml`（构建/发布）；有 `.commitlintrc.js`、`.claude/skills`、kover、test-retry、dependency-analysis、doctor | **选择性引入**：ktlint（2 空格，不强制 tabs）+ 钩子 + checks workflow；不抄 Jira/Sonar/Firebase/CODEOWNERS 等外部服务耦合 |

**核心结论**：这 6 组里真正需要写代码的是 1、2、3 与 6 的 CI/格式部分；4 与 5 是文档/流程。建议按「**测试基座 → 实验开关 → StrictMode → 文档/ADR → 格式与钩子 → 扩展测试设施**」6 个阶段推进，每阶段都是可独立验收的闭环（见 §5）。**最大风险**：ACS 无 CI 测试兜底（先补）、StrictMode 在真机 ROM 上可能产生大量非白名单违规（先 log 后 crash）、Spotless 若照搬 tabs 会把 ACS 的 2 空格 Kotlin 与 CRLF Java 全量重排（必须适配）。

---

## 1. 系统边界与目标

### 1.1 完整体系包含（本专题范围）

1. **StrictMode 白名单引擎**（`app/.../app/strictmode/` 整包 + 政策 + ADR 0007）
   - `StrictModeManager` / `StrictModeConfig` / `WhitelistBuilder`（DSL）/ `WhitelistEngine`（规则集与决策）/ `FrameMatcher` / `StackMatcher` / `ViolationDispatcher` / `ViolationHandler`
   - 5 个测试类（`WhitelistEngineTest`、`WhitelistRulesTest`、`FrameMatcherTest`、`StackMatcherTest`、`Utils`）
   - 政策文档：`docs/adr/0007-strictmode-whitelist-engine.md`、`REVIEW.md` §3、`SECURITY.md` 的「只豁免第三方」原则
2. **Experiment 开关体系**
   - `common/.../utils/Experiment.kt`（枚举 + `Experiments` 门面）
   - `common/.../utils/FeatureFlags.kt`（哨兵文件旗标，每进程读一次）
   - 用户可见性：标题后缀点 + 实验列表弹窗（`MainActivity.kt`）
   - `EXPERIMENTS.md`（操作手册）
   - `.github/workflows/stale-experiments.yml`（夜间清理报告）
   - 插件 API 暴露：`IdeFeatureFlagService`（只暴露总开关，不暴露单个实验）
3. **测试体系**
   - 5 个共享模块：`testing/unit`、`testing/android`、`testing/lsp`、`testing/tooling`、`testing/common` + `testing/resources` 夹具
   - 测试约定：JUnit5/JUnit4-vintage、Truth、MockK、Robolectric、Espresso、UiAutomator、Test Orchestrator（配置注释态）、UDF ViewModel 状态序列断言
   - 根构建测试配置（堆/超时/`--add-opens`/OOM 退出/堆转储路径）
   - CI：`debug.yml` checks job（build-logic 测试 + 指定单测 + spotlessCheck）、`analyze.yml`（JaCoCo + Sonar）、`instrumentation-test.yml`（Firebase Test Lab，夜间）
4. **开发环境（flox 及评估）**
   - `flox/base` 与 `flox/local` 的 manifest 内容与钩子
   - `CLAUDE.md` 的构建/测试/设备/长命令叙述规则
   - 是否引入的结论（不引入，理由见 §4.4）
5. **文档与决策体系**
   - `ARCHITECTURE.md` 结构
   - `docs/adr/`（README 约定 + 19 篇 ADR 的格式与状态字段）
   - `docs/features/`（特性规格模板）
   - `docs/process/{learnings,retrospective,build-ci-glossary}.md`
   - `CLAUDE.md` / `AGENTS.md` 分工
   - `REVIEW.md`（评审证据台账）、`SECURITY.md`（扫描器基线政策）
6. **其他工程化**
   - Spotless 配置（目标/排除/格式化器）
   - `.githooks`（调度器 + pre-commit 分支名 + pre-push spotless + 架构提醒）
   - build-logic 约定与自测
   - CI workflows 全景与 `debug.yml` checks job 设计
   - `CONTRIBUTING.md`、`CODEOWNERS`、`renovate.json`、`crowdin.yml` 等（按源码核实后只有选择地采纳）

### 1.2 非目标

- **不移植外部 SaaS 账号体系**：Jira（`ADFA-####` 分支名/工单流转/`gh2jira`/`jira-advance-to-qa`）、SonarCloud/Snyk/Semgrep 账户、Firebase Test Lab、GlitchTip、Crowdin、Cloudflare R2、Slack 通知——ACS 保持自己的 GitHub + Gitee 双渠道与本地实机验收。
- **不改变 ACS 现有产品功能**：不引入 Quick Build、插件体系、模板体系（那些是 01/02/06 等专题）；本专题只提供它们要复用的开关/测试/文档基础设施。
- **不强制统一测试框架**：不把 ACS 现有 352 个测试文件从 JUnit4 一次性迁到 JUnit5；只补共享 harness 与新写代码的约定。
- **不引入 flox / Nix**：manifest 的 `systems` 只支持 Linux/macOS，ACS 开发机是 Windows 11（见 §4.4）。
- **不引入 Koin / Compose / ABI flavors**：CoGo 的 v7/v8 flavors、Koin DI 是 CoGo 自身架构（见 00-overview 说明），与工程化实践解耦。
- **不把 `docs/superpowers/`（AI 会话计划/规格草稿）作为正式文档体系**：仅作为可选参考，不纳入 ACS。
- **不做 `CODEOWNERS` 的多人权限治理**：ACS 是单人维护，CODEOWNERS 只在需要保护生成/第三方目录时可选（见 §4.6）。

---

## 2. CoGo 现状架构（源码事实）

### 2.1 StrictMode 白名单引擎

#### 2.1.1 组成与职责

| 文件（`app/src/main/java/org/appdevforall/codeonthego/app/strictmode/`） | 职责 | 关键行 |
|---|---|---|
| `StrictModeManager.kt` | 单例；`install(config)` 一次性安装 ThreadPolicy + VmPolicy（`detectAll()` + `penaltyListener(config.executorService, …)`）；用 `Mutex` 防重入，主线程 `Dispatchers.Main.immediate` 安装 | `:13-65`（重入保护 `:33-36`，安装 `:45-64`） |
| `StrictModeConfig.kt` | `data class StrictModeConfig(enabled, isReprieveEnabled = FeatureFlags.isReprieveEnabled, executorService = Executors.newSingleThreadExecutor())`；`DEFAULT = StrictModeConfig(enabled = true)` | `:15-25` |
| `ViolationDispatcher.kt` | `@Keep enum ViolationType { THREAD, VM }`；`data class Violation(violation, type)` 带 `frames = violation.stackTrace.toList()`；`onThreadViolation`/`onVmViolation` → `dispatch` → `WhitelistEngine.evaluate` → `ViolationHandler.{allow,log,crash}` | `:13-69`（dispatch `:58-68`） |
| `WhitelistEngine.kt` | `object`；`Rule(type, matcher, decision)`；`sealed interface Decision { Allow(reason), Log, Crash }`；`rules`（`@VisibleForTesting internal`，12 条规则）；`evaluate(violation)` 先按规则顺序匹配，未命中且 `config.isReprieveEnabled` 则 `Log`，否则 `Crash` | `:13-356`（Rule `:21-25`，Decision `:30-49`，rules `:51-335`，evaluate `:340-355`） |
| `WhitelistBuilder.kt` | DSL：`buildStrictModeWhitelist { rule { ofType<…>(); allow(reason); matchAdjacentFrames(…)/matchFramesInOrder(…)/matchAdjacentFramesInOrder(…) } }`；`build()` 做前置校验（必须指定 type/matcher，`matcher.checkPreconditions()`）；返回 `ImmutableList` | `:13-124` |
| `FrameMatcher.kt` | `fun interface FrameMatcher` + 组合子：`classEquals/classStartsWith/classContains/methodEquals/methodStartsWith/methodContains/classAndMethod/classStartsWithAndMethod/anyOf/allOf` | `:6-64` |
| `StackMatcher.kt` | `sealed interface StackMatcher`：`Adjacent`（N 帧相邻、任意位置）、`InOrder`（N 帧按序不必相邻）、`AdjacentInOrder`（多组相邻组，组内相邻、组间按序）；`checkPreconditions()` 强制至少 2 个 matcher、去重、组非空等 | `:8-140` |
| `ViolationHandler.kt` | `allow` → `logger.info("StrictMode violation '{}' allowed because: {}", …)`；`log` → `logger.warn(WARN_VIOLATION_MESSAGE, violation.violation)`；`crash` → `runOnUiThread { throw RuntimeException(WARN_VIOLATION_MESSAGE, violation.violation) }` | `:11-48` |
| `ViolationListener.kt` | 仅 `TODO("Not yet implemented")` 的空实现，**未被使用**（死代码） | `:9-19` |

#### 2.1.2 数据流

```
StrictMode violation (main thread / VM)
  → penaltyListener → ViolationDispatcher.onThreadViolation/onVmViolation
  → ViolationDispatcher.Violation(violation, type).frames (StackTraceElement list)
  → WhitelistEngine.evaluate(violation):
        rules.firstOrNull { rule.type.isInstance(violation.violation) && rule.matcher.matches(frames) }
          → Allow(reason) | Log | Crash
        (no match) → if (StrictModeManager.config.isReprieveEnabled) Log else Crash
  → ViolationHandler.allow(reason) | log() | crash()
```

#### 2.1.3 安装点与默认行为（源码事实）

- `app/src/main/java/org/appdevforall/codeonthego/app/DeviceProtectedApplicationLoader.kt:76` 先 `FeatureFlags.initialize()`（`runCatching` 包裹，direct-boot 下可失败），随后 `:80-85`：

```kotlin
StrictModeManager.install(
    StrictModeConfig(
        enabled = BuildConfig.DEBUG && !FeatureFlags.isPardonEnabled,
        isReprieveEnabled = true,
    ),
)
```

【事实】**debug 构建默认 `isReprieveEnabled = true`**——即非白名单违规只 `log` 不 crash（`CodeOnTheGo.a3s19` 这个 reprieve 文件旗标只在 `StrictModeConfig` 默认值处被读取，安装处显式传了 `true` 覆盖它；`CodeOnTheGo.a2s2` 是 pardon 开关，可整体关闭 StrictMode）。crash 只在测试里新建 `StrictModeConfig(enabled=true, isReprieveEnabled=false)` 时触发（见 `WhitelistEngineTest.kt:17-24`）。

#### 2.1.4 规则集（12 条，`WhitelistEngine.kt:51-335`）

| 违规类型 | 来源 | 说明 |
|---|---|---|
| `DiskReadViolation` | Firebase `UserUnlockReceiver` → `DataCollectionConfigStorage.<init>`（`AdjacentInOrder` 2 组） | `:58-85` |
| `DiskReadViolation` | Firebase `readAutoDataCollectionEnabled`（`AdjacentInOrder`） | `:87-118` |
| `DiskReadViolation` | MIUI `MultiLangHelper.initMultiLangInfo`（`Adjacent` 4 帧） | `:120-137` |
| `DiskReadViolation` | MIUI `AccessController.haveAccessControlPassword`（`Adjacent`） | `:139-155` |
| `DiskReadViolation` | MediaTek `ScnModule.isGameAppFileSize`（`Adjacent`） | `:157-173` |
| `DiskReadViolation` | Oplus/ColorOS `UIFirst.writeProcNode`（`Adjacent` 5 帧） | `:175-191` |
| `DiskReadViolation` | **自家** `IJdkDistributionProvider` 懒初始化（`InOrder` 2 帧） | `:193-211` ← 与 ADR 0007 政策冲突（见下） |
| `DiskReadViolation` | **自家** `OnboardingActivity.checkToolsIsInstalled`（`InOrder`） | `:213-227` ← 同上 |
| `DiskReadViolation` | MediaTek `BoostFwk` `Util.isGameApp`（`Adjacent`） | `:229-247` |
| `DiskReadViolation` | MIUI `EpFrameworkFactory.isEnterpriseJarExists`（`Adjacent` 6 帧） | `:249-267` |
| `DiskReadViolation` | MediaTek `AsyncDrawableCache` 读路径（`AdjacentInOrder`，`anyOf` 锚定 java.io 帧） | `:269-301` |
| `DiskWriteViolation` | MediaTek `AsyncDrawableCache` 写路径（`AdjacentInOrder`，`anyOf` 锚定写帧） | `:303-334` |

> 【事实】规则注释里明确要求「新增规则加在末尾，并在 `WhitelistRulesTest.kt` 覆盖」；但其中 2 条（`IJdkDistributionProvider`、`OnboardingActivity`）是 **app-owned 代码**，与 ADR 0007 的「只豁免第三方/框架、自家必须修」政策矛盾——属于既有债务，ACS 移植时**不要照抄这两条**。

#### 2.1.5 政策与测试

- `docs/adr/0007-strictmode-whitelist-engine.md:1-40`：Status `Proposed`、Date `2026-06-18`、Deciders `Code On The Go team`；`Context → Decision → Consequences → Alternatives considered → Related`；政策句在 `:19`（「the whitelist is **only** for vendor/framework violations we can't change. App-owned violations must be **fixed**, not whitelisted.」）；被拒方案：关掉 StrictMode、全局 `penaltyDeath`/`penaltyLog`、散落 `allowThreadDiskReads()`。
- 测试（`app/src/androidTest/kotlin/org/appdevforall/codeonthego/app/strictmode/`）：
  - `WhitelistEngineTest.kt`（109 行）：`@RunWith(AndroidJUnit4::class)`；`mockkObject(WhitelistEngine)` 替换规则集，验证 `Allow`/`Crash` 决策与 `Allow.reason`；含一条 Oplus 真实栈形态。
  - `WhitelistRulesTest.kt`（225 行）：为每条规则构造真实栈，`assertAllowed<…>(…)` 断言。
  - `FrameMatcherTest.kt`（183 行）、`StackMatcherTest.kt`（169 行）：组合子与三种 matcher 的边界。
  - `Utils.kt`（35 行）：`createViolation<T>` 用无参构造 + 反射设 `stackTrace`；`stackTraceElement(className, methodName, fileName, lineNumber)`；`assertAllowed`。
- 关联：`REVIEW.md:78`（§3 Threading & StrictMode）、`SECURITY.md:5-11`（同哲学：suppression 仅限 vendored/third-party）。
- 进 CI 的方式：这些测试在 `app/src/androidTest`，由 `instrumentation-test.yml` 夜间的 Firebase Test Lab 跑（不是 PR 门禁）。

### 2.2 Experiment 开关体系

#### 2.2.1 枚举与门面（`common/src/main/java/org/appdevforall/codeonthego/utils/Experiment.kt:1-36`）

```kotlin
enum class Experiment(
    val label: String,
    val jiraKey: String,
) {
    CRASH_ON_ICON_LONG_PRESS("Long-press onboarding icon crashes the app", "ADFA-6513"),
    RAISED_STORAGE_MINIMUM("6 GB minimum free storage", "ADFA-6514"),
    QUICK_BUILD("Quick Build", "ADFA-6515"),
    ERROR_BAR_TOUCH_DISMISS("Error bars close on tap or swipe", "ADFA-6516"),
    PROFILER("CPU and RAM profiler", "ADFA-6517"),
    GRADLE_AUTO_TUNE("Gradle build auto-tune", "ADFA-6518"),
}

object Experiments {
    val enabled: Boolean get() = FeatureFlags.isExperimentsEnabled
    @Suppress("UNUSED_PARAMETER")
    fun isOn(experiment: Experiment): Boolean = enabled
}
```

- 设计要点（`EXPERIMENTS.md:29-37`）：**新增实验 = 建工单 + 加一枚举 + 用 `Experiments.isOn(Experiment.X)` 门禁**；**禁止直接读旗标**（`FeatureFlags.isExperimentsEnabled` 是 `internal`，只对 `:common` 可见）；`Experiments.enabled` 只给「总开关的永久消费者」：标题点、`IdeFeatureFlagService`、把自身标成 `experimental` 的 zip 模板（`templates-impl/.../zip/ZipTemplateReader.kt:66`）。
- 毕业/移除（`EXPERIMENTS.md:41-46`）：**删枚举条目，编译器在每一处 gate 报错**；毕业=保留 on 分支删 off 分支，移除=连同 gate 删掉；一个 PR 完成并关工单。
- 单测 `common/src/test/java/org/appdevforall/codeonthego/utils/ExperimentsTest.kt:13-56`：有/无旗标时 `Experiments.enabled` 与每个 `isOn` 为真/假；`jiraKey` 必须匹配 `ADFA-[0-9]+`（注释说明夜间任务 grep 这个模式）。

#### 2.2.2 文件旗标 `FeatureFlags.kt:1-186`

- 8 个旗标文件（`FeatureFlags.kt:31-38`），全部位于公共 `Download/` 目录（`Environment.getExternalStoragePublicDirectory(DIRECTORY_DOWNLOADS)`，`:59-61`）：
  - `CodeOnTheGo.exp`（实验总开关）
  - `CodeOnTheGo.logd`（debug 日志上报）
  - `S153.txt`（模拟器使用）
  - `CodeOnTheGo.a3s19`（reprieve）
  - `CodeOnTheGo.a2s2`（pardon）
  - `CodeOnTheGo.lc`（LeakCanary 堆转储抑制）
  - `CodeOnTheGo.qbbench` / `CodeOnTheGo.qbnoseed`（Quick Build 基准/暖编译 A/B）
- 缓存模型：`private data class FlagsCache(...)` 不可变快照（`:12-28`）；`@Volatile private var flags`（`:47-48`）；`private var loaded = false` 独立闩锁（`:56`，注释解释 direct-boot 下外部存储不可见会得到「全 false」快照，不能用引用身份判断）；`Mutex` 串行化（`:42`）。
- 读取：`suspend fun initialize()`（`:139-145`）只在未加载时 `load()`；`suspend fun refresh()`（`:155`）强制重读；`load()`（`:158-185`）在 `Dispatchers.IO` 上 `runCatching` 读全部文件，失败保持旧快照且不置 `loaded`（下次重试）。
- 测试缝：`internal var flagFileResolver: (String) -> File`（`:68-69`，默认指向 Downloads，JVM 单测可改临时目录或抛异常）；`internal fun resetForTest()`（`:73-76`）。
- 生命周期：`DeviceProtectedApplicationLoader.kt:76` 调 `initialize()`（direct boot 可能失败）；`CredentialProtectedApplicationLoader.kt:125` 调 `refresh()`（凭证存储可用后重读，覆盖 direct-boot 的全 false 快照）。
- 文档（`EXPERIMENTS.md:3-12`）：开启 = `adb shell touch /storage/emulated/0/Download/CodeOnTheGo.exp`，关闭 = `rm`；**旗标每进程读一次，改完要 force-stop**（从最近任务重开不算）。

#### 2.2.3 用户可见性（`app/src/main/java/org/appdevforall/codeonthego/activities/MainActivity.kt`）

- `:239-242`：`if (Experiments.enabled) { binding.codeOnTheGoLabel.title = getString(R.string.app_name) + "." ; binding.codeOnTheGoLabel.setOnClickListener { showExperiments() } }`——标题加尾点，点标题弹出实验列表。
- `:311-315`：`showExperiments()` 用 `AlertDialog.Builder(...).setItems(Experiment.entries.map { "${it.label} (${it.jiraKey.removePrefix("ADFA-")})" }…)` 列出全部实验与工单号。
- `:509-521`：标题点击区域区分（`TitleRegion.APP_NAME` / `DOT` / `ELSEWHERE`），点名称仍走原「Get Started」提示，点尾点才弹实验列表。

#### 2.2.4 清理 CI（`.github/workflows/stale-experiments.yml:1-43`）

- 触发：`schedule: cron '30 6 * * *'` + `workflow_dispatch`；`permissions: contents: read`；`timeout-minutes: 10`。
- 逻辑：`grep -oE '"ADFA-[0-9]+"' Experiment.kt` 提取全部工单号 → 用 `JIRA_EMAIL`/`JIRA_API_TOKEN` 调 Jira REST `/rest/api/3/issue/$key?fields=status` → `status == Done` 时输出 `::warning::` 并写 `$GITHUB_STEP_SUMMARY` 列表；**永不失败构建**（`:27` 缺凭据直接退出 0）。
- 单测关联：`ExperimentsTest` 用正则 `ADFA-[0-9]+` 守住格式（`:51-54` 注释说明该 job 就是 grep 这个模式）。

#### 2.2.5 插件 API 暴露

- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/services/IdeFeatureFlagService.kt:3-5`：`interface IdeFeatureFlagService { fun isExperimentsEnabled(): Boolean }`。
- `plugin-manager/src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/services/IdeFeatureFlagServiceImpl.kt:6-8`：`override fun isExperimentsEnabled() = Experiments.enabled`。
- `EXPERIMENTS.md:52-54`：插件**只看到总开关**，看不到单个实验条目（否则删条目会让插件崩溃）。

#### 2.2.6 测试辅助

- `app/src/androidTest/kotlin/org/appdevforall/codeonthego/helper/ExperimentsFlagHelper.kt:15-45`：`isExperimentsFlagSet()` 快照原状态；`setExperimentForTest(experiment, enabled)` 用 `uiAutomation.executeShellCommand("touch|rm -f /sdcard/Download/CodeOnTheGo.exp")` 改文件，再 `runBlocking { FeatureFlags.refresh() }`，最后断言 `Experiments.isOn(experiment) == enabled`（失败提示「is all-files access granted?」）。
- `app/src/test/java/org/appdevforall/codeonthego/utils/FeatureFlagsTest.kt` 与 `common/src/test/.../FeatureFlagsTest.kt`：覆盖「initialize 只读一次」「失败不闩锁」「refresh 替换已闩锁快照」。

### 2.3 测试体系

#### 2.3.1 共享模块（`settings.gradle.kts:186-190` 注册 `:testing:{android,common,lsp,tooling,unit}`）

| 模块 | 类型 | 内容（源码事实） |
|---|---|---|
| `testing/common` | `java-library` + kotlin-jvm + kapt（`:20-33`） | `CIOnlyTestRule`（仅 `CI` 环境变量为真时执行测试）、`NoOpStatement`；api 暴露 `tests.junit`、`projects.logger` |
| `testing/unit` | Android library（`namespace = "${BuildConfig.PACKAGE_NAME}.testing.unit"`，`build.gradle.kts:25`） | api 依赖：`androidx.test.core`、`robolectric`、`junit`、`google.truth`、`mockk`；`projects.buildInfo/common/shared`、`testing.common` |
| `testing/android` | Android library（`namespace = …testing.android`，`:25`） | api 依赖：AndroidX Test（core/runner/rules）、`androidx.junit`、Espresso core/contrib（排除 protobuf-lite）、`uiautomator`、`junit`、`mockk-android`、`truth`、`barista`（排除 kotlin 标准库）、`google.protobuf.java`，以及 `testing.common/buildInfo/common/resources/shared`；源码：`Activities.kt`（`TestActivity`/`TestAppCompatActivity`/`TestMaterialActivity`）、`TestInstrumentationRunner.kt`（`AndroidJUnitRunner` 子类）、`contextUtils.kt`（`getApplicationContext`/`stringRes`）、`uiAutomatorUtils.kt`（`launchAndroidIDE`、`getActivityInStage`、`UiDevice.uiAutomation`）、`uiDeviceUtils.kt`（按文本查对象、`sendKeyEvents` 用 `KeyCharacterMap` + `uiAutomation.injectInputEvent`）、`uiObjectUtils.kt`（`clickAndWaitForWindowUpdate` 等）、`androidx/test/uiautomator/UiDeviceAccessor.java`（反射拿 `UiAutomation`） |
| `testing/lsp` | Android library（`namespace = …lsp.testing`，`:25`） | `LSPTest` 抽象基类（`@RunWith(RobolectricTestRunner::class)`，`:50-…`）：`mockkStatic(::prefManager)`、`ToolingApiTestLauncher.launchServer { … }` 起 tooling server、设 `Environment.ANDROID_JAR`/`JAVA_HOME`、注册 server、`ProjectManagerImpl.setup(build)`；`@@cursor@@` 光标辅助；`ReflectiveLogListener` |
| `testing/tooling` | `java-library` + kotlin-jvm（`:20-39`） | `ToolingApiTestLauncher`（启动独立 JVM 跑 `tooling-api-all.jar`：`ProcessBuilder` + `--add-opens`/`--add-exports` + `ToolingProps.TESTING_IS_TEST_ENV`；`MultiVersionTestClient` 可配 AGP/Gradle 版本；带 30s 关闭超时与 `destroyForcibly` 兜底）、`ToolingApiTestScope`、`ToolingApiTestLauncherParams` |
| `testing/resources` | 夹具 | `sample-project/`（模板工程）、`test-project/`（tooling 测试工程，含 `build.gradle.in`、`android.jar`、大量 `*_template.xml`）、`kotlin-debug-fixture/` |

#### 2.3.2 约定（`ARCHITECTURE.md:242-257`）

| 层 | 运行器/工具 | 测什么 |
|---|---|---|
| Unit（纯 JVM） | **JUnit Jupiter (5)**，部分旧 **JUnit 4**；断言 **Google Truth**；Mock **MockK**（主）与 **Mockito-Kotlin**（遗留） | ViewModel（对 fake repository 的状态转移）、repository、parser、builder/tooling 逻辑；**不上设备** |
| JVM + Android 框架 | **Robolectric** | 需要 `Context`/资源/`SQLiteOpenHelper` 的代码 |
| Instrumented / UI | **Espresso** + AndroidX Test + **UiAutomator**，**Test Orchestrator** 下运行；`mockk-android` | 端到端 IDE 流程（建/构/装、编辑器、终端） |

- 偏好（`ARCHITECTURE.md:254-257`）：Truth `assertThat(x).isEqualTo(...)` 优先于裸 JUnit 断言；MockK 用于新代码；**UDF ViewModel 用 `onEvent(...)`/方法调用驱动 fake/mock repository，收集 `StateFlow` 断言 `UiState` 序列，收集 effect `SharedFlow` 断言副作用**；M2 模拟器上用短 `flakySafely` 超时（2–3s）和 `AccessibilityNodeInfo.ACTION_CLICK`，不要原始坐标点击。
- 实际配置：
  - `app/build.gradle.kts:123-136`：`testOptions.unitTests { isIncludeAndroidResources = true; all { systemProperty("java.library.path", …); systemProperty("androidide.test.mode", "true"); useJUnitPlatform() } }`。
  - `app/build.gradle.kts:478-493`：`testImplementation(projects.testing.unit)`、`tests.junit.jupiter`、`testRuntimeOnly(junit.platformLauncher)`、`testRuntimeOnly(junit.vintageEngine)`（让 JUnit4/Robolectric 旧测试跑在 JUnit Platform 上）、`androidTestImplementation(projects.testing.android)`、`kaspresso`、`junit.kts`、`androidx.test.runner`；**`// androidTestUtil(libs.tests.orchestrator)` 被注释**（`:492`，即 Orchestrator 当前未启用）；`testImplementation(kotlinx.coroutines)`。
  - 根 `build.gradle.kts:86-150`：所有 `Test` 任务 `ignoreFailures = analysisRun`（仅 sonar/jacoco 任务）、`maxHeapSize = "1g"`、`timeout = 10min`、`--add-opens` 6 项（`java.lang`/`java.lang.reflect`/`java.io`/`java.util`/`java.util.concurrent`/`jdk.unsupported/sun.misc`）、`-XX:+ExitOnOutOfMemoryError`、`-XX:+HeapDumpOnOutOfMemoryError` + 堆转储到 `build/test-heapdumps/<task>.hprof`（避免污染源码树）。
  - 测试定位：`app/src/test` 的 ViewModel 测试用 Robolectric（如 `ApkInstallationViewModelReloadStatusTest.kt`，6 个用例，`@RunWith(RobolectricTestRunner::class)`，`assertThat(viewModel.sessionState.value).isEqualTo(...)` + `verify(exactly = 0)`——**状态序列 + 交互验证**的样例）；`app/src/androidTest/kotlin/.../OrderedTestSuite.kt`（有序套件，`testInstrumentationRunnerArguments["class"] = "...OrderedTestSuite"` 见 `app/build.gradle.kts:89`）；`QuickBuild*Test` 用 `setExperimentForTest` 做灰度开/关双路径验证（`QuickBuildFlagOffTest.kt:26,52,63,69`）。
  - 规模：`src/test/**/*.kt` 约 808 个文件、`src/androidTest/**/*.kt` 约 46 个（`find` 统计，含非测试辅助类，量级参考）。

#### 2.3.3 CI 如何跑测试

- **PR 检查**（`.github/workflows/debug.yml:144-297` 的 `checks` job，`runs-on: self-hosted`）：
  - 一条 Gradle 调用：`flox activate -d flox/base -- ./gradlew :plugin-api:apiCheck :plugin-api:testDebugUnitTest :subprojects:sqlite-debugger:testDebugUnitTest :common:compileV8DebugKotlin spotlessCheck --continue --no-daemon --max-workers=2 "-Dorg.gradle.jvmargs=$CHECKS_JVMARGS"`（`:228-234`）。
  - 单独一步 `:build-logic:plugins:test`（`:189-197`）：从 `TEST-*.xml` 统计 `tests - skipped`，**为 0 直接失败**（防「任务静默跑空」）。
  - 失败任务逐个 `::error::` 诊断（`:240-290`）：`apiCheck`/`testDebugUnitTest`/`spotlessCheck`/其它任务分别给提示；`--continue` 保证一次跑完所有检查。
  - 内存：`CHECKS_JVMARGS` 显式 `-Xmx3g -Dkotlin.daemon.jvm.options=-Xmx2g`（`:212-227` 注释：三台 runner 共享机器，曾 OOM 杀进程）。
  - 注意【事实】：**PR 门禁只跑上述几个任务**，不是全模块单测全量；`app` 的单测和 `androidTest` 不在 PR 路径上。
- **覆盖率/Sonar**（`.github/workflows/analyze.yml`）：`flox activate -d flox/base -- ./gradlew :testing:tooling:assemble :testing:common:assemble sonarqube --info --no-build-cache -x lint --continue`（`:112`），上传 `jacoco-report` artifact；根 `build.gradle.kts:362-…` 配置 sonar `java.binaries`/`jacocoAggregateReport`。
- **Instrumented**（`.github/workflows/instrumentation-test.yml`）：`schedule: cron '0 12 * * *'` + `workflow_dispatch`，`runs-on: self-hosted`；`./gradlew :app:assembleV8DebugAndroidTest :app:assembleV8Debug :editor:assembleV8DebugAndroidTest` 后 `gcloud firebase test android run --type instrumentation …` 跑 3 个套件（Kotlin DSL / Groovy DSL / editor 自测试 APK），`--num-flaky-test-attempts=2`，解析结果发 Slack。
- `E2E_TESTING_REPORT.md`（285 行，2026-06-30）是历史 E2E 记录，非现行门禁。

### 2.4 开发环境（flox）

- `flox/base/.flox/env/manifest.toml`：
  - `[install]`：`android-studio-tools`、`gh`、`awscli2`、`jdk21`（`:9-16`）。
  - `[hook].on-activate`（`:31-…`）：要求仓库根有 `.androidide_root` 哨兵文件，否则 `exit 1`；设默认 `ANDROID_HOME=$HOME/Android/Sdk`、`GRADLE_USER_HOME=$HOME/.gradle`；`sdkmanager --licenses`；按需安装 `build-tools;36.0.0`、`cmake;3.31.6`、`platforms;android-36`、`platform-tools`、`ndk;29.0.14206865`。
  - `[profile].common`：给 `sdkmanager` 加 `--sdk_root=$ANDROID_HOME` 别名。
  - `[options].systems`（`:120-…`）：仅 `aarch64-darwin`、`aarch64-linux`、`x86_64-darwin`、`x86_64-linux`——**不含 Windows**。
- `flox/local/.flox/env/manifest.toml`：
  - `[install]`：`gnused`、`findutils`、`gnugrep`（`:17-…`）。
  - `[hook].on-activate`（`:40-…`）：写/更新 `local.properties` 的 `sdk.dir=$ANDROID_HOME`；在 git common dir 的 `hooks/` 写 `pre-commit`/`pre-push` 垫片（`# -- COGO_GIT_HOOK` 标记，`exec .githooks/hook <name>`，`chmod +x`）。
  - `[include].environments = [{ dir = "../base" }]`（`:105-…`）；`systems` 同样不含 Windows。
- `CLAUDE.md:9-26` 命令约定：一律 `flox activate -d flox/local -- ./gradlew …`；debug 构建用 `:app:assembleV8Debug --parallel --max-workers=6`；单测按 flavor（`:editor:testV7DebugUnitTest`；无 flavor 模块用 `:plugin-api:testDebugUnitTest`）；快速迭代用 `:module:compileV8DebugKotlin`/`compileV8DebugJavaWithJavac`；**长命令要叙述 + 只后台只读命令**。
- 结论性事实：flox 是给 macOS/Linux 开发者与 self-hosted Linux CI 用的；ACS 本机是 Windows 11（见项目规则），`flox` 清单**不能**在 Windows 上激活。

### 2.5 文档与决策体系

#### 2.5.1 `ARCHITECTURE.md`（258 行，单一事实源）

章节：`Overview`（:5）→ `Core Architecture & Data Flow`（:11，UI→ViewModel→Repository→data source、Koin、Compose 仅替换视图层）→ `Commands & Keybindings`（:77）→ `Module Structure`（:91，含 `testing:{android,unit,lsp,tooling,common}` 一行 :106）→ `Build & Module Configuration`（:116）→ `Sibling Repositories & Asset Provenance`（:131）→ `Technology Stack`（:147）→ `State Management`（:168）→ `Testing Guidelines`（:242）。`CLAUDE.md:51-53` 明确「不要在这里重复架构，改 ARCHITECTURE.md」。

#### 2.5.2 `docs/adr/`（19 篇）

- `docs/adr/README.md:1-40`：格式 MADR/Nygard（Context → Decision → Consequences → Alternatives）；**文件名 `NNNN-kebab-title.md`**；状态生命周期 `Proposed → Accepted → Superseded by NNNN / Deprecated`；**接受后不改，写新 ADR 取代**；索引表 `| # | Decision | Status |`（`:15-…`）。
- 单篇格式（以 `0007-strictmode-whitelist-engine.md:1-40` 为例）：`# NNNN. 标题` → 元数据 `- **Status:** Proposed` / `- **Date:** 2026-06-18` / `- **Deciders:** Code On The Go team` → `## Context` → `## Decision` → `## Consequences`（Positive / Negative costs）→ `## Alternatives considered` → `## Related`。
- 现有 19 篇（`docs/adr/README.md:17-36`）：持久化选 Room（0001）、设备上 Gradle Tooling API（0002）、vendored 工具链（0003）、Termux 运行时（0004）、per-ABI flavors（0005）、Koin（0006）、StrictMode 白名单（0007）、保留 namespace（0008，被 0017 取代）、Compose 新 UI（0009）、导航走 Analysis API（0010）、命令分析优先级（0011）、易变构建元数据移出 ABI（0012）、重构 UI 归属 LSP 模块（0013）、重构拒绝而非重写（0014）、每次分析一个 pinned KtFile（0015）、Quick Build 在 Gradle 外编译（0016）、改名 `org.appdevforall.codeonthego`（0017）、Android Studio 插件移植而非运行（0018）、VS Code 扩展移植而非托管（0019）。

#### 2.5.3 其他文档

- `docs/features/`（6 篇）：如 `java-extract-method.md:1-…`——**Ticket / Status / Modules / Vocabulary** 头部 + Scope（In/Out）+ Requirements（R1…R15 编号需求）+ 引用 ADR；是「特性规格书」而非用户文档。
- `docs/process/learnings.md`：按主题（Spotless/格式化、Git/GitHub、Stacked PR、Android/Kotlin、WebView、SQLite、代码检索、逆向库、MockK、测量、androidTest 运行、自写夹具）沉淀的**可执行经验条目**，每条一个反直觉事实 + 证据。
- `docs/process/retrospective.md`：按日期的 retrospective（时间分解表、指标、关键观察、反馈、动作表）。
- `docs/process/build-ci-glossary.md`（60 行）：**纯术语表**（critical path、runner occupancy、ABI change、ABI churn、build graph health、baseline、scenario、warm workspace），明确「只放词汇，不放实现/决策」。
- `docs/PLUGIN_AUTHORING.md`（466 行）+ `docs/plugin-api.md`（71 行）+ `docs/PLUGIN_API_CHANGELOG.md`（752 行）：插件专题的「作者指南 / 契约稳定性 / 版本变更」三件套（属 01 专题，但**组织形式**可复用）。
- `CLAUDE.md`（152 行）：自包含的 AI/贡献者操作手册——What this is、Build & test、ABI flavors、Emulator/device（含 2x font-scale 检查配方）、Architecture 指针、Project-specific constraints（Experiment 门禁、避免新依赖、Room、二进制资产 provenance、系统栏、字体缩放、PR 拆分、PR stack、**先问操作是否必要再优化**、文档同步、`.androidide_root` 哨兵、避免离设备 http 链接）、Verify before you claim、Code style（tabs/LF/Spotless 棘轮）、Branch model（`main` ← `stage` ← feature）、Operational rules（公共动作只在 CI 跑、Jira 工单、PR 首行 Jira 链接、SonarQube MCP、禁止 `git add -A`、多行 git 消息用临时文件）。
- `AGENTS.md:1-5`：5 行指针，内容只在 `CLAUDE.md` 维护，避免漂移。
- `REVIEW.md`：评审指南（**证据台账**表：每个区域要给出「检查了什么 + 结果」；60 秒清单；§1 异常处理、§2 泄漏、§3 线程/StrictMode、§4 安全 OWASP、§5 测试/覆盖、§6 可观测、§7 代码质量、§8 无障碍、§9 上下文帮助、§10 架构对齐、§11 离线优先、§12 实验开关、§13 插件影响、§14 PR 卫生）。
- `SECURITY.md`：扫描器（Sonar/Snyk/Semgrep）**冻结基线**政策（`:5-11`：不得新增 blocker/high；**不得为自己代码扩 suppression**，与 StrictMode 白名单同哲学）；按漏洞类给 do/don't；`/security-review` 与扫描器的分工；报告流程。
- `CONTRIBUTING.md`：要求（Android Studio、JDK 21）、分支名 pre-commit 规则（`[prefix/]ADFA-#####`）、`sh ./scripts/install-git-hooks.sh`、Spotless 棘轮说明、`stage`/`main` 分支模型、`community/` 前缀外部贡献者规则。
- `docs/superpowers/{plans,specs}/`：AI 会话生成的计划/规格草稿（带日期与工单号），非治理文档。

### 2.6 其他工程化

#### 2.6.1 Spotless（根 `build.gradle.kts:152-343`）

- `ratchetFrom = "origin/stage"`（`:153`）——**文件级**棘轮：只要文件与 `origin/stage` 有差异就整文件格式化（`CLAUDE.md:93-95` 提醒单行修改也可能整文件重排，需单独提交 `style: spotless reformat, no functional change`）。
- 排除：`commonTargetExcludes`（`composite-builds/build-deps/{java-compiler,jaxp,jdk-compiler,jdk-jdeps,jdt}`、`composite-builds/build-login/properties-parser`、`eventbus`、`LayoutEditor`、`subprojects/aaptcompiler/.../com/android`、`subprojects/builder-model-impl/.../com/android`、`subprojects/flashbar`、`subprojects/pebble/.../io/pebbletemplates`、`subprojects/xml-dom`、`termux`，`:157-174`）；`traversalExcludes = ["flox","**/.flox","**/.git","**/.gradle"]`（`:180-190`，注释：flox 的 `/nix/store` 符号链接曾让 `spotlessCheck` 跑 12 分钟）；`buildOutputExcludes` 用各项目 `layout.buildDirectory` 的相对路径（`:193-201`，注释：**不要用 `**/build`，源码里存在名为 `build` 的包**）。
- 格式化器：
  - `lineEndings = LineEnding.UNIX`（`:204`）
  - Java（`:206-239`）：Eclipse formatter（`spotless.eclipse-java.xml`）+ 成员排序 `SF,SI,SM,F,I,C,M,T`（不排字段，防字段互相引用）+ 可见性排序 `B,R,D,V` + `leadingSpacesToTabs()` + `trimTrailingWhitespace()` + `endWithNewline()` + `importOrder()` + `removeUnusedImports()` + `forbidWildcardImports()` + 两个 lambda 修正 `replace`；target `**/src/*/java/**/*.java`
  - Kotlin（`:241-280`）：`ktlint()` + `compose-rules` 自定义规则集（允许 `@Composable` 用 PascalCase）+ `leadingSpacesToTabs()` 等；target `**/src/*/java/**/*.kt`、`**/src/*/kotlin/**/*.kt`
  - `kotlinGradle`（`:282-290`）：ktlint + tabs；target `**/*.gradle.kts`
  - `xml`（`:292-311`）：Eclipse WTP（`spotless.eclipse-xml.prefs`）+ tabs；排除 `**/src/*/res/values*/strings.xml`（WTP 会拆行）与 `testing/resources/test-project/**/*_template.xml`（含 `@@cursor@@` 标记）
  - `misc`（`:313-320`）：`**/.gitignore`
  - `shell`（`:322-334`）：`.githooks/**/*`、`scripts/**/*`（排除 `scripts/debug-keystore/adfa-keystore.jks`）

#### 2.6.2 Git 钩子（`.githooks/`）

- `hook`：调度器——`HOOK_NAME=$1`，按文件名排序执行 `.githooks/<name>/*` 中可执行文件（`find -print0 | sort -z | read -d ''` 容忍空格/换行/通配；`[ -x ]` 而非 `-executable`，因 BSD/macOS find 不支持）；任一失败即非零退出。
- `pre-commit/0001-validate-branch-names`：正则 `^([a-zA-Z0-9_-]+\/)?ADFA-[0-9]{3,5}(-[a-zA-Z0-9_-]+)?$`，不符合给出允许格式并 `exit 1`。
- `pre-push/0001-run-spotless`：优先 `flox activate -d flox/local -- gradlew`，无 flox 回退裸 `gradlew`；`spotlessCheck` 失败则自动 `spotlessApply` 并**阻止本次 push**（提示 stage+commit 后重推）；`tput` 有无 TERM 都安全。
- `pre-push/0002-architecture-review-nudge`：非阻塞提醒（恒 `exit 0`）——当 push 范围含第一方 Kotlin/Java 生产源码（排除 `src/test`、`src/androidTest`、vendored 子树）时提示跑架构评审（`REVIEW.md` §10）。
- 安装：`flox/local` 的激活钩子写 `pre-commit`/`pre-push` 垫片到 git common hooks 目录；`CONTRIBUTING.md` 也提供 `scripts/install-git-hooks.sh` / `.bat`。

#### 2.6.3 build-logic（`composite-builds/build-logic/`）

- 结构：`:common`（`BuildConfig`、`ProjectConfig`、`FDroidConfig`、`VersionUtils`、`ShellUtils`、`CI`、`maven/ModuleUrlNames`）、`:desugaring`、`:plugins`（Gradle 插件）。`settings.gradle.kts` 引入 `libs` 版本目录（`../../gradle/libs.versions.toml`）。
- `:plugins`（`plugins/build.gradle.kts`）：`kotlin-dsl`；依赖含 AGP、KGP、maven-publish、jkotlin、antlr4、gson、google-java-format、protobuf-gradle、binary-compatibility-validator、kotlinx-metadata、brotli4j 各平台本地库（按 OS/arch 选择）。
- 插件与任务（`plugins/src/main/java/com/itsaky/androidide/plugins/`）：`AndroidIDEPlugin`（组合插件）、`AndroidIDEAssetsPlugin`、`ExternalAssetsPlugin`、`LexerGeneratorPlugin`、`PropertiesParserPlugin`、`SigningConfigPlugin`；`conf/` 下 `AndroidModuleConf`、`JavaModuleConf`、`ApiDumpConf`、`KaptResourcesConf`、`MavenPublishConf`、`ProtocConf`；`tasks/` 下 `AddAndroidJarToAssetsTask`、`AddBrotliFileToAssetsTask`、`AddExternalAssetTask`、`AddFileToAssetsTask`、`CheckApiDumpTask`、`GenerateApiDumpTask`、`CollectKaptResourcesTask`、`DevAssetsDownloadTask`、`GenerateAppBuildConfigTask`、`GenerateInitScriptTask`、`GradleWrapperGeneratorTask` 等；`util/` 下 `DownloadUtils`、`ELFUtils`、`FolderCopyUtils`、`SdkUtils`、`SigningKeyUtils`、`Misc`。
- 自测：`plugins/src/test/java/...` 5 个测试（`ExecutableOnPathTest`、`ExternalAssetsExtensionTest`、`AppBuildConfigSourceTest`、`DevAssetsDownloadTaskTest`、`DownloadUtilsCacheTest` + `LockHolderMain`）；`common/src/test/.../ModuleUrlNamesTest`；`plugins/build.gradle.kts:85-86` 与 `common/build.gradle.kts:27-28` 声明 `tests.junit` + `tests.google.truth`。CI 的 `debug.yml` 单独跑 `:build-logic:plugins:test` 并做「零测试」守卫。

#### 2.6.4 CI workflows 全景（`.github/workflows/`，21 个）

- **PR 主链路**：`debug.yml`（`check_changes` → `validate_branch`（分支名 + Jira 工单存在性）→ `checks`（API 检查、指定单测、spotless、插件发布产物）→ `build_apk`（Universal APK，self-hosted，advzip 重压缩，Slack 通知））、`lint-branch-name.yml`（`pull_request_target`，外部 PR 用 `community/` 前缀，否则评论并失败）、`spotless-apply.yml`（`workflow_dispatch` 在指定分支跑 `spotlessApply` 并提交；拒绝 `stage`/`main`；校验只改了 Spotless 能改的文件类型；`git restore -- flox/` 防 flox 锁文件混入）。
- **分析/夜间**：`analyze.yml`（JaCoCo + SonarQube，self-hosted）、`instrumentation-test.yml`（每日 12:00 UTC Firebase Test Lab）、`stale-experiments.yml`（每日 6:30 UTC 报告 Done 工单）、`crowdin_contributors.yml`、`compress_docdb.yml`、`generate_assets.yml`、`strip-rovo-nag.yml`、`delete_workflows.yml`。
- **发布**：`release.yml`、`weekly-release.yml`、`release-plugin-api.yml`、`release-sqlite-js.yml`、`test-sqlite-js.yml`、`test-sqlite-debugger.yml`、`deploy-well-known-worker.yml`、`signing-fingerprint.yml`（打印发布证书 SHA-256 并生成 Digital Asset Links）。
- **工单/其他**：`gh2jira.yml`（新 issue 建 Jira 工单）、`jira-advance-to-qa.yml`。
- **`debug.yml` checks job 的工程化要点**：一次 Gradle 调用合并所有检查以省 20–30s 配置时间；`--continue` 保证都跑到；按失败任务名逐个 `::error::`，避免把编译错误误报成 Spotless；`--max-workers=2` 与显式 `-Dorg.gradle.jvmargs` 防共享机器 OOM；`apiCheck` 用 binary-compatibility-validator 的 `.api` 快照门禁。

#### 2.6.5 其他

- `CONTRIBUTING.md`（分支模型、hooks 安装、Spotless 棘轮、社区贡献者 `community/` 前缀）。
- `CODEOWNERS`：仅把各 `strings.xml` 绑到 `@appdevforall/documentation`（本地化所有权），不是全仓代码归属。
- `renovate.json`（依赖更新）、`crowdin.yml`（翻译同步）、`fastlane/`、`infra/`（Cloudflare Worker）、`scripts/`（`run_instrumentation_tests.sh`、`r8-plugin-impact`、`update_llama_cpp*.sh` 等）、`.github/ISSUE_TEMPLATE/`、`.github/FUNDING.yml`。
- 根 `build.gradle.kts` 的测试/覆盖率全局配置（JaCoCo `0.8.11`、`analysisRun` 时 `ignoreFailures`、`sonar` 块）与 `composite-builds/build-logic` 的模块约定。

---

## 3. ACS 现状对照

### 3.1 StrictMode

- 【事实】`core/app/src/main/java/com/tom/rv2ide/app/IDEApplication.kt:243-248`：

```kotlin
if (BuildConfig.DEBUG) {
  StrictMode.setVmPolicy(
      StrictMode.VmPolicy.Builder(StrictMode.getVmPolicy()).penaltyLog().detectAll().build()
  )
  ...
}
```

  - **只有 `VmPolicy`**（无 `ThreadPolicy`），**只有 `penaltyLog`**（无 listener、无白名单、无 crash），且只在 `BuildConfig.DEBUG` 下。
  - 没有 `strictmode` 包、没有 `StrictModeConfig`、没有规则引擎；`core/app/src/main/assets/QuickDevelop/...` 里的 `StrictMode` 只是模板示例代码，与构建无关。
- 结论：**缺失**；现有两行是「可替换的种子」。

### 3.2 Experiment 开关

- 【事实】`core/app/src/main/java/com/tom/rv2ide/experimental/` 下只有 `depsupdater/`（`DependencyUpdaterDialog` 等，被 `BaseEditorActivity.kt:135,191,902` 直接调用）与 `assetstudio/m3icons/`（被 `ActivityM3Icons.kt:18` 调用）——**是包名不是开关**，没有任何灰度门禁。
- 【事实】无 `FeatureFlags` / `Experiment` 类；偏好体系在 `core/app/src/main/java/com/tom/rv2ide/preferences/`（`GeneralPreferences`、`aiAgentPrefExts`、`developerOptionsPrefExts` 等），没有文件旗标先例。
- 【事实】无标题点/实验列表；`MainActivity.kt:235` 的 `binding.appToolBar.title = if (screen == SCREEN_MAIN) null else getString(R.string.app_name)` 是天然接入点（`app_name = "AndroidIDE-ACS"`，`res/values/strings.xml:21`）。
- 【事实】`docs/experiments/` 只有一份归档评估（`twoyi-2026-12.md`），不是开关体系。
- 结论：**缺失**，需要新建（放置位置建议 `core/common`，见 §4.2）。

### 3.3 测试体系

- 【事实】测试文件 352 个（`find -path "*/src/test/*"`，不含 composite-builds）：
  - `core/app` 120 个（JUnit4，如 `AcsManifestSourceTest.kt` 用 `org.junit.Assert` + `@Test`；`core/app/build.gradle.kts:643-644` 只声明 `tests.junit` + `org.json`）；
  - `core/ai-tool-api` 6、`core/ai-protocol` 27、`core/ai-tool` 130、`core/ai-agent` 35（**193 个文件 import `org.junit.jupiter`**；这 4 个模块 `build.gradle.kts` 均 `useJUnitPlatform()`，且 apply `kover` 插件；`compileJava` 用 `options.release = 8` 锁 Java 8 API 面——这是 ACS 自己的坑）；
  - 其余：`core/common` 5、`core/projects` 1、`editor/impl` 1、`tooling/impl` 1（`StripEmptyBuildToolsVersionTest`）、`assistant/engine` 1（`useJUnitPlatform()`）、`utilities/uidesigner` 4、`utilities/xml-inflater` 7。
  - `CLAUDE.md:369` 提到「四个纯 Java 模块……563 条测试全绿」（量级参考）。
- 【事实】版本目录里有 `tests-google-truth`、`tests-mockk`、`tests-robolectric`、`tests-junit-jupiter`、`tests-junit-platformLauncher`、`tests-androidx-espresso-*`、`tests-androidx-uiautomator`、`tests-barista` 等，但 **Truth/MockK 实际无人 import**（只有 `junit.jupiter` 被 `ai-*` 用）；缺 `tests-junit-vintageEngine`、`tests-kaspresso`、`tests-orchestrator`。
- 【事实】根 `build.gradle.kts:112-119`：全局 `org.gradle.test-retry`，`maxRetries=2`、`failOnPassedAfterRetry=false`（测试 flake 自动重试）；`core/app/build.gradle.kts:195-199`：`testOptions.unitTests.isReturnDefaultValues = true`（`android.util.Log` 等返回默认值），**未启用 `isIncludeAndroidResources`**、未 `useJUnitPlatform()`。
- 【事实】无 `testing/*` 共享模块；无 `src/androidTest` 源码（`java/lsp/build.gradle.kts:31` 只声明了 `androidTest` 的 assets 目录，目录本身不存在）；无 Robolectric 使用。
- 【事实】UI 验证靠外部技能：`.claude/skills/android-ui-test`（uiautomator2，venv `D:/android/u2-venv`，`CLAUDE.md:106-127`）与 `.claude/skills/local-mock-ai-test`（本地 mock provider 驱动 AI 工具链，`127000` 等）。
- 【事实】CI 只有 `.github/workflows/asm_build.yml`（397 行，构建/发布双渠道 APK），**没有任何测试任务**；`tools/ai-diagnostics-device-test.sh`、`tools/ai-real-invoke-device-test.sh` 是本地脚本。
- 结论：**单测资产丰富但碎片化、无 CI 兜底、无共享 harness、无设备测试基础设施**。

### 3.4 开发环境

- 【事实】`CLAUDE.md:171-183` 构建约定：`JAVA_HOME="C:/Users/70641/.gradle/jdks/eclipse_adoptium-21-amd64-windows.2"` + `--offline`，中文 Windows 控制台 GBK 要 `iconv -f GBK -t UTF-8 -c`；签名密钥在 `D:/android/keys/acs-debug-signing.jks`，`SIGNING_*` 环境变量；每次编译后 `./gradlew --stop` 释放 daemon；设备表（黑鲨 `9c18cb30` Android 10 / SDK 29 实机；另一台 Android 16）；`minSdk=26 / targetSdk=28 / compileSdk=37(+37.2)`。
- 【事实】无 flox、无 `.editorconfig`；Windows 11 主机（`D:\android\projecet_iade\android-acs`）；`.androidide_root` 哨兵文件存在（根目录列出）。
- 结论：**flox 不可用也不必要**；需要的是把已有命令整理成单一来源，并补「钩子安装脚本」（Windows 批处理 + bash 两版）。

### 3.5 文档与决策

- 【事实】`CLAUDE.md`（22.8 KB）内容非常充实：CodeGraph 检索规则、移植前先查现成实现、已知陷阱（UI 测试用 `android-ui-test`、编译后释放 Java 内存、回主屏、vendored 依赖污染检索）、项目结构速查、构建/打包/签名、设备表、仓库与推送（GitHub 优先 + Gitee 镜像）、三源同步规则、发布更新文档规则（whatsnew 写摘要不写叙事）、AI Agent 两代架构与关键陷阱。
- 【事实】`docs/` 现有：`ai-agent-port/{PLAN,PROGRESS,DETAILS,P0-1-design}.md`（跨会话进度锚点，PLAN→PROGRESS 模式）、`ui-refresh/{PLAN,PROGRESS,ACCEPTANCE,TOKENS}.md`、`ticode-port/{INVENTORY,PROGRESS,coverage}`、`assistant-standalone/PLAN.md`、`cross-platform-local-ios-windows.md`、`namespace-rename-feasibility.md`、`experiments/twoyi-2026-12.md`、`cogo-port/{00-overview,09-ai-plugin-interfaces}.md`。
- 【事实】`docs/en/{README,BUILD,CONTRIBUTING}.md` 与 `docs/zh-cn/{README,CONTRIBUTING}.md` **均为 0 字节**（占位空文件）。
- 【事实】根目录无 `ARCHITECTURE.md`、`REVIEW.md`、`SECURITY.md`、`AGENTS.md`、`CODEOWNERS`、`.github/PULL_REQUEST_TEMPLATE.md`；有 `.commitlintrc.js`（cz-git 风格，按修改模块生成 scope）、`.mailmap`、`.gitattributes`（只钉 `gradlew`/`*.sh` 为 LF、`*.bat/*.cmd` 为 CRLF、`apt/**` 与 sora-editor LICENSE 为 `-text`）。
- 结论：**决策记录/架构文档/评审手册缺失**；已有专题文档先例可直接升级为模板。

### 3.6 其他工程化

- 【事实】无 Spotless、无 ktlint、无 `.editorconfig`；Kotlin 文件为 **2 空格缩进 + LF**（如 `IDEApplication.kt`），Java 文件有 **CRLF**（如 `AgentOrchestrator.java` 每行 `^M$`）；`core/app/build.gradle.kts:190-193` 有 `lint { abortOnError = false; disable.addAll(...) }`。
- 【事实】无 `.githooks`；`.commitlintrc.js` 存在但需自行配置 commitlint 运行（无钩子）。
- 【事实】build-logic 结构：`composite-builds/build-logic/{common,desugaring,plugins,properties-parser}`；`plugins` 下 `com.tom.rv2ide.plugins.*`（`AndroidIDEPlugin`、`AndroidIDECoreAppPlugin`、`AndroidIDEAssetsPlugin`、`NoDesugarPlugin`、`LexerGeneratorPlugin`、`PropertiesParserPlugin`、`SigningConfigPlugin`、`SetupAapt2Task`、`GenerateInitScriptTask`、`GradleVersionResolver` 等）；**build-logic 下无任何测试**（`plugins/src/test`、`common/src/test` 不存在）。
- 【事实】CI 只有 `asm_build.yml`（构建 APK + 可选发布 + CN 分卷 / 清单）；无 PR 检查、无格式检查、无测试、无分析任务。
- 【事实】根 `build.gradle.kts` 已接入：`dependency-analysis`（buildHealth）、`doctor`（JAVA_HOME 检查放宽 + 允许多 app 并行）、`version-catalog-update`、`test-retry`、`kover`（仅 ai-* 等模块 apply）；`JavaCompile` 全局 `options.encoding = "UTF-8"`。
- 结论：**框架有基础但缺「检查门禁」**；Spotless 需要解决「ACS 2 空格 + CRLF Java」与 CoGo「tabs + LF」的冲突（见 §4.6）。

### 3.7 差距矩阵

| 能力 | CoGo | ACS | 差距类型 |
|---|---|---|---|
| StrictMode 白名单引擎 | 完整 9 文件 + 12 规则 + 测试 + ADR | 2 行 debug VmPolicy | 新建（可移植） |
| 实验总开关 | `Experiment` + `FeatureFlags`（8 旗标） | 无 | 新建（可移植） |
| 实验可见性/清理 | 标题点 + 列表 + nightly Jira 报告 | 无 | 新建（适配 GitHub Issue） |
| 插件看实验开关 | `IdeFeatureFlagService` | 无（01 专题预留） | 由 01 专题接线 |
| 共享测试 harness | 5 模块 + resources | 无 | 新建（适配无 flavors） |
| 测试框架 | JUnit5 + vintage + Truth + MockK + Robolectric | JUnit4（app）/ JUnit5（ai-*），Truth/MockK 未用 | 补依赖与约定 |
| 设备/UI 测试 | Espresso/UiAutomator/Barista + Test Orchestrator（注释） | uiautomator2 skill + mock provider | 部分复用 skill |
| CI 测试门禁 | `debug.yml` checks + 夜间 instrumented | 无 | 新建 |
| CI 格式门禁 | spotlessCheck | 无 | 新建（适配风格） |
| build-logic 自测 | 6+ 测试 | 0 | 新建 |
| 开发环境 | flox（Linux/macOS） | Windows + JAVA_HOME/--offline | 不移植，只文档化 |
| 架构文档 | `ARCHITECTURE.md` | 无 | 新建 |
| 决策记录 | 19 篇 ADR + 模板 | 无 | 新建（先种子） |
| 评审/安全手册 | `REVIEW.md`、`SECURITY.md` | 无 | 新建（适配） |
| 特性规格 | `docs/features/*.md` | 无 | 新建（模板） |
| 经验沉淀 | `docs/process/learnings.md` | 散在 `CLAUDE.md` | 新建（导出/双链） |
| 钩子 | `.githooks` 4 个 | 无 | 新建（适配） |
| 提交规范 | branch 名 + PR 模板 | `.commitlintrc.js` | 补运行入口 |
| 多语言/翻译 | Crowdin | 自管 | 不做 |

---

## 4. 移植设计（ACS）

### 4.0 设计原则

1. **机制照搬，标识符本地化**：包名保持 `com.tom.rv2ide`（与 ACS 其余代码一致），不改成 `dev.acs.ide`（安装身份）；文件旗标、工单键、CI 触发改成 ACS 的（GitHub Issue、`dev` 分支、`AndroidIDE-ACS.exp`）。
2. **不引入 CoGo 架构**：不引入 Koin/Compose/UDF 强制、不引入 ABI flavors、不引入 `app/` 顶层模块（ACS 主 App 在 `core/app`，助手 App 在 `assistant/app`）。
3. **每个子系统可独立交付**，且**测试先于功能**（§5 阶段 1 先建测试基座）。
4. **政策优先**：StrictMode 只豁免 vendor/框架；实验开关一律走 `Experiments.isOn`；suppression 只对第三方（`SECURITY.md` 同款）。
5. **不照抄与 ACS 冲突的既有债务**：CoGo 白名单里两条自家规则不抄；CoGo 的 tabs 风格不照搬到 2 空格的 ACS（除非先全仓重排，明确不做）。

### 4.1 StrictMode 白名单引擎（ACS）

#### 4.1.1 模块与包划分

【建议】放在主 App 模块，与 CoGo 同构：

```
core/app/src/main/java/com/tom/rv2ide/app/strictmode/
  StrictModeManager.kt
  StrictModeConfig.kt
  WhitelistBuilder.kt
  WhitelistEngine.kt
  FrameMatcher.kt
  StackMatcher.kt
  ViolationDispatcher.kt
  ViolationHandler.kt
```

- **不移植** `ViolationListener.kt`（CoGo 里是 `TODO()` 死代码）。
- 新增 `FeatureFlags` 依赖（§4.2），用于 `isPardonEnabled` / `isReprieveEnabled` 旗标。
- 文件头保留 GPL-3.0 版权头 + 一行 `Ported from CodeOnTheGo (org.appdevforall.codeonthego.app.strictmode)` 出处（GPL 要求保留版权头）。
- 测试放在 `core/app/src/androidTest/kotlin/com/tom/rv2ide/app/strictmode/`（与 CoGo 一致，因为 `android.os.strictmode.*Violation` 构造依赖 Android 运行时）：
  - `WhitelistEngineTest.kt`、`WhitelistRulesTest.kt`、`FrameMatcherTest.kt`、`StackMatcherTest.kt`、`Utils.kt`。
  - 若阶段 6 建了 `testing/android`，可把 `Utils.kt` 的辅助迁进去；否则留在包内（`internal`/`inline`）。

#### 4.1.2 契约签名草案（ACS 版，与 CoGo 同形）

```kotlin
// core/app/src/main/java/com/tom/rv2ide/app/strictmode/StrictModeConfig.kt
data class StrictModeConfig(
    val enabled: Boolean,
    val isReprieveEnabled: Boolean = FeatureFlags.isReprieveEnabled,
    val executorService: ExecutorService = Executors.newSingleThreadExecutor(),
) {
    companion object {
        val DEFAULT = StrictModeConfig(enabled = true)
    }
}

// StrictModeManager.kt
object StrictModeManager {
    val config: StrictModeConfig
    suspend fun install(config: StrictModeConfig)   // Mutex 保护；仅首次生效；Main.immediate 安装
}

// WhitelistEngine.kt
object WhitelistEngine {
    data class Rule(
        val type: Class<out StrictModeViolation>,
        val matcher: StackMatcher,
        val decision: Decision,
    )
    sealed interface Decision {
        data class Allow(val reason: String) : Decision
        data object Log : Decision
        data object Crash : Decision
    }
    @VisibleForTesting internal val rules: List<Rule>
    fun evaluate(violation: ViolationDispatcher.Violation): Decision
}

// WhitelistBuilder.kt
fun buildStrictModeWhitelist(block: WhitelistBuilder.() -> Unit): List<WhitelistEngine.Rule>
```

`FrameMatcher` / `StackMatcher` / `ViolationDispatcher` / `ViolationHandler` 原样照搬（`ViolationDispatcher.ViolationType { THREAD, VM }`、`Violation(violation, type)`、`frames` 属性）。

#### 4.1.3 接入点

【建议】替换 `core/app/src/main/java/com/tom/rv2ide/app/IDEApplication.kt:243-248` 的 debug 块：

```kotlin
if (BuildConfig.DEBUG) {
    // 1) 先异步初始化 FeatureFlags（见 §4.2），失败不影响启动
    // 2) 安装 StrictMode 白名单引擎
    StrictModeManager.install(
        StrictModeConfig(
            enabled = BuildConfig.DEBUG && !FeatureFlags.isPardonEnabled,
            // 阶段 3 先 reprieve=true（只 log），清理完自家违规后改读 FeatureFlags.isReprieveEnabled
            isReprieveEnabled = true,
        )
    )
    ...
}
```

- `FeatureFlags.initialize()` 是 `suspend`（IO 读取），在 `IDEApplication.onCreate` 里可用 `CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { FeatureFlags.initialize() }` 启动；StrictMode 的 `enabled` 若依赖未加载完成的旗标，默认 `false` 即「不启用」——可接受（旗标只影响实验/pardon）。
- 保留 `DevOpsPreferences.dumpLogs` 的 `startLogcatReader()` 逻辑不变。
- 若需要 `ThreadPolicy`：`StrictModeManager.install` 已同时设置 `ThreadPolicy` + `VmPolicy`（`StrictModeManager.kt:49-63`）。

#### 4.1.4 规则集（ACS 裁剪）

【建议】初始规则集**只保留 vendor/框架规则，且只保留 ACS 真机可复现的**：

| 规则 | 是否移植到 ACS | 理由 |
|---|---|---|
| MIUI `MultiLangHelper`（`:120-137`） | 是 | 国内 ROM 常见；不影响自家代码 |
| MIUI `AccessController`（`:139-155`） | 是 | 系统侧 |
| MIUI `EpFrameworkFactory`（`:249-267`） | 是 | 系统侧 |
| MediaTek `ScnModule`（`:157-173`） | 是 | 联发科设备 |
| MediaTek `BoostFwk`（`:229-247`） | 是 | 联发科设备 |
| MediaTek `AsyncDrawableCache` 读/写（`:269-334`） | 是 | 联发科设备 |
| Oplus `UIFirst`（`:175-191`） | 是 | ColorOS 设备 |
| Firebase `UserUnlockReceiver` / `DataCollectionConfigStorage`（`:58-118`） | 否（除非 ACS 引入 Firebase） | ACS 无 Firebase 依赖 |
| 自家 `IJdkDistributionProvider`（`:193-211`） | **否（政策禁止）** | CoGo 自家代码；ACS 若复现应修代码 |
| 自家 `OnboardingActivity`（`:213-227`） | **否（政策禁止）** | 同上 |

- 每条规则保留 CoGo 的 `allow(reason)` 长注释格式，并在 `WhitelistRulesTest` 加对应用例（栈帧可按 CoGo 样本，但**必须加一条注释说明「ACS 实测复现的设备/ROM」**，避免白名单漂移）。
- `WhitelistEngine.evaluate` 的兜底保持「无匹配 → reprieve 时 Log 否则 Crash」；**不要**把兜底改成 Allow。

#### 4.1.5 与其它专题的关系

- 01 插件体系：插件（`.cgp`）运行在宿主进程时同样受 StrictMode 监听——插件侧违规不应由宿主白名单豁免；在插件审查清单加「不得往宿主白名单加插件代码」。
- 09 AI 插件化：AI 工具的 shell/文件 I/O 若在主线程触发违规，属于「自家代码」应修，不入白名单。

### 4.2 Experiment 开关体系（ACS）

#### 4.2.1 文件与包位置

【建议】放在 `core/common`（与 CoGo 的 `:common` 对应），包 `com.tom.rv2ide.utils`：

```
core/common/src/main/java/com/tom/rv2ide/utils/Experiment.kt
core/common/src/main/java/com/tom/rv2ide/utils/FeatureFlags.kt
core/common/src/test/java/com/tom/rv2ide/utils/ExperimentsTest.kt
core/common/src/test/java/com/tom/rv2ide/utils/FeatureFlagsTest.kt
```

- `core/app` 已依赖 `projects.core.common`（`core/app/build.gradle.kts:598`），可直接 `Experiments.isOn(...)`。
- 测试运行：`core/common` 目前 5 个测试，走 JUnit4（`core/common/build.gradle.kts` 未配 `useJUnitPlatform`）——**阶段 2 给 `core/common` 加 `useJUnitPlatform()` + jupiter + vintage**，与 CoGo 的 `ExperimentsTest`（JUnit4 注解 + `kotlinx.coroutines.test.runTest` + Truth）兼容；或在阶段 1 的 `testing/unit` 里统一。

#### 4.2.2 契约签名草案

```kotlin
// core/common/src/main/java/com/tom/rv2ide/utils/Experiment.kt
enum class Experiment(
    val label: String,
    /** 跟踪工单：`#<GitHub issue 号>`；夜间任务查该 issue 是否已关闭。 */
    val tracking: String,
) {
    // 示例（按实际实验添加）：
    // QUICK_RUN("Quick Run 免构建调试", "#1234"),
}

object Experiments {
    /** 总开关（Download/AndroidIDE-ACS.exp）。只给永久消费者（标题点、插件 API、experimental 模板）。 */
    val enabled: Boolean get() = FeatureFlags.isExperimentsEnabled

    @Suppress("UNUSED_PARAMETER")
    fun isOn(experiment: Experiment): Boolean = enabled
}
```

```kotlin
// core/common/src/main/java/com/tom/rv2ide/utils/FeatureFlags.kt
private data class FlagsCache(
    val experimentsEnabled: Boolean = false,
    val debugLoggingEnabled: Boolean = false,
    val reprieveEnabled: Boolean = false,
    val pardonEnabled: Boolean = false,
    // 可按需增加：quickBuildBenchEnabled 等
) { companion object { val DEFAULT = FlagsCache() } }

object FeatureFlags {
    private const val EXPERIMENTS_FILE_NAME = "AndroidIDE-ACS.exp"
    private const val LOGD_FILE_NAME = "AndroidIDE-ACS.logd"
    private const val REPRIEVE_FILE_NAME = "AndroidIDE-ACS.a3s19"
    private const val PARDON_FILE_NAME = "AndroidIDE-ACS.a2s2"

    @Volatile private var flags = FlagsCache.DEFAULT
    private var loaded = false
    private val downloadsDir: File by lazy {
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    }

    @VisibleForTesting internal var flagFileResolver: (String) -> File = { File(downloadsDir, it) }
    @VisibleForTesting internal fun resetForTest() { flags = FlagsCache.DEFAULT; loaded = false }

    internal val isExperimentsEnabled: Boolean get() = flags.experimentsEnabled
    val isDebugLoggingEnabled: Boolean get() = flags.debugLoggingEnabled
    val isReprieveEnabled: Boolean get() = flags.reprieveEnabled
    val isPardonEnabled: Boolean get() = flags.pardonEnabled

    suspend fun initialize()        // 幂等：loaded 后不再读盘
    suspend fun refresh()           // 强制重读，替换快照
}
```

- **哨兵文件名**：`AndroidIDE-ACS.exp`（及 `.logd`/`.a3s19`/`.a2s2`）。【建议】用独立前缀，避免与 CoGo 的 `CodeOnTheGo.exp` 或旧版 `com.tom.rv2ide` 共存时互相误触发（两版共享 `Download/` 是项目规则里写明的）。
- 读取语义逐条照搬 CoGo：`MutableState`→`@Volatile` 快照 + 独立 `loaded` 闩锁 + `Mutex` + `runCatching` 失败不闩锁 + `withContext(Dispatchers.IO)`（`FeatureFlags.kt:139-185`）。
- **direct-boot**：ACS 目前没有 device/credential protected 双 loader 拆分；`IDEApplication.onCreate` 里 `initialize()` 一次即可；保留 `refresh()` 供「切回前台/测试」重读。若未来拆分，按 CoGo 的 `CredentialProtectedApplicationLoader.kt:125` 模式在凭证存储可用后再 `refresh()`。
- Android 10 存储：ACS `targetSdk=28`（`CLAUDE.md:241`），`getExternalStoragePublicDirectory(DIRECTORY_DOWNLOADS)` + 读文件在已授权存储权限下可用；真机验证时确认 `READ_EXTERNAL_STORAGE` 状态（`ExperimentsFlagHelper` 的失败提示「is all-files access granted?」正是这个坑）。

#### 4.2.3 接入点

1. **初始化**：`IDEApplication.onCreate`（`IDEApplication.kt:177` 起）在 StrictMode 安装前启动 `FeatureFlags.initialize()`（IO 协程）；应用级作用域建议放 `IDEApplication` 伴生或 `Application` 的 `CoroutineScope(SupervisorJob() + Dispatchers.IO)`（与项目里其他启动协程同风格）。
2. **标题点 + 列表**：`core/app/src/main/java/com/tom/rv2ide/activities/MainActivity.kt:235`：

   ```kotlin
   binding.appToolBar.title = when {
       screen == SCREEN_MAIN -> null
       Experiments.enabled -> getString(R.string.app_name) + "."
       else -> getString(R.string.app_name)
   }
   ```
   并在 `SCREEN_MAIN` 的 `homeBrandHeader` 或非主屏 `appToolBar` 上挂点击 → `showExperiments()`（`AlertDialog.Builder` 列出 `Experiment.entries` 的 `label` + `tracking`；参考 `MainActivity.kt:311-315`）。注意 ACS 主屏标题为 `null`，**建议把点加在 `homeBrandHeader`** 或只在非主屏显示点，需实机确认视觉（【未验证】）。
3. **插件 API**：01 专题的 `IdeFeatureFlagService`（见 01 文档 `IdeFeatureFlagService` 行）由 `Experiments.enabled` 实现；**不暴露单个 `Experiment` 条目**。
4. **模板**：若 06 模板体系有 `experimental` 标记，用 `Experiments.enabled` 门禁（与 CoGo `ZipTemplateReader.kt:66` 同款）。
5. **现有 `com.tom.rv2ide.experimental` 包**：**不改名**（避免触碰 `BaseEditorActivity`/`ActivityM3Icons` 引用）；新增实验一律加 `Experiment` 条目并用 `Experiments.isOn` 门禁。

#### 4.2.4 清理 CI（GitHub Issue 版）

【建议】`.github/workflows/stale-experiments.yml`：

```yaml
name: Stale Experiments Report
on:
  schedule:
    - cron: '30 6 * * *'
  workflow_dispatch:
permissions:
  contents: read
  issues: read
jobs:
  report:
    runs-on: ubuntu-latest
    timeout-minutes: 10
    steps:
      - uses: actions/checkout@v4
      - name: Check each experiment's issue
        env:
          GH_TOKEN: ${{ secrets.GITHUB_TOKEN }}
          ENUM: core/common/src/main/java/com/tom/rv2ide/utils/Experiment.kt
        run: |
          stale=0
          for ref in $(grep -oE '"#[0-9]+"' "$ENUM" | tr -d '"#' | sort -u); do
            state=$(gh api "repos/${{ github.repository }}/issues/$ref" --jq .state) || { echo "::warning::Could not read #$ref"; continue; }
            echo "#$ref: $state"
            if [ "$state" = "closed" ]; then
              stale=$((stale + 1))
              entry=$(grep -E "\"#$ref\"" "$ENUM" | grep -oE '^\s*[A-Z_]+' | tr -d '[:space:]')
              echo "::warning::Experiment.$entry (#$ref) is closed - graduate or remove it"
              echo "- \`Experiment.$entry\` - #$ref is closed" >> "$GITHUB_STEP_SUMMARY"
            fi
          done
          [ "$stale" -gt 0 ] || echo "No stale experiments." >> "$GITHUB_STEP_SUMMARY"
```

- 公开仓库下 `GITHUB_TOKEN` 可读 issue 状态，无需额外 secret；**只报告不失败**（与 CoGo 一致）。
- 单测守卫：`ExperimentsTest` 断言 `tracking` 匹配 `^#[0-9]+$`（对应 CoGo 的 `ADFA-[0-9]+` 断言）。
- 若 ACS 不想依赖 issue：允许 `tracking = "manual"` 并在 workflow 里跳过（需在 `ExperimentsTest` 放宽正则，但**不推荐**——会让清理报告失效）。

#### 4.2.5 操作手册

新建 `EXPERIMENTS.md`（中文，仿 CoGo 结构，1 页内）：开启/关闭 `adb shell touch|rm /storage/emulated/0/Download/AndroidIDE-ACS.exp`；**改完 force-stop**；标题点可见性；新增实验三步（建 GitHub issue → 加枚举 → `Experiments.isOn`）；毕业/移除（删条目，编译器定位所有 gate）；夜间报告；插件只暴露总开关。

### 4.3 测试体系（ACS）

#### 4.3.1 共享模块划分（适配 ACS 无 flavors / 无 `buildInfo` 模块）

【建议】新增 `testing/` 目录并在 `settings.gradle.kts` 的 `include(...)` 注册 5 个模块（`testing:common`、`testing:unit`、`testing:android`、`testing:tooling`、`testing:lsp`）：

| 模块 | 类型/插件 | 关键依赖 | 内容 |
|---|---|---|---|
| `testing/common` | `java-library` + `kotlin-jvm` | `tests-junit` | `CIOnlyTestRule`、`NoOpStatement`（原样） |
| `testing/unit` | Android library（namespace `com.tom.rv2ide.testing.unit`） | `tests-androidx-test-core`、`tests-robolectric`、`tests-junit`、`tests-junit-jupiter`、`tests-google-truth`、`tests-mockk`、`projects.core.common`、`testing.common` | 纯 JVM / Robolectric 测试的共享依赖 | 
| `testing/android` | Android library（namespace `com.tom.rv2ide.testing.android`） | `tests-androidx-test-{core,runner,rules}`、`tests-androidx-junit`、`tests-androidx-espresso-{core,contrib}`（排除 protobuf-lite）、`tests-androidx-uiautomator`、`tests-junit`、`tests-mockk-android`、`tests-google-truth`、`projects.core.common`、`testing.common` | `TestActivity`/`TestAppCompatActivity`/`TestMaterialActivity`、`TestInstrumentationRunner`、`contextUtils`、`uiAutomatorUtils`、`uiDeviceUtils`、`uiObjectUtils`、`UiDeviceAccessor.java` |
| `testing/tooling` | `java-library` + `kotlin-jvm` | `common-jkotlin`、`tests-robolectric`、`tests-junit`、`tests-google-truth`、`tests-mockk`、`projects.tooling.impl`（compileOnly `projects.tooling.impl` 的 `tooling-api-all.jar` 构建前置）、`testing.common` | `ToolingApiTestLauncher`、`ToolingApiTestScope`、`ToolingApiTestLauncherParams`（适配 ACS 的 `tooling/impl` 与 `IToolingApiServer` 包名） |
| `testing/lsp` | Android library（namespace `com.tom.rv2ide.lsp.testing`） | `androidx.core.ktx`、sora BOM、`projects.core.common`、`projects.eventbus.android`、`projects.java.lsp`/`projects.xml.lsp`、`testing.{common,tooling,unit}` | `LSPTest` 基类 + `ReflectiveLogListener`（适配 ACS `java/lsp`、`xml/lsp`；若阶段 6 暂缓可先只建目录与最小类） |
| `testing/resources` | 夹具 | — | `sample-project/`、`test-project/`（从 CoGo 适配包名 `org.appdevforall.codeonthego.tooling.test` → `com.tom.rv2ide.tooling.test`；`build.gradle.in` 里的 AGP 版本占位符与 ACS 的 `agp` 对齐） |

**关键适配点**：

- CoGo `testing/android/.../uiAutomatorUtils.kt` 里 `BuildInfo.PACKAGE_NAME` → ACS 无 `buildInfo` 模块，改用 `ApplicationProvider.getApplicationContext<Context>().packageName`（运行时即 `dev.acs.ide`，避免把 `com.tom.rv2ide` 当安装身份——**这是 ACS 与 CoGo 最容易踩的坑**：namespace 是 `com.tom.rv2ide`，但 `launchAndroidIDE` 必须启动 `dev.acs.ide`）。
- `testing/unit` 的 `projects.buildInfo`/`projects.shared`/`projects.resources` 在 ACS 不存在，改为 `projects.core.common`（必要时加 `projects.core.projectdata`）。
- ACS 无 v7/v8 flavors：测试任务是 `:module:test`（纯 JVM 模块）或 `:module:testDebugUnitTest`（Android 模块），**没有** `testV8DebugUnitTest` 这种 flavor 任务。
- `testing/android` 里 `TestInstrumentationRunner` 继承 `AndroidJUnitRunner`；ACS 的 `core/app` 若用 `androidTest` 需在 `defaultConfig.testInstrumentationRunner` 指定（阶段 6 做）。
- 版本目录补 `tests-junit-vintageEngine`（`org.junit.vintage:junit-vintage-engine`，version ref `junit-jupiter`）、`tests-kaspresso`、`tests-orchestrator`（可选，先不启用以免与 AGP 9 冲突，【未验证】）。

#### 4.3.2 根构建测试配置

【建议】在 ACS 根 `build.gradle.kts` 的 `subprojects { tasks.withType<Test> … }` 内（现有 `test-retry` 块旁，`:112-119`）补：

```kotlin
tasks.withType<Test>().configureEach {
    maxHeapSize = "1g"
    timeout.set(Duration.ofMinutes(10))
    jvmArgs(
        "--add-opens=java.base/java.lang=ALL-UNNAMED",
        "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
        "--add-opens=java.base/java.io=ALL-UNNAMED",
        "--add-opens=java.base/java.util=ALL-UNNAMED",
        "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
        "--add-opens=jdk.unsupported/sun.misc=ALL-UNNAMED",
        "-XX:+ExitOnOutOfMemoryError",
        "-XX:+HeapDumpOnOutOfMemoryError",
        "-XX:HeapDumpPath=${layout.buildDirectory.file("test-heapdumps/$name.hprof").get().asFile.absolutePath}",
    )
    doFirst { layout.buildDirectory.dir("test-heapdumps").get().asFile.mkdirs() }
}
```

- 保留 ACS 的 `test-retry`（`maxRetries=2`），但在 `docs/testing.md` 注明「重试通过不算真通过，需在 PR 里说明」。
- `core/app` 加 JUnit Platform：

  ```kotlin
  testOptions {
      unitTests {
          isIncludeAndroidResources = true
          all {
              it.systemProperty("androidide.test.mode", "true")
              it.useJUnitPlatform()
          }
      }
  }
  ```

  依赖：`testImplementation(libs.tests.junit.jupiter)`、`testRuntimeOnly(libs.tests.junit.platformLauncher)`、`testRuntimeOnly(libs.tests.junit.vintageEngine)`、`testImplementation(libs.tests.google.truth)`、`testImplementation(libs.tests.mockk)`、`testImplementation(libs.tests.robolectric)`（按需）。
- `core/common` 同样加 `useJUnitPlatform()` + jupiter/vintage（供 §4.2 的 `ExperimentsTest`/`FeatureFlagsTest` 用）。

#### 4.3.3 测试约定文档（`docs/testing.md` 或 `ARCHITECTURE.md` 的 Testing 节）

【建议】新建 `docs/testing.md`（中文，约 60–80 行），内容：
1. 分层表（照抄 CoGo `ARCHITECTURE.md:246-250`，把「UDF ViewModel」改为「ACS 的 ViewModel/状态持有者」）；
2. 断言用 Truth、Mock 用 MockK 的新代码约定（说明 ACS 存量 JUnit4 不强制迁移）；
3. UDF/状态持有者测试：fake repository + 收集 `StateFlow` 断言状态序列 + 收集 `SharedFlow` 断言 effect（CoGo `ARCHITECTURE.md:256`）；
4. 如何运行：`./gradlew :core:ai-tool:test`、`./gradlew :core:app:testDebugUnitTest --tests "…"`、`./gradlew :build-logic:plugins:test`；
5. 设备/UI 测试：优先 `.claude/skills/android-ui-test`（uiautomator2）与 `local-mock-ai-test`；共享 `testing/android` harness 用于需要 `ActivityScenario`/Espresso 的测试；
6. 测试夹具：`testing/resources`；不要提交测试运行改写的文件（CoGo 的 `learnings.md` 有 12MB 夹具被重写的教训）。

#### 4.3.4 CI 检查（新增 `.github/workflows/checks.yml`）

【建议】触发：`pull_request`（`branches: [dev]`）+ `push`（`dev`）+ `workflow_dispatch`；`runs-on: ubuntu-latest`（ACS 无 self-hosted；公开仓库 Actions 分钟数可接受）；步骤：

```yaml
- uses: actions/checkout@v4
- uses: actions/setup-java@v4
  with: { distribution: temurin, java-version: '21' }
# 复用 asm_build.yml 的 Android SDK 安装步骤（sdkmanager 装 platforms;android-37.2 / build-tools;35.0.0 / platform-tools）
- name: Run unit tests and build-logic tests
  run: |
    ./gradlew \
      :core:ai-tool-api:test \
      :core:ai-protocol:test \
      :core:ai-tool:test \
      :core:ai-agent:test \
      :assistant:engine:test \
      :tooling:impl:test \
      :core:common:testDebugUnitTest \
      :core:app:testDebugUnitTest \
      :build-logic:plugins:test \
      --continue --no-daemon --max-workers=2 \
      "-Dorg.gradle.jvmargs=-Xmx3g -Dkotlin.daemon.jvm.options=-Xmx2g"
```

- 加 CoGo 的「零测试守卫」：解析 `TEST-*.xml` 统计 `tests - skipped`，为 0 失败（至少对 `:build-logic:plugins:test` 与 `ai-*` 做；CoGo 只在 build-logic 一步做，因为 `:app` 的单测数多）。
- 失败按任务名逐个 `::error::`（照抄 `debug.yml:240-290` 的模式），特别是把 Spotless 与编译错误区分开（阶段 5 加入 `spotlessCheck` 后）。
- 内存参数按 ACS 模块数调小（ACS 模块数远少于 CoGo）。
- 可选：`core/app` 的 Robolectric 测试需 `--add-opens`（已放根构建）。
- 不搬 `analyze.yml`（SonarCloud 账户/密钥）与 `instrumentation-test.yml`（Firebase Test Lab）：设备测试继续走本地/实机技能；若要 CI 设备测试，另开 `workflow_dispatch` 的 self-hosted job（阶段 6 可选）。
- `asm_build.yml` 保持不动（发布链路不受影响）。

#### 4.3.5 设备 / E2E 验收

- 单测：JVM（ai-* JUnit5、core/app JUnit4/vintage、build-logic）。
- 实机：用 `android-ui-test` 技能按文本定位验证 UI（不手写坐标）；用 `local-mock-ai-test` 验证 AI 工具链端到端；`adb logcat` 取证（项目规则：功能验收以日志触发为准）。
- 每次编译后 `./gradlew --stop`（项目规则）。

### 4.4 开发环境（flox 评估与结论）

#### 4.4.1 事实对比

| 维度 | CoGo（flox） | ACS（现状） |
|---|---|---|
| 宿主 | macOS / Linux（`systems` 列表无 Windows） | Windows 11 |
| JDK | `flox` 安装 `jdk21` | `JAVA_HOME=C:/Users/70641/.gradle/jdks/eclipse_adoptium-21-amd64-windows.2` |
| Android SDK | 激活钩子 `sdkmanager` 安装 build-tools 36 / cmake 3.31.6 / platform android-36 / platform-tools / ndk 29 | 本机已装（`android-37.2`、build-tools 35.0.0）；CI 在 `asm_build.yml` 里 `sdkmanager` 安装 |
| 构建命令 | `flox activate -d flox/local -- ./gradlew …` | `JAVA_HOME=… ./gradlew … --offline`（Internet 受限时） |
| 钩子安装 | `flox/local` 激活钩子写 git hook 垫片 | 无钩子（§4.6 补 `scripts/install-git-hooks.sh/.bat`） |
| 根哨兵 | `.androidide_root` | `.androidide_root` 已存在 |

#### 4.4.2 结论与落地

【建议】**不引入 flox**，但吸收其三条做法：
1. **环境即文档**：在 `CLAUDE.md` 的「构建」节（已有）基础上补一个 `docs/DEVELOPMENT.md`（或 `docs/en/BUILD.md` 填内容），写清 Windows 本地（`JAVA_HOME`、`--offline`、`iconv`、`./gradlew --stop`、签名密钥、设备表）与 CI（`asm_build.yml`）两套命令；`CLAUDE.md` 指向它，避免两处漂移。
2. **钩子安装脚本**：`scripts/install-git-hooks.sh` + `scripts/install-git-hooks.bat`（写 `.git/hooks/pre-commit`、`pre-push` 垫片到仓库；Windows 用 `.bat` 或 Git Bash 均可），替代 CoGo 靠 flox 激活钩子安装的做法。
3. **长命令叙述规则**：把 CoGo `CLAUDE.md:21-25` 的「长命令先说明在跑什么 + 状态行 + 只后台只读命令 + `spotlessApply`/`git push` 不后台」抄进 ACS `CLAUDE.md` 的操作规则。

- **不做的**：不创建 `flox/` 目录；不把 `./gradlew` 包进 `flox activate`；不引入 Nix。
- 若未来有 Linux/macOS 贡献者，再按 CoGo 的 `flox/base` + `flox/local` 模板补一份（仅需 `systems` 加 `x86_64-linux` 等），属可选项。

### 4.5 文档与决策体系（ACS）

#### 4.5.1 目标文件树

```
ARCHITECTURE.md                      # 新建：架构单一事实源（ACS 版）
AGENTS.md                            # 新建：5 行指针 → CLAUDE.md
REVIEW.md                            # 新建：评审证据台账（ACS 版）
SECURITY.md                          # 新建：扫描器基线 + 漏洞类（ACS 版）
CONTRIBUTING.md                      # 新建或填 docs/zh-cn/CONTRIBUTING.md
EXPERIMENTS.md                       # 新建（§4.2.5）
docs/DEVELOPMENT.md                  # 新建：开发环境（§4.4）
docs/testing.md                      # 新建：测试约定（§4.3.3）
docs/adr/README.md                   # 新建：ADR 约定 + 索引
docs/adr/0001-...md …                # 新建：种子 ADR（见下）
docs/features/README.md              # 新建：特性规格模板
docs/process/learnings.md            # 新建：经验条目（从 CLAUDE.md 已写明的坑导出并双链）
```

#### 4.5.2 `ARCHITECTURE.md` 模板（ACS 版）

```markdown
# Architecture

> 读者：本仓库工程师。描述**当前实际**组织方式；目标模式显式标注。

## Overview
AndroidIDE-ACS：设备上的 Android IDE；applicationId `dev.acs.ide`，namespace 保持 `com.tom.rv2ide`
（与安装身份分离是刻意设计，见 ADR 0001）。Kotlin 多模块 + Gradle composite build（AGP 9.2.0 /
Kotlin 2.3.21 / Gradle 9.6.1）。

## 模块地图
- `core/app` 主 App（IDEApplication、AI Agent、构建服务、编辑器宿主）
- `core/ai-{tool-api,protocol,tool,agent}` 纯 JVM AI 工具循环（零 Android 依赖）
- `assistant/{app,engine,ui,termux}` 独立助手
- `editor/{api,impl,lexers,treesitter}` 编辑器
- `java/lsp`、`xml/lsp` 语言服务器；`tooling/*` Gradle Tooling API
- `termux/*` 内置终端；`proot/*`、`ubuntuservice/*` Ubuntu
- `composite-builds/build-logic` 构建约定；`composite-builds/build-deps`、`external` vendored
- `testing/*`（本专题新增）

## 核心数据流 / 状态管理
（如实写：AI Agent 工具循环、构建→安装→启动→读日志闭环、ConversationStore JSONL；
 新 UI 若走 Compose/ViewModel 则写 UDF 约定）

## 构建与发布
（详见 docs/DEVELOPMENT.md；双渠道 GitHub/Gitee；三源同步规则见 CLAUDE.md）

## 测试
（详见 docs/testing.md）

## 技术栈
（Kotlin/Java、无 Koin/Hilt、coroutines、EventBus、sora-editor、tree-sitter、Termux、proot…）
```

- 保持「**单一事实源**」：`CLAUDE.md` 只留操作规则并指向 `ARCHITECTURE.md`；不要在 `CLAUDE.md` 重复模块图。
- ACS 的 `docs/ai-agent-port/PROGRESS.md` 这类「进度锚点」保留在 `docs/<topic>/`，不并入 `ARCHITECTURE.md`。

#### 4.5.3 ADR 模板与种子

`docs/adr/README.md` 照抄 CoGo 约定（文件名 `NNNN-kebab-title.md`、状态生命周期 `Proposed → Accepted → Superseded by NNNN / Deprecated`、接受后不改、索引表）；**ACS 状态用 `Accepted` 优先**（CoGo 全 `Proposed` 是遗留，不要照抄）。

单篇模板：

```markdown
# NNNN. <决定标题>

- **Status:** Accepted
- **Date:** YYYY-MM-DD
- **Deciders:** ACS maintainers

## Context
<问题与约束；给源码/提交依据>

## Decision
<决定与组件清单>

## Consequences
**Positive**
- …
**Negative / costs**
- …

## Alternatives considered
- **<方案>** — 拒绝原因

## Related
- <链接到其它 ADR / 文档 / 源码路径>
```

【建议】种子 ADR（从 ACS 既有事实回填，retroactive）：
- `0001-retain-androidide-namespace.md`：namespace 保持 `com.tom.rv2ide`、安装身份 `dev.acs.ide`（源自 `CLAUDE.md` 与提交 `94ab0fed`）。
- `0002-multi-source-mirror-order.md`：`MirrorSources` 固定顺序（常规版 GitHub 直连 → 代理 → Gitee；CN 版 Gitee 优先；不按速度排序；后由 0009 调整为常规版 GitHub 直连 → Gitee → 代理；`CLAUDE.md:276-286`）。
- `0003-jsonl-conversation-store.md`：`ConversationStore` 用 JSONL 而非 SQLite/Room（`CLAUDE.md:409`）。
- `0004-release-three-source-sync.md`：组件源三源同步 + 95MB 分卷 + 资产名不变（`CLAUDE.md:272-322`）。
- `0005-logwire-compile-sdk-pin.md`：`external/logwire` 钉 compileSdk 36 / languageVersion 2.1（`CLAUDE.md`）。
- `0006-strictmode-whitelist-engine.md`：本专题 §4.1 落地后回填（Status `Accepted`）。
- `0007-experiment-file-flags.md`：本专题 §4.2 落地后回填。

#### 4.5.4 其他文档适配

- `REVIEW.md`：照 CoGo 的「证据台账 + 60 秒清单 + 分区」结构，但**分区按 ACS 实际**裁剪：异常/泄漏/线程与 StrictMode/安全（含签名密钥、镜像源、终端与 proot、AI shell 工具）/测试与覆盖/可观测/代码质量/无障碍与 2x 字体/架构对齐/实验开关/插件影响（等 01 落地）。删掉 GlitchTip、LeakCanary、Koin 等 CoGo 专有名词或改成 ACS 对应物。
- `SECURITY.md`：保留「冻结基线、只对第三方 suppression、不得为自己代码扩白名单」政策（`SECURITY.md:5-11` 的思想），漏洞类条目改为 ACS 实际攻击面（AI 工具 shell、模板/zip 解压、本地 Web 服务、SSH/Keystore、镜像源下载、插件将来时）。删除 Sonar/Snyk/Semgrep 账户细节，保留本地 `/security-review` 建议。
- `docs/process/learnings.md`：把 ACS `CLAUDE.md` 里的「已知陷阱」抽成条目（每条：反直觉事实 + 证据 + 链接），`CLAUDE.md` 保留摘要并指向；**不**照抄 CoGo 的 Jira/Stacked PR 条目。
- `docs/features/README.md`：模板含 `Ticket`（GitHub issue 或内部文档）、`Status`、`Modules`、`Vocabulary`、`Scope (In/Out)`、`Requirements (R1…)`、`Related ADR`；ACS 可先为 AI Agent 工具循环、Ubuntu proot、MCU 烧录等各写一篇（可选）。
- `AGENTS.md`：5 行指针（内容只在 `CLAUDE.md`）。
- `docs/en|zh-cn/*` 空文件：**要么填内容要么删除**（建议删 `BUILD.md`/`CONTRIBUTING.md` 占位，把内容并入根 `CONTRIBUTING.md` 与 `docs/DEVELOPMENT.md`，避免 0 字节文件误导）。
- `CONTRIBUTING.md`：ACS 分支模型（`dev` 为集成分支，`main` 仅发布）、提交规范（已有 `.commitlintrc.js`，补 commit-msg 钩子）、PR 描述模板、开发环境链接。

### 4.6 其他工程化（ACS）

#### 4.6.1 Spotless（适配版，不照搬 tabs）

**冲突事实**：CoGo 用 tabs + LF；ACS Kotlin 是 2 空格 + LF，Java 是 CRLF（`AgentOrchestrator.java` 每行 `^M$`）。【建议】分两步、默认只做 Kotlin：

1. **阶段 5a（推荐先做）**：只对 Kotlin 与 `*.gradle.kts` 启用 Spotless + ktlint，配置 `indentWithSpaces(2)`，`ratchetFrom = "origin/dev"`，`lineEndings = LineEnding.UNIX`（Kotlin 本来就是 LF，无重排风险）；targets：`**/src/*/java/**/*.kt`、`**/src/*/kotlin/**/*.kt`、`**/*.gradle.kts`；`excludes`：`composite-builds/**`、`external/**`、`termux/**`、`proot/**`、`sandbox/**`、`apk-staging*/**`、`apt/**`、`build/**`（用 `layout.buildDirectory` 相对路径列表，**不要用 `**/build`**——ACS 也有名为 `build` 的源码包）、`**/.gradle`、`**/.kotlin`、`**/.git`。
2. **阶段 5b（可选）**：Java 用 Eclipse formatter（`spotless.eclipse-java.xml` 从 CoGo 拷贝，配置 2 空格缩进、保留 CRLF 或先统一为 LF 再单独 `style:` 提交）；XML 用 Eclipse WTP（同样要排除 `res/values*/strings.xml` 与模板夹具）。
- 根 `build.gradle.kts` 的 `plugins` 块加 `alias(libs.plugins.spotless)`；`.editorconfig` 新增（`indent_size = 2`、`ktlint_function_naming_ignore_when_annotated_with = Composable` 等，按 ACS 实际）。
- 不做：不 `leadingSpacesToTabs()`；不做全仓一次性重排；不把 vendored 目录纳入。
- 成本：首次接入后所有被改动文件会被 ktlint 整文件格式化（ratchet 文件级）——在 `docs/DEVELOPMENT.md` 写明「先单独提交 `style:` 重排」。

#### 4.6.2 Git 钩子

【建议】`.githooks/` 照搬 CoGo 的「调度器 + 按名目录」结构（`hook` 脚本可直接复用），内容适配：

- `pre-commit/0001-validate-branch-names`：ACS 没有 `ADFA-` 工单；**改为**可选检查：拒绝直接 push 到 `main`（或在 `pre-push` 里检查），允许 `dev` 与任意特性分支；若用户想保留 commitlint 约定，可在 `commit-msg` 钩子调用 `npx commitlint --edit "$1"`（`.commitlintrc.js` 已在仓库）。
- `pre-push/0001-run-spotless`：去掉 flox 分支（只调 `./gradlew spotlessCheck`，失败自动 `spotlessApply` 并阻止 push），Windows 下用 `gradlew.bat` 或 Git Bash 的 `./gradlew`。
- `pre-push/0002-architecture-review-nudge`：可选，改成指向 `REVIEW.md`；第一方源码过滤规则改为 ACS 的 vendored 列表（`composite-builds/build-deps`、`external/`、`termux/`、`proot/`、`sandbox/`）。
- 安装：`scripts/install-git-hooks.sh`（Git Bash）与 `scripts/install-git-hooks.bat`（Windows cmd，可调用 `sh` 或直接 `xcopy`）；写 `# -- ACS_GIT_HOOK` 垫片到 `git rev-parse --git-common-dir`/hooks。
- 注意：`core.autocrlf` 下钩子脚本本身要 LF（`.gitattributes` 已钉 `*.sh`）。

#### 4.6.3 build-logic 自测

【建议】在 `composite-builds/build-logic/plugins/build.gradle.kts` 与 `common/build.gradle.kts` 加 `testImplementation(libs.tests.junit)`（+ `tests-google-truth`），先在 `common` 写 1–2 个纯函数测试（如 `VersionUtils`/`ModuleUrlNames` 的解析），确保 `:build-logic:plugins:test` 不是空跑；CI 的 checks workflow 加该任务 + 零测试守卫。成本低（CoGo 已有 5 个测试可参考）。

#### 4.6.4 CI 扩展与「检查门禁」

- 新增 `checks.yml`（§4.3.4）：单测 + build-logic 测试 +（阶段 5 起）`spotlessCheck`；`asm_build.yml` 不动。
- 不移植：`analyze.yml`（Sonar 账户）、`instrumentation-test.yml`（Firebase）、`lint-branch-name.yml`（Jira 工单前缀）、`gh2jira`/`jira-advance-to-qa`、`crowdin*`、`release-*`（ACS 有自己的发布脚本 `tools/publish-release.ps1` 与 `asm_build.yml`）、`signing-fingerprint.yml`（ACS 的签名文档在 `CLAUDE.md`）、`CODEOWNERS`（单人维护；可选只为 `apt/**`、`composite-builds/**` 加保护）。
- 保留 ACS 自己的 `.commitlintrc.js`、`.mailmap`、`.gitattributes`（不改 LF 策略）、`tools/*` 发布脚本。

---

## 5. 分阶段实施计划

> 原则：每阶段结束都是一个**可运行闭环**（有代码 + 有测试 + 有验收证据）；禁止「先搭架子、回头补」。阶段 1 先行，其余可并行；依赖关系见末尾。

### 阶段 1 — 测试基座与 CI 检查闭环

**范围**
- 新增 `testing/common`、`testing/unit`（先建这两个；`testing/android`/`tooling`/`lsp` 放阶段 6）。
- 根 `build.gradle.kts` 的 `Test` 配置（堆 1g、10 分钟超时、`--add-opens`、OOM 退出与堆转储路径）。
- `core/app`、`core/common` 加 `useJUnitPlatform()` + jupiter + vintage + Truth/MockK/Robolectric 依赖。
- 版本目录补 `tests-junit-vintageEngine`。
- 新增 `.github/workflows/checks.yml`（单测 + build-logic 测试 + 零测试守卫）。
- 新增 `docs/testing.md`。
- `build-logic` 补 1–2 个测试。

**完成态**
- `./gradlew :core:ai-tool-api:test :core:ai-protocol:test :core:ai-tool:test :core:ai-agent:test :assistant:engine:test :tooling:impl:test :core:common:testDebugUnitTest :core:app:testDebugUnitTest :build-logic:plugins:test` 在本地与 CI 全绿（或明确列出并修复既有失败）。
- PR 上 `checks.yml` 自动运行并给出可读失败任务名。
- `docs/testing.md` 存在且与配置一致。

**禁止半成品清单**
- [ ] 不允许「只加模块不加 CI」或「只加 CI 但依赖缺失/跑空」。
- [ ] 不允许把 `:core:app:testDebugUnitTest` 从 CI 里静默排除而不写原因。
- [ ] 不允许引入 Robolectric 后不配 `isIncludeAndroidResources`/`--add-opens` 导致测试在每个环境行为不同。
- [ ] 不允许改动 `asm_build.yml` 的发布逻辑。

**依赖**：无。

### 阶段 2 — Experiment 开关闭环

**范围**
- `core/common/.../utils/Experiment.kt`、`FeatureFlags.kt`（含 `flagFileResolver`/`resetForTest`/`initialize`/`refresh`）。
- `IDEApplication.onCreate` 启动初始化；`MainActivity.kt:235` 标题点 + 实验列表弹窗。
- `EXPERIMENTS.md`；`.github/workflows/stale-experiments.yml`。
- `ExperimentsTest`、`FeatureFlagsTest`（使用阶段 1 的 JUnit Platform/Truth）。
- 01 专题的 `IdeFeatureFlagService` 实现改为读 `Experiments.enabled`（若 01 尚未落地，先在 07b 留接口注释，不建空实现）。

**完成态**
- 实机：`adb shell touch /storage/emulated/0/Download/AndroidIDE-ACS.exp` + force-stop + 冷启 → 标题出现尾点、点击列出实验；删除 + force-stop → 恢复；`adb logcat` 可见开关日志（项目规则：以日志触发为准）。
- 单测：有/无旗标、闩锁、失败重试、refresh 替换快照全绿。
- `stale-experiments.yml` 手动 `workflow_dispatch` 跑通（无 closed issue 时输出 "No stale experiments."）。

**禁止半成品清单**
- [ ] 不允许直接读 `FeatureFlags.isExperimentsEnabled`（必须是 `internal`）绕过 `Experiments.isOn`。
- [ ] 不允许 `Experiment` 条目没有 `tracking` 工单号（或有条目但夜间报告不认）。
- [ ] 不允许只做枚举不做可见性（标题点/列表）或只做可见性不做清理 CI。
- [ ] 不允许把旗标文件命名成 `CodeOnTheGo.exp`（与 CoGo/旧版共存冲突）。

**依赖**：阶段 1（测试基座）。

### 阶段 3 — StrictMode 白名单引擎

**范围**
- 移植 `strictmode/` 8 个源文件（去 `ViolationListener`），保留 GPL 头 + 出处。
- 规则集：仅 vendor/框架（MIUI/MTK/Oplus 等），**不含** CoGo 的两条自家规则。
- `IDEApplication.kt:243-248` 替换为 `StrictModeManager.install(StrictModeConfig(...))`（debug + reprieve=true，pardon 旗标可关）。
- 测试：5 个类放 `core/app/src/androidTest/kotlin/com/tom/rv2ide/app/strictmode/`；`WhitelistEngineTest` 的 `StrictModeManager.install` 用 `runBlocking`。
- ADR `0006-strictmode-whitelist-engine.md`（Status Accepted）。

**完成态**
- debug 构建下，一个已知 vendor 违规（用测试栈/真实触发）走 `Allow(reason)` 并在 logcat 打出 `StrictMode violation '…' allowed because: …`；非白名单违规走 `Log` 不崩溃（reprieve=true）。
- 单测 `WhitelistEngineTest`/`WhitelistRulesTest`/`FrameMatcherTest`/`StackMatcherTest` 全绿。
- `ACS.a2s2` 存在时 StrictMode 完全不安装（pardon）。
- `REVIEW.md` §3 写明「白名单只放 vendor/框架，自家违规必须修」。

**禁止半成品清单**
- [ ] 不允许把 CoGo 的自家规则（`IJdkDistributionProvider`/`OnboardingActivity`）抄进白名单。
- [ ] 不允许未验证就默认 `isReprieveEnabled=false`（crash）——先 log 观察，基线干净后再单独开 crash 开关。
- [ ] 不允许「只装引擎不加规则/只加规则不装」——两者同时交付。
- [ ] 不允许把 `ViolationListener` 的 `TODO()` 一起搬来。

**依赖**：阶段 1（测试）；阶段 2（pardon 旗标，可选——若阶段 2 未做，先硬编码 `enabled = BuildConfig.DEBUG`）。

### 阶段 4 — 文档与决策体系

**范围**
- `ARCHITECTURE.md`、`AGENTS.md`、`docs/adr/README.md` + 5–7 篇种子 ADR、`docs/features/README.md`、`docs/process/learnings.md`。
- `REVIEW.md`、`SECURITY.md`（ACS 版）。
- `CONTRIBUTING.md`、`docs/DEVELOPMENT.md`；清理 `docs/en|zh-cn` 0 字节占位。
- `CLAUDE.md` 加「文档同步」规则 + 指向新文档。

**完成态**
- 新读者从 `CLAUDE.md` → `ARCHITECTURE.md` → `docs/adr/` → `docs/testing.md` 能走通；ADR 索引与文件一一对应且状态字段合法。
- `REVIEW.md`/`SECURITY.md` 不含 CoGo 专有服务名（Jira/GlitchTip 等），且与 ACS 实际（镜像源、签名、AI 工具）一致。

**禁止半成品清单**
- [ ] 不允许 `ARCHITECTURE.md` 只有标题/目录（每节必须有实际内容）。
- [ ] 不允许 ADR 状态全 `Proposed`（种子决策应 `Accepted`）。
- [ ] 不允许文档描述与源码矛盾（如写「有 CI 测试」但 checks.yml 未落地——阶段 4 前先确认阶段 1 已完成）。
- [ ] 不允许保留 0 字节 `docs/en|zh-cn` 占位。

**依赖**：阶段 1–3 的成果用于回填（ADR 0006/0007）；本身可先开工。

### 阶段 5 — 格式与钩子

**范围**
- Spotless（阶段 5a：Kotlin + Gradle ktlint，2 空格，`ratchetFrom=origin/dev`，排除 vendored/build/apt）；`.editorconfig`。
- `.githooks/hook` + `pre-push/0001-run-spotless` + 可选 `pre-commit` 分支检查；`scripts/install-git-hooks.{sh,bat}`。
- `checks.yml` 加 `spotlessCheck`（与编译任务同调用，`--continue`，区分失败原因）。
- ADR：`0008-spotless-ratchet-kotlin-first.md`（说明为何不照搬 tabs/Java CRLF）。

**完成态**
- 干净树上 `./gradlew spotlessCheck` 通过；故意改坏格式 → 本地 `spotlessApply` 修复、CI `spotlessCheck` 失败且报错指向 `spotlessApply`。
- 安装脚本在 Windows Git Bash 与 cmd 下都能装上钩子；`git push` 时自动检查。

**禁止半成品清单**
- [ ] 不允许照搬 `leadingSpacesToTabs()` 把 ACS 的 2 空格 Kotlin 全量重排。
- [ ] 不允许把 `composite-builds/build-deps`、`external/`、`termux/`、`apt/**` 纳入格式化。
- [ ] 不允许用 `**/build` 作为排除（会误伤名为 `build` 的源码包）。
- [ ] 不允许只加 Spotless 不加 CI 门禁。

**依赖**：阶段 1（checks.yml）。

### 阶段 6 — 扩展测试设施（可选，按需）

**范围**
- `testing/android`（含 `TestInstrumentationRunner`、`uiAutomatorUtils` 等，适配 `dev.acs.ide` 启动包名）、`testing/tooling`、`testing/lsp`、`testing/resources`。
- 1 个示例 androidTest 与 `core/app` 的 `testInstrumentationRunner` 接线。
- 可选 `workflow_dispatch` 的 self-hosted 设备测试 workflow（不强制；本地用 `android-ui-test` 技能）。
- `testing/tooling` 的 `ToolingApiTestLauncher` 适配 ACS `tooling/impl` 的 `tooling-api-all.jar` 路径与 `IToolingApiServer` 包名。

**完成态**
- 至少一个 Espresso/UiAutomator 测试在真机（黑鲨 `9c18cb30`）通过：`adb shell am instrument -w …` 或 Gradle `connectedDebugAndroidTest`（若 AGP 9 下可用，【未验证】）。
- `LSPTest` 子类可跑通一个 Java LSP 用例；`ToolingApiTestLauncher` 能起子进程完成一次 `initialize`。

**禁止半成品清单**
- [ ] 不允许 `launchAndroidIDE` 用 `com.tom.rv2ide` 当包名启动（必须是 `dev.acs.ide`）。
- [ ] 不允许把 Firebase Test Lab / Test Orchestrator 作为硬依赖（ACS 无对应账号；Orchestrator 在 CoGo 也是注释态）。
- [ ] 不允许把设备测试塞进 PR checks（保持本地/手动）。

**依赖**：阶段 1；与阶段 2–5 无强依赖。

### 阶段 7 — flox 决策（不实施，仅文档）

**范围**：`docs/DEVELOPMENT.md` 写明「不引入 flox 的理由 + 若引入 Linux 贡献者的做法」；不创建 `flox/` 目录。

**完成态**：文档存在且理由与源码事实（`systems` 列表无 Windows）一致。

**依赖**：阶段 4。

### 阶段依赖图

```
阶段 1 (测试基座+CI)
   ├──> 阶段 2 (Experiment) ──> 阶段 3 (StrictMode, 可选依赖 pardon 旗标)
   ├──> 阶段 5 (Spotless+钩子, 依赖 checks.yml)
   ├──> 阶段 6 (扩展测试设施, 可选)
   └──> 阶段 4 (文档/ADR, 可先开工, 回填 2/3)
                 └──> 阶段 7 (flox 决策文档)
```

---

## 6. 测试与验收标准

### 6.1 单元测试

| 子系统 | 测试类 | 断言要点 |
|---|---|---|
| StrictMode | `WhitelistEngineTest`（Allow/Crash/真实 Oplus 栈）、`WhitelistRulesTest`（每条规则一条用例）、`FrameMatcherTest`、`StackMatcherTest` | `Decision.Allow.reason` 包含关键字；未命中 + reprieve=false → `Crash`；未命中 + reprieve=true → `Log`；`Adjacent`/`InOrder`/`AdjacentInOrder` 边界（帧不足、乱序、不相邻） |
| Experiment | `ExperimentsTest`、`FeatureFlagsTest` | 有/无 `AndroidIDE-ACS.exp` 时 `enabled` 与每个 `isOn`；`initialize` 只读一次；失败不闩锁；`refresh` 替换快照；`tracking` 匹配 `^#[0-9]+$` |
| 测试基座 | `CIOnlyTestRule` 示例测试 | 非 CI 环境跳过、CI 环境执行 |
| build-logic | `VersionUtilsTest`/`ModuleUrlNamesTest` 等 | 纯函数解析 |

运行命令（ACS）：

```bash
JAVA_HOME="C:/Users/70641/.gradle/jdks/eclipse_adoptium-21-amd64-windows.2" \
  ./gradlew :core:ai-tool-api:test :core:ai-protocol:test :core:ai-tool:test :core:ai-agent:test \
            :assistant:engine:test :tooling:impl:test :core:common:testDebugUnitTest \
            :core:app:testDebugUnitTest :build-logic:plugins:test --offline
```

（中文 Windows 下加 `| iconv -f GBK -t UTF-8 -c`。）

### 6.2 真机 / 日志验收（黑鲨 `9c18cb30`，Android 10 / SDK 29）

| 验收项 | 步骤 | 证据 |
|---|---|---|
| Experiment 开 | `adb shell touch /storage/emulated/0/Download/AndroidIDE-ACS.exp` → force-stop → 冷启 → 用 `android-ui-test` 技能打开实验列表 | 标题尾点；列表显示全部 `Experiment.entries`；logcat 有旗标加载日志 |
| Experiment 关 | `adb shell rm -f …exp` → force-stop → 冷启 | 标题无尾点；点标题不弹实验列表 |
| StrictMode 白名单 | debug 构建触发已知 vendor 路径（或按测试栈构造） | logcat `StrictMode violation '…' allowed because: …` |
| StrictMode 非白名单 | 触发非白名单违规 | logcat `StrictMode violation detected`，**不崩溃**（reprieve=true） |
| StrictMode pardon | `touch …a2s2` → force-stop → 冷启 | StrictMode 不安装（无相关 log） |
| 单测 + CI | 提交 PR 到 `dev` | `checks.yml` 绿；故意改坏一个断言 → 失败并指出任务名 |
| Spotless | 故意改坏 Kotlin 缩进 | 本地 `spotlessApply` 修复；CI `spotlessCheck` 失败提示 |

> 项目规则：**功能验收以日志触发为准**；UI 用 `android-ui-test`（uiautomator2）按文本定位，不猜坐标；`send_keys` 后恢复输入法；每次编译后 `./gradlew --stop`。

### 6.3 验收总表（阶段 → 可验证结果）

| 阶段 | 验收命令/证据 | 通过标准 |
|---|---|---|
| 1 | `checks.yml` 运行 + 本地同命令 | 全绿；零测试守卫生效 |
| 2 | 实机开/关 + 单测 + workflow_dispatch | 见 6.2 |
| 3 | 单测 + logcat | 见 6.2 |
| 4 | 文件审阅 + 链接检查 | 文档与源码一致、无 0 字节占位 |
| 5 | `spotlessCheck` + 钩子 | 见 6.2 |
| 6 | 真机 instrumented | 至少 1 个用例通过 |

---

## 7. 风险、取舍与未决问题

1. **StrictMode 真机噪声**：CoGo 的 vendor 规则来自其用户群（MIUI/MTK/Oplus/Firebase）；ACS 用户 ROM 分布不同，非白名单违规会大量 `log`（reprieve=true 不崩）。【取舍】先 log 观察一个版本，按日志补 vendor 规则；**不要**为了消 log 把自家代码加白名单。
2. **`isReprieveEnabled=true` 是 CoGo 的实际默认**（`DeviceProtectedApplicationLoader.kt:84`）：政策上「自家必须修」但运行时并不 crash。ACS 若要强制，需等基线干净后把安装处改为读旗标并默认 `false`（阶段 3 之后的单独决策，写 ADR）。
3. **存储权限**：`Environment.getExternalStoragePublicDirectory` 读旗标依赖存储权限；ACS `targetSdk=28` 下可用，但 Android 10 设备若未授权 `READ_EXTERNAL_STORAGE` 会读不到（`ExperimentsFlagHelper` 的断言提示即此）。【未决】是否在首次启动申请权限，还是仅 debug/开发者模式启用。
4. **Experiment 的工单体系**：CoGo 用 Jira；ACS 用 GitHub Issue（`#<n>`）。若仓库 issue 关闭权限/私有化，nightly 报告会退化——保留 `workflow_dispatch` 手动跑即可。
5. **Spotless 与 ACS 风格冲突**：ACS Kotlin 2 空格、Java CRLF；CoGo 是 tabs+LF。照搬会造成全仓重排（`ratchetFrom` 是文件级）。【取舍】只做 ktlint（2 空格、Kotlin/Gradle），Java/XML 暂缓；若将来统一 LF，需要单独的 `style:` 大提交（ADR 记录）。
6. **AGP 9.2 + JUnit Platform + Robolectric/JUnit vintage 的兼容性**：ACS 目前 `core/app` 只有 JUnit4；开启 `useJUnitPlatform()` 后旧测试需 `vintageEngine` 在 runtime classpath（版本目录需补条目）。【未验证】需在阶段 1 实跑确认；CoGo 用 AGP 9.3.1 已跑通（`app/build.gradle.kts:123-136,478-493`），ACS AGP 9.2.0 相近。
7. **Test retry 掩盖 flake**：ACS 全局 `test-retry`（`maxRetries=2`，`failOnPassedAfterRetry=false`）会把偶发失败当通过；CoGo 没有这个插件。保留但要求 PR 说明重试情况，或后续评估收紧。
8. **CI 成本**：ACS 公开仓库 Actions 免费额度充足，但 `:core:app:testDebugUnitTest` 会拉起 Android 测试任务（Robolectric/资源），耗时较长；先只跑纯 JVM 模块 + build-logic，`core/app` 单独评估耗时后再决定是否进 PR 门禁。
9. **flox 不适用于 Windows**：结论明确不引入；若未来有 Linux/macOS 贡献者，再补 `flox/` 清单（`systems` 加 `x86_64-linux` 等），不影响现有流程。
10. **文档维护**：单人维护，`ARCHITECTURE.md` + ADR + `REVIEW.md` 是额外负担；先写种子（5–7 篇 ADR），后续只在「改架构/跨模块决策」时新增；`docs/process/learnings.md` 从 `CLAUDE.md` 已知陷阱导出后保持双链，避免两份漂移。
11. **CoGo 既有债务不要照抄**：`ViolationListener.kt` 是 `TODO()`；白名单含 2 条自家规则；ADR 状态全是 `Proposed`；`Test Orchestrator` 被注释；`E2E_TESTING_REPORT.md` 是历史文档。移植时逐条纠正。
12. **未决问题**：
    - 是否在 `core/app` 启用 `androidTest` 源集并在 CI 跑（或继续只靠本地 `android-ui-test`）？
    - `testing/tooling` 的 `tooling-api-all.jar` 在 ACS `tooling/impl` 中的确切产物名与路径（需阶段 6 核实）？
    - 是否把 `core/app` 的 120 个 JUnit4 测试迁到 JUnit5（建议不迁，只加 vintage 兼容）？
    - 是否给 `Experimental` 旧包（`depsupdater`/`m3icons`）加 `Experiment` 门禁（建议先不加，保持现状）。
    - 是否引入 `CODEOWNERS` 保护 `apt/**`/`composite-builds/**`（可选）。

---

## 8. 源码索引

### 8.1 CoGo（`CodeOnTheGo/`）

**StrictMode 白名单引擎**
- `app/src/main/java/org/appdevforall/codeonthego/app/strictmode/StrictModeManager.kt:13-65`
- `app/src/main/java/org/appdevforall/codeonthego/app/strictmode/StrictModeConfig.kt:15-25`
- `app/src/main/java/org/appdevforall/codeonthego/app/strictmode/WhitelistBuilder.kt:13-124`
- `app/src/main/java/org/appdevforall/codeonthego/app/strictmode/WhitelistEngine.kt:13-356`（规则集 `:51-335`，evaluate `:340-355`）
- `app/src/main/java/org/appdevforall/codeonthego/app/strictmode/FrameMatcher.kt:6-64`
- `app/src/main/java/org/appdevforall/codeonthego/app/strictmode/StackMatcher.kt:8-140`
- `app/src/main/java/org/appdevforall/codeonthego/app/strictmode/ViolationDispatcher.kt:13-69`
- `app/src/main/java/org/appdevforall/codeonthego/app/strictmode/ViolationHandler.kt:11-48`
- `app/src/main/java/org/appdevforall/codeonthego/app/strictmode/ViolationListener.kt:9-19`（未用）
- `app/src/main/java/org/appdevforall/codeonthego/app/DeviceProtectedApplicationLoader.kt:76-85`（FeatureFlags.initialize + StrictModeManager.install）
- `app/src/androidTest/kotlin/org/appdevforall/codeonthego/app/strictmode/{WhitelistEngineTest,WhitelistRulesTest,FrameMatcherTest,StackMatcherTest,Utils}.kt`
- `docs/adr/0007-strictmode-whitelist-engine.md:1-40`
- `REVIEW.md:78`（§3）、`SECURITY.md:5-11`

**Experiment 开关体系**
- `common/src/main/java/org/appdevforall/codeonthego/utils/Experiment.kt:11-36`
- `common/src/main/java/org/appdevforall/codeonthego/utils/FeatureFlags.kt:12-28,30-186`
- `common/src/test/java/org/appdevforall/codeonthego/utils/ExperimentsTest.kt:13-56`、`FeatureFlagsTest.kt`
- `app/src/main/java/org/appdevforall/codeonthego/activities/MainActivity.kt:239-242,311-315,509-521`
- `app/src/main/java/org/appdevforall/codeonthego/app/CredentialProtectedApplicationLoader.kt:125`
- `app/src/test/java/org/appdevforall/codeonthego/utils/FeatureFlagsTest.kt`
- `app/src/androidTest/kotlin/org/appdevforall/codeonthego/helper/ExperimentsFlagHelper.kt:15-45`
- `EXPERIMENTS.md:1-54`
- `.github/workflows/stale-experiments.yml:1-43`
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/services/IdeFeatureFlagService.kt:3-5`
- `plugin-manager/src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/services/IdeFeatureFlagServiceImpl.kt:6-8`
- `templates-impl/src/main/java/org/appdevforall/codeonthego/templates/impl/zip/ZipTemplateReader.kt:66`
- `app/src/androidTest/kotlin/org/appdevforall/codeonthego/QuickBuildFlagOffTest.kt:26,52-69`

**测试体系**
- `settings.gradle.kts:186-190`（testing 模块）
- `testing/common/build.gradle.kts:20-33`；`testing/common/.../CIOnlyTestRule.kt`、`NoOpStatement.kt`
- `testing/unit/build.gradle.kts:25-42`
- `testing/android/build.gradle.kts:25-51`；`testing/android/src/main/java/org/appdevforall/codeonthego/testing/android/{Activities,TestInstrumentationRunner,contextUtils,uiAutomatorUtils,uiDeviceUtils,uiObjectUtils}.kt`、`androidx/test/uiautomator/UiDeviceAccessor.java`
- `testing/lsp/build.gradle.kts:25-43`；`testing/lsp/.../LSPTest.kt`
- `testing/tooling/build.gradle.kts:20-39`；`testing/tooling/.../ToolingApiTestLauncher.kt`、`ToolingApiTestScope.kt`
- `app/build.gradle.kts:89`（OrderedTestSuite runner arg）、`:123-136`（testOptions）、`:478-493`（test deps；orchestrator 注释 `:492`）
- 根 `build.gradle.kts:86-150`（Test 全局配置）、`:362-…`（sonar）
- `ARCHITECTURE.md:242-257`（Testing Guidelines）
- `app/src/test/java/org/appdevforall/codeonthego/viewmodel/ApkInstallationViewModelReloadStatusTest.kt`（UDF 状态序列样例）
- `.github/workflows/debug.yml:144-297`（checks job）、`analyze.yml`、`instrumentation-test.yml:8-10,32,…`
- `E2E_TESTING_REPORT.md`

**开发环境（flox）**
- `flox/base/.flox/env/manifest.toml:9-16,31-108,120-…`
- `flox/local/.flox/env/manifest.toml:17-…,40-…,105-…,114-…`
- `CLAUDE.md:9-26`（Build & test）、`:27-50`（ABI flavors / Emulator）

**文档与决策**
- `ARCHITECTURE.md`（全篇，章节见 §2.5.1）
- `docs/adr/README.md:1-40`；`docs/adr/0001…0019-*.md`
- `docs/features/*.md`（6 篇）
- `docs/process/learnings.md`、`retrospective.md`、`build-ci-glossary.md`
- `docs/PLUGIN_AUTHORING.md`、`docs/plugin-api.md`、`docs/PLUGIN_API_CHANGELOG.md`
- `CLAUDE.md`（全篇）、`AGENTS.md:1-5`
- `REVIEW.md`（§1–§14）、`SECURITY.md:1-…`
- `CONTRIBUTING.md`、`CODEOWNERS`

**其他工程化**
- 根 `build.gradle.kts:152-343`（spotless）、`:43-60`（plugins）
- `.githooks/hook`、`.githooks/pre-commit/0001-validate-branch-names`、`.githooks/pre-push/0001-run-spotless`、`.githooks/pre-push/0002-architecture-review-nudge`
- `composite-builds/build-logic/settings.gradle.kts`、`plugins/build.gradle.kts:20-110`、`plugins/src/main/java/com/itsaky/androidide/plugins/**`、`plugins/src/test/**`、`common/src/test/**`
- `.github/workflows/*.yml`（21 个；见 §2.6.4）
- `CONTRIBUTING.md`、`renovate.json`、`crowdin.yml`、`scripts/`、`.github/ISSUE_TEMPLATE/`

### 8.2 ACS（`android-acs/`）

**StrictMode 现状**
- `core/app/src/main/java/com/tom/rv2ide/app/IDEApplication.kt:23`（import）、`:80`（class）、`:177`（onCreate）、`:243-248`（debug VmPolicy penaltyLog）

**Experiment 现状**
- `core/app/src/main/java/com/tom/rv2ide/experimental/depsupdater/*.kt`（被 `core/app/src/main/java/com/tom/rv2ide/activities/editor/BaseEditorActivity.kt:135,191,902` 调用）
- `core/app/src/main/java/com/tom/rv2ide/experimental/assetstudio/m3icons/*`（被 `core/app/src/main/java/com/tom/rv2ide/activities/ActivityM3Icons.kt:18` 调用）
- `core/app/src/main/java/com/tom/rv2ide/preferences/*`（偏好体系）
- `core/app/src/main/java/com/tom/rv2ide/activities/MainActivity.kt:235`（标题）、`:311-315`（对话框样式参考）
- `core/app/src/main/res/values/strings.xml:21`（`app_name`）
- `docs/experiments/twoyi-2026-12.md`（归档）

**测试现状**
- `core/app/build.gradle.kts:195-199`（testOptions）、`:643-644`（junit + org.json）
- 根 `build.gradle.kts:105-125`（test-retry / dependency-analysis / doctor）
- `core/ai-tool-api/build.gradle.kts:32-35`、`core/ai-protocol/build.gradle.kts:34-37`、`core/ai-tool/build.gradle.kts:37-38,60-70`、`core/ai-agent/build.gradle.kts:55-80`（JUnit Platform + kover）
- `assistant/engine/build.gradle.kts:55`、`tooling/impl/build.gradle.kts:98`
- `core/app/src/test/java/com/tom/rv2ide/activities/AcsManifestSourceTest.kt`（JUnit4 样例）
- `core/app/src/test/java/com/tom/rv2ide/artificial/agent/*Test.java`（AI 单测群）
- `gradle/libs.versions.toml:215-236`（tests-* 条目）
- `java/lsp/build.gradle.kts:31`（androidTest assets 声明，无源码）
- `.claude/skills/android-ui-test`、`.claude/skills/local-mock-ai-test`
- `CLAUDE.md:106-158`（UI 测试/已知陷阱）、`:369`（563 条 AI 测试）

**开发环境 / 构建**
- `CLAUDE.md:171-183`（构建命令、JAVA_HOME、--offline、iconv、--stop）
- `CLAUDE.md:184-236`（签名、打包、apksigner）
- `CLAUDE.md:237-245`（设备表）
- `composite-builds/build-logic/common/src/main/java/com/tom/rv2ide/build/config/BuildConfig.kt`（`packageName`/`applicationId`/`compileSdk`）
- `gradle/libs.versions.toml:2-3,27-28`（agp 9.2.0 / kotlin 2.3.21）
- `.gitattributes`、`.commitlintrc.js`、`.androidide_root`

**文档**
- `CLAUDE.md`（全篇，22.8KB）
- `README.md`
- `docs/ai-agent-port/{PLAN,PROGRESS,DETAILS,P0-1-design}.md`
- `docs/ui-refresh/{PLAN,PROGRESS,ACCEPTANCE,TOKENS}.md`
- `docs/ticode-port/{INVENTORY,PROGRESS}.md`、`docs/assistant-standalone/PLAN.md`
- `docs/cross-platform-local-ios-windows.md`、`docs/namespace-rename-feasibility.md`
- `docs/en/{README,BUILD,CONTRIBUTING}.md`（0 字节）、`docs/zh-cn/{README,CONTRIBUTING}.md`（0 字节）
- `docs/cogo-port/00-overview.md`、`docs/cogo-port/09-ai-plugin-interfaces.md`

**CI / 构建**
- `.github/workflows/asm_build.yml`（全篇）
- `composite-builds/build-logic/{settings.gradle.kts,plugins/build.gradle.kts,common/build.gradle.kts}`（无测试）
- `settings.gradle.kts:23,118-190`（composite build 与模块列表）
- `tools/ai-diagnostics-device-test.sh`、`tools/ai-real-invoke-device-test.sh`（本地测试脚本）
