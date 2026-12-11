# 源码 namespace 改名可行性调研（com.tom.rv2ide → dev.acs.ide）

> 2026-12-11 调研结论存档。背景：安装身份（applicationId）已改为 `dev.acs.ide`
> （提交 94ab0fed），源码 namespace 当时**刻意保留** `com.tom.rv2ide`。本文评估
> 是否/何时/如何把 namespace 也改掉，供下次实施直接使用。
> 状态：**未立项**。按 §5 推荐先做方案 A（常量解耦），全量改名等明确的
> 品牌/合规目标 + 下一个 major release。

## 1. 结论（先给）

**技术可行，但不建议现在全量改。** 真正成本不在挪 2,563 个源文件，而在四处隐藏耦合：

1. `composite-builds/build-deps/libs/` 下**被构建直接消费的预编译 jar**（`java-compiler.jar`、`jdk-compiler.jar`、`jdk-jdeps.jar`）——对应源码工程**不在构建里**（`build-deps/settings.gradle.kts:51-56` 只 include 5 个项目，提交 82aea1c6 换成了预编译 jar）；jar 内的 patched OpenJDK 类反向引用旧包名，不重打 jar 就去不掉。
2. Maven Central 上**不可变**的 `io.github.mohammed-baqer-null:rv2ide-gradle-plugin:1.0.0`：`GenerateInitScriptTask.kt:54,60` 生成的 init script 硬编码 `apply plugin: com.tom.rv2ide.gradle.AndroidIDEInitScriptPlugin`。改名须发布新 artifact；**发布链不在本仓库**（tools/publish-* 只发 APK/组件）。
3. 必须保留的旧字符串（见 §3b/§3c）：`KeystoreCipher` 的 key alias、`LegacyMigrator` 的旧包名——**禁止**全局替换。
4. Tooling API 用 `gsonType = javaClass.name` 做多态序列化（`ToolingApiLauncher.kt:187-190`）：IDE 与 Gradle 插件**必须同版本发布**，否则反序列化失败。

### 工作量

| 方案 | 人日 |
|---|---:|
| F. 第一方全量 + vendored jar 旧包岛屿 | **8–13** |
| G. 彻底全量（重建 jar + 重发插件） | **12–18** |

## 2. 改动面统计（实测，git ls-files -co --exclude-standard 口径）

| 指标 | 数值 |
|---|---:|
| 规范包路径 `*/com/tom/rv2ide/*` 下的 kt/java | **2,563** |
| `package com.tom.rv2ide...` 声明 | 2,564（含 `tools/vd/VdMain.java` 1 个不在规范路径） |
| `import com.tom.rv2ide...` | 7,773（测试 458） |
| 非 import/package 的 FQ 引用 | 1,797 |
| KDoc/Javadoc 链接 | 179 |
| 字符串字面量（生产 42 行 / 测试 19 行） | 61 行 / 65 处 |
| 三引号模板内包名 | 1（`GenerateInitScriptTask.kt:60`） |
| 需改动的源码根目录 | **71 个**（分属 56 个模块/子构建） |
| XML（layout 类名 / 资源路径文案 / manifest 注释） | 56 文件 / 73 行 |
| 构建脚本 .kts | 58 文件 / 96 行 |
| `BuildConfig.packageName` 引用 | 47 行（4 类职责，见 §4 方案 A） |
| 测试文件（含包名） | 300 文件 / 977 行 |
| proguard 规则 | 16 行（当前 minify 关闭未生效，启用即硬约束） |
| AIDL | 2 文件（`logging/logsender/.../ILogSender.aidl` 等，Binder descriptor 两端同步） |
| ANTLR 生成产物 | 56 个（删掉重新生成即可） |
| 唯一包名 | ~420 个 |
| 含旧包的二进制 | 6 jar + 1 AXML fixture（见 §3d） |

大模块分布：core/app 830、core/ai-tool 304、java/lsp 183、utilities/xml-inflater 130、
core/common 86、core/ai-agent 82、core/ai-protocol 79、editor/impl 77。

## 3. 风险联动

### a) Termux 前缀：不受影响 ✅

`/data/data/dev.acs.ide/files/usr` 由 `applicationId` 派生：
`BuildConfig.applicationId`（`BuildConfig.kt:31`）→ `BuildInfo.APPLICATION_ID`
（`utilities/build-info/build.gradle.kts:57`）→ `TermuxConstants.TERMUX_PACKAGE_NAME`
（`TermuxConstants.java:344`）。实测 merged_manifest `package="dev.acs.ide"`。
namespace 改名只需改 `TermuxConstants` 对 `BuildInfo` 的 1 处引用。

### b) 会话/数据兼容：基本无影响

会话 JSONL / diffs.jsonl / skill 都在 `filesDir/ai/`（applicationId 决定），
`FileDiffStore` 只存文件绝对路径不存类名 → **改名不破坏历史数据**。例外：

- `KeystoreCipher.kt:52` `ALIAS = "com.tom.rv2ide.ssh.secret.v1"`——Android Keystore
  key alias，**改了旧密文解不开**。必须保留或做旧 alias 读 + 新 alias 写的双读迁移；
- `LegacyMigrator.kt:55` `LEGACY_PACKAGE`——迁移来源标识，必须保留；
- `AxmlParserTest` + fixture `test-manifest.axml`（UTF-16 字符串池是真实旧 APK 的），
  文本替换改不了它，要么保留断言要么重新生成 fixture；
- WorkManager 存 `StatUploadWorker` 的 FQCN（`IDEApplication.kt:289-301`）：
  升级后首次调度可能告警一次，`ExistingPeriodicWorkPolicy.UPDATE` 会刷新，实机验证。

### c) 必须保留旧值的白名单（全局替换前先摘除）

| 位置 | 原因 |
|---|---|
| `KeystoreCipher.kt:52` alias | 旧密文兼容 |
| `LegacyMigrator.kt:55` | 迁移来源 |
| `core/ai-tool/src/test/resources/test-manifest.axml` + `AxmlParserTest.java:43` | 二进制 fixture |
| `whatsnew/*`、`docs/targetsdk-upgrade/`、`README.md:34,167` | 历史 release notes / 共存说明 |
| `tools/repack-package.sh`（DST_PKG_NAME 可覆盖后默认已是 dev.acs.ide） | 产出旧版包的场景经环境变量走 |

### d) vendored / 二进制

- 源码层：67 个半 vendored 文件（fuzzysearch 26 / java-compiler 17 / layoutlib-api 23 /
  desugaring-core 1）；`composite-builds/build-logic/*` 51 个是自研插件非 vendored。
- **二进制层（硬阻塞）**：

| jar | 旧包条目 | 被谁消费 |
|---|---:|---|
| `build-deps/libs/java-compiler.jar` | 41 | `build-deps/javac` → `java/javac-services:39`、`java/lsp:74` |
| `build-deps/libs/jdk-compiler.jar` | 9 | 同上（patched OpenJDK 类引用 `com.tom.rv2ide.zipfs2`/`javac.config`） |
| `build-deps/libs/jdk-jdeps.jar` | 3 | `java/lsp/build.gradle.kts:80` |
| `assets/vd/acs-vd.jar`（dex） | 1 | `VdController.java:238` `app_process / com.tom.rv2ide.vd.VdMain` |

fuzzysearch.jar / layoutlib-api.jar 依赖行被注释，未被消费。

### e) Git 历史 / CodeGraph

- 836 commits 中 603 个触及旧包路径；单文件包名行占比最高 33%，全部低于 Git 50%
  rename 阈值 → **rename 全部可识别**，`git log --follow` / blame 可用。
  前提：改名必须是**一个可编译的原子提交**（否则 bisect 断链）。
- CodeGraph（7094 文件 / 14.6 万节点 / 41.1 万边）无 rename 增量，**必须全量重建**
  （约 1–3 小时）。

### f) assistant/ 模块

36 个文件 / 92 import / 73 FQ 引用，纯机械；依赖只有 `core:ai-*`，无 R/资源耦合。
若只改 Android 模块则不受影响；若改 `core:ai-*` 需同步改。

## 4. 方案对比

| 方案 | 内容 | 人日 | 评价 |
|---|---|---:|---|
| **A. 常量解耦，不改名** | `BuildConfig.packageName` 拆成 `sourcePackage` / `gradlePluginIdPrefix` / `projectGroup` / namespace 用途，值保持现状 | **0.5–1** | **推荐先做**：以后局部改名不牵动 58 个 build 脚本，零行为变化 |
| B. 只改 GroupId/插件 ID | toml 14 坐标 + 插件 ID 消费者 | 1–2（+1–3 发布协调） | 不建议单独做：触发 bootstrap artifact / 已发布插件连锁 |
| C. 只改 AGP namespace | 30 个 namespace | 3–5 | **最差**：manifest 32 个 `.Xxx` 相对类名按 namespace 解析，类不搬则启动即 ClassNotFoundException；且要改 3,042 行非限定 `R.` |
| D. 只改 core/ai-* 四模块 | 488 文件 | 4–6 | 风险最低的局部改名，但一致性收益有限 |
| E. 只改 app+Android 模块 | ~2,075 文件 | 6–10 | 仍要处理 R/layout/proguard/KSP/init script，不彻底 |
| F. 第一方全量 + vendored 岛屿 | 全部第一方源码；保留 `com.tom.rv2ide.zipfs2`/`javac.config` 与 4 个 jar/vd | **8–13** | 代码整洁取向；APK 的 vendored 类仍含旧前缀 |
| G. 彻底全量 | F + 重建 3 个 jar + 重建 vd jar + 发布新 bootstrap 与 plugin artifact | **12–18** | 唯一满足「APK/源码无 com.tom.rv2ide」；外部发布链是最大不确定项 |

## 5. 推荐路径

**现在不改全量。** 理由：applicationId 已独立；用户可见的旧字符串其实是资源文案里的
硬编码 `/data/data/com.tom.rv2ide/...`（修它不需要改名）；仓库里还并存
`com.termux`、`com.assistant`、`com.tom.androidcodestudio`，改一个前缀得不到
「单一前缀」；全量改名的两个硬阻塞属于构建/发布工程，不是写代码。

**下一步**：先做方案 A + 持续清理真实旧身份残留（`.claude/skills` 两个技能文档、
`tools/ai-*.sh`、`core/resources` 的 25 个语言资源路径文案——见
`res/values*/strings.xml` 的 `idepref_customFont_summary` 与
`termux_shared_strings` 的 prefix 错误提示，应改运行时拼接）。

**若立项全量改名（F/G）**，操作顺序：

1. 基线冻结：tag、记录 merged_manifest/BuildInfo/APK 版本、生成 CodeGraph 基线；
2. 常量解耦（方案 A，独立提交，`./gradlew help` 验证）；
3. vendored 决策：G 需把 java-compiler/jdk-compiler/jdk-jdeps 重新纳入 build-deps
   构建并重打 jar、重建 acs-vd.jar；F 明确保留旧包岛屿与对应 import 例外；
4. 内部 Gradle 插件 ID / group / toml 坐标（`./gradlew help` 全模块配置通过）；
5. **原子提交**：git mv 71 个源码根 + 限定源码/XML/proguard/AIDL 的全局替换 +
   §3c 白名单摘除 + 更新 buildInfoPath/KSP 常量/lexer 生成包/GenerateInitScriptTask；
6. 删旧 build/ 与生成物，重跑生成（检查 `dev/acs/ide/inflater/internal/ViewAdapterIndexImpl`、
   `events/AppEventsIndex` 落在新包下）；
7. 测试 + 发布：全单测；重建 tooling/plugin artifact、更新 init script 坐标；
8. 实机验收清单：覆盖安装升级 → 打开历史会话 → diffs 回滚 → SSH 私钥解密
   （旧 alias）→ Gradle sync → 终端 → 检查更新；
9. CodeGraph 全量重建。

**预演建议**：正式排期前先花 0.5 天做「只改 java-compiler 包 + 重打 jar +
编译 javac-services」，确认 jar 重建真实成本。

## 6. 附：机械可改性速查

| 类别 | 脚本可改 | 备注 |
|---|---|---|
| 目录移动 / package / import / FQ | ✅ 高置信 | 限定路径，不碰 docs/binaries |
| XML layout 类名 | ✅ | 与类移动同一提交 |
| proguard / AIDL / KSP 常量 | ✅ | 三方一致 + clean build |
| 协议字符串（action/extra，61 行中约 20） | ⚠️ 半自动 | 同 APK 内自发自收，改了安全；残留旧 PendingIntent 影响小 |
| 反射类名（Class.forName 等 6 处） | ✅ | 随类一起改 |
| 预编译 jar | ❌ | 重建或保留岛屿 |
| init script / Maven artifact | ❌ | 发布链协调 |
| Keystore alias / LegacyMigrator / AXML fixture | ❌ 禁改 | 数据兼容 |
