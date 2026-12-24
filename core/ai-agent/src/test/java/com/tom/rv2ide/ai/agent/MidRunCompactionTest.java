/*
 * This file is part of AndroidCodeStudio.
 *
 * AndroidCodeStudio is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidCodeStudio is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ai.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tom.rv2ide.ai.agent.context.AutoCompactGuard;
import com.tom.rv2ide.ai.agent.context.CompactionStatus;
import com.tom.rv2ide.ai.agent.context.RunContextManager;
import com.tom.rv2ide.ai.agent.context.TokenEstimator;
import com.tom.rv2ide.ai.agent.context.TokenUsageTracker;
import com.tom.rv2ide.ai.agent.conversation.ConversationCompaction;
import com.tom.rv2ide.ai.protocol.ModelCancellationToken;
import com.tom.rv2ide.ai.protocol.ModelClient;
import com.tom.rv2ide.ai.protocol.ModelCompletionException;
import com.tom.rv2ide.ai.protocol.ModelCompletionResponse;
import com.tom.rv2ide.ai.protocol.ModelConfig;
import com.tom.rv2ide.ai.protocol.ModelMessage;
import com.tom.rv2ide.ai.protocol.ModelProtocol;
import com.tom.rv2ide.ai.protocol.ModelProtocolFactory;
import com.tom.rv2ide.ai.protocol.ModelProtocolType;
import com.tom.rv2ide.ai.protocol.ModelRequestOptions;
import com.tom.rv2ide.ai.protocol.ModelStreamCallback;
import com.tom.rv2ide.ai.protocol.SystemModelMessage;
import com.tom.rv2ide.ai.protocol.AssistantModelMessage;
import com.tom.rv2ide.ai.protocol.ToolModelMessage;
import com.tom.rv2ide.ai.protocol.UserModelMessage;
import com.tom.rv2ide.ai.tool.FileReadTool;
import com.tom.rv2ide.ai.tool.FileWriteTool;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.ToolExecutor;
import com.tom.rv2ide.ai.tool.ToolRegistry;
import com.tom.rv2ide.ai.tool.api.ToolCall;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * mid-run auto-compact：长任务中段早期历史被**摘要替换**而非直接裁掉。
 *
 * <p>钉住四件事：超触发点时最旧段被摘要（保留段与本次请求不动）、未超触发不压缩、
 * 摘要失败退回原有裁剪、压缩后未积累足够新消息不重复压缩。
 */
final class MidRunCompactionTest {

  private static class ScriptedProtocol implements ModelProtocol {
    private final Deque<ModelCompletionResponse> responses = new ArrayDeque<>();
    final List<List<ModelMessage>> receivedMessages = new ArrayList<>();

    ScriptedProtocol enqueue(String text, List<ToolCall> calls) {
      responses.add(new ModelCompletionResponse(text, "", calls, 0, 0));
      return this;
    }

    ScriptedProtocol enqueueWithUsage(String text, List<ToolCall> calls, int inputTokens) {
      responses.add(new ModelCompletionResponse(text, "", calls, inputTokens, 0));
      return this;
    }

    @Override
    public boolean supportsNativeTools(ModelConfig model) {
      return true;
    }

    @Override
    public ModelCompletionResponse complete(ModelConfig config, List<ModelMessage> messages) {
      return responses.isEmpty() ? new ModelCompletionResponse("done", "", List.of(), 0, 0)
          : responses.poll();
    }

    @Override
    public ModelCompletionResponse stream(
        ModelConfig config,
        List<ModelMessage> messages,
        ModelStreamCallback callback,
        ModelCancellationToken cancellationToken,
        ModelRequestOptions options)
        throws ModelCompletionException {
      receivedMessages.add(new ArrayList<>(messages));
      return complete(config, messages);
    }
  }

  private static final class RecordingCompactor implements MidRunCompactor {
    int calls = 0;
    List<ModelMessage> segment;
    boolean throwOnCall = false;

    @Override
    public String summarize(List<ModelMessage> segment) {
      calls++;
      this.segment = new ArrayList<>(segment);
      if (throwOnCall) {
        throw new RuntimeException("模拟摘要失败");
      }
      return "早期内容已压缩";
    }
  }

  private static ModelClient clientWith(ScriptedProtocol protocol) {
    ModelProtocolFactory factory = new ModelProtocolFactory();
    factory.register(ModelProtocolType.OPENAI_COMPATIBLE, () -> protocol);
    return new ModelClient(factory);
  }

  private static ModelConfig config() {
    return ModelConfig.builder(
            "test", "test", ModelProtocolType.OPENAI_COMPATIBLE,
            "test-provider", "http://localhost", "k", "test-model")
        .toolCallLimit(100)
        .build();
  }

  private static ToolRegistry fileRegistry() {
    ToolRegistry registry = new ToolRegistry();
    registry.register(new FileReadTool());
    registry.register(new FileWriteTool());
    return registry;
  }

  /** 构造一段估算用量超过触发点的历史（每条 CJK 约 2000 tokens）。 */
  private static List<ModelMessage> bigHistory(int contextSize) {
    int trigger = (int) (contextSize * TokenUsageTracker.COMPACT_TRIGGER_RATIO);
    StringBuilder chunk = new StringBuilder(2_000);
    for (int i = 0; i < 2_000; i++) {
      chunk.append('汉');
    }
    List<ModelMessage> history = new ArrayList<>();
    int total = 0;
    while (total < trigger + 2_000) {
      history.add(new UserModelMessage("历史" + history.size() + "：" + chunk));
      total += 2_000;
    }
    return history;
  }

  private static AgentRunResult run(
      ScriptedProtocol protocol,
      List<ModelMessage> history,
      int contextSize,
      RecordingCompactor compactor,
      Path workspace) {
    return run(protocol, history, contextSize, compactor, workspace, null, null);
  }

  private static AgentRunResult run(
      ScriptedProtocol protocol,
      List<ModelMessage> history,
      int contextSize,
      MidRunCompactor compactor,
      Path workspace,
      ModelCancellationToken cancellation,
      AgentEvent.Listener listener) {
    return run(protocol, history, contextSize, compactor, workspace, cancellation, listener, null);
  }

  private static AgentRunResult run(
      ScriptedProtocol protocol,
      List<ModelMessage> history,
      int contextSize,
      MidRunCompactor compactor,
      Path workspace,
      ModelCancellationToken cancellation,
      AgentEvent.Listener listener,
      AutoCompactGuard guard) {
    AgentSession session =
        new AgentSession(
            clientWith(protocol), fileRegistry(), new ToolExecutor(fileRegistry(), null, null));
    session.setAutoCompactGuard(guard);
    return session.run(
        config(),
        "sys",
        "本次请求",
        history,
        ToolContext.builder().homePath(workspace.toString()).build(),
        cancellation,
        listener,
        new RunContextManager(new TokenUsageTracker(contextSize), 0),
        null,
        null,
        compactor);
  }

  @Test
  void overTriggerCompactsOldestSegmentOnlyOnce(@TempDir Path workspace) throws Exception {
    Files.writeString(workspace.resolve("a.txt"), "hello");
    int contextSize = 20_000;
    List<ModelMessage> history = bigHistory(contextSize);
    RecordingCompactor compactor = new RecordingCompactor();
    // 两轮：第一轮读文件，第二轮结束——验证压缩后不会每轮都重复压缩
    ScriptedProtocol protocol =
        new ScriptedProtocol()
            .enqueue("读一下", List.of(new ToolCall("c1", "file_read", "{\"file_path\":\"a.txt\"}")))
            .enqueue("完成", List.of());

    AgentRunResult result = run(protocol, history, contextSize, compactor, workspace);

    assertFalse(result.isFailed());
    assertEquals(1, compactor.calls, "超触发点只应压缩一次（节奏控制）");
    assertEquals(
        history.size() - ConversationCompaction.MIN_KEEP_MESSAGES,
        compactor.segment.size(),
        "摘要段 = 历史 − 尾部保留条数");

    List<ModelMessage> sent = protocol.receivedMessages.get(0);
    assertTrue(
        sent.stream().anyMatch(m -> m.getContent().startsWith("[早期历史摘要]")
            && m.getContent().contains("早期内容已压缩")),
        "发给模型的历史里应包含摘要消息");
    assertEquals("本次请求", sent.get(sent.size() - 1).getContent(), "本次请求不可被压缩掉");
    assertTrue(
        sent.stream().noneMatch(m -> m.getContent().startsWith("历史0：")),
        "被摘要段的原文不应再出现");
    // 尾部保留的历史仍在（最近历史属于保留段）
    assertTrue(
        sent.stream().anyMatch(m -> m.getContent().startsWith("历史" + (history.size() - 1) + "：")),
        "最近的历史条目必须保留");
  }

  @Test
  void lifecycleReportsMatchingActualMessageEstimates(@TempDir Path workspace) {
    List<ModelMessage> history = bigHistory(20_000);
    ScriptedProtocol protocol = new ScriptedProtocol().enqueue("完成", List.of());
    List<AgentEvent> events = new ArrayList<>();
    run(protocol, history, 20_000, new RecordingCompactor(), workspace, null, events::add);
    List<CompactionStatus> statuses = compactions(events);
    assertEquals(2, statuses.size());
    assertTrue(statuses.get(0).isRunning());
    assertEquals(CompactionStatus.Trigger.MID_RUN, statuses.get(0).getTrigger());
    assertEquals(statuses.get(0).getId(), statuses.get(1).getId());
    assertEquals(CompactionStatus.Phase.SUCCEEDED, statuses.get(1).getPhase());
    assertEquals(TokenEstimator.estimate(history) + TokenEstimator.estimate(new UserModelMessage("本次请求")),
        statuses.get(0).getBeforeTokens());
    List<ModelMessage> sent = protocol.receivedMessages.get(0);
    assertEquals(TokenEstimator.estimate(sent.subList(1, sent.size())), statuses.get(1).getAfterTokens());
  }

  @Test
  void failureAndCancellationAlwaysCloseRunningStatus(@TempDir Path workspace) {
    for (boolean cancel : List.of(false, true)) {
      ModelCancellationToken cancellation = new ModelCancellationToken();
      List<AgentEvent> events = new ArrayList<>();
      ScriptedProtocol protocol = new ScriptedProtocol().enqueue("完成", List.of());
      AgentRunResult result = run(protocol, bigHistory(20_000), 20_000, segment -> {
        if (cancel) cancellation.cancel();
        return cancel ? "取消后不能使用的摘要" : " ";
      }, workspace, cancellation, events::add);
      List<CompactionStatus> statuses = compactions(events);
      assertEquals(2, statuses.size());
      assertEquals(statuses.get(0).getId(), statuses.get(1).getId());
      assertEquals(cancel ? CompactionStatus.Phase.CANCELLED : CompactionStatus.Phase.FAILED,
          statuses.get(1).getPhase());
      assertEquals(cancel, result.isFailed());
      assertEquals(cancel ? 0 : 1, protocol.receivedMessages.size(), "取消后不得再发主模型请求");
    }
  }

  private static List<CompactionStatus> compactions(List<AgentEvent> events) {
    List<CompactionStatus> statuses = new ArrayList<>();
    for (AgentEvent event : events) {
      if (event.getType() == AgentEvent.Type.CONTEXT_COMPACTION) statuses.add(event.getCompaction());
    }
    return statuses;
  }

  @Test
  void belowTriggerDoesNotCompact(@TempDir Path workspace) {
    List<ModelMessage> history = new ArrayList<>();
    history.add(new UserModelMessage("短历史一"));
    history.add(new UserModelMessage("短历史二"));
    RecordingCompactor compactor = new RecordingCompactor();
    ScriptedProtocol protocol = new ScriptedProtocol().enqueue("完成", List.of());

    AgentRunResult result = run(protocol, history, 20_000, compactor, workspace);

    assertFalse(result.isFailed());
    assertEquals(0, compactor.calls, "未超触发点不应调用压缩器");
  }

  @Test
  void compactorFailureFallsBackToTrimming(@TempDir Path workspace) {
    int contextSize = 20_000;
    List<ModelMessage> history = bigHistory(contextSize);
    RecordingCompactor compactor = new RecordingCompactor();
    compactor.throwOnCall = true;
    ScriptedProtocol protocol = new ScriptedProtocol().enqueue("完成", List.of());

    AgentRunResult result = run(protocol, history, contextSize, compactor, workspace);

    assertFalse(result.isFailed(), "摘要失败不得让运行失败（退回原有裁剪）");
    assertEquals(1, compactor.calls);
    List<ModelMessage> sent = protocol.receivedMessages.get(0);
    assertTrue(
        sent.stream().noneMatch(m -> m.getContent().startsWith("[早期历史摘要]")),
        "摘要失败时不应出现摘要消息");
    assertInstanceOfSystemAndRequest(sent);
  }

  private static void assertInstanceOfSystemAndRequest(List<ModelMessage> sent) {
    assertTrue(sent.get(0) instanceof SystemModelMessage, "首条仍是系统提示词");
    assertEquals("本次请求", sent.get(sent.size() - 1).getContent(), "本次请求仍在");
  }

  @Test
  void compactionFailureAlsoThrottlesRetries(@TempDir Path workspace) throws Exception {
    Files.writeString(workspace.resolve("a.txt"), "hello");
    int contextSize = 20_000;
    List<ModelMessage> history = bigHistory(contextSize);
    RecordingCompactor compactor = new RecordingCompactor();
    compactor.throwOnCall = true;
    ScriptedProtocol protocol =
        new ScriptedProtocol()
            .enqueue("读一下", List.of(new ToolCall("c1", "file_read", "{\"file_path\":\"a.txt\"}")))
            .enqueue("完成", List.of());

    AgentRunResult result = run(protocol, history, contextSize, compactor, workspace);

    assertFalse(result.isFailed());
    assertEquals(1, compactor.calls, "摘要失败后不得每轮重试（失败也计入节奏）");
  }

  @Test
  void keptSegmentDoesNotStartWithToolResult(@TempDir Path workspace) {
    int contextSize = 20_000;
    List<ModelMessage> history = bigHistory(contextSize);
    // 末尾 [assistant(tool_call), tool_result, 大 user]：segmentEnd 落在 tool_result 上，
    // 不跳过的话保留段会以 tool_result 开头（其 assistant 已在摘要段内 → 孤儿）。
    history.add(new AssistantModelMessage("", "", List.of(new ToolCall("c1", "t", "{}"))));
    history.add(new ToolModelMessage("结果", "c1", "t"));
    StringBuilder big = new StringBuilder(2_000);
    for (int i = 0; i < 2_000; i++) {
      big.append('汉');
    }
    history.add(new UserModelMessage("尾部用户：" + big));
    RecordingCompactor compactor = new RecordingCompactor();
    ScriptedProtocol protocol = new ScriptedProtocol().enqueue("完成", List.of());

    AgentRunResult result = run(protocol, history, contextSize, compactor, workspace);

    assertFalse(result.isFailed());
    assertEquals(1, compactor.calls);
    List<ModelMessage> sent = protocol.receivedMessages.get(0);
    int summaryIndex = -1;
    for (int i = 0; i < sent.size(); i++) {
      if (sent.get(i).getContent().startsWith("[早期历史摘要]")) {
        summaryIndex = i;
        break;
      }
    }
    assertTrue(summaryIndex >= 0, "应发生了摘要替换");
    assertFalse(
        sent.get(summaryIndex + 1) instanceof ToolModelMessage,
        "摘要消息之后不得紧跟 tool_result（保留段不得以 tool_result 开头）");
  }

  /** 与 6 参 run 相同，但先在 session 上设置入口压缩标记（模拟 maybeCompact 刚压过）。 */
  private static AgentRunResult runWithEntryCompacted(
      ScriptedProtocol protocol,
      List<ModelMessage> history,
      int contextSize,
      RecordingCompactor compactor,
      Path workspace) {
    AgentSession session =
        new AgentSession(
            clientWith(protocol), fileRegistry(), new ToolExecutor(fileRegistry(), null, null));
    session.setEntryCompacted(true);
    return session.run(
        config(),
        "sys",
        "本次请求",
        history,
        ToolContext.builder().homePath(workspace.toString()).build(),
        null,
        null,
        new RunContextManager(new TokenUsageTracker(contextSize), 0),
        null,
        null,
        compactor);
  }

  @Test
  void entryCompactionSuppressesImmediateMidRunCompaction(@TempDir Path workspace) {
    int contextSize = 20_000;
    List<ModelMessage> history = bigHistory(contextSize);
    RecordingCompactor compactor = new RecordingCompactor();
    ScriptedProtocol protocol = new ScriptedProtocol().enqueue("完成", List.of());

    AgentRunResult result =
        runWithEntryCompacted(protocol, history, contextSize, compactor, workspace);

    assertFalse(result.isFailed());
    assertEquals(
        0,
        compactor.calls,
        "入口刚压缩过（持久化摘要）时，首轮不得立刻再次触发 MID_RUN 压缩（连续两条通知）");
  }

  @Test
  void rapidRefillBreakerEndsRunWithExplanation(@TempDir Path workspace) {
    int contextSize = 20_000;
    int threshold = (int) (contextSize * TokenUsageTracker.COMPACT_TRIGGER_RATIO);
    List<ModelMessage> history = bigHistory(contextSize);
    AutoCompactGuard guard = new AutoCompactGuard();
    // 模拟已连续 2 次回填：压缩后用量恰好达到阈值 75%，且只过了 1 轮。
    guard.onCompactionSucceeded(true, 2);
    guard.onResponseUsage((int) (threshold * AutoCompactGuard.RAPID_REFILL_MIN_POST_COMPACT_SHARE));
    guard.recordTurn();
    RecordingCompactor compactor = new RecordingCompactor();
    ScriptedProtocol protocol = new ScriptedProtocol().enqueue("不应被请求", List.of());
    List<AgentEvent> events = new ArrayList<>();

    AgentRunResult result =
        run(protocol, history, contextSize, compactor, workspace, null, events::add, guard);

    assertTrue(result.isFailed(), "rapid-refill 熔断应以失败结束本轮");
    assertEquals(AutoCompactGuard.AUTOCOMPACT_THRASHING_MESSAGE, result.getOutput());
    assertEquals(0, compactor.calls, "熔断后不得再调摘要器");
    assertTrue(protocol.receivedMessages.isEmpty(), "熔断后不得再发主模型请求");
    assertFalse(guard.isCompacted(), "触发后应重置跟踪链，下一轮可重新开始");
    for (AgentEvent event : events) {
      assertNotEquals(AgentEvent.Type.CONTEXT_COMPACTION, event.getType());
    }
  }

  private static List<ToolCall> fourReads() {
    return List.of(
        new ToolCall("c-a", "file_read", "{\"file_path\":\"a.txt\"}"),
        new ToolCall("c-b", "file_read", "{\"file_path\":\"b.txt\"}"),
        new ToolCall("c-c", "file_read", "{\"file_path\":\"c.txt\"}"),
        new ToolCall("c-d", "file_read", "{\"file_path\":\"d.txt\"}"));
  }

  @Test
  void successfulMidRunCompactionCapturesPostCompactUsageAndTurn(@TempDir Path workspace) {
    int contextSize = 100_000;
    List<ModelMessage> history = bigHistory(contextSize);
    RecordingCompactor compactor = new RecordingCompactor();
    ScriptedProtocol protocol = new ScriptedProtocol().enqueueWithUsage("完成", List.of(), 90_000);
    AutoCompactGuard guard = new AutoCompactGuard();

    AgentRunResult result =
        run(protocol, history, contextSize, compactor, workspace, null, null, guard);

    assertFalse(result.isFailed(), result.getOutput());
    assertEquals(1, compactor.calls);
    assertTrue(guard.isCompacted());
    assertEquals(90_000, guard.getPostCompactPromptTokens(),
        "压缩后首次响应的 usage 应作为 rapid-refill 基线");
    assertEquals(1, guard.getTurnsSinceCompact(), "一次模型响应计一轮");
  }

  @Test
  void consecutiveMidRunFailuresTripCircuitAfterThreeAttempts(@TempDir Path workspace)
      throws Exception {
    for (String name : List.of("a.txt", "b.txt", "c.txt", "d.txt")) {
      Files.writeString(workspace.resolve(name), "hello");
    }
    int contextSize = 100_000;
    List<ModelMessage> history = bigHistory(contextSize);
    RecordingCompactor compactor = new RecordingCompactor();
    compactor.throwOnCall = true;
    ScriptedProtocol protocol = new ScriptedProtocol();
    // 每轮 4 个工具调用（+5 条消息）：失败尝试后需两轮凑够 8 条消息再次尝试。
    for (int i = 0; i < 6; i++) {
      protocol.enqueue("继续", fourReads());
    }
    protocol.enqueue("完成", List.of());
    AutoCompactGuard guard = new AutoCompactGuard();
    List<AgentEvent> events = new ArrayList<>();

    AgentRunResult result =
        run(protocol, history, contextSize, compactor, workspace, null, events::add, guard);

    assertFalse(result.isFailed(), "熔断只停止自动压缩，不应让运行失败: " + result.getOutput());
    assertEquals(3, compactor.calls, "连续失败 3 次后熔断，第 4 次不再调用摘要器");
    assertTrue(guard.isFailureCircuitTripped());
    assertEquals(3, guard.getConsecutiveFailures());
    long notes =
        events.stream()
            .filter(e -> e.getType() == AgentEvent.Type.PROGRESS)
            .filter(e -> AutoCompactGuard.CONTEXT_EXHAUSTED_NOTE.equals(e.getMessage()))
            .count();
    assertEquals(1, notes, "上下文仍超阈值时只提示一次");
  }

  @Test
  void overflowAfterRequestRecompactsOldHistoryAndRetries(@TempDir Path workspace) {
    int contextSize = 100_000;
    List<ModelMessage> history = bigHistory(contextSize);
    RecordingCompactor compactor = new RecordingCompactor();
    final int[] attempts = {0};
    ScriptedProtocol protocol =
        new ScriptedProtocol() {
          @Override
          public ModelCompletionResponse stream(
              ModelConfig config,
              List<ModelMessage> messages,
              ModelStreamCallback callback,
              ModelCancellationToken cancellationToken,
              ModelRequestOptions options)
              throws ModelCompletionException {
            receivedMessages.add(new ArrayList<>(messages));
            if (++attempts[0] == 1) {
              throw new ModelCompletionException(
                  "HTTP 400: {\"error\":{\"code\":\"context_length_exceeded\"}}");
            }
            return new ModelCompletionResponse("完成", "", List.of(), 0, 0);
          }
        };

    AgentRunResult result =
        runWithEntryCompacted(protocol, history, contextSize, compactor, workspace);

    assertFalse(result.isFailed(), "超限后再压缩应成功重试");
    assertEquals(1, compactor.calls, "主请求超限时应先用 mid-run 摘要器再压一次最旧历史");
    assertEquals(2, protocol.receivedMessages.size(), "压缩后应重发一次请求");
    List<ModelMessage> retried = protocol.receivedMessages.get(1);
    assertTrue(
        retried.stream().anyMatch(m -> m.getContent().startsWith("[早期历史摘要]")),
        "重试请求里应包含新的摘要消息");
  }
}
