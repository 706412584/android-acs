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

/**
 * 自动压缩的熔断状态（对齐 cc-haha {@code services/compact/autoCompact.ts}）。
 *
 * <p><b>为什么需要熔断</b>：自动压缩失败或"压了等于没压"时，如果每轮都重试，
 * 每个会话会持续烧摘要模型调用——cc-haha 记录过单会话 50+ 次连续失败。
 * 这里用两道熔断把失控尝试停下来：
 *
 * <ul>
 *   <li><b>连续失败熔断</b>：压缩失败、或压缩成功但结果仍超阈值（ineffective），
 *       累计 {@link #MAX_CONSECUTIVE_FAILURES} 次后暂停自动尝试；一次真正有效的
 *       压缩会把计数清零。</li>
 *   <li><b>rapid-refill 熔断</b>：压缩释放的空间不够（压缩后首次响应的上下文用量
 *       仍达到阈值的 {@link #RAPID_REFILL_MIN_POST_COMPACT_SHARE}），不到
 *       {@link #RAPID_REFILL_TURN_WINDOW} 轮又回到触发点——连续
 *       {@link #MAX_CONSECUTIVE_RAPID_REFILLS} 次即判定"压缩在抖动"，结束本轮并
 *       给出可操作的建议，而不是继续每轮摘要。</li>
 * </ul>
 *
 * <p><b>状态归属</b>：一个会话一个实例（内存中），跨用户回合持续——这对应 cc-haha
 * 在一次 query 循环的迭代之间携带 {@code autoCompactTracking}。{@link #recordTurn()}
 * 在每个模型请求轮次后调用；{@link #onResponseUsage(int)} 捕获压缩后首次可用 usage。
 *
 * <p><b>非线程安全</b>：与 agent 循环同线程使用，编排层只在同一会话的串行运行里读写
 * （同一会话的运行由 activeCancellations 串行化）。
 */
public final class AutoCompactGuard {

  /** 连续失败多少次后停止自动压缩（cc-haha MAX_CONSECUTIVE_AUTOCOMPACT_FAILURES）。 */
  public static final int MAX_CONSECUTIVE_FAILURES = 3;

  /** rapid-refill 的轮次窗口：压缩后这么多轮内又回到触发点才算"回填快"。 */
  public static final int RAPID_REFILL_TURN_WINDOW = 3;

  /** 连续多少次 rapid-refill 后熔断。 */
  public static final int MAX_CONSECUTIVE_RAPID_REFILLS = 3;

  /**
   * 压缩后首次响应用量达到触发点的这个比例，说明这次压缩没腾出可用空间
   * （cc-haha RAPID_REFILL_MIN_POST_COMPACT_SHARE）。
   */
  public static final double RAPID_REFILL_MIN_POST_COMPACT_SHARE = 0.75d;

  /** rapid-refill 熔断触发时给用户看的原因与建议（cc-haha AUTOCOMPACT_THRASHING_MESSAGE）。 */
  public static final String AUTOCOMPACT_THRASHING_MESSAGE =
      "自动压缩反复失效：连续 3 次在压缩后不到 3 轮内上下文又回到上限附近，且每次压缩后大部分上下文仍被占用。"
          + "固定上下文（系统提示词、工具定义、技能等）可能已占满窗口。"
          + "建议关闭不用的工具或技能、缩短系统提示词/项目规则、换用更大上下文窗口的模型，或新建会话重新开始。";

  /** 连续失败熔断生效且上下文仍超阈值时的一次性提示（cc-haha contextExhausted 的可见化）。 */
  public static final String CONTEXT_EXHAUSTED_NOTE =
      "自动压缩已连续失败 3 次，已暂停自动压缩。建议新建会话或手动压缩上下文后继续。";

  /** 上一次自动压缩的结果是否仍在跟踪（压缩成功后为 true）。 */
  private boolean compacted;

  /** 距上一次压缩已经过的轮次数；压缩成功时清零。 */
  private int turnsSinceCompact;

  /** 连续失败次数（含 ineffective 压缩）；成功且有效后清零。 */
  private int consecutiveFailures;

  /** 连续 rapid-refill 次数；由决策计算后随成功压缩写回。 */
  private int consecutiveRapidRefills;

  /** 压缩后首次可用响应的 input tokens；-1 表示尚未观测到。 */
  private int postCompactPromptTokens = -1;

  /** 是否还在等待压缩后的首次可用 usage。 */
  private boolean pendingPostCompactUsage;

  /** 连续失败熔断且仍超阈值时只提示一次。 */
  private boolean exhaustedNotified;

  /** rapid-refill 决策结果。 */
  public static final class RapidRefillDecision {
    private final boolean trip;
    private final int consecutiveRapidRefills;

    RapidRefillDecision(boolean trip, int consecutiveRapidRefills) {
      this.trip = trip;
      this.consecutiveRapidRefills = consecutiveRapidRefills;
    }

    /** 是否触发熔断。 */
    public boolean isTrip() {
      return trip;
    }

    /** 本次决策后的连续 rapid-refill 次数。 */
    public int getConsecutiveRapidRefills() {
      return consecutiveRapidRefills;
    }
  }

  /** 每次尝试压缩前的闸门结果。 */
  public static final class GateDecision {
    public enum Action {
      /** 允许压缩。 */
      PROCEED,
      /** 连续失败熔断：跳过本次自动压缩。 */
      SKIP_CIRCUIT,
      /** rapid-refill 熔断：结束本轮并解释原因。 */
      THRASH
    }

    private final Action action;
    private final int rapidRefills;
    private final boolean notifyExhausted;

    GateDecision(Action action, int rapidRefills, boolean notifyExhausted) {
      this.action = action;
      this.rapidRefills = rapidRefills;
      this.notifyExhausted = notifyExhausted;
    }

    public Action getAction() {
      return action;
    }

    /** 允许压缩时要写回 guard 的 rapid-refill 计数。 */
    public int getRapidRefills() {
      return rapidRefills;
    }

    /** 连续失败熔断且仍超阈值且尚未提示过：调用方应发一次 {@link #CONTEXT_EXHAUSTED_NOTE}。 */
    public boolean shouldNotifyExhausted() {
      return notifyExhausted;
    }
  }

  /**
   * 压缩前的统一闸门：先看连续失败熔断，再算 rapid-refill。
   *
   * @param autoCompactThreshold 触发压缩的 token 阈值（cc-haha 自动压缩阈值，见
   *     {@link com.tom.rv2ide.ai.agent.conversation.ConversationCompaction#autoCompactThreshold(int)}）
   * @param currentTokens 当前整条请求的用量估算（含固定开销）
   */
  public GateDecision decideBeforeCompaction(int autoCompactThreshold, int currentTokens) {
    if (isFailureCircuitTripped()) {
      boolean notify = currentTokens >= autoCompactThreshold && !exhaustedNotified;
      if (notify) {
        exhaustedNotified = true;
      }
      return new GateDecision(GateDecision.Action.SKIP_CIRCUIT, 0, notify);
    }
    RapidRefillDecision decision = rapidRefillDecision(autoCompactThreshold);
    if (decision.isTrip()) {
      return new GateDecision(GateDecision.Action.THRASH, decision.getConsecutiveRapidRefills(), false);
    }
    return new GateDecision(GateDecision.Action.PROCEED, decision.getConsecutiveRapidRefills(), false);
  }

  /** 连续失败熔断是否已触发。 */
  public boolean isFailureCircuitTripped() {
    return consecutiveFailures >= MAX_CONSECUTIVE_FAILURES;
  }

  /** 熔断已触发且用量仍不低于阈值：继续跑也只是在窗口边缘挣扎（cc-haha isContextExhausted）。 */
  public boolean isContextExhausted(int tokenCount, int autoCompactThreshold) {
    return isFailureCircuitTripped() && tokenCount >= autoCompactThreshold;
  }

  /**
   * 计算 rapid-refill 决策（与 cc-haha {@code getRapidRefillDecision} 同口径）。
   *
   * <p>没有可用 usage 时按「压缩没腾出空间」保守计（cc-haha 同款）：无法判断是否有效，
   * 宁可按抖动处理，也要保住循环守卫。
   */
  public RapidRefillDecision rapidRefillDecision(int autoCompactThreshold) {
    boolean leftLittleRoom =
        postCompactPromptTokens < 0
            || postCompactPromptTokens
                >= autoCompactThreshold * RAPID_REFILL_MIN_POST_COMPACT_SHARE;
    int next =
        compacted && turnsSinceCompact < RAPID_REFILL_TURN_WINDOW && leftLittleRoom
            ? consecutiveRapidRefills + 1
            : 0;
    return new RapidRefillDecision(next >= MAX_CONSECUTIVE_RAPID_REFILLS, next);
  }

  /**
   * 一次压缩成功（摘要已落地/替换）。
   *
   * @param effective 压缩后是否真的把上下文压到阈值以下（false = ineffective，计入连续失败）
   * @param rapidRefills {@link #decideBeforeCompaction} 返回的 rapid-refill 计数
   */
  public void onCompactionSucceeded(boolean effective, int rapidRefills) {
    compacted = true;
    turnsSinceCompact = 0;
    // 与 cc-haha 一致：ineffective 成功分支不返回 consecutiveRapidRefills，计数归零。
    consecutiveRapidRefills = effective ? rapidRefills : 0;
    if (effective) {
      consecutiveFailures = 0;
      exhaustedNotified = false;
    } else {
      consecutiveFailures++;
    }
    postCompactPromptTokens = -1;
    pendingPostCompactUsage = true;
  }

  /** 一次压缩尝试失败（摘要调用被拒/异常/空结果）。 */
  public void onCompactionFailed() {
    consecutiveFailures++;
  }

  /** 用户手动压缩成功：重置自动压缩的失败与 rapid-refill 计数，并开始跟踪新用量。 */
  public void onManualCompactionSucceeded() {
    consecutiveFailures = 0;
    consecutiveRapidRefills = 0;
    exhaustedNotified = false;
    compacted = true;
    turnsSinceCompact = 0;
    postCompactPromptTokens = -1;
    pendingPostCompactUsage = true;
  }

  /**
   * 记录一条模型响应；若处于"等待压缩后首次用量"状态且该响应带可用 usage，
   * 记作本次压缩后的上下文基线。
   */
  public void onResponseUsage(int inputTokens) {
    if (pendingPostCompactUsage && inputTokens > 0) {
      postCompactPromptTokens = inputTokens;
      pendingPostCompactUsage = false;
    }
  }

  /** 每个模型请求轮次结束后调用一次；只有已发生压缩后累计轮次才有意义。 */
  public void recordTurn() {
    if (compacted) {
      turnsSinceCompact++;
    }
  }

  /**
   * rapid-refill 熔断触发后重置跟踪链：下一轮从"尚未压缩"重新开始，
   * 不会因计数永远停在 3 而永久禁止压缩（cc-haha 下一用户回合重新开始跟踪链）。
   */
  public void resetRapidRefillChain() {
    compacted = false;
    turnsSinceCompact = 0;
    consecutiveRapidRefills = 0;
    postCompactPromptTokens = -1;
    pendingPostCompactUsage = false;
  }

  /** 全部状态清零（新会话/测试）。 */
  public void reset() {
    resetRapidRefillChain();
    consecutiveFailures = 0;
    exhaustedNotified = false;
  }

  public boolean isCompacted() {
    return compacted;
  }

  public int getTurnsSinceCompact() {
    return turnsSinceCompact;
  }

  public int getConsecutiveFailures() {
    return consecutiveFailures;
  }

  public int getConsecutiveRapidRefills() {
    return consecutiveRapidRefills;
  }

  /** 压缩后首次可用响应的 input tokens；-1 表示尚未观测到。 */
  public int getPostCompactPromptTokens() {
    return postCompactPromptTokens;
  }

  /** 是否在等待压缩后的首次可用 usage（供测试断言与调试）。 */
  boolean isWaitingForPostCompactUsage() {
    return pendingPostCompactUsage;
  }
}
