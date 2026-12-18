/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.protocol;

import java.util.Collections;
import java.util.Locale;
import java.util.Set;

/**
 * 判断一次模型请求失败是否应该触发「换 API key」。
 *
 * <p><b>为什么独立于 {@link RetryPolicy}</b>：RetryPolicy 回答「同一个 key 要不要再试」，
 * 401/403 明确不可重试（这是正确且被测试锁定的语义）；key 轮换回答的是
 * 「换一条凭据是否值得再试」。两者混在一起会破坏单 key 行为，因此这里单独分类。
 *
 * <p>状态码由用户配置（默认 401/403/402/429）；额度关键词无论状态码如何都触发轮换，
 * 因为「额度耗尽」是多 key 兜底最核心的场景，且各家服务商的表达方式差异很大。
 */
public final class KeyRotationPolicy {

  /** key 级失败原因。 */
  public enum Cause {
    /** 不归 key 轮换管（5xx/网络/参数错误等），按原策略处理。 */
    NONE,
    /** 401/403：key 无效或无权限。 */
    AUTH_INVALID,
    /** 402 / 额度关键词：余额或配额耗尽。 */
    QUOTA_EXHAUSTED,
    /** 429：限流，可等待冷却后重用。 */
    RATE_LIMITED,
    /** 用户自定义的其他状态码。 */
    CUSTOM_KEY_ERROR
  }

  private static final String[] QUOTA_KEYWORDS = {
    "insufficient_quota",
    "insufficient quota",
    "quota exhausted",
    "quota exceeded",
    "exceeded your current quota",
    "billing",
    "credit balance",
    "额度不足",
    "余额不足",
    "额度已用尽",
    "配额不足"
  };

  private KeyRotationPolicy() {}

  /**
   * 分类一次失败。
   *
   * @param failure 模型请求异常
   * @param rotationStatusCodes 用户允许触发换 key 的 HTTP 状态码；null 视为空集
   */
  public static Cause classify(
      ModelCompletionException failure, Set<Integer> rotationStatusCodes) {
    if (failure == null || failure.crossedToolBoundary()) {
      return Cause.NONE;
    }
    Set<Integer> codes =
        rotationStatusCodes == null ? Collections.<Integer>emptySet() : rotationStatusCodes;
    String message =
        failure.getMessage() == null ? "" : failure.getMessage().toLowerCase(Locale.ROOT);

    // 额度类关键词独立于状态码：服务商可能用 400/429/200 流内错误表达。
    if (isQuotaMessage(message)) {
      return Cause.QUOTA_EXHAUSTED;
    }
    int status = failure.httpStatus();
    if (status > 0 && codes.contains(status)) {
      if (status == 401 || status == 403) {
        return Cause.AUTH_INVALID;
      }
      if (status == 402) {
        return Cause.QUOTA_EXHAUSTED;
      }
      if (status == 429) {
        return Cause.RATE_LIMITED;
      }
      return Cause.CUSTOM_KEY_ERROR;
    }
    // 200 流内的 rate_limit_error 没有 httpStatus：仅在用户保留了 429 时触发轮换。
    if (codes.contains(429) && message.contains("rate_limit")) {
      return Cause.RATE_LIMITED;
    }
    return Cause.NONE;
  }

  /** 消息是否含额度/计费类关键词（小写比较）。 */
  public static boolean isQuotaMessage(String lowerCaseMessage) {
    if (lowerCaseMessage == null || lowerCaseMessage.isEmpty()) {
      return false;
    }
    for (String keyword : QUOTA_KEYWORDS) {
      if (lowerCaseMessage.contains(keyword)) {
        return true;
      }
    }
    return false;
  }
}
