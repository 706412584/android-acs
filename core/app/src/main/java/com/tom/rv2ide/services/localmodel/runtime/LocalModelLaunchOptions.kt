package com.tom.rv2ide.services.localmodel.runtime

import com.tom.rv2ide.services.localmodel.contract.LocalModelEndpoint
import com.tom.rv2ide.services.localmodel.contract.LocalModelTarget
import java.io.File

/** 只接受 CPU 兼容档和实验性 OpenCL 全卸载档，各自对应单独校验的运行时；不接受任意 CLI。 */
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

  /** Edge0 原生引擎只支持 CPU；参数按 edge0-infer serve 的固定白名单生成。 */
  fun edge0Argv(executable: File, model: File, target: LocalModelTarget, keyFile: File): List<String> {
    require(decodeThreads in 1..4 && batchThreads in 1..4)
    require(this == LocalModelLaunchOptions(decodeThreads, batchThreads, Backend.CPU)) {
      "Edge0 运行时只支持 CPU 兼容档。"
    }
    return listOf(executable.absolutePath, "serve", "--model", model.absolutePath, "--device", "cpu",
        "--host", LocalModelEndpoint.HOST, "--port", LocalModelEndpoint.PORT.toString(),
        "--api-key-file", keyFile.absolutePath, "--context", target.contextTokens.toString(),
        "--threads", decodeThreads.toString(), "--prefill-threads", batchThreads.toString(),
        "--alias", target.alias, "--thinking", "off")
  }

  fun argv(executable: File, gguf: File, target: LocalModelTarget, keyFile: File,
      lora: File? = null): List<String> {
    require(decodeThreads in 1..4 && batchThreads in 1..4)
    require(this == LocalModelLaunchOptions(decodeThreads, batchThreads, backend) &&
        backend in setOf(Backend.CPU, Backend.OPENCL)) { "当前运行时只支持 CPU 兼容档和实验性 OpenCL 档。" }
    // OpenCL 档只把全部层放到 GPU，其余参数与 CPU 兼容档相同。
    val gpu = backend == Backend.OPENCL
    return listOf(executable.absolutePath, "--model", gguf.absolutePath, "--alias", target.alias,
        "--host", LocalModelEndpoint.HOST, "--port", LocalModelEndpoint.PORT.toString(),
        "--api-key-file", keyFile.absolutePath, "--ctx-size", target.contextTokens.toString(),
        "--parallel", "1", "--threads", decodeThreads.toString(), "--threads-batch", batchThreads.toString(),
        "--batch-size", "256", "--ubatch-size", "128", "--threads-http", "2",
        "--device", if (gpu) "GPUOpenCL" else "none", "--gpu-layers", if (gpu) "99" else "0", "--fit", "off", "--cache-type-k", "f16",
        "--cache-type-v", "f16", "--flash-attn", "auto", "--cache-ram", "0", "--no-repack",
        "--no-context-shift", "--no-mmproj", "--jinja", "--reasoning", "off", "--no-ui",
        "--no-ui-mcp-proxy", "--no-slots", "--cors-origins", "localhost", "--sse-ping-interval", "-1",
        "--log-colors", "off", "--log-verbosity", "3") +
        (lora?.let { listOf("--lora", it.absolutePath) } ?: emptyList())
  }
}
