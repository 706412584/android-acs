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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tom.rv2ide.ai.tool.api.ToolCategory;
import com.tom.rv2ide.ai.tool.api.ToolInfo;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** HTTP 传输层：鉴权、路径/方法、请求体上限、chunked、并发上限。 */
final class McpServerHttpTest {

  private static final String TOKEN = "test-token-abcdef";

  private static final class StubSource implements McpToolSource {
    final CountDownLatch entered = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    volatile boolean blockNextCall = false;

    @Override
    public List<ToolInfo> listTools() {
      return Collections.singletonList(
          new ToolInfo() {
            @Override
            public String getName() {
              return "ping_tool";
            }

            @Override
            public String getDescription() {
              return "测试工具";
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
              return new JSONObject();
            }

            @Override
            public JSONObject toJson() {
              return new JSONObject();
            }
          });
    }

    @Override
    public boolean hasTool(String name) {
      return "ping_tool".equals(name);
    }

    @Override
    public ToolResult callTool(String name, JSONObject arguments) {
      if (blockNextCall) {
        entered.countDown();
        try {
          release.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      return ToolResult.of("c1", name, "pong:" + arguments.optString("v", ""), false);
    }
  }

  private StubSource source;
  private McpServer server;

  @BeforeEach
  void setUp() throws Exception {
    source = new StubSource();
    McpServerConfig config =
        McpServerConfig.builder()
            .port(0)
            .bearerToken(TOKEN)
            .maxBodyBytes(1024)
            .maxConcurrentRequests(1)
            .readTimeoutMs(5000)
            .build();
    server = new McpServer(config, source);
    server.start();
  }

  @AfterEach
  void tearDown() {
    server.stop();
  }

  private static final class HttpResult {
    final int code;
    final String body;
    final String wwwAuthenticate;
    final String allow;

    HttpResult(int code, String body, String wwwAuthenticate, String allow) {
      this.code = code;
      this.body = body;
      this.wwwAuthenticate = wwwAuthenticate;
      this.allow = allow;
    }
  }

  private String baseUrl() {
    return "http://127.0.0.1:" + server.getPort();
  }

  private HttpResult post(String path, String token, String body, boolean chunked)
      throws IOException {
    HttpURLConnection conn = (HttpURLConnection) new URL(baseUrl() + path).openConnection();
    conn.setRequestMethod("POST");
    conn.setConnectTimeout(5000);
    conn.setReadTimeout(15000);
    conn.setDoOutput(true);
    conn.setRequestProperty("Content-Type", "application/json");
    if (token != null) {
      conn.setRequestProperty("Authorization", "Bearer " + token);
    }
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    if (chunked) {
      conn.setChunkedStreamingMode(256);
    } else {
      conn.setFixedLengthStreamingMode(bytes.length);
    }
    OutputStream out = conn.getOutputStream();
    try {
      out.write(bytes);
    } finally {
      out.close();
    }
    int code = conn.getResponseCode();
    InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
    String respBody = in == null ? "" : readAll(in);
    return new HttpResult(
        code, respBody, conn.getHeaderField("WWW-Authenticate"), conn.getHeaderField("Allow"));
  }

  private HttpResult post(String path, String token, String body) throws IOException {
    return post(path, token, body, false);
  }

  private HttpResult get(String token) throws IOException {
    HttpURLConnection conn =
        (HttpURLConnection) new URL(baseUrl() + "/mcp").openConnection();
    conn.setRequestMethod("GET");
    conn.setConnectTimeout(5000);
    conn.setReadTimeout(5000);
    if (token != null) {
      conn.setRequestProperty("Authorization", "Bearer " + token);
    }
    int code = conn.getResponseCode();
    InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
    return new HttpResult(
        code,
        in == null ? "" : readAll(in),
        conn.getHeaderField("WWW-Authenticate"),
        conn.getHeaderField("Allow"));
  }

  private static String readAll(InputStream in) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buf = new byte[1024];
    int n;
    while ((n = in.read(buf)) >= 0) {
      out.write(buf, 0, n);
    }
    return new String(out.toByteArray(), StandardCharsets.UTF_8);
  }

  private static String req(String method, String extraJson) {
    return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\"" + extraJson + "}";
  }

  @Test
  void missingTokenReturns401() throws Exception {
    HttpResult result = post("/mcp", null, req("ping", ""));
    assertEquals(401, result.code);
    assertNotNull(result.wwwAuthenticate);
    assertTrue(result.wwwAuthenticate.toUpperCase().contains("BEARER"));
  }

  @Test
  void wrongTokenReturns401() throws Exception {
    assertEquals(401, post("/mcp", "wrong-token", req("ping", "")).code);
  }

  @Test
  void initializeSucceedsWithValidToken() throws Exception {
    HttpResult result =
        post("/mcp", TOKEN, req("initialize", ",\"params\":{\"protocolVersion\":\"2025-03-26\"}"));
    assertEquals(200, result.code);
    JSONObject json = new JSONObject(result.body);
    assertEquals(
        McpProtocol.PROTOCOL_VERSION, json.getJSONObject("result").getString("protocolVersion"));
  }

  @Test
  void notificationReturns202EmptyBody() throws Exception {
    String notification =
        "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
    HttpResult result = post("/mcp", TOKEN, notification);
    assertEquals(202, result.code);
    assertEquals("", result.body);
  }

  @Test
  void toolsListAndCallWorkOverHttp() throws Exception {
    HttpResult list = post("/mcp", TOKEN, req("tools/list", ""));
    assertEquals(200, list.code);
    JSONObject listJson = new JSONObject(list.body);
    assertEquals(
        "ping_tool",
        listJson.getJSONObject("result").getJSONArray("tools").getJSONObject(0).getString("name"));

    HttpResult call =
        post(
            "/mcp",
            TOKEN,
            req("tools/call", ",\"params\":{\"name\":\"ping_tool\",\"arguments\":{\"v\":\"7\"}}"));
    assertEquals(200, call.code);
    JSONObject callJson = new JSONObject(call.body);
    assertTrue(
        callJson
            .getJSONObject("result")
            .getJSONArray("content")
            .getJSONObject(0)
            .getString("text")
            .contains("pong:7"));
  }

  @Test
  void unknownPathReturns404() throws Exception {
    assertEquals(404, post("/other", TOKEN, req("ping", "")).code);
  }

  @Test
  void getReturns405WithAllowHeader() throws Exception {
    HttpResult result = get(TOKEN);
    assertEquals(405, result.code);
    assertNotNull(result.allow);
    assertTrue(result.allow.toUpperCase().contains("POST"));
  }

  @Test
  void oversizedBodyReturns413() throws Exception {
    StringBuilder pad = new StringBuilder();
    for (int i = 0; i < 2048; i++) {
      pad.append('a');
    }
    String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\",\"pad\":\"" + pad + "\"}";
    HttpResult result = post("/mcp", TOKEN, body);
    assertEquals(413, result.code);
  }

  @Test
  void chunkedRequestBodyIsDecoded() throws Exception {
    HttpResult result = post("/mcp", TOKEN, req("ping", ""), true);
    assertEquals(200, result.code);
    assertTrue(new JSONObject(result.body).has("result"));
  }

  @Test
  void concurrencyLimitReturns503() throws Exception {
    source.blockNextCall = true;
    final AtomicReference<HttpResult> firstResult = new AtomicReference<>();
    final AtomicReference<Exception> firstError = new AtomicReference<>();
    Thread first =
        new Thread(
            new Runnable() {
              @Override
              public void run() {
                try {
                  firstResult.set(
                      post(
                          "/mcp",
                          TOKEN,
                          req(
                              "tools/call",
                              ",\"params\":{\"name\":\"ping_tool\",\"arguments\":{}}")));
                } catch (Exception e) {
                  firstError.set(e);
                }
              }
            });
    first.start();
    assertTrue(source.entered.await(5, TimeUnit.SECONDS), "第一个请求应进入工具执行");

    HttpResult second = post("/mcp", TOKEN, req("ping", ""));
    assertEquals(503, second.code);

    source.release.countDown();
    first.join(10000);
    assertTrue(!first.isAlive(), "第一个请求应在放行后完成");
    assertEquals(null, firstError.get());
    assertNotNull(firstResult.get());
    assertEquals(200, firstResult.get().code);
  }
}
