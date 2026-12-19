/*
 * This file is part of AndroidCodeStudio.
 *
 * AndroidCodeStudio is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.artificial.agent

import android.content.Context
import com.tom.rv2ide.ai.tool.api.ErrorLog
import org.appdevforall.codeonthego.plugins.security.KeystoreSecretStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** 读取服务商密钥时遇到的问题：不可读是永久性的（需重新输入），暂不可用可稍后重试。 */
enum class ProviderKeyIssue {
  UNREADABLE,
  UNAVAILABLE,
}

/**
 * 服务商密钥的加解密抽象。
 *
 * <p>生产实现包装 [KeystoreSecretStore]；单测注入内存假实现，避免依赖 Android Keystore。
 */
internal interface ProviderSecretCipher {
  fun encrypt(plain: String): String

  fun decryptStored(stored: String?): KeystoreSecretStore.Stored

  companion object {
    fun keystore(alias: String): ProviderSecretCipher {
      val store = KeystoreSecretStore(alias)
      return object : ProviderSecretCipher {
        override fun encrypt(plain: String): String = store.encrypt(plain)

        override fun decryptStored(stored: String?): KeystoreSecretStore.Stored = store.decryptStored(stored)
      }
    }
  }
}

/**
 * 服务商配置的持久化。
 *
 * <p><b>为什么是 JSON 文件而不是数据库</b>：ACS 全仓库没有任何数据库设施
 * （无 Room、无 SQLiteOpenHelper、无 android.database 使用），会话日志也是
 * append-only JSONL。服务商配置条数少（个位数到几十条）、改动不频繁，
 * 一个 JSON 文件足够，且与既有决策一致——不为这一处引入新的存储范式。
 *
 * <p><b>写盘策略是「整表重写 + 临时文件改名」</b>：配置文件小，整表重写的代价可以忽略；
 * 而直接覆盖原文件时若进程被杀，会留下一个半截的 JSON，下次启动整个服务商列表都读不出来。
 * 先写 `.tmp` 再 rename 是原子的，最坏情况也只是丢掉最后一次修改。
 *
 * <p><b>迁移</b>：旧版本把密钥存在按服务商写死的偏好键里（{@code ai_agent_deepseek_api_key}
 * 等），且 7 个 OpenAI 兼容服务商共用一个键。首次读取时把这些键搬进记录，
 * 让用户已配的密钥不丢——迁移只做一次，之后以文件为准。
 */
class ProviderConfigStore internal constructor(
  private val context: Context,
  private val cipherFactory: (String) -> ProviderSecretCipher,
) {
  constructor(context: Context) : this(
    context,
    { providerId -> ProviderSecretCipher.keystore(aliasFor(providerId)) },
  )

  private val ciphers = HashMap<String, ProviderSecretCipher>()

  private fun cipherFor(providerId: String): ProviderSecretCipher = ciphers.getOrPut(providerId) { cipherFactory(providerId) }

  /** 用户配置的服务商记录。读取时解密密钥，旧明文会原子迁移为密文。 */
  fun load(): List<ProviderConfig> {
    val file = configFile()
    cleanupStaleTemp(file)
    if (!file.exists()) {
      // 首次运行：先迁移旧密钥，再按预设生成默认记录。
      val migrated = migrateLegacyKeys()
      if (migrated.isNotEmpty()) {
        save(migrated)
      }
      return migrated
    }

    return try {
      val array = JSONArray(file.readText())
      val records = ArrayList<ProviderConfig>(array.length())
      val issues = HashMap<String, ProviderKeyIssue>()
      var needsMigration = false
      for (index in 0 until array.length()) {
        val raw = array.optJSONObject(index) ?: continue
        val providerId = raw.optString("id", "")
        val (decrypted, migrated) = decryptRecord(providerId, raw, issues)
        if (migrated) needsMigration = true
        records.add(ProviderConfig.fromJson(decrypted))
      }
      updateIssues(issues)
      if (needsMigration) migratePlaintextOnDisk()
      records
    } catch (e: Throwable) {
      // 文件损坏（半截写入、手工编辑出错）不能让服务商列表整个不可用。
      // 记一笔错误后返回空列表，界面会显示「没有服务商」而不是崩溃。
      ErrorLog.record("provider", "读取服务商配置失败", e, null)
      emptyList()
    }
  }

  /**
   * 覆盖整表。
   *
   * <p>进程内串行化：upsert/delete 是 load+save 的读改写，两个并发保存会互相覆盖；
   * 自动轮换/设置页/其它入口共用同一把锁。Kotlin 的 synchronized 基于 JVM monitor，
   * 可重入，upsert 内部调用 save 不会死锁。load 不加锁——tmp+rename 保证读者
   * 只会看到旧文件或新文件。
   */
  fun save(configs: List<ProviderConfig>) {
    synchronized(writeLock) { saveLocked(configs) }
  }

  /**
   * 逐条加密后整表写入。返回失败原因（成功为 null）；失败时保留磁盘上的旧文件。
   *
   * <p>加密失败**绝不**退化成写明文：宁可本次保存失败并向调用方报错，也不能把
   * 密钥以明文落盘。
   */
  private fun saveLocked(configs: List<ProviderConfig>): Throwable? {
    val array = JSONArray()
    // 读一次旧文件：当某个服务商的密文本次读取失败（keyIssue 非空）时，用它保留
    // 无法解密但仍在盘上的密文，避免「改个模型名」把密钥顺手清空。
    val existing = readRawRecords()
    for (config in configs) {
      val json =
        try {
          config.toJson()
        } catch (e: Throwable) {
          ErrorLog.record("provider", "序列化服务商失败: ${config.getId()}", e, null)
          continue
        }
      if (keyIssues[config.getId()] != null) {
        preserveSecrets(config.getId(), json, existing[config.getId()])
      }
      val encrypted =
        try {
          encryptRecord(config.getId(), json)
        } catch (e: Throwable) {
          ErrorLog.record("provider", "加密服务商密钥失败: ${config.getId()}", e, null)
          keyIssues[config.getId()] = ProviderKeyIssue.UNAVAILABLE
          return e
        }
      array.put(encrypted)
    }
    if (!writeJsonFile(array)) {
      return java.io.IOException("写入服务商配置失败")
    }
    for (config in configs) {
      keyIssues.remove(config.getId())
    }
    // 写盘成功后广播变更：服务商管理页新增/删除服务商后，已打开的助手视图
    // 需要重读清单才能在选择器里看到它（此前要重启应用——实测反馈）。
    notifyChanged()
    return null
  }

  /** 新增或更新一条（按 id 匹配）。返回更新后的整表。 */
  fun upsert(config: ProviderConfig): List<ProviderConfig> =
    synchronized(writeLock) {
      val current = load().toMutableList()
      val index = current.indexOfFirst { it.getId() == config.getId() }
      if (index >= 0) {
        current[index] = config
      } else {
        current.add(config)
      }
      saveLocked(current)?.let {
        throw IllegalStateException("保存服务商配置失败: ${it.message ?: it.javaClass.simpleName}", it)
      }
      current
    }

  /** 删除一条。返回更新后的整表。 */
  fun delete(id: String): List<ProviderConfig> =
    synchronized(writeLock) {
      val current = load().filterNot { it.getId() == id }
      saveLocked(current)
      current
    }

  private fun decryptRecord(
    providerId: String,
    raw: JSONObject,
    issues: MutableMap<String, ProviderKeyIssue>,
  ): Pair<JSONObject, Boolean> {
    var needsMigration = false
    var issue: ProviderKeyIssue? = null
    val cipher by lazy { cipherFor(providerId) }

    fun decryptValue(value: String): String {
      if (value.isEmpty()) return ""
      if (!value.startsWith(ENC_PREFIX)) {
        needsMigration = true
        return value
      }
      return when (val stored = cipher.decryptStored(value)) {
        is KeystoreSecretStore.Stored.Value -> {
          stored.plain
        }

        KeystoreSecretStore.Stored.Absent -> {
          ""
        }

        KeystoreSecretStore.Stored.Unreadable -> {
          issue = mergeIssue(issue, ProviderKeyIssue.UNREADABLE)
          ""
        }

        KeystoreSecretStore.Stored.Unavailable -> {
          issue = mergeIssue(issue, ProviderKeyIssue.UNAVAILABLE)
          ""
        }
      }
    }

    val decrypted = JSONObject(raw.toString())
    val keys = raw.optJSONArray("keys")
    if (keys != null && keys.length() > 0) {
      val outKeys = JSONArray()
      for (index in 0 until keys.length()) {
        val rawKey = keys.optJSONObject(index)
        if (rawKey == null) {
          outKeys.put(JSONObject.NULL)
          continue
        }
        val outKey = JSONObject(rawKey.toString())
        val rawValue = rawKey.optString("value", rawKey.optString("key", ""))
        outKey.put("value", decryptValue(rawValue))
        outKeys.put(outKey)
      }
      decrypted.put("keys", outKeys)
      // keys 存在时 apiKey 只是兼容镜像，不参与还原，但要识别明文以便迁移。
      val mirror = raw.optString("apiKey", "")
      if (mirror.isNotEmpty() && !mirror.startsWith(ENC_PREFIX)) {
        needsMigration = true
      }
    } else {
      decrypted.put("apiKey", decryptValue(raw.optString("apiKey", "")))
    }
    issue?.let { issues[providerId] = mergeIssue(issues[providerId], it) }
    return decrypted to needsMigration
  }

  private fun mergeIssue(
    current: ProviderKeyIssue?,
    incoming: ProviderKeyIssue,
  ): ProviderKeyIssue = if (current == ProviderKeyIssue.UNREADABLE) ProviderKeyIssue.UNREADABLE else incoming

  private fun updateIssues(issues: Map<String, ProviderKeyIssue>) {
    keyIssues.clear()
    keyIssues.putAll(issues)
  }

  /**
   * 把旧记录里仍在盘上的密文补回 [json] 的空密钥位（仅当该服务商本次读取出现
   * `Unreadable`/`Unavailable` 时调用）。用 key id 对齐，用户新填的值优先；
   * 用户显式删除的 key 不会被复活。
   */
  private fun preserveSecrets(
    providerId: String,
    json: JSONObject,
    existing: JSONObject?,
  ) {
    if (existing == null) return
    if (json.optString("apiKey", "").isEmpty()) {
      val oldApiKey = existing.optString("apiKey", "")
      if (oldApiKey.isNotEmpty()) {
        json.put("apiKey", oldApiKey)
      }
    }
    // 解密失败时所有 key 都不可用，activeKeyId 会被规范化成空；保留原主 key 选择。
    if (json.optString("activeKeyId", "").isEmpty()) {
      val oldActive = existing.optString("activeKeyId", "")
      if (oldActive.isNotEmpty()) {
        json.put("activeKeyId", oldActive)
      }
    }
    val keys = json.optJSONArray("keys") ?: return
    val oldKeys = existing.optJSONArray("keys") ?: return
    val oldById = HashMap<String, JSONObject>()
    for (index in 0 until oldKeys.length()) {
      val oldKey = oldKeys.optJSONObject(index) ?: continue
      oldById[oldKey.optString("id", "")] = oldKey
    }
    for (index in 0 until keys.length()) {
      val key = keys.optJSONObject(index) ?: continue
      if (key.optString("value", "").isNotEmpty()) continue
      val oldKey = oldById[key.optString("id", "")] ?: continue
      val oldValue = oldKey.optString("value", oldKey.optString("key", ""))
      if (oldValue.isNotEmpty()) {
        key.put("value", oldValue)
      }
    }
  }

  /** 读取磁盘上的原始记录（不解密），按 id 索引；文件缺失/损坏时返回空表。 */
  private fun readRawRecords(): Map<String, JSONObject> {
    val file = configFile()
    if (!file.isFile) return emptyMap()
    return try {
      val array = JSONArray(file.readText())
      buildMap {
        for (index in 0 until array.length()) {
          val raw = array.optJSONObject(index) ?: continue
          val id = raw.optString("id", "")
          if (id.isNotEmpty()) put(id, raw)
        }
      }
    } catch (e: Throwable) {
      ErrorLog.record("provider", "读取服务商配置失败", e, null)
      emptyMap()
    }
  }

  private fun encryptRecord(
    providerId: String,
    json: JSONObject,
  ): JSONObject {
    val cipher = cipherFor(providerId)
    val apiKey = json.optString("apiKey", "")
    // 已是密文的值（preserveSecrets 补回的旧密文）不能二次加密。
    if (apiKey.isNotEmpty() && !apiKey.startsWith(ENC_PREFIX)) {
      json.put("apiKey", cipher.encrypt(apiKey))
    }
    val keys = json.optJSONArray("keys")
    if (keys != null) {
      for (index in 0 until keys.length()) {
        val key = keys.optJSONObject(index) ?: continue
        val value = key.optString("value", "")
        if (value.isNotEmpty() && !value.startsWith(ENC_PREFIX)) {
          key.put("value", cipher.encrypt(value))
        }
      }
    }
    return json
  }

  /**
   * 把旧版明文密钥原地迁移为密文后整表写回（原子替换）。
   *
   * <p>在写锁内重新读文件，避免覆盖迁移期间其他线程刚保存的新配置；只加密仍是
   * 明文的字段，已有密文（包括暂时无法解密的）原样保留。加密失败时不写文件，
   * 连同失败原因记入 ErrorLog，下次读取会重试。
   */
  private fun migratePlaintextOnDisk() {
    synchronized(writeLock) {
      val file = configFile()
      if (!file.isFile) return
      try {
        val array = JSONArray(file.readText())
        var changed = false
        for (index in 0 until array.length()) {
          val raw = array.optJSONObject(index) ?: continue
          if (encryptPlaintextFields(raw.optString("id", ""), raw)) {
            changed = true
          }
        }
        if (changed && !writeJsonFile(array)) {
          ErrorLog.record("provider", "迁移服务商明文密钥失败", null, null)
        }
      } catch (e: Throwable) {
        ErrorLog.record("provider", "迁移服务商明文密钥失败", e, null)
      }
    }
  }

  private fun encryptPlaintextFields(
    providerId: String,
    json: JSONObject,
  ): Boolean {
    var changed = false

    fun encryptField(
      field: String,
      value: String,
    ): String {
      if (value.isEmpty() || value.startsWith(ENC_PREFIX)) return value
      changed = true
      return cipherFor(providerId).encrypt(value)
    }

    val apiKey = json.optString("apiKey", "")
    val encryptedApiKey = encryptField("apiKey", apiKey)
    if (encryptedApiKey != apiKey) {
      json.put("apiKey", encryptedApiKey)
    }
    val keys = json.optJSONArray("keys")
    if (keys != null) {
      for (index in 0 until keys.length()) {
        val key = keys.optJSONObject(index) ?: continue
        for (field in listOf("value", "key")) {
          if (!key.has(field)) continue
          val value = key.optString(field, "")
          val encrypted = encryptField(field, value)
          if (encrypted != value) {
            key.put(field, encrypted)
          }
        }
      }
    }
    return changed
  }

  /** 原子写入配置数组；失败返回 false 并记录错误（不抛出，调用方决定是否提示）。 */
  private fun writeJsonFile(array: JSONArray): Boolean {
    val file = configFile()
    file.parentFile?.mkdirs()
    val tmp = File(file.parentFile, file.name + ".tmp")
    return try {
      tmp.writeText(array.toString())
      // rename 是原子的：要么看到旧文件，要么看到新文件，不会看到半截内容。
      if (!tmp.renameTo(file)) {
        // 某些文件系统上 rename 到已存在的目标会失败，退回「先删再改名」。
        file.delete()
        tmp.renameTo(file)
      } else {
        true
      }
    } catch (e: Throwable) {
      ErrorLog.record("provider", "写入服务商配置失败", e, null)
      tmp.delete()
      false
    }
  }

  /** 按 id 取一条；不存在返回 null。 */
  fun find(id: String): ProviderConfig? = load().firstOrNull { it.getId() == id }

  private fun configFile(): File = File(File(context.filesDir, "ai"), "providers.json")

  /**
   * 清理旧版本遗留的 `.tmp`：旧实现把含明文密钥的整表写进临时文件，若进程在
   * rename 前被杀，该文件会一直留在磁盘上且不被任何逻辑读取。
   *
   * <p>注意崩溃残留的临时文件通常**比正式文件新**（写完 tmp 还没 rename 就被杀），
   * 因此不能只按「早于正式文件」判断。写盘是毫秒级操作，超过 5 分钟的临时文件
   * 不可能是并发保存中的临时文件；早于正式文件的也视为更早遗留。两者满足其一即删。
   */
  private fun cleanupStaleTemp(file: File) {
    val tmp = File(file.parentFile, file.name + ".tmp")
    if (!tmp.isFile) return
    val stale =
      tmp.lastModified() < System.currentTimeMillis() - 5 * 60_000 ||
        (file.isFile && tmp.lastModified() < file.lastModified())
    if (stale) {
      runCatching { tmp.delete() }
    }
  }

  /**
   * 把旧版本的固定密钥槽位迁移成服务商记录。
   *
   * <p>迁移的难点是**旧数据本身有损**：7 个 OpenAI 兼容服务商共用一个
   * {@code ai_agent_openai_compatible_api_key}，无法知道那个密钥到底属于哪一个。
   * 因此不做猜测——把该密钥放进**当前选中的**那个服务商（那才是用户在用的），
   * 其余服务商留空，由用户按需补。猜错会让用户拿着 A 的密钥去请求 B，比留空更难排查。
   */
  private fun migrateLegacyKeys(): List<ProviderConfig> {
    val prefs = com.tom.rv2ide.preferences.internal.prefManager

    fun key(name: String): String = prefs.getString(name, "").orEmpty()

    // 旧键 → 预设 id。只有这几个服务商有独立键，其余共用兼容键。
    val dedicated =
      mapOf(
        "openai" to key("ai_agent_openai_api_key"),
        "deepseek" to key("ai_agent_deepseek_api_key"),
        "grok" to key("ai_agent_grok_api_key"),
        "claude" to key("ai_agent_anthropic_api_key"),
        "gemini" to key("ai_agent_gemini_api_key"),
        "custom" to key("ai_agent_custom_api_key"),
      )

    val currentProvider = key("ai_provider_name").ifBlank { ProviderPresets.DEFAULT_PROVIDER_ID }
    val sharedCompatibleKey = key("ai_agent_openai_compatible_api_key")

    val records = mutableListOf<ProviderConfig>()
    // 只迁移用户真正配过密钥的服务商，不给全部 19 个预设都生成空记录——
    // 空记录会让「服务商列表」一上来就有 19 条，用户要自己挑哪些是能用的。
    for ((providerId, apiKeyValue) in dedicated) {
      if (apiKeyValue.isBlank()) {
        continue
      }
      val preset = ProviderPresets.find(providerId) ?: continue
      records.add(presetToConfig(preset, apiKeyValue))
    }

    // 共用键归给当前选中的服务商（仅当它是 OpenAI 兼容类且尚无独立密钥）。
    if (sharedCompatibleKey.isNotBlank() &&
      currentProvider != "custom" &&
      !dedicated.containsKey(currentProvider)
    ) {
      ProviderPresets.find(currentProvider)?.let { preset ->
        records.add(presetToConfig(preset, sharedCompatibleKey))
      }
    }

    // 自定义端点：baseUrl / model 也要一起搬，否则迁移后还得手填一遍。
    val customBaseUrl = key("ai_agent_custom_base_url")
    val customModel = key("ai_agent_custom_model")
    if (customBaseUrl.isNotBlank() || customModel.isNotBlank()) {
      val index = records.indexOfFirst { it.getId() == "custom" }
      val merged =
        ProviderConfig(
          "custom",
          "自定义端点",
          com.tom.rv2ide.ai.protocol.ModelProtocolType.OPENAI_COMPATIBLE,
          customBaseUrl,
          key("ai_agent_custom_api_key"),
          arrayOf(customModel, "", "", ""),
        )
      if (index >= 0) records[index] = merged else records.add(merged)
    }

    return records
  }

  companion object {
    /** 进程内写锁：save/upsert/delete/迁移共用（单进程写入，无跨进程诉求）。 */
    private val writeLock = Any()

    /** 与 [KeystoreSecretStore] 落盘格式一致的密文前缀；用于识别需迁移的旧明文。 */
    private const val ENC_PREFIX = "enc:v1:"

    /** 每个服务商独立 alias（跨版本稳定；插件与宿主凭据隔离）。 */
    internal fun aliasFor(providerId: String): String = "acs_ai_provider_${providerId}_v1"

    private val keyIssues = ConcurrentHashMap<String, ProviderKeyIssue>()

    /**
     * 最近一次读取该服务商时密钥解密的问题；正常为 null。
     *
     * <p>[ProviderKeyIssue.UNREADABLE] 需提示用户重新输入密钥（本机 Keystore 密钥已失效
     * 或密文损坏）；[ProviderKeyIssue.UNAVAILABLE] 为暂时不可达，密文仍在盘上，稍后重试。
     */
    @JvmStatic
    fun keyIssue(providerId: String): ProviderKeyIssue? = keyIssues[providerId]

    /** 全局默认出站 User-Agent 的偏好键（服务商未单独设置时用它）。 */
    const val GLOBAL_USER_AGENT_KEY = "ai_agent_global_user_agent"

    /** 全局默认出站 User-Agent；空串表示用运行时默认。 */
    @JvmStatic
    fun globalUserAgent(): String =
      com.tom.rv2ide.preferences.internal.prefManager
        .getString(GLOBAL_USER_AGENT_KEY, "")
        .orEmpty()

    /** 设置全局默认出站 User-Agent（空串清除）。 */
    @JvmStatic
    fun setGlobalUserAgent(value: String) {
      com.tom.rv2ide.preferences.internal.prefManager
        .putString(GLOBAL_USER_AGENT_KEY, value.orEmpty())
    }

    /** 全局默认额外请求头（每行 Key: Value）的偏好键。 */
    const val GLOBAL_EXTRA_HEADERS_KEY = "ai_agent_global_extra_headers"

    /** 全局默认额外请求头原文；空串表示无。 */
    @JvmStatic
    fun globalExtraHeaders(): String =
      com.tom.rv2ide.preferences.internal.prefManager
        .getString(GLOBAL_EXTRA_HEADERS_KEY, "")
        .orEmpty()

    /** 设置全局默认额外请求头原文（空串清除）。 */
    @JvmStatic
    fun setGlobalExtraHeaders(value: String) {
      com.tom.rv2ide.preferences.internal.prefManager
        .putString(GLOBAL_EXTRA_HEADERS_KEY, value.orEmpty())
    }

    /** 把预设转成一条用户记录（密钥可后补）。界面「从预设添加」也走这里。 */
    @JvmStatic
    fun presetToConfig(
      preset: ProviderPresets.Preset,
      apiKey: String,
    ): ProviderConfig =
      ProviderConfig(
        preset.getId(),
        preset.getLabel(),
        preset.getProtocolType(),
        preset.getBaseUrl(),
        apiKey.orEmpty(),
        preset.getSlotModels(),
      )

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<OnProviderConfigChanged>()

    /** 注册变更监听。注册方负责在销毁时反注册（见 [unregisterOnChanged]）。 */
    @JvmStatic
    fun registerOnChanged(listener: OnProviderConfigChanged) {
      listeners.addIfAbsent(listener)
    }

    /** 反注册。与 [registerOnChanged] 对称——不反注册会让监听表持有已销毁的视图。 */
    @JvmStatic
    fun unregisterOnChanged(listener: OnProviderConfigChanged) {
      listeners.remove(listener)
    }

    /** 广播一次变更。任何写入路径（[save]）落盘后调用。 */
    private fun notifyChanged() {
      for (listener in listeners) {
        try {
          listener.onProviderConfigChanged()
        } catch (e: Throwable) {
          // 单个监听器抛错不能中断其余监听器，也不能把异常带回写入方——
          // 写盘已经成功，通知失败只是界面不刷新，不该让保存操作看起来失败。
          ErrorLog.record("provider", "服务商变更通知失败", e, null)
        }
      }
    }
  }
}

/**
 * 服务商配置变更监听器（进程内，不跨进程）。
 *
 * <p><b>为什么需要它</b>：`FloatingAssistantView` 的服务商选择列表（`inputBar.providers`）
 * 只在面板 attach / open 时构建一次。用户在设置页新增服务商后回到对话面板——
 * 面板不重建（侧栏 Fragment 不重走 onViewCreated），列表还是旧的，**必须重启应用
 * 才能看到新服务商**（实测反馈）。有了这条通知，写入方（设置页）落盘即广播，
 * 已打开的视图就地刷新。
 *
 * <p>顶层声明（不在 [ProviderConfigStore] 的 companion 里）：嵌套在 companion 中的
 * `fun interface` 在被其它文件以 `ProviderConfigStore.OnChanged` 引用时解析不到
 * （实测编译报 Unresolved reference，清缓存无效），顶层接口没有这个问题。
 */
fun interface OnProviderConfigChanged {
  fun onProviderConfigChanged()
}
