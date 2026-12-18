/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.protocol;

/**
 * 一次 key 失败的处置结果。
 *
 * <p>{@code switched} 表示已切换到另一条可用 key，调用方应立即重试；
 * {@code exhausted} 表示没有可换的 key 且该错误不是「等待冷却」型（401/402 等），
 * 调用方应直接报错；两者都 false 表示该错误不归 key 轮换管（5xx/网络等），
 * 继续走原来的同 key 退避。
 */
public final class KeySwitchResult {

  public final boolean switched;
  public final boolean exhausted;
  public final String fromKeyId;
  public final String fromKeyLabel;
  public final String toKeyId;
  public final String toKeyLabel;

  private KeySwitchResult(
      boolean switched,
      boolean exhausted,
      String fromKeyId,
      String fromKeyLabel,
      String toKeyId,
      String toKeyLabel) {
    this.switched = switched;
    this.exhausted = exhausted;
    this.fromKeyId = fromKeyId == null ? "" : fromKeyId;
    this.fromKeyLabel = fromKeyLabel == null ? "" : fromKeyLabel;
    this.toKeyId = toKeyId == null ? "" : toKeyId;
    this.toKeyLabel = toKeyLabel == null ? "" : toKeyLabel;
  }

  public static KeySwitchResult none() {
    return new KeySwitchResult(false, false, "", "", "", "");
  }

  public static KeySwitchResult rotated(
      String fromKeyId, String fromKeyLabel, String toKeyId, String toKeyLabel) {
    return new KeySwitchResult(true, false, fromKeyId, fromKeyLabel, toKeyId, toKeyLabel);
  }

  public static KeySwitchResult exhausted(String fromKeyId, String fromKeyLabel) {
    return new KeySwitchResult(false, true, fromKeyId, fromKeyLabel, "", "");
  }
}
