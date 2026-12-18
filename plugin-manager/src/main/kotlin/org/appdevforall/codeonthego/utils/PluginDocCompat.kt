package org.appdevforall.codeonthego.utils

import android.database.sqlite.SQLiteDatabase

/**
 * 插件文档 Tier 3 压缩兼容层。
 *
 * <p>ACS 04 文档库当前只承载 HTML/清单内容，尚未接入 CoGo 的 brotli 字典压缩格式；
 * 这里提供恒等编解码（compress 原样返回），并在 04 Phase 3 接入真实实现。
 */
class BrotliDictionaryCodec(
    @Suppress("unused") private val dictionary: ByteArray?,
) {
  fun warmUp() {
    // no-op
  }

  fun compress(bytes: ByteArray): ByteArray = bytes
}

fun loadCompressionDictionary(@Suppress("unused") db: SQLiteDatabase): ByteArray? = null

fun expectsCompressionDictionary(@Suppress("unused") db: SQLiteDatabase): Boolean = false

/** 数据库版本门禁占位：ACS 文档库 schema 版本由 04 模块管理。 */
object DatabaseVersionResolver {
  @JvmStatic
  fun requireKeyedTooltips(@Suppress("unused") db: SQLiteDatabase) {
    // no-op
  }
}
