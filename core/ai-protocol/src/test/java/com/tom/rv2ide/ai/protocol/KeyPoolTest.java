/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.protocol;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** 多 key 选择/冷却/轮换预算的纯逻辑测试。 */
final class KeyPoolTest {

  private static KeyPool.Entry entry(String id, String value) {
    return new KeyPool.Entry(id, id, value, true);
  }

  private static KeyPool pool(KeyPool.Strategy strategy, String active, KeyPool.Entry... entries) {
    return new KeyPool(Arrays.asList(entries), active, strategy);
  }

  @Test
  void stickyOrderKeepsSameKeyForNewRequests() {
    KeyPool pool = pool(KeyPool.Strategy.STICKY_ORDER, "k1", entry("k1", "a"), entry("k2", "b"));
    assertEquals("k1", pool.currentForAttempt(0).id);
    assertEquals("k1", pool.currentForAttempt(0).id);
  }

  @Test
  void skipsDisabledAndEmptyKeys() {
    KeyPool pool =
        new KeyPool(
            Arrays.asList(
                new KeyPool.Entry("k1", "", "a", false),
                new KeyPool.Entry("k2", "", "", true),
                entry("k3", "c")),
            "",
            KeyPool.Strategy.STICKY_ORDER);
    assertEquals("k3", pool.current().id);
  }

  @Test
  void authFailureSwitchesToNextUsableKey() {
    KeyPool pool = pool(KeyPool.Strategy.STICKY_ORDER, "k1", entry("k1", "a"), entry("k2", "b"));
    KeySwitchResult result =
        pool.reportFailure("k1", KeyRotationPolicy.Cause.AUTH_INVALID, 0);
    assertTrue(result.switched);
    assertEquals("k2", result.toKeyId);
    assertEquals("k2", pool.current().id);
  }

  @Test
  void rateLimitWithoutAlternativeReturnsNoneForSameKeyBackoff() {
    KeyPool pool = pool(KeyPool.Strategy.STICKY_ORDER, "k1", entry("k1", "a"), entry("k2", "b"));
    assertEquals("k2", pool.reportFailure("k1", KeyRotationPolicy.Cause.RATE_LIMITED, 2_000).toKeyId);
    KeySwitchResult second =
        pool.reportFailure("k2", KeyRotationPolicy.Cause.RATE_LIMITED, 2_000);
    assertFalse(second.switched);
    assertFalse(second.exhausted);
    // 全部冷却时仍返回当前 key，交给同 key 退避重试。
    assertEquals("k2", pool.current().id);
  }

  @Test
  void allAuthFailuresExhaust() {
    KeyPool pool = pool(KeyPool.Strategy.STICKY_ORDER, "k1", entry("k1", "a"), entry("k2", "b"));
    assertTrue(pool.reportFailure("k1", KeyRotationPolicy.Cause.AUTH_INVALID, 0).switched);
    KeySwitchResult second =
        pool.reportFailure("k2", KeyRotationPolicy.Cause.AUTH_INVALID, 0);
    assertTrue(second.exhausted);
  }

  @Test
  void cooldownExpiresAndSelectionCanReuseKey() {
    AtomicLong clock = new AtomicLong(1000);
    KeyPool pool =
        new KeyPool(
            Arrays.asList(
                new KeyPool.Entry("k1", "", "a", true),
                new KeyPool.Entry("k2", "", "b", true)),
            "k1",
            KeyPool.Strategy.STICKY_ORDER,
            clock::get);
    pool.reportFailure("k1", KeyRotationPolicy.Cause.RATE_LIMITED, 2_000);
    // 冷却中 k1 不会被选；k2 是当前。
    assertEquals("k2", pool.current().id);
    // 冷却到期后 k1 仍不是当前（sticky），但可重新被选中作为 fallback 的候选。
    clock.addAndGet(2_500);
    KeySwitchResult result =
        pool.reportFailure("k2", KeyRotationPolicy.Cause.AUTH_INVALID, 0);
    // k2 冷却后，k1 已解冻，可切回。
    assertTrue(result.switched);
    assertEquals("k1", result.toKeyId);
  }

  @Test
  void reportSuccessClearsCooldownAndCountsUsage() {
    KeyPool pool = pool(KeyPool.Strategy.STICKY_ORDER, "k1", entry("k1", "a"), entry("k2", "b"));
    pool.reportFailure("k1", KeyRotationPolicy.Cause.AUTH_INVALID, 0);
    pool.reportSuccess("k2");
    KeyPool.UsageSnapshot usage = pool.usageSnapshot().get("k2");
    assertEquals(1, usage.successes);
    assertEquals(0, usage.failures);
  }

  @Test
  void maxSwitchesIsKeyCountMinusOneClamped() {
    KeyPool two = pool(KeyPool.Strategy.STICKY_ORDER, "k1", entry("k1", "a"), entry("k2", "b"));
    assertEquals(1, two.maxSwitches());
    KeyPool single = pool(KeyPool.Strategy.STICKY_ORDER, "k1", entry("k1", "a"));
    assertEquals(0, single.maxSwitches());
  }

  @Test
  void roundRobinAdvancesStartingKeyPerRequest() {
    KeyPool pool =
        pool(KeyPool.Strategy.ROUND_ROBIN, "k1", entry("k1", "a"), entry("k2", "b"));
    assertEquals("k1", pool.currentForAttempt(0).id);
    assertEquals("k2", pool.currentForAttempt(0).id);
    assertEquals("k1", pool.currentForAttempt(0).id);
  }

  @Test
  void noUsableKeysReturnsNull() {
    KeyPool pool =
        new KeyPool(
            Arrays.asList(new KeyPool.Entry("k1", "", "a", false)), "", KeyPool.Strategy.STICKY_ORDER);
    assertNull(pool.current());
    assertEquals(0, pool.maxSwitches());
  }
}
