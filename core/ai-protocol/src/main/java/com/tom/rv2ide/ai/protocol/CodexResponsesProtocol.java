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

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

/**
 * OpenAI **Responses API** 协议实现（端点 {@code /v1/responses}）。
 *
 * <p>与 [OpenAiCompatibleProtocol]（{@code /chat/completions}）的差异：请求是
 * 扁平 {@code input} item 数组 + 顶层 {@code instructions}；流式事件是
 * {@code response.*} 类型化 SSE；工具调用走 {@code function_call} item 与
 * {@code function_call_output} 回填。支持 reasoning（effort + summary 流）、
 * 图片输入、原生工具调用与独立压缩（见 [OpenAiResponsesCompactionProtocol]）。
 *
 * <p>协议版本头/originator 沿用上游 Codex CLI 的取值——部分网关按 UA 放行
 * Responses 端点，改掉会 401/404。这只是 HTTP 头的兼容取值，不代表本协议
 * 是 Codex 专属：/v1/responses 是 OpenAI 的公开接口类型。
 */
public final class CodexResponsesProtocol extends AbstractHttpModelProtocol {

  private final CodexRequestBuilder requestBuilder = new CodexRequestBuilder();
  private final CodexOutputMerger outputMerger = new CodexOutputMerger();

  @Override
  public boolean supportsNativeTools(ModelConfig model) {
    return true;
  }

  @Override
  public boolean supportsDedicatedCompression() {
    return true;
  }

  @Override
  public boolean supportsImageGeneration() {
    return true;
  }

  static final String CODEX_PROTOCOL_VERSION = CodexRequestBuilder.CODEX_PROTOCOL_VERSION;
  static final String CODEX_ORIGINATOR = CodexRequestBuilder.CODEX_ORIGINATOR;

  @Override
  public ModelCompletionResponse complete(ModelConfig config, List<ModelMessage> messages)
      throws ModelCompletionException {
    String raw = "";
    try {
      JSONObject body = requestBuilder.buildCompleteBody(config, messages);
      HashMap<String, String> headers = requestBuilder.codexHeaders(config.getApiKey());
      // 用户配置的 UA / 额外请求头（含客户端身份模板）覆盖协议默认头。
      OutboundHeaders.apply(headers, config);
      raw = postJson(requestBuilder.responsesEndpoint(config.getBaseUrl()), body, headers);
      JSONObject response = new JSONObject(raw);
      StringBuilder text = new StringBuilder(response.optString("output_text"));
      StringBuilder reasoning = new StringBuilder();
      LinkedHashMap<String, CodexOutputMerger.ToolCallBuilder> toolCallBuilders =
          new LinkedHashMap<>();
      outputMerger.mergeOutputArray(
          response.optJSONArray("output"), text, reasoning, toolCallBuilders, new HashMap<>(), null);
      return new ModelCompletionResponse(
          text.toString(), reasoning.toString(), outputMerger.buildToolCalls(toolCallBuilders));
    } catch (ModelCompletionException e) {
      throw e;
    } catch (Exception e) {
      logParseError("parse_codex_complete", raw, e);
      throw new ModelCompletionException("Codex Responses protocol parse failed: " + e.getMessage(), e);
    }
  }

  @Override
  public ModelCompletionResponse stream(
      ModelConfig config,
      List<ModelMessage> messages,
      ModelStreamCallback callback,
      ModelCancellationToken cancellationToken,
      ModelRequestOptions options)
      throws ModelCompletionException {
    ModelRequestOptions requestOptions = options == null ? ModelRequestOptions.defaults() : options;
    JSONObject body;
    try {
      body = requestBuilder.buildRequestBody(config, messages, requestOptions);
    } catch (Exception e) {
      throw new ModelCompletionException("Codex request build failed: " + e.getMessage(), e);
    }
    HashMap<String, String> headers = requestBuilder.codexHeaders(config.getApiKey());
    // 用户配置的 UA / 额外请求头（含客户端身份模板）覆盖协议默认头。
    OutboundHeaders.apply(headers, config);

    StringBuilder text = new StringBuilder();
    StringBuilder reasoning = new StringBuilder();
    ReasoningSummaryStream reasoningSummaryStream = new ReasoningSummaryStream(reasoning, callback);
    LinkedHashMap<String, CodexOutputMerger.ToolCallBuilder> toolCallBuilders =
        new LinkedHashMap<>();
    HashMap<String, StringBuilder> customToolInputs = new HashMap<>();
    final int[] usageInputTokens = new int[1];
    final int[] usageOutputTokens = new int[1];
    // 部分内容保留（cc-haha commit buffer）：流中断时把已收到内容挂到异常上供编排层提交。
    AssistantCommitBuffer commitBuffer = new AssistantCommitBuffer();

    try {
      postJsonSse(
          requestBuilder.responsesEndpoint(config.getBaseUrl()),
          body,
          headers,
          cancellationToken,
          (eventType, data) -> {
            handleSseEvent(
                eventType,
                data,
                callback,
                text,
                reasoning,
                reasoningSummaryStream,
                toolCallBuilders,
                customToolInputs,
                usageInputTokens,
                usageOutputTokens,
                commitBuffer);
          });
      reasoningSummaryStream.flush();

      return new ModelCompletionResponse(
          text.toString(),
          reasoning.toString(),
          outputMerger.buildToolCalls(toolCallBuilders),
          usageInputTokens[0],
          usageOutputTokens[0]);
    } catch (ModelCompletionException e) {
      throw attachPartial(e, commitBuffer);
    } catch (Exception e) {
      throw attachPartial(
          new ModelCompletionException(
              "Codex Responses protocol stream parse failed: " + e.getMessage(), e),
          commitBuffer);
    }
  }

  /** 流中断且未越过工具边界时，把已收到内容挂到异常上供编排层提交。 */
  private static ModelCompletionException attachPartial(
      ModelCompletionException e, AssistantCommitBuffer buffer) {
    if (e.hasPartial() || buffer == null || !buffer.hasPartial()) {
      return e;
    }
    return e.withPartial(buffer.text(), buffer.reasoning(), buffer.crossedToolBoundary());
  }

  private void handleSseEvent(
      String eventType,
      String data,
      ModelStreamCallback callback,
      StringBuilder text,
      StringBuilder reasoning,
      ReasoningSummaryStream reasoningSummaryStream,
      LinkedHashMap<String, CodexOutputMerger.ToolCallBuilder> toolCallBuilders,
      HashMap<String, StringBuilder> customToolInputs,
      int[] usageInputTokens,
      int[] usageOutputTokens,
      AssistantCommitBuffer commitBuffer)
      throws Exception {
    if ("[DONE]".equals(data.trim())) {
      return;
    }
    JSONObject event = new JSONObject(data);
    if (event.has("error")) {
      throw new ModelCompletionException("Codex stream error: " + event.opt("error"));
    }
    String type = event.optString("type");
    if (type.length() == 0) {
      type = eventType == null ? "" : eventType;
    }

    if ("response.custom_tool_call_input.delta".equals(type) && event.has("delta")) {
      appendCustomToolInput(customToolInputs, event.optString("item_id"), event.optString("delta"));
      appendCustomToolInput(customToolInputs, event.optString("call_id"), event.optString("delta"));
      return;
    }

    if ("response.function_call_arguments.delta".equals(type) && event.has("delta")) {
      commitBuffer.markToolUseStarted();
      appendFunctionArgumentsDelta(toolCallBuilders, event, event.optString("delta"));
      return;
    }

    if ("response.output_item.added".equals(type)) {
      JSONObject item = event.optJSONObject("item");
      String itemType = item == null ? "" : item.optString("type");
      if ("function_call".equals(itemType)
          || "custom_tool_call".equals(itemType)
          || "local_shell_call".equals(itemType)) {
        commitBuffer.markToolUseStarted();
      }
    }

    if ("response.output_text.delta".equals(type) && event.has("delta")) {
      String delta = event.optString("delta");
      text.append(delta);
      commitBuffer.appendText(delta);
      if (callback != null) {
        callback.onTextDelta(delta);
      }
      return;
    }

    if ("response.output_text.done".equals(type)) {
      outputMerger.appendFinalIfMissing(
          text, event.optString("text", event.optString("delta")), false, callback);
      return;
    }

    if ("response.reasoning_summary_text.delta".equals(type) && event.has("delta")) {
      String delta = event.optString("delta");
      reasoningSummaryStream.append(delta);
      commitBuffer.appendReasoning(delta);
      return;
    }

    if ("response.reasoning_text.delta".equals(type) && event.has("delta")) {
      reasoningSummaryStream.flush();
      String delta = event.optString("delta");
      reasoning.append(delta);
      commitBuffer.appendReasoning(delta);
      if (callback != null) {
        callback.onReasoningDelta(delta);
      }
      return;
    }

    if ("response.reasoning_summary_part.added".equals(type)) {
      reasoningSummaryStream.startPart();
      return;
    }

    if ("response.completed".equals(type)
        || "response.output_item.added".equals(type)
        || "response.output_item.done".equals(type)) {
      reasoningSummaryStream.flush();
    }

    handleCompleted(
        type,
        event,
        callback,
        text,
        reasoning,
        toolCallBuilders,
        customToolInputs,
        usageInputTokens,
        usageOutputTokens);
  }

  private void handleCompleted(
      String type,
      JSONObject event,
      ModelStreamCallback callback,
      StringBuilder text,
      StringBuilder reasoning,
      LinkedHashMap<String, CodexOutputMerger.ToolCallBuilder> toolCallBuilders,
      HashMap<String, StringBuilder> customToolInputs,
      int[] usageInputTokens,
      int[] usageOutputTokens)
      throws Exception {
    if ("response.completed".equals(type)) {
      JSONObject response = event.optJSONObject("response");
      if (response != null) {
        outputMerger.mergeOutputArray(
            response.optJSONArray("output"), text, reasoning, toolCallBuilders, customToolInputs, callback);
        JSONObject usage = response.optJSONObject("usage");
        if (usage != null) {
          usageInputTokens[0] = Math.max(usageInputTokens[0], usage.optInt("input_tokens", 0));
          usageOutputTokens[0] = Math.max(usageOutputTokens[0], usage.optInt("output_tokens", 0));
        }
      }
      throw new SseStreamCompleteException();
    } else if ("response.output_item.done".equals(type) && event.has("response")) {
      JSONObject response = event.optJSONObject("response");
      if (response != null) {
        outputMerger.mergeOutputArray(
            response.optJSONArray("output"), text, reasoning, toolCallBuilders, customToolInputs, callback);
      }
    } else if (("response.output_item.added".equals(type) || "response.output_item.done".equals(type))
        && event.has("item")) {
      outputMerger.mergeOutputItem(
          event.optJSONObject("item"), text, reasoning, toolCallBuilders, customToolInputs, callback);
    } else if ("response.failed".equals(type)) {
      throw new ModelCompletionException("Codex response.failed: " + event.toString());
    } else if ("response.incomplete".equals(type)) {
      JSONObject response = event.optJSONObject("response");
      JSONObject details =
          response == null ? null : response.optJSONObject("incomplete_details");
      String reason = details == null ? "unknown" : details.optString("reason", "unknown");
      throw new ModelCompletionException("Codex response.incomplete: " + reason);
    }
  }

  static String codexUserAgent() {
    return CodexRequestBuilder.codexUserAgent();
  }

  private void appendCustomToolInput(
      Map<String, StringBuilder> customToolInputs, String id, String delta) {
    if (id == null || id.length() == 0 || delta == null || delta.length() == 0) {
      return;
    }
    StringBuilder builder = customToolInputs.get(id);
    if (builder == null) {
      builder = new StringBuilder();
      customToolInputs.put(id, builder);
    }
    builder.append(delta);
  }

  private void appendFunctionArgumentsDelta(
      LinkedHashMap<String, CodexOutputMerger.ToolCallBuilder> toolCallBuilders,
      JSONObject event,
      String delta) {
    if (delta == null || delta.length() == 0) {
      return;
    }
    String callId = event.optString("call_id");
    if (callId.length() == 0) {
      callId = event.optString("item_id", event.optString("output_index"));
    }
    if (callId.length() == 0) {
      callId = "call_" + toolCallBuilders.size();
    }
    CodexOutputMerger.ToolCallBuilder builder = toolCallBuilders.get(callId);
    if (builder == null) {
      builder = new CodexOutputMerger.ToolCallBuilder(callId);
      toolCallBuilders.put(callId, builder);
    }
    builder.arguments.append(delta);
  }

  /**
   * reasoning summary 的分段拼接：summary 按段下发，段间以 " | " 分隔并去段间首尾空白，
   * 避免把分段的换行噪音原样倒进推理展示。
   */
  private static final class ReasoningSummaryStream {
    private final StringBuilder target;
    private final ModelStreamCallback callback;
    private final StringBuilder pendingWhitespace = new StringBuilder();
    private boolean hasContent;
    private boolean separatorPending;

    ReasoningSummaryStream(StringBuilder target, ModelStreamCallback callback) {
      this.target = target;
      this.callback = callback;
    }

    void startPart() {
      if (!hasContent) {
        return;
      }
      pendingWhitespace.setLength(0);
      separatorPending = true;
    }

    void append(String delta) {
      if (delta == null || delta.length() == 0) {
        return;
      }
      int start = 0;
      if (separatorPending) {
        while (start < delta.length() && Character.isWhitespace(delta.charAt(start))) {
          start++;
        }
        if (start == delta.length()) {
          return;
        }
        pendingWhitespace.setLength(0);
        emit(" | ");
        separatorPending = false;
      }

      int end = delta.length();
      while (end > start && Character.isWhitespace(delta.charAt(end - 1))) {
        end--;
      }
      if (end == start) {
        pendingWhitespace.append(delta, start, delta.length());
        return;
      }
      if (pendingWhitespace.length() > 0) {
        emit(pendingWhitespace.toString());
        pendingWhitespace.setLength(0);
      }
      emit(delta.substring(start, end));
      pendingWhitespace.append(delta, end, delta.length());
      hasContent = true;
    }

    void flush() {
      if (!separatorPending && pendingWhitespace.length() > 0) {
        emit(pendingWhitespace.toString());
      }
      pendingWhitespace.setLength(0);
      separatorPending = false;
    }

    private void emit(String delta) {
      target.append(delta);
      if (callback != null) {
        callback.onReasoningDelta(delta);
      }
    }
  }
}
