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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tom.rv2ide.ai.agent.context.ProviderContextLimits;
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
import com.tom.rv2ide.ai.protocol.UserModelMessage;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.ToolExecutor;
import com.tom.rv2ide.ai.tool.ToolRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 主请求被服务商判超限、压缩重试被接受后：记住服务商声明的硬上限并让后续阈值跟随
 * （对齐 cc-haha rememberProviderContextLimit / getEffectiveModelContextWindow）。
 */
final class ProviderContextLimitRecoveryTest {

  @TempDir Path dir;

  private Path limitsFile() {
    return dir.resolve("provider-context-limits.json");
  }

  @BeforeEach
  void setUp() {
    ProviderContextLimits.configureStorage(limitsFile());
    ProviderContextLimits.resetForTesting(false);
  }

  @AfterEach
  void tearDown() {
    ProviderContextLimits.resetForTesting(false);
    ProviderContextLimits.configureStorage(null);
  }

  /** 第一次（或前两次）请求抛超限，之后返回成功响应。 */
  private static final class OverflowThenReplyProtocol implements ModelProtocol {
    final int rejections;
    final String error;
    final int successInputTokens;
    int calls;
    final List<List<ModelMessage>> received = new ArrayList<>();

    OverflowThenReplyProtocol(int rejections, String error, int successInputTokens) {
      this.rejections = rejections;
      this.error = error;
      this.successInputTokens = successInputTokens;
    }

    @Override
    public boolean supportsNativeTools(ModelConfig model) {
      return true;
    }

    @Override
    public ModelCompletionResponse complete(ModelConfig config, List<ModelMessage> messages)
        throws ModelCompletionException {
      return stream(config, messages, null, null, null);
    }

    @Override
    public ModelCompletionResponse stream(
        ModelConfig config,
        List<ModelMessage> messages,
        ModelStreamCallback callback,
        ModelCancellationToken cancellationToken,
        ModelRequestOptions options)
        throws ModelCompletionException {
      received.add(new ArrayList<>(messages));
      calls++;
      if (calls <= rejections) {
        throw new ModelCompletionException("HTTP 400: " + error);
      }
      return new ModelCompletionResponse("完成", "", List.of(), successInputTokens, 10);
    }
  }

  private static ModelClient clientWith(ModelProtocol protocol) {
    ModelProtocolFactory factory = new ModelProtocolFactory();
    factory.register(ModelProtocolType.OPENAI_COMPATIBLE, () -> protocol);
    return new ModelClient(factory);
  }

  private static ModelConfig config(int contextSize) {
    return ModelConfig.builder(
            "test", "test", ModelProtocolType.OPENAI_COMPATIBLE, "test",
            "http://limit.test/v1", "k", "limit-model")
        .toolCallLimit(10)
        .contextSize(contextSize)
        .build();
  }

  private static List<ModelMessage> history(int count) {
    String chunk = "汉".repeat(2_000);
    List<ModelMessage> history = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      history.add(new UserModelMessage("历史" + i + "：" + chunk));
    }
    return history;
  }

  private AgentRunResult run(
      ModelProtocol protocol,
      ModelConfig config,
      List<ModelMessage> history,
      RunContextManager contextManager) {
    AgentSession session =
        new AgentSession(
            clientWith(protocol), new ToolRegistry(),
            new ToolExecutor(new ToolRegistry(), null, null));
    return session.run(
        config,
        "sys",
        "本次请求",
        history,
        ToolContext.builder().homePath(dir.toString()).build(),
        null,
        null,
        contextManager);
  }

  @Test
  void acceptedRetryRemembersStatedLimitAndUpdatesContextSize() throws Exception {
    ModelConfig config = config(200_000);
    String key = ProviderContextLimits.keyFor(config);
    OverflowThenReplyProtocol protocol =
        new OverflowThenReplyProtocol(
            1, "prompt is too long: 210000 tokens > 90000 maximum", 60_000);
    RunContextManager contextManager =
        new RunContextManager(
            new TokenUsageTracker(ConversationCompaction.contextSizeOf(config)), 0);

    AgentRunResult result = run(protocol, config, history(6), contextManager);

    assertFalse(result.isFailed(), "收缩后重试应成功: " + result.getOutput());
    assertEquals(2, protocol.calls, "首请求被拒后应重试一次");
    assertTrue(
        protocol.received.get(1).size() < protocol.received.get(0).size(),
        "重试请求应小于被拒请求");
    assertEquals(90_000, ProviderContextLimits.reportedLimit(key),
        "重试被接受后应记住错误中声明的上限");
    assertTrue(Files.exists(limitsFile()), "上限应落盘供后续进程使用");
    assertEquals(90_000, ConversationCompaction.contextSizeOf(config),
        "后续压缩窗口跟随真实上限");
    assertEquals(90_000, contextManager.contextSize(), "当前运行的窗口估算立即更新");
  }

  @Test
  void rejectedRetryIsNotRemembered() {
    ModelConfig config = config(200_000);
    String key = ProviderContextLimits.keyFor(config);
    OverflowThenReplyProtocol protocol =
        new OverflowThenReplyProtocol(
            2, "prompt is too long: 210000 tokens > 90000 maximum", 60_000);
    RunContextManager contextManager =
        new RunContextManager(
            new TokenUsageTracker(ConversationCompaction.contextSizeOf(config)), 0);

    AgentRunResult result = run(protocol, config, history(6), contextManager);

    assertTrue(result.isFailed(), "重试仍超限应以失败结束");
    assertEquals(-1, ProviderContextLimits.reportedLimit(key),
        "重试未被接受就学不到可信上限");
    assertFalse(Files.exists(limitsFile()));
    assertEquals(200_000, contextManager.contextSize());
  }

  @Test
  void errorWithoutCountsUsesRejectedRequestSizeAsLimit() {
    ModelConfig config = config(200_000);
    List<ModelMessage> history = history(10);
    int expectedRejectedTokens =
        TokenEstimator.estimate(history) + TokenEstimator.estimate(new UserModelMessage("本次请求"));
    assertTrue(expectedRejectedTokens >= ProviderContextLimits.MIN_CONTEXT_WINDOW);
    OverflowThenReplyProtocol protocol =
        new OverflowThenReplyProtocol(1, "context_length_exceeded", 60_000);
    RunContextManager contextManager =
        new RunContextManager(
            new TokenUsageTracker(ConversationCompaction.contextSizeOf(config)), 0);

    AgentRunResult result = run(protocol, config, history, contextManager);

    assertFalse(result.isFailed(), result.getOutput());
    assertEquals(
        expectedRejectedTokens,
        ProviderContextLimits.reportedLimit(ProviderContextLimits.keyFor(config)),
        "错误没报数字时，被拒请求规模足够大就用它作为上限");
    assertEquals(expectedRejectedTokens, ConversationCompaction.contextSizeOf(config));
  }
}
