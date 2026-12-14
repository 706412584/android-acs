package com.tom.rv2ide.services.localmodel.assets

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/** 有界读取 GGUF v2/v3 元数据。不读 tensor，不执行 tokenizer 或 chat template。 */
internal object GgufMetadata {
  const val MAX_HEADER = 32L * 1024 * 1024
  data class Info(val architecture: String, val kvBytesPerToken: Long)
  private val DIMENSIONS = setOf("block_count", "embedding_length", "attention.head_count", "attention.head_count_kv",
      "attention.key_length", "attention.value_length", "attention.key_length_swa", "attention.value_length_swa",
      "attention.key_length_mla", "attention.value_length_mla", "attention.shared_kv_layers", "attention.sliding_window_pattern")

  fun read(input: InputStream, checkCancelled: () -> Unit = {}): Info {
    val reader = Reader(input, checkCancelled)
    if (reader.number(4) != 0x46554747L || reader.number(4) !in 2L..3L)
      throw IOException("不支持的 GGUF 文件头。")
    val tensors = reader.number(8)
    val pairs = reader.number(8)
    if (tensors !in 1..1_000_000 || pairs !in 1..100_000) throw IOException("无效的 GGUF 元数据。")
    var architecture = ""
    var splitCount = 1L
    val dimensions = mutableMapOf<String, LongArray>()
    repeat(pairs.toInt()) {
      val key = reader.string(1024)
      val type = reader.number(4).toInt()
      if (key == "general.architecture") {
        if (type != 8 || architecture.isNotEmpty()) throw IOException("GGUF 架构信息无效。")
        architecture = reader.string(128)
      } else if (key == "split.count") {
        splitCount = reader.integer(type)
      } else if (DIMENSIONS.any { key.endsWith(".$it") }) {
        // 键顺序不保证 architecture 在前；限制累计保留数量，防止小整数数组放大堆占用。
        if (dimensions.size >= 64) throw IOException("GGUF 维度字段过多。")
        if (dimensions.containsKey(key)) throw IOException("GGUF 含有重复的维度信息。")
        dimensions[key] = reader.integers(type)
      } else reader.skip(type)
    }
    if (!architecture.matches(Regex("[a-z0-9_]{1,64}")) || splitCount != 1L)
      throw IOException("模型架构无效或需要多个 GGUF 分片，当前仅支持单文件文本模型。")
    fun scalar(name: String, fallback: Long = 0): Long = dimensions["$architecture.$name"]?.let {
      if (it.size != 1) throw IOException("GGUF 标量维度无效。")
      it[0]
    } ?: fallback
    val blocks = scalar("block_count")
    if (blocks !in 1..4096) throw IOException("GGUF 层数无效。")
    fun dim(name: String, layer: Int, fallback: Long = 0): Long = dimensions["$architecture.$name"]?.let {
      when (it.size) { 1 -> it[0]; blocks.toInt() -> it[layer]; else -> throw IOException("GGUF 逐层维度无效。") }
    } ?: fallback
    val embedding = scalar("embedding_length")
    val shared = if (architecture == "gemma4") scalar("attention.shared_kv_layers") else 0
    if (embedding !in 1..1_048_576 || shared !in 0 until blocks) throw IOException("GGUF 模型维度无效。")
    val pattern = dimensions["$architecture.attention.sliding_window_pattern"]
    val mla = scalar("attention.key_length_mla") > 0 && scalar("attention.value_length_mla") > 0
    var bytes = 0L
    repeat((blocks - shared).toInt()) { layer ->
      val heads = dim("attention.head_count", layer)
      val kvHeads = dim("attention.head_count_kv", layer, heads)
      if (heads !in 1..65536 || kvHeads !in 1..heads || embedding % heads != 0L)
        throw IOException("无法可靠计算此架构的内存需求，暂不能安装此文件。")
      val swa = pattern?.takeIf { it.size == blocks.toInt() }?.get(layer) == 1L
      val key = dim(if (swa) "attention.key_length_swa" else "attention.key_length", layer,
          dim("attention.key_length", layer, embedding / heads))
      val value = dim(if (swa) "attention.value_length_swa" else "attention.value_length", layer,
          dim("attention.value_length", layer, embedding / heads))
      if (key !in 1..65536 || value !in 1..65536) throw IOException("GGUF 注意力维度无效。")
      // 与当前 runtime 的 is_mla() 一致：MLA 只存压缩的 K，V 复用其存储。
      bytes += kvHeads * (key + if (mla) 0 else value) * 2
    }
    // SWA 仍按完整 4K 计算上界，不低估小窗口之外的额外运行缓冲。
    if (bytes !in 1..(16L shl 20)) throw IOException("模型 KV 缓存超出支持范围。")
    return Info(architecture, bytes)
  }

  private class Reader(val input: InputStream, val check: () -> Unit) {
    private var read = 0L
    private var retainedIntegers = 0L
    private val scratch = ByteArray(4096)
    private val deadline = System.nanoTime() + 30_000_000_000L
    private fun reserve(count: Long) {
      check()
      if (count < 0 || count > MAX_HEADER - read) throw IOException("GGUF 元数据超过安全读取上限。")
      if (System.nanoTime() > deadline) throw IOException("读取模型信息超时。")
      read += count
    }
    fun number(bytes: Int): Long {
      reserve(bytes.toLong())
      var value = 0L
      repeat(bytes) { shift ->
        val b = input.read()
        if (b < 0) throw EOFException("GGUF 元数据不完整。")
        value = value or (b.toLong() shl (shift * 8))
      }
      return value
    }
    fun string(max: Int): String {
      val count = number(8)
      if (count !in 0..max.toLong()) throw IOException("GGUF 字符串过长。")
      reserve(count)
      val bytes = ByteArray(count.toInt())
      var offset = 0
      while (offset < bytes.size) {
        val n = input.read(bytes, offset, bytes.size - offset)
        if (n <= 0) throw EOFException("GGUF 元数据不完整。")
        offset += n
      }
      return bytes.toString(Charsets.UTF_8)
    }
    fun integer(type: Int): Long = when (type) {
      0, 1 -> number(1)
      2, 3 -> number(2)
      4, 5 -> number(4)
      10, 11 -> number(8)
      else -> throw IOException("GGUF 维度不是整数。")
    }
    fun integers(type: Int): LongArray {
      val subtype = if (type == 9) number(4).toInt() else type
      val count = if (type == 9) number(8) else 1
      if (count !in 1..4096) throw IOException("GGUF 逐层数组过长。")
      if (retainedIntegers + count > 65536) throw IOException("GGUF 维度内存预算超限。")
      retainedIntegers += count
      return LongArray(count.toInt()) { if (subtype == 7) number(1) else integer(subtype) }
    }
    fun skip(type: Int, array: Boolean = false) {
      when (type) {
        0, 1, 7 -> discard(1)
        2, 3 -> discard(2)
        4, 5, 6 -> discard(4)
        10, 11, 12 -> discard(8)
        8 -> discard(number(8))
        9 -> {
          if (array) throw IOException("不支持嵌套 GGUF 数组。")
          val subtype = number(4).toInt()
          val count = number(8)
          if (count !in 0..2_000_000L || subtype !in 0..12 || subtype == 9)
            throw IOException("GGUF 数组超出支持范围。")
          repeat(count.toInt()) { skip(subtype, true) }
        }
        else -> throw IOException("未知的 GGUF 元数据类型。")
      }
    }
    private fun discard(count: Long) {
      reserve(count)
      var remaining = count
      while (remaining > 0) {
        check()
        val n = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
        if (n <= 0) throw EOFException("GGUF 元数据不完整。")
        remaining -= n
      }
    }
  }
}
