package com.tom.rv2ide.services.localmodel.contract

import com.tom.rv2ide.ai.protocol.ModelConfig
import java.net.URI

object LocalModelEndpoint {
  const val PROVIDER_ID = "localllm"
  const val HOST = ModelConfig.MANAGED_LOCAL_HOST
  const val PORT = ModelConfig.MANAGED_LOCAL_PORT
  const val BASE_URL = ModelConfig.MANAGED_LOCAL_BASE_URL
  const val ORIGIN = "http://$HOST:$PORT"

  /** 只用于避免外接服务与自有监听争用，不用于判断内置配置。 */
  @JvmStatic
  fun conflictsWithListener(externalUrl: String?): Boolean = runCatching {
    val uri = URI(externalUrl?.trim().orEmpty())
    val host = uri.host?.lowercase()?.trimEnd('.')?.removeSurrounding("[", "]")
    uri.port == PORT && (host == HOST || host == "localhost" || host == "::ffff:127.0.0.1")
  }.getOrDefault(false)
}

/** 目录中的可验证模型身份。不能用外部服务商的地址或模型名替代。 */
data class LocalModelTarget(
    val id: String,
    val sha256: String,
    val alias: String,
    val contextTokens: Int,
)

/** 发送与排队只保存目标和运行代次，不保存运行时凭据。 */
data class LocalModelRunTarget(val model: LocalModelTarget, val generation: String)
