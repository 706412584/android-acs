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

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 按协议类型创建协议实现。
 *
 * <p><b>与上游的差异</b>：LineCode Pro 还注册了 {@code LocalGgufProtocol}（端侧
 * GGUF 运行时），本移植未搬。{@code CodexResponsesProtocol}（OpenAI Responses
 * API，{@code /v1/responses}）已从上游移植——只开 Responses 端点的网关（Codex
 * 系服务商）走它。未注册的类型回退到 OpenAI 兼容协议——那是最通用的形态。
 */
public final class ModelProtocolFactory {

    /** 插件后端协议解析器：返回非 null 时优先于内置协议（09 阶段 1）。 */
    public interface Resolver {
        ModelProtocol resolve(ModelConfig config);
    }

    private static volatile Resolver pluginResolver;

    /** 由 app 层装配插件后端解析器；传 null 清除。 */
    public static void setPluginResolver(Resolver resolver) {
        pluginResolver = resolver;
    }

    private final Map<ModelProtocolType, Supplier<ModelProtocol>> registry = new HashMap<>();

    public ModelProtocolFactory() {
        register(ModelProtocolType.ANTHROPIC_MESSAGES, AnthropicMessagesProtocol::new);
        register(ModelProtocolType.OPENAI_COMPATIBLE, OpenAiCompatibleProtocol::new);
        register(ModelProtocolType.CODEX_RESPONSES, CodexResponsesProtocol::new);
    }

    public void register(ModelProtocolType type, Supplier<ModelProtocol> supplier) {
        if (type == null || supplier == null) {
            return;
        }
        registry.put(type, supplier);
    }

    public ModelProtocol create(ModelProtocolType type) {
        Supplier<ModelProtocol> supplier = registry.get(type);
        if (supplier != null) {
            return supplier.get();
        }
        return new OpenAiCompatibleProtocol();
    }

    /**
     * 带配置的创建入口：插件后端配置（`plugin:` 前缀）交给已安装的解析器，
     * 其余回退到按协议类型创建的内置协议。
     */
    public ModelProtocol create(ModelProtocolType type, ModelConfig config) {
        Resolver resolver = pluginResolver;
        if (resolver != null && config != null) {
            try {
                ModelProtocol plugin = resolver.resolve(config);
                if (plugin != null) {
                    return plugin;
                }
            } catch (RuntimeException ignored) {
                // 插件解析失败回退内置协议，避免阻断普通对话。
            }
        }
        return create(type);
    }
}
