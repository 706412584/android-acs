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

fun loadCompressionDictionary(
  @Suppress("unused") db: SQLiteDatabase,
): ByteArray? = null

fun expectsCompressionDictionary(
  @Suppress("unused") db: SQLiteDatabase,
): Boolean = false

/**
 * 数据库版本门禁：`documentation.db` 必须在 `DocumentationDatabaseVersion` 中声明
 * `major >= 3` 才允许读写键控 Tooltips 表（与 `core/documentation` 的同名门禁一致）。
 */
object DatabaseVersionResolver {
  const val MAJOR_VERSION_WITH_KEYED_TOOLTIPS = 3

  @JvmStatic
  fun requireKeyedTooltips(db: SQLiteDatabase) {
    val major = resolveMajorVersion(db)
    check(major != null && major >= MAJOR_VERSION_WITH_KEYED_TOOLTIPS) {
      "documentation.db declares documentation version ${major ?: "none"}; its tooltip tables need " +
        "$MAJOR_VERSION_WITH_KEYED_TOOLTIPS or later"
    }
  }

  private fun resolveMajorVersion(db: SQLiteDatabase): Int? {
    val tableExists =
      db
        .rawQuery(
          "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'DocumentationDatabaseVersion'",
          emptyArray(),
        ).use { it.moveToFirst() }
    if (!tableExists) {
      return null
    }
    return db
      .rawQuery(
        "SELECT major FROM DocumentationDatabaseVersion ORDER BY changeTime DESC, rowid DESC LIMIT 1",
        emptyArray(),
      ).use { cursor ->
        if (!cursor.moveToFirst() || cursor.isNull(0)) null else cursor.getInt(0)
      }
  }
}
