package com.tom.rv2ide.services.localmodel.runtime

import com.tom.rv2ide.services.localmodel.contract.LocalModelEndpoint
import com.tom.rv2ide.services.localmodel.contract.LocalModelTarget
import java.io.File

/** 生产包只接受经过验证的 CPU 档；其它类型留给分别验收的运行时，不接受任意 CLI。 */
internal data class LocalModelLaunchOptions(
    val decodeThreads: Int,
    val batchThreads: Int = decodeThreads,
    val backend: Backend = Backend.CPU,
    val keyCache: Cache = Cache.F16,
    val valueCache: Cache = Cache.F16,
    val flashAttention: Flash = Flash.AUTO,
    val affinity: IntRange? = null,
    val loading: Loading = Loading.DEFAULT,
    val speculation: Speculation = Speculation.NONE,
    val repack: Boolean = false,
) {
  enum class Backend { CPU, OPENCL, VULKAN, HEXAGON }
  enum class Cache { F16, Q8_0 }
  enum class Flash { AUTO, ON, OFF }
  enum class Loading { DEFAULT, MMAP, READ }
  enum class Speculation { NONE, NGRAM, DRAFT }

  fun argv(executable: File, gguf: File, target: LocalModelTarget, keyFile: File): List<String> {
    require(decodeThreads in 1..4 && batchThreads in 1..4)
    require(this == LocalModelLaunchOptions(decodeThreads, batchThreads)) { "当前运行时只支持 CPU 兼容档。" }
    return listOf(executable.absolutePath, "--model", gguf.absolutePath, "--alias", target.alias,
        "--host", LocalModelEndpoint.HOST, "--port", LocalModelEndpoint.PORT.toString(),
        "--api-key-file", keyFile.absolutePath, "--ctx-size", target.contextTokens.toString(),
        "--parallel", "1", "--threads", decodeThreads.toString(), "--threads-batch", batchThreads.toString(),
        "--batch-size", "256", "--ubatch-size", "128", "--threads-http", "2",
        "--device", "none", "--gpu-layers", "0", "--fit", "off", "--cache-type-k", "f16",
        "--cache-type-v", "f16", "--flash-attn", "auto", "--cache-ram", "0", "--no-repack",
        "--no-context-shift", "--no-mmproj", "--jinja", "--reasoning", "off", "--no-ui",
        "--no-ui-mcp-proxy", "--no-slots", "--cors-origins", "localhost", "--sse-ping-interval", "-1",
        "--log-colors", "off", "--log-verbosity", "3")
  }
}
