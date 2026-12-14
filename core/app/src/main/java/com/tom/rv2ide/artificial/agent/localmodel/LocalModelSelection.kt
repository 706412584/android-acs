package com.tom.rv2ide.artificial.agent.localmodel

import android.content.Context
import com.tom.rv2ide.services.localmodel.LocalModelManager
import com.tom.rv2ide.services.localmodel.contract.LocalModelEndpoint
import com.tom.rv2ide.services.localmodel.contract.LocalModelRunTarget
import com.tom.rv2ide.services.localmodel.contract.LocalModelTarget
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** 仅新版 Agent 使用。记录缺失是外部选择，记录损坏仍是内置选择。 */
internal class LocalModelSelection(private val file: File) {
  data class Managed(val model: LocalModelTarget?)

  private val state = MutableStateFlow(load())
  val changes = state.asStateFlow()
  val managed: Managed? get() = state.value

  @JvmOverloads
  fun selectedAsset(manager: LocalModelManager, selected: Managed? = managed) = selected?.model?.let { model ->
    manager.catalog.find(model.id)?.takeIf { it.target == model }
  }

  @Synchronized
  fun useForChat(manager: LocalModelManager, target: LocalModelRunTarget): Boolean {
    if (manager.catalog.find(target.model.id)?.target != target.model) return false
    return manager.whileReady(target) { save(target.model) }
  }

  @Synchronized
  fun useExternal(select: () -> Boolean = { true }): Boolean {
    return runCatching {
      // 外接选择写入成功后才移除内置记录；失败时重启仍使用原选择。
      if (!select()) return false
      if (managed != null) Files.deleteIfExists(file.toPath())
      state.value = null
      true
    }.getOrDefault(false)
  }

  @Synchronized
  internal fun save(model: LocalModelTarget): Boolean = runCatching {
    val parent = checkNotNull(file.parentFile)
    Files.createDirectories(parent.toPath())
    val temp = Files.createTempFile(parent.toPath(), "selection-", ".tmp")
    try {
      val record = JSONObject().put("version", 1).put("endpoint", LocalModelEndpoint.BASE_URL)
          .put("id", model.id).put("sha256", model.sha256).put("alias", model.alias)
          .put("context", model.contextTokens)
      temp.toFile().outputStream().use { stream ->
        stream.write(record.toString().toByteArray(Charsets.UTF_8))
        stream.fd.sync()
      }
      Files.move(temp, file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
      state.value = Managed(model)
    } finally {
      Files.deleteIfExists(temp)
    }
    true
  }.getOrDefault(false)

  private fun load(): Managed? = try {
    val path = file.toPath()
    if (Files.notExists(path, NOFOLLOW_LINKS)) null
    else if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) > 4096) Managed(null)
    else {
      val json = JSONObject(file.readText())
      val target = LocalModelTarget(json.getString("id"), json.getString("sha256"),
          json.getString("alias"), json.getInt("context"))
      Managed(target.takeIf { json.getInt("version") == 1 && json.getString("endpoint") == LocalModelEndpoint.BASE_URL })
    }
  } catch (_: Exception) {
    Managed(null)
  }

  companion object {
    @Volatile private var instance: LocalModelSelection? = null

    @JvmStatic
    fun get(context: Context): LocalModelSelection = instance ?: synchronized(this) {
      instance ?: LocalModelSelection(File(context.filesDir, "ai/local-models/agent-selection.json"))
          .also { instance = it }
    }
  }
}
