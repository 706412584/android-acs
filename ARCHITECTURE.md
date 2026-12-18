# Architecture

> 读者：本仓库工程师。本文描述**当前实际**的组织方式；目标模式会显式标注。操作规则（构建命令、设备、发布）在 `CLAUDE.md`，开发环境细节在 `docs/DEVELOPMENT.md`，测试约定在 `docs/testing.md`。

## Overview

AndroidIDE-ACS 是运行在 Android 设备上的 Android IDE：编辑、构建、安装并调试真实 Android 工程（离线、内置 Termux 工具链、真实 Gradle Tooling API 构建）。

- 安装身份（applicationId）：`dev.acs.ide`
- 源码 namespace：`com.tom.rv2ide`（与安装身份分离是刻意设计，见 `docs/adr/0001-retain-androidide-namespace.md`）
- 构建工具链：AGP 9.2.0 / Kotlin 2.3.21 / Gradle 9.6.1 / JDK 21（构建机）；`android.builtInKotlin=false` + `android.newDsl=false` 保留既有 `kotlin-android` + `kapt` 写法
- 许可证：GPL-3.0

## 模块地图

Gradle 为多模块 + composite build（`settings.gradle.kts`）。

| 分组 | 模块 | 职责 |
|---|---|---|
| 主 App | `core/app` | `IDEApplication`、Activity/Fragment、AI Agent 装配与 UI、构建服务、编辑器宿主、Termux/Ubuntu/SSH/MCU 等 |
| 项目模型 | `core/projects`、`core/projectdata`、`core/indexing-*` | 会话表与 workspace、Gradle 模型、索引 |
| 编辑器 | `editor/{api,impl,lexers,treesitter}` | sora-editor 封装、语法高亮、tree-sitter |
| 语言服务 | `core/lsp-*`、`java/lsp`、`java/lsp-setup`、`xml/lsp`、`xml/*` | LSP 抽象、Java/Kotlin/XML 语言服务、AAPT2/资源 |
| 构建 | `tooling/{api,impl,model,events,plugin,plugin-config,builder-model-impl}` | Gradle Tooling API 子进程、任务执行、插件 |
| AI | `core/ai-tool-api`、`core/ai-protocol`、`core/ai-tool`、`core/ai-agent` | 纯 JVM 工具调用循环、协议、工具、会话/压缩（零 Android 依赖，可 JVM 单测） |
| 独立助手 | `assistant/{app,engine,ui,termux}` | 独立应用（Compose + proot/Termux 后端） |
| 终端/容器 | `termux/{application,emulator,shared,view}`、`proot`、`ubuntuservice` | 内置终端、Ubuntu proot 服务 |
| 通用 | `core/{common,resources,actions,projectdata,ticode}`、`utilities/*`、`logging/*`、`event/*`、`annotation/*` | 资源、动作、模板、日志、事件总线、注解处理 |
| 外部 | `external/{logwire,acsprovider,atc}` | 注入用户工程的日志库（`logwire` 钉 `compileSdk 36` / `languageVersion 2.1`）、AcsProvider、ATC |
| 构建逻辑 | `composite-builds/build-logic`、`composite-builds/build-deps*` | 约定插件（`AndroidModuleConf`）、vendored 依赖（javac、sora-editor 等） |
| 测试 | `testing/{common,unit}`（逐步扩展） | 共享测试 harness |

> 详细约束（如 `external/logwire` 钉版本、AGP 9 兼容开关）见 `CLAUDE.md` 与对应 `build.gradle.kts` 注释。

## 核心数据流与状态管理

### AI Agent（新路径，工具调用）

- `core/ai-agent` 的 `AgentSession` 驱动多轮工具循环：模型流式输出 → 工具调用解析（原生或 `ToolCallTextParser`）→ `ToolExecutor`/`ToolRegistry` 执行（并行、审批、取消）→ 结果回填 → 上下文裁剪/压缩。
- `core/ai-protocol`：`ModelClient`（重试/退避/流式看门狗）、`ModelProtocol`（OpenAI 兼容 / Codex Responses / Anthropic Messages / Local GGUF）。
- `core/ai-tool`：工具实现与端口（`ToolContext` 提供文件/终端/构建/LSP/诊断/Redteam 等 Port），`ShellBackendRegistry`（Termux/Shizuku/Ubuntu/Root）。
- `core/app/.../artificial/agent`：`AgentOrchestrator` 负责会话运行、排队、子代理消息、项目绑定、订阅；`ProviderPresets`/`ProviderConfigStore` 管理服务商配置；`FloatingAssistantView`、`handlers/AgentRequestHandler` 为 UI 入口。
- 会话持久化：`ConversationStore` 为 **append-only JSONL**（`filesDir/ai/conversations`），刻意不引入 Room/SQLite（见 `docs/adr/0003-jsonl-conversation-store.md`）。
- 旧路径（经典模式，`artificial/` 下 `AIAgentManager` + `FILE_TO_MODIFY` 标记）仍为默认发送按钮路径，长按执行按钮才切到 agent 模式。

### 构建 → 安装 → 启动 → 读日志

- `GradleBuildService` 是前台 Service；`ToolingConnection` 持有每个项目一个 tooling JVM 子进程（`tooling/impl` 的 `tooling-api-all.jar`），通过 `ForwardingToolingApiClient` 回调取构建参数（`getBuildArguments()`）。
- 构建产物重定向（ADFA-4930）：`BuildOutputLocation` 把用户工程的 `build/`、`.gradle/`、`.kotlin/` 从 `/sdcard` 移到 `noBackupFilesDir/gradle-build/<projectKey>/`；同步总是尝试重定向，构建只在同步后的 model 已重定向时跟随；`OldBuildOutput` 一次性清理旧产物，启动时 `sweep` 清孤儿树。
- 安装/启动：`ApkInstaller` / 安装结果广播；AI 工具层提供构建、安装、启动、读日志的闭环。

### 编辑器与语言服务

- `EditorHandlerActivity`/`BaseEditorActivity` 托管 sora-editor 与多标签项目会话（`ProjectSessionRegistry`，上限 3，LRU）；`ProjectManagerImpl.getWorkspaceFor(projectDir)` 按路径查会话 workspace。
- `java/lsp`（javac + kotlin-language-server 桥）、`xml/lsp`、`core/lsp-*`；语言服务器由 `ILanguageServerRegistry` 管理。

### 终端 / Ubuntu / MCU

- 内置 Termux 终端；`proot`/`ubuntuservice` 提供 Ubuntu proot 服务；`core/ai-tool` 有对应 `ShellBackend` 实现。
- MCU 模板与烧录工具（ESP32/STM32）位于 `core/app` 模板与 `ai-tool` 工具中。

## 构建与发布

- 本地构建/签名/设备安装：见 `docs/DEVELOPMENT.md`。
- 双渠道发布（常规版 GitHub 主源 / CN 版 Gitee 主源）；组件源三源同步、95MB 分卷、资产名不可变：见 `CLAUDE.md`。
- 镜像源顺序由 `core/common` 的 `MirrorSources` 固定（常规版 GitHub 直连 → 转发站 → Gitee；CN 版 Gitee 优先），不按实测速度排序（见 `docs/adr/0002-multi-source-mirror-order.md`）。
- 发布说明 `whatsnew/<versionName>.md` 只写简短条目清单，不写叙事。

## 测试

详见 `docs/testing.md`。摘要：纯 JVM 模块（`core/ai-*`、`assistant/engine` 等）走 JUnit；`core/app`/`core/common` 既有 JUnit4（通过 vintage 引擎保留）；新增测试逐步使用 JUnit5/Truth/MockK/Robolectric；真机 UI 验收用 `android-ui-test` 技能（uiautomator2，黑鲨 `9c18cb30`）。

## 技术栈

- 语言：Kotlin（主）+ Java；协程；GreenRobot EventBus。
- 无 Koin/Hilt/Dagger、无 Room（会话为 JSONL）。
- UI：Views/Fragments 为主；AI 助手消息渲染层使用 Compose（`compose = true`，与 XML 并存）；独立助手 app 使用 Compose。
- 编辑器：sora-editor；语法：tree-sitter。
- 依赖注入/服务定位：`Lookup` + `ServiceLoader` + 伴生单例。
- 构建：Gradle 9.6.1 + AGP 9.2.0 + Kotlin 2.3.21 + KSP 2.3.14；`composite-builds/build-logic` 集中约定。
- 平台：`minSdk 26`、`targetSdk 28`（W^X 约束，允许执行 app 可写目录中的代码）、`compileSdk 37`（minor 2）。
- 移植专题设计文档：`docs/cogo-port/`（插件、Quick Build、命令键位、文档库、Deep Link、模板、构建性能、工程化、AI 插件接口）。
