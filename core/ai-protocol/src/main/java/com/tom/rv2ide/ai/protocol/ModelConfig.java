/*
 * This file is part of AndroidCodeStudio.
 *
 * Ported from LineCode Pro (https://github.com/LangLang03/LineCodePro),
 * licensed under the GNU General Public License v3.0 or later.
 * Modifications for AndroidCodeStudio are licensed under the same terms.
 *
 * This program is free software: you can redistribute it and/or modify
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
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ai.protocol;

import com.tom.rv2ide.ai.tool.api.Strings;
import org.json.JSONException;
import org.json.JSONObject;

public final class ModelConfig {
    /**
     * 单次对话的工具调用次数上限默认值；{@code <= 0} 表示不限制。
     *
     * <p><b>默认不限</b>：真实排查/重构任务经常超过几百次调用，固定次数上限会在
     * 任务中途硬停，用户只能重新发起并重复已完成的工作。额度约束由用户手动停止
     * 与可选的总时长预算承担。
     */
    public static final int DEFAULT_TOOL_CALL_LIMIT = 0;
    public static final int UNLIMITED_TOOL_CALLS = -1;
    public static final boolean DEFAULT_COMPRESSION_MODEL_AUTO = true;
    /** contextSize 字段未设置时的哨兵值，表示沿用旧 {@code {id}[{大小}]} 后缀解析或默认值。 */
    public static final int CONTEXT_SIZE_UNSET = 0;
    /** 服务商分组槽位角色（cc-haha 语义：一个服务商 4 个模型槽位）。 */
    public static final String SLOT_MAIN = "main";
    public static final String SLOT_HAIKU = "haiku";
    public static final String SLOT_SONNET = "sonnet";
    public static final String SLOT_OPUS = "opus";
    public static final String MANAGED_LOCAL_HOST = "127.0.0.1";
    public static final int MANAGED_LOCAL_PORT = 38080;
    public static final String MANAGED_LOCAL_BASE_URL =
            "http://" + MANAGED_LOCAL_HOST + ":" + MANAGED_LOCAL_PORT + "/v1";
    private static final int MANAGED_LOCAL_OUTPUT_TOKENS = 512;

    private final String id;
    private final String name;
    private final ModelProtocolType protocolType;
    private final String providerLabel;
    private final String baseUrl;
    private final String apiKey;
    private final String modelId;
    private final int toolCallLimit;
    private final boolean compressionModelEnabled;
    private final boolean compressionModelAuto;
    private final String compressionModelId;
    private final int contextSize;
    private final String groupId;
    private final String slotRole;
    /** 出站 User-Agent；空串表示用运行时默认。 */
    private final String userAgent;
    /** 额外出站请求头（键值），随模型请求一起发送；空表表示无。 */
    private final java.util.Map<String, String> extraHeaders;
    private final java.util.function.BooleanSupplier managedLease;
    private final boolean managedProjectRead;
    /** Edge0 等没有 llama.cpp input_tokens 端点的运行时由服务端校验上下文。 */
    private final boolean managedTokenBudget;

    /**
     * 显式带上 contextSize 的构造函数。新代码请优先使用 {@link Builder}。
     *
     * @param contextSize 上下文窗口 tokens 数；传 {@link #CONTEXT_SIZE_UNSET} 表示未设置，
     *                    解析时会回退到旧的 {@code modelId[大小]} 后缀或默认值，保证向后兼容。
     */
    public ModelConfig(
            String id,
            String name,
            ModelProtocolType protocolType,
            String providerLabel,
            String baseUrl,
            String apiKey,
            String modelId,
            int toolCallLimit,
            boolean compressionModelEnabled,
            boolean compressionModelAuto,
            String compressionModelId,
            int contextSize
    ) {
        this(id, name, protocolType, providerLabel, baseUrl, apiKey, modelId, toolCallLimit,
                compressionModelEnabled, compressionModelAuto, compressionModelId, contextSize, "", "");
    }

    public ModelConfig(
            String id,
            String name,
            ModelProtocolType protocolType,
            String providerLabel,
            String baseUrl,
            String apiKey,
            String modelId,
            int toolCallLimit,
            boolean compressionModelEnabled,
            boolean compressionModelAuto,
            String compressionModelId,
            int contextSize,
            String groupId,
            String slotRole
    ) {
        this(id, name, protocolType, providerLabel, baseUrl, apiKey, modelId, toolCallLimit,
                compressionModelEnabled, compressionModelAuto, compressionModelId, contextSize,
                groupId, slotRole, "", java.util.Collections.emptyMap());
    }

    public ModelConfig(
            String id,
            String name,
            ModelProtocolType protocolType,
            String providerLabel,
            String baseUrl,
            String apiKey,
            String modelId,
            int toolCallLimit,
            boolean compressionModelEnabled,
            boolean compressionModelAuto,
            String compressionModelId,
            int contextSize,
            String groupId,
            String slotRole,
            String userAgent,
            java.util.Map<String, String> extraHeaders
    ) {
        this(id, name, protocolType, providerLabel, baseUrl, apiKey, modelId, toolCallLimit,
                compressionModelEnabled, compressionModelAuto, compressionModelId, contextSize,
                groupId, slotRole, userAgent, extraHeaders, null, false, true);
    }

    private ModelConfig(
            String id, String name, ModelProtocolType protocolType, String providerLabel,
            String baseUrl, String apiKey, String modelId, int toolCallLimit,
            boolean compressionModelEnabled, boolean compressionModelAuto, String compressionModelId,
            int contextSize, String groupId, String slotRole, String userAgent,
            java.util.Map<String, String> extraHeaders, java.util.function.BooleanSupplier managedLease,
            boolean managedProjectRead, boolean managedTokenBudget
    ) {
        this.managedLease = managedLease;
        this.managedProjectRead = managedProjectRead;
        this.managedTokenBudget = managedTokenBudget;
        this.id = Strings.nullToEmpty(id);
        this.name = Strings.nullToEmpty(name);
        this.protocolType = protocolType == null ? ModelProtocolType.OPENAI_COMPATIBLE : protocolType;
        this.providerLabel = providerLabel == null ? this.protocolType.getLabel() : providerLabel;
        this.baseUrl = Strings.nullToEmpty(baseUrl);
        this.apiKey = Strings.nullToEmpty(apiKey);
        this.modelId = Strings.nullToEmpty(modelId);
        this.toolCallLimit = normalizeToolCallLimit(toolCallLimit);
        this.compressionModelEnabled = compressionModelEnabled && this.protocolType.supportsDedicatedCompression();
        this.compressionModelAuto = compressionModelAuto;
        this.compressionModelId = Strings.nullToEmpty(compressionModelId).trim();
        this.contextSize = contextSize < 0 ? CONTEXT_SIZE_UNSET : contextSize;
        this.groupId = Strings.nullToEmpty(groupId);
        this.slotRole = Strings.nullToEmpty(slotRole);
        this.userAgent = Strings.nullToEmpty(userAgent).trim();
        this.extraHeaders = immutableHeaders(extraHeaders);
    }

    private static java.util.Map<String, String> immutableHeaders(java.util.Map<String, String> in) {
        if (in == null || in.isEmpty()) {
            return java.util.Collections.emptyMap();
        }
        return java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(in));
    }

    private ModelConfig(Builder builder) {
        this(builder.id, builder.name, builder.protocolType, builder.providerLabel,
                builder.baseUrl, builder.apiKey, builder.modelId, builder.toolCallLimit,
                builder.compressionModelEnabled, builder.compressionModelAuto, builder.compressionModelId,
                builder.contextSize, builder.groupId, builder.slotRole, builder.userAgent, builder.extraHeaders);
    }

    /** 仅由当前就绪代次构造；不能从服务商配置反序列化得到。 */
    public static ModelConfig managedLocal(String id, String name, String label, String key,
                                           String alias, int contextSize, boolean allowProjectRead,
                                           java.util.function.BooleanSupplier lease) {
        return managedLocal(id, name, label, key, alias, contextSize, allowProjectRead, lease, true);
    }

    /** checkTokenBudget=false 用于没有 llama.cpp input_tokens 端点、由服务端校验上下文的运行时。 */
    public static ModelConfig managedLocal(String id, String name, String label, String key,
                                           String alias, int contextSize, boolean allowProjectRead,
                                           java.util.function.BooleanSupplier lease, boolean checkTokenBudget) {
        if (key == null || key.isEmpty() || contextSize <= MANAGED_LOCAL_OUTPUT_TOKENS || lease == null) {
            throw new IllegalArgumentException("内置模型缺少运行凭据或上下文配置");
        }
        return new ModelConfig(id, name, ModelProtocolType.OPENAI_COMPATIBLE, label,
                MANAGED_LOCAL_BASE_URL, key, alias, 4, false, true, "", contextSize,
                "", "", "", java.util.Collections.emptyMap(), lease, allowProjectRead, checkTokenBudget);
    }

    public boolean isManagedLocal() {
        return managedLease != null;
    }

    public boolean hasManagedTokenBudget() {
        return managedTokenBudget;
    }

    public boolean isManagedLocalReady() {
        return managedLease != null && managedLease.getAsBoolean();
    }

    public boolean allowsManagedProjectRead() {
        return managedProjectRead;
    }

    /** 0 表示沿用服务商默认值，不发送 max_tokens。 */
    public int getMaxOutputTokens() {
        return isManagedLocal() ? MANAGED_LOCAL_OUTPUT_TOKENS : 0;
    }

    public static Builder builder(String id, String name, ModelProtocolType protocolType,
                                   String providerLabel, String baseUrl, String apiKey, String modelId) {
        return new Builder(id, name, protocolType, providerLabel, baseUrl, apiKey, modelId);
    }

    public static final class Builder {
        private final String id;
        private final String name;
        private final ModelProtocolType protocolType;
        private String providerLabel;
        private final String baseUrl;
        private final String apiKey;
        private final String modelId;
        private int toolCallLimit = DEFAULT_TOOL_CALL_LIMIT;
        private boolean compressionModelEnabled = false;
        private boolean compressionModelAuto = DEFAULT_COMPRESSION_MODEL_AUTO;
        private String compressionModelId = "";
        private int contextSize = CONTEXT_SIZE_UNSET;
        private String groupId = "";
        private String slotRole = "";
        private String userAgent = "";
        private java.util.Map<String, String> extraHeaders = java.util.Collections.emptyMap();

        /** 出站 User-Agent（可选）；空串用运行时默认。 */
        public Builder userAgent(String nextUserAgent) {
            this.userAgent = nextUserAgent == null ? "" : nextUserAgent;
            return this;
        }

        /** 额外出站请求头（可选）。 */
        public Builder extraHeaders(java.util.Map<String, String> nextExtraHeaders) {
            this.extraHeaders = nextExtraHeaders;
            return this;
        }

        private Builder(String id, String name, ModelProtocolType protocolType,
                        String providerLabel, String baseUrl, String apiKey, String modelId) {
            this.id = id;
            this.name = name;
            this.protocolType = protocolType;
            this.providerLabel = providerLabel;
            this.baseUrl = baseUrl;
            this.apiKey = apiKey;
            this.modelId = modelId;
        }

        public Builder providerLabel(String providerLabel) {
            this.providerLabel = providerLabel;
            return this;
        }

        public Builder toolCallLimit(int toolCallLimit) {
            this.toolCallLimit = toolCallLimit;
            return this;
        }

        public Builder compressionModelEnabled(boolean compressionModelEnabled) {
            this.compressionModelEnabled = compressionModelEnabled;
            return this;
        }

        public Builder compressionModelAuto(boolean compressionModelAuto) {
            this.compressionModelAuto = compressionModelAuto;
            return this;
        }

        public Builder compressionModelId(String compressionModelId) {
            this.compressionModelId = compressionModelId;
            return this;
        }

        public Builder contextSize(int contextSize) {
            this.contextSize = contextSize;
            return this;
        }

        public Builder groupId(String groupId) {
            this.groupId = groupId;
            return this;
        }

        public Builder slotRole(String slotRole) {
            this.slotRole = slotRole;
            return this;
        }

        public ModelConfig build() {
            return new ModelConfig(this);
        }
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public ModelProtocolType getProtocolType() {
        return protocolType;
    }

    public String getProviderLabel() {
        return providerLabel;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public String getApiKey() {
        return apiKey;
    }

    public String getModelId() {
        return modelId;
    }

    public int getToolCallLimit() {
        return toolCallLimit;
    }

    public boolean isCompressionModelEnabled() {
        return compressionModelEnabled;
    }

    public boolean isCompressionModelAuto() {
        return compressionModelAuto;
    }

    public String getCompressionModelId() {
        return compressionModelId;
    }

    /**
     * 显式配置的上下文窗口大小（tokens）。返回 {@link #CONTEXT_SIZE_UNSET} 表示未设置，
     * 此时调用方应回退到 {@link ModelContextParser#parse(String)} 解析旧 modelId 后缀。
     */
    public int getContextSize() {
        return contextSize;
    }

    /** 服务商分组 id；空串表示独立的单模型配置（旧数据）。 */
    public String getGroupId() {
        return groupId;
    }

    /** 槽位角色（main/haiku/sonnet/opus）；空串按 main 处理。 */
    public String getSlotRole() {
        return slotRole;
    }

    public String getEffectiveSlotRole() {
        return slotRole.length() == 0 ? SLOT_MAIN : slotRole;
    }

    public String getEffectiveCompressionModelId() {
        if (!compressionModelEnabled || compressionModelAuto || compressionModelId.length() == 0) {
            return modelId;
        }
        return compressionModelId;
    }

    /** 出站 User-Agent；空串表示用运行时默认。 */
    public String getUserAgent() {
        return userAgent;
    }

    /** 额外出站请求头；空表表示无。 */
    public java.util.Map<String, String> getExtraHeaders() {
        return extraHeaders;
    }

    public ModelConfig withId(String nextId) {
        return new ModelConfig(nextId, name, protocolType, providerLabel, baseUrl, apiKey, modelId, toolCallLimit,
                compressionModelEnabled, compressionModelAuto, compressionModelId, contextSize, groupId, slotRole,
                userAgent, extraHeaders, managedLease, managedProjectRead, managedTokenBudget);
    }

    public ModelConfig withModelId(String nextModelId) {
        return new ModelConfig(id, name, protocolType, providerLabel, baseUrl, apiKey, nextModelId, toolCallLimit,
                compressionModelEnabled, compressionModelAuto, compressionModelId, contextSize, groupId, slotRole,
                userAgent, extraHeaders, managedLease, managedProjectRead, managedTokenBudget);
    }

    /** 返回一个更新了 contextSize 的副本。 */
    public ModelConfig withContextSize(int nextContextSize) {
        return new ModelConfig(id, name, protocolType, providerLabel, baseUrl, apiKey, modelId, toolCallLimit,
                compressionModelEnabled, compressionModelAuto, compressionModelId, nextContextSize, groupId, slotRole,
                userAgent, extraHeaders, managedLease, managedProjectRead, managedTokenBudget);
    }

    public ModelConfig withGroup(String nextGroupId, String nextSlotRole) {
        return new ModelConfig(id, name, protocolType, providerLabel, baseUrl, apiKey, modelId, toolCallLimit,
                compressionModelEnabled, compressionModelAuto, compressionModelId, contextSize,
                nextGroupId, nextSlotRole, userAgent, extraHeaders, managedLease, managedProjectRead, managedTokenBudget);
    }

    public JSONObject toJson() throws JSONException {
        if (isManagedLocal()) throw new IllegalStateException("不能持久化内置模型运行配置");
        JSONObject object = new JSONObject();
        object.put("id", id);
        object.put("name", name);
        object.put("protocolType", protocolType.name());
        object.put("providerLabel", providerLabel);
        object.put("baseUrl", baseUrl);
        object.put("apiKey", apiKey);
        object.put("modelId", modelId);
        object.put("toolCallLimit", toolCallLimit);
        object.put("compressionModelEnabled", compressionModelEnabled);
        object.put("compressionModelAuto", compressionModelAuto);
        object.put("compressionModelId", compressionModelId);
        object.put("contextSize", contextSize);
        object.put("groupId", groupId);
        object.put("slotRole", slotRole);
        if (!userAgent.isEmpty()) {
            object.put("userAgent", userAgent);
        }
        if (!extraHeaders.isEmpty()) {
            JSONObject headerJson = new JSONObject();
            for (java.util.Map.Entry<String, String> entry : extraHeaders.entrySet()) {
                headerJson.put(entry.getKey(), entry.getValue());
            }
            object.put("extraHeaders", headerJson);
        }
        return object;
    }

    public static ModelConfig fromJson(JSONObject object) {
        String protocolValue = object.optString("protocolType");
        if (protocolValue.length() == 0) {
            protocolValue = object.optString("provider");
        }
        String providerLabel = object.optString("providerLabel");
        if (providerLabel.length() == 0) {
            providerLabel = ModelProtocolType.fromStorage(protocolValue).getLabel();
        }
        String modelId = object.optString("modelId");
        JSONObject localModel = object.optJSONObject("localModel");
        if (modelId.length() == 0 && localModel != null) {
            modelId = localModel.optString("fileName", localModel.optString("localPath"));
        }
        int toolCallLimit = DEFAULT_TOOL_CALL_LIMIT;
        if (object.has("toolCallLimit")) {
            toolCallLimit = object.optInt("toolCallLimit", DEFAULT_TOOL_CALL_LIMIT);
        } else if (object.has("tool_call_limit")) {
            toolCallLimit = object.optInt("tool_call_limit", DEFAULT_TOOL_CALL_LIMIT);
        }
        boolean compressionModelEnabled = object.optBoolean(
                "compressionModelEnabled",
                object.optBoolean("compression_model_enabled", false)
        );
        boolean compressionModelAuto = object.optBoolean(
                "compressionModelAuto",
                object.optBoolean("compression_model_auto", DEFAULT_COMPRESSION_MODEL_AUTO)
        );
        String compressionModelId = object.optString("compressionModelId", object.optString("compression_model_id"));
        int contextSize = object.optInt("contextSize", object.optInt("context_size", CONTEXT_SIZE_UNSET));
        if (contextSize < 0) {
            contextSize = CONTEXT_SIZE_UNSET;
        }
        String userAgent = object.optString("userAgent", "");
        java.util.Map<String, String> extraHeaders = new java.util.LinkedHashMap<>();
        JSONObject headerJson = object.optJSONObject("extraHeaders");
        if (headerJson != null) {
            java.util.Iterator<String> keys = headerJson.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                extraHeaders.put(key, headerJson.optString(key, ""));
            }
        }
        return new ModelConfig(
                object.optString("id"),
                object.optString("name"),
                ModelProtocolType.fromStorage(protocolValue),
                providerLabel,
                object.optString("baseUrl"),
                object.optString("apiKey"),
                modelId,
                toolCallLimit,
                compressionModelEnabled,
                compressionModelAuto,
                compressionModelId,
                contextSize,
                object.optString("groupId", ""),
                object.optString("slotRole", ""),
                userAgent,
                extraHeaders
        );
    }

    public static int normalizeToolCallLimit(int limit) {
        if (limit == UNLIMITED_TOOL_CALLS) {
            return UNLIMITED_TOOL_CALLS;
        }
        return Math.max(0, limit);
    }
}
