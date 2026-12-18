/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.artificial.agent;

import com.tom.rv2ide.ai.protocol.ModelProtocolType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * 一个服务商配置：连接信息 + 4 个模型槽位 + 多 API key。
 *
 * <p><b>与旧实现的关键差异</b>：此前服务商是硬编码在 {@link ProviderPresets} 里的常量，
 * 密钥存在按服务商写死的偏好键里。后果是「配了 A 的密钥、切到 B 时拿着 A 的密钥去请求」，
 * 而且两个服务商无法同时配置。改成记录后，<b>密钥随记录走</b>，切服务商不再串用。
 *
 * <p><b>多 key（2026-12）</b>：同一服务商可保存多条 {@link ProviderKey}，带备注、
 * 启用开关与顺序；{@link #getApiKey()} 返回当前主 key（{@code activeKeyId} 指向的有效
 * key，否则第一个启用且非空的 key）。旧 {@code apiKey} 字段只作为 JSON 兼容镜像，
 * 读旧配置时自动迁移成一条 {@code legacy} key。
 *
 * <p><b>4 个模型槽位</b>（{@code main} / {@code haiku} / {@code sonnet} / {@code opus}）：
 * 一个服务商可以配多个模型，按任务成本分级选用。只有 {@code main} 必填，其余可空——
 * 空槽位表示「与 main 相同」。模型名可带上下文后缀（如 {@code glm-5.2[1m]}），
 * 由 {@link ContextSizeParser} 解析。
 *
 * <p>纯 Java + org.json（Android 与 JVM 都有），可直接单测。
 */
public final class ProviderConfig {

  /** 槽位角色，顺序固定。 */
  public static final String SLOT_MAIN = "main";
  public static final String SLOT_HAIKU = "haiku";
  public static final String SLOT_SONNET = "sonnet";
  public static final String SLOT_OPUS = "opus";

  /** 槽位顺序表；界面与序列化都按它遍历，避免各处顺序不一致。 */
  public static final List<String> SLOT_ORDER =
      Collections.unmodifiableList(Arrays.asList(SLOT_MAIN, SLOT_HAIKU, SLOT_SONNET, SLOT_OPUS));

  /** 自动轮换默认状态码：鉴权失败、额度/计费、限流。 */
  public static final List<Integer> DEFAULT_ROTATION_STATUS_CODES =
      Collections.unmodifiableList(Arrays.asList(401, 403, 402, 429));

  /** 轮换策略：主 key 优先（默认）。 */
  public static final String ROTATION_STRATEGY_STICKY = "sticky";
  /** 轮换策略：轮询。 */
  public static final String ROTATION_STRATEGY_ROUND_ROBIN = "round_robin";

  private final String id;
  private final String label;
  private final ModelProtocolType protocolType;
  private final String baseUrl;
  private final List<ProviderKey> apiKeys;
  private final String activeKeyId;
  private final boolean keyRotationEnabled;
  private final List<Integer> rotationStatusCodes;
  /** 轮换策略：sticky（主 key 优先）或 round_robin。 */
  private final String rotationStrategy;
  /** 出站 User-Agent 覆盖；空串表示用全局默认/运行时默认。 */
  private final String userAgent;
  /** 额外请求头（每行 {@code Key: Value}）；空串表示无。 */
  private final String extraHeaders;
  /** 4 槽位模型名，顺序同 {@link #SLOT_ORDER}；空串表示未设置。 */
  private final String[] slotModels;

  public ProviderConfig(
      String id,
      String label,
      ModelProtocolType protocolType,
      String baseUrl,
      String apiKey,
      String[] slotModels) {
    this(id, label, protocolType, baseUrl, legacyKeys(apiKey), legacyActiveId(apiKey), false,
        DEFAULT_ROTATION_STATUS_CODES, ROTATION_STRATEGY_STICKY, "", "", slotModels);
  }

  public ProviderConfig(
      String id,
      String label,
      ModelProtocolType protocolType,
      String baseUrl,
      String apiKey,
      String userAgent,
      String extraHeaders,
      String[] slotModels) {
    this(id, label, protocolType, baseUrl, legacyKeys(apiKey), legacyActiveId(apiKey), false,
        DEFAULT_ROTATION_STATUS_CODES, ROTATION_STRATEGY_STICKY, userAgent, extraHeaders, slotModels);
  }

  /** 完整构造（多 key，默认粘性策略）。 */
  public ProviderConfig(
      String id,
      String label,
      ModelProtocolType protocolType,
      String baseUrl,
      List<ProviderKey> apiKeys,
      String activeKeyId,
      boolean keyRotationEnabled,
      List<Integer> rotationStatusCodes,
      String userAgent,
      String extraHeaders,
      String[] slotModels) {
    this(id, label, protocolType, baseUrl, apiKeys, activeKeyId, keyRotationEnabled,
        rotationStatusCodes, ROTATION_STRATEGY_STICKY, userAgent, extraHeaders, slotModels);
  }

  /** 完整构造（多 key + 策略）。 */
  public ProviderConfig(
      String id,
      String label,
      ModelProtocolType protocolType,
      String baseUrl,
      List<ProviderKey> apiKeys,
      String activeKeyId,
      boolean keyRotationEnabled,
      List<Integer> rotationStatusCodes,
      String rotationStrategy,
      String userAgent,
      String extraHeaders,
      String[] slotModels) {
    this.id = safe(id);
    this.label = safe(label);
    this.protocolType =
        protocolType == null ? ModelProtocolType.OPENAI_COMPATIBLE : protocolType;
    this.baseUrl = safe(baseUrl);
    this.apiKeys = normalizeKeys(apiKeys);
    this.activeKeyId = normalizeActiveKeyId(activeKeyId, this.apiKeys);
    this.keyRotationEnabled = keyRotationEnabled;
    this.rotationStatusCodes = normalizeStatusCodes(rotationStatusCodes);
    this.rotationStrategy = normalizeRotationStrategy(rotationStrategy);
    this.userAgent = safe(userAgent);
    this.extraHeaders = extraHeaders == null ? "" : extraHeaders.trim();
    this.slotModels = normalizeSlots(slotModels);
  }

  private static String normalizeRotationStrategy(String strategy) {
    return ROTATION_STRATEGY_ROUND_ROBIN.equalsIgnoreCase(strategy)
        ? ROTATION_STRATEGY_ROUND_ROBIN
        : ROTATION_STRATEGY_STICKY;
  }

  private static String safe(String value) {
    return value == null ? "" : value.trim();
  }

  /** 旧单 key 字段 → key 列表（空 key 不生成条目）。 */
  private static List<ProviderKey> legacyKeys(String apiKey) {
    String value = safe(apiKey);
    if (value.isEmpty()) {
      return Collections.emptyList();
    }
    return Collections.singletonList(new ProviderKey(ProviderKey.LEGACY_ID, value, "", true));
  }

  private static String legacyActiveId(String apiKey) {
    return safe(apiKey).isEmpty() ? "" : ProviderKey.LEGACY_ID;
  }

  /** 补齐到 4 个槽位并去空白。 */
  private static String[] normalizeSlots(String[] slots) {
    String[] out = new String[SLOT_ORDER.size()];
    for (int i = 0; i < out.length; i++) {
      out[i] = (slots != null && i < slots.length) ? safe(slots[i]) : "";
    }
    return out;
  }

  private static List<ProviderKey> normalizeKeys(List<ProviderKey> keys) {
    if (keys == null || keys.isEmpty()) {
      return Collections.emptyList();
    }
    List<ProviderKey> out = new ArrayList<>(keys.size());
    for (ProviderKey key : keys) {
      if (key != null) {
        out.add(key);
      }
    }
    return Collections.unmodifiableList(out);
  }

  /**
   * 规范化主 key：
   * 1) 指定 id 存在且启用且非空 → 用它；
   * 2) 否则第一个启用且非空的 key；
   * 3) 都没有 → 空串。
   */
  private static String normalizeActiveKeyId(String activeId, List<ProviderKey> keys) {
    if (activeId != null && !activeId.trim().isEmpty()) {
      String wanted = activeId.trim();
      for (ProviderKey key : keys) {
        if (key.getId().equals(wanted) && key.isUsable()) {
          return wanted;
        }
      }
    }
    for (ProviderKey key : keys) {
      if (key.isUsable()) {
        return key.getId();
      }
    }
    return "";
  }

  /** 状态码只接受 100..599；全部无效或未配置时回落默认值。 */
  private static List<Integer> normalizeStatusCodes(List<Integer> codes) {
    if (codes == null || codes.isEmpty()) {
      return DEFAULT_ROTATION_STATUS_CODES;
    }
    LinkedHashSet<Integer> unique = new LinkedHashSet<>();
    for (Integer code : codes) {
      if (code != null && code >= 100 && code <= 599) {
        unique.add(code);
      }
    }
    if (unique.isEmpty()) {
      return DEFAULT_ROTATION_STATUS_CODES;
    }
    return Collections.unmodifiableList(new ArrayList<>(unique));
  }

  public String getId() {
    return id;
  }

  public String getLabel() {
    return label.isEmpty() ? id : label;
  }

  public ModelProtocolType getProtocolType() {
    return protocolType;
  }

  public String getBaseUrl() {
    return baseUrl;
  }

  /**
   * 当前主 key 的值（派生值，不单独存储）。
   *
   * <p>顺序：activeKeyId 指向的有效 key → 第一个启用且非空的 key → 空串。
   */
  public String getApiKey() {
    for (ProviderKey key : apiKeys) {
      if (key.getId().equals(activeKeyId) && key.isUsable()) {
        return key.getValue();
      }
    }
    for (ProviderKey key : apiKeys) {
      if (key.isUsable()) {
        return key.getValue();
      }
    }
    return "";
  }

  /** 全部 key（不可变副本，顺序即界面顺序）。 */
  public List<ProviderKey> getApiKeys() {
    return apiKeys;
  }

  /** 当前主 key 的 id；没有可用 key 时为空串。 */
  public String getActiveKeyId() {
    return activeKeyId;
  }

  /** 自动失败轮换开关；默认关闭，关闭时请求行为与单 key 完全一致。 */
  public boolean isKeyRotationEnabled() {
    return keyRotationEnabled;
  }

  /** 触发自动换 key 的 HTTP 状态码；已规范化（100..599，默认 401/403/402/429）。 */
  public List<Integer> getRotationStatusCodes() {
    return rotationStatusCodes;
  }

  /** 轮换策略：sticky（主 key 优先）或 round_robin。 */
  public String getRotationStrategy() {
    return rotationStrategy;
  }

  /** 出站 User-Agent 覆盖；空串表示用全局默认/运行时默认。 */
  public String getUserAgent() {
    return userAgent;
  }

  /** 额外请求头原文（每行 Key: Value）；空串表示无。 */
  public String getExtraHeaders() {
    return extraHeaders;
  }

  /** 把「每行 Key: Value」的文本解析成头映射；非法行忽略。 */
  public static java.util.Map<String, String> parseExtraHeaders(String raw) {
    java.util.LinkedHashMap<String, String> out = new java.util.LinkedHashMap<>();
    if (raw == null || raw.trim().isEmpty()) {
      return out;
    }
    for (String line : raw.split("\\r?\\n")) {
      String trimmed = line.trim();
      if (trimmed.isEmpty()) {
        continue;
      }
      int idx = trimmed.indexOf(':');
      if (idx <= 0) {
        continue;
      }
      String key = trimmed.substring(0, idx).trim();
      String value = trimmed.substring(idx + 1).trim();
      if (!key.isEmpty()) {
        out.put(key, value);
      }
    }
    return out;
  }

  /** 取某槽位的模型名（可能带上下文后缀）。未知槽位返回空串。 */
  public String getSlotModel(String slot) {
    int index = SLOT_ORDER.indexOf(slot);
    return index < 0 ? "" : slotModels[index];
  }

  public String[] getSlotModels() {
    return slotModels.clone();
  }

  /** 主模型（未设置时为空串）。 */
  public String getMainModel() {
    return slotModels[0];
  }

  /**
   * 取指定槽位的模型名，空槽位回退到主模型。
   *
   * <p>「空 = 与 main 相同」而不是「空 = 不可用」：用户往往只关心主模型，
   * 其余三个槽位留空表示「这些场景也用主模型」，不必重复填四遍。
   */
  public String resolveSlot(String slot) {
    String value = getSlotModel(slot);
    return value.isEmpty() ? getMainModel() : value;
  }

  /** 发给 API 的真实模型 ID（已剥离上下文后缀）。 */
  public String apiModelId(String slot) {
    return ContextSizeParser.stripSuffix(resolveSlot(slot));
  }

  /** 该槽位声明的上下文窗口；未声明时返回 {@link ContextSizeParser#UNSET}。 */
  public int contextSize(String slot) {
    return ContextSizeParser.parseFromModelId(resolveSlot(slot));
  }

  /**
   * 是否具备发请求的最低条件。
   *
   * <p>本地服务商（Ollama / LM Studio）不需要密钥，因此判据是「有 baseUrl 且有主模型」，
   * 密钥只作为额外提示——判据必须与真正发请求时一致，否则界面显示可用、一发就失败。
   */
  public boolean isUsable() {
    return !baseUrl.isEmpty() && !getMainModel().isEmpty();
  }

  /** 该配置是否还需要用户补密钥（有 baseUrl 但没有任何可用 key）。 */
  public boolean needsApiKey() {
    return !baseUrl.isEmpty() && getApiKey().isEmpty();
  }

  /**
   * 替换当前主 key 的值。
   *
   * <p><b>多 key 语义</b>：只改 activeKeyId 指向的那条（或第一条启用的 key）；
   * 其余 key 原样保留。没有 key 时按旧行为生成一条 legacy key。
   */
  public ProviderConfig withApiKey(String newApiKey) {
    String value = safe(newApiKey);
    if (apiKeys.isEmpty()) {
      if (value.isEmpty()) {
        return this;
      }
      return new ProviderConfig(
          id, label, protocolType, baseUrl,
          Collections.singletonList(new ProviderKey(ProviderKey.LEGACY_ID, value, "", true)),
          ProviderKey.LEGACY_ID, keyRotationEnabled, rotationStatusCodes,
          userAgent, extraHeaders, slotModels);
    }

    List<ProviderKey> updated = new ArrayList<>(apiKeys);
    int index = indexOfKey(activeKeyId);
    if (index < 0) {
      index = firstUsableIndex();
    }
    if (index < 0) {
      index = 0;
    }
    ProviderKey current = updated.get(index);
    updated.set(index, current.withValue(value));
    String nextActive = activeKeyId.isEmpty() ? updated.get(index).getId() : activeKeyId;
    return new ProviderConfig(
        id, label, protocolType, baseUrl, updated, nextActive, keyRotationEnabled,
        rotationStatusCodes, userAgent, extraHeaders, slotModels);
  }

  /** 整体替换 key 列表与主 key（UI 保存多 key 弹窗时使用）。 */
  public ProviderConfig withApiKeys(List<ProviderKey> newKeys, String newActiveKeyId) {
    return new ProviderConfig(
        id, label, protocolType, baseUrl, newKeys, newActiveKeyId, keyRotationEnabled,
        rotationStatusCodes, userAgent, extraHeaders, slotModels);
  }

  /** 仅切换主 key。 */
  public ProviderConfig withActiveKeyId(String newActiveKeyId) {
    return new ProviderConfig(
        id, label, protocolType, baseUrl, apiKeys, newActiveKeyId, keyRotationEnabled,
        rotationStatusCodes, userAgent, extraHeaders, slotModels);
  }

  /** 设置自动轮换开关与状态码（策略保持不变）。 */
  public ProviderConfig withKeyRotation(boolean enabled, List<Integer> statusCodes) {
    return new ProviderConfig(
        id, label, protocolType, baseUrl, apiKeys, activeKeyId, enabled, statusCodes,
        rotationStrategy, userAgent, extraHeaders, slotModels);
  }

  /** 设置自动轮换开关、状态码与策略。 */
  public ProviderConfig withKeyRotation(
      boolean enabled, List<Integer> statusCodes, String strategy) {
    return new ProviderConfig(
        id, label, protocolType, baseUrl, apiKeys, activeKeyId, enabled, statusCodes,
        strategy, userAgent, extraHeaders, slotModels);
  }

  private int indexOfKey(String keyId) {
    if (keyId == null || keyId.isEmpty()) {
      return -1;
    }
    for (int i = 0; i < apiKeys.size(); i++) {
      if (apiKeys.get(i).getId().equals(keyId)) {
        return i;
      }
    }
    return -1;
  }

  private int firstUsableIndex() {
    for (int i = 0; i < apiKeys.size(); i++) {
      if (apiKeys.get(i).isUsable()) {
        return i;
      }
    }
    return -1;
  }

  // ---- 序列化 ----

  public JSONObject toJson() throws JSONException {
    JSONObject json = new JSONObject();
    json.put("id", id);
    json.put("label", label);
    json.put("protocol", protocolType.name());
    json.put("baseUrl", baseUrl);
    // 兼容镜像：旧版本应用只认识 apiKey，用它至少能继续用主 key。
    json.put("apiKey", getApiKey());
    if (!apiKeys.isEmpty()) {
      JSONArray keys = new JSONArray();
      for (ProviderKey key : apiKeys) {
        keys.put(key.toJson());
      }
      json.put("keys", keys);
      if (!activeKeyId.isEmpty()) {
        json.put("activeKeyId", activeKeyId);
      }
    }
    if (keyRotationEnabled) {
      json.put("keyRotationEnabled", true);
    }
    if (!rotationStatusCodes.equals(DEFAULT_ROTATION_STATUS_CODES)) {
      JSONArray codes = new JSONArray();
      for (Integer code : rotationStatusCodes) {
        codes.put(code);
      }
      json.put("rotationStatusCodes", codes);
    }
    if (!ROTATION_STRATEGY_STICKY.equals(rotationStrategy)) {
      json.put("rotationStrategy", rotationStrategy);
    }
    JSONArray models = new JSONArray();
    for (String model : slotModels) {
      models.put(model);
    }
    json.put("slots", models);
    if (!userAgent.isEmpty()) {
      json.put("userAgent", userAgent);
    }
    if (!extraHeaders.isEmpty()) {
      json.put("extraHeaders", extraHeaders);
    }
    return json;
  }

  /**
   * 反序列化。
   *
   * <p>字段缺失一律按空串处理而不是抛异常：配置文件可能来自旧版本，缺字段时应当
   * 退化成「该项未配置」并让用户补，而不是让整个服务商列表加载失败。
   *
   * <p><b>旧配置迁移</b>：没有 {@code keys} 数组时，把旧 {@code apiKey} 合成一条
   * {@code legacy} key；有 {@code keys} 时以数组为准（{@code apiKey} 只是镜像）。
   */
  public static ProviderConfig fromJson(JSONObject json) {
    String id = json.optString("id", "");
    String label = json.optString("label", id);
    ModelProtocolType protocol =
        ModelProtocolType.fromStorage(json.optString("protocol", ""));
    String baseUrl = json.optString("baseUrl", "");

    List<ProviderKey> keys = new ArrayList<>();
    JSONArray keyArray = json.optJSONArray("keys");
    if (keyArray != null) {
      for (int i = 0; i < keyArray.length(); i++) {
        JSONObject object = keyArray.optJSONObject(i);
        if (object != null) {
          keys.add(ProviderKey.fromJson(object));
        }
      }
    }
    if (keys.isEmpty()) {
      String legacyApiKey = json.optString("apiKey", "");
      if (!legacyApiKey.trim().isEmpty()) {
        keys.add(new ProviderKey(ProviderKey.LEGACY_ID, legacyApiKey, "", true));
      }
    }

    List<Integer> codes = new ArrayList<>();
    JSONArray codeArray = json.optJSONArray("rotationStatusCodes");
    if (codeArray != null) {
      for (int i = 0; i < codeArray.length(); i++) {
        codes.add(codeArray.optInt(i, -1));
      }
    }

    JSONArray array = json.optJSONArray("slots");
    String[] slots = new String[SLOT_ORDER.size()];
    for (int i = 0; i < slots.length; i++) {
      slots[i] = array == null ? "" : array.optString(i, "");
    }
    String userAgent = json.optString("userAgent", "");
    String extraHeaders = json.optString("extraHeaders", "");
    return new ProviderConfig(
        id,
        label,
        protocol,
        baseUrl,
        keys,
        json.optString("activeKeyId", ""),
        json.optBoolean("keyRotationEnabled", false),
        codes,
        json.optString("rotationStrategy", ROTATION_STRATEGY_STICKY),
        userAgent,
        extraHeaders,
        slots);
  }
}
