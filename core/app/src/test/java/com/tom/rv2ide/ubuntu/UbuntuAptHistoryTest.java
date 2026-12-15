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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** apt 快照与 JSONL 历史的纯文件格式测试。 */
public class UbuntuAptHistoryTest {

  @Rule public TemporaryFolder tmp = new TemporaryFolder();

  @Test
  public void historyEntryRoundTripAndFormatting() throws Exception {
    JSONObject entry =
        UbuntuAptHistory.createEntry(
            "install", Arrays.asList("curl", "vim"), 1700000000000L, 0, true, "/tmp/snap.txt");
    assertEquals("install", entry.getString("action"));
    assertEquals(1700000000000L, entry.getLong("timestamp"));
    assertEquals(0, entry.getInt("exitCode"));
    assertTrue(entry.getBoolean("success"));
    assertEquals("/tmp/snap.txt", entry.getString("snapshotFile"));
    assertEquals(Arrays.asList("curl", "vim"), UbuntuAptHistory.packagesOf(entry));

    String formatted = UbuntuAptHistory.formatEntry(entry);
    assertTrue(formatted.contains("install"));
    assertTrue(formatted.contains("成功"));
    assertTrue(formatted.contains("curl vim"));
    assertTrue(formatted.contains("snap.txt"));
  }

  @Test
  public void appendHistoryAndReadLastN() throws Exception {
    File history = UbuntuAptHistory.historyFile(tmp.getRoot());
    assertEquals(UbuntuAptHistory.ubuntuDir(tmp.getRoot()), history.getParentFile());
    assertEquals(UbuntuAptHistory.HISTORY_FILE, history.getName());

    UbuntuAptHistory.appendHistory(
        history, UbuntuAptHistory.createEntry("update", Collections.emptyList(), 1000L, 0, true, ""));
    UbuntuAptHistory.appendHistory(
        history,
        UbuntuAptHistory.createEntry("install", Collections.singletonList("curl"), 2000L, 0, true, "a.txt"));
    UbuntuAptHistory.appendHistory(
        history,
        UbuntuAptHistory.createEntry("remove", Collections.singletonList("vim"), 3000L, 100, false, "b.txt"));

    // 损坏行应被跳过，不影响前后有效记录。
    try (FileOutputStream out = new FileOutputStream(history, true)) {
      out.write("\nnot json\n".getBytes(StandardCharsets.UTF_8));
    }

    List<JSONObject> lastTwo = UbuntuAptHistory.readHistory(history, 2);
    assertEquals(2, lastTwo.size());
    assertEquals("install", lastTwo.get(0).getString("action"));
    assertEquals("remove", lastTwo.get(1).getString("action"));
    assertFalse(lastTwo.get(1).getBoolean("success"));
    assertEquals(100, lastTwo.get(1).getInt("exitCode"));

    List<JSONObject> all = UbuntuAptHistory.readHistory(history, 10);
    assertEquals(3, all.size());
    assertEquals("update", all.get(0).getString("action"));
  }

  @Test
  public void readMissingHistoryReturnsEmpty() {
    assertTrue(UbuntuAptHistory.readHistory(new File(tmp.getRoot(), "missing.jsonl"), 5).isEmpty());
  }

  @Test
  public void snapshotsWriteAndResolveLatestOrNamed() throws Exception {
    File snapshotsDir = UbuntuAptHistory.snapshotsDir(tmp.getRoot());
    assertNull(UbuntuAptHistory.latestSnapshot(snapshotsDir));

    File first = UbuntuAptHistory.writeSnapshot(snapshotsDir, 1000L, "curl install\n");
    File second = UbuntuAptHistory.writeSnapshot(snapshotsDir, 2000L, "curl install\nvim install\n");
    assertEquals("1000.txt", first.getName());
    assertEquals("2000.txt", second.getName());
    assertNotNull(UbuntuAptHistory.latestSnapshot(snapshotsDir));
    assertEquals(second, UbuntuAptHistory.latestSnapshot(snapshotsDir));

    // 空参数 → 最新快照；文件名（带/不带 .txt）与绝对路径均可解析。
    assertEquals(second, UbuntuAptHistory.resolveSnapshot(snapshotsDir, null));
    assertEquals(second, UbuntuAptHistory.resolveSnapshot(snapshotsDir, ""));
    assertEquals(first, UbuntuAptHistory.resolveSnapshot(snapshotsDir, "1000.txt"));
    assertEquals(first, UbuntuAptHistory.resolveSnapshot(snapshotsDir, "1000"));
    assertEquals(first, UbuntuAptHistory.resolveSnapshot(snapshotsDir, first.getAbsolutePath()));
    assertNull(UbuntuAptHistory.resolveSnapshot(snapshotsDir, "does-not-exist"));

    // 不允许读取快照目录以外的任意文件（防止模型通过 rollback snapshot 指向其他文件）。
    File outside = new File(tmp.getRoot(), "outside.txt");
    java.nio.file.Files.write(outside.toPath(), "evil install\n".getBytes("UTF-8"));
    assertNull(UbuntuAptHistory.resolveSnapshot(snapshotsDir, outside.getAbsolutePath()));
    assertNull(UbuntuAptHistory.resolveSnapshot(snapshotsDir, "../outside.txt"));
  }
}
