/*
 * This file is part of AndroidCodeStudio.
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

package com.tom.rv2ide.ai.mcp;

import com.tom.rv2ide.ai.tool.api.ToolInfo;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * MCP 协议层：JSON-RPC 2.0 报文分发。
 *
 * <p>只实现「拉取工具列表并调用」的最小闭环：
 * {@code initialize} / {@code notifications/initialized} / {@code ping} /
 * {@code tools/list} / {@code tools/call}。资源、提示词、采样等能力不在范围内
 * （与客户端 {@code McpClient} 的范围一致）。
 *
 * <p><b>通知不回包</b>：JSON-RPC 规定不带 {@code id} 的报文是通知，不得响应——
 * {@link #handle} 对通知返回 {@code null}，由 HTTP 层回 202 Accepted 空正文。
 *
 * <p>本类不引用 Android 类型，可 JVM 单测。
 */
public final class McpProtocol {

  /** 本实现声明的 MCP 协议版本（与客户端 McpClient 相同）。 */
  public static final String PROTOCOL_VERSION = "2025-03-26";

  // JSON-RPC 2.0 标准错误码
  public static final int PARSE_ERROR = -32700;
  public static final int INVALID_REQUEST = -32600;
  public static final int METHOD_NOT_FOUND = -32601;
  public static final int INVALID_PARAMS = -32602;
  public static final int INTERNAL_ERROR = -32603;

  private final McpToolSource source;
  private final String serverName;
  private final String serverVersion;

  public McpProtocol(McpToolSource source) {
    this(source, McpServerConfig.DEFAULT_SERVER_NAME, McpServerConfig.DEFAULT_SERVER_VERSION);
  }

  public McpProtocol(McpToolSource source, String serverName, String serverVersion) {
    if (source == null) {
      throw new IllegalArgumentException("source 不能为空");
    }
    this.source = source;
    this.serverName = serverName == null ? McpServerConfig.DEFAULT_SERVER_NAME : serverName;
    this.serverVersion =
        serverVersion == null ? McpServerConfig.DEFAULT_SERVER_VERSION : serverVersion;
  }

  /**
   * 处理一条 JSON-RPC 请求报文。
   *
   * @param body HTTP 请求体原文
   * @return 响应 JSON 字符串；若报文是通知（无 id）则返回 {@code null}（无需响应）
   */
  public String handle(String body) {
    if (body == null || body.trim().isEmpty()) {
      return error(null, PARSE_ERROR, "Parse error: 请求体为空");
    }
    String trimmed = body.trim();
    if (trimmed.charAt(0) == '[') {
      // JSON-RPC 2.0 的 batch 从未被 MCP 客户端使用；直接拒绝，避免额外复杂度。
      return error(null, INVALID_REQUEST, "不支持 JSON-RPC batch");
    }

    JSONObject request;
    try {
      request = new JSONObject(trimmed);
    } catch (JSONException e) {
      return error(null, PARSE_ERROR, "Parse error: " + e.getMessage());
    }

    boolean hasId = request.has("id");
    Object id = hasId ? request.opt("id") : null;
    String method = request.optString("method", "").trim();
    if (method.isEmpty()) {
      return hasId ? error(id, INVALID_REQUEST, "Invalid Request: 缺少 method") : null;
    }
    if (!hasId && !method.startsWith("notifications/")) {
      // JSON-RPC 通知才允许没有 id。其它请求缺 id：无法回包，也**不能执行**——
      // 否则客户端超时重试会重复触发有副作用的工具（git_write / gradle_build / install_apk）。
      return null;
    }

    try {
      String response;
      if ("initialize".equals(method)) {
        response = result(id, initializeResult());
      } else if ("notifications/initialized".equals(method)) {
        response = null;
      } else if ("ping".equals(method)) {
        response = result(id, new JSONObject());
      } else if ("tools/list".equals(method)) {
        response = result(id, toolsListResult());
      } else if ("tools/call".equals(method)) {
        response = toolsCall(id, request.optJSONObject("params"));
      } else {
        response = error(id, METHOD_NOT_FOUND, "Method not found: " + method);
      }
      // JSON-RPC 通知（无 id）不得响应。
      return hasId ? response : null;
    } catch (JSONException e) {
      return hasId ? error(id, INTERNAL_ERROR, "内部错误: " + e.getMessage()) : null;
    } catch (StackOverflowError e) {
      // org.json 是递归下降解析，深嵌套参数可能爆栈；转成可回传的错误而不是杀线程。
      return hasId ? error(id, INTERNAL_ERROR, "参数嵌套过深") : null;
    }
  }

  private JSONObject initializeResult() throws JSONException {
    JSONObject result = new JSONObject();
    result.put("protocolVersion", PROTOCOL_VERSION);
    result.put("capabilities", new JSONObject().put("tools", new JSONObject()));
    result.put(
        "serverInfo", new JSONObject().put("name", serverName).put("version", serverVersion));
    return result;
  }

  private JSONObject toolsListResult() throws JSONException {
    JSONArray tools = new JSONArray();
    List<ToolInfo> listed = source.listTools();
    if (listed != null) {
      for (ToolInfo tool : listed) {
        if (tool == null || tool.getName() == null || tool.getName().isEmpty()) {
          continue;
        }
        JSONObject entry = new JSONObject();
        entry.put("name", tool.getName());
        String description = tool.getDescription();
        entry.put("description", description == null ? "" : description);
        JSONObject schema = null;
        try {
          schema = tool.getParameters();
        } catch (Exception ignored) {
          // 个别工具的 schema 生成失败不该拖垮整个列表；回落到空对象 schema。
        }
        entry.put("inputSchema", schema == null ? emptyObjectSchema() : schema);
        tools.put(entry);
      }
    }
    return new JSONObject().put("tools", tools);
  }

  private String toolsCall(Object id, JSONObject params) throws JSONException {
    if (params == null) {
      return error(id, INVALID_PARAMS, "Invalid params: 缺少 params");
    }
    String name = params.optString("name", "").trim();
    if (name.isEmpty()) {
      return error(id, INVALID_PARAMS, "Invalid params: 缺少工具名 name");
    }

    JSONObject arguments = new JSONObject();
    if (params.has("arguments") && !params.isNull("arguments")) {
      Object raw = params.opt("arguments");
      if (!(raw instanceof JSONObject)) {
        return error(id, INVALID_PARAMS, "Invalid params: arguments 必须是 JSON 对象");
      }
      arguments = (JSONObject) raw;
    }

    if (!source.hasTool(name)) {
      // MCP 规范：未知工具名属于协议错误（-32602），不是工具级 isError。
      return error(id, INVALID_PARAMS, "Unknown tool: " + name);
    }

    ToolResult toolResult;
    try {
      toolResult = source.callTool(name, arguments);
    } catch (RuntimeException e) {
      return error(id, INTERNAL_ERROR, "工具执行异常: " + e.getMessage());
    } catch (StackOverflowError e) {
      return error(id, INTERNAL_ERROR, "工具参数嵌套过深");
    }

    JSONArray content = new JSONArray();
    JSONObject textBlock = new JSONObject();
    textBlock.put("type", "text");
    textBlock.put("text", toolResult == null ? "" : String.valueOf(toolResult.getContent()));
    content.put(textBlock);

    if (toolResult != null && toolResult.hasImage()) {
      JSONObject imageBlock = new JSONObject();
      imageBlock.put("type", "image");
      imageBlock.put("data", toolResult.getImageBase64());
      String mime = toolResult.getImageMimeType();
      imageBlock.put("mimeType", mime == null || mime.isEmpty() ? "image/png" : mime);
      content.put(imageBlock);
    }

    JSONObject result = new JSONObject();
    result.put("content", content);
    result.put("isError", toolResult != null && toolResult.isError());
    return result(id, result);
  }

  private static JSONObject emptyObjectSchema() throws JSONException {
    return new JSONObject()
        .put("type", "object")
        .put("properties", new JSONObject());
  }

  private static String result(Object id, JSONObject result) {
    try {
      JSONObject response = new JSONObject();
      response.put("jsonrpc", "2.0");
      response.put("id", id == null ? JSONObject.NULL : id);
      response.put("result", result);
      return response.toString();
    } catch (JSONException e) {
      return error(id, INTERNAL_ERROR, "无法序列化响应: " + e.getMessage());
    }
  }

  private static String error(Object id, int code, String message) {
    try {
      JSONObject error = new JSONObject();
      error.put("code", code);
      error.put("message", message == null ? "" : message);
      JSONObject response = new JSONObject();
      response.put("jsonrpc", "2.0");
      response.put("id", id == null ? JSONObject.NULL : id);
      response.put("error", error);
      return response.toString();
    } catch (JSONException e) {
      // 理论上到不了这里：纯字符串与整数序列化不会失败。
      return "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32603,\"message\":\"internal\"}}";
    }
  }
}
