# 09 · CoGo AI 插件化接口 — 完整体系移植设计

> 专题：CoGo（`appdevforall/CodeOnTheGo`，branch `stage`，本地浅克隆 `d:\android\projecet_iade\CodeOnTheGo`）
> 目标仓库：ACS（`android-acs`，namespace `com.tom.rv2ide`）
> 本文路径约定：未特别说明时，CoGo 路径相对 `CodeOnTheGo/`，ACS 路径相对 `android-acs/`。
> 许可证：两边均为 GPL-3.0，代码可移植，保留版权头与出处说明。

---

## 0. 摘要

CoGo 的 AI 功能**不在宿主 App 里**：宿主 `plugin-api` 只定义契约，AI 的 Agent、模型后端、工具来源全部由 `.cgp` 插件提供。

- **模型后端**：`LlmInferenceService` 是路由契约（由 AI-Core 插件实现），各后端插件（Local/Gemini/Claude/OpenAI）实现 `LlmBackend` 并注册；可选能力（工具调用、历史、取消、嵌入、状态、上下文窗口、Web 搜索）用**扩展接口**声明，消费方 `instanceof` 判断。
- **工具来源**：`ToolSourceRegistry` 让任意插件向 Agent 贡献工具（`ToolSource` → `ToolSpec` / `ToolInvocation` / `ToolOutcome`），支持分组与健康状态；`requiresApproval` 默认 `true`。
- **提示词引擎**：`ai.prompt` 提供严格模板渲染（`PromptTemplateEngine`）、YAML 多文件加载（`PromptConfigLoader` + `include`）、逐键读取并拒绝未知键（`PromptConfigObject`）、按 activation 缓存的 `PromptConfigStore`。
- **安全基础设施**：`KeystoreSecretStore`（AES/GCM + Android Keystore，按调用方 alias 隔离、四态读取、明文迁移）；`ServerUrl` + `NetworkLocality`（不触网判断 loopback/私网/公网，供各插件统一判断明文 URL）。
- **插件隔离约束**：每个插件独立 `DexClassLoader`，跨边界只用 JDK 值类型；契约用 Java `default` 方法扩展、新能力用新接口继承；`plugin.min_ide_version` 管兼容。

ACS 的 AI 其实**更深**（多轮工具循环、并行工具、上下文压缩、子代理、MCP、skill、长期记忆、redteam/APK 逆向工具、JSONL 会话），但形态是**编译期内建**：

- 后端是 `ModelProtocolType` 枚举 + `ModelProtocolFactory`，新增后端要改代码发版；
- 工具只来自编译期注册的 `BaseTool`/`ToolRegistry`，第三方无法贡献；
- prompt 是 Java 常量 + `{{PLACEHOLDER}}` 展开，没有多文件/未知键校验/定位报错；
- API key 明文存在 `files/ai/providers.json`（SSH 已有 `KeystoreCipher`，AI 未用）；
- URL 安全有 `UrlPolicy`，但与 CoGo `ServerUrl` 契约不同、未统一暴露。

**移植策略**：不推翻 ACS 的 `AgentSession`/`ToolRegistry`/`ProviderPresets`，新增一层「可插拔契约 + 适配层」。契约落在 `core/plugin-api`（与 01 号插件体系共用），`core/ai-protocol` 增加 `PluginBackendProtocol`，`core/ai-tool` 增加 `ToolSource` 适配，`core/app` 合并内置预设与插件后端、迁移密钥、接入 URL 校验。分 4 个阶段，每阶段端到端闭环。

---

## 1. 系统边界与目标

### 1.1 完整体系包含（本专题范围）

1. **契约层**（纯 Java/Kotlin，无 Android 依赖的部分尽量独立）：
   - `LlmInferenceService` + `LlmBackend` + 全部可选能力接口 + 值类型
   - `ToolSourceRegistry` + `ToolSource`/`ToolSpec`/`ToolInvocation`/`ToolOutcome`/`ToolGroup`/监听器
   - `CapabilityStatus`
   - `ai.prompt`：`PromptTemplateEngine` / `PromptConfigLoader` / `PromptConfigStore` / `PromptConfigDocument` / `PromptConfigObject` / `PromptText` / `AssetPromptConfigSource` / `PromptConfigParser` / `PromptConfigProvider` / `PromptConfigException`
   - `security.KeystoreSecretStore` + `SecretKeySource`
   - `net.ServerUrl` + `ServerUrlParser` + `NetworkLocality` + 地址类型
   - `ai.LlmBackendRegistration`、`ai.ui`（`SecretRevealController`、`PaneStyling`）
2. **宿主实现与适配**：
   - 宿主发布 `LlmInferenceService` / `ToolSourceRegistry` 的实现（对应 CoGo 的 AI-Core 角色，但由 ACS 内置提供）
   - `core/ai-protocol` 的 `PluginBackendProtocol`（`ModelProtocol` ↔ `LlmBackend`）
   - `core/ai-tool` 的 `ToolSource` → `BaseTool`/`ToolRegistry` 适配、审批策略
   - `core/app` 的 `ProviderConfig`/`ProviderConfigStore`/`ProviderPresets` 合并、设置 UI、密钥迁移、URL 校验
3. **插件侧示例与工具链**：
   - 至少 1 个示例后端插件（可构建 `.cgp`、注册后端、端到端流式对话）
   - 至少 1 个示例工具来源插件（注册工具、审批、取消、卸载清理）
   - 插件构建/打包与发布链（依赖 01 号插件体系）
4. **兼容与治理**：
   - API 快照（`plugin-api.api` 式二进制兼容校验）、`PLUGIN_API_CHANGELOG.md`、`min/max_ide_version` 政策
   - 文档：插件作者指南、契约说明、示例

### 1.2 非目标

- 不改变 ACS `AgentSession` 的主循环语义、上下文裁剪/压缩策略、会话 JSONL 持久化。
- 不把 ACS 现有内置工具/内置 Provider 全部迁成插件（保留为内置，后续可选择性迁移）。
- 不实现 Android Studio / IntelliJ 插件兼容、不托管 VS Code 扩展（CoGo ADR 0018/0019 的结论同样适用）。
- 不引入 Koin/Hilt；沿用 ACS 现有装配方式（手工构造 + 现有服务定位）。
- 不要求 100% 复刻 CoGo AI-Core 的 UI/聊天实现——ACS 已有自己的 Assistant UI。

---

## 2. CoGo 现状架构

### 2.1 模块与边界（源码事实）

| 层 | 位置 | 职责 |
|---|---|---|
| 宿主契约 | `plugin-api/`（95 个源文件） | `services/LlmInferenceService.java`、`services/ToolSourceRegistry.java`、`services/CapabilityStatus.java`、`ai/prompt/*`、`ai/LlmBackendRegistration.kt`、`ai/ui/*`、`security/KeystoreSecretStore.kt`、`net/*` |
| 宿主插件管理 | `plugin-manager/` | 加载 `.cgp`（`DexClassLoader`）、`PluginContext`、服务注册/查找、权限、生命周期、设置、文档 |
| 宿主 App | `app/` | **没有 AI 实现**；仅有 `agent/model/ModelLoadResult.kt` 残留（`app/.../agent/model/ModelLoadResult.kt`），AI 已完全移入插件 |
| AI 插件（外部 `appdevforall/addons`） | `plugins/AI-Core/` | 实现 `LlmInferenceService`（路由）+ `ToolSourceRegistry` + Agent（`tool/AgentLoop.kt`、`ToolRouter.kt`、`handlers/*`、审批、prompt、Chat UI、设置） |
| 后端插件 | `plugins/AI-Agent-{Local,Gemini,Claude,OpenAI}/` | 实现 `LlmBackend` 及可选能力，向 AI-Core 注册 |
| 工具插件 | `plugins/AI-Agent-MCP/` | 连接 MCP server，通过 `ToolSourceRegistry` 贡献工具（只声明 `network.access`） |
| 消费者插件 | `AI-Code-Suggestions`、`Speech-to-Text`、`Vector-Search` | 调用 `LlmInferenceService`（补全、语音转写、向量检索） |

> 说明：`ARCHITECTURE.md` 里仍提到 `GeminiRepository`/`SwitchableGeminiRepository`/`llama-api`/`llama-impl`，但在当前 `stage` 树中宿主仓库已不存在这些目录；AI 实现全部在 addons 仓库的插件里。这是 CoGo 完成插件化迁移后的状态。

### 2.2 `LlmInferenceService` 契约

文件：`plugin-api/src/main/java/org/appdevforall/codeonthego/plugins/services/LlmInferenceService.java`

**服务方法（路由，`LlmInferenceService.java:18`）**

```java
public interface LlmInferenceService {
    void registerBackend(LlmBackend backend);                    // :167
    void unregisterBackend(String backendId);                    // :186
    List<LlmBackend> getAvailableBackends();
    LlmBackend getBackend(String backendId);
    boolean isBackendAvailable(String backendId);
    String getPreferredBackendId();                              // default null
    void addBackendChangeListener(BackendChangeListener l);      // default no-op (:29)
    void removeBackendChangeListener(BackendChangeListener l);   // default no-op
    void notifyBackendChanged(String backendId);                 // default no-op

    CompletableFuture<LlmResponse> generateCompletion(String prompt, LlmConfig config);
    void generateStreaming(String prompt, LlmConfig config, StreamCallback callback);
    void generateStreamingWithTools(String prompt, List<ChatMessage> history,
            LlmConfig config, List<ToolDefinition> tools, ToolStreamCallback callback);
    CompletableFuture<LlmResponse> generateWithHistory(List<ChatMessage> history,
            String prompt, LlmConfig config);
    CompletableFuture<float[]> getEmbeddings(String text, String backendId);
    void cancelGeneration();
}
```

**后端基础接口（`LlmBackend`，:532）**

```java
interface LlmBackend {
    CompletableFuture<LlmResponse> generate(String prompt, LlmConfig config);
    void generateStreaming(String prompt, LlmConfig config, StreamCallback callback);
    CompletableFuture<LlmResponse> generateWithHistory(List<ChatMessage> history, String prompt, LlmConfig config);
    Float getDefaultTemperature();          // default null
    String getId();
    String getName();
    String getSystemPrompt(SystemPromptRequest request); // default null
    boolean isAvailable();
}
```

**可选能力接口（都 `extends LlmBackend`，消费方用 `instanceof` 判断）**

| 接口 | 行 | 能力 |
|---|---|---|
| `ActiveModelReportingBackend` | :194 | `getActiveModelName()` |
| `CancellableBackend` | :231 | `cancelStreaming()` |
| `ConfigurableBackend` | :317 | `getSettingsFragmentClassName()`（后端自带设置页） |
| `ContextWindowReportingBackend` | :336 | `getContextWindowTokens()` |
| `EmbeddingBackend` | :367 | 批量嵌入（`requireValidBatch` 校验） |
| `EmbeddingModelSelectable` | :437 | `setEmbeddingModelId()` |
| `HistoryCapableBackend` | :509 | `generateStreamingWithHistory(...)` |
| `StatusReportingBackend` | :766 | `getStatus()` + `getStatusMessage()` |
| `ToolCallingBackend` | :861 | `generateStreamingWithTools(...)` |
| `WebSearchBackend` | :997 | `EXTRA_PARAM_WEB_SEARCH` + `canSearchWeb()` |

**值类型**

- `ChatMessage`（:241，`Role` 枚举 :309：USER/ASSISTANT/SYSTEM/TOOL，字段 `content`、`toolCallId`、`toolName`，工厂 `toolResult(...)`）
- `LlmConfig`（:632：`backendId`、`modelName`、`temperature=0.7f`、`maxTokens=2048`、`stopSequences`、`systemPrompt`、`extraParams`）
- `LlmResponse`（:673：`success`/`text`/`error`/`failureKind`/`tokensGenerated`/`timeMs`，静态工厂 `success`/`failure`）
- `SystemPromptRequest`（:815：`tools`、`toolCallSyntax`、`exampleFilePath`）
- `ToolCallRequest`（:895：`callId`、`name`、`args`）
- `ToolDefinition`（:931：`name`、`description`、`parametersSchema`）
- `StreamCallback`（:791：`onToken`、`onComplete`、`onError`），`ErrorCallback`（:469），`FailureKind` 枚举（:494）
- `BackendChangeListener`（:217：`onBackendChanged(backendId)`）

**设计要点（源码注释明确写的约束）**

1. **能力由接口类型声明，而不是布尔 flag**——避免「flag 说支持、方法却没实现」的不一致（`LlmInferenceService.java:15-17` 类注释）。
2. **跨插件值类型只用 JDK 类型**（String/Boolean/Integer/Double/List/Map）——每个插件独立 `DexClassLoader`，只有宿主加载的类才是公共类型；把值类型打进各插件会导致 `ClassCastException`（`ToolSourceRegistry.java:15-19`）。
3. **契约演化**：`plugin-api` 仅做加法；接口用 Java `default` 方法增长；新可选能力用「新接口 extends 旧接口」（`StatusReportingBackend`、`ActiveModelReportingBackend` 等），避免给旧实现方加方法；data class 构造参数不可变。

### 2.3 `ToolSourceRegistry` 契约

文件：`plugin-api/src/main/java/org/appdevforall/codeonthego/plugins/services/ToolSourceRegistry.java`（接口 :22，`CONTRACT_VERSION = 2` :30）

```java
public interface ToolSourceRegistry {
    int CONTRACT_VERSION = 2;
    List<ToolSource> getToolSources();                           // :49
    void registerToolSource(ToolSource source);                  // :76（同 providerId 替换）
    void unregisterToolSource(ToolSource source);                // :98（按实例身份）
    void notifyToolsChanged(String providerId);                  // :57
    default void notifyToolSourceStatusChanged(String providerId) {} // :68
    default void addToolSourceListener(ToolSourceListener l) {}  // :33 附近
    default void removeToolSourceListener(ToolSourceListener l) {}
}
```

嵌套类型：

- `ToolSource`（:281）：`getDisplayName()`、`getProviderId()`（约定为插件 `plugin.id`）、`listTools(): List<ToolSpec>`、`invoke(ToolInvocation): CompletableFuture<ToolOutcome>`、`cancel(callId)`（default；要求 future 必须到达终态）
- `ToolSpec`（:362）：`getName()`（source 内唯一，Agent 暴露给模型前会加命名空间）、`getDescription()`、`getParametersSchema()`（JSON Schema 的 JDK Map 表达）、`isReadOnly()`（default false）、`requiresApproval()`（**default true**——第三方/远程工具默认每次审批，:407）
- `ToolInvocation`（:201）：`getArguments()`（递归只含 JDK 值类型的副本）、`getCallId()`、`getProjectRoot()`（default null）、`getToolName()`
- `ToolOutcome`（:247）：`getOutput()`、`getErrorMessage()`、`isSuccess()`
- `StatusReportingToolSource`（:117）：`getStatus()`、`getStatusMessage()`（必须便宜、不阻塞；UI 线程会频繁调用）
- `GroupedToolSource`（:103）：`getToolGroups(): List<ToolGroup>`（如每个 MCP server 一组）
- `ToolGroup`（:145）：`getDisplayName()`、`getId()`、`getStatus()`（default AVAILABLE）、`getStatusMessage()`、`getToolNames()`
- `ToolSourceListener`（:335）：`onToolSourcesChanged(providerId)`、`onToolSourceStatusChanged(providerId)`

`CapabilityStatus`（`plugin-api/src/main/java/.../services/CapabilityStatus.java:9`）：`AVAILABLE` / `CONNECTING` / `DEGRADED`；同一枚举同时服务模型后端与工具来源，未知常量按 `DEGRADED` 处理。

### 2.4 `ai.prompt` 引擎

目录：`plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/ai/prompt/`

- **`PromptTemplateEngine`**（:11）：渲染 `{{NAME}}`、`{{#NAME}}...{{/NAME}}`、`{{^NAME}}...{{/NAME}}`；`{{{{` 转义字面 `{{`；名字为字母开头 + 字母/数字/`_`/`.`；严格模式——拼写错误/畸形标签直接抛 `RenderException`；String 值不再重扫，`PromptText` 值会重扫；`FIRST`/`LAST`（:13/:16）在每个列表项作用域内可用；`MAX_DEPTH = 8` 防自引用。
- **`PromptConfigSource`**（`PromptConfigSource.kt`）：`fun interface { fun read(path: String): String }`；`AssetPromptConfigSource(assets, root = "prompts")` 从**插件自己的** AssetManager 读。
- **`PromptConfigLoader`**（:25）：`suspend fun load(source, parser, dispatcher = Dispatchers.IO): T`；入口文件固定 `agent.yml`（:27），`include` 列出同根下其他 `.yml`（只允许在 `agent.yml` 中写 `include`，每个文件只能列一次），合并为 `PromptConfigDocument`。
- **`PromptConfigDocument.merge(entryFile, files)`**：记录每个顶层键来自哪个文件（用于报错定位与 `PromptText.label`）。
- **`PromptConfigObject`**（:12）：逐键读取（`text/texts/int/obj/objects/objectEntries/optionalTextEntries`）；`read { ... }`（:20）在 block 结束后**拒绝任何未被消费的未知键**——拼写错误在 activation 时报错而不是静默丢文案；`invalid(...)`（:64）抛出带文件/路径的 `PromptConfigException`。
- **`PromptConfigParser<T>`**（`PromptConfigLoader.kt:13`）：唯一按插件定制的部分，把合并文档映射到插件自己的配置类型。
- **`PromptConfigStore<T>`**（`PromptConfigStore.kt:34`）：每插件进程一个；`reload(source, onLoaded, onFailed)`（:53）、`preload(scope, source)`（:84）、`config()`（suspend，等待在途加载）、`configIfLoaded()`（:121）、`clear()`（:129）；每 activation 加载一次，轮次内不读盘；线程安全（原子槽位 + 不可变结果）。
- `PromptText`：带 label 的配置文本，渲染失败时能指到来源文件。

### 2.5 安全与网络工具

**`KeystoreSecretStore`**（`plugin-api/src/main/kotlin/.../security/KeystoreSecretStore.kt:25`）

- AES/GCM（`AES/GCM/NoPadding`，12 字节 IV，128-bit tag）加密后以 `enc:v1:` + base64(iv|ciphertext) 写 SharedPreferences；密钥在 Android Keystore，`alias` 由调用方提供且**每调用方独立、跨版本稳定**（插件共享宿主 UID/Keystore，共享 alias 会让一个插件的失效恢复删掉另一个的密钥，:33-39 注释）。
- `Stored` 四态（:64）：`Absent` / `Value`（`toString()` 脱敏）/ `Unreadable`（永久失效，请用户重新输入）/ `Unavailable`（暂时不可达，应重试）——避免把「没发送」说成「被拒绝」或让用户重输完好的密钥。
- 方法：`encrypt`（:134）、`decrypt`（:170）、`write`（:185）、`readAndMigrate`（:223，读旧明文并迁成密文）；alias 级进程锁串行化密钥创建/加解密/prefs 写。
- 宿主侧共享实现（不在每个插件里各带一份）。

**`net.ServerUrl`**（`plugin-api/src/main/kotlin/.../net/ServerUrl.kt:17`）

- `ServerUrl.parse(input): ServerUrlParseResult`（:62），`Scheme`（:27 HTTP/HTTPS，`isEncrypted`）、`host`、`port`、`locality: NetworkLocality`、`isCleartext`。
- `NetworkLocality`（`NetworkLocality.kt:7`）：`LOOPBACK`（localhost/127.0.0.0/8/::1/0.0.0.0/::）、`PRIVATE_NETWORK`（RFC1918、link-local、IPv6 ULA、`.local`、无点主机名如 `raspberrypi`）、`PUBLIC`。
- 不解析 DNS、不触网、主线程安全；只保留 origin（path/query/fragment 丢弃）；`parse` 是唯一构造入口（非 data class，避免 `copy` 造出未校验 URL）。
- `ServerUrlParseResult.Invalid.Reason` 是唯一允许加值的枚举（消费方需带 `else`）；其他枚举/sealed 都是 closed set。

**`ai.LlmBackendRegistration`**（`plugin-api/src/main/kotlin/.../ai/LlmBackendRegistration.kt:32`）

- 每个后端插件复用同一套接线：`start(backend)`（:84）/`stop()`（:102，幂等）/`notifyBackendChanged()`（:120）。
- 监听 provider 插件生命周期（`AI_CORE_PLUGIN_ID = "org.appdevforall.codeonthego.plugins.aicore"` :41）在 AI-Core 重启后**自动重注册**（插件激活无顺序保证）；监听自己的 SharedPreferences `watchedKeys` 变化并上报 `notifyBackendChanged`。
- `resolveService()` 先 `SharedServices.get(LlmInferenceService.class)`，再回退 `context.getPluginService(AI_CORE_PLUGIN_ID, ...)`。

**`ai.ui`**：`SecretRevealController`（密码显示/隐藏切换，`RevealToggle`）、`PaneStyling`（`applyPaneStyling`、`PaneStyle`、`ButtonColors`、`FieldColors`）——宿主侧实现，插件共享一份。

### 2.6 AI 插件生态与运行机制（addons 仓库，未本地克隆）

- **AI-Core**（`plugins/AI-Core/`）：`AiCorePlugin : IPlugin, UIExtension, DocumentationExtension, SettingsExtension`，`PLUGIN_ID = "org.appdevforall.codeonthego.plugins.aicore"`；发布 `LlmInferenceServiceImpl`（`services/LlmInferenceServiceImpl.kt`，backend-agnostic，能力靠 `instanceof`）与 `ToolSourceRegistryImpl`（`services/ToolSourceRegistryImpl.kt`）；包含 `tool/AgentLoop.kt`、`ToolRouter.kt`、`Executor.kt`、`ToolApprovalManager.kt`、`ToolOutputBudget.kt`、`ToolCallProgressGuard.kt`、`handlers/*`（CreateFile/EditFile/ReadFile/ListFiles/OpenFile/RunApp/GradleSync/GradleCommandLine/QuickBuild/BuildWait/ReadBuildOutput/ReadLogs/ReadTerminalCommand/FetchUrl/GenerateFromTemplate/AddDependency/ListGradleTasks + `PathGuard`）、审批 UI、`ChatFragment`/`ChatSidebarController`、`ChatStorageManager`、`AgentState`、`prompt/`（`assets/prompts/agent.yml`、`agent_loop.yml`、`answer_review.yml`、`chat_title.yml`、`compaction.yml`、`context_files.yml`、`ide_context.yml`、`layout.yml`、`rules.yml`、`tool_descriptions.yml`、`tools.yml`、`web_search.yml`）、`capabilities/CapabilityMonitor` + `CapabilityTag`、`shortcuts/*`。
- **后端插件**：`AI-Agent-Local`（llama.cpp AAR，注册 `local`，无 INTERNET 权限，仅 arm64-v8a）、`AI-Agent-Gemini`（注册 `gemini`，`HttpURLConnection` 直连）、`AI-Agent-Claude`（注册 `claude`，无 embeddings）、`AI-Agent-OpenAI`（注册 `openai`，baseUrl 可配 → Ollama/LM Studio/OpenRouter/llama-server）。均通过 `LlmBackendRegistration.start(backend)` 注册；设置页由 `ConfigurableBackend.getSettingsFragmentClassName()` 指定。
- **工具插件**：`AI-Agent-MCP` 只声明 `network.access`，工具默认关闭，通过 `ToolSourceRegistry` 贡献（可能 `GroupedToolSource` 按 server 分组）。
- **为什么 HTTP 直连而非 SDK**：插件运行在宿主 classloader 里，SDK 自带的 OkHttp 4.x 与宿主旧版 `okhttp3` 冲突导致 `NoSuchMethodError`（各后端 README 明确记录）——对 ACS 的插件设计同样适用。
- **兼容政策**：`docs/plugin-api.md`、`docs/PLUGIN_API_CHANGELOG.md`、`plugin-api/api/plugin-api.api`（二进制快照）；API 尚未冻结，但每次变更须刻意、有记录、优先加法；`plugin.min_ide_version` / `plugin.max_ide_version` 做运行时门槛。
- **权限**：`plugin.permissions`（`network.access`、`filesystem.read/write`、`system.commands`…）决定插件能做什么；MCP 与 AI-Core 权限分离（Agent 可无网络）。

---

## 3. ACS 现状对照

### 3.1 已有能力（保留，不重写）

| 模块 | 关键类/文件 | 说明 |
|---|---|---|
| `core/ai-tool-api` | `ToolCall`、`ToolResult`、`ToolInfo`、`ToolNames`、`ToolCallTextParser`、`ToolCategory`、`PermissionResult`、`ErrorLog` | 纯 Java，JVM 可测 |
| `core/ai-protocol` | `ModelProtocol`（`ModelProtocol.java:33`）、`ModelClient`（重试/退避）、`ModelProtocolFactory`、`ModelProtocolType`（`ModelProtocolType.java:24`：OPENAI_COMPATIBLE / CODEX_RESPONSES / ANTHROPIC_MESSAGES / LOCAL_GGUF）、`ModelConfig`（baseUrl/apiKey/modelId/contextSize/slotRole…）、`ModelMessage`、`ModelCompletionResponse`、`ModelStreamCallback`、`ModelCancellationToken`、`ModelRequestOptions`、各 `*ReasoningStrategy`、`UrlPolicy`（`UrlPolicy.java:31`） | 编译期协议族 |
| `core/ai-tool` | `ToolRegistry`（:48，含别名、激活集合、显示分类）、`ToolExecutor`（:42）、`ToolInvoker`、`ToolContext`（大量 Port：Diagnostics/LspNavigation/DocumentSync/Terminal/EditorSession/BuildVariant/Signing/Redteam…）、`ToolPermissionService`、`ToolPermissionRule`、`RunApprovedRuleStore`、`ShellBackend`/`ShellBackendRegistry`（Termux/Shizuku/Ubuntu/Root）、`SkillRegistry`、`SubAgentRunner`、`StdioTransport`/`StreamableHttpTransport`（MCP）、`WebFetchTool`/`WebSearchTool`、APK/逆向/Redteam/MCU 工具 | 内置工具生态很丰富 |
| `core/ai-agent` | `AgentSession`（:73；并行工具、mid-run 压缩、refusal 恢复、事件监听）、`AgentPromptBuilder`、`prompt/PromptTemplates`（Java 常量 + `{{PLACEHOLDER}}`）、`PromptTemplateStore`、`PromptRenderer`、`conversation/*`（JSONL 追加、压缩、标题）、`context/*`（裁剪、压缩、token 估算）、`ProjectRulesLoader`、`RefusalDetector/Recovery`、`BuiltinAgents`/`CustomAgent`/`SlashCommandCatalog` | ACS 的核心优势 |
| `core/app/.../artificial/agent` | `AgentOrchestrator`（:139；运行队列、子代理消息、项目绑定、订阅）、`ProviderPresets`（:45；`Preset(id,label,protocolType,baseUrl,models,requiresApiKey,apiKeyHelpUrl,slotModels)`）、`AgentModelConfigs`、`AgentToolSettings`、`ProviderConfig`（:42）、`ProviderConfigStore`（:42；`files/ai/providers.json`）、`FloatingAssistantView`、`AssistantOrchestratorProvider`、`handlers/AgentRequestHandler`、`SubAgentRegistry`/`SubAgentRunnerImpl`、`McpServers`、`UsageStatsStore`、`ModelCatalogFetcher`、`MemoryPressureGuard` | 装配与 UI 层 |
| `assistant/*` | `assistant/engine` 依赖 `core.aiAgent`；`assistant/{app,engine,ui,termux}` | 独立助手（Compose + Ubuntu proot 等） |

### 3.2 差距矩阵

| 能力 | CoGo | ACS 现状 | 差距/影响 |
|---|---|---|---|
| 模型后端注册 | `LlmBackend` 插件接口，运行时 `registerBackend`，`LlmBackendRegistration` 重注册 | `ModelProtocol` 编译期接口 + `ModelProtocolType` 枚举 + `ProviderPresets` 静态清单 | **新增后端必须改代码发版**；无运行时能力声明/状态/热注册 |
| 可选能力 | 接口继承 + `instanceof`（工具调用/历史/取消/嵌入/上下文/状态/Web 搜索/ActiveModel） | `ModelProtocol.supportsNativeTools/supportsDedicatedCompression/supportsImageGeneration` 布尔默认方法 | 能力表达弱；新增能力要改所有协议 |
| 工具来源 | `ToolSourceRegistry`：第三方插件贡献 `ToolSource`，分组/状态/审批默认 true，JDK 类型边界 | `ToolRegistry` 仅注册编译期 `BaseTool`；MCP 是内置 `StdioTransport`/`StreamableHttpTransport` | 第三方无法贡献工具；无跨进程/跨插件边界设计 |
| 提示词配置 | `ai.prompt`：YAML 多文件 include、严格未知键、`PromptText` label 定位、`PromptConfigStore` 缓存 | `PromptTemplates` Java 常量 + `PromptTemplateStore`（自定义覆盖）+ `PromptRenderer` | 无 YAML/include/未知键拒绝/定位报错 |
| 密钥存储 | `KeystoreSecretStore`：AES/GCM + Keystore、alias 隔离、四态、明文迁移 | `ProviderConfigStore` 把 `apiKey` **明文**写入 `files/ai/providers.json`；SSH 有 `KeystoreCipher` 但 AI 未使用 | 明文密钥风险；无迁移/失效态处理 |
| URL 安全 | `ServerUrl` + `NetworkLocality` 契约（不触网、三分类） | `UrlPolicy`（localhost/RFC1918 明文判定，内部用） | 能力近似但契约/覆盖不一致，AI 设置未统一校验 |
| 跨插件服务/生命周期 | `SharedServices`、`PluginContext.getPluginService`、`PluginLifecycleListener` | 无插件系统 | 依赖 01 号专题 |
| Agent 本体 | AI-Core 插件（AgentLoop/ToolRouter/approval/prompt/Chat） | `AgentSession` + `AgentOrchestrator` + Assistant UI（更深） | 保留 ACS 实现 |
| 设置与状态 UI | 插件 `SettingsExtension` pane + `CapabilityTagRowController` + `CapabilityStatus` | `AgentToolSettings`/`ProviderConfigStore` + 现有助手 UI | 缺「插件后端状态/能力标签」 |
| 插件打包/发布 | `.cgp` + plugin-builder + addons + `plugin-api-latest` | 无 | 依赖 01 号专题 |

---

## 4. 移植设计

### 4.1 模块与包划分（ACS）

```
core/plugin-api/                      # 与 01 号专题共用（若 01 尚未落地，可先建 core/ai-plugin-api 过渡）
  src/main/java/com/tom/rv2ide/plugins/
    services/LlmInferenceService.java
    services/ToolSourceRegistry.java
    services/CapabilityStatus.java
    services/SharedServices.java（与 01 共用）
  src/main/kotlin/com/tom/rv2ide/plugins/
    ai/LlmBackendRegistration.kt
    ai/prompt/{PromptTemplateEngine,PromptConfigLoader,PromptConfigStore,
               PromptConfigDocument,PromptConfigObject,PromptText,PromptConfigSource,
               PromptConfigParser,PromptConfigProvider,PromptConfigException}.kt
    ai/ui/{SecretRevealController,PaneStyling}.kt
    security/{KeystoreSecretStore,SecretKeySource}.kt
    net/{ServerUrl,ServerUrlParser,ServerUrlParseResult,NetworkLocality,Host,
         IpAddress,Ipv4Address,Ipv6Address,DomainName,CidrBlock,ReservedBlock}.kt

core/ai-protocol/                     # 新增插件后端适配
  .../protocol/PluginBackendProtocol.java        # implements ModelProtocol
  .../protocol/PluginLlmAdapters.java            # ModelConfig/ModelMessage <-> 契约类型
  .../protocol/ModelProtocolFactory.java         # 按 config 来源选择内置或插件协议

core/ai-tool/                         # 新增工具来源适配
  .../tool/PluginToolSourceAdapter.java          # ToolSource -> BaseTool
  .../tool/PluginToolBridge.java                 # ToolRegistry <-> ToolSourceRegistry 同步
  .../tool/PluginToolPermissionPolicy.java       # requiresApproval 默认 true 的审批策略

core/app/                             # 装配、UI、密钥、URL 校验
  .../artificial/agent/HostLlmInferenceService.java   # 宿主实现（对应 AI-Core 的路由角色）
  .../artificial/agent/HostToolSourceRegistry.java    # 宿主实现
  .../artificial/agent/ProviderConfig.java            # + source/pluginBackendId
  .../artificial/agent/ProviderConfigStore.kt         # 密钥加密迁移
  .../artificial/agent/ProviderPresets.java           # 保留内置；新增 PluginBackendPresets
  .../artificial/agent/AgentOrchestrator.java         # 装配适配器（最小改动）
  .../artificial/agent/ProviderUrlValidator.kt        # ServerUrl 接入
```

> **谁来实现 `LlmInferenceService` / `ToolSourceRegistry`？**
> CoGo 里是 AI-Core 插件实现；ACS 的 Agent 内建，所以**由宿主 App 提供实现**（`HostLlmInferenceService`、`HostToolSourceRegistry`），通过 `SharedServices` 暴露给插件。插件（后端/工具来源）只调用/注册，不实现路由。这样无需把整个 Agent 拆成插件，同时契约与 CoGo 完全同形。

### 4.2 契约签名草案（ACS 版）

包名沿用 ACS namespace：`com.tom.rv2ide.plugins.*`。除 `ai.prompt` 的 `PromptConfigStore` 需要协程（ACS 已有 kotlinx-coroutines）外，全部用 Java（跨 Kotlin/Java 插件与二进制稳定）。

```java
// com.tom.rv2ide.plugins.services.LlmInferenceService
public interface LlmInferenceService {
    void registerBackend(LlmBackend backend);
    void unregisterBackend(String backendId);
    List<LlmBackend> getAvailableBackends();
    LlmBackend getBackend(String backendId);
    boolean isBackendAvailable(String backendId);
    default String getPreferredBackendId() { return null; }
    default void addBackendChangeListener(BackendChangeListener l) {}
    default void removeBackendChangeListener(BackendChangeListener l) {}
    default void notifyBackendChanged(String backendId) {}
    CompletableFuture<LlmResponse> generateCompletion(String prompt, LlmConfig config);
    void generateStreaming(String prompt, LlmConfig config, StreamCallback callback);
    void generateStreamingWithTools(String prompt, List<ChatMessage> history,
            LlmConfig config, List<ToolDefinition> tools, ToolStreamCallback callback);
    CompletableFuture<LlmResponse> generateWithHistory(List<ChatMessage> history,
            String prompt, LlmConfig config);
    CompletableFuture<float[]> getEmbeddings(String text, String backendId);
    void cancelGeneration();

    interface LlmBackend { /* 同 CoGo，getId/getName/isAvailable/generate*/ }
    interface ToolCallingBackend extends LlmBackend { /* generateStreamingWithTools */ }
    interface HistoryCapableBackend extends LlmBackend { /* generateStreamingWithHistory */ }
    interface CancellableBackend extends LlmBackend { void cancelStreaming(); }
    interface ConfigurableBackend extends LlmBackend { String getSettingsFragmentClassName(); }
    interface ContextWindowReportingBackend extends LlmBackend { int getContextWindowTokens(); }
    interface EmbeddingBackend extends LlmBackend { /* 批量嵌入 */ }
    interface EmbeddingModelSelectable extends EmbeddingBackend { void setEmbeddingModelId(String id); }
    interface StatusReportingBackend extends LlmBackend { CapabilityStatus getStatus(); String getStatusMessage(); }
    interface ActiveModelReportingBackend extends LlmBackend { String getActiveModelName(); }
    interface WebSearchBackend extends LlmBackend { boolean canSearchWeb(); }

    class ChatMessage { /* Role USER/ASSISTANT/SYSTEM/TOOL, content, toolCallId, toolName */ }
    class LlmConfig { /* backendId, modelName, temperature, maxTokens, stopSequences, systemPrompt, extraParams */ }
    class LlmResponse { /* success, text, error, failureKind, tokensGenerated, timeMs */ }
    class ToolDefinition { /* name, description, parametersSchema */ }
    class ToolCallRequest { /* callId, name, args */ }
    class SystemPromptRequest { /* tools, toolCallSyntax, exampleFilePath */ }
    interface StreamCallback extends ErrorCallback { void onToken(String); void onComplete(LlmResponse); }
    interface ToolStreamCallback extends StreamCallback { /* onToolCall(...) */ }
    interface ErrorCallback { void onError(String); default void onError(String, FailureKind) {} }
    enum FailureKind { /* 同 CoGo */ }
}
```

```java
// com.tom.rv2ide.plugins.services.ToolSourceRegistry
public interface ToolSourceRegistry {
    int CONTRACT_VERSION = 1;
    List<ToolSource> getToolSources();
    void registerToolSource(ToolSource source);
    void unregisterToolSource(ToolSource source);
    void notifyToolsChanged(String providerId);
    default void notifyToolSourceStatusChanged(String providerId) {}
    default void addToolSourceListener(ToolSourceListener l) {}
    default void removeToolSourceListener(ToolSourceListener l) {}

    interface ToolSource {
        String getDisplayName();
        String getProviderId();
        List<ToolSpec> listTools();
        CompletableFuture<ToolOutcome> invoke(ToolInvocation invocation);
        default void cancel(String callId) {}
    }
    interface ToolSpec {
        String getName();
        String getDescription();
        default Map<String, Object> getParametersSchema() { return Collections.emptyMap(); }
        default boolean isReadOnly() { return false; }
        default boolean requiresApproval() { return true; }   // 第三方默认要审批
    }
    interface ToolInvocation {
        String getCallId();
        String getToolName();
        Map<String, Object> getArguments();                  // 仅 JDK 值类型
        default String getProjectRoot() { return null; }
    }
    interface ToolOutcome { String getOutput(); default String getErrorMessage() { return null; } boolean isSuccess(); }
    interface StatusReportingToolSource extends ToolSource { CapabilityStatus getStatus(); String getStatusMessage(); }
    interface GroupedToolSource extends ToolSource { List<ToolGroup> getToolGroups(); }
    interface ToolGroup { String getDisplayName(); String getId(); List<String> getToolNames();
        default CapabilityStatus getStatus() { return CapabilityStatus.AVAILABLE; }
        default String getStatusMessage() { return null; } }
    interface ToolSourceListener { void onToolSourcesChanged(String providerId);
        default void onToolSourceStatusChanged(String providerId) { onToolSourcesChanged(providerId); } }
}
```

`ai.prompt`、`KeystoreSecretStore`、`ServerUrl`、`LlmBackendRegistration` 按 CoGo 源码逐类移植（保持签名与语义；仅改包名/日志实现/必要的 ACS 偏好接入）。`PromptConfigStore` 的协程与日志：CoGo 用 `kotlinx.coroutines` + `slf4j`；ACS 已有协程，日志改用 ACS 的 `logging/logger` 或保留 slf4j（确认 `core/plugin-api` 依赖面）。

### 4.3 ACS 适配层设计

#### 4.3.1 模型后端适配（`core/ai-protocol`）

新增 `PluginBackendProtocol implements ModelProtocol`：

| ACS 侧 | 契约侧 | 说明 |
|---|---|---|
| `ModelConfig`（id/providerLabel/baseUrl/apiKey/modelId/contextSize/slotRole/extraHeaders…） | `LlmConfig`（backendId/modelName/temperature/maxTokens/stopSequences/systemPrompt/extraParams） | **插件后端自持 baseUrl/apiKey/模型清单**（通过自己的设置页 + `KeystoreSecretStore`），`ModelConfig.baseUrl/apiKey` 对插件后端不使用；`backendId` 取 `ProviderConfig.pluginBackendId`；`modelName` = `modelId`；`contextSize` 可来自 `ContextWindowReportingBackend` |
| `List<ModelMessage>` | `List<ChatMessage>` | 角色/内容/toolCallId/toolName 映射；**只传 JDK 值类型** |
| `ModelStreamCallback` | `StreamCallback`/`ToolStreamCallback` | `onTextDelta` ↔ `onToken`；完成/错误映射到 `LlmResponse`/`FailureKind` |
| `ModelCancellationToken` | `CancellableBackend.cancelStreaming()` / `LlmInferenceService.cancelGeneration()` | 取消时仍需让 future/回调到达终态 |
| `ModelProtocol.supportsNativeTools` | `backend instanceof ToolCallingBackend` | 是则走原生工具调用，否则走 ACS 既有文本工具解析（`ToolCallTextParser`） |
| `ModelProtocol.supportsDedicatedCompression` | 无对应（插件后端暂不参与专用压缩） | 默认 false |
| `ModelProtocol.supportsImageGeneration` | 无对应（可选后续扩展接口） | 默认 false |
| `ProviderPresets` 预设 | 插件后端清单 | `ModelProtocolFactory` 按 `ProviderConfig.source` 选择：`BUILTIN` → 现有协议；`PLUGIN` → `PluginBackendProtocol` |

**推理内容（reasoning）缺口**：ACS 有 `DeepseekReasoningStrategy`/`KimiReasoningStrategy` 等与 `onReasoningDelta`，CoGo `LlmInferenceService` 契约**没有** reasoning 回调。移植时：
- 方案 A（推荐）：在 ACS 契约中加**加法式**可选接口 `ReasoningCapableBackend extends LlmBackend` + `ReasoningStreamCallback extends StreamCallback { onReasoningDelta(String) }`；插件可选实现，不破坏 CoGo 同形契约。
- 方案 B：插件后端暂不支持 reasoning 增量（仅输出正文），在 UI 标注。

**状态与选择**：
- `HostLlmInferenceService` 维护 `backendId -> LlmBackend`、监听器、`preferredBackendId`；`StatusReportingBackend.getStatus()` 映射为 UI 能力标签（AVAILABLE/CONNECTING/DEGRADED）。
- `AgentModelConfigs`/模型选择器把 `ProviderConfig`（内置 + 插件）合并展示；`ProviderConfig` 增加：

```java
enum Source { BUILTIN, PLUGIN }
final Source source;            // JSON 缺省 = BUILTIN，向后兼容
final String pluginBackendId;   // source == PLUGIN 时有效
```

- `ProviderPresets` 不动；新增 `PluginBackendPresets.toConfig(LlmBackend)`：从 `getId/getName/isAvailable/StatusReportingBackend/ContextWindowReportingBackend/ActiveModelReportingBackend/ConfigurableBackend` 组装 `ProviderConfig`。
- 插件后端设置页：`ConfigurableBackend.getSettingsFragmentClassName()`（由 01 号插件加载器实例化，宿主 `SettingsExtension` 注入到 Agent 设置页）；`LlmBackendRegistration` 监听该插件 prefs 变化 → `notifyBackendChanged` → 宿主刷新 `ProviderConfig`。

#### 4.3.2 工具来源适配（`core/ai-tool`）

新增 `PluginToolSourceAdapter extends BaseTool`（每个 `ToolSpec` 一个实例）：

| ACS 侧 | 契约侧 | 说明 |
|---|---|---|
| `getName()` | `ToolSpec.getName()` | 为避免冲突，注册进 `ToolRegistry` 时用命名空间：`plugin__<providerId>__<toolName>`（保留原 `toolName` 传给 `ToolInvocation`；`ToolNames` 不加别名） |
| `getDescription()` | `ToolSpec.getDescription()` | 直传 |
| `getParameters()` | `ToolSpec.getParametersSchema()` | `Map<String,Object>` → `JSONObject`（递归只含 JDK 值类型）；空 map → 无参 schema |
| `ToolCategory` | 无（新增分类 `PLUGIN` 或 `EXTERNAL`） | `ToolDisplayCategory` 可加 `PLUGIN` |
| `needsConfirmation()` | `ToolSpec.requiresApproval()`（默认 true） | 与 `ToolPermissionService` 结合：第三方工具默认每次确认；用户可加 `RunApprovedRuleStore` 规则；只读工具（`isReadOnly()`）可并行 |
| `isConcurrencySafe()` | `ToolSpec.isReadOnly()` | |
| `execute(JSONObject input, ToolContext ctx)` | `ToolSource.invoke(ToolInvocation)` | `ToolInvocation`：`callId` = `ToolContext.toolCallId`；`arguments` = 递归转成 JDK 类型；`projectRoot` = `ToolContext.openProjectPath`（有项目时）；`toolName` = 原 `ToolSpec.getName()` |
| 返回 `ToolResult` | `ToolOutcome` | `isSuccess()` → `error` 标志；`getOutput()` → content；`getErrorMessage()` 非空时拼入错误信息；`ToolResult` 的 diff/image 字段留空 |
| `ToolContext.CancellationSignal` | `ToolSource.cancel(callId)` | 取消时调用；要求插件 future 到达终态 |
| 生命周期 | `ToolSourceListener` | `HostToolSourceRegistry` 在 register/unregister/notifyToolsChanged 时通知 `PluginToolBridge` 重新同步 `ToolRegistry`（注册/移除适配器） |
| 分组/状态 | `GroupedToolSource`/`StatusReportingToolSource`/`ToolGroup`/`CapabilityStatus` | 供助手工具面板分组与健康标签；状态读取必须便宜、非阻塞 |

**命名与权限**：
- `ToolRegistry` 现有 `ALIASES` 只覆盖内置工具；插件工具**不进入别名表**，防止模型把 `read` 解析到第三方工具。
- `ToolPermissionService.canExecuteTool` 需识别 `PLUGIN` 来源：默认 `needsConfirmation = true`；无项目绑定/无权限时不暴露该工具。
- 工具清单变化（`notifyToolsChanged`）在 Agent 下一轮工具列表构建时生效；进行中的调用不受影响。

#### 4.3.3 提示词引擎（`ai.prompt`）

- 阶段 1–3：插件后端/工具插件使用 `ai.prompt` 读自己的 `assets/prompts/agent.yml`（与 CoGo 一致）。
- 阶段 4（可选）：ACS 内置 `PromptTemplates` 保留；增加 `PromptTemplateEngine` 适配器，让内置模板也能用 `{{#}}`/`{{^}}` 与 `PromptText` 严格校验；或逐步把 `PromptTemplates` 的默认文本迁到 assets YAML。**不强制**——ACS 的 `PromptRenderer`/`PromptTemplateStore` 已可用。

#### 4.3.4 密钥存储与迁移（`core/app`）

- `ProviderConfigStore` 写入时：
  - `apiKey` 非空 → `KeystoreSecretStore(alias = "acs_ai_provider_" + providerId + "_v1").encrypt(apiKey)`，存 `enc:v1:...`；
  - `apiKey` 为空保持空；
  - alias 必须**每 provider 独立且稳定**（跨版本不可改）。
- 读取时：`readAndMigrate`（或 `decrypt` + 迁移逻辑）：
  - 旧明文（无 `enc:v1:` 前缀）→ 读出后立即写回密文（原子替换 `providers.json`）；
  - `Unreadable` → 清空该 key 并在 UI 提示「密钥已失效，请重新输入」；
  - `Unavailable` → 保留密文，提示「暂时无法读取，稍后重试」，**不要**删 key；
  - `Absent` → 正常空值。
- 兼容旧 `migrateLegacyKeys()`（prefs → providers.json）：迁移后再走加密。
- 其它插件凭据（MCP token、插件后端 key）统一走 `KeystoreSecretStore`，每个调用方一个 alias。
- 注意：`ProviderConfigStore` 目前是 JSON 文件（非 prefs）；`KeystoreSecretStore` 的 `write/readAndMigrate` 面向 `SharedPreferences`。ACS 适配两种选择：
  1. 把加密后的字符串仍存 JSON（直接用 `encrypt/decrypt`，自己处理四态），并保留 `Stored` 语义；
  2. 或把密钥搬到专用 SharedPreferences（`readAndMigrate`），JSON 只存占位/元数据。
  推荐 1（改动最小、原子写已具备），但 `Stored` 四态与 alias 锁仍复用；`KeystoreSecretStore` 增加 `decryptOrState()` 或把 `readStored` 暴露为 public（移植时加一个 `Stored decryptStored(String?)` 方法，属于加法）。

#### 4.3.5 URL 校验（`core/app` + 插件）

- `ProviderConfig` 编辑/保存时：`ServerUrl.parse(baseUrl)`；`Invalid` → 拒绝并给原因；`PUBLIC && isCleartext` → 默认阻止（或强警告 + 显式「允许明文」开关，策略由 ACS 定，参考现有 `UrlPolicy.relaxedHttpEnabled`）；`LOOPBACK`/`PRIVATE_NETWORK` 明文允许（本地 Ollama/LM Studio 场景）。
- `McpServers` 配置同样接入；插件侧建议使用 `ServerUrl` 统一判定。
- 与现有 `UrlPolicy` 的关系：`UrlPolicy` 保留给内部网络调用；`ServerUrl` 是插件可见的契约。阶段 3 可让 `UrlPolicy` 复用 `ServerUrl` 的解析结果，消除两套规则。

#### 4.3.6 装配与生命周期（无 Koin）

- `IDEApplication`/现有初始化处构造 `HostLlmInferenceService` 与 `HostToolSourceRegistry`，注册到 `SharedServices`（01 号提供）与 `PluginContext` 服务表。
- 插件 `activate()`：
  - 后端插件：`LlmBackendRegistration(context, preferences = { context.getPluginSharedPreferences("...") }, watchedKeys, ...).start(backend)`；
  - 工具插件：`SharedServices.get(ToolSourceRegistry.class)?.registerToolSource(source)`，`deactivate()` 时 `unregisterToolSource`。
- `AgentOrchestrator`/`AgentSession`：只通过 `ModelProtocolFactory`/`ToolRegistry` 感知插件，主循环不改；`ProviderConfigStore` 监听插件变更刷新模型清单。
- `LlmBackendRegistration.AI_CORE_PLUGIN_ID` 在 ACS 改为宿主服务标识（例如 `com.tom.rv2ide.ai.host`，作为 `SharedServices` 的 provider id），保持「provider 重启后重注册」语义。

### 4.4 关键流程

1. **后端注册 → 使用**
   `plugin activate()` → 解析 `LlmInferenceService`（`SharedServices` 优先）→ `registerBackend` → `HostLlmInferenceService` 通知 `BackendChangeListener` → `PluginBackendPresets` 更新 `ProviderConfig`（source=PLUGIN）→ Agent 设置/模型选择器出现 → 用户选择 → `AgentOrchestrator` 构建 `ModelConfig` → `ModelProtocolFactory` 选 `PluginBackendProtocol` → `generateStreaming` / `generateStreamingWithTools` → `StreamCallback` → ACS `ModelStreamCallback`。
2. **工具注册 → 调用**
   `plugin activate()` → `registerToolSource` → `HostToolSourceRegistry` → `PluginToolBridge` 同步 `ToolRegistry`（命名空间化 `BaseTool`）→ `AgentSession` 下一轮工具列表 → 模型发起调用 → `ToolExecutor` → `PluginToolSourceAdapter.execute` → `ToolSource.invoke` → `ToolOutcome` → `ToolResult` → 回填会话；期间 `requiresApproval` 由 `ToolPermissionService` 触发确认。
3. **密钥迁移**
   `ProviderConfigStore.load()` → 发现明文 `apiKey` → `KeystoreSecretStore.encrypt` → 原子重写 `providers.json`；Keystore 失效 → UI 提示重新输入；暂时不可达 → 保留密文重试。
4. **取消**
   用户停止 → `ModelCancellationToken` → `PluginBackendProtocol` → `CancellableBackend.cancelStreaming()`/`cancelGeneration()`；工具 → `ToolContext.CancellationSignal` → `ToolSource.cancel(callId)`。

### 4.5 与其它专题的依赖

| 专题 | 依赖关系 |
|---|---|
| 01 插件体系 | **强依赖**：`SharedServices`、`PluginContext`、`SettingsExtension`、`PluginPermission`、`.cgp` 加载、`min_ide_version`、classloader 隔离。AI 契约放在 `core/plugin-api`。 |
| 03 命令与键位 | 弱依赖：聊天快捷键/命令面板可调用插件命令（`IdeCommandService`）。 |
| 04 离线文档 | 弱依赖：插件文档/tooltip 贡献（`DocumentationExtension`），AI 插件帮助页可进 documentation.db。 |
| 06 模板 | 弱依赖：模板可附带 `assets/prompts/*.yml`（`.cgt` 内）。 |
| 07b 工程化 | 测试 harness、实验开关（AI 插件后端可先挂实验开关）。 |

---

## 5. 分阶段实施计划

> 每个阶段必须端到端闭环；「完成态」是验收口径；未列入当前阶段的组件必须**明确不做**，不得留半截实现。

### 阶段 0 — 前置：插件基础设施（依赖 01 号）
- 交付：`core/plugin-api` 基础（`IPlugin`、`PluginContext`、`SharedServices`、`ServiceRegistry`、`PluginLifecycleListener`、`PluginLogger`、`PluginPermission`）、`plugin-manager` 加载/生命周期、`.cgp` 打包最小闭环。
- 完成态：能安装/启用/禁用/卸载一个空插件；`SharedServices` 可注册/查找。
- 禁止半成品：无权限模型的加载器、无法卸载的插件、无示例 `.cgp` 均不算完成。

### 阶段 1 — 可插拔 LLM 后端闭环
- 交付：
  - `LlmInferenceService` + `LlmBackend` + 全部能力接口 + 值类型 + `CapabilityStatus`；
  - `ai.prompt` 引擎（Engine/Loader/Store/Document/Object/Text/Source）；
  - `LlmBackendRegistration`；
  - `HostLlmInferenceService`；
  - `core/ai-protocol`：`PluginBackendProtocol` + `ModelProtocolFactory` 分支 + `PluginLlmAdapters`；
  - `core/app`：`ProviderConfig` 增 `source/pluginBackendId`，`PluginBackendPresets`，模型选择器合并；
  - 示例后端插件 `samples/plugins/ai-echo-backend`（或 `ai-openai-compatible`），实现 `LlmBackend` + `ToolCallingBackend`（可选）+ `ConfigurableBackend` 设置页 + `LlmBackendRegistration`。
- 完成态：
  1. 安装示例 `.cgp` → Agent 设置出现该后端与模型 → 选择后 Agent 会话完成一次流式回复；
  2. 取消按钮能让生成停止（`CancellableBackend`）；
  3. 禁用/重新启用插件后后端自动重注册（不重启 App）；
  4. 卸载插件后该后端从清单消失，已选它的会话给出明确错误而非崩溃；
  5. 后端设置页可改模型/URL 并即时反映到能力状态。
- 禁止半成品：只做 `generate` 不做流式；只支持新会话不支持已有会话；不做取消；不做重注册；不做错误提示。

### 阶段 2 — 可插拔工具来源闭环
- 交付：
  - `ToolSourceRegistry` + 全部嵌套类型；
  - `HostToolSourceRegistry` + `PluginToolBridge` + `PluginToolSourceAdapter` + `PluginToolPermissionPolicy`；
  - `ToolRegistry` 扩展外部来源注册/同步、`ToolCategory.PLUGIN`/`ToolDisplayCategory.PLUGIN`；
  - 示例工具插件 `samples/plugins/ai-echo-tools`（至少 2 个工具，一个只读、一个需审批）；
  - （可选）把 MCP 插件形态跑通（`AI-Agent-MCP` 风格，`GroupedToolSource` + `StatusReportingToolSource`）。
- 完成态：
  1. 插件工具出现在 Agent 工具清单（按 provider 分组、显示状态）；
  2. Agent 调用插件工具 → 结果回填会话；错误能回到模型/用户；
  3. 默认每次审批；用户确认后执行；只读工具可并行；
  4. 取消进行中的工具调用（`cancel(callId)`），future 到达终态；
  5. 禁用/卸载插件后工具从 `ToolRegistry` 移除，进行中的会话不崩；
  6. 工具名冲突不会覆盖内置工具（命名空间）。
- 禁止半成品：只注册不执行；不接审批；不处理卸载；不把 `ToolOutcome` 错误映射回 `ToolResult`。

### 阶段 3 — 安全与设置闭环
- 交付：
  - `KeystoreSecretStore` + `SecretKeySource`；
  - `ProviderConfigStore` 加密存储 + 旧明文迁移 + `Unreadable`/`Unavailable` UI；
  - `ServerUrl`/`NetworkLocality` 完整移植 + `ProviderConfig`/`McpServers` 校验接入（与 `UrlPolicy` 统一）；
  - `ai.ui`（`SecretRevealController`、`PaneStyling`）；
  - 能力状态 UI（`CapabilityStatus` 标签、状态变化监听）；
  - 插件设置页接入（`SettingsExtension` + `ConfigurableBackend`）。
- 完成态：
  1. 已有明文 API key 首次读取自动迁移为 `enc:v1:`，重启后仍可用；`providers.json` 不再含明文；
  2. Keystore 失效/暂时不可达给出不同提示与恢复路径；
  3. 公网明文 URL 被拒绝或需显式允许；loopback/私网明文可用；
  4. 后端/工具来源状态标签实时更新（AVAILABLE/CONNECTING/DEGRADED）；
  5. 所有插件凭据使用独立 alias。
- 禁止半成品：只加密新 key 不迁旧 key；只做 `ServerUrl` 不给 UI 校验；状态标签写死。

### 阶段 4 — 生态、兼容与治理闭环
- 交付：
  - `plugin-api.api` 二进制快照 + CI 校验；`PLUGIN_API_CHANGELOG.md`；`docs/plugin-api.md` 风格的契约与兼容政策文档；
  - 示例插件构建/打包/发布文档（`.cgp` 产物、`min_ide_version` 门槛）；
  - 契约单测移植（见 §6）；
  - 可选：`PromptTemplateEngine` 适配内置 `PromptTemplates`；把部分 `ProviderPresets` 迁为插件（长期）；
  - 可选：`ReasoningCapableBackend` 加法式扩展（ACS 推理增量）。
- 完成态：契约快照/兼容测试进 CI；示例插件可独立构建并在真机安装使用；文档覆盖「如何写一个 ACS AI 后端/工具插件」。
- 禁止半成品：API 无快照/无变更记录；示例插件不可独立构建；文档只写概念不写可运行步骤。

---

## 6. 测试与验收标准

### 6.1 契约单测（可直接移植 CoGo `plugin-api/src/test`）

| 测试 | 覆盖 |
|---|---|
| `LlmInferenceServiceTest.java` | 注册/注销/查找/监听/偏好后端/能力判断 |
| `ToolSourceRegistryTest.java` | 注册/替换/按实例注销/监听/分组/状态 |
| `LlmBackendRegistrationTest.kt` | provider 重启重注册、prefs 变化通知、幂等 stop |
| `PromptTemplateEngineTest.kt` | `{{}}`/`{{#}}`/`{{^}}`/转义/严格报错/`FIRST`/`LAST`/嵌套深度 |
| `PromptConfigLoaderTest.kt` | `agent.yml` + include、重复/非法 include、合并来源 |
| `PromptConfigObjectTest.kt` | 未知键拒绝、类型错误、label 定位 |
| `PromptConfigStoreTest.kt` | reload/preload/并发等待/clear |
| `KeystoreSecretStoreTest.kt` | 加解密、`enc:v1:`、四态、迁移、alias 隔离 |
| `ServerUrlTest.kt` + `net/*Test.kt` | 解析/分类/IPv4/IPv6/CIDR/非法输入/端口/大小写 |
| `InterfaceDefaultMethodsTest.kt` | 契约演化（default 方法/接口继承）防回归 |

### 6.2 ACS 适配层测试

- `PluginLlmAdaptersTest`：`ModelConfig` ↔ `LlmConfig`、`ModelMessage` ↔ `ChatMessage`（含 tool 结果/role）、`ModelStreamCallback` ↔ `StreamCallback`、取消信号。
- `PluginBackendProtocolTest`：流式转发、错误 `FailureKind` 映射、工具调用（native vs 文本解析）、`isAvailable`/状态。
- `PluginToolSourceAdapterTest`：schema 转换（JDK Map → JSONObject）、参数递归校验、`ToolOutcome` → `ToolResult`、`requiresApproval` 默认 true、只读并行、取消。
- `PluginToolBridgeTest`：注册/注销/`notifyToolsChanged` 与 `ToolRegistry` 同步、命名空间冲突、卸载清理。
- `ProviderConfigStoreEncryptionTest`：明文迁移、原子写、`Unreadable`/`Unavailable` 分支、重启后可用。
- `ProviderUrlValidatorTest`：loopback/私网/公网/明文/非法。

### 6.3 真机验收（黑鲨 `9c18cb30`，Android 10 / SDK 29）

- 安装示例 `.cgp` → 在 Agent 设置里选择插件后端 → 新建会话 → 发送消息 → 日志/界面证明流式输出；取消；重启 App 后仍可用。
- 安装示例工具插件 → 工具清单出现 → 触发一次工具调用 → 审批弹窗 → 确认 → 结果回填；再测拒绝路径；卸载插件后工具消失。
- 密钥迁移：预置明文 `providers.json` → 启动 → 检查文件已变为 `enc:v1:`，重启后仍能调用。
- 验收按 ACS 既有惯例：**以日志触发为准**（注入/开关类功能必须看到实际日志），UI 操作用 `android-ui-test` 技能，不手写 adb 坐标。

### 6.4 验收总表

| 阶段 | 必须通过的验收 |
|---|---|
| 1 | 安装插件后端 → 流式回复 → 取消 → 重注册 → 卸载降级 |
| 2 | 安装工具插件 → 分组/状态 → 调用/审批/拒绝 → 取消 → 卸载清理 |
| 3 | 明文密钥迁移 → 四态提示 → URL 明文拦截 → 能力状态刷新 |
| 4 | API 快照/兼容 CI → 示例插件独立构建 → 文档可执行 |

---

## 7. 风险、取舍与未决问题

1. **Classloader 隔离**：跨边界必须只用 JDK 值类型。ACS 的 `ToolInfo`/`ToolResult` 用 `org.json.JSONObject`，适配层内部转换，**不要把 `JSONObject` 传进契约**。
2. **双轨并存 UX**：内置 `ProviderPresets` 与插件后端同屏展示，需明确区分来源（标签/分组）与错误语义；避免两套设置页体验分裂。
3. **契约未冻结**：CoGo 自己也说 API 未冻结。ACS 移植后应尽快建立 `plugin-api.api` 快照 + 兼容测试 + 变更日志；每次变更必须刻意、有记录、优先加法。
4. **Reasoning 增量缺口**：CoGo 契约无 reasoning 回调，ACS 有；用加法式可选接口解决，不要改 `LlmBackend` 已有方法。
5. **密钥迁移风险**：Keystore 失效（恢复/换机/重设锁屏）会 `Unreadable`；必须保留「重新输入」路径，不能静默丢 key 或误报 `Unavailable` 为失效。alias 必须按 provider 固定且跨版本稳定。
6. **插件信任边界**：AI 插件可访问文件/网络/命令，依赖 01 号权限模型 + `requiresApproval` 默认 true + 用户安装即授权；MCP 工具默认关闭（CoGo 的做法值得照搬）。
7. **工具命名冲突与权限**：插件工具必须命名空间化，不能进 `ToolRegistry.ALIASES`；第三方工具默认需确认，不继承内置只读白名单。
8. **无 Koin 的装配**：宿主服务用现有初始化点手工构造并注册到 `SharedServices`；避免引入 DI 框架。
9. **HTTP 直连教训**：插件后端应避免自带 OkHttp/SDK 版本冲突（CoGo 各后端用 `HttpURLConnection`）；ACS 适配层应在插件文档中写明。
10. **API key 读取路径**：`ProviderConfigStore` 是 JSON 文件而非 SharedPreferences；移植 `KeystoreSecretStore` 时需保留 `Stored` 四态与 alias 锁，或明确搬入 prefs 的迁移方案（§4.3.4 推荐方案 1）。
11. **未决问题**：
    - 是否把 ACS 的 Agent 本身也做成插件（CoGo 形态）？当前建议**不做**（成本高、收益低），只把后端与工具来源插件化。
    - `ConfigurableBackend` 的 `getSettingsFragmentClassName()` 在 ACS 无插件 UI 容器时如何承载？依赖 01 的 `SettingsExtension`/`PluginFragmentFactory`，阶段 3 再定。
    - ACS 的模型槽位（main/haiku/sonnet/opus）与插件后端的 `modelName` 如何映射？建议阶段 1 只支持 main，槽位后续扩展。
    - 是否把 `PromptTemplateEngine` 用于内置 `PromptTemplates`（阶段 4 可选项），避免维护两套模板语法。
12. **许可证**：CoGo 与 ACS 均为 GPL-3.0；移植代码保留文件头与出处注释；addons 仓库插件代码同许可证（移植前确认各文件头）。

---

## 8. 源码索引

### 8.1 CoGo（`CodeOnTheGo/`）

| 路径 | 说明 |
|---|---|
| `plugin-api/src/main/java/org/appdevforall/codeonthego/plugins/services/LlmInferenceService.java` | 模型后端路由契约（接口 :18；方法 :29/:34/:45/:58/:74/:92/:100/:110/:125/:136/:159/:167/:178/:186） |
| 同文件 :194/:217/:231/:241/:309/:317/:336/:367/:437/:469/:494/:509/:532/:632/:673/:766/:791/:815/:861/:895/:931/:997 | 能力接口/值类型 |
| `plugin-api/src/main/java/org/appdevforall/codeonthego/plugins/services/ToolSourceRegistry.java` | 工具来源契约（:22/:30/:49/:57/:68/:76/:98/:103/:117/:145/:201/:247/:281/:335/:362/:395/:407） |
| `plugin-api/src/main/java/org/appdevforall/codeonthego/plugins/services/CapabilityStatus.java` | `AVAILABLE/CONNECTING/DEGRADED`（:9） |
| `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/ai/LlmBackendRegistration.kt` | 后端注册样板（:32/:41/:56/:84/:102/:120） |
| `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/ai/prompt/PromptTemplateEngine.kt` | 模板引擎（:11/:13/:16/:38/:50/:56） |
| `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/ai/prompt/PromptConfigLoader.kt` | YAML 加载（:13/:18/:25/:27） |
| `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/ai/prompt/PromptConfigStore.kt` | 配置缓存（:16/:34/:53/:84/:121/:129） |
| `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/ai/prompt/PromptConfigObject.kt` | 严格键读取（:12/:20/:34/:64） |
| `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/ai/prompt/PromptConfigSource.kt` | `PromptConfigSource`/`AssetPromptConfigSource` |
| `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/security/KeystoreSecretStore.kt` | 密钥库（:25/:64/:66/:69/:73/:81/:88/:134/:170/:185/:223） |
| `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/net/ServerUrl.kt` | URL 解析（:17/:27/:62） |
| `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/net/NetworkLocality.kt` | 三类网络位置（:7） |
| `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/PluginContext.kt` | 插件上下文/服务注册（:11/:26/:37/:53/:63/:78/:103/:112/:120/:128/:149/:217） |
| `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/services/IdeServices.kt` | 宿主服务接口（含 `SharedServices` 同文件） |
| `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/services/IdeCommandService.kt` 等 | 其他宿主服务 |
| `plugin-api/src/test/...` | 契约单测（LlmInferenceServiceTest、ToolSourceRegistryTest、LlmBackendRegistrationTest、PromptConfig*Test、KeystoreSecretStoreTest、ServerUrlTest 等） |
| `docs/plugin-api.md`、`docs/PLUGIN_API_CHANGELOG.md`、`plugin-api/api/plugin-api.api` | 契约/兼容政策/二进制快照 |
| `plugin-manager/.../loaders/PluginLoader.kt` | `.cgp` 加载（`DexClassLoader`，manifest meta-data） |
| `plugin-manager/.../services/IdeCommandServiceImpl.kt` 等 | 宿主服务实现（`Ide*ServiceImpl`） |
| `docs/PLUGIN_AUTHORING.md` | 插件作者指南 |
| 外部 `appdevforall/addons` `plugins/AI-Core/` | Agent + 路由实现（`services/LlmInferenceServiceImpl.kt`、`ToolSourceRegistryImpl.kt`、`tool/AgentLoop.kt`、`handlers/*`、`prompt/*`、`capabilities/*`、`ChatFragment.kt`） |
| 外部 addons `plugins/AI-Agent-{Local,Gemini,Claude,OpenAI,MCP}/` | 后端/工具插件示例 |
| 外部 addons `plugins/{AI-Code-Suggestions,Speech-to-Text,Vector-Search}/` | `LlmInferenceService` 消费者 |

### 8.2 ACS（`android-acs/`）

| 路径 | 说明 |
|---|---|
| `core/ai-protocol/src/main/java/com/tom/rv2ide/ai/protocol/ModelProtocol.java` | 内置协议接口（:33） |
| `core/ai-protocol/src/main/java/com/tom/rv2ide/ai/protocol/ModelProtocolType.java` | 协议族枚举（:24） |
| `core/ai-protocol/src/main/java/com/tom/rv2ide/ai/protocol/ModelClient.java` | 重试/流式客户端 |
| `core/ai-protocol/src/main/java/com/tom/rv2ide/ai/protocol/ModelConfig.java` | 模型配置（baseUrl/apiKey/modelId/contextSize/slotRole…） |
| `core/ai-protocol/src/main/java/com/tom/rv2ide/ai/protocol/UrlPolicy.java` | 现有 URL 明文策略（:31） |
| `core/ai-tool/src/main/java/com/tom/rv2ide/ai/tool/ToolRegistry.java` | 内置工具注册表（:48） |
| `core/ai-tool/src/main/java/com/tom/rv2ide/ai/tool/ToolExecutor.java` | 工具执行（:42） |
| `core/ai-tool/src/main/java/com/tom/rv2ide/ai/tool/BaseTool.java` | 工具基类 |
| `core/ai-tool/src/main/java/com/tom/rv2ide/ai/tool/ToolPermissionService.java` | 权限/确认 |
| `core/ai-tool/src/main/java/com/tom/rv2ide/ai/tool/ToolContext.java` | 工具上下文/Ports |
| `core/ai-tool-api/src/main/java/com/tom/rv2ide/ai/tool/api/ToolInfo.java` / `ToolResult.java` | 工具信息/结果 |
| `core/ai-agent/src/main/java/com/tom/rv2ide/ai/agent/AgentSession.java` | Agent 主循环（:73） |
| `core/ai-agent/src/main/java/com/tom/rv2ide/ai/agent/prompt/PromptTemplates.java` | 内置 prompt 常量 |
| `core/ai-agent/src/main/java/com/tom/rv2ide/ai/agent/prompt/PromptTemplateStore.java` | 自定义模板存储 |
| `core/app/src/main/java/com/tom/rv2ide/artificial/agent/ProviderPresets.java` | 内置服务商预设（:45） |
| `core/app/src/main/java/com/tom/rv2ide/artificial/agent/ProviderConfig.java` | 服务商配置（:42） |
| `core/app/src/main/java/com/tom/rv2ide/artificial/agent/ProviderConfigStore.kt` | `files/ai/providers.json` 读写（:42/:45/:72/:124/:134） |
| `core/app/src/main/java/com/tom/rv2ide/artificial/agent/AgentOrchestrator.java` | Agent 装配/会话编排（:139） |
| `core/app/src/main/java/com/tom/rv2ide/artificial/agent/AgentToolSettings.java` | 工具/权限设置 |
| `core/app/src/main/java/com/tom/rv2ide/artificial/agent/AgentModelConfigs.java` | 模型配置构建 |
| `core/app/src/main/java/com/tom/rv2ide/artificial/agent/McpServers.java` | MCP server 配置（可接 `ServerUrl`） |
| `core/app/src/main/java/com/tom/rv2ide/artificial/agent/FloatingAssistantView.kt` | 悬浮助手入口 |
| `core/app/src/main/java/com/tom/rv2ide/handlers/AgentRequestHandler.kt` | ChatFragment agent 渲染 |
| `core/app/src/main/java/com/tom/rv2ide/ssh/KeystoreCipher.kt` | 现有 Keystore 加密（SSH 用，可参考/复用） |
| `assistant/engine/build.gradle.kts` | 独立助手依赖 `projects.core.aiAgent` |
| `docs/ai-agent-port/` | ACS AI agent 既有移植文档（上下文） |
