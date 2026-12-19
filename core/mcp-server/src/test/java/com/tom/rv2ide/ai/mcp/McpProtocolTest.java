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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tom.rv2ide.ai.tool.api.ToolCategory;
import com.tom.rv2ide.ai.tool.api.ToolInfo;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

/** JSON-RPC / MCP 协议分发。 */
final class McpProtocolTest {

  private static final String TOOL_NAME = "project_info";

  /** 一个工具 source：project_info 正常返回文本，throw_tool 抛异常。 */
  private static final class FakeSource implements McpToolSource {
    final java.util.concurrent.atomic.AtomicInteger callCount =
        new java.util.concurrent.atomic.AtomicInteger();

    @Override
    public List<ToolInfo> listTools() {
      return Collections.singletonList(new FakeToolInfo());
    }

    @Override
    public boolean hasTool(String name) {
      return TOOL_NAME.equals(name) || "throw_tool".equals(name);
    }

    @Override
    public ToolResult callTool(String name, JSONObject arguments) {
      callCount.incrementAndGet();
      if ("throw_tool".equals(name)) {
        throw new IllegalStateException("boom");
      }
      if (arguments.optBoolean("fail", false)) {
        return ToolResult.of("c1", name, "工具失败说明", true);
      }
      return ToolResult.of("c1", name, "ok:" + arguments.optString("x", ""), false);
    }
  }

  private static final class FakeToolInfo implements ToolInfo {
    @Override
    public String getName() {
      return TOOL_NAME;
    }

    @Override
    public String getDescription() {
      return "项目结构";
    }

    @Override
    public ToolCategory getCategory() {
      return ToolCategory.READ;
    }

    @Override
    public boolean needsConfirmation() {
      return false;
    }

    @Override
    public String promptSupplement(String executionMode) {
      return null;
    }

    @Override
    public JSONObject getParameters() {
      try {
        return new JSONObject()
            .put("type", "object")
            .put("properties", new JSONObject().put("x", new JSONObject().put("type", "string")));
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    }

    @Override
    public JSONObject toJson() {
      return getParameters();
    }
  }

  private final FakeSource source = new FakeSource();
  private final McpProtocol protocol = new McpProtocol(source, "TestServer", "9.9.9");

  private static String request(Object id, String method, JSONObject params) {
    try {
      JSONObject json = new JSONObject();
      json.put("jsonrpc", "2.0");
      if (id != null) {
        json.put("id", id);
      }
      json.put("method", method);
      if (params != null) {
        json.put("params", params);
      }
      return json.toString();
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  @Test
  void initializeReturnsProtocolAndServerInfo() throws Exception {
    String response = protocol.handle(request(1, "initialize", new JSONObject()));
    assertNotNull(response);
    JSONObject json = new JSONObject(response);
    JSONObject result = json.getJSONObject("result");
    assertEquals(McpProtocol.PROTOCOL_VERSION, result.getString("protocolVersion"));
    assertTrue(result.getJSONObject("capabilities").has("tools"));
    assertEquals("TestServer", result.getJSONObject("serverInfo").getString("name"));
    assertEquals("9.9.9", result.getJSONObject("serverInfo").getString("version"));
    assertEquals(1, json.getInt("id"));
  }

  @Test
  void pingReturnsEmptyResult() throws Exception {
    JSONObject json = new JSONObject(protocol.handle(request("p1", "ping", null)));
    assertTrue(json.getJSONObject("result").isEmpty());
    assertEquals("p1", json.getString("id"));
  }

  @Test
  void toolsListMapsInfoToMcpShape() throws Exception {
    JSONObject json = new JSONObject(protocol.handle(request(2, "tools/list", new JSONObject())));
    JSONArray tools = json.getJSONObject("result").getJSONArray("tools");
    assertEquals(1, tools.length());
    JSONObject tool = tools.getJSONObject(0);
    assertEquals(TOOL_NAME, tool.getString("name"));
    assertEquals("项目结构", tool.getString("description"));
    assertEquals("object", tool.getJSONObject("inputSchema").getString("type"));
  }

  @Test
  void toolsCallReturnsTextContent() throws Exception {
    JSONObject params = new JSONObject().put("name", TOOL_NAME)
        .put("arguments", new JSONObject().put("x", "42"));
    JSONObject json = new JSONObject(protocol.handle(request(3, "tools/call", params)));
    JSONObject result = json.getJSONObject("result");
    assertFalse(result.getBoolean("isError"));
    JSONArray content = result.getJSONArray("content");
    assertEquals("text", content.getJSONObject(0).getString("type"));
    assertEquals("ok:42", content.getJSONObject(0).getString("text"));
  }

  @Test
  void toolErrorIsReportedAsIsError() throws Exception {
    JSONObject params = new JSONObject().put("name", TOOL_NAME)
        .put("arguments", new JSONObject().put("fail", true));
    JSONObject result =
        new JSONObject(protocol.handle(request(4, "tools/call", params))).getJSONObject("result");
    assertTrue(result.getBoolean("isError"));
    assertEquals(
        "工具失败说明", result.getJSONArray("content").getJSONObject(0).getString("text"));
  }

  @Test
  void unknownToolIsProtocolError() throws Exception {
    JSONObject params = new JSONObject().put("name", "nope").put("arguments", new JSONObject());
    JSONObject error =
        new JSONObject(protocol.handle(request(5, "tools/call", params))).getJSONObject("error");
    assertEquals(McpProtocol.INVALID_PARAMS, error.getInt("code"));
  }

  @Test
  void missingToolNameOrParamsRejected() throws Exception {
    JSONObject missingName =
        new JSONObject(protocol.handle(request(6, "tools/call", new JSONObject())));
    assertEquals(McpProtocol.INVALID_PARAMS, missingName.getJSONObject("error").getInt("code"));

    JSONObject missingParams =
        new JSONObject(protocol.handle(request(7, "tools/call", null)));
    assertEquals(McpProtocol.INVALID_PARAMS, missingParams.getJSONObject("error").getInt("code"));

    JSONObject badArguments =
        new JSONObject(
            protocol.handle(
                request(
                    8,
                    "tools/call",
                    new JSONObject().put("name", TOOL_NAME).put("arguments", "not-an-object"))));
    assertEquals(McpProtocol.INVALID_PARAMS, badArguments.getJSONObject("error").getInt("code"));
  }

  @Test
  void unknownMethodIsMethodNotFound() throws Exception {
    JSONObject json = new JSONObject(protocol.handle(request(9, "resources/list", null)));
    assertEquals(McpProtocol.METHOD_NOT_FOUND, json.getJSONObject("error").getInt("code"));
  }

  @Test
  void parseErrorOnGarbageAndBatch() throws Exception {
    JSONObject garbage = new JSONObject(protocol.handle("{not json"));
    assertEquals(McpProtocol.PARSE_ERROR, garbage.getJSONObject("error").getInt("code"));

    JSONObject batch = new JSONObject(protocol.handle("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}]"));
    assertEquals(McpProtocol.INVALID_REQUEST, batch.getJSONObject("error").getInt("code"));
  }

  @Test
  void notificationsGetNoResponseAndNonNotificationsWithoutIdDoNotExecute() {
    // notifications/initialized 与任何无 id 报文都是通知：不得回包。
    assertNull(protocol.handle(request(null, "notifications/initialized", null)));
    assertNull(protocol.handle(request(null, "tools/list", null)));
    int before = source.callCount.get();
    assertNull(protocol.handle(request(null, "tools/call",
        new JSONObject().put("name", TOOL_NAME).put("arguments", new JSONObject()))));
    // 无 id 的 tools/call 不能被静默执行（客户端超时重试会重复触发有副作用的工具）。
    assertEquals(before, source.callCount.get());
  }

  @Test
  void runtimeExceptionBecomesInternalError() throws Exception {
    JSONObject params = new JSONObject().put("name", "throw_tool").put("arguments", new JSONObject());
    JSONObject json = new JSONObject(protocol.handle(request(10, "tools/call", params)));
    assertEquals(McpProtocol.INTERNAL_ERROR, json.getJSONObject("error").getInt("code"));
  }

  @Test
  void scalarIdIsEchoed() throws Exception {
    JSONObject json = new JSONObject(protocol.handle(request("abc", "ping", null)));
    assertEquals("abc", json.getString("id"));
  }
}
