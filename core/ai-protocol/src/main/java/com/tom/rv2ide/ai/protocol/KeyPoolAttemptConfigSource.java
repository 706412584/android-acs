/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.protocol;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** 把 {@link KeyPool} 适配成 {@link AttemptConfigSource}。 */
public final class KeyPoolAttemptConfigSource implements AttemptConfigSource {

  private final KeyPool pool;
  private final Set<Integer> rotationStatusCodes;

  public KeyPoolAttemptConfigSource(KeyPool pool, Collection<Integer> rotationStatusCodes) {
    if (pool == null) {
      throw new IllegalArgumentException("pool 不能为空");
    }
    this.pool = pool;
    Set<Integer> codes = new HashSet<>();
    if (rotationStatusCodes != null) {
      codes.addAll(rotationStatusCodes);
    }
    this.rotationStatusCodes = Collections.unmodifiableSet(codes);
  }

  @Override
  public AttemptConfig configForAttempt(ModelConfig baseConfig, int attemptIndex) {
    KeyPool.Entry entry = pool.currentForAttempt(attemptIndex);
    if (entry == null) {
      return AttemptConfig.fixed(baseConfig);
    }
    return new AttemptConfig(baseConfig.withApiKey(entry.value), entry.id, entry.label);
  }

  @Override
  public KeySwitchResult onAttemptFailed(AttemptConfig attempted, ModelCompletionException failure) {
    KeyRotationPolicy.Cause cause = KeyRotationPolicy.classify(failure, rotationStatusCodes);
    if (cause == KeyRotationPolicy.Cause.NONE) {
      return KeySwitchResult.none();
    }
    return pool.reportFailure(attempted.keyId, cause, failure.retryAfterMs());
  }

  @Override
  public void onAttemptSucceeded(AttemptConfig attempted) {
    pool.reportSuccess(attempted.keyId);
  }

  @Override
  public int maxSwitches() {
    return pool.maxSwitches();
  }

  /** 供 UI/诊断读取当前池。 */
  public KeyPool pool() {
    return pool;
  }
}
