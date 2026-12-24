/*
 * This file is part of AndroidCodeStudio.
 *
 * AndroidCodeStudio is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidCodeStudio is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ai.agent.context;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tom.rv2ide.ai.agent.conversation.ConversationCompaction;
import com.tom.rv2ide.ai.protocol.ModelConfig;
import com.tom.rv2ide.ai.protocol.ModelProtocolType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 服务商硬上限的记忆与持久化（对齐 cc-haha providerContextLimitCache 语义）。 */
final class ProviderContextLimitsTest {

  private static final String BASE_URL = "http://127.0.0.1:9/v1";
  private static final String MODEL = "custom-200k";
  private static final String KEY = BASE_URL + String.valueOf((char) 0) + MODEL;
  private static final String OTHER_KEY = BASE_URL + String.valueOf((char) 0) + "other-model";
  private static final long NOW = 1_800_000_000_000L;

  @TempDir Path dir;

  private Path cacheFile() {
    return dir.resolve("cache").resolve("provider-context-limits.json");
  }

  @BeforeEach
  void setUp() {
    ProviderContextLimits.configureStorage(cacheFile());
    ProviderContextLimits.resetForTesting(false);
  }

  @AfterEach
  void tearDown() {
    ProviderContextLimits.resetForTesting(false);
    ProviderContextLimits.configureStorage(null);
  }

  private static ModelConfig config(String baseUrl, String modelId, int contextSize) {
    return ModelConfig.builder(
            "test", "Test", ModelProtocolType.OPENAI_COMPATIBLE, "test", baseUrl, "k", modelId)
        .contextSize(contextSize)
        .build();
  }

  private JSONObject readFile() throws Exception {
    return new JSONObject(new String(Files.readAllBytes(cacheFile()), StandardCharsets.UTF_8));
  }

  private void writeFile(String content) throws Exception {
    Files.createDirectories(cacheFile().getParent());
    Files.write(cacheFile(), content.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void learnedLimitIsReadBackByLaterProcessWithoutLeakingBaseUrl() throws Exception {
    assertEquals(-1, ProviderContextLimits.reportedLimit(KEY, NOW));

    ProviderContextLimits.rememberProviderLimit(KEY, 80_000, NOW);

    JSONObject root = readFile();
    assertEquals(1, root.getInt("version"));
    JSONObject entry = root.getJSONObject("entries").getJSONObject(ProviderContextLimits.storedKey(KEY));
    assertEquals(80_000, entry.getInt("limit"));
    assertEquals(NOW, entry.getLong("updatedAt"));
    String raw = new String(Files.readAllBytes(cacheFile()), StandardCharsets.UTF_8);
    assertFalse(raw.contains("127.0.0.1"), "文件只存摘要，不泄露 baseUrl");

    // 模拟新进程：内存清空，同路径文件保留。
    ProviderContextLimits.resetForTesting(true);
    assertEquals(80_000, ProviderContextLimits.reportedLimit(KEY, NOW + 1_000));
    assertEquals(-1, ProviderContextLimits.reportedLimit(OTHER_KEY, NOW + 1_000));
    try (Stream<Path> files = Files.list(cacheFile().getParent())) {
      assertEquals(1, files.count(), "不留临时文件");
    }
  }

  @Test
  void keepsSmallerOfStoredAndNewLimitAndOtherEntries() throws Exception {
    JSONObject existing = new JSONObject();
    existing.put("version", 1);
    JSONObject entries = new JSONObject();
    JSONObject other = new JSONObject();
    other.put("limit", 120_000);
    other.put("updatedAt", NOW - 1_000);
    entries.put(ProviderContextLimits.storedKey(OTHER_KEY), other);
    existing.put("entries", entries);
    writeFile(existing.toString());

    ProviderContextLimits.rememberProviderLimit(KEY, 80_000, NOW);
    ProviderContextLimits.rememberProviderLimit(KEY, 100_000, NOW + 1);
    ProviderContextLimits.resetForTesting(true);
    assertEquals(80_000, ProviderContextLimits.reportedLimit(KEY, NOW + 2));

    ProviderContextLimits.rememberProviderLimit(KEY, 64_000, NOW + 3);
    ProviderContextLimits.resetForTesting(true);
    assertEquals(64_000, ProviderContextLimits.reportedLimit(KEY, NOW + 4));
    assertEquals(120_000, ProviderContextLimits.reportedLimit(OTHER_KEY, NOW + 4));
  }

  @Test
  void takesSmallerLimitAnotherProcessWroteAfterFirstRead() throws Exception {
    assertEquals(-1, ProviderContextLimits.reportedLimit(KEY, NOW));
    JSONObject root = new JSONObject();
    root.put("version", 1);
    JSONObject entries = new JSONObject();
    JSONObject entry = new JSONObject();
    entry.put("limit", 70_000);
    entry.put("updatedAt", NOW);
    entries.put(ProviderContextLimits.storedKey(KEY), entry);
    root.put("entries", entries);
    writeFile(root.toString());

    ProviderContextLimits.rememberProviderLimit(KEY, 90_000, NOW + 1);
    ProviderContextLimits.resetForTesting(true);
    assertEquals(70_000, ProviderContextLimits.reportedLimit(KEY, NOW + 2),
        "写盘前读最新文件：别的进程写入的更小上限不能被覆盖");
  }

  @Test
  void entryOlderThanTtlIsIgnoredAndReplacedRatherThanMerged() throws Exception {
    long ttl = ProviderContextLimits.TTL_MS;
    assertEquals(7L * 24 * 60 * 60 * 1000, ttl);
    ProviderContextLimits.rememberProviderLimit(KEY, 64_000, NOW);
    ProviderContextLimits.rememberProviderLimit(OTHER_KEY, 50_000, NOW);
    ProviderContextLimits.resetForTesting(true);

    assertEquals(64_000, ProviderContextLimits.reportedLimit(KEY, NOW + ttl - 1));
    assertEquals(-1, ProviderContextLimits.reportedLimit(KEY, NOW + ttl));

    ProviderContextLimits.rememberProviderLimit(KEY, 128_000, NOW + ttl);
    ProviderContextLimits.resetForTesting(true);
    assertEquals(128_000, ProviderContextLimits.reportedLimit(KEY, NOW + ttl + 1));
    assertEquals(-1, ProviderContextLimits.reportedLimit(OTHER_KEY, NOW + ttl + 1));
    JSONObject entries = readFile().getJSONObject("entries");
    assertEquals(1, entries.length(), "过期条目重写时被丢弃");
  }

  @Test
  void corruptOrMismatchedFileReadsAsEmptyAndIsReplacedOnWrite() throws Exception {
    String[] bad = {
      "{not json",
      "{\"version\":2,\"entries\":{\"x\":{\"limit\":1000,\"updatedAt\":" + NOW + "}}}",
      "{\"version\":1,\"entries\":{\"x\":{\"limit\":\"small\",\"updatedAt\":" + NOW + "}}}",
      "[1,2,3]"
    };
    for (String content : bad) {
      writeFile(content);
      ProviderContextLimits.resetForTesting(true);
      assertEquals(-1, ProviderContextLimits.reportedLimit(KEY, NOW));
    }

    ProviderContextLimits.rememberProviderLimit(KEY, 80_000, NOW);
    ProviderContextLimits.resetForTesting(true);
    assertEquals(80_000, ProviderContextLimits.reportedLimit(KEY, NOW));
  }

  @Test
  void writeFailureIsDroppedWithoutThrowing() throws Exception {
    Path blocker = dir.resolve("blocked-file");
    Files.writeString(blocker, "not a directory");
    ProviderContextLimits.configureStorage(blocker.resolve("provider-context-limits.json"));
    ProviderContextLimits.resetForTesting(false);

    ProviderContextLimits.rememberProviderLimit(KEY, 80_000, NOW);
    assertEquals(80_000, ProviderContextLimits.reportedLimit(KEY, NOW), "进程内仍生效");
    ProviderContextLimits.resetForTesting(true);
    assertEquals(-1, ProviderContextLimits.reportedLimit(KEY, NOW), "落盘失败则不跨进程");
  }

  @Test
  void ignoresNonPositiveLimits() {
    ProviderContextLimits.rememberProviderLimit(KEY, 0, NOW);
    ProviderContextLimits.rememberProviderLimit(KEY, -1, NOW);
    assertFalse(Files.exists(cacheFile()));
    assertEquals(-1, ProviderContextLimits.reportedLimit(KEY, NOW));
  }

  @Test
  void testResetRemovesOnlyWhatThisProcessWrote() {
    ProviderContextLimits.rememberProviderLimit(KEY, 80_000, NOW);
    assertTrue(Files.exists(cacheFile()));
    ProviderContextLimits.resetForTesting(false);
    assertFalse(Files.exists(cacheFile()));
    assertEquals(-1, ProviderContextLimits.reportedLimit(KEY, NOW));
  }

  @Test
  void contextSizeOfFollowsLearnedLimitForMatchingProviderAndModelOnly() {
    ModelConfig config = config(BASE_URL, MODEL, 200_000);
    assertEquals(200_000, ConversationCompaction.contextSizeOf(config));

    ProviderContextLimits.rememberProviderLimit(ProviderContextLimits.keyFor(config), 80_000);
    assertEquals(80_000, ConversationCompaction.contextSizeOf(config), "压缩窗口跟随真实上限");
    assertEquals(
        200_000,
        ConversationCompaction.contextSizeOf(config("http://other/v1", MODEL, 200_000)),
        "同名模型换服务商不受影响");
    assertEquals(
        200_000,
        ConversationCompaction.contextSizeOf(config(BASE_URL, "other-model", 200_000)),
        "同服务商换模型不受影响");

    ProviderContextLimits.resetForTesting(false);
    assertEquals(200_000, ConversationCompaction.contextSizeOf(config));
  }

  @Test
  void learnedLimitOnlyLowersConfiguredWindow() {
    ModelConfig config = config(BASE_URL, MODEL, 200_000);
    ProviderContextLimits.rememberProviderLimit(ProviderContextLimits.keyFor(config), 300_000);
    assertEquals(200_000, ConversationCompaction.contextSizeOf(config),
        "服务商标注更大时仍用用户配置的较小窗口");
  }
}
