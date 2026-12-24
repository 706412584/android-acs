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

package com.tom.rv2ide.ai.agent.context;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tom.rv2ide.ai.protocol.ModelCompletionException;
import org.junit.jupiter.api.Test;

/** 对齐 cc-haha 的上下文超限/中转轮数上限识别。 */
final class ContextLimitDetectorTest {

  @Test
  void matchesProviderOverflowWordings() {
    assertTrue(
        ContextLimitDetector.isContextOverflowMessage(
            "HTTP 400: context_length_exceeded"));
    assertTrue(
        ContextLimitDetector.isContextOverflowMessage(
            "HTTP 400: prompt is too long: 210000 tokens > 200000 maximum"));
    assertTrue(
        ContextLimitDetector.isContextOverflowMessage(
            "HTTP 400: This model's maximum context length is 8192 tokens"));
    assertTrue(
        ContextLimitDetector.isContextOverflowMessage(
            "HTTP 400: {\"error\":{\"type\":\"context_too_large\","
                + "\"message\":\"Your input exceeds the context window of this model\"}}"));
    assertTrue(ContextLimitDetector.isContextOverflowMessage("HTTP 400: 输入超长"));
    assertTrue(ContextLimitDetector.isContextOverflowMessage("HTTP 400: 已超出上下文限制"));
    // Python 中转把中文序列化成 Unicode 转义序列（可能多层转义）。
    assertTrue(
        ContextLimitDetector.isContextOverflowMessage("HTTP 400: \\\\u8f93\\\\u5165\\\\u8d85\\\\u957f"));
  }

  @Test
  void excludesNonOverflowErrors() {
    assertFalse(ContextLimitDetector.isContextOverflowMessage("HTTP 400: invalid request format"));
    assertFalse(ContextLimitDetector.isContextOverflowMessage("boom"));
    assertFalse(
        ContextLimitDetector.isContextOverflowMessage(
            "HTTP 400: invalid context length: must be positive"));
    assertFalse(
        ContextLimitDetector.isContextOverflowMessage(
            "HTTP 400: max_tokens is too large"));
    assertFalse(
        ContextLimitDetector.isContextOverflowMessage(
            "HTTP 429: rate limit exceeded; context_length_exceeded"),
        "限流不是超限：不能触发裁剪/压缩重试");
    assertFalse(ContextLimitDetector.isContextOverflowMessage(null));
  }

  @Test
  void parsesActualAndLimitTokenCounts() {
    int[] anthropic =
        ContextLimitDetector.parseTokenCounts(
            "prompt is too long: 210000 tokens > 200000 maximum");
    assertEquals(210000, anthropic[0]);
    assertEquals(200000, anthropic[1]);

    int[] openai =
        ContextLimitDetector.parseTokenCounts(
            "This model's maximum context length is 8192 tokens. However, you requested 9000 tokens.");
    assertEquals(9000, openai[0]);
    assertEquals(8192, openai[1]);

    int[] kimi =
        ContextLimitDetector.parseTokenCounts("exceeded model token limit: 128000 (requested: 130000)");
    assertEquals(130000, kimi[0]);
    assertEquals(128000, kimi[1]);

    int[] unknown = ContextLimitDetector.parseTokenCounts("prompt is too long");
    assertEquals(-1, unknown[0]);
    assertEquals(-1, unknown[1]);
  }

  @Test
  void parsesRelayTurnLimitFromChineseAndEnglishMessages() {
    String chinese =
        "HTTP 400: {\"error\":{\"code\":\"session_turn_limit_exceeded\","
            + "\"message\":\"当前会话模型已回复 100 轮，达到上限。Codex 请输入 /compact 压缩上下文后继续。\"}}";
    assertTrue(ContextLimitDetector.isRelayTurnLimitMessage(chinese));
    assertEquals(100, ContextLimitDetector.parseRelayTurnLimit(chinese));

    assertEquals(50, ContextLimitDetector.parseRelayTurnLimit("Reached 50 turns; please compact"));
    assertEquals(0, ContextLimitDetector.parseRelayTurnLimit("prompt is too long"));
    assertFalse(ContextLimitDetector.isRelayTurnLimitMessage("prompt is too long"));
  }

  @Test
  void providerContextLimitPrefersStatedLimitAndFallsBackToRejectedSize() {
    assertEquals(
        200_000,
        ContextLimitDetector.providerContextLimit(
            new RuntimeException("HTTP 400: prompt is too long: 210000 tokens > 200000 maximum"),
            210_000));
    assertEquals(
        131_072,
        ContextLimitDetector.providerContextLimit(
            new RuntimeException(
                "HTTP 400: This model's maximum context length is 131072 tokens. "
                    + "However, you requested 140000 tokens."),
            50_000));
    // 错误没报数字：被拒请求规模足够大时，用它作为上限（上限不高于被拒请求）。
    assertEquals(
        40_000,
        ContextLimitDetector.providerContextLimit(
            new RuntimeException("HTTP 400: context_length_exceeded"), 40_000));
    // 请求太小说明不是窗口问题：不学习。
    assertEquals(
        -1,
        ContextLimitDetector.providerContextLimit(
            new RuntimeException("HTTP 400: context_length_exceeded"), 8_000));
    assertEquals(
        -1, ContextLimitDetector.providerContextLimit(new RuntimeException("超限无数字"), -1));
    // 15,999 低于 MODEL_CONTEXT_WINDOW_MIN(16,000)；恰好 16,000 可用。
    assertEquals(
        -1, ContextLimitDetector.providerContextLimit(new RuntimeException("prompt is too long"), 15_999));
    assertEquals(
        16_000,
        ContextLimitDetector.providerContextLimit(new RuntimeException("prompt is too long"), 16_000));
  }

  @Test
  void compactRequestRejectionIncludesCauseChainAnd413() {
    RuntimeException wrapped =
        new RuntimeException("summary failed", new IllegalStateException("prompt is too long"));
    assertTrue(ContextLimitDetector.isCompactRequestRejected(wrapped));
    assertTrue(
        ContextLimitDetector.isCompactRequestRejected(
            new ModelCompletionException("HTTP 413").withHttpStatus(413)));
    assertTrue(
        ContextLimitDetector.isCompactRequestRejected(
            new ModelCompletionException("HTTP 400: Request Entity Too Large")));
    assertFalse(ContextLimitDetector.isCompactRequestRejected(new RuntimeException("网络断开")));
    assertFalse(ContextLimitDetector.isCompactRequestRejected(null));
  }
}
