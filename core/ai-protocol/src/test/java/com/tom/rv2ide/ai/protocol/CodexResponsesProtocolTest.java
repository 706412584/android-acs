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
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ai.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tom.rv2ide.ai.tool.api.ToolCall;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

/** Responses API 的请求构建与流式合并单元测试（上游 CodexResponsesProtocolTest 的核心场景）。 */
public final class CodexResponsesProtocolTest {

  @Test
  public void responsesInputBuilderFormatsFunctionCallHistory() throws Exception {
    ArrayList<ModelMessage> messages = new ArrayList<>();
    messages.add(new SystemModelMessage("system prompt"));
    messages.add(new UserModelMessage("read a file"));
    messages.add(
        new AssistantModelMessage(
            "",
            "",
            Collections.singletonList(
                new ToolCall("call_1", "file_read", "{\"file_path\":\"README.md\"}"))));
    messages.add(new ToolModelMessage("README content", "call_1", "file_read"));

    JSONArray input = ResponsesInputBuilder.inputJson(messages);

    assertEquals("system prompt", ResponsesInputBuilder.instructions(messages));
    assertEquals(3, input.length());
    assertEquals("message", input.getJSONObject(0).getString("type"));
    assertEquals("user", input.getJSONObject(0).getString("role"));
    assertEquals(
        "input_text",
        input.getJSONObject(0).getJSONArray("content").getJSONObject(0).getString("type"));
    assertEquals("function_call", input.getJSONObject(1).getString("type"));
    assertEquals("file_read", input.getJSONObject(1).getString("name"));
    assertEquals("call_1", input.getJSONObject(1).getString("call_id"));
    assertEquals("function_call_output", input.getJSONObject(2).getString("type"));
    assertEquals("call_1", input.getJSONObject(2).getString("call_id"));
    assertEquals("README content", input.getJSONObject(2).getString("output"));
  }

  @Test
  public void responsesInputBuilderFormatsVisionRawInput() throws Exception {
    ArrayList<ModelMessage> messages = new ArrayList<>();
    messages.add(
        new UserModelMessage(
            "fallback", ImageInputPayload.rawInputJson("描述图片", "image/png", "abc123")));

    JSONArray input = ResponsesInputBuilder.inputJson(messages);

    JSONObject message = input.getJSONObject(0);
    assertEquals("message", message.getString("type"));
    assertEquals("user", message.getString("role"));
    JSONArray content = message.getJSONArray("content");
    assertEquals("input_text", content.getJSONObject(0).getString("type"));
    assertEquals("描述图片", content.getJSONObject(0).getString("text"));
    assertEquals("input_image", content.getJSONObject(1).getString("type"));
  }

  @Test
  public void responsesEndpointHandlesBaseUrlVariants() {
    CodexRequestBuilder builder = new CodexRequestBuilder();
    // 常规：.../v1 → 追加 /responses
    assertEquals("https://api.example.com/v1/responses", builder.responsesEndpoint("https://api.example.com/v1"));
    // 尾斜杠
    assertEquals("https://api.example.com/v1/responses", builder.responsesEndpoint("https://api.example.com/v1/"));
    // 复用 chat/completions 结尾的配置：替换为 /responses
    assertEquals(
        "https://api.example.com/v1/responses",
        builder.responsesEndpoint("https://api.example.com/v1/chat/completions"));
    // 已含 /responses：原样
    assertEquals("https://api.example.com/v1/responses", builder.responsesEndpoint("https://api.example.com/v1/responses"));
  }

  @Test
  public void outputMergerUpsertsToolCallsAndDeduplicatesText() {
    CodexOutputMerger merger = new CodexOutputMerger();
    java.util.LinkedHashMap<String, CodexOutputMerger.ToolCallBuilder> builders =
        new java.util.LinkedHashMap<>();
    StringBuilder text = new StringBuilder();

    // 流式 delta 已累积 "hello "
    merger.appendFinalIfMissing(text, "hello ", false, null);
    // completed 事件整段重发 "hello world" → 只补 "world"
    merger.appendFinalIfMissing(text, "hello world", false, null);
    assertEquals("hello world", text.toString());

    JSONObject item =
        new JSONObject()
            .put("type", "function_call")
            .put("call_id", "call_9")
            .put("name", "shell_execute")
            .put("arguments", "{\"command\":\"ls\"}");
    merger.mergeOutputItem(item, text, new StringBuilder(), builders, new java.util.HashMap<>(), null);
    List<ToolCall> calls = merger.buildToolCalls(builders);
    assertEquals(1, calls.size());
    assertEquals("shell_execute", calls.get(0).getName());
    assertEquals("{\"command\":\"ls\"}", calls.get(0).getArguments());
    assertEquals("call_9", calls.get(0).getId());
  }

  @Test
  public void factoryCreatesCodexProtocol() {
    assertTrue(
        new ModelProtocolFactory().create(ModelProtocolType.CODEX_RESPONSES)
            instanceof CodexResponsesProtocol);
  }

  /** 用户配置的 UA / 额外请求头（含客户端身份模板）必须真正覆盖 Codex 协议默认头。 */
  @Test
  public void configuredHeadersOverrideCodexDefaultsOnTheWire() throws Exception {
    ProtocolStreamHarness harness =
        new ProtocolStreamHarness()
            .replay(200, "application/json", "{\"output_text\":\"ok\",\"output\":[]}");
    try {
      java.util.Map<String, String> extra = new java.util.LinkedHashMap<>();
      extra.put("User-Agent", "codex_cli_rs/0.174.0 (Windows 11; x86_64) xterm-256color");
      extra.put("X-Codex-Beta-Features", "remote_compaction_v2");
      extra.put("thread-id", "tid-1");
      ModelConfig config =
          ModelConfig.builder(
                  "t", "t", ModelProtocolType.CODEX_RESPONSES, "codex", harness.baseUrl(), "sk-k", "gpt-5")
              .extraHeaders(extra)
              .build();
      new CodexResponsesProtocol().complete(config, Collections.emptyList());
      ProtocolStreamHarness.CapturedRequest request = harness.lastRequest();
      assertNotNull(request);
      assertEquals(
          "codex_cli_rs/0.174.0 (Windows 11; x86_64) xterm-256color",
          request.header("User-Agent"));
      assertEquals("remote_compaction_v2", request.header("X-Codex-Beta-Features"));
      assertEquals("tid-1", request.header("thread-id"));
      assertEquals("Bearer sk-k", request.authorizationHeaders.get(0));
    } finally {
      harness.close();
    }
  }
}
