/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * 单服务商的多 key 状态机（纯逻辑、无 Android 依赖）。
 *
 * <p><b>默认策略 STICKY_ORDER</b>：始终优先当前主 key（粘性），只有它失败时才按列表
 * 顺序找下一个可用 key；成功后粘住新 key。这样同一会话不会每次请求都换账号/出口 IP。
 * {@link Strategy#ROUND_ROBIN} 仅作为可选策略：每个新请求从上一个使用的 key 之后开始。
 *
 * <p><b>冷却</b>：鉴权/额度错误冷却 10 分钟，限流优先使用服务端 Retry-After（否则 30 秒），
 * 自定义状态码冷却 60 秒。冷却中的 key 不会被选中；全部冷却时按当前 key 继续（供同 key
 * 退避重试），而不是直接判死。
 *
 * <p>状态只在内存中：自动轮换不写 providers.json，进程重启回到用户配置的主 key。
 * 方法均 synchronized——同一进程的多个会话共享一个池是有意设计（避免反复撞同一个坏 key）。
 */
public final class KeyPool {

  /** 单次请求最多换 key 次数（防止 key 很多时请求量爆炸）。 */
  public static final int MAX_SWITCHES_PER_REQUEST = 10;

  private static final long AUTH_COOLDOWN_MS = 10 * 60_000L;
  private static final long QUOTA_COOLDOWN_MS = 10 * 60_000L;
  private static final long CUSTOM_COOLDOWN_MS = 60_000L;
  private static final long RATE_LIMIT_DEFAULT_MS = 30_000L;

  public enum Strategy {
    STICKY_ORDER,
    ROUND_ROBIN
  }

  /** 一条 key（顺序由所在 List 表达）。 */
  public static final class Entry {
    public final String id;
    public final String label;
    public final String value;
    public final boolean enabled;

    public Entry(String id, String label, String value, boolean enabled) {
      this.id = id == null ? "" : id;
      this.label = label == null ? "" : label;
      this.value = value == null ? "" : value;
      this.enabled = enabled;
    }

    public boolean usable() {
      return enabled && !value.trim().isEmpty();
    }
  }

  /** 只读统计快照。 */
  public static final class UsageSnapshot {
    public final int successes;
    public final int failures;
    public final long lastUsedAtMs;
    public final String lastFailureCause;

    UsageSnapshot(int successes, int failures, long lastUsedAtMs, String lastFailureCause) {
      this.successes = successes;
      this.failures = failures;
      this.lastUsedAtMs = lastUsedAtMs;
      this.lastFailureCause = lastFailureCause == null ? "" : lastFailureCause;
    }
  }

  private static final class Usage {
    int successes;
    int failures;
    long lastUsedAtMs;
    String lastFailureCause = "";
  }

  private final List<Entry> entries;
  private final Strategy strategy;
  private final LongSupplier clock;
  private final Map<String, Long> cooldownUntilMs = new HashMap<>();
  private final Map<String, Usage> usage = new HashMap<>();
  private String activeId;
  private int roundRobinCursor = -1;

  public KeyPool(List<Entry> entries, String activeKeyId, Strategy strategy) {
    this(entries, activeKeyId, strategy, System::currentTimeMillis);
  }

  public KeyPool(
      List<Entry> entries, String activeKeyId, Strategy strategy, LongSupplier clock) {
    List<Entry> copy = new ArrayList<>();
    if (entries != null) {
      for (Entry entry : entries) {
        if (entry != null) {
          copy.add(entry);
        }
      }
    }
    this.entries = Collections.unmodifiableList(copy);
    this.strategy = strategy == null ? Strategy.STICKY_ORDER : strategy;
    this.clock = clock == null ? System::currentTimeMillis : clock;
    this.activeId = normalizeActive(activeKeyId);
  }

  private String normalizeActive(String wanted) {
    if (wanted != null && !wanted.trim().isEmpty()) {
      for (Entry entry : entries) {
        if (entry.id.equals(wanted) && entry.usable()) {
          return entry.id;
        }
      }
    }
    for (Entry entry : entries) {
      if (entry.usable()) {
        return entry.id;
      }
    }
    return "";
  }

  /** 当前应使用的 key；没有可用 key 时返回 null。 */
  public synchronized Entry current() {
    return pickCurrent();
  }

  /**
   * 第 {@code attemptIndex} 次尝试应使用的 key。
   *
   * <p>ROUND_ROBIN 只在每次请求的第一次尝试（index=0）推进游标；同一次请求内的
   * 重试沿用当前 key。
   */
  public synchronized Entry currentForAttempt(int attemptIndex) {
    if (strategy == Strategy.ROUND_ROBIN && attemptIndex <= 0 && usableCount() > 1) {
      Entry next = nextUsableAfter(roundRobinCursor, true);
      if (next != null) {
        activeId = next.id;
        roundRobinCursor = indexOf(next.id);
      }
    }
    return pickCurrent();
  }

  private Entry pickCurrent() {
    Entry active = findById(activeId);
    if (isSelectable(active) && !isCooling(active.id)) {
      return active;
    }
    Entry next = nextUsableAfter(indexOf(activeId), true);
    if (next != null) {
      activeId = next.id;
      return next;
    }
    // 全部在冷却：保持当前 key，交给同 key 退避重试（429 场景）。
    if (isSelectable(active)) {
      return active;
    }
    Entry any = nextUsableAfter(-1, true);
    if (any != null) {
      activeId = any.id;
      return any;
    }
    return null;
  }

  /**
   * 记录一次 key 级失败并尝试前进到下一个 key。
   *
   * <p>调用方只在 {@link KeyRotationPolicy} 给出非 NONE 原因时调用。
   */
  public synchronized KeySwitchResult reportFailure(
      String keyId, KeyRotationPolicy.Cause cause, long retryAfterMs) {
    if (cause == null || cause == KeyRotationPolicy.Cause.NONE) {
      return KeySwitchResult.none();
    }
    Entry from = findById(keyId);
    long now = clock.getAsLong();
    long cooldown = cooldownMs(cause, retryAfterMs);
    if (cooldown > 0 && keyId != null && !keyId.isEmpty()) {
      cooldownUntilMs.put(keyId, now + cooldown);
    }
    Usage usageEntry = usageFor(keyId);
    usageEntry.failures++;
    usageEntry.lastUsedAtMs = now;
    usageEntry.lastFailureCause = cause.name();

    Entry next = nextUsableAfter(indexOf(keyId), true);
    if (next != null) {
      activeId = next.id;
      return KeySwitchResult.rotated(
          from == null ? keyId : from.id,
          from == null ? "" : from.label,
          next.id,
          next.label);
    }
    if (cause == KeyRotationPolicy.Cause.RATE_LIMITED) {
      // 限流是暂时的：没有别的 key 时退回当前 key 按 Retry-After 等待，不判耗尽。
      return KeySwitchResult.none();
    }
    return KeySwitchResult.exhausted(from == null ? keyId : from.id, from == null ? "" : from.label);
  }

  /** 记录成功：清除冷却并累计统计。 */
  public synchronized void reportSuccess(String keyId) {
    if (keyId == null || keyId.isEmpty()) {
      return;
    }
    cooldownUntilMs.remove(keyId);
    Usage usageEntry = usageFor(keyId);
    usageEntry.successes++;
    usageEntry.lastUsedAtMs = clock.getAsLong();
    usageEntry.lastFailureCause = "";
  }

  /** 本次请求最多允许换 key 次数（可用 key 数 - 1，硬上限 10）。 */
  public synchronized int maxSwitches() {
    return Math.max(0, Math.min(MAX_SWITCHES_PER_REQUEST, usableCount() - 1));
  }

  public synchronized String activeKeyId() {
    return activeId;
  }

  /** 全部 key（不可变、保持配置顺序）。 */
  public synchronized List<Entry> entries() {
    return entries;
  }

  /** 使用统计（按 key id）。 */
  public synchronized Map<String, UsageSnapshot> usageSnapshot() {
    Map<String, UsageSnapshot> out = new LinkedHashMap<>();
    for (Entry entry : entries) {
      Usage value = usage.get(entry.id);
      out.put(
          entry.id,
          value == null
              ? new UsageSnapshot(0, 0, 0L, "")
              : new UsageSnapshot(
                  value.successes, value.failures, value.lastUsedAtMs, value.lastFailureCause));
    }
    return out;
  }

  private Usage usageFor(String keyId) {
    String id = keyId == null ? "" : keyId;
    Usage value = usage.get(id);
    if (value == null) {
      value = new Usage();
      usage.put(id, value);
    }
    return value;
  }

  private boolean isSelectable(Entry entry) {
    return entry != null && entry.usable();
  }

  private boolean isCooling(String keyId) {
    Long until = cooldownUntilMs.get(keyId);
    if (until == null) {
      return false;
    }
    if (clock.getAsLong() >= until) {
      cooldownUntilMs.remove(keyId);
      return false;
    }
    return true;
  }

  private Entry findById(String id) {
    if (id == null || id.isEmpty()) {
      return null;
    }
    for (Entry entry : entries) {
      if (entry.id.equals(id)) {
        return entry;
      }
    }
    return null;
  }

  private int indexOf(String id) {
    if (id == null || id.isEmpty()) {
      return -1;
    }
    for (int i = 0; i < entries.size(); i++) {
      if (entries.get(i).id.equals(id)) {
        return i;
      }
    }
    return -1;
  }

  private int usableCount() {
    int count = 0;
    for (Entry entry : entries) {
      if (entry.usable()) {
        count++;
      }
    }
    return count;
  }

  /** 从 {@code fromIndex} 之后循环查找可用且未冷却的 key；fromIndex=-1 从头开始。 */
  private Entry nextUsableAfter(int fromIndex, boolean skipCooling) {
    if (entries.isEmpty()) {
      return null;
    }
    int start = fromIndex < 0 ? -1 : fromIndex;
    for (int step = 1; step <= entries.size(); step++) {
      int index = ((start + step) % entries.size() + entries.size()) % entries.size();
      Entry entry = entries.get(index);
      if (entry.usable() && (!skipCooling || !isCooling(entry.id))) {
        return entry;
      }
    }
    return null;
  }

  static long cooldownMs(KeyRotationPolicy.Cause cause, long retryAfterMs) {
    if (cause == null) {
      return 0;
    }
    switch (cause) {
      case AUTH_INVALID:
        return AUTH_COOLDOWN_MS;
      case QUOTA_EXHAUSTED:
        return QUOTA_COOLDOWN_MS;
      case RATE_LIMITED:
        return retryAfterMs > 0 ? retryAfterMs : RATE_LIMIT_DEFAULT_MS;
      case CUSTOM_KEY_ERROR:
        return CUSTOM_COOLDOWN_MS;
      default:
        return 0;
    }
  }
}
