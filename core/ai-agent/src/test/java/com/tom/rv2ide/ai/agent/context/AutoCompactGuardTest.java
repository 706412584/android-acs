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

import org.junit.jupiter.api.Test;

/** 对齐 cc-haha autoCompact.ts 的两道熔断：连续失败 3 次、rapid-refill 3 次。 */
final class AutoCompactGuardTest {

  private static final int THRESHOLD = 100_000;

  /** 模拟一次成功压缩并让下一次响应报告给定的压缩后用量。 */
  private static void compactAndReport(AutoCompactGuard guard, int rapidRefills, int postTokens) {
    guard.onCompactionSucceeded(true, rapidRefills);
    guard.onResponseUsage(postTokens);
    guard.recordTurn();
  }

  @Test
  void failureCircuitTripsAfterThreeConsecutiveFailures() {
    AutoCompactGuard guard = new AutoCompactGuard();
    guard.onCompactionFailed();
    guard.onCompactionFailed();
    assertFalse(guard.isFailureCircuitTripped(), "2 次失败不应熔断");
    assertEquals(AutoCompactGuard.GateDecision.Action.PROCEED,
        guard.decideBeforeCompaction(THRESHOLD, THRESHOLD).getAction());

    guard.onCompactionFailed();
    assertTrue(guard.isFailureCircuitTripped(), "第 3 次失败应熔断");

    AutoCompactGuard.GateDecision first = guard.decideBeforeCompaction(THRESHOLD, THRESHOLD);
    assertEquals(AutoCompactGuard.GateDecision.Action.SKIP_CIRCUIT, first.getAction());
    assertTrue(first.shouldNotifyExhausted(), "熔断且仍超阈值应提示一次");
    assertTrue(guard.isContextExhausted(THRESHOLD + 1, THRESHOLD));
    assertFalse(guard.isContextExhausted(THRESHOLD - 1, THRESHOLD));

    AutoCompactGuard.GateDecision second = guard.decideBeforeCompaction(THRESHOLD, THRESHOLD);
    assertEquals(AutoCompactGuard.GateDecision.Action.SKIP_CIRCUIT, second.getAction());
    assertFalse(second.shouldNotifyExhausted(), "同一轮熔断期只提示一次");
  }

  @Test
  void circuitSkipWithoutOverThresholdDoesNotNotify() {
    AutoCompactGuard guard = new AutoCompactGuard();
    guard.onCompactionFailed();
    guard.onCompactionFailed();
    guard.onCompactionFailed();
    AutoCompactGuard.GateDecision decision = guard.decideBeforeCompaction(THRESHOLD, THRESHOLD - 1);
    assertEquals(AutoCompactGuard.GateDecision.Action.SKIP_CIRCUIT, decision.getAction());
    assertFalse(decision.shouldNotifyExhausted());
  }

  @Test
  void effectiveCompactionResetsFailureCounter() {
    AutoCompactGuard guard = new AutoCompactGuard();
    guard.onCompactionFailed();
    guard.onCompactionFailed();
    guard.onCompactionSucceeded(true, 0);
    assertEquals(0, guard.getConsecutiveFailures(), "有效压缩成功后计数清零");
    assertFalse(guard.isFailureCircuitTripped());
    assertTrue(guard.isCompacted());
    assertEquals(0, guard.getTurnsSinceCompact());
    assertTrue(guard.isWaitingForPostCompactUsage());
  }

  @Test
  void ineffectiveCompactionCountsTowardFailureCircuitAndResetsRapidRefills() {
    AutoCompactGuard guard = new AutoCompactGuard();
    guard.onCompactionSucceeded(false, 5);
    assertEquals(1, guard.getConsecutiveFailures(), "压缩后仍超阈值按失败计");
    assertEquals(0, guard.getConsecutiveRapidRefills(), "ineffective 成功分支 rapid 计数归零");
    assertTrue(guard.isCompacted());
    guard.onCompactionSucceeded(false, 0);
    guard.onCompactionSucceeded(false, 0);
    assertTrue(guard.isFailureCircuitTripped(), "3 次 ineffective 压缩同样触发熔断");
  }

  @Test
  void rapidRefillTripsOnFourthDecisionAfterThreeRefills() {
    AutoCompactGuard guard = new AutoCompactGuard();

    AutoCompactGuard.RapidRefillDecision first = guard.rapidRefillDecision(THRESHOLD);
    assertFalse(first.isTrip());
    assertEquals(0, first.getConsecutiveRapidRefills(), "首次压缩前没有回填计数");
    compactAndReport(guard, first.getConsecutiveRapidRefills(), 90_000);

    AutoCompactGuard.RapidRefillDecision second = guard.rapidRefillDecision(THRESHOLD);
    assertFalse(second.isTrip());
    assertEquals(1, second.getConsecutiveRapidRefills());
    compactAndReport(guard, second.getConsecutiveRapidRefills(), 90_000);

    AutoCompactGuard.RapidRefillDecision third = guard.rapidRefillDecision(THRESHOLD);
    assertFalse(third.isTrip());
    assertEquals(2, third.getConsecutiveRapidRefills());
    compactAndReport(guard, third.getConsecutiveRapidRefills(), 90_000);

    AutoCompactGuard.RapidRefillDecision fourth = guard.rapidRefillDecision(THRESHOLD);
    assertTrue(fourth.isTrip(), "3 次成功回填后第 4 次决策应熔断");
    assertEquals(3, fourth.getConsecutiveRapidRefills());

    AutoCompactGuard.GateDecision gate = guard.decideBeforeCompaction(THRESHOLD, THRESHOLD + 1);
    assertEquals(AutoCompactGuard.GateDecision.Action.THRASH, gate.getAction());
  }

  @Test
  void rapidRefillResetsWhenCompactionFreedRoom() {
    AutoCompactGuard guard = new AutoCompactGuard();
    compactAndReport(guard, 0, THRESHOLD * 3 / 4 - 1);
    AutoCompactGuard.RapidRefillDecision decision = guard.rapidRefillDecision(THRESHOLD);
    assertFalse(decision.isTrip());
    assertEquals(0, decision.getConsecutiveRapidRefills(), "压缩后用量低于阈值 75% 不算回填");
  }

  @Test
  void rapidRefillThresholdIsInclusive() {
    AutoCompactGuard guard = new AutoCompactGuard();
    compactAndReport(guard, 0, (int) (THRESHOLD * AutoCompactGuard.RAPID_REFILL_MIN_POST_COMPACT_SHARE));
    assertEquals(1, guard.rapidRefillDecision(THRESHOLD).getConsecutiveRapidRefills(),
        "恰好达到阈值 75% 视为未腾出空间");
  }

  @Test
  void rapidRefillResetsWhenTooManyTurnsPassed() {
    AutoCompactGuard guard = new AutoCompactGuard();
    guard.onCompactionSucceeded(true, 0);
    guard.onResponseUsage(90_000);
    guard.recordTurn();
    guard.recordTurn();
    guard.recordTurn();
    AutoCompactGuard.RapidRefillDecision decision = guard.rapidRefillDecision(THRESHOLD);
    assertFalse(decision.isTrip());
    assertEquals(0, decision.getConsecutiveRapidRefills(), "超过轮次窗口不算 rapid refill");
  }

  @Test
  void unknownPostCompactUsageIsConservativelyTreatedAsLittleRoom() {
    AutoCompactGuard guard = new AutoCompactGuard();
    guard.onCompactionSucceeded(true, 0);
    guard.recordTurn();
    assertEquals(1, guard.rapidRefillDecision(THRESHOLD).getConsecutiveRapidRefills());
  }

  @Test
  void onResponseUsageOnlyCapturesFirstUsableUsageAfterCompaction() {
    AutoCompactGuard guard = new AutoCompactGuard();
    guard.onCompactionSucceeded(true, 0);
    guard.onResponseUsage(0);
    assertEquals(-1, guard.getPostCompactPromptTokens(), "0 不是可用 usage");
    assertTrue(guard.isWaitingForPostCompactUsage());
    guard.onResponseUsage(90_000);
    assertEquals(90_000, guard.getPostCompactPromptTokens());
    assertFalse(guard.isWaitingForPostCompactUsage());
    guard.onResponseUsage(10_000);
    assertEquals(90_000, guard.getPostCompactPromptTokens(), "只取压缩后的首次可用 usage");
  }

  @Test
  void recordTurnOnlyCountsAfterCompaction() {
    AutoCompactGuard guard = new AutoCompactGuard();
    guard.recordTurn();
    guard.recordTurn();
    assertEquals(0, guard.getTurnsSinceCompact(), "未压缩时不计轮次");
    guard.onCompactionSucceeded(true, 0);
    guard.recordTurn();
    guard.recordTurn();
    assertEquals(2, guard.getTurnsSinceCompact());
  }

  @Test
  void resetRapidRefillChainStartsFreshChainButKeepsFailureCount() {
    AutoCompactGuard guard = new AutoCompactGuard();
    guard.onCompactionSucceeded(true, 2);
    guard.onResponseUsage(90_000);
    guard.recordTurn();
    guard.onCompactionFailed();
    assertTrue(guard.rapidRefillDecision(THRESHOLD).isTrip());

    guard.resetRapidRefillChain();
    assertFalse(guard.isCompacted());
    assertEquals(0, guard.getConsecutiveRapidRefills());
    assertEquals(0, guard.getTurnsSinceCompact());
    assertEquals(-1, guard.getPostCompactPromptTokens());
    assertEquals(1, guard.getConsecutiveFailures(), "resetRapidRefillChain 不清失败计数");
    assertFalse(guard.rapidRefillDecision(THRESHOLD).isTrip());
  }

  @Test
  void manualCompactionResetsFailureAndRapidCounters() {
    AutoCompactGuard guard = new AutoCompactGuard();
    guard.onCompactionFailed();
    guard.onCompactionSucceeded(false, 0);
    guard.onCompactionFailed();
    assertTrue(guard.isFailureCircuitTripped());

    guard.onManualCompactionSucceeded();
    assertFalse(guard.isFailureCircuitTripped());
    assertEquals(0, guard.getConsecutiveFailures());
    assertEquals(0, guard.getConsecutiveRapidRefills());
    assertTrue(guard.isCompacted());
    assertTrue(guard.isWaitingForPostCompactUsage());
    assertFalse(guard.decideBeforeCompaction(THRESHOLD, THRESHOLD).shouldNotifyExhausted());
  }
}
