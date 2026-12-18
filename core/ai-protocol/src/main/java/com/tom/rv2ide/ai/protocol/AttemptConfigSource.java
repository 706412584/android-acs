/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.protocol;

/**
 * 每次请求尝试的配置来源。
 *
 * <p>ModelClient 的重试循环在每次 attempt 前调用 {@link #configForAttempt}；默认实现
 * 始终返回同一个 {@link ModelConfig}（单 key 行为）。多 key 轮换由 app 层实现本接口，
 * 返回带不同 apiKey 的配置。协议层不感知 key 的存在。
 */
public interface AttemptConfigSource {

  /** 一次尝试使用的配置与 key 标识。 */
  final class AttemptConfig {
    public final ModelConfig config;
    public final String keyId;
    public final String keyLabel;

    public AttemptConfig(ModelConfig config, String keyId, String keyLabel) {
      this.config = config;
      this.keyId = keyId == null ? "" : keyId;
      this.keyLabel = keyLabel == null ? "" : keyLabel;
    }

    /** 不变配置（无 key 信息）。 */
    public static AttemptConfig fixed(ModelConfig config) {
      return new AttemptConfig(config, "", "");
    }
  }

  /** attemptIndex 从 0 开始。 */
  AttemptConfig configForAttempt(ModelConfig baseConfig, int attemptIndex);

  /**
   * 处理一次失败；返回是否已切换到另一条 key / 是否已无可用 key。
   *
   * <p>返回 {@link KeySwitchResult#none()} 表示该错误不归 key 轮换管，调用方继续按
   * {@link RetryPolicy} 判断是否重试。实现方应只在「尚未越过工具边界」时切换——
   * ModelClient 会在调用前再次检查 {@code crossedToolBoundary()}。
   */
  KeySwitchResult onAttemptFailed(AttemptConfig attempted, ModelCompletionException failure);

  /** 请求成功；用于清除该 key 的冷却与更新统计。 */
  default void onAttemptSucceeded(AttemptConfig attempted) {}

  /** 本次请求最多允许换几次 key。 */
  int maxSwitches();
}
