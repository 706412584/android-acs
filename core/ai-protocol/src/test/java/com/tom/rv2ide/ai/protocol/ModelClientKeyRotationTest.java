/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.protocol;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** ModelClient 的多 key 轮换：换 key、预算、工具边界与单 key 零变化。 */
final class ModelClientKeyRotationTest {

  private static final Set<Integer> DEFAULT_CODES = new HashSet<>(Arrays.asList(401, 403, 402, 429));

  private static ModelConfig config() {
    return ModelConfig.builder("t", "t", ModelProtocolType.OPENAI_COMPATIBLE, "l", "http://x", "sk-a", "m").build();
  }

  /** 按脚本回放，并记录每次收到的 apiKey。 */
  private static final class RecordingProtocol implements ModelProtocol {
    final List<Object> script = new ArrayList<>();
    final List<String> usedKeys = new ArrayList<>();
    int calls;

    @Override
    public ModelCompletionResponse complete(ModelConfig config, List<ModelMessage> messages) {
      throw new UnsupportedOperationException();
    }

    @Override
    public ModelCompletionResponse stream(
        ModelConfig config,
        List<ModelMessage> messages,
        ModelStreamCallback callback,
        ModelCancellationToken token,
        ModelRequestOptions options)
        throws ModelCompletionException {
      usedKeys.add(config.getApiKey());
      Object step = script.get(Math.min(calls, script.size() - 1));
      calls++;
      if (step instanceof ModelCompletionException) {
        throw (ModelCompletionException) step;
      }
      return (ModelCompletionResponse) step;
    }
  }

  private static ModelClient clientFor(RecordingProtocol protocol) {
    ModelProtocolFactory factory = new ModelProtocolFactory();
    factory.register(ModelProtocolType.OPENAI_COMPATIBLE, () -> protocol);
    return new ModelClient(factory);
  }

  private static KeyPool twoKeyPool(String active) {
    return new KeyPool(
        Arrays.asList(
            new KeyPool.Entry("k1", "工作号", "sk-a", true),
            new KeyPool.Entry("k2", "备用", "sk-b", true)),
        active,
        KeyPool.Strategy.STICKY_ORDER);
  }

  private static ModelCompletionException status(int code, String message) {
    ModelCompletionException e = new ModelCompletionException(message);
    if (code > 0) {
      e.withHttpStatus(code);
    }
    return e;
  }

  @Test
  void authFailureSwitchesToNextKeyAndSucceeds() throws Exception {
    RecordingProtocol protocol = new RecordingProtocol();
    protocol.script.add(status(401, "HTTP 401: bad key"));
    protocol.script.add(new ModelCompletionResponse("ok"));
    KeyPool pool = twoKeyPool("k1");
    final int[] switched = {0};

    ModelCompletionResponse response =
        clientFor(protocol)
            .stream(
                config(),
                Collections.emptyList(),
                null,
                null,
                ModelRequestOptions.defaults(),
                new ModelClient.RetryListener() {
                  @Override
                  public void onRetrying(
                      int attempt, int maxAttempts, long delayMs, ModelCompletionException cause) {}

                  @Override
                  public void onKeySwitched(
                      int switchIndex,
                      int maxSwitches,
                      String fromKeyLabel,
                      String toKeyLabel,
                      ModelCompletionException cause) {
                    switched[0]++;
                    assertEquals("工作号", fromKeyLabel);
                    assertEquals("备用", toKeyLabel);
                  }
                },
                new KeyPoolAttemptConfigSource(pool, DEFAULT_CODES));

    assertEquals("ok", response.getText());
    assertEquals(Arrays.asList("sk-a", "sk-b"), protocol.usedKeys);
    assertEquals(1, switched[0]);
  }

  @Test
  void rateLimitSwitchesImmediatelyWithAlternateKey() throws Exception {
    RecordingProtocol protocol = new RecordingProtocol();
    protocol.script.add(status(429, "HTTP 429: slow").withRetryAfterMs(1));
    protocol.script.add(new ModelCompletionResponse("ok"));
    ModelCompletionResponse response =
        clientFor(protocol)
            .stream(
                config(),
                Collections.emptyList(),
                null,
                null,
                ModelRequestOptions.defaults(),
                null,
                new KeyPoolAttemptConfigSource(twoKeyPool("k1"), DEFAULT_CODES));
    assertEquals("ok", response.getText());
    assertEquals(Arrays.asList("sk-a", "sk-b"), protocol.usedKeys);
  }

  @Test
  void serverErrorRetriesSameKeyInsteadOfSwitching() throws Exception {
    RecordingProtocol protocol = new RecordingProtocol();
    protocol.script.add(status(500, "HTTP 500: oops").withRetryAfterMs(1));
    protocol.script.add(new ModelCompletionResponse("ok"));
    ModelCompletionResponse response =
        clientFor(protocol)
            .stream(
                config(),
                Collections.emptyList(),
                null,
                null,
                ModelRequestOptions.defaults(),
                null,
                new KeyPoolAttemptConfigSource(twoKeyPool("k1"), DEFAULT_CODES));
    assertEquals("ok", response.getText());
    assertEquals(Arrays.asList("sk-a", "sk-a"), protocol.usedKeys);
  }

  @Test
  void allKeysAuthFailureStopsAtKeyCount() {
    RecordingProtocol protocol = new RecordingProtocol();
    protocol.script.add(status(401, "HTTP 401: bad key"));
    protocol.script.add(status(401, "HTTP 401: bad key"));
    ModelCompletionException e =
        assertThrows(
            ModelCompletionException.class,
            () ->
                clientFor(protocol)
                    .stream(
                        config(),
                        Collections.emptyList(),
                        null,
                        null,
                        ModelRequestOptions.defaults(),
                        null,
                        new KeyPoolAttemptConfigSource(twoKeyPool("k1"), DEFAULT_CODES)));
    // 两个 key 各试一次，不会变成 10×N 次。
    assertEquals(2, protocol.calls);
    assertEquals(Arrays.asList("sk-a", "sk-b"), protocol.usedKeys);
    assertTrue(e.getMessage().contains("所有可用 API 密钥"));
  }

  @Test
  void crossedToolBoundaryNeverSwitches() {
    RecordingProtocol protocol = new RecordingProtocol();
    protocol.script.add(status(401, "HTTP 401: bad key").withPartial("", "", true));
    ModelCompletionException e =
        assertThrows(
            ModelCompletionException.class,
            () ->
                clientFor(protocol)
                    .stream(
                        config(),
                        Collections.emptyList(),
                        null,
                        null,
                        ModelRequestOptions.defaults(),
                        null,
                        new KeyPoolAttemptConfigSource(twoKeyPool("k1"), DEFAULT_CODES)));
    assertTrue(e.crossedToolBoundary());
    assertEquals(1, protocol.calls);
    assertEquals(Collections.singletonList("sk-a"), protocol.usedKeys);
  }

  @Test
  void withoutAttemptSourceBehaviorIsUnchanged() {
    RecordingProtocol protocol = new RecordingProtocol();
    protocol.script.add(status(401, "HTTP 401: bad key"));
    ModelCompletionException e =
        assertThrows(
            ModelCompletionException.class,
            () ->
                clientFor(protocol)
                    .stream(config(), Collections.emptyList(), null, null, null));
    assertEquals(401, e.httpStatus());
    assertEquals(1, protocol.calls);
  }

  @Test
  void customStatusCodeSwitchesWhenConfigured() throws Exception {
    RecordingProtocol protocol = new RecordingProtocol();
    protocol.script.add(status(418, "HTTP 418: tea"));
    protocol.script.add(new ModelCompletionResponse("ok"));
    Set<Integer> codes = new HashSet<>(Arrays.asList(401, 418));
    ModelCompletionResponse response =
        clientFor(protocol)
            .stream(
                config(),
                Collections.emptyList(),
                null,
                null,
                ModelRequestOptions.defaults(),
                null,
                new KeyPoolAttemptConfigSource(twoKeyPool("k1"), codes));
    assertEquals("ok", response.getText());
    assertEquals(Arrays.asList("sk-a", "sk-b"), protocol.usedKeys);
  }

  @Test
  void customStatusCodeNotConfiguredDoesNotSwitch() {
    RecordingProtocol protocol = new RecordingProtocol();
    protocol.script.add(status(418, "HTTP 418: tea"));
    assertThrows(
        ModelCompletionException.class,
        () ->
            clientFor(protocol)
                .stream(
                    config(),
                    Collections.emptyList(),
                    null,
                    null,
                    ModelRequestOptions.defaults(),
                    null,
                    new KeyPoolAttemptConfigSource(twoKeyPool("k1"), DEFAULT_CODES)));
    assertEquals(1, protocol.calls);
  }
}
