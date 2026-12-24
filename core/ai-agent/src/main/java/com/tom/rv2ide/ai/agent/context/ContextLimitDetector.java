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

import com.tom.rv2ide.ai.protocol.ModelCompletionException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 上下文超限类错误的文本识别（估算之外的最后一道判断）。
 *
 * <p><b>为什么需要单独一类</b>：主请求和压缩请求都可能被服务端以「上下文超限」拒绝。
 * 不同服务商/中转的措辞差别很大（Anthropic 的 {@code prompt is too long}、OpenAI 的
 * {@code context_length_exceeded}、国产中转的「已回复 100 轮，达到上限」等），如果只在
 * 调用点写一两个关键词，换一家服务商就会漏判：压缩请求失败 → 压缩永远做不成 →
 * 用户每次发消息都撞同一个 400。
 *
 * <p>规则对齐参考实现 cc-haha（{@code services/api/errors.ts} 的
 * {@code CONTEXT_OVERFLOW_PATTERNS} + {@code TOKEN_COUNT_FORMATS} +
 * {@code truncateHeadForPTLRetry} 的轮数上限解析），只保留与压缩重试相关的部分。
 */
public final class ContextLimitDetector {

  private ContextLimitDetector() {}

  /** Python 中转常把中文序列化成 Unicode 转义序列（反斜杠 u 加四位十六进制），且可能多层转义。先解码再匹配。 */
  private static final Pattern UNICODE_ESCAPE = Pattern.compile("\\\\+u([0-9a-fA-F]{4})");

  private static final Pattern[] CONTEXT_OVERFLOW_PATTERNS = {
      Pattern.compile("prompt is too long", Pattern.CASE_INSENSITIVE),
      Pattern.compile("input is too long for (?:the )?(?:requested|selected) model", Pattern.CASE_INSENSITIVE),
      Pattern.compile("context_length_exceeded", Pattern.CASE_INSENSITIVE),
      Pattern.compile("model_context_window_exceeded", Pattern.CASE_INSENSITIVE),
      Pattern.compile("maximum context length", Pattern.CASE_INSENSITIVE),
      Pattern.compile("exceeds? the context window", Pattern.CASE_INSENSITIVE),
      Pattern.compile("context window exceed(?:ed|s)", Pattern.CASE_INSENSITIVE),
      Pattern.compile("context_too_large", Pattern.CASE_INSENSITIVE),
      Pattern.compile("context length exceeded", Pattern.CASE_INSENSITIVE),
      Pattern.compile("supports only \\d+\\s*k?\\s*(?:tokens?\\s+of\\s+)?context", Pattern.CASE_INSENSITIVE),
      Pattern.compile("input token exceed", Pattern.CASE_INSENSITIVE),
      Pattern.compile("exceeded model token limit", Pattern.CASE_INSENSITIVE),
      Pattern.compile("range of input length should be", Pattern.CASE_INSENSITIVE),
      Pattern.compile("prompt (?:too long|exceeds max length|超长)", Pattern.CASE_INSENSITIVE),
      Pattern.compile("OutofContextError|exceed max message tokens", Pattern.CASE_INSENSITIVE),
      Pattern.compile("input token count.*exceeds the maximum", Pattern.CASE_INSENSITIVE),
      Pattern.compile("input token count is \\d+ but model only supports up to", Pattern.CASE_INSENSITIVE),
      Pattern.compile("longer than the maximum model length", Pattern.CASE_INSENSITIVE),
      Pattern.compile("maximum prompt length is \\d+", Pattern.CASE_INSENSITIVE),
      Pattern.compile("exceeds the available context size", Pattern.CASE_INSENSITIVE),
      Pattern.compile("requested input length \\d+ exceeds maximum input length", Pattern.CASE_INSENSITIVE),
      Pattern.compile("exceeds (?:the )?maximum allowed input length", Pattern.CASE_INSENSITIVE),
      Pattern.compile("number of input tokens exceeds maximum length", Pattern.CASE_INSENSITIVE),
      Pattern.compile("tokens in request more than max tokens allowed", Pattern.CASE_INSENSITIVE),
      Pattern.compile("too large for the model'?s configured input limit", Pattern.CASE_INSENSITIVE),
      Pattern.compile("is longer than the model'?s context length", Pattern.CASE_INSENSITIVE),
      Pattern.compile("greater than the context length", Pattern.CASE_INSENSITIVE),
      Pattern.compile("context length is only \\d+ tokens", Pattern.CASE_INSENSITIVE),
      Pattern.compile("prompt has [\\d,]+ tokens?, but the configured context size is", Pattern.CASE_INSENSITIVE),
      // 既有 AgentSession 识别词（勿删除：主请求反应式收缩依赖它们）。
      Pattern.compile("input length and", Pattern.CASE_INSENSITIVE),
      Pattern.compile("too many tokens", Pattern.CASE_INSENSITIVE),
      Pattern.compile("reduce the length", Pattern.CASE_INSENSITIVE),
      Pattern.compile("context window", Pattern.CASE_INSENSITIVE),
      // 中文直连/中转措辞。
      Pattern.compile("(?:超出|超过)[^\\n]{0,12}上下文|上下文[^\\n]{0,12}(?:超出|超限|过长)", Pattern.CASE_INSENSITIVE),
      Pattern.compile("输入[^\\n]{0,12}超长", Pattern.CASE_INSENSITIVE),
  };

  /** 与超限共享措辞、但压缩修不了的情形（max_tokens 过大 / 限流）。 */
  private static final Pattern[] NOT_CONTEXT_OVERFLOW_PATTERNS = {
      Pattern.compile("'?max_tokens'? or '?max_completion_tokens'? is too large", Pattern.CASE_INSENSITIVE),
      Pattern.compile("max[_ ]tokens must be (?:less than|at most)", Pattern.CASE_INSENSITIVE),
      Pattern.compile("rate[ _-]?limit", Pattern.CASE_INSENSITIVE),
      Pattern.compile("too many requests", Pattern.CASE_INSENSITIVE),
  };

  /** 中转按「模型已回复轮数」拒绝（如 Codex 中转的 session_turn_limit_exceeded）。 */
  private static final Pattern RELAY_TURN_LIMIT = Pattern.compile(
      "(?:已满|超过|已回复)\\s*(\\d+)\\s*轮|(?:reached|more than)\\s+(\\d+)\\s+(?:model\\s+)?turns?",
      Pattern.CASE_INSENSITIVE);

  /** 请求级「太大」拒绝（中转 413 等）。 */
  private static final Pattern[] REQUEST_TOO_LARGE_PATTERNS = {
      Pattern.compile("request too large", Pattern.CASE_INSENSITIVE),
      Pattern.compile("request_too_large", Pattern.CASE_INSENSITIVE),
      Pattern.compile("payload too large", Pattern.CASE_INSENSITIVE),
      Pattern.compile("entity too large", Pattern.CASE_INSENSITIVE),
      Pattern.compile("content length exceeds", Pattern.CASE_INSENSITIVE),
      Pattern.compile("content_length_exceeds_threshold", Pattern.CASE_INSENSITIVE),
      Pattern.compile("input content length exceeds", Pattern.CASE_INSENSITIVE),
  };

  /**
   * 各家「超限」错误里说明实际用量与上限的格式：{actualGroup, limitGroup}（0 表示缺省）。
   * 对齐 cc-haha {@code TOKEN_COUNT_FORMATS}；Java 数组下标从 0 开始。
   */
  private static final Object[][] TOKEN_COUNT_FORMATS = {
      // Anthropic: "prompt is too long: 210000 tokens > 200000 maximum"
      {Pattern.compile("prompt is too long[^0-9]*(\\d+)\\s*tokens?\\s*>\\s*(\\d+)",
          Pattern.CASE_INSENSITIVE), 0, 1},
      // OpenAI, DeepSeek, OpenRouter, vLLM
      {Pattern.compile(
          "maximum context length is\\s+(\\d+)\\s+tokens?\\.\\s*(?:however,\\s*)?"
              + "(?:you requested(?: about)?|your messages resulted in|your prompt contains)"
              + "\\s+(\\d+)\\s+(?:input\\s+)?tokens?\\b",
          Pattern.CASE_INSENSITIVE), 1, 0},
      // Moonshot Kimi
      {Pattern.compile("exceeded model token limit:\\s*(\\d+)\\s*\\(requested:\\s*(\\d+)\\)",
          Pattern.CASE_INSENSITIVE), 1, 0},
      // Gemini
      {Pattern.compile(
          "input token count \\((\\d+)\\) exceeds the maximum number of tokens allowed \\((\\d+)\\)",
          Pattern.CASE_INSENSITIVE), 0, 1},
      {Pattern.compile("input token count is (\\d+) but model only supports up to (\\d+)",
          Pattern.CASE_INSENSITIVE), 0, 1},
      // vLLM
      {Pattern.compile("prompt \\(length (\\d+)\\) is longer than the maximum model length of (\\d+)",
          Pattern.CASE_INSENSITIVE), 0, 1},
      // xAI
      {Pattern.compile("maximum prompt length is (\\d+) but the request contains (\\d+) tokens",
          Pattern.CASE_INSENSITIVE), 1, 0},
      // Mistral
      {Pattern.compile(
          "prompt contains (\\d+) tokens.*?too large for model with (\\d+) maximum context length",
          Pattern.CASE_INSENSITIVE | Pattern.DOTALL), 0, 1},
      // Qwen / DashScope 只给上限
      {Pattern.compile("range of input length should be \\[\\s*\\d+\\s*,\\s*(\\d+)\\s*\\]",
          Pattern.CASE_INSENSITIVE), -1, 0},
  };

  /** 把异常链上的消息拼成一段可匹配文本（不包含堆栈，避免噪声）。 */
  public static String describe(Throwable error) {
    if (error == null) {
      return "";
    }
    StringBuilder out = new StringBuilder();
    Throwable current = error;
    int depth = 0;
    while (current != null && depth < 8) {
      String message = current.getMessage();
      if (message != null && !message.isEmpty()) {
        if (out.length() > 0) {
          out.append('\n');
        }
        out.append(message);
        if (out.length() > 100_000) {
          break;
        }
      }
      current = current.getCause();
      depth++;
    }
    return out.toString();
  }

  /** 文本是否像「上下文窗口超限」拒绝（含中文/中转措辞，排除 max_tokens/限流误判）。 */
  public static boolean isContextOverflowMessage(String raw) {
    if (raw == null || raw.isEmpty()) {
      return false;
    }
    String text = decodeUnicodeEscapes(raw);
    boolean matched = false;
    for (Pattern pattern : CONTEXT_OVERFLOW_PATTERNS) {
      if (pattern.matcher(text).find()) {
        matched = true;
        break;
      }
    }
    if (!matched) {
      return false;
    }
    for (Pattern pattern : NOT_CONTEXT_OVERFLOW_PATTERNS) {
      if (pattern.matcher(text).find()) {
        return false;
      }
    }
    return true;
  }

  /** 是否为中转的「模型已回复 N 轮达到上限」拒绝。 */
  public static boolean isRelayTurnLimitMessage(String raw) {
    if (raw == null || raw.isEmpty()) {
      return false;
    }
    String text = decodeUnicodeEscapes(raw);
    return text.contains("session_turn_limit_exceeded")
        || RELAY_TURN_LIMIT.matcher(text).find();
  }

  /**
   * 从「已回复/已满/超过 N 轮」或 "reached/more than N turns" 里解析轮数上限。
   *
   * @return 上限；解析不到返回 0
   */
  public static int parseRelayTurnLimit(String raw) {
    if (raw == null || raw.isEmpty()) {
      return 0;
    }
    Matcher matcher = RELAY_TURN_LIMIT.matcher(decodeUnicodeEscapes(raw));
    if (!matcher.find()) {
      return 0;
    }
    String value = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
    try {
      int parsed = Integer.parseInt(value);
      return parsed > 0 ? parsed : 0;
    } catch (NumberFormatException e) {
      return 0;
    }
  }

  /**
   * 解析错误文本里声明的实际用量与上限。
   *
   * @return 长度 2 的数组 {@code [actualTokens, limitTokens]}；未知项为 -1
   */
  public static int[] parseTokenCounts(String raw) {
    int[] unknown = {-1, -1};
    if (raw == null || raw.isEmpty()) {
      return unknown;
    }
    String text = decodeUnicodeEscapes(raw);
    for (Object[] format : TOKEN_COUNT_FORMATS) {
      Matcher matcher = ((Pattern) format[0]).matcher(text);
      if (!matcher.find()) {
        continue;
      }
      int actualIndex = (Integer) format[1];
      int limitIndex = (Integer) format[2];
      int limit = parsePositive(matcher.group(limitIndex + 1));
      int actual = actualIndex < 0 ? -1 : parsePositive(matcher.group(actualIndex + 1));
      if (limit > 0 && (actualIndex < 0 || actual > 0)) {
        return new int[] {actual, limit};
      }
    }
    return unknown;
  }

  /**
   * 从一次超限拒绝中推断服务商声明的硬上限（对齐 cc-haha {@code getProviderContextLimit}）：
   * <ul>
   *   <li>错误文本明确给出 limit（如 {@code prompt is too long: 210000 tokens > 200000 maximum}）
   *       就用它；</li>
   *   <li>否则，若被拒请求本身的估算规模已经达到 {@link ProviderContextLimits#MIN_CONTEXT_WINDOW}，
   *       说明上限不高于它，用请求规模作为上限；</li>
   *   <li>请求太小（更像是别的原因被拒）或无从估算时返回 -1（不学习）。</li>
   * </ul>
   */
  public static int providerContextLimit(Throwable error, int rejectedRequestTokens) {
    String text = describe(error);
    if (!text.isEmpty()) {
      int[] counts = parseTokenCounts(text);
      if (counts[1] > 0) {
        return counts[1];
      }
    }
    return rejectedRequestTokens >= ProviderContextLimits.MIN_CONTEXT_WINDOW
        ? rejectedRequestTokens
        : -1;
  }

  /**
   * 压缩请求是否被服务端以「太大/超限」拒绝：上下文超限、中转轮数上限、
   * 413/请求过大。这类拒绝可以通过裁掉最旧历史后重试摘要来解决。
   */
  public static boolean isCompactRequestRejected(Throwable error) {
    if (error == null) {
      return false;
    }
    if (hasHttpStatus(error, 413)) {
      return true;
    }
    String text = describe(error);
    if (text.isEmpty()) {
      return false;
    }
    if (isContextOverflowMessage(text) || isRelayTurnLimitMessage(text)) {
      return true;
    }
    for (Pattern pattern : REQUEST_TOO_LARGE_PATTERNS) {
      if (pattern.matcher(text).find()) {
        return true;
      }
    }
    return false;
  }

  private static boolean hasHttpStatus(Throwable error, int status) {
    Throwable current = error;
    int depth = 0;
    while (current != null && depth < 8) {
      if (current instanceof ModelCompletionException
          && ((ModelCompletionException) current).httpStatus() == status) {
        return true;
      }
      current = current.getCause();
      depth++;
    }
    return false;
  }

  private static int parsePositive(String value) {
    if (value == null) {
      return -1;
    }
    try {
      int parsed = Integer.parseInt(value);
      return parsed > 0 ? parsed : -1;
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  /** 还原 JSON 序列化产生的 Unicode 转义序列（含多层转义）。 */
  static String decodeUnicodeEscapes(String text) {
    Matcher matcher = UNICODE_ESCAPE.matcher(text);
    if (!matcher.find()) {
      return text;
    }
    StringBuffer out = new StringBuffer(text.length());
    do {
      int codePoint = Integer.parseInt(matcher.group(1), 16);
      matcher.appendReplacement(out, Matcher.quoteReplacement(String.valueOf((char) codePoint)));
    } while (matcher.find());
    matcher.appendTail(out);
    return out.toString();
  }

  /** 供测试/调试：列出匹配到的上下文超限模式。 */
  static List<String> matchedOverflowPatterns(String raw) {
    List<String> matched = new ArrayList<>();
    if (raw == null) {
      return matched;
    }
    String text = decodeUnicodeEscapes(raw);
    for (Pattern pattern : CONTEXT_OVERFLOW_PATTERNS) {
      if (pattern.matcher(text).find()) {
        matched.add(pattern.pattern());
      }
    }
    return matched;
  }
}
