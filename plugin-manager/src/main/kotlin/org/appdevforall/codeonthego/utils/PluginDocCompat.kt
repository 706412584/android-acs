package org.appdevforall.codeonthego.utils

import android.database.sqlite.SQLiteDatabase
import com.tom.rv2ide.documentation.utils.BrotliDictionaryCodec as CoreBrotliDictionaryCodec
import com.tom.rv2ide.documentation.utils.DatabaseVersionResolver as CoreDatabaseVersionResolver
import com.tom.rv2ide.documentation.utils.expectsCompressionDictionary as coreExpectsCompressionDictionary
import com.tom.rv2ide.documentation.utils.loadCompressionDictionary as coreLoadCompressionDictionary
import com.tom.rv2ide.documentation.utils.toDirectByteBuffer
import java.nio.ByteBuffer

/**
 * 插件文档 Tier 3 压缩兼容层。
 *
 * <p>委托 `core/documentation` 的真实实现（[com.tom.rv2ide.documentation.utils.DocumentationCompression]）：
 * `CompressionDictionary` id=1 的共享字典（至少 8 字节，major ≥ 2 才启用）、brotli4j q11/w24、
 * 直接 [ByteBuffer] + `PreparedDictionary`；无字典/旧版本时用普通 Brotli，与离线内容包的
 * 读取端（[com.tom.rv2ide.documentation.DocumentationContentSource]）完全一致。
 * 保留原有 `ByteArray?` 入口/返回值以维持插件管理器内部 API/ABI。
 */
class BrotliDictionaryCodec(
  dictionary: ByteArray?,
) {
  private val delegate =
      CoreBrotliDictionaryCodec(dictionary?.let(::toDirectByteBuffer))

  fun warmUp() = delegate.warmUp()

  fun compress(bytes: ByteArray): ByteArray = delegate.compress(bytes)
}

/**
 * 读取 [db] 的共享压缩字典；版本 < 2、缺表/缺行、或数据不足 8 字节时返回 null（由核心实现记录日志）。
 * 其他异常照常抛出，调用方据此区分「确实没有字典」和「暂时读不到字典」。
 */
fun loadCompressionDictionary(
  db: SQLiteDatabase,
): ByteArray? {
  val buffer = coreLoadCompressionDictionary(db) ?: return null
  val copy = buffer.duplicate()
  return ByteArray(copy.remaining()).also { copy.get(it) }
}

/** [db] 声明的版本要求 `Content` 的 brotli 行按共享字典压缩（major ≥ 2）。 */
fun expectsCompressionDictionary(
  db: SQLiteDatabase,
): Boolean = coreExpectsCompressionDictionary(db)

/**
 * 数据库版本门禁：`documentation.db` 必须在 `DocumentationDatabaseVersion` 中声明
 * `major >= 3` 才允许读写键控 Tooltips 表（与 `core/documentation` 的同名门禁一致）。
 */
object DatabaseVersionResolver {
  const val MAJOR_VERSION_WITH_KEYED_TOOLTIPS =
    CoreDatabaseVersionResolver.MAJOR_VERSION_WITH_KEYED_TOOLTIPS

  @JvmStatic
  fun requireKeyedTooltips(db: SQLiteDatabase) {
    CoreDatabaseVersionResolver.requireKeyedTooltips(db)
  }
}
