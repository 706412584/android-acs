# 0006. StrictMode 白名单引擎只豁免 vendor/框架违规，先 reprieve 后 crash

- **Status:** Accepted
- **Date:** 2026-12-17
- **Deciders:** ACS maintainers

## Context

ACS 在 debug 构建里只有一行 `StrictMode.setVmPolicy(...penaltyLog().detectAll())`，没有
`ThreadPolicy`、没有违规分类、也没有可审计的豁免清单。设备 ROM（MIUI / MediaTek / Oplus 等）
的 vendor/框架代码会在主线程做磁盘读写，产生大量应用无法修改的违规；若直接开
`penaltyDeath` 会把用户设备上的正常流程打崩，若直接关掉 StrictMode 又看不到自家代码的
主线程 I/O。

CoGo（`appdevforall/CodeOnTheGo`）已有一套白名单引擎：`StrictModeManager` 一次性安装
Thread/VmPolicy + `penaltyListener`，`ViolationDispatcher` 把违规交给 `WhitelistEngine`，
按 `FrameMatcher`/`StackMatcher` 规则匹配后 `Allow(reason)` / `Log` / `Crash`。但 CoGo 的规则集
里混入了两条自家规则（`IJdkDistributionProvider`、`OnboardingActivity`）与 ACS 不需要的
Firebase 规则。

## Decision

- 移植 CoGo 的 8 个源文件到 `core/app/src/main/java/com/tom/rv2ide/app/strictmode/`（保留
  GPL-3.0 版权头与 `Ported from CodeOnTheGo` 出处）：`StrictModeManager`、`StrictModeConfig`、
  `WhitelistBuilder`、`WhitelistEngine`、`FrameMatcher`、`StackMatcher`、
  `ViolationDispatcher`、`ViolationHandler`。**不移植** `ViolationListener`（CoGo 中为
  `TODO()` 死代码）。
- **白名单只放 vendor/框架规则**：MIUI `MultiLangHelper` / `AccessController` /
  `EpFrameworkFactory`、MediaTek `ScnModule` / `BoostFwk` / `AsyncDrawableCache`（读+写）、
  Oplus `UIFirst`，共 8 条。**不移植** Firebase 规则与 CoGo 自家规则；**自家违规必须修代码，
  不得加入白名单**（与 `SECURITY.md` 的「只对第三方 suppression」一致）。
- `StrictModeConfig` 的默认 reprieve 读 `com.tom.rv2ide.utils.FeatureFlags.isReprieveEnabled`；
  `IDEApplication` 的 `BuildConfig.DEBUG` 块异步调用 `StrictModeManager.install(...)`：
  - `enabled = !FeatureFlags.isPardonEnabled`（`AndroidIDE-ACS.a2s2` 存在时完全不安装）；
  - **阶段 3 固定 `isReprieveEnabled = true`**（未命中规则的违规只 `Log` 不崩溃）；待真机
    日志确认自家违规基线干净后，再单独决策改读 `FeatureFlags.isReprieveEnabled` 并启用 crash。
- 测试（`core/app/src/androidTest/kotlin/com/tom/rv2ide/app/strictmode/`）覆盖 matcher、
  引擎决策与全部 8 条 vendor 规则；每条规则用例标注「ACS 实测/依据：vendor/框架规则（CoGo 同源）」。

## Consequences

**Positive**
- 主线程磁盘 I/O 在 debug 构建中可见：白名单违规打 `StrictMode violation '…' allowed because: …`，
  非白名单违规打 `StrictMode violation detected`（reprieve 不崩溃）。
- 豁免范围可审计：每条规则有原因与栈帧断言，不能顺手把自家代码加进去。
- pardon 旗标可一键关闭 StrictMode，便于对比排查。

**Negative / costs**
- 真机 ROM 分布不同，未覆盖的 vendor 路径仍会产生 `Log` 噪声；只能按日志补 vendor 规则，
  不得为消日志豁免自家代码。
- `FeatureFlags` 初始化在后台线程，启动早期读取 `isPardonEnabled` 存在时序窗口（可能读到
  默认 false）；需要 pardon 生效时应保证旗标初始化先完成或 force-stop 后冷启。
- 引擎在 debug 构建增加一次 `detectAll()` 的 StrictMode 检测开销。

## Alternatives considered

- **继续只开 `penaltyLog().detectAll()`** — 无违规分类、无法区分 vendor 与自家代码，也无法
  在将来开启 crash 门禁；拒绝。
- **直接开 `penaltyDeath()`** — vendor 违规会让正常流程崩溃；拒绝。
- **照搬 CoGo 全部 12 条规则** — 含 Firebase（ACS 无依赖）与两条自家规则（违反政策）；拒绝。
- **散落的 `StrictMode.allowThreadDiskReads()` 包裹** — 无法审计、容易掩盖自家违规；拒绝。

## Related

- `core/app/src/main/java/com/tom/rv2ide/app/strictmode/`（引擎与规则集）
- `core/app/src/androidTest/kotlin/com/tom/rv2ide/app/strictmode/`（测试）
- `core/app/src/main/java/com/tom/rv2ide/app/IDEApplication.kt`（debug 安装点）
- `docs/cogo-port/07b-engineering-practices.md` §4.1 / §5 阶段 3
- `REVIEW.md` §3、`SECURITY.md`（只豁免第三方）
- `docs/adr/0007-experiment-file-flags.md`（`FeatureFlags` 旗标来源）
