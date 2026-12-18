/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.artificial.agent

import com.tom.rv2ide.ai.protocol.KeyPool
import java.util.concurrent.ConcurrentHashMap

/**
 * 进程级 KeyPool 缓存。
 *
 * <p>冷却与使用统计必须跨会话共享：一个会话把某 key 打到 429 后，另一个会话
 * 不应立刻再撞同一个 key。以 providerId 为键缓存；配置签名（key 列表、启用状态、
 * 主 key）变化时重建，用户编辑 key 后无需重启。
 *
 * <p>只存内存、不写盘：自动轮换不修改 providers.json，进程重启回到配置的主 key。
 */
object ProviderKeyPoolRegistry {

  private data class Cached(val signature: String, val pool: KeyPool)

  private val cache = ConcurrentHashMap<String, Cached>()

  /**
   * 取/建该服务商的 key 池；开关关闭或可用 key < 2 时返回 null（单 key 行为）。
   */
  @JvmStatic
  fun poolFor(providerId: String, endpoint: AgentModelConfigs.ProviderEndpoint?): KeyPool? {
    if (providerId.isNullOrEmpty() || endpoint == null) {
      return null
    }
    val signature = signatureOf(endpoint)
    val cached = cache[providerId]
    if (cached != null && cached.signature == signature) {
      return cached.pool
    }
    val built = AgentModelConfigs.keyPoolFor(endpoint)
    if (built == null) {
      cache.remove(providerId)
      return null
    }
    cache[providerId] = Cached(signature, built)
    return built
  }

  @JvmStatic
  fun peek(providerId: String): KeyPool? = cache[providerId]?.pool

  @JvmStatic
  fun invalidate(providerId: String) {
    cache.remove(providerId)
  }

  @JvmStatic
  fun invalidateAll() {
    cache.clear()
  }

  /**
   * 配置签名：id/启用/备注/顺序 + 主 key + 开关。key 原文只参与 hashCode，
   * 不把明文放进这个可能被日志打印的字符串。
   */
  private fun signatureOf(endpoint: AgentModelConfigs.ProviderEndpoint): String {
    val builder = StringBuilder()
    builder.append(endpoint.keyRotationEnabled).append('|')
    builder.append(endpoint.activeKeyId).append('|')
    builder.append(endpoint.rotationStrategy).append('|')
    for (key in endpoint.apiKeys) {
      builder
          .append(key.getId())
          .append(':')
          .append(key.getValue().hashCode())
          .append(':')
          .append(key.isEnabled)
          .append(':')
          .append(key.getLabel())
          .append(';')
    }
    return builder.toString()
  }
}
