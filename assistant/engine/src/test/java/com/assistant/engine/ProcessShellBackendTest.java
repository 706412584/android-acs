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

package com.assistant.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tom.rv2ide.ai.tool.ProcessTreeReaper;
import com.tom.rv2ide.ai.tool.ShellRequest;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/** {@link ProcessShellBackend} 的取消/超时子进程清理与 reader 生命周期。 */
final class ProcessShellBackendTest {

  @Test
  void cancelKillsChildProcessAndReadersExit() throws Exception {
    Assumptions.assumeTrue(ProcessTreeReaper.isSupported(), "需要 /proc（Linux/Android）");
    File pidFile = tempPidFile("process-cancel");
    Set<Long> readersBefore = drainThreadIds();
    try {
      ProcessShellBackend backend = new ProcessShellBackend();
      ShellRequest request =
          new ShellRequest(
              "sleep 30 & echo $! > " + quote(pidFile.getAbsolutePath()) + "; wait",
              "",
              30_000L,
              null,
              () -> pidFile.length() > 0);

      ShellRequest.ShellResult result =
          backend.execute(request, ShellRequest.ShellOutputSink.NOOP);

      assertEquals(-1, result.getExitCode());
      assertTrue(result.getStderr().contains("命令已取消"), result.getStderr());
      assertTrue(result.getStderr().contains("已清理"), result.getStderr());
      long childPid = readPid(pidFile);
      assertTrue(
          waitUntilGone(childPid, 3_000L),
          "取消后子进程 " + childPid + " 仍存活；stderr=" + result.getStderr());
      assertTrue(waitForDrainThreads(readersBefore, 2_000L), "shell-drain reader 线程未退出");
    } finally {
      pidFile.delete();
    }
  }

  @Test
  void timeoutKillsChildProcessAndReadersExit() throws Exception {
    Assumptions.assumeTrue(ProcessTreeReaper.isSupported(), "需要 /proc（Linux/Android）");
    File pidFile = tempPidFile("process-timeout");
    Set<Long> readersBefore = drainThreadIds();
    try {
      ProcessShellBackend backend = new ProcessShellBackend();
      ShellRequest request =
          new ShellRequest(
              "sleep 30 & echo $! > " + quote(pidFile.getAbsolutePath()) + "; wait",
              "",
              1_000L,
              null);

      long started = System.currentTimeMillis();
      ShellRequest.ShellResult result =
          backend.execute(request, ShellRequest.ShellOutputSink.NOOP);
      long elapsed = System.currentTimeMillis() - started;

      assertTrue(result.isTimedOut());
      assertEquals(-1, result.getExitCode());
      assertTrue(result.getStderr().contains("命令超时被终止"), result.getStderr());
      assertTrue(result.getStderr().contains("已清理"), result.getStderr());
      assertTrue(elapsed < 4_000L, "超时清理后应及时返回，实际 " + elapsed + "ms");
      long childPid = readPid(pidFile);
      assertTrue(
          waitUntilGone(childPid, 3_000L),
          "超时后子进程 " + childPid + " 仍存活；stderr=" + result.getStderr());
      assertTrue(waitForDrainThreads(readersBefore, 2_000L), "shell-drain reader 线程未退出");
    } finally {
      pidFile.delete();
    }
  }

  @Test
  void unrelatedProcessIsNotKilled() throws Exception {
    Assumptions.assumeTrue(ProcessTreeReaper.isSupported(), "需要 /proc（Linux/Android）");
    File pidFile = tempPidFile("process-unrelated");
    Process unrelated = new ProcessBuilder("/bin/sh", "-c", "sleep 30").start();
    long unrelatedPid = ProcessTreeReaper.pidOf(unrelated);
    assertTrue(unrelatedPid > 1);
    try {
      ProcessShellBackend backend = new ProcessShellBackend();
      ShellRequest request =
          new ShellRequest(
              "sleep 30 & echo $! > " + quote(pidFile.getAbsolutePath()) + "; wait",
              "",
              30_000L,
              null,
              () -> pidFile.length() > 0);
      backend.execute(request, ShellRequest.ShellOutputSink.NOOP);

      assertTrue(isAlive(unrelatedPid), "无关进程不应被清理");
    } finally {
      unrelated.destroyForcibly();
      pidFile.delete();
    }
  }

  @Test
  void stopsLeakingFileDescriptorsAcrossCancellations() throws Exception {
    Assumptions.assumeTrue(ProcessTreeReaper.isSupported(), "需要 /proc（Linux/Android）");
    ProcessShellBackend backend = new ProcessShellBackend();
    // 预热一次，排除首次启动的类加载/线程/管道分配噪声。
    cancelOnce(backend, tempPidFile("process-fd-warmup"));
    int baseline = fdCount();
    for (int i = 0; i < 3; i++) {
      cancelOnce(backend, tempPidFile("process-fd-" + i));
    }
    int after = fdCount();
    assertTrue(
        after - baseline <= 2,
        "多次取消后文件描述符增长过多：baseline=" + baseline + " after=" + after);
  }

  @Test
  void normalOutputStillWorks() throws Exception {
    Assumptions.assumeTrue(ProcessTreeReaper.isSupported(), "需要 /proc（Linux/Android）");
    ProcessShellBackend backend = new ProcessShellBackend();
    ShellRequest.ShellResult result =
        backend.execute(
            new ShellRequest("echo hello-shell", "", 5_000L, null),
            ShellRequest.ShellOutputSink.NOOP);
    assertEquals(0, result.getExitCode());
    assertTrue(result.getStdout().contains("hello-shell"), result.getStdout());
    assertFalse(result.getStderr().contains("命令超时被终止"), result.getStderr());
  }

  private static void cancelOnce(ProcessShellBackend backend, File pidFile) throws Exception {
    try {
      ShellRequest request =
          new ShellRequest(
              "sleep 30 & echo $! > " + quote(pidFile.getAbsolutePath()) + "; wait",
              "",
              30_000L,
              null,
              () -> pidFile.length() > 0);
      backend.execute(request, ShellRequest.ShellOutputSink.NOOP);
    } finally {
      pidFile.delete();
    }
  }

  private static int fdCount() {
    File dir = new File("/proc/self/fd");
    String[] names = dir.list();
    return names == null ? 0 : names.length;
  }

  private static Set<Long> drainThreadIds() {
    Set<Long> ids = new HashSet<Long>();
    for (Thread thread : Thread.getAllStackTraces().keySet()) {
      if (thread.isAlive() && "shell-drain".equals(thread.getName())) {
        ids.add(thread.getId());
      }
    }
    return ids;
  }

  private static boolean waitForDrainThreads(Set<Long> before, long timeoutMs)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while (System.currentTimeMillis() < deadline) {
      boolean anyNew = false;
      for (Thread thread : Thread.getAllStackTraces().keySet()) {
        if (thread.isAlive()
            && "shell-drain".equals(thread.getName())
            && !before.contains(thread.getId())) {
          anyNew = true;
          break;
        }
      }
      if (!anyNew) {
        return true;
      }
      Thread.sleep(25L);
    }
    return false;
  }

  private static File tempPidFile(String prefix) throws IOException {
    File file = File.createTempFile(prefix, ".pid");
    assertTrue(file.delete());
    file.deleteOnExit();
    return file;
  }

  private static String quote(String value) {
    return "'" + value.replace("'", "'\\''") + "'";
  }

  private static long readPid(File file) throws Exception {
    long deadline = System.currentTimeMillis() + 3_000L;
    while (System.currentTimeMillis() < deadline) {
      if (file.length() > 0) {
        String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
        if (!text.isEmpty()) {
          return Long.parseLong(text.split("\\s+")[0]);
        }
      }
      Thread.sleep(20L);
    }
    throw new AssertionError("pid 文件未写入：" + file);
  }

  private static boolean isAlive(long pid) {
    return ProcessTreeReaper.isSupported() && readStat(pid) != null && isRunningStat(readStat(pid));
  }

  private static boolean isRunningStat(String stat) {
    if (stat == null) {
      return false;
    }
    int end = stat.lastIndexOf(')');
    if (end < 0) {
      return false;
    }
    String[] fields = stat.substring(end + 1).trim().split("\\s+");
    return fields.length > 0 && !"Z".equals(fields[0]);
  }

  private static boolean waitUntilGone(long pid, long timeoutMs) throws InterruptedException {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while (System.currentTimeMillis() < deadline) {
      if (!isAlive(pid)) {
        return true;
      }
      Thread.sleep(25L);
    }
    return false;
  }

  private static String readStat(long pid) {
    File file = new File("/proc/" + pid + "/stat");
    if (!file.canRead()) {
      return null;
    }
    try {
      return new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
    } catch (IOException e) {
      return null;
    }
  }
}
