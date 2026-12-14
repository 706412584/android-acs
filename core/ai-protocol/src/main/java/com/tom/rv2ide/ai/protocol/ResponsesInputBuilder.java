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

import com.tom.rv2ide.ai.tool.api.ToolCall;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * OpenAI Responses API 的 {@code input} 数组构建。
 *
 * <p>Responses API 不用 chat 的 {@code messages}（role + content），而是**扁平 item
 * 数组**：user/assistant 消息、function_call、function_call_output 都是同层的
 * {@code type} 化条目——模型看到的对话顺序就是数组顺序。system 消息不进数组，走
 * 顶层的 {@code instructions} 字段（[instructions]）。
 */
final class ResponsesInputBuilder {
  private ResponsesInputBuilder() {}

  static JSONArray inputJson(List<ModelMessage> messages) throws Exception {
    JSONArray array = new JSONArray();
    for (ModelMessage message : messages) {
      if (appendRawInputItem(array, message.getRawInputJson())) {
        continue;
      }
      String role = message.getRole();
      if ("system".equals(role)) {
        continue;
      }
      if ("user".equals(role)) {
        appendMessage(array, "user", "input_text", message.getContent());
      } else if ("assistant".equals(role)) {
        if (message.getContent().trim().length() > 0) {
          appendMessage(array, "assistant", "output_text", message.getContent());
        }
        for (ToolCall call : message.getToolCalls()) {
          array.put(
              new JSONObject()
                  .put("type", "function_call")
                  .put("name", call.getName())
                  .put(
                      "arguments",
                      call.getArguments().length() == 0 ? "{}" : call.getArguments())
                  .put("call_id", call.getId()));
        }
      } else if ("tool".equals(role)) {
        array.put(toolOutputItem(message));
      }
    }
    return array;
  }

  /** system 消息拼接为顶层 instructions；Responses API 的约定位置。 */
  static String instructions(List<ModelMessage> messages) {
    StringBuilder builder = new StringBuilder();
    if (messages == null) {
      return "";
    }
    for (ModelMessage message : messages) {
      if (message == null || !"system".equals(message.getRole())) {
        continue;
      }
      String content = message.getContent().trim();
      if (content.length() == 0) {
        continue;
      }
      if (builder.length() > 0) {
        builder.append("\n\n");
      }
      builder.append(content);
    }
    return builder.toString();
  }

  private static void appendMessage(JSONArray target, String role, String contentType, String text)
      throws Exception {
    target.put(
        new JSONObject()
            .put("type", "message")
            .put("role", role)
            .put(
                "content",
                new JSONArray()
                    .put(
                        new JSONObject()
                            .put("type", contentType)
                            .put("text", text == null ? "" : text))));
  }

  /**
   * 原始输入透传：历史里带 rawInputJson 的消息（上一轮的 Responses item、
   * 图片附件）按原样回填，保持服务端期望的 item 形态。
   */
  private static boolean appendRawInputItem(JSONArray target, String rawInputJson) throws Exception {
    if (rawInputJson == null || rawInputJson.trim().length() == 0) {
      return false;
    }
    String raw = rawInputJson.trim();
    ImageInputPayload.Payload imagePayload = ImageInputPayload.fromRawInputJson(raw);
    if (imagePayload != null) {
      appendImageMessage(target, imagePayload);
      return true;
    }
    if (raw.startsWith("[")) {
      JSONArray items = new JSONArray(raw);
      for (int i = 0; i < items.length(); i++) {
        Object item = items.opt(i);
        if (item != null) {
          target.put(item);
        }
      }
      return true;
    }
    target.put(new JSONObject(raw));
    return true;
  }

  private static void appendImageMessage(JSONArray target, ImageInputPayload.Payload payload)
      throws Exception {
    target.put(
        new JSONObject()
            .put("type", "message")
            .put("role", "user")
            .put(
                "content",
                new JSONArray()
                    .put(
                        new JSONObject()
                            .put("type", "input_text")
                            .put("text", payload.getPrompt()))
                    .put(
                        new JSONObject()
                            .put("type", "input_image")
                            .put("image_url", payload.dataUrl()))));
  }

  private static JSONObject toolOutputItem(ModelMessage message) throws Exception {
    String content = message.getContent();
    if (message.isToolError()) {
      String label =
          message.getToolName().length() > 0 ? message.getToolName() : message.getToolCallId();
      content = "Tool " + label + " failed:\n" + content;
    }
    return new JSONObject()
        .put("type", "function_call_output")
        .put("call_id", message.getToolCallId())
        .put("output", content == null ? "" : content);
  }
}
