/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.artificial.agent.manage

import com.tom.rv2ide.ai.protocol.ModelProtocolType
import com.tom.rv2ide.artificial.agent.ProviderConfig
import com.tom.rv2ide.artificial.agent.ProviderKey

/** 多 key 弹窗的数据投影（列表顺序即 key 顺序）。 */
data class ManageProviderKey(
    val id: String,
    val value: String,
    val label: String = "",
    val enabled: Boolean = true,
) {
  fun toProviderKey(): ProviderKey = ProviderKey(id, value, label, enabled)

  companion object {
    fun of(key: ProviderKey): ManageProviderKey =
        ManageProviderKey(
            id = key.getId(),
            value = key.getValue(),
            label = key.getLabel(),
            enabled = key.isEnabled(),
        )

    /** 新建一条草稿（自动生成稳定 id）。 */
    fun draft(value: String = "", label: String = ""): ManageProviderKey =
        ManageProviderKey(id = ProviderKey.createId(), value = value, label = label, enabled = true)
  }
}

/**
 * 服务商管理页的渲染层条目。
 *
 * <p>只做「从 [ProviderConfig] 投影 + 回写」的薄转换，不复制业务逻辑——
 * 槽位顺序、上下文后缀解析都留在 [ProviderConfig] 与 `ContextSizeParser`。
 * 渲染层（Compose）只认这个数据类，从而不直接依赖 ACS 的存储类型。
 */
data class ManageProviderItem(
    val id: String,
    val label: String,
    val protocol: ModelProtocolType,
    val baseUrl: String,
    val apiKey: String,
    /** 4 槽位模型名，顺序同 ProviderConfig.SLOT_ORDER（main/haiku/sonnet/opus）。 */
    val slots: List<String>,
    /** 是否可用于发请求（baseUrl 与主模型都非空）。 */
    val usable: Boolean,
    /** 出站 User-Agent 覆盖（空 = 用全局默认/运行时默认）。 */
    val userAgent: String = "",
    /** 额外请求头原文（每行 Key: Value）。 */
    val extraHeaders: String = "",
    /** 多 key 列表；空 = 只使用 [apiKey] 单 key。 */
    val keys: List<ManageProviderKey> = emptyList(),
    /** 主 key 的稳定 id；空 = 自动选第一个启用 key。 */
    val activeKeyId: String = "",
    /** 自动失败轮换开关；默认关闭，关闭时请求行为与单 key 完全一致。 */
    val keyRotationEnabled: Boolean = false,
    /** 触发自动换 key 的 HTTP 状态码。 */
    val rotationStatusCodes: List<Int> = listOf(401, 403, 402, 429),
    /** 轮换策略：sticky（主 key 优先）或 round_robin。 */
    val rotationStrategy: String = ProviderConfig.ROTATION_STRATEGY_STICKY,
) {
  val mainModel: String get() = slots.firstOrNull().orEmpty()

  /** 回写成存储类型。id 为空表示新建（沿用原行为：新增时 id 取名称）。 */
  fun toConfig(): ProviderConfig {
    val base =
        ProviderConfig(
            id.ifEmpty { label },
            label,
            protocol,
            baseUrl,
            apiKey,
            userAgent,
            extraHeaders,
            slots.toTypedArray(),
        )
    val withKeys =
        if (keys.isEmpty()) base
        else base.withApiKeys(keys.map { it.toProviderKey() }, activeKeyId)
    return withKeys.withKeyRotation(keyRotationEnabled, rotationStatusCodes, rotationStrategy)
  }

  companion object {
    fun of(config: ProviderConfig): ManageProviderItem =
        ManageProviderItem(
            id = config.getId(),
            label = config.getLabel(),
            protocol = config.getProtocolType(),
            baseUrl = config.getBaseUrl(),
            apiKey = config.getApiKey(),
            slots = config.getSlotModels().toList(),
            usable = config.isUsable(),
            userAgent = config.getUserAgent(),
            extraHeaders = config.getExtraHeaders(),
            keys = config.apiKeys.map { ManageProviderKey.of(it) },
            activeKeyId = config.activeKeyId,
            keyRotationEnabled = config.isKeyRotationEnabled,
            rotationStatusCodes = config.rotationStatusCodes,
            rotationStrategy = config.rotationStrategy,
        )

    /**
     * 新建时的草稿（可带预设预填的连接信息）。
     *
     * <p>[id] 可为空（完全自定义：保存时 `toConfig()` 回退用 label 作 id）。
     * **从预设新建时应传预设 id**：预设 id（如 `deepseek`）是它在本仓库的稳定标识，
     * 且是「当前服务商」偏好里存的值；若留空而回退成 label（如 `DeepSeek`），
     * 后续按 id 反查记录会失配，导致密钥读不出来（实测回归）。
     */
    fun draft(
        id: String = "",
        label: String = "",
        baseUrl: String = "",
        apiKey: String = "",
        slots: List<String> = listOf("", "", "", ""),
        protocol: ModelProtocolType = ModelProtocolType.OPENAI_COMPATIBLE,
        userAgent: String = "",
        extraHeaders: String = "",
        keys: List<ManageProviderKey> = emptyList(),
        activeKeyId: String = "",
        keyRotationEnabled: Boolean = false,
        rotationStatusCodes: List<Int> = listOf(401, 403, 402, 429),
        rotationStrategy: String = ProviderConfig.ROTATION_STRATEGY_STICKY,
    ): ManageProviderItem =
        ManageProviderItem(
            id = id,
            label = label,
            baseUrl = baseUrl,
            apiKey = apiKey,
            slots = slots,
            protocol = protocol,
            usable = baseUrl.isNotBlank() && slots.firstOrNull().orEmpty().isNotBlank(),
            userAgent = userAgent,
            extraHeaders = extraHeaders,
            keys = keys,
            activeKeyId = activeKeyId,
            keyRotationEnabled = keyRotationEnabled,
            rotationStatusCodes = rotationStatusCodes,
            rotationStrategy = rotationStrategy,
        )
  }
}
