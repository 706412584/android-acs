package com.tom.rv2ide.ai.protocol;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class ManagedLocalProtocolTest {
  private final AtomicInteger requests = new AtomicInteger();
  private final AtomicInteger completions = new AtomicInteger();
  private final AtomicInteger redirects = new AtomicInteger();
  private final AtomicBoolean ready = new AtomicBoolean(true);
  private final AtomicReference<String> authorization = new AtomicReference<>();
  private final AtomicReference<String> countedBody = new AtomicReference<>();
  private final AtomicReference<String> generatedBody = new AtomicReference<>();
  private volatile int inputTokens = 30;
  private volatile int countStatus = 200;
  private HttpServer server;

  @BeforeEach void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress(ModelConfig.MANAGED_LOCAL_HOST,
        ModelConfig.MANAGED_LOCAL_PORT), 0);
    server.createContext("/v1/chat/completions/input_tokens", request -> {
      requests.incrementAndGet();
      authorization.set(request.getRequestHeaders().getFirst("Authorization"));
      countedBody.set(read(request));
      if (countStatus == 307) request.getResponseHeaders().set("Location", "/unexpected");
      reply(request, countStatus, "application/json", "{\"input_tokens\":" + inputTokens + "}");
    });
    server.createContext("/v1/chat/completions", request -> {
      requests.incrementAndGet();
      completions.incrementAndGet();
      String body = read(request);
      generatedBody.set(body);
      JSONObject input = new JSONObject(body);
      if (input.has("tools") && input.getJSONArray("messages").length() == 1) {
        reply(request, 200, "text/event-stream", ProtocolStreamHarness.sse(
            "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"read-1\","
                + "\"function\":{\"name\":\"file_read\",\"arguments\":\"{\\\"file_path\\\":\"}}]}}]}",
            "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"probe.txt\\\"}\"}}]},"
                + "\"finish_reason\":\"tool_calls\"}]}"));
      } else if (input.optBoolean("stream")) {
        reply(request, 200, "text/event-stream", ProtocolStreamHarness.sse(
            "{\"choices\":[{\"delta\":{\"content\":\"Hello\"}}]}",
            "{\"choices\":[{\"delta\":{\"content\":\" there\"},\"finish_reason\":\"stop\"}]}",
            "{\"choices\":[],\"usage\":{\"prompt_tokens\":30,\"completion_tokens\":2}}"));
      } else {
        reply(request, 200, "application/json", "{\"choices\":[{\"message\":{\"content\":\"Ready\"}}]}");
      }
    });
    server.createContext("/unexpected", request -> {
      redirects.incrementAndGet();
      reply(request, 200, "application/json", "{}");
    });
    server.start();
  }

  @AfterEach void stop() { if (server != null) server.stop(0); }

  @Test void countsSameRequestAndBoundsBothModes() throws Exception {
    ModelClient client = new ModelClient();
    ModelConfig model = model();
    List<ModelMessage> messages = List.of(new UserModelMessage("test"));
    ModelCompletionResponse response = client.stream(model, messages, null, new ModelCancellationToken());
    assertEquals("Hello there", response.getText());
    assertEquals(2, response.getOutputTokens());
    assertEquals("Bearer test-only-key", authorization.get());
    assertEquals(countedBody.get(), generatedBody.get());
    assertEquals(512, new JSONObject(generatedBody.get()).getInt("max_tokens"));
    assertFalse(new JSONObject(generatedBody.get()).has("reasoning_effort"));
    assertFalse(new JSONObject(generatedBody.get()).has("cache_prompt"));
    assertEquals("Ready", client.complete(model, messages).getText());
    assertEquals(512, new JSONObject(generatedBody.get()).getInt("max_tokens"));
    assertEquals(4, requests.get());
  }

  @Test void streamsOnlyWhitelistedToolsAndReturnsOriginalCallId() throws Exception {
    var client = new ModelClient();
    var model = ModelConfig.managedLocal("localllm", "test", "本地模型", "test-only-key",
        "test-model", 4096, true, ready::get);
    var options = new ModelRequestOptions("high", true, List.of(
        OpenAiCompatibleProtocolTest.stubTool("file_read"), OpenAiCompatibleProtocolTest.stubTool("file_write"),
        OpenAiCompatibleProtocolTest.stubTool("shell_execute")));
    var user = new UserModelMessage("读取第一行");
    var response = client.stream(model, List.of(user), null, null, options);
    assertEquals(countedBody.get(), generatedBody.get());
    var tools = new JSONObject(generatedBody.get()).getJSONArray("tools");
    assertEquals(2, tools.length());
    assertEquals("file_read", tools.getJSONObject(0).getJSONObject("function").getString("name"));
    assertEquals("file_write", tools.getJSONObject(1).getJSONObject("function").getString("name"));
    assertEquals(1, response.getToolCalls().size());
    var call = response.getToolCalls().get(0);
    assertEquals("read-1", call.getId());
    assertEquals("file_read", call.getName());
    assertEquals("probe.txt", new JSONObject(call.getArguments()).getString("file_path"));

    client.stream(model, List.of(user, new AssistantModelMessage("", "", response.getToolCalls()),
        new ToolModelMessage("fixture-result", call.getId(), call.getName())), null, null, options);
    assertEquals(countedBody.get(), generatedBody.get());
    var messages = new JSONObject(generatedBody.get()).getJSONArray("messages");
    assertEquals("read-1", messages.getJSONObject(1).getJSONArray("tool_calls").getJSONObject(0).getString("id"));
    assertEquals("read-1", messages.getJSONObject(2).getString("tool_call_id"));
    assertEquals("fixture-result", messages.getJSONObject(2).getString("content"));
    assertEquals(4, requests.get());
  }

  @Test void oversizedInputDoesNotGenerate() {
    inputTokens = 3585;
    ModelCompletionException error = assertThrows(ModelCompletionException.class, () ->
        new ModelClient().complete(model(), List.of(new UserModelMessage("too long"))));
    assertTrue(error.getMessage().contains("context_length_exceeded"));
    assertEquals(1, requests.get());
    assertEquals(0, completions.get());
  }

  @Test void neverFollowsRedirectsRetriesUnavailableOrUsesExpiredLease() {
    ModelClient client = new ModelClient();
    List<ModelMessage> messages = List.of(new UserModelMessage("private"));
    countStatus = 307;
    assertThrows(ModelCompletionException.class, () -> client.complete(model(), messages));
    assertEquals(0, redirects.get());
    countStatus = 503;
    assertThrows(ModelCompletionException.class, () -> client.stream(model(), messages, null, null));
    assertEquals(2, requests.get());
    ready.set(false);
    assertThrows(ModelCompletionException.class, () -> client.complete(model(), messages));
    assertEquals(2, requests.get());
    assertEquals(0, completions.get());
  }

  @Test void edge0ConfigSkipsInputTokenEndpointAndStillGenerates() throws Exception {
    ModelConfig model = ModelConfig.managedLocal("localllm", "test", "本地模型", "test-only-key",
        "test-model", 32768, true, ready::get, false);
    assertFalse(model.hasManagedTokenBudget());
    ModelCompletionResponse response = new ModelClient().complete(model, List.of(new UserModelMessage("hi")));
    assertEquals("Ready", response.getText());
    assertEquals(1, requests.get());
    assertEquals(1, completions.get());
    assertEquals(512, new JSONObject(generatedBody.get()).getInt("max_tokens"));
  }

  @Test void cannotSerializeEphemeralConfigOrInferItFromUrl() {
    ModelConfig copied = model().withId("copy").withContextSize(8192).withGroup("x", "main");
    assertTrue(copied.isManagedLocal());
    assertThrows(IllegalStateException.class, copied::toJson);
    ModelConfig external = ModelConfig.builder("localllm", "external", ModelProtocolType.OPENAI_COMPATIBLE,
        "external", ModelConfig.MANAGED_LOCAL_BASE_URL, "external-key", "custom-model").build();
    assertFalse(external.isManagedLocal());
    assertEquals(0, external.getMaxOutputTokens());
  }

  private ModelConfig model() {
    return ModelConfig.managedLocal("localllm", "test", "本地模型", "test-only-key",
        "test-model", 4096, false, ready::get);
  }

  private static String read(HttpExchange request) throws IOException {
    return new String(request.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
  }

  private static void reply(HttpExchange request, int status, String type, String body) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    request.getResponseHeaders().set("Content-Type", type);
    request.sendResponseHeaders(status, bytes.length);
    try (var output = request.getResponseBody()) { output.write(bytes); }
  }
}
