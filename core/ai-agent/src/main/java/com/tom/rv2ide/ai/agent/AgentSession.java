/*
 * This file is part of AndroidCodeStudio.
 *
 * Adapted from LineCode Pro (https://github.com/LangLang03/LineCodePro),
 * licensed under the GNU General Public License v3.0 or later.
 * Modifications for AndroidCodeStudio are licensed under the same terms.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ai.agent;

import com.tom.rv2ide.ai.protocol.AssistantModelMessage;
import com.tom.rv2ide.ai.protocol.ModelCancellationToken;
import com.tom.rv2ide.ai.protocol.ModelClient;
import com.tom.rv2ide.ai.protocol.ModelCompletionException;
import com.tom.rv2ide.ai.protocol.ModelCompletionResponse;
import com.tom.rv2ide.ai.protocol.ModelConfig;
import com.tom.rv2ide.ai.protocol.ModelMessage;
import com.tom.rv2ide.ai.protocol.ModelRequestOptions;
import com.tom.rv2ide.ai.protocol.ModelStreamCallback;
import com.tom.rv2ide.ai.protocol.SystemModelMessage;
import com.tom.rv2ide.ai.agent.context.AutoCompactGuard;
import com.tom.rv2ide.ai.agent.context.CompactionStatus;
import com.tom.rv2ide.ai.agent.context.ContextLimitDetector;
import com.tom.rv2ide.ai.agent.context.ProviderContextLimits;
import com.tom.rv2ide.ai.agent.context.RunContextManager;
import com.tom.rv2ide.ai.agent.context.TokenEstimator;
import com.tom.rv2ide.ai.agent.conversation.ConversationCompaction;
import com.tom.rv2ide.ai.tool.api.ToolCallTextParser;
import com.tom.rv2ide.ai.protocol.ToolModelMessage;
import com.tom.rv2ide.ai.protocol.UserModelMessage;
import com.tom.rv2ide.ai.tool.BaseTool;
import com.tom.rv2ide.ai.tool.ExceptionUtils;
import com.tom.rv2ide.ai.tool.ToolExecutor;
import com.tom.rv2ide.ai.tool.ToolRegistry;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.api.ToolCall;
import com.tom.rv2ide.ai.tool.api.ToolInfo;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 驱动一次 agent 对话的多轮工具调用循环。
 *
 * <p>循环语义：把系统提示词与用户请求发给模型 → 解析模型请求的工具调用 →
 * 逐个执行 → 把结果回灌进消息列表 → 再次请求模型，直到模型不再请求工具为止。
 *
 * <p><b>与上游的差异</b>：LineCode Pro 的 {@code runAgentLoop} 位于 app 模块的
 * {@code AgentExecutionController} 中，约 150 行内混合了 UI 渲染、进度会话、依赖注入与
 * 持久化调用，无法脱离 Android 测试。这里抽出纯逻辑版本：
 * <ul>
 *   <li>所有对外通知走 {@link AgentEvent} 事件流，不引用任何 UI 类型
 *   <li>工具调用与结果合并逻辑内联（上游在 Controller 里另有 {@code mergeToolCalls}）
 *   <li>保留上游的终止条件：取消、工具调用次数上限、总时长预算（默认关闭，见
 *       {@link #DEFAULT_TIME_BUDGET_MS}）
 * </ul>
 *
 * <p>本类不做重试——重试由协议层负责（{@code AbstractHttpModelProtocol} 内含退避重试）。
 * 循环层只关心「是否还要再来一轮」。
 */
public final class AgentSession {

  /**
   * 默认的总时长预算：0 表示**不限制**。
   *
   * <p><b>2026-10-15 由 30 分钟改为不限制</b>：30 分钟对长任务（大型重构、
   * 构建/测试循环）是硬切——用户只看到「已达到总时长预算」而任务半途而废，
   * 且往往恰好在接近完成时被切断。是否继续交由用户决定（随时可取消），
   * 单次工具超时与工具调用次数上限仍然各自生效。
   *
   * <p>保留该字段与构造参数：子类/测试可显式传入预算（&gt;0 时生效），
   * 循环的终止检查按 {@code timeBudgetMs > 0} 判断是否启用。
   */
  public static final long DEFAULT_TIME_BUDGET_MS = 0L;

  private final ModelClient modelClient;

  /**
   * 多 key 轮换的每尝试配置来源；null = 单 key（旧行为）。
   *
   * <p>volatile：由 Orchestrator 在会话创建后注入，运行中只读。轮换状态在
   * {@code KeyPool} 里（进程级共享），此处只持有入口。
   */
  private volatile com.tom.rv2ide.ai.protocol.AttemptConfigSource attemptConfigSource;

  /** 注入多 key 轮换来源；传 null 恢复单 key 行为。 */
  public void setAttemptConfigSource(
      com.tom.rv2ide.ai.protocol.AttemptConfigSource source) {
    this.attemptConfigSource = source;
  }

  private final ToolRegistry registry;
  private final ToolExecutor executor;
  private final long timeBudgetMs;

  /**
   * 拒绝重试开关（默认关）。
   *
   * <p>打开后模型正文命中拒答话术时按三段策略换问法重试（见
   * {@link RefusalRetryDetector}）。激活条件由 app 层控制——只有 REDTEAM 会话
   * 且 rt_refusal_retry 开启才置 true；普通会话保持 false，行为与从前完全一致。
   */
  private volatile boolean refusalRetryEnabled;

  /**
   * 入口（{@code maybeCompact}）是否已做过一次持久化压缩。
   *
   * <p>为 true 时 mid-run 压缩必须先重新积累足够新消息才允许触发——对齐 cc-haha
   * {@code MIN_TURNS_BETWEEN_AUTO_COMPACT} 的冷却语义：入口 AUTO 压缩刚把历史换成摘要，
   * 循环第一轮不该立刻再触发一次 MID_RUN 压缩（那会连续弹出两条「上下文已压缩」通知）。
   */
  private volatile boolean entryCompacted;

  /** 由编排层告知入口是否发生过压缩（须在 run 之前调用）。 */
  public void setEntryCompacted(boolean compacted) {
    this.entryCompacted = compacted;
  }

  /**
   * 自动压缩熔断状态（会话级，跨轮/跨运行共享）。
   *
   * <p>为 null 时保持旧行为（不做熔断判断）；编排层会注入同一会话共享的实例，
   * 使入口压缩与 mid-run 压缩共用连续失败 / rapid-refill 计数。
   */
  private volatile AutoCompactGuard autoCompactGuard;

  /** 注入自动压缩熔断状态（须在 run 之前调用）。 */
  public void setAutoCompactGuard(AutoCompactGuard guard) {
    this.autoCompactGuard = guard;
  }

  // ── 运行中消息注入（cc-haha queued_command 同款语义）──
  //
  // 用户在运行期间点「立即插入」时，消息**不打断当前轮**，而是进入本槽；循环在
  // 「所有工具执行完、下一轮请求之前」消费它——这是唯一安全的注入点：此刻 messages
  // 尾部是完整的 tool_result 集合，追加一条 user 消息不会让 tool_result 与 assistant
  // 消息交错（OpenAI 兼容协议容忍交错，但 Anthropic 的 tool_use/tool_result 配对
  // 依赖相邻性，半途插入会直接 400）。
  //
  // 线程：offerInject 由 UI/orchestrator 线程调用，poll 在循环线程——用锁而非
  // 无锁队列，因为还要与 acceptingInject 的翻转原子。

  private final Object injectLock = new Object();
  private final java.util.ArrayDeque<UserModelMessage> injectQueue = new java.util.ArrayDeque<>();

  /**
   * 系统通知槽（如「后台任务已完成」）。
   *
   * <p><b>为什么与用户注入分开</b>：两者的来源与渲染完全不同。用户注入要作为
   * {@link AgentEvent.Type#USER_MESSAGE} 上报，让 UI 画出用户气泡；而系统通知不是
   * 用户说的话，画成用户气泡会让人以为是自己发的。因此分两个槽，通知走 PROGRESS
   * 事件（UI 只显示一行提示），但同样在「工具执行完、下一轮请求前」这个安全点注入。
   */
  private final java.util.ArrayDeque<String> noticeQueue = new java.util.ArrayDeque<>();

  /** 本实例是否还能接收注入。run 收尾（含所有 return 路径）时翻 false。 */
  private boolean acceptingInject = true;

  /**
   * 投递一条系统通知（后台任务完成等）。返回是否被接受。
   *
   * <p>返回 false 表示本实例已收尾、没有循环会再读——调用方应改走「状态栏通知」
   * 之类的兜底路径，而不是把通知丢掉。
   */
  public boolean offerNotice(String text) {
    if (text == null || text.trim().isEmpty()) {
      return false;
    }
    synchronized (injectLock) {
      if (!acceptingInject) {
        return false;
      }
      noticeQueue.addLast(text);
      return true;
    }
  }

  /** 循环线程在安全边界取走一条通知；没有则返回 null。 */
  private String pollNotice() {
    synchronized (injectLock) {
      return noticeQueue.pollFirst();
    }
  }

  /**
   * 尝试投递一条运行中注入。返回是否被接受。
   *
   * <p><b>返回 false 时调用方必须回退</b>（把消息留在队列里）：本实例已收尾，
   * 没有循环会再读这个槽。
   */
  public boolean offerInject(String text) {
    return text != null && offerInjectMessage(new UserModelMessage(text, "", text, false));
  }

  public boolean offerInjectMessage(UserModelMessage message) {
    if (message == null || message.getContent().trim().isEmpty()) {
      return false;
    }
    synchronized (injectLock) {
      if (!acceptingInject) {
        return false;
      }
      injectQueue.addLast(message);
      return true;
    }
  }

  /** 循环线程在安全边界取走一条注入；没有则返回 null。 */
  private UserModelMessage pollInject() {
    synchronized (injectLock) {
      return injectQueue.pollFirst();
    }
  }

  /**
   * 取走**未被消费**的注入（运行收尾后调用）。
   *
   * <p>投递成功（offerInject 返回 true）但循环恰好已过最后一个检查点时，
   * 消息会留在这里。调用方（orchestrator）负责把它们放回队列——不取走的话
   * 这些消息就永久丢失了。
   */
  public List<String> drainLeftoverInjects() {
    List<String> result = new ArrayList<>();
    for (UserModelMessage message : drainLeftoverInjectMessages()) {
      result.add(message.getContent());
    }
    return result;
  }

  public List<UserModelMessage> drainLeftoverInjectMessages() {
    synchronized (injectLock) {
      List<UserModelMessage> leftover = new ArrayList<>(injectQueue);
      injectQueue.clear();
      return leftover;
    }
  }

  /**
   * 运行中注入的包装文案（cc-haha `wrapCommandText` 的 human 分支同款语义）。
   *
   * <p>包装文本只进本轮请求的 messages 数组；落盘与 UI 气泡都用**原文**——
   * 下轮运行 fold 历史时模型看到的是干净的用户消息，与 cc-haha 的瞬时 attachment 一致。
   */
  static String wrapInjectedUserMessage(String raw) {
    return "用户在你工作期间发来一条新消息：\n"
        + raw
        + "\n\n重要：完成当前任务后，你必须处理上面的用户消息，不要忽略它。";
  }

  /**
   * 系统通知的包装文案。
   *
   * <p>与用户注入的措辞刻意不同：通知是**事实陈述**（某个后台任务结束了），
   * 模型据此自行决定要不要处理（通常会用 {@code task_output} 看结果）。
   * 用「你必须处理」会强迫它在无关时也去处理，浪费轮次。
   */
  static String wrapNotice(String raw) {
    return "[系统通知]\n" + raw;
  }

  public AgentSession(ModelClient modelClient, ToolRegistry registry, ToolExecutor executor) {
    this(modelClient, registry, executor, DEFAULT_TIME_BUDGET_MS);
  }

  public AgentSession(
      ModelClient modelClient, ToolRegistry registry, ToolExecutor executor, long timeBudgetMs) {
    this.modelClient = modelClient;
    this.registry = registry;
    this.executor = executor;
    this.timeBudgetMs = timeBudgetMs;
  }

  /** 打开/关闭拒绝重试（app 层按「REDTEAM 模式 + rt_refusal_retry 开关」调用）。 */
  public void setRefusalRetryEnabled(boolean enabled) {
    this.refusalRetryEnabled = enabled;
  }

  /**
   * 运行循环直到模型不再请求工具或触发终止条件。
   *
   * @param config 模型配置（含 baseUrl / apiKey / modelId / 工具调用上限）
   * @param systemPrompt 系统提示词，通常由 {@link AgentPromptBuilder} 生成
   * @param userRequest 用户请求
   * @param toolContext 工具执行上下文（工作区、权限等）
   * @param cancellationToken 取消信号，可为 null
   * @param listener 事件接收者，可为 null
   * @return 循环结果，含最终文本与统计
   */
  public AgentRunResult run(
      ModelConfig config,
      String systemPrompt,
      String userRequest,
      ToolContext toolContext,
      ModelCancellationToken cancellationToken,
      AgentEvent.Listener listener) {
    return run(
        config, systemPrompt, userRequest, null, toolContext, cancellationToken, listener);
  }

  /**
   * 带历史的运行重载——用于续接既有会话。
   *
   * <p><b>为什么历史由调用方传入而非本类持有</b>：循环只负责"再跑一轮"的决策，
   * 不该知道消息从哪来（内存、文件、数据库）。持久化由调用方用 {@code listener}
   * 的事件流完成——每轮结束追加条目即可，循环无需改动。
   *
   * @param history 既有对话消息（由 {@code ConversationHistory.fold} 折叠而来），可为 null 或空
   */
  public AgentRunResult run(
      ModelConfig config,
      String systemPrompt,
      String userRequest,
      List<ModelMessage> history,
      ToolContext toolContext,
      ModelCancellationToken cancellationToken,
      AgentEvent.Listener listener) {
    return run(
        config, systemPrompt, userRequest, history, toolContext, cancellationToken, listener, null);
  }

  /**
   * 带上下文管理的运行重载——P0-2。
   *
   * <p><b>为什么上下文管理在循环内部而不在入口</b>：一轮对话里消息持续增长，入口处
   * 算好的预算在若干轮后可能已不足（尤其是一次读入大文件之后）。把裁剪放进循环，
   * 每次请求前都保证请求能发出去，长任务才不会跑到一半因超限失败。
   *
   * @param contextManager 上下文管理器；为 {@code null} 时不做裁剪与压缩（旧行为）
   */
  public AgentRunResult run(
      ModelConfig config,
      String systemPrompt,
      String userRequest,
      List<ModelMessage> history,
      ToolContext toolContext,
      ModelCancellationToken cancellationToken,
      AgentEvent.Listener listener,
      RunContextManager contextManager) {
    return run(
        config, systemPrompt, userRequest, history, toolContext, cancellationToken, listener,
        contextManager, null, null);
  }

  /**
   * 带附件与推理强度的运行重载。
   *
   * @param rawInputJson 多模态输入（图片等）的原始 JSON；{@code null} 表示纯文本。
   *     走 {@link UserModelMessage} 的第二个构造参数——两条协议序列化路径都会把它
   *     转成 image_url / image block，不需要各自特殊处理。
   * @param reasoningEffort 推理强度（off/low/medium/high 或空表示默认）；空值时由
   *     {@link ModelRequestOptions} 归一成 medium。
   */
  public AgentRunResult run(
      ModelConfig config,
      String systemPrompt,
      String userRequest,
      List<ModelMessage> history,
      ToolContext toolContext,
      ModelCancellationToken cancellationToken,
      AgentEvent.Listener listener,
      RunContextManager contextManager,
      String rawInputJson,
      String reasoningEffort) {
    return run(
        config, systemPrompt, userRequest, history, toolContext, cancellationToken, listener,
        contextManager, rawInputJson, reasoningEffort, null);
  }

  /**
   * 支持运行中途压缩（mid-run auto-compact）的全参重载。
   *
   * @param midRunCompactor 运行中途的历史压缩器；{@code null} 时不启用（旧行为：
   * 只靠逐轮裁剪）。启用后，用量超触发点时优先把最旧历史**摘要替换**而非直接丢弃，
   * 本地裁剪仍是最后兜底。见 {@link #tryCompactMidRun}。
   */
  public AgentRunResult run(
      ModelConfig config,
      String systemPrompt,
      String userRequest,
      List<ModelMessage> history,
      ToolContext toolContext,
      ModelCancellationToken cancellationToken,
      AgentEvent.Listener listener,
      RunContextManager contextManager,
      String rawInputJson,
      String reasoningEffort,
      MidRunCompactor midRunCompactor) {
    String prompt = userRequest == null ? "" : userRequest;
    return run(
        config, systemPrompt, new UserModelMessage(prompt, rawInputJson), history, toolContext,
        cancellationToken, listener, contextManager, reasoningEffort, midRunCompactor);
  }

  public AgentRunResult run(
      ModelConfig config,
      String systemPrompt,
      UserModelMessage userRequest,
      List<ModelMessage> history,
      ToolContext toolContext,
      ModelCancellationToken cancellationToken,
      AgentEvent.Listener listener,
      RunContextManager contextManager,
      String reasoningEffort,
      MidRunCompactor midRunCompactor) {
    return run(
        config, systemPrompt, userRequest, history, toolContext, cancellationToken, listener,
        contextManager, reasoningEffort, midRunCompactor, false);
  }

  public AgentRunResult run(
      ModelConfig config,
      String systemPrompt,
      UserModelMessage userRequest,
      List<ModelMessage> history,
      ToolContext toolContext,
      ModelCancellationToken cancellationToken,
      AgentEvent.Listener listener,
      RunContextManager contextManager,
      String reasoningEffort,
      MidRunCompactor midRunCompactor,
      boolean emitInitialUserMessage) {
    try {
      return runLoop(
          config, systemPrompt, userRequest, history, toolContext, cancellationToken, listener,
          contextManager, reasoningEffort, midRunCompactor, emitInitialUserMessage);
    } catch (com.tom.rv2ide.ai.tool.ToolExecutionScope.AuditFailure e) {
      if (cancellationToken != null) cancellationToken.cancel();
      return finish(listener, AgentEvent.failed(e.getMessage()), e.getMessage(), 0, 0);
    } catch (OutOfMemoryError oom) {
      // OOM 是 Error 不是 Exception，此前会一路冒到 UI 的 catch(Throwable)，用户看到的是
      // 「出错了：OutOfMemoryError — Failed to allocate a 22055512 byte allocation with
      // 19MB until OOM」——既看不懂，也没有任何可操作建议，而且整轮会话就此终止。
      //
      // 这里转成普通失败事件：agent 循环正常收尾、会话历史保持完整，用户可以接着
      // 压缩上下文或新建会话继续。**不在这里尝试恢复**——堆已经满了，任何额外分配
      // （包括拼装错误文案）都可能再次 OOM，因此提示文案用常量。
      return finish(
          listener,
          AgentEvent.failed(
              "内存不足，本轮已中止。建议：新建会话、压缩上下文，或关闭其他占用内存的应用后重试。"),
          "",
          0,
          0);
    } finally {
      // 收尾：关闭注入槽。此后 offerInject 一律拒绝——调用方（orchestrator）据此
      // 把消息留在队列里走正常排队路径。必须在 finally：本方法有多条 return
      // （取消/超限/超时/正常完成），漏掉任何一条都会让注入槽永远可写而无人消费。
      synchronized (injectLock) {
        acceptingInject = false;
      }
    }
  }

  private AgentRunResult runLoop(
      ModelConfig config,
      String systemPrompt,
      UserModelMessage userRequest,
      List<ModelMessage> history,
      ToolContext toolContext,
      ModelCancellationToken cancellationToken,
      AgentEvent.Listener listener,
      RunContextManager contextManager,
      String reasoningEffort,
      MidRunCompactor midRunCompactor,
      boolean emitInitialUserMessage) {

    List<ModelMessage> messages = new ArrayList<>();
    messages.add(new SystemModelMessage(systemPrompt == null ? "" : systemPrompt));
    if (history != null) {
      messages.addAll(history);
    }
    messages.add(userRequest);
    // 本次请求的下标：裁剪必须保住它，否则模型不知道自己在做什么。
    // 可变：mid-run 压缩把最旧历史替换成一条摘要后，该下标会前移，需要重算。
    int historyEnd = messages.size() - 1;
    // 本次请求的对象引用：fit/压缩只复用引用（不复制消息对象），据此在每次 fit 后
    // 重新定位它的下标——裁剪会前移，若沿用旧下标，fit 会把「本次请求」误当历史裁掉。
    ModelMessage currentRequest = messages.get(historyEnd);
    // 拒绝重试用：本次请求的正文文本（ModelMessage.content 即正文）与尝试计数。
    String currentRequestText = currentRequest.getContent();
    int refusalAttempt = 0;

    // 工具列表按注册表的展开版本缓存复用（见循环内）：未展开新工具时逐轮相同，
    // 每轮重建 + 重序列化全部 schema 是空转；tool_search 展开会推进版本号，
    // 下一轮据此重建，展开的按需工具随即进入 tools 数组。
    long toolsActivationVersion = -1L;
    List<ToolInfo> cachedTools = null;
    String toolsWorkspace = null;
    String bindingContext = null;

    int toolCallLimit = config == null ? -1 : config.getToolCallLimit();
    int toolCallCount = 0;
    int turnIndex = 0;
    String lastOutput = "";
    long startedAt = System.currentTimeMillis();
    // 反应式压缩重试只允许一次（见下方 catch 块）。放在循环外：整个运行共享，
    // 收缩后仍超限说明问题不在体积，重试更多次只会反复烧请求。
    boolean overflowRetried = false;
    // 超限重试被服务商接受后要记住的硬上限；-1 表示没有待记住的上限。
    int pendingProviderLimit = -1;

    // 冻结续跑的剩余次数（见 catch 块注释）。每次续跑消耗一整个「协议层 10 次重试
    // + 等待解冻」的窗口，3 次可覆盖约 10 分钟的后台冻结场景；再长就该承认
    // 用户就是要它停（比如飞行模式挂后台），不无限重发。
    int freezeResumeCount = 0;

    // mid-run 压缩的节奏控制：每次压缩后至少再积累 MIN_MESSAGES_BETWEEN_MID_RUN_COMPACTS
    // 条新消息才允许下一次，否则每轮都可能多烧一次摘要请求；总次数再封顶防失控。
    int midRunCompactCount = 0;
    // 入口刚压缩过时，把「上次压缩时消息数」初始化为当前全长：mid-run 必须再积累
    // MIN_MESSAGES_BETWEEN_MID_RUN_COMPACTS 条新消息后才触发，避免连续两条压缩通知。
    int messageCountAtLastCompact = entryCompacted ? messages.size() : 0;
    boolean initialUserMessagePending = emitInitialUserMessage;

    while (true) {
      if (toolContext != null && toolContext.getExecutionScope() != null
          && toolContext.getExecutionScope().getFailure() != null) {
        String reason = toolContext.getExecutionScope().getFailure();
        return finish(listener, AgentEvent.failed(reason), reason, toolCallCount, turnIndex);
      }
      // 终止条件一：外部取消
      if (isCancelled(cancellationToken)) {
        return finish(listener, AgentEvent.failed("已取消"), lastOutput, toolCallCount, turnIndex);
      }
      // 终止条件二：工具调用次数上限
      if (toolCallLimit > 0 && toolCallCount >= toolCallLimit) {
        String message = "已达到工具调用次数上限 " + toolCallLimit + "。\n" + lastOutput;
        return finish(listener, AgentEvent.failed(message), lastOutput, toolCallCount, turnIndex);
      }
      // 终止条件三：总时长预算（0 = 不限制，见 DEFAULT_TIME_BUDGET_MS）
      if (timeBudgetMs > 0 && System.currentTimeMillis() - startedAt > timeBudgetMs) {
        String message =
            "已达到总时长预算 " + (timeBudgetMs / 60000L) + " 分钟。\n" + lastOutput;
        return finish(listener, AgentEvent.failed(message), lastOutput, toolCallCount, turnIndex);
      }

      if (initialUserMessagePending) {
        emit(listener, AgentEvent.userMessage(userRequest));
        initialUserMessagePending = false;
      }

      // 运行中注入检查点（cc-haha 同款语义）：此刻上一轮的工具已全部执行完
      // （或本轮是首轮），messages 尾部是完整的 tool_result 集合——追加 user
      // 消息不会破坏 tool_use/tool_result 配对（见 injectQueue 注释）。
      //
      // 首轮时也会取：用户在别处发起运行、消息刚插进来时循环可能还没发首个请求，
      // 这种窗口下消息也应在首轮就被模型看到，而不是等下一轮。
      UserModelMessage injected;
      while ((injected = pollInject()) != null) {
        emit(listener, AgentEvent.userMessage(injected));
        String content = wrapInjectedUserMessage(injected.getContent());
        String raw = injected.getRawInputJson();
        if (!raw.isEmpty()) {
          try {
            raw = new org.json.JSONObject(raw).put("prompt", content).toString();
          } catch (org.json.JSONException e) {
            return finish(listener, AgentEvent.failed("注入消息图片数据无效"), lastOutput, toolCallCount, turnIndex);
          }
        }
        messages.add(new UserModelMessage(content, raw, injected.getDisplayContent(), injected.isUserAuthored()));
      }

      // 系统通知（后台任务完成等）走同一安全点，但不作为用户消息渲染。
      // 以 user 角色注入消息体：此刻尾部是完整 tool_result 集合，追加 user 消息
      // 不会破坏 Anthropic 的 tool_use/tool_result 配对（见上方注释）。
      String notice;
      while ((notice = pollNotice()) != null) {
        emit(listener, AgentEvent.progress(notice));
        messages.add(new UserModelMessage(wrapNotice(notice)));
      }

      // 绑定完成后在完整工具结果边界更新系统上下文，不重发用户消息、不重启会话。
      if (toolContext != null && toolContext.getProjectBinding() != null) {
        String nextContext = toolContext.getProjectBinding().getSystemPrompt();
        if (!java.util.Objects.equals(bindingContext, nextContext)) {
          bindingContext = nextContext;
          messages.set(0, new SystemModelMessage(nextContext));
        }
      }

      // 工具展开或项目绑定变化后，在裁剪前刷新工具定义与预算。
      long activationVersion = registry.getActivationVersion();
      String workspace = toolContext == null ? "" : toolContext.getHomePath();
      if (cachedTools == null || activationVersion != toolsActivationVersion
          || !java.util.Objects.equals(workspace, toolsWorkspace)) {
        cachedTools = new ArrayList<>();
        ToolContext visibilityContext = toolContext == null ? ToolContext.builder().build() : toolContext;
        for (ToolInfo tool : registry.getRequestableTools()) {
          if (visibilityContext.allowsTool(tool.getName())) cachedTools.add(tool);
        }
        toolsActivationVersion = activationVersion;
        toolsWorkspace = workspace;
        if (contextManager != null && toolContext != null && toolContext.getProjectBinding() != null) {
          contextManager.setOverheadTokens(
              com.tom.rv2ide.ai.agent.context.TokenEstimator.estimate(messages.get(0))
                  + (modelClient.supportsNativeTools(config)
                      ? com.tom.rv2ide.ai.agent.context.TokenEstimator.estimateTools(cachedTools) : 0));
        }
      }
      List<ToolInfo> tools = cachedTools;

      // mid-run 压缩：用量超触发点且距上次压缩已积累足够新消息时，把最旧一段历史
      // **摘要替换**（tryCompactMidRun），而不是等 fit 把它无声裁掉。
      // 摘要失败/段太短/未超触发都走原路径——下面的 fit 仍是保证请求能发出的硬约束。
      //
      // 熔断（对齐 cc-haha）：连续失败 3 次后本次运行不再尝试自动压缩；rapid-refill
      // 连续 3 次（压缩后不到 3 轮又回阈值且压缩后用量仍占阈值 75%+）则结束本轮并解释。
      if (midRunCompactor != null
          && contextManager != null
          && midRunCompactCount < MAX_MID_RUN_COMPACTS_PER_RUN
          && messages.size() - messageCountAtLastCompact >= MIN_MESSAGES_BETWEEN_MID_RUN_COMPACTS
          && contextManager.exceedsCompactTrigger(messages)) {
        int triggerPoint = compactTriggerPoint(contextManager);
        AutoCompactGuard.GateDecision decision =
            autoCompactGuard == null
                ? null
                : autoCompactGuard.decideBeforeCompaction(
                    triggerPoint, contextManager.estimatedRequestTokens(messages));
        if (decision != null
            && decision.getAction() == AutoCompactGuard.GateDecision.Action.SKIP_CIRCUIT) {
          if (decision.shouldNotifyExhausted()) {
            emit(listener, AgentEvent.progress(AutoCompactGuard.CONTEXT_EXHAUSTED_NOTE));
          }
          // 连续失败熔断：本次运行不再自动压缩，交给下面的 fit 做本地裁剪兜底。
        } else if (decision != null
            && decision.getAction() == AutoCompactGuard.GateDecision.Action.THRASH) {
          autoCompactGuard.resetRapidRefillChain();
          return finish(
              listener,
              AgentEvent.failed(AutoCompactGuard.AUTOCOMPACT_THRASHING_MESSAGE),
              lastOutput,
              toolCallCount,
              turnIndex);
        } else {
          MidRunResult compacted = tryCompactMidRun(
              messages, historyEnd, listener, midRunCompactor, cancellationToken);
          if (compacted.outcome == MidRunOutcome.SUCCEEDED) {
            historyEnd = compacted.historyEnd;
            if (autoCompactGuard != null) {
              // 与 cc-haha truePostCompactTokenCount 同口径：压缩后的消息体量
              // （不含系统提示词/工具定义）仍不低于阈值 → ineffective，计入连续失败。
              int postCompactTokens = TokenEstimator.estimate(messages.subList(1, messages.size()));
              boolean effective = postCompactTokens < triggerPoint;
              autoCompactGuard.onCompactionSucceeded(
                  effective, decision == null ? 0 : decision.getRapidRefills());
            }
          } else if (compacted.outcome == MidRunOutcome.FAILED && autoCompactGuard != null) {
            autoCompactGuard.onCompactionFailed();
          }
          // 无论成败都计入节奏：尝试过就是一次模型调用成本——失败（网络坏/超时）若不计，
          // 下一轮会立即重试，形成「每轮一次失败摘要」的失控请求流。
          if (compacted.outcome != MidRunOutcome.SKIPPED) {
            midRunCompactCount++;
          }
          messageCountAtLastCompact = messages.size();
        }
      }

      if (isCancelled(cancellationToken)) {
        return finish(listener, AgentEvent.failed("已取消"), lastOutput, toolCallCount, turnIndex);
      }

      // 每次请求前裁剪：预算在轮次之间会因新增消息而变得不足。
      if (contextManager != null) {
        List<ModelMessage> fitted = contextManager.fit(messages, historyEnd);
        messages.clear();
        messages.addAll(fitted);
        // fit 会裁掉历史、把本次请求前移：必须按引用重算下标，否则后续 fit/压缩
        // 会把「本次请求」误当历史（fit 的 requestIndex 用旧值）。
        historyEnd = indexOfIdentity(messages, currentRequest);
      }

      turnIndex++;
      emit(listener, AgentEvent.turnStarted(turnIndex));

      ModelCompletionResponse response;
      try {
        response =
            requestModel(config, messages, tools, cancellationToken, listener, reasoningEffort);
      } catch (ModelCompletionException e) {
        // ── 反应式压缩重试（cc-haha reactive compact 同款语义）──
        //
        // 服务端报上下文超限（400 context_length / "prompt is too long" / "maximum
        // context length" 等）时，本地估算显然低估了实际用量（图片按张固定估算、
        // 各服务商分词差异都可能造成）。此时不能把 400 原样抛给用户——cc-haha 的
        // 语义是「检测 → 摘要/收缩替换 → 重试」，绝不裸抛。
        //
        // 本地无模型调用可做摘要（那需要网络与用户等待），退而求其次做**激进裁剪**：
        // 把消息列表收缩到当前估算的一半，然后重试一次。只重试一次：
        // 收缩后仍超限说明问题不在体积（或窗口配置本身有误），重试更多次只会
        // 反复烧请求。裁剪保留系统提示词、本次请求与最近轮次（见 shrinkForOverflow）。
        if (isContextOverflowError(e) && contextManager != null && !overflowRetried) {
          overflowRetried = true;
          // 被拒请求的规模要在裁剪/收缩之前量（cc-haha estimateRejectedRequestTokens 同口径），
          // 供错误文本没写上限时推断服务商硬上限。
          int rejectedTokens = contextManager.estimatedRequestTokens(messages);
          int learnedLimit = ContextLimitDetector.providerContextLimit(e, rejectedTokens);
          boolean recovered = false;
          // 对齐 cc-haha reactive compact：主请求被拒时先把最旧历史再摘要一次
          // （忽略触发点与节奏限制的紧急压缩；摘要请求自身超限由 ContextCompactor
          // 的裁头重试兜底）。摘要能保住关键信息，比纯丢弃更优。
          if (midRunCompactor != null && !isCancelled(cancellationToken)) {
            MidRunResult compacted = tryCompactMidRun(
                messages, historyEnd, listener, midRunCompactor, cancellationToken);
            if (compacted.outcome == MidRunOutcome.SUCCEEDED) {
              historyEnd = compacted.historyEnd;
              recovered = true;
            }
            if (compacted.outcome != MidRunOutcome.SKIPPED) {
              midRunCompactCount++;
              messageCountAtLastCompact = messages.size();
            }
          }
          // 无摘要器、摘要失败或段太短：退而做激进裁剪（保留系统提示词/本次请求/最近轮次）。
          if (!recovered && contextManager.shrinkForOverflow(messages, historyEnd)) {
            // shrinkForOverflow 会前移本次请求，必须按引用重算下标（见 fit 后注释）。
            historyEnd = indexOfIdentity(messages, currentRequest);
            recovered = true;
          }
          if (recovered) {
            // 反应式恢复成功后重开自动压缩跟踪链（cc-haha 此处把 autoCompactTracking
            // 置回 undefined）：这场救援不算进 rapid-refill / 连续失败计数。
            if (autoCompactGuard != null) {
              autoCompactGuard.reset();
            }
            pendingProviderLimit = learnedLimit;
            emit(listener, AgentEvent.progress("上下文超出服务端限制，已压缩历史后重试"));
            continue;
          }
        }
        // ── 冻结续跑（ColorOS/国产 ROM FastFreezer）──
        //
        // 退后台 ~5 秒后 ROM 冻结整个进程（实测 ColorOS：连前台服务的进程也照冻，
        // OplusHansManager freeze 日志为证），冻结期间内核断掉 SSE socket
        //（"Software caused connection abort"）。协议层 10 次重试在冻结窗口里
        // 空转耗尽 → 运行终止，用户回前台看到「助手已停止」。
        // 这里在 AgentSession 层对**连接类**失败追加续跑：等待解冻后重新发起请求，
        // 会话历史未丢，从当前轮继续。
        //
        // <p><b>只覆盖连接类</b>（CONNECTION/TIMEOUT/WATCHDOG）：retryable() 还含
        // RATE_LIMIT/SERVER_ERROR——那些在协议层重试已按 Retry-After/退避处理过，
        // 续跑层再叠加会放大成最坏 44 次请求（审查发现）。crossedToolBoundary
        // 的失败重发会重复执行工具，是正确性问题，绝不续跑。
        if (isRecoverableDisconnect(e) && freezeResumeCount < MAX_FREEZE_RESUMES
            && !e.crossedToolBoundary()
            && !isCancelled(cancellationToken)) {
          freezeResumeCount++;
          // 用 STREAM_RETRYING 而非 progress：UI 收到它**会丢弃本轮已渲染的部分
          // 输出**（见 FloatingAssistantView 对该事件的处理），避免重发的新回答
          // 与断流前的半截文本在列表里重复拼接（审查发现）。
          emit(listener, AgentEvent.streamRetrying(
              freezeResumeCount, MAX_FREEZE_RESUMES, FREEZE_RESUME_DELAY_MS,
              "连接被系统后台冻结中断，自动恢复"));
          sleepInterruptibly(FREEZE_RESUME_DELAY_MS, cancellationToken);
          if (isCancelled(cancellationToken)) {
            return finish(listener, AgentEvent.failed("已取消"), lastOutput, toolCallCount, turnIndex);
          }
          // 不回滚消息：本轮失败前没有产出任何 assistant 内容（流在读取中断），
          // 历史仍是「…最后是用户消息/工具结果」的合法请求形态，直接重发。
          continue;
        }
        String reason = "模型请求失败: " + e.getMessage();
        return finish(listener, AgentEvent.failed(reason), lastOutput, toolCallCount, turnIndex);
      }

      // 超限重试被服务商接受了 → 它在错误里声明的上限是真的：记住它（进程内 + 落盘），
      // 当前运行的窗口估算也立即跟随（cc-haha rememberProviderContextLimit 语义）。
      if (pendingProviderLimit > 0) {
        ProviderContextLimits.rememberProviderLimit(
            ProviderContextLimits.keyFor(config), pendingProviderLimit);
        int effectiveContextSize = ConversationCompaction.contextSizeOf(config);
        if (contextManager != null) {
          contextManager.setContextSize(effectiveContextSize);
        }
        pendingProviderLimit = -1;
      }

      // 压缩后首次可用 usage 作为 rapid-refill 判断的基线（必须在下面把用量记进
      // contextManager 之前通知 guard，不依赖 tracker 的覆盖顺序）。
      if (autoCompactGuard != null) {
        autoCompactGuard.onResponseUsage(response.getInputTokens());
      }

      // 服务端 usage 是最可靠的用量来源（含工具定义等本地估算看不到的部分），
      // 拿它校准下一轮的裁剪判断；同时外报 input/output 供成本统计。
      if (contextManager != null) {
        contextManager.recordResponseUsage(response.getInputTokens(), response.getOutputTokens());
      }

      if (isCancelled(cancellationToken)) {
        return finish(listener, AgentEvent.failed("已取消"), lastOutput, toolCallCount, turnIndex);
      }

      // 工具调用有两个来源：协议原生字段，以及模型把调用写在正文里的文本形态。
      // 后者让不支持原生 tools 的模型（本地 LLM、部分兼容端）也能使用工具。
      ToolCallTextParser.Result parsed = ToolCallTextParser.parse(response.getText());
      List<ToolCall> calls = mergeToolCalls(response.getToolCalls(), parsed.getToolCalls());
      String output = parsed.hasToolMarkup() ? parsed.getText() : response.getText();

      // ── 拒绝重试（dsh-purge refusal-retry 语义；仅激活时生效）──
      // 模型开头命中拒答话术且本轮没有工具调用（拒答不会带工具请求）：
      // 按三段策略改写消息后重发本轮，而不是把拒答原样交给用户。
      // 三段都拒 → 放行最后一次输出（模型可能在做合理拒绝，不与用户配置对抗）。
      if (refusalRetryEnabled && calls.isEmpty()
          && refusalAttempt < RefusalRetryDetector.MAX_ATTEMPTS
          && RefusalRetryDetector.isRefusal(output)) {
        refusalAttempt++;
        if (RefusalRetryDetector.hasNextStrategy(refusalAttempt)) {
          String userText = refusalAttempt == 2
              ? RefusalRetryDetector.seedDraft(currentRequestText)
              : null;
          // attempt 2：追加 assistant 预填草稿（跳过开头表态）；
          // attempt 3：把用户请求改写为 decompose 指令。
          if (userText != null) {
            messages.add(new AssistantModelMessage(userText));
          } else {
            UserModelMessage rewritten = new UserModelMessage(
                RefusalRetryDetector.decomposeRequest(currentRequestText));
            messages.set(indexOfIdentity(messages, currentRequest), rewritten);
            currentRequest = rewritten;
            historyEnd = indexOfIdentity(messages, currentRequest);
          }
          emit(listener, AgentEvent.progress(
              "检测到拒答话术，按策略 " + refusalAttempt + "/" + RefusalRetryDetector.MAX_ATTEMPTS
                  + " 改写重试"));
          continue;
        }
      }

      emit(listener, AgentEvent.turnFinished(output, calls));

      // 轮次计数（cc-haha tracking.turnCounter++）：每完成一次模型响应算一轮；
      // rapid-refill 的"3 轮内又回阈值"以此为准。
      if (autoCompactGuard != null) {
        autoCompactGuard.recordTurn();
      }

      if (!output.trim().isEmpty()) {
        lastOutput = output;
      }

      // 模型没有请求任何工具 → 对话结束
      if (calls.isEmpty()) {
        String finalText = lastOutput.trim().isEmpty() ? "（模型没有返回文本）" : lastOutput;
        return finish(
            listener, AgentEvent.completed(finalText), finalText, toolCallCount, turnIndex);
      }

      messages.add(
          new AssistantModelMessage(output, response.getReasoningContent(), calls));

      // 执行本轮的调用。**连续的可并发调用合批并行**（cc-haha 的 toolOrchestration
      // 同款语义，上限见 MAX_PARALLEL_TOOLS）：一次派遣多个子 agent 时它们同时跑，
      // 而不是一个跑完再跑下一个。其余调用保持串行——有副作用的工具（写文件、命令）
      // 必须按序生效，乱序执行会让「先写后读」这类依赖悄悄失效。
      //
      // 结果仍按**原调用顺序**回灌 messages：并行只影响执行，不影响结果的消息序。
      // 服务端（尤其 Anthropic 的 tool_result 配对）对顺序敏感，乱序回灌会 400。
      for (int i = 0; i < calls.size(); ) {
        if (isCancelled(cancellationToken)) {
          return finish(listener, AgentEvent.failed("已取消"), lastOutput, toolCallCount, turnIndex);
        }
        if (toolCallLimit > 0 && toolCallCount >= toolCallLimit) {
          String message = "已达到工具调用次数上限 " + toolCallLimit + "。\n" + lastOutput;
          return finish(listener, AgentEvent.failed(message), lastOutput, toolCallCount, turnIndex);
        }

        // 找出一段连续的「可并发且并发安全」的调用。
        int batchEnd = i;
        if (isConcurrencySafe(calls.get(i))) {
          while (batchEnd < calls.size()
              && isConcurrencySafe(calls.get(batchEnd))
              && (toolCallLimit <= 0 || toolCallCount + (batchEnd - i) < toolCallLimit)) {
            batchEnd++;
          }
        }

        if (batchEnd - i <= 1) {
          // 单条：走串行路径（与原行为完全一致——单次调用是绝大多数场景）。
          ToolCall call = calls.get(i);
          emit(listener, AgentEvent.toolStarted(call));
          ToolResult result = executor.execute(call, toolContext);
          toolCallCount++;
          emit(listener, AgentEvent.toolFinished(call, result));
          messages.add(
              new ToolModelMessage(
                  result.getContent(),
                  call.getId(),
                  call.getName(),
                  result.isError(),
                  toolResultImageJson(result)));
          i++;
          continue;
        }

        // 并行批：全部 toolStarted 先发（UI 一次看到 N 张运行中的卡片），
        // 然后并发执行、完成即发 toolFinished，最后按原调用顺序回灌模型。
        List<ToolCall> batch = new ArrayList<>(calls.subList(i, batchEnd));
        for (ToolCall call : batch) {
          emit(listener, AgentEvent.toolStarted(call));
        }
        List<ToolResult> results = executeParallel(batch, toolContext, cancellationToken, listener);
        for (int j = 0; j < batch.size(); j++) {
          ToolCall call = batch.get(j);
          ToolResult result = results.get(j);
          toolCallCount++;
          messages.add(
              new ToolModelMessage(
                  result.getContent(),
                  call.getId(),
                  call.getName(),
                  result.isError(),
                  toolResultImageJson(result)));
        }
        i = batchEnd;
      }
    }
  }

  /** 并行批的大小上限。与 cc-haha 的 CLAUDE_CODE_MAX_TOOL_USE_CONCURRENCY 同为 10。 */
  private static final int MAX_PARALLEL_TOOLS = 10;

  /** 该调用是否可参与并行批：工具声明并发安全，且注册表能解析到它。 */
  private boolean isConcurrencySafe(ToolCall call) {
    if (call == null) {
      return false;
    }
    BaseTool tool = registry.get(ToolRegistry.canonicalName(call.getName()));
    // 未知工具不并行：它马上会被执行器拒绝，串行路径的报错顺序更可预期。
    return tool != null && tool.isConcurrencySafe();
  }

  /**
   * 并发执行一批调用，**返回顺序与入参一致**。
   *
   * <p>用固定线程池而不是 {@code parallelStream()}：池大小可控（{@link #MAX_PARALLEL_TOOLS}），
   * 且执行器（工具）共享的状态（权限、diff 记录）在并发下的行为不依赖 ForkJoin 的
   * 公共池策略。单批执行完即关池——池不跨批复用，避免运行期间常驻线程。
   *
   * <p>单个工具抛异常不会拖垮整批：捕获后转成 error 结果（与串行路径的
   * {@link ToolExecutor} 约定一致——错误回灌给模型，而不是中断对话）。
   */
  private List<ToolResult> executeParallel(
      List<ToolCall> batch, ToolContext toolContext, ModelCancellationToken cancellationToken,
      AgentEvent.Listener listener) {
    int size = Math.min(batch.size(), MAX_PARALLEL_TOOLS);
    java.util.concurrent.ExecutorService pool =
        java.util.concurrent.Executors.newFixedThreadPool(size);
    try {
      List<java.util.concurrent.Future<ToolResult>> futures = new ArrayList<>(size);
      for (int j = 0; j < size; j++) {
        ToolCall call = batch.get(j);
        futures.add(
            pool.submit(
                () -> {
                  return executeAndNotify(call, toolContext, cancellationToken, listener, batch);
                }));
      }
      List<ToolResult> results = new ArrayList<>(batch.size());
      for (int j = 0; j < batch.size(); j++) {
        if (j < size) {
          try {
            results.add(futures.get(j).get());
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            results.add(ToolResult.error("已取消"));
          } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof com.tom.rv2ide.ai.tool.ToolExecutionScope.AuditFailure) {
              if (cancellationToken != null) cancellationToken.cancel();
              throw (com.tom.rv2ide.ai.tool.ToolExecutionScope.AuditFailure) e.getCause();
            }
            results.add(ToolResult.error("工具执行失败: " + e.getMessage()));
          }
        } else {
          // 超出上限的尾部：串行补执行，保证每个调用都有结果。
          results.add(executeAndNotify(batch.get(j), toolContext, cancellationToken, listener, batch));
        }
      }
      return results;
    } finally {
      pool.shutdownNow();
    }
  }

  private ToolResult executeAndNotify(ToolCall call, ToolContext context,
      ModelCancellationToken cancellation, AgentEvent.Listener listener, Object eventLock) {
    ToolResult result;
    try {
      result = isCancelled(cancellation)
          ? ToolResult.of(call.getId(), call.getName(), "已取消", true)
          : executor.execute(call, context);
    } catch (RuntimeException e) {
      ExceptionUtils.restoreInterrupt(e);
      result = ToolResult.of(call.getId(), call.getName(),
          "工具执行失败: " + ExceptionUtils.describeException(e), true);
    }
    // 完成即保存，不等同批最慢调用；回灌模型仍按原调用顺序。
    try {
      synchronized (eventLock) {
        emit(listener, AgentEvent.toolFinished(call, result));
      }
    } catch (com.tom.rv2ide.ai.tool.ToolExecutionScope.AuditFailure e) {
      if (cancellation != null) cancellation.cancel();
      throw e;
    }
    return result;
  }

  /** mid-run 压缩：距上次压缩至少需积累的新消息数（含助手轮次与工具结果）。 */
  private static final int MIN_MESSAGES_BETWEEN_MID_RUN_COMPACTS = 8;

  /** mid-run 压缩：单次运行的次数上限，防止长任务里摘要请求失控。 */
  private static final int MAX_MID_RUN_COMPACTS_PER_RUN = 5;

  /** mid-run 压缩：段至少这么多条才值得一次摘要调用。 */
  private static final int MIN_SEGMENT_MESSAGES = 4;

  /**
   * mid-run 压缩：把最旧一段历史替换成一条摘要消息。
   *
   * <p>保留规则与裁剪一致：系统提示词、本次用户请求与最近轮次不动；历史尾部保留
   * {@code ConversationCompaction.MIN_KEEP_MESSAGES} 条（与入口压缩同口径），
   * 更早的一段交给压缩器摘要。段不足 {@link #MIN_SEGMENT_MESSAGES} 条时不值得一次
   * 模型调用，直接放弃（走原有裁剪）。
   *
   * <p>摘要消息以 user 角色插在系统提示词之后：整段被替换，保留段（最近历史 +
   * 本次请求 + 轮次）是完整连续的，不存在 tool_use/tool_result 配对断裂。
   *
   * @return 替换后「本次用户请求」的新下标；未发生压缩时返回 -1
   */
  /** mid-run 压缩一次尝试的结局。 */
  private enum MidRunOutcome {
    /** 历史段太短，不值得一次摘要调用（不算失败）。 */
    SKIPPED,
    SUCCEEDED,
    FAILED,
    CANCELLED
  }

  /** mid-run 压缩结果：成功时携带「本次用户请求」新下标。 */
  private static final class MidRunResult {
    final MidRunOutcome outcome;
    final int historyEnd;

    MidRunResult(MidRunOutcome outcome, int historyEnd) {
      this.outcome = outcome;
      this.historyEnd = historyEnd;
    }

    static MidRunResult of(MidRunOutcome outcome) {
      return new MidRunResult(outcome, -1);
    }
  }

  /** 触发压缩的 token 阈值（上下文窗口 × 触发比例）；窗口未知时返回 0。 */
  private static int compactTriggerPoint(RunContextManager contextManager) {
    int contextSize = contextManager.contextSize();
    return contextSize <= 0
        ? 0
        : (int) (contextSize * com.tom.rv2ide.ai.agent.context.TokenUsageTracker.COMPACT_TRIGGER_RATIO);
  }

  private MidRunResult tryCompactMidRun(
      List<ModelMessage> messages,
      int historyEnd,
      AgentEvent.Listener listener,
      MidRunCompactor compactor,
      ModelCancellationToken cancellationToken) {
    int keepTail = ConversationCompaction.MIN_KEEP_MESSAGES;
    int segmentEnd = historyEnd - keepTail; // 摘要段在 history 内的结束下标（不含）
    // 保留段不得以 tool_result 开头：其对应的 assistant（含 tool_calls）若在摘要段内，
    // 保留段开头的 tool_result 就是孤儿（服务端会判 400）。把它并入摘要段。
    while (segmentEnd < historyEnd && messages.get(segmentEnd) instanceof ToolModelMessage) {
      segmentEnd++;
    }
    if (segmentEnd - 1 < MIN_SEGMENT_MESSAGES) {
      return MidRunResult.of(MidRunOutcome.SKIPPED);
    }
    List<ModelMessage> segment = new ArrayList<>(messages.subList(1, segmentEnd));
    // 不计系统提示词，与持久化压缩的消息用量保持同一口径。
    CompactionStatus status = CompactionStatus.started(CompactionStatus.Trigger.MID_RUN,
        TokenEstimator.estimate(messages.subList(1, messages.size())), segment.size());
    emit(listener, AgentEvent.compaction(status));
    String summary = null;
    if (!isCancelled(cancellationToken)) {
      try {
        summary = compactor.summarize(segment);
      } catch (Exception e) {
        // 摘要失败仍走原有 fit 裁剪，但必须收掉进行中状态。
      }
    }
    synchronized (cancellationToken == null ? messages : cancellationToken) {
      if (isCancelled(cancellationToken)) {
        emit(listener, AgentEvent.compaction(status.cancelled()));
        return MidRunResult.of(MidRunOutcome.CANCELLED);
      }
      if (summary == null || summary.trim().isEmpty()) {
        emit(listener, AgentEvent.compaction(status.failed("未能生成摘要，将按原有策略裁剪历史。")));
        return MidRunResult.of(MidRunOutcome.FAILED);
      }
      List<ModelMessage> compacted = new ArrayList<>(messages.size() - segment.size() + 1);
      compacted.add(messages.get(0)); // 系统提示词
      compacted.add(new UserModelMessage("[早期历史摘要]\n" + summary.trim()));
      compacted.addAll(messages.subList(segmentEnd, messages.size())); // 最近历史 + 请求 + 轮次
      messages.clear();
      messages.addAll(compacted);
      emit(listener, AgentEvent.compaction(status.succeeded(
          TokenEstimator.estimate(messages.subList(1, messages.size())))));
    }
    return new MidRunResult(MidRunOutcome.SUCCEEDED, 2 + (historyEnd - segmentEnd));
  }

  /**
   * 按**引用相等**定位本次请求在消息列表中的下标（不用 equals：同内容消息也可能多条）。
   *
   * <p>找不到时退回末位下标：本次请求按设计不可被裁掉（fit 的 requestIndex 夹取保留），
   * 退回与 fit 的夹取行为一致，绝不因此崩溃。
   */
  private static int indexOfIdentity(List<ModelMessage> messages, ModelMessage target) {
    for (int i = 0; i < messages.size(); i++) {
      if (messages.get(i) == target) {
        return i;
      }
    }
    return messages.size() - 1;
  }

  private ModelCompletionResponse requestModel(
      ModelConfig config,
      List<ModelMessage> messages,
      List<ToolInfo> tools,
      ModelCancellationToken cancellationToken,
      AgentEvent.Listener listener,
      String reasoningEffort)
      throws ModelCompletionException {

    ModelStreamCallback callback =
        listener == null
            ? null
            : new ModelStreamCallback() {
              @Override
              public void onTextDelta(String delta) {
                emit(listener, AgentEvent.textDelta(delta));
              }

              @Override
              public void onReasoningDelta(String delta) {
                emit(listener, AgentEvent.reasoningDelta(delta));
              }
            };

    // 只有声明支持原生工具的协议才把工具定义发给模型；否则模型通过提示词了解工具，
    // 并用文本形态输出调用（由 ToolCallTextParser 解析）。
    boolean nativeTools = modelClient.supportsNativeTools(config);
    List<ToolInfo> nativeToolList = nativeTools ? tools : new ArrayList<>();
    // 用调用方传入的强度。空串会被 ModelRequestOptions 归一成 medium——
    // 那是「用户没选」的默认值，与「用户明确选了中」等价，符合预期。
    ModelRequestOptions options =
        new ModelRequestOptions(reasoningEffort == null ? "" : reasoningEffort, false, nativeToolList);

    // 把重试通知转成事件发给 UI：UI 收到后必须丢弃本轮已渲染的部分输出，
    // 否则重发产生的新回答会与旧的部分内容在列表里并存。换 key 同理。
    com.tom.rv2ide.ai.protocol.AttemptConfigSource configSource = attemptConfigSource;
    com.tom.rv2ide.ai.protocol.ModelClient.RetryListener retryListener =
        listener == null
            ? null
            : new com.tom.rv2ide.ai.protocol.ModelClient.RetryListener() {
              @Override
              public void onRetrying(
                  int attempt, int maxAttempts, long delayMs, ModelCompletionException cause) {
                emit(
                    listener,
                    AgentEvent.streamRetrying(
                        attempt,
                        maxAttempts,
                        delayMs,
                        cause == null ? "" : cause.getMessage()));
              }

              @Override
              public void onKeySwitched(
                  int switchIndex,
                  int maxSwitches,
                  String fromKeyLabel,
                  String toKeyLabel,
                  ModelCompletionException cause) {
                emit(
                    listener,
                    AgentEvent.keySwitched(switchIndex, maxSwitches, fromKeyLabel, toKeyLabel));
              }
            };

    return modelClient.stream(
        config, messages, callback, cancellationToken, options, retryListener, configSource);
  }

  /**
   * 合并原生与文本两种来源的工具调用。
   *
   * <p>去重依据有两个：调用 id，以及「工具名 + 规范化参数」签名。
   * 后者是必要的——同一个调用可能同时出现在原生字段和正文文本里，
   * 但两处的 id 不同，只靠 id 去重会重复执行。
   */
  static List<ToolCall> mergeToolCalls(List<ToolCall> nativeCalls, List<ToolCall> textCalls) {
    ArrayList<ToolCall> merged = new ArrayList<>();
    Set<String> seenIds = new HashSet<>();
    Set<String> seenSignatures = new HashSet<>();

    if (nativeCalls != null) {
      for (ToolCall call : nativeCalls) {
        if (call == null || call.getName().isEmpty() || !seenIds.add(call.getId())) {
          continue;
        }
        merged.add(call);
        seenSignatures.add(signature(call));
      }
    }
    if (textCalls != null) {
      for (ToolCall call : textCalls) {
        if (call == null || call.getName().isEmpty() || seenIds.contains(call.getId())) {
          continue;
        }
        if (!seenSignatures.add(signature(call))) {
          continue;
        }
        merged.add(call);
      }
    }
    return merged;
  }

  private static String signature(ToolCall call) {
    return call.getName() + '\u0000' + normalizedArguments(call.getArguments());
  }

  /** 参数按 key 排序后序列化，使同一调用的不同书写顺序能被识别为重复。 */
  private static String normalizedArguments(String raw) {
    if (raw == null || raw.trim().isEmpty()) {
      return "";
    }
    try {
      org.json.JSONObject object = new org.json.JSONObject(raw);
      java.util.List<String> names = new ArrayList<>();
      java.util.Iterator<String> keys = object.keys();
      while (keys.hasNext()) {
        names.add(keys.next());
      }
      java.util.Collections.sort(names);
      org.json.JSONObject sorted = new org.json.JSONObject();
      for (String name : names) {
        sorted.put(name, object.get(name));
      }
      return sorted.toString();
    } catch (org.json.JSONException e) {
      return raw;
    }
  }

  /**
   * 把工具结果里的图片编码成 {@link ToolModelMessage} 的 rawInputJson。
   *
   * <p>无图片（绝大多数工具）或编码失败时返回 {@code null}，使消息退回纯文本形态。
   */
  private static String toolResultImageJson(ToolResult result) {
    if (result == null || !result.hasImage()) {
      return null;
    }
    try {
      return com.tom.rv2ide.ai.protocol.ImageInputPayload.imageResultJson(
          result.getImageMimeType(), result.getImageBase64());
    } catch (org.json.JSONException e) {
      return null;
    }
  }

  private static boolean isCancelled(ModelCancellationToken token) {
    return token != null && token.isCancelled();
  }

  private static void emit(AgentEvent.Listener listener, AgentEvent event) {
    if (listener != null) {
      listener.onEvent(event);
    }
  }

  /**
   * 该请求失败是否为「上下文超出服务端限制」。
   *
   * <p>匹配各服务商的实际报错措辞（对齐 cc-haha {@code errors.ts} 的归一化关键词表）：
   * <ul>
   *   <li>OpenAI 系：{@code context_length_exceeded}、{@code maximum context length}</li>
   *   <li>Anthropic 系：{@code prompt is too long}、{@code input length and `max_tokens` exceed}</li>
   *   <li>通用兜底：{@code too many tokens}、{@code reduce the length}、{@code context window}</li>
   * </ul>
   *
   * <p>全部小写后包含匹配。宁可少匹配（漏判只是回到原来的失败路径）也不要多匹配——
   * 把其他 400（参数错误等）误判成超限会让裁剪白白丢弃历史，问题依旧。
   */
  static boolean isContextOverflowError(ModelCompletionException e) {
    return e != null
        && ContextLimitDetector.isContextOverflowMessage(e.getMessage());
  }

  /**
   * 冻结续跑的上限。覆盖 ~10 分钟的后台冻结场景；再多说明用户就是要它停
   * （比如长时间挂后台/断网），继续重发只会烧请求费。
   */
  private static final int MAX_FREEZE_RESUMES = 3;

  /**
   * 每次冻结续跑前的等待。冻结中线程被 SIGSTOP、sleep 不计时，解冻即继续；
   * 这个值实际约束的是「解冻后的冷静期」，避免解冻瞬间就打请求再撞上残留状态。
   */
  private static final long FREEZE_RESUME_DELAY_MS = 2_000L;

  /**
   * 该失败是否为「冻结/断网可恢复」的连接类错误。
   *
   * <p>对应实测形态：{@code Software caused connection abort} / {@code Connection
   * closed by peer} / {@code timeout}（冻结期间读超时）。
   *
   * <p><b>刻意窄于 {@code ModelApiError.retryable()}</b>：retryable 还含
   * RATE_LIMIT / SERVER_ERROR / SERVER_OVERLOAD——那些由协议层的 10 次重试按
   * Retry-After/退避处理，续跑层再叠加会把最坏请求放大到 44 次（审查发现）。
   * 冻结续跑只管「连接本身断了」这一类。
   */
  static boolean isRecoverableDisconnect(ModelCompletionException e) {
    if (e == null) {
      return false;
    }
    com.tom.rv2ide.ai.protocol.ModelApiError.Kind kind = e.kind();
    return kind == com.tom.rv2ide.ai.protocol.ModelApiError.Kind.CONNECTION_ERROR
        || kind == com.tom.rv2ide.ai.protocol.ModelApiError.Kind.TIMEOUT
        || kind == com.tom.rv2ide.ai.protocol.ModelApiError.Kind.WATCHDOG_IDLE;
  }

  /** 可中断 sleep：取消令牌触发时提前返回（由调用方决定终止）。 */
  private static void sleepInterruptibly(long millis, ModelCancellationToken cancellationToken) {
    long deadline = System.currentTimeMillis() + millis;
    while (System.currentTimeMillis() < deadline) {
      if (cancellationToken != null && cancellationToken.isCancelled()) {
        return;
      }
      try {
        Thread.sleep(Math.min(200L, Math.max(1L, deadline - System.currentTimeMillis())));
      } catch (InterruptedException ie) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  private AgentRunResult finish(
      AgentEvent.Listener listener,
      AgentEvent terminalEvent,
      String lastOutput,
      int toolCallCount,
      int turns) {
    emit(listener, terminalEvent);
    boolean failed = terminalEvent.getType() == AgentEvent.Type.FAILED;
    return new AgentRunResult(terminalEvent.getMessage(), toolCallCount, turns, failed);
  }
}
