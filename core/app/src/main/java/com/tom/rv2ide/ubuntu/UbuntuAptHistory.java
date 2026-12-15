/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ubuntu;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * apt 快照与操作历史的文件格式/读写（纯 Java，无 Android 依赖，可单测）。
 *
 * <p>快照放在 `filesDir/ubuntu/apt-snapshots/<timestamp>.txt`，内容是
 * `dpkg --get-selections` 的原始输出；历史是 append-only JSONL
 * `filesDir/ubuntu/apt-history.jsonl`，每行一个 JSON 对象，字段：
 * `action`、`packages`、`timestamp`、`exitCode`、`success`、`snapshotFile`。
 */
public final class UbuntuAptHistory {

  public static final String UBUNTU_DIR = "ubuntu";
  public static final String SNAPSHOTS_DIR = "apt-snapshots";
  public static final String HISTORY_FILE = "apt-history.jsonl";

  private UbuntuAptHistory() {}

  public static File ubuntuDir(File filesDir) {
    return new File(filesDir, UBUNTU_DIR);
  }

  public static File snapshotsDir(File filesDir) {
    return new File(ubuntuDir(filesDir), SNAPSHOTS_DIR);
  }

  public static File historyFile(File filesDir) {
    return new File(ubuntuDir(filesDir), HISTORY_FILE);
  }

  public static String snapshotFileName(long timestampMs) {
    return timestampMs + ".txt";
  }

  /** 把截图内容写入快照目录，并返回落盘文件。 */
  public static File writeSnapshot(File snapshotsDir, long timestampMs, String content)
      throws IOException {
    if (!snapshotsDir.exists() && !snapshotsDir.mkdirs()) {
      throw new IOException("无法创建快照目录: " + snapshotsDir.getAbsolutePath());
    }
    String base = snapshotFileName(timestampMs);
    File file = new File(snapshotsDir, base);
    int suffix = 1;
    while (file.exists()) {
      String stem = base.substring(0, base.length() - ".txt".length());
      file = new File(snapshotsDir, stem + "-" + suffix + ".txt");
      suffix++;
    }
    try (OutputStreamWriter writer =
        new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
      writer.write(content == null ? "" : content);
    }
    return file;
  }

  public static JSONObject createEntry(
      String action,
      List<String> packages,
      long timestampMs,
      int exitCode,
      boolean success,
      String snapshotFile) {
    JSONObject entry = new JSONObject();
    try {
      entry.put("action", action == null ? "" : action);
      JSONArray array = new JSONArray();
      if (packages != null) {
        for (String pkg : packages) {
          if (pkg != null && !pkg.isEmpty()) {
            array.put(pkg);
          }
        }
      }
      entry.put("packages", array);
      entry.put("timestamp", timestampMs);
      entry.put("exitCode", exitCode);
      entry.put("success", success);
      entry.put("snapshotFile", snapshotFile == null ? "" : snapshotFile);
    } catch (JSONException ignored) {
      // 只写入字符串/布尔/有限长整型，不会走到这里。
    }
    return entry;
  }

  /** 追加一行 JSONL，必要时创建父目录。 */
  public static void appendHistory(File historyFile, JSONObject entry) throws IOException {
    File parent = historyFile.getParentFile();
    if (parent != null && !parent.exists() && !parent.mkdirs()) {
      throw new IOException("无法创建历史目录: " + parent.getAbsolutePath());
    }
    try (BufferedWriter writer =
        new BufferedWriter(
            new OutputStreamWriter(new FileOutputStream(historyFile, true), StandardCharsets.UTF_8))) {
      writer.write(entry.toString());
      writer.newLine();
    }
  }

  /** 读取最近 [maxEntries] 条历史（按时间先后返回，损坏行跳过）。 */
  public static List<JSONObject> readHistory(File historyFile, int maxEntries) {
    List<JSONObject> result = new ArrayList<>();
    if (historyFile == null || !historyFile.isFile()) {
      return result;
    }
    Deque<JSONObject> tail = new ArrayDeque<>();
    try (BufferedReader reader =
        new BufferedReader(
            new InputStreamReader(new FileInputStream(historyFile), StandardCharsets.UTF_8))) {
      String line;
      while ((line = reader.readLine()) != null) {
        line = line.trim();
        if (line.isEmpty()) {
          continue;
        }
        try {
          JSONObject entry = new JSONObject(line);
          if (maxEntries > 0 && tail.size() >= maxEntries) {
            tail.removeFirst();
          }
          tail.addLast(entry);
        } catch (JSONException ignored) {
          // 跳过损坏行，不影响其余历史。
        }
      }
    } catch (IOException ignored) {
      // 读取失败按没有历史处理。
    }
    result.addAll(tail);
    return result;
  }

  public static List<String> packagesOf(JSONObject entry) {
    List<String> list = new ArrayList<>();
    if (entry == null) {
      return list;
    }
    JSONArray array = entry.optJSONArray("packages");
    if (array != null) {
      for (int i = 0; i < array.length(); i++) {
        String value = array.optString(i, "").trim();
        if (!value.isEmpty()) {
          list.add(value);
        }
      }
    }
    return list;
  }

  /** 最新的一份快照：按文件名里的时间戳排序，解析不了时退回文件修改时间。 */
  public static File latestSnapshot(File snapshotsDir) {
    if (snapshotsDir == null || !snapshotsDir.isDirectory()) {
      return null;
    }
    File[] files = snapshotsDir.listFiles((dir, name) -> name.endsWith(".txt"));
    if (files == null || files.length == 0) {
      return null;
    }
    Arrays.sort(
        files,
        (a, b) -> {
          int byTime = Long.compare(snapshotTimestamp(b), snapshotTimestamp(a));
          if (byTime != 0) {
            return byTime;
          }
          return b.getName().compareTo(a.getName());
        });
    return files[0];
  }

  private static long snapshotTimestamp(File file) {
    String name = file.getName();
    if (name.endsWith(".txt")) {
      name = name.substring(0, name.length() - ".txt".length());
    }
    int dash = name.indexOf('-');
    String head = dash > 0 ? name.substring(0, dash) : name;
    try {
      return Long.parseLong(head);
    } catch (NumberFormatException ignored) {
      return file.lastModified();
    }
  }

  /**
   * 解析回滚快照：为空时取最新；否则支持文件名（可省略 .txt）或快照目录内的绝对路径。
   *
   * <p>不允许任意绝对路径/`..` 穿越：模型给出的快照名不能读取快照目录以外的文件。
   *
   * @return 存在的快照文件；找不到或越界返回 null
   */
  public static File resolveSnapshot(File snapshotsDir, String nameOrPath) {
    if (nameOrPath == null || nameOrPath.trim().isEmpty()) {
      return latestSnapshot(snapshotsDir);
    }
    if (snapshotsDir == null) {
      return null;
    }
    String value = nameOrPath.trim();
    File base;
    try {
      base = snapshotsDir.getCanonicalFile();
    } catch (IOException e) {
      return null;
    }
    java.util.List<File> candidates = new java.util.ArrayList<File>();
    File direct = new File(value);
    if (direct.isAbsolute()) {
      candidates.add(direct);
    } else {
      candidates.add(new File(snapshotsDir, value));
      if (!value.endsWith(".txt")) {
        candidates.add(new File(snapshotsDir, value + ".txt"));
      }
    }
    for (File candidate : candidates) {
      if (!candidate.isFile()) {
        continue;
      }
      try {
        File canonical = candidate.getCanonicalFile();
        if (canonical.getParentFile() != null
            && canonical.getParentFile().equals(base)
            && canonical.getName().endsWith(".txt")) {
          return candidate;
        }
      } catch (IOException ignored) {
        // 无法解析真实路径时视为不可用
      }
    }
    return null;
  }

  /** 把一条历史格式化成便于模型阅读的单行文本。 */
  public static String formatEntry(JSONObject entry) {
    if (entry == null) {
      return "";
    }
    String action = entry.optString("action", "?");
    long timestamp = entry.optLong("timestamp", 0L);
    String time =
        new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            .format(new Date(timestamp > 0 ? timestamp : System.currentTimeMillis()));
    boolean success = entry.optBoolean("success", false);
    int exitCode = entry.optInt("exitCode", -1);
    List<String> packages = packagesOf(entry);
    String snapshot = entry.optString("snapshotFile", "");
    StringBuilder sb = new StringBuilder();
    sb.append('[')
        .append(time)
        .append("] ")
        .append(action)
        .append(' ')
        .append(success ? "成功" : "失败")
        .append(" exit=")
        .append(exitCode);
    if (!packages.isEmpty()) {
      sb.append(" packages=").append(String.join(" ", packages));
    }
    if (snapshot != null && !snapshot.isEmpty()) {
      sb.append(" snapshot=").append(new File(snapshot).getName());
    }
    return sb.toString();
  }
}
