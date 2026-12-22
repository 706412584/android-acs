/*
 * This file is part of AndroidCodeStudio.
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

package com.tom.rv2ide.ai.agent.context;

import com.tom.rv2ide.ai.protocol.AssistantModelMessage;
import com.tom.rv2ide.ai.protocol.ModelMessage;
import com.tom.rv2ide.ai.protocol.ToolModelMessage;
import com.tom.rv2ide.ai.tool.api.ToolCall;
import java.util.ArrayList;
import java.util.List;

/**
 * 把一段对话历史摘要为要点。
 *
 * <p><b>为什么需要压缩而不只是裁剪</b>：裁剪会永久丢失信息——用户早期说过的约束
 * （"别改这个文件"、"用 Kotlin 不用 Java"）被丢掉后，模型会在后续轮次里违反它。
 * 压缩把这段历史换成一段摘要，用少量 token 保住关键约束。
 *
 * <p><b>为什么模型调用是可注入接口</b>：摘要质量依赖真实模型，但"何时压缩、
 * 压缩哪一段、失败怎么办"这些决策逻辑与网络无关。把调用抽象为
 * {@link Summarizer} 后，决策逻辑可 JVM 单测；真实实现由 app 层注入。
 *
 * <p><b>失败必须降级而非抛错</b>：压缩是优化手段，不是主流程。摘要调用失败时
 * 返回 {@code null}，调用方回退到纯裁剪——绝不能因为压缩失败让用户发不出消息。
 */
public final class ContextCompactor {

  /** 摘要提示词。要求保留可执行的约束与结论，而非复述过程。 */
  static final String SUMMARIZE_INSTRUCTION =
      "请把下面这段编码助手对话压缩为要点摘要，用于替代原始历史继续对话。\n"
          + "必须保留：\n"
          + "1. 用户提出的约束与偏好（不要做什么、必须用什么）\n"
          + "2. 已确认的技术结论与决策\n"
          + "3. 已修改的文件及其作用\n"
          + "4. 尚未完成的待办\n"
          + "不要保留：寒暄、失败的尝试细节、重复的工具输出。\n"
          + "直接输出摘要正文，不要加前言。";

  /** 摘要模型调用。实现方负责真正发起请求。 */
  public interface Summarizer {
    /**
     * @param prompt 已拼好的摘要请求
     * @return 摘要正文；失败时返回 {@code null} 或空串
     */
    String summarize(String prompt) throws Exception;
  }

  private ContextCompactor() {}

  /** 摘要请求本身被「上下文超限/轮数上限/413」拒绝后，最多裁头重试几次（对齐 cc-haha）。 */
  static final int MAX_PTL_RETRIES = 3;

  /**
   * 压缩一段消息为摘要。
   *
   * <p><b>压缩请求自身也可能超限</b>：待摘要段虽然按主模型窗口选过，但中转/服务商的
   * 真实上限可能更小，或中转还有「已回复 N 轮」的轮数上限（Codex 中转 100 轮实测
   * 措辞：{@code session_turn_limit_exceeded}）。此时直接把压缩判失败会让会话永远
   * 卡在「发消息 → 超限 → 压不动」的循环里。对齐 cc-haha 的
   * {@code truncateHeadForPTLRetry}：识别这类拒绝后，丢弃最旧的一段 API 轮次再重试
   * 摘要（最多 {@link #MAX_PTL_RETRIES} 次）；轮数上限错误按剩余轮数裁到上限的 90%，
   * 其余按错误里的 actual/limit 比例或 20% 兜底裁剪。
   *
   * @param messages 待压缩的消息（应为完整轮次，不含系统提示词）
   * @param summarizer 摘要模型调用
   * @return 摘要文本；消息为空、摘要为空或调用失败/裁到不可再裁仍失败时返回 {@code null}
   */
  public static String compact(List<ModelMessage> messages, Summarizer summarizer) {
    if (messages == null || messages.isEmpty() || summarizer == null) {
      return null;
    }
    List<ModelMessage> current = new ArrayList<>(messages);
    int droppedTotal = 0;
    for (int attempt = 0; ; attempt++) {
      String prompt = buildPrompt(current, droppedTotal);
      try {
        String summary = summarizer.summarize(prompt);
        if (summary == null || summary.trim().isEmpty()) {
          return null;
        }
        String result = summary.trim();
        if (droppedTotal > 0) {
          result += "\n\n（注意：压缩请求超出服务端上下文限制，最早的 " + droppedTotal
              + " 条消息已省略，未纳入本次摘要。）";
        }
        return result;
      } catch (Exception e) {
        // 压缩是优化，失败不能让主流程失败——调用方会回退到纯裁剪。
        // 只有「请求太大/上下文超限/中转轮数上限」才裁头重试；其余失败直接放弃。
        if (attempt >= MAX_PTL_RETRIES || !ContextLimitDetector.isCompactRequestRejected(e)) {
          return null;
        }
        List<ModelMessage> truncated = truncateHeadForRetry(current, e);
        if (truncated == null || truncated.isEmpty()) {
          return null;
        }
        droppedTotal += current.size() - truncated.size();
        current = truncated;
      }
    }
  }

  /**
   * 压缩请求被判超限后，丢掉最旧的一组或多组 API 轮次（对齐 cc-haha
   * {@code truncateHeadForPTLRetry}）。返回 {@code null} 表示已无可丢弃（只剩一组）。
   *
   * <p>分组按「新的 assistant 消息开始新的一轮」——与协议轮次边界一致；丢掉开头后
   * 剩余消息仍按时间序交给摘要。摘要输入只是一段提示词文本，不直接作为多轮 API
   * 请求发送，因此不需要额外补角色标记。
   */
  static List<ModelMessage> truncateHeadForRetry(
      List<ModelMessage> messages, Throwable error) {
    if (messages == null || messages.isEmpty()) {
      return null;
    }
    List<List<ModelMessage>> groups = groupByApiRound(messages);
    if (groups.size() < 2) {
      return null;
    }
    String text = ContextLimitDetector.describe(error);
    int dropCount;
    int turnLimit = ContextLimitDetector.parseRelayTurnLimit(text);
    if (turnLimit > 0) {
      int targetTurns = Math.max(1, Math.min(turnLimit - 1, (int) Math.floor(turnLimit * 0.9)));
      int remainingTurns = 0;
      for (List<ModelMessage> group : groups) {
        if (containsAssistant(group)) {
          remainingTurns++;
        }
      }
      dropCount = 0;
      while (remainingTurns > targetTurns && dropCount < groups.size() - 1) {
        if (containsAssistant(groups.get(dropCount))) {
          remainingTurns--;
        }
        dropCount++;
      }
      if (dropCount == 0) {
        dropCount = Math.max(1, groups.size() / 5);
      }
    } else {
      int[] counts = ContextLimitDetector.parseTokenCounts(text);
      int actual = counts[0];
      int limit = counts[1];
      int fallback = Math.max(1, groups.size() / 5); // 20%
      if (actual > 0 && limit > 0 && actual > limit) {
        int totalTokens = TokenEstimator.estimate(messages);
        // 留 10% 余量给摘要提示词/固定开销/分词误差（cc-haha 同口径）。
        double ratio = 1.0 - (limit * 0.9) / actual;
        long tokensToDrop = Math.max(1L, (long) (totalTokens * Math.max(0.05, ratio)));
        long acc = 0;
        dropCount = 0;
        for (List<ModelMessage> group : groups) {
          acc += TokenEstimator.estimate(group);
          dropCount++;
          if (acc >= tokensToDrop) {
            break;
          }
        }
        dropCount = Math.max(dropCount, fallback);
      } else {
        dropCount = fallback;
      }
    }
    dropCount = Math.max(1, Math.min(dropCount, groups.size() - 1));
    List<ModelMessage> result = new ArrayList<>();
    for (int i = dropCount; i < groups.size(); i++) {
      result.addAll(groups.get(i));
    }
    return result.isEmpty() ? null : result;
  }

  /** 按 API 轮次分组：每遇到一条新的 assistant 消息即开新组（cc-haha groupMessagesByApiRound 同款）。 */
  static List<List<ModelMessage>> groupByApiRound(List<ModelMessage> messages) {
    List<List<ModelMessage>> groups = new ArrayList<>();
    List<ModelMessage> current = new ArrayList<>();
    for (ModelMessage message : messages) {
      if (message instanceof AssistantModelMessage && !current.isEmpty()) {
        groups.add(current);
        current = new ArrayList<>();
      }
      current.add(message);
    }
    if (!current.isEmpty()) {
      groups.add(current);
    }
    return groups;
  }

  private static boolean containsAssistant(List<ModelMessage> group) {
    for (ModelMessage message : group) {
      if (message instanceof AssistantModelMessage) {
        return true;
      }
    }
    return false;
  }

  /**
   * 把消息渲染为摘要请求。
   *
   * <p>工具调用与其结果合并展示：单独列出工具结果会丢失"模型当时想做什么"，
   * 而只列调用会丢失结果。压缩要保住的是决策与结论。
   */
  static String buildPrompt(List<ModelMessage> messages) {
    return buildPrompt(messages, 0);
  }

  private static String buildPrompt(List<ModelMessage> messages, int droppedMessages) {
    StringBuilder builder = new StringBuilder(SUMMARIZE_INSTRUCTION);
    if (droppedMessages > 0) {
      builder.append("\n\n（注意：因超出上下文限制，本次摘要输入省略了最早的 ")
          .append(droppedMessages)
          .append(" 条消息；请在摘要里注明「更早历史已因超限省略」。）");
    }
    builder.append("\n\n=== 对话开始 ===\n");
    for (ModelMessage message : messages) {
      builder.append('\n').append(roleLabel(message)).append(": ");
      if (!message.getContent().isEmpty()) {
        builder.append(message.getContent());
      }
      if (message instanceof AssistantModelMessage) {
        for (ToolCall call : ((AssistantModelMessage) message).getToolCalls()) {
          builder.append("\n  [调用工具 ").append(call.getName()).append("] ");
          builder.append(abbreviate(call.getArguments(), 300));
        }
      }
      if (message instanceof ToolModelMessage) {
        ToolModelMessage tool = (ToolModelMessage) message;
        if (!tool.getToolName().isEmpty()) {
          builder.append("（来自 ").append(tool.getToolName()).append("）");
        }
        if (tool.isToolError()) {
          builder.append(" [失败]");
        }
      }
      builder.append('\n');
    }
    builder.append("\n=== 对话结束 ===\n");
    return builder.toString();
  }

  private static String roleLabel(ModelMessage message) {
    if (message instanceof ToolModelMessage) {
      return "工具结果";
    }
    if (message instanceof AssistantModelMessage) {
      return "助手";
    }
    return "用户";
  }

  /** 工具参数可能很长（如整份文件内容），摘要时截断以免请求本身超限。 */
  private static String abbreviate(String text, int limit) {
    if (text == null) {
      return "";
    }
    return text.length() <= limit ? text : text.substring(0, limit) + "…";
  }
}
