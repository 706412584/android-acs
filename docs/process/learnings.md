# 经验条目（learnings）

> 每条：反直觉事实 / 坑 + 证据 + 相关链接。详细操作规则见 `CLAUDE.md`。

## 构建与环境

- **Gradle 9.6.1 下 `generateGradleWrapper` 会在配置/任务期访问 `services.gradle.org` 校验发行版 URL**：联网构建可能因网络失败；`--offline` 时跳过校验。首次切换 KSP 等依赖需联网缓存一次，之后用 `--offline`。
- **改 `composite-builds/build-logic` 会让全部 Android 模块重编译**（约 10 分钟）；尽量合并 build-logic 改动。
- **AGP 9 删除了 CommonExtension 的 lambda DSL**：约定插件里用 getter/属性语法（见 `AndroidModuleConf.kt` 注释）。
- **`external/logwire` 的 `compileSdk 36` / `languageVersion 2.1` 不能跟随主项目升级**（ADR 0005）。
- **设备侧 `/sdcard` 是 FUSE，构建产物写共享存储慢**：重定向到 `noBackupFilesDir/gradle-build/`（ADFA-4930，见 `docs/cogo-port/07a-build-performance.md`）。
- **Gradle daemon 常驻占内存**：编译后 `./gradlew --stop`；`KotlinCompileDaemon` 需单独结束。
- **Gradle wrapper 缓存不能配成 `PROJECT`**：`distributionBase`/`zipStoreBase=PROJECT` 会完全绕开 `$GRADLE_USER_HOME/wrapper/dists`，每个工程重复下载；即使配置正确，缓存目录名也含 `distributionUrl` 的 MD5，同版本换镜像 URL 仍会重下（且 wrapper 下载前必建 `.zip.lck`）。`ToolingApiServerImpl.initialize` 现会 heal 回 `GRADLE_USER_HOME/wrapper/dists`，并在 home 中找到带 `.ok` 标记、版本匹配的已解压发行版后 `connector.useInstallation` 复用（`tooling/impl/.../GradleWrapperCache.kt`；wrapper 配置了 `distributionSha256Sum` 时只复用与当前 URL 同 hash 的目录）。

## 设备与验证

- **设备上「回主屏」不容易**：ACS 恢复上次会话；先连按 3-4 次 `back` 退到桌面，再 force-stop + 冷启（`CLAUDE.md` 已知陷阱）。
- **UI 验证先用 `android-ui-test` 技能**（uiautomator2，黑鲨 `9c18cb30`）；手写 `adb shell input tap` 坐标会点空或误触。
- **`send_keys` 会把默认输入法切到 AdbKeyboard 且不切回**：用完 `ime set com.baidu.input_heisha/.ImeService` 恢复。
- **功能验收以日志触发为准**：注入/开关类功能须看到实际日志；关闭也要证明不触发。
- **不卸载设备上的 ACS**（丢 3.7G 数据）；覆盖安装前用 `apksigner verify --print-certs` 比对证书，不看 `dumpsys package` 内部哈希。
- **不要 `pm clear`**：会抹掉整台测试机环境。
- **Android 11+ 写 `Android/data/<pkg>` 看 supplementary group `ext_data_rw`(1078)**：目录为 2770 `app:ext_data_rw`，FUSE 只认属主或该组成员，chmod 777 仍 EACCES；`su 2000 -g 1015` 只带 sdcard_rw，须加 `-G 1078`（PJA110 / Android 16 实测，影子屏截图 runner 写外置目录踩过）。

## 仓库与检索

- **`composite-builds/` 下 ~3814 个 vendored 文件也在 CodeGraph 索引里**：检索常见符号名时结果会被第三方源码淹没；带模块前缀或忽略该路径。
- **CodeGraph 返回的源码视为已读**，不要重复 Read/ grep 复核。
- **移植前先查现成实现**（`CLAUDE.md` 硬性要求）：曾因没检索而重复实现重试机制（`RetryBackoff` 已存在）。
- **Gitee 令牌可被限定到单仓库**：范围外 API 返回 404（不是 403），网页仍 200；诊断：同 URL 带令牌 404、不带令牌 200。
- **Gitee API 偶尔把资产大小报成 0**：以下载后 sha256 为准，不要据此判损坏。
- **Gitee 原链接 302 跳到 `raw.giteeusercontent.com`**：curl 加 `-L` 或改用 contents API。

## 发布

- **发布更新文档 `whatsnew/<versionName>.md` 展示给用户**：只写 3–8 行条目清单（修复/新增），不写叙事、根因剖析、验证过程。
- **组件源必须三源同步**（GitHub/Gitee/转发站）；资产名不可变；>100MB 按 95MB 分卷。
- **热更新补丁已停发**：更新只分发完整 APK。
- **Gitee 分卷仓 `acs-cn-releases` 混有旧仓（android-code-studio）r09~r41 的同名 tag**：配额清理必须按「本次版本号向前数」窗口判定，且只删 `android-acs-*` 附件——旧仓 r40 附件仍被旧版 CN 清单（`acs-mirror/updater-cn.json`）引用，不能按全仓 tag 数字排序保留前 N（旧仓 r12~r40 数字比新仓大，r11 发布实测把 r02~r10 附件清空、正在广告的 r10 短暂 404）。旧仓 r35（无引用）附件已删以腾配额。

## AI Agent 上下文

- **`RunContextManager.overheadTokens` 已包含系统提示词**：对含系统提示词的 messages 再 `+ overheadTokens` 会重复计入——入口压缩刚降到阈值下就被判越阈、立即再触发一次 mid-run 压缩（界面连续两条压缩通知），占用比例也虚高。统一走 `windowTokens()`（扣掉首条 `SystemModelMessage` 再加 overhead）。
- **压缩请求本身也会超限/撞中转轮数上限**：`ContextCompactor.compact` 对齐 cc-haha `truncateHeadForPTLRetry`，按 API 轮次裁头重试（最多 3 次）；识别在 `ContextLimitDetector`（各家超限措辞、`session_turn_limit_exceeded` / 已回复 N 轮、413）。
- **Anthropic 的 `input_tokens` 不含缓存命中/写入**：上下文用量必须加 `cache_creation_input_tokens` + `cache_read_input_tokens`（`AnthropicMessagesProtocol` 已按 cc-haha `getTokenUsage` 同口径相加），否则上下文占用与 rapid-refill 基线会严重偏低。
- **自动压缩熔断在 `AutoCompactGuard`**（编排层按会话持有，跨用户回合共享）：连续失败 3 次（失败或 ineffective——压缩后消息体量仍 ≥ 阈值）后跳过自动压缩并提示一次；rapid-refill 连续 3 次（压缩后首次响应 usage ≥ 触发阈值 75%，且 <3 轮又回阈值）结束本轮并重置链。入口 `maybeCompact` 的「尝试过」（含失败）也要传给 session 做初始冷却，否则同一段历史会在循环首轮立刻再摘要一次。
- **服务商硬上限记忆在 `ProviderContextLimits`**：只在超限重试被接受后写入 `files/ai/provider-context-limits.json`（key 为 baseUrl+model 的 sha256、7 天 TTL、min 合并、原子替换）；`ConversationCompaction.contextSizeOf` 取 min(配置窗口, 已学上限)，`contextManager.setContextSize` 让当前运行立即跟随。
- **自动压缩阈值与保留预算对齐 cc-haha**：`ConversationCompaction.autoCompactThreshold(contextSize)` = `effective(contextSize − min(20000, 25%)) − min(13000, effective/3)`（1M 窗口 → 967000，小窗口按比例缩缓冲），入口 `maybeCompact`、`TokenUsageTracker.shouldHardCompact`、`RunContextManager.exceedsCompactTrigger`、`AgentSession.compactTriggerPoint` 共用；压缩保留预算改为 `compactKeepBudget(config)`（手动/自动共用，大窗口上限 8192），自动压缩不再只压到阈值附近（旧行为 800K 只降到 600–700K），而是和手动一样降到约 10–20K。
- **「无限制」不等于放开特权后端**：`PERMISSION_UNLIMITED` 只跳过普通身份命令的确认弹窗；uid 0/2000 仍受 `ShellSafetyPolicy` 白名单约束。彻底放开是独立危险开关 `KEY_PRIVILEGED_UNRESTRICTED`（默认关，仅 unlimited 生效），开启后跳过白名单、确认、特权 stdin 与脚本检查，仍校验 UID 与执行身份；`RunToolSettings` 在 `requireConfirmation` 时不继承它。

## 测试

- **`SlimBuildRequestTest.initScriptReadsOnlyPropertiesTheRequestProvides` 曾因 `acs.slim.abi` 只在 abis 非空时生成而失败**（既有问题，与本次改动无关）；修改 slim 逻辑时注意同步测试。
- 测试基座与命令见 `docs/testing.md`。
