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

import com.tom.rv2ide.ai.protocol.ModelConfig;
import com.tom.rv2ide.ai.protocol.ModelContextParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.json.JSONObject;

/**
 * 服务商在「上下文超限」错误里声明的真实窗口上限（对齐 cc-haha
 * {@code providerContextLimitCache.ts} + {@code utils/context.ts}）。
 *
 * <p><b>为什么需要它</b>：用户给模型配的窗口（或协议层默认值）常常大于中转/服务商
 * 实际允许的上限。只靠本地估算，自动压缩阈值会一直高于真实墙——每次都是请求被拒
 * 才知道超了。一旦一次「压缩后重试」被服务商接受，就证明它在错误里说出的上限是真的：
 * 记住它（进程内 + 落盘），之后的压缩阈值与 UI 占用都按
 * {@code min(配置窗口, 已学上限)} 计算，不用每个会话都去撞一次墙。
 *
 * <p><b>持久化格式</b>（{@code version:1}，键是 provider key 的 SHA-256 摘要）：
 * <pre>
 * {"version":1,"entries":{"&lt;sha256&gt;":{"limit":80000,"updatedAt":1700000000000}}}
 * </pre>
 * 摘要存键是为了不把可能含凭据/内网主机的 baseUrl 写进文件（cc-haha 同款）。
 * TTL {@link #TTL_MS} 后条目失效（服务商也可能调大上限）；写入取旧值与新值的较小者
 * （多进程并发时宁可保守），原子替换；文件损坏/不可读一律当空——缓存只用来省一次
 * 重新学习，绝不值得为它失败。
 */
public final class ProviderContextLimits {

  /** 已学上限的有效期：7 天（cc-haha PROVIDER_CONTEXT_LIMIT_TTL_MS）。 */
  public static final long TTL_MS = 7L * 24 * 60 * 60 * 1000L;

  /** 小于此规模的被拒请求不能用来推断窗口（cc-haha MODEL_CONTEXT_WINDOW_MIN）。 */
  public static final int MIN_CONTEXT_WINDOW = 16_000;

  private static final int FILE_VERSION = 1;

  private static final class Entry {
    final int limit;
    final long updatedAt;

    Entry(int limit, long updatedAt) {
      this.limit = limit;
      this.updatedAt = updatedAt;
    }
  }

  /** 本进程内记住的上限（key → limit）。 */
  private static final Map<String, Integer> inProcess = new HashMap<>();

  /** 本进程写过的文件，供测试 reset 精确清理。 */
  private static final Set<Path> writtenPaths = new LinkedHashSet<>();

  /** 落盘文件位置；null = 仅进程内（测试或未配置）。 */
  private static Path storagePath;

  /** 按路径缓存的磁盘读取结果（进程内读一次，cc-haha loadEntries 同款）。 */
  private static Path cachedPath;
  private static Map<String, Entry> cachedEntries;

  private ProviderContextLimits() {}

  /**
   * 设置持久化文件位置。App 在编排器构造时指向 {@code filesDir/ai/provider-context-limits.json}；
   * 传 null 关闭落盘。
   */
  public static synchronized void configureStorage(Path path) {
    Path normalized = path == null ? null : path.toAbsolutePath();
    if (!Objects.equals(storagePath, normalized)) {
      storagePath = normalized;
      cachedPath = null;
      cachedEntries = null;
    }
  }

  /**
   * 同一模型名可以到达不同服务商（baseUrl 不同），各家的上限互不影响。
   * 用 baseUrl + NUL + 发往 API 的 modelId（去本地窗口后缀）作为 key。
   */
  public static String keyFor(ModelConfig config) {
    if (config == null) {
      return "";
    }
    String baseUrl = config.getBaseUrl() == null ? "" : config.getBaseUrl().trim();
    String model = ModelContextParser.apiModelId(config);
    return baseUrl + String.valueOf((char) 0) + model;
  }

  /** 记住一次服务商确认（重试被接受）的上限。永不抛异常。 */
  public static synchronized void rememberProviderLimit(String key, int limit) {
    rememberProviderLimit(key, limit, System.currentTimeMillis());
  }

  static synchronized void rememberProviderLimit(String key, int limit, long now) {
    if (key == null || key.isEmpty() || limit <= 0) {
      return;
    }
    Integer known = inProcess.get(key);
    inProcess.put(key, known == null ? limit : Math.min(known, limit));
    persist(key, limit, now);
  }

  /** 该 key 的已学上限；未知返回 -1。同 key 的进程内与磁盘值取较小者。 */
  public static synchronized int reportedLimit(String key) {
    return reportedLimit(key, System.currentTimeMillis());
  }

  static synchronized int reportedLimit(String key, long now) {
    if (key == null || key.isEmpty()) {
      return -1;
    }
    Integer memory = inProcess.get(key);
    Integer persisted = readPersisted(key, now);
    if (memory == null) {
      return persisted == null ? -1 : persisted;
    }
    if (persisted == null) {
      return memory;
    }
    return Math.min(memory, persisted);
  }

  /**
   * 供测试模拟「新进程」：清掉内存与读缓存；{@code keepPersisted} 为 false 时
   * 还删掉本进程写过的文件。
   */
  public static synchronized void resetForTesting() {
    resetForTesting(false);
  }

  public static synchronized void resetForTesting(boolean keepPersisted) {
    inProcess.clear();
    cachedPath = null;
    cachedEntries = null;
    if (keepPersisted) {
      return;
    }
    for (Path path : writtenPaths) {
      try {
        Files.deleteIfExists(path);
      } catch (IOException | RuntimeException ignored) {
        // 只是测试清理，删不掉也无碍。
      }
    }
    writtenPaths.clear();
  }

  /** 读取磁盘条目（带进程内缓存）。 */
  static synchronized Integer readPersisted(String key, long now) {
    Path path = storagePath;
    if (path == null) {
      return null;
    }
    Map<String, Entry> entries = loadCachedEntries(path);
    Entry entry = entries.get(storedKey(key));
    if (entry == null || !isFresh(entry, now)) {
      return null;
    }
    return entry.limit;
  }

  /** 写入磁盘条目（合并：同 key 取较小 limit；过期条目丢弃）。 */
  static synchronized void persist(String key, int limit, long now) {
    Path path = storagePath;
    if (path == null) {
      return;
    }
    Path temporary = null;
    try {
      Map<String, Entry> entries = new LinkedHashMap<>();
      for (Map.Entry<String, Entry> entry : readEntries(path).entrySet()) {
        if (isFresh(entry.getValue(), now)) {
          entries.put(entry.getKey(), entry.getValue());
        }
      }
      String stored = storedKey(key);
      Entry known = entries.get(stored);
      entries.put(stored, known != null && known.limit < limit ? known : new Entry(limit, now));

      Path parent = path.getParent();
      if (parent != null) {
        Files.createDirectories(parent);
      }
      temporary =
          path.resolveSibling(path.getFileName().toString() + "." + UUID.randomUUID() + ".tmp");
      Files.write(temporary, toJson(entries).getBytes(StandardCharsets.UTF_8));
      trySetOwnerOnly(temporary);
      try {
        Files.move(
            temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
      }
      temporary = null;
      writtenPaths.add(path);
      cachedPath = path;
      cachedEntries = entries;
    } catch (Exception e) {
      // 缓存只是省一次重学，写入失败不影响主流程（cc-haha 同语义）。
      if (temporary != null) {
        try {
          Files.deleteIfExists(temporary);
        } catch (IOException | RuntimeException ignored) {
        }
      }
    }
  }

  private static Map<String, Entry> loadCachedEntries(Path path) {
    if (path.equals(cachedPath) && cachedEntries != null) {
      return cachedEntries;
    }
    Map<String, Entry> entries = readEntries(path);
    cachedPath = path;
    cachedEntries = entries;
    return entries;
  }

  private static Map<String, Entry> readEntries(Path path) {
    try {
      if (!Files.isRegularFile(path)) {
        return new LinkedHashMap<>();
      }
      String raw = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
      JSONObject root = new JSONObject(raw);
      if (root.optInt("version", -1) != FILE_VERSION) {
        return new LinkedHashMap<>();
      }
      JSONObject entriesJson = root.optJSONObject("entries");
      if (entriesJson == null) {
        return new LinkedHashMap<>();
      }
      Map<String, Entry> entries = new LinkedHashMap<>();
      Iterator<String> keys = entriesJson.keys();
      while (keys.hasNext()) {
        String key = keys.next();
        JSONObject object = entriesJson.optJSONObject(key);
        if (object == null) {
          continue;
        }
        int limit = object.optInt("limit", -1);
        long updatedAt = object.optLong("updatedAt", -1L);
        if (limit <= 0 || updatedAt <= 0) {
          continue;
        }
        entries.put(key, new Entry(limit, updatedAt));
      }
      return entries;
    } catch (Exception e) {
      return new LinkedHashMap<>();
    }
  }

  private static String toJson(Map<String, Entry> entries) {
    JSONObject root = new JSONObject();
    try {
      root.put("version", FILE_VERSION);
      JSONObject entriesJson = new JSONObject();
      for (Map.Entry<String, Entry> entry : entries.entrySet()) {
        JSONObject object = new JSONObject();
        object.put("limit", entry.getValue().limit);
        object.put("updatedAt", entry.getValue().updatedAt);
        entriesJson.put(entry.getKey(), object);
      }
      root.put("entries", entriesJson);
    } catch (org.json.JSONException e) {
      // JSONObject 的 put 在 org.json 实现里可能声明受检异常；键值都合法，不会到这里。
      throw new IllegalStateException(e);
    }
    return root.toString();
  }

  private static boolean isFresh(Entry entry, long now) {
    return now - entry.updatedAt < TTL_MS;
  }

  static String storedKey(String key) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(key.getBytes(StandardCharsets.UTF_8));
      StringBuilder out = new StringBuilder(hash.length * 2);
      for (byte b : hash) {
        out.append(Character.forDigit((b >> 4) & 0xF, 16));
        out.append(Character.forDigit(b & 0xF, 16));
      }
      return out.toString();
    } catch (Exception e) {
      // SHA-256 是 JVM 必备算法；退化成原键仍能工作。
      return key;
    }
  }

  private static void trySetOwnerOnly(Path path) {
    try {
      Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
    } catch (Exception ignored) {
      // 非 POSIX 文件系统（或 Android 上的限制）忽略，不影响内容。
    }
  }
}
