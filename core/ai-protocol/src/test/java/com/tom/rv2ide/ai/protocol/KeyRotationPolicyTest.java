/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 轮换状态码分类：用户可自定义哪些状态码触发换 key。 */
final class KeyRotationPolicyTest {

  private static final Set<Integer> DEFAULTS = new HashSet<>(Arrays.asList(401, 403, 402, 429));

  private static ModelCompletionException error(int status, String message) {
    ModelCompletionException e = new ModelCompletionException(message);
    if (status > 0) {
      e.withHttpStatus(status);
    }
    return e;
  }

  @Test
  void defaultStatusCodesClassifyAsExpected() {
    assertEquals(
        KeyRotationPolicy.Cause.AUTH_INVALID,
        KeyRotationPolicy.classify(error(401, "HTTP 401: bad key"), DEFAULTS));
    assertEquals(
        KeyRotationPolicy.Cause.AUTH_INVALID,
        KeyRotationPolicy.classify(error(403, "HTTP 403: forbidden"), DEFAULTS));
    assertEquals(
        KeyRotationPolicy.Cause.QUOTA_EXHAUSTED,
        KeyRotationPolicy.classify(error(402, "HTTP 402: billing"), DEFAULTS));
    assertEquals(
        KeyRotationPolicy.Cause.RATE_LIMITED,
        KeyRotationPolicy.classify(error(429, "HTTP 429: slow"), DEFAULTS));
  }

  @Test
  void statusNotInUserCodesDoesNotRotate() {
    // 用户把 401 从列表移除后，401 恢复成「直接失败」的旧行为。
    Set<Integer> codes = new HashSet<>(Collections.singletonList(429));
    assertEquals(
        KeyRotationPolicy.Cause.NONE,
        KeyRotationPolicy.classify(error(401, "HTTP 401: bad key"), codes));
  }

  @Test
  void customStatusCodesRotate() {
    Set<Integer> codes = new HashSet<>(Arrays.asList(401, 418, 451));
    assertEquals(
        KeyRotationPolicy.Cause.CUSTOM_KEY_ERROR,
        KeyRotationPolicy.classify(error(418, "HTTP 418: tea"), codes));
    assertEquals(
        KeyRotationPolicy.Cause.CUSTOM_KEY_ERROR,
        KeyRotationPolicy.classify(error(451, "HTTP 451: legal"), codes));
  }

  @Test
  void quotaKeywordsRotateEvenWithoutStatusCode() {
    assertEquals(
        KeyRotationPolicy.Cause.QUOTA_EXHAUSTED,
        KeyRotationPolicy.classify(
            error(-1, "stream error: insufficient_quota"), Collections.<Integer>emptySet()));
    assertEquals(
        KeyRotationPolicy.Cause.QUOTA_EXHAUSTED,
        KeyRotationPolicy.classify(error(400, "余额不足，请充值"), DEFAULTS));
  }

  @Test
  void serverAndNetworkErrorsDoNotRotate() {
    assertEquals(
        KeyRotationPolicy.Cause.NONE,
        KeyRotationPolicy.classify(error(500, "HTTP 500: oops"), DEFAULTS));
    assertEquals(
        KeyRotationPolicy.Cause.NONE,
        KeyRotationPolicy.classify(error(408, "HTTP 408: timeout"), DEFAULTS));
    assertEquals(
        KeyRotationPolicy.Cause.NONE,
        KeyRotationPolicy.classify(error(409, "HTTP 409: lock"), DEFAULTS));
  }

  @Test
  void crossedToolBoundaryNeverRotates() {
    ModelCompletionException e = error(401, "HTTP 401: bad key").withPartial("", "", true);
    assertEquals(KeyRotationPolicy.Cause.NONE, KeyRotationPolicy.classify(e, DEFAULTS));
  }

  @Test
  void streamRateLimitErrorTriggersWhen429Enabled() {
    assertEquals(
        KeyRotationPolicy.Cause.RATE_LIMITED,
        KeyRotationPolicy.classify(error(-1, "OpenAI stream error: rate_limit_error"), DEFAULTS));
    assertEquals(
        KeyRotationPolicy.Cause.NONE,
        KeyRotationPolicy.classify(
            error(-1, "OpenAI stream error: rate_limit_error"),
            Collections.singleton(401)));
  }
}
