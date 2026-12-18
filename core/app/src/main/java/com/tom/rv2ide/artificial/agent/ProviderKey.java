/*
 * This file is part of AndroidCodeStudio.
 *
 * AndroidCodeStudio is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidCodeStudio is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.artificial.agent;

import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * 服务商的一条 API key。
 *
 * <p><b>为什么是独立条目而不是纯字符串</b>：多 key 需要备注（区分工作号/备用号）、
 * 启用开关与稳定 id（主 key 的选中状态要跨保存/排序保持）。顺序由所属列表的
 * 数组顺序表达，不额外存 order 字段——避免两处状态不一致。
 *
 * <p>纯 Java + org.json，可在 JVM 单测。
 */
public final class ProviderKey {

  /** 旧版本单 key 迁移时使用的稳定 id。 */
  public static final String LEGACY_ID = "legacy";

  private final String id;
  private final String value;
  private final String label;
  private final boolean enabled;

  public ProviderKey(String id, String value, String label, boolean enabled) {
    String trimmedId = id == null ? "" : id.trim();
    this.id = trimmedId.isEmpty() ? createId() : trimmedId;
    this.value = value == null ? "" : value.trim();
    this.label = label == null ? "" : label.trim();
    this.enabled = enabled;
  }

  /** 新建一条 key（自动生成稳定 id）。 */
  public static ProviderKey create(String value, String label) {
    return new ProviderKey(createId(), value, label, true);
  }

  /** 生成新的稳定 id。 */
  public static String createId() {
    return "k-" + UUID.randomUUID().toString();
  }

  public String getId() {
    return id;
  }

  public String getValue() {
    return value;
  }

  public String getLabel() {
    return label;
  }

  public boolean isEnabled() {
    return enabled;
  }

  /** 是否可作为请求密钥：已启用且值非空。 */
  public boolean isUsable() {
    return enabled && !value.isEmpty();
  }

  public ProviderKey withValue(String newValue) {
    return new ProviderKey(id, newValue, label, enabled);
  }

  public ProviderKey withLabel(String newLabel) {
    return new ProviderKey(id, value, newLabel, enabled);
  }

  public ProviderKey withEnabled(boolean newEnabled) {
    return new ProviderKey(id, value, label, newEnabled);
  }

  public JSONObject toJson() throws JSONException {
    JSONObject json = new JSONObject();
    json.put("id", id);
    json.put("value", value);
    if (!label.isEmpty()) {
      json.put("label", label);
    }
    json.put("enabled", enabled);
    return json;
  }

  /**
   * 反序列化；字段缺失一律按空/启用处理而不是抛异常。
   *
   * <p>与 {@link ProviderConfig#fromJson} 的容错策略一致：配置来自旧版本或手工编辑
   * 出错时，不能让整个服务商列表加载失败。
   */
  public static ProviderKey fromJson(JSONObject json) {
    if (json == null) {
      return new ProviderKey("", "", "", true);
    }
    return new ProviderKey(
        json.optString("id", ""),
        json.optString("value", json.optString("key", "")),
        json.optString("label", ""),
        json.optBoolean("enabled", true));
  }
}
