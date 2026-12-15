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

package com.tom.rv2ide.ai.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/** {@link ProcessTreeReaper} 的令牌匹配、进程收集、终止顺序与真实 /proc 行为。 */
final class ProcessTreeReaperTest {

  private static String stat(int pid, int ppid, long startTicks, String state) {
    StringBuilder sb = new StringBuilder();
    sb.append(pid).append(" (test) ").append(state).append(' ').append(ppid);
    // state 是第 3 项、ppid 第 4 项、starttime 第 22 项：还差 17 个占位字段。
    for (int i = 0; i < 17; i++) {
      sb.append(" 0");
    }
    sb.append(' ').append(startTicks);
    sb.append(" 0 0");
    return sb.toString();
  }

  /** 内存里的 /proc 视图：signal 只记录并在 SIGKILL 时把进程标成僵尸。 */
  private static final class FakeProc implements ProcessTreeReaper.Proc {
    final Map<Integer, String> stats = new HashMap<Integer, String>();
    final Map<Integer, String> envs = new HashMap<Integer, String>();
    final List<String> signals = new ArrayList<String>();
    final List<Long> sleeps = new ArrayList<Long>();
    final boolean ignoreTerm;

    FakeProc(boolean ignoreTerm) {
      this.ignoreTerm = ignoreTerm;
    }

    @Override
    public int selfPid() {
      return 1;
    }

    @Override
    public List<Integer> listPids() {
      return new ArrayList<Integer>(stats.keySet());
    }

    @Override
    public String statOf(int pid) {
      return stats.get(pid);
    }

    @Override
    public String environOf(int pid) {
      return envs.get(pid);
    }

    @Override
    public void signal(List<Integer> pids, int signal) {
      signals.add(signal + ":" + pids);
      if (signal == ProcessTreeReaper.SIGKILL || (signal == ProcessTreeReaper.SIGTERM && !ignoreTerm)) {
        for (int pid : pids) {
          String old = stats.get(pid);
          if (old != null) {
            stats.put(pid, old.replace(") S ", ") Z "));
          }
        }
      }
    }

    @Override
    public void sleep(long ms) {
      sleeps.add(ms);
    }
  }

  @Test
  void hasTokenMatchesWholeEnvironmentEntryOnly() {
    String token = "abc-123";
    assertTrue(ProcessTreeReaper.hasToken("ACS_SHELL_TOKEN=abc-123", token));
    assertTrue(ProcessTreeReaper.hasToken("PATH=/bin\0ACS_SHELL_TOKEN=abc-123\0HOME=/", token));
    assertTrue(ProcessTreeReaper.hasToken("A=1\0ACS_SHELL_TOKEN=abc-123", token));
    assertFalse(ProcessTreeReaper.hasToken("ACS_SHELL_TOKEN=abc-1234", token));
    assertFalse(ProcessTreeReaper.hasToken("XACS_SHELL_TOKEN=abc-123", token));
    assertFalse(ProcessTreeReaper.hasToken("ACS_SHELL_TOKEN=other", token));
    assertFalse(ProcessTreeReaper.hasToken(null, token));
    assertFalse(ProcessTreeReaper.hasToken("", token));
  }

  @Test
  void collectsSubtreeAndTokenProcessesButNotUnrelated() {
    FakeProc proc = new FakeProc(false);
    proc.stats.put(100, stat(100, 1, 50L, "S"));
    proc.stats.put(101, stat(101, 100, 51L, "S"));
    proc.stats.put(102, stat(102, 101, 52L, "S"));
    proc.stats.put(200, stat(200, 1, 60L, "S"));
    proc.stats.put(300, stat(300, 1, 70L, "S"));
    proc.envs.put(200, "PATH=/bin\0ACS_SHELL_TOKEN=tok\0");

    List<Integer> targets =
        ProcessTreeReaper.collectTargets("tok", 100, 50L, proc, proc.selfPid());

    assertTrue(targets.containsAll(Arrays.asList(100, 101, 102, 200)), targets.toString());
    assertFalse(targets.contains(300), "无关进程不应被收集");
    assertFalse(targets.contains(1), "不应对 self/init 动手");
    assertTrue(
        targets.indexOf(102) < targets.indexOf(101) || targets.indexOf(101) < targets.indexOf(100),
        "子进程应排在父进程前面：" + targets);
    assertTrue(targets.indexOf(101) < targets.indexOf(100), targets.toString());
  }

  @Test
  void ignoresSubtreeWhenRootPidWasReused() {
    FakeProc proc = new FakeProc(false);
    proc.stats.put(100, stat(100, 1, 999L, "S"));
    proc.stats.put(101, stat(101, 100, 1000L, "S"));
    List<Integer> targets =
        ProcessTreeReaper.collectTargets("tok", 100, 50L, proc, proc.selfPid());
    assertFalse(targets.contains(100), "启动时刻不符，不能按子树误杀");
    assertFalse(targets.contains(101), "启动时刻不符，不应带走复用 pid 的子进程");
  }

  @Test
  void reapsTreeWithTermThenKillAndConfirmsClean() {
    FakeProc proc = new FakeProc(true); // 忽略 SIGTERM，验证宽限期后补 SIGKILL
    proc.stats.put(100, stat(100, 1, 50L, "S"));
    proc.stats.put(101, stat(101, 100, 51L, "S"));
    proc.stats.put(200, stat(200, 1, 60L, "S"));
    proc.envs.put(200, "ACS_SHELL_TOKEN=tok");

    ProcessTreeReaper.CleanupReport report =
        ProcessTreeReaper.reapInternal("tok", 100, 50L, 0L, proc);

    assertEquals(3, report.getFound(), "100/101/200 都应纳入");
    assertTrue(report.isConfirmed(), report.diagnostic());
    assertEquals(0, report.getRemaining());
    assertTrue(report.diagnostic().contains("已清理 3"), report.diagnostic());
    assertTrue(proc.signals.stream().anyMatch(s -> s.startsWith("15:")), proc.signals.toString());
    assertTrue(proc.signals.stream().anyMatch(s -> s.startsWith("9:")), proc.signals.toString());
    assertTrue(proc.signals.toString().contains("100") || proc.signals.toString().contains("101"));
    for (String signal : proc.signals) {
      assertFalse(signal.contains("300"), "无关进程不应收到信号：" + signal);
    }
  }

  @Test
  void reportsCleanWhenNothingToReap() {
    FakeProc proc = new FakeProc(false);
    proc.stats.put(300, stat(300, 1, 70L, "S"));
    ProcessTreeReaper.CleanupReport report =
        ProcessTreeReaper.reapInternal("tok", -1, -1L, 0L, proc);
    assertTrue(report.isConfirmed());
    assertEquals(0, report.getFound());
    assertEquals("无残留子进程", report.diagnostic());
    assertTrue(proc.signals.isEmpty());
  }

  @Test
  void parsesRootCleanupScriptReport() {
    ProcessTreeReaper.CleanupReport ok =
        ProcessTreeReaper.parseRootReport("noise\nACS_REAPER found=2 remaining=0\n");
    assertTrue(ok.isConfirmed());
    assertEquals(2, ok.getFound());
    assertEquals(0, ok.getRemaining());
    assertTrue(ok.diagnostic().contains("已清理 2"), ok.diagnostic());

    ProcessTreeReaper.CleanupReport partial =
        ProcessTreeReaper.parseRootReport("ACS_REAPER found=2 remaining=1");
    assertFalse(partial.isConfirmed());
    assertTrue(partial.diagnostic().contains("仍有 1 个残留进程"), partial.diagnostic());

    ProcessTreeReaper.CleanupReport missing = ProcessTreeReaper.parseRootReport("sh: error");
    assertFalse(missing.isConfirmed());
    assertTrue(missing.diagnostic().contains("未确认"), missing.diagnostic());
  }

  @Test
  void rootCleanupScriptScansTokenAndReportsSummary() {
    String script = ProcessTreeReaper.rootCleanupScript("abc-123");
    assertTrue(script.contains("ACS_SHELL_TOKEN=abc-123"));
    assertTrue(script.contains("ACS_REAPER found="));
    assertTrue(script.contains("/proc/[0-9]*/environ"));
    assertTrue(script.contains("kill -9"));
  }

  @Test
  void realProcReapsChildAndSparesUnrelated() throws Exception {
    Assumptions.assumeTrue(ProcessTreeReaper.isSupported(), "需要 /proc（Linux/Android）");
    String token = ProcessTreeReaper.newToken();
    File pidFile = tempPidFile("reaper-real");
    Process childHost = null;
    Process unrelated = null;
    try {
      ProcessBuilder pb =
          new ProcessBuilder(
              "/bin/sh",
              "-c",
              "sleep 30 & echo $! > " + shellQuote(pidFile.getAbsolutePath()) + "; wait");
      pb.environment().put(ProcessTreeReaper.TOKEN_ENV, token);
      childHost = pb.start();
      long childPid = readPid(pidFile);

      unrelated = new ProcessBuilder("/bin/sh", "-c", "sleep 30").start();
      long unrelatedPid = ProcessTreeReaper.pidOf(unrelated);
      assertTrue(unrelatedPid > 1);

      ProcessTreeReaper.CleanupReport report =
          ProcessTreeReaper.reap(token, childHost, 200L);
      assertTrue(report.isConfirmed(), report.diagnostic());
      assertTrue(report.getFound() >= 1, "至少应发现后台 sleep");
      assertTrue(waitUntilGone(childPid, 3_000L), "子进程应被清理");
      assertTrue(isAlive(unrelatedPid), "无关进程不应被清理");
      unrelated.getInputStream().close();
      childHost.getInputStream().close();
    } finally {
      if (childHost != null) {
        childHost.destroyForcibly();
      }
      if (unrelated != null) {
        unrelated.destroyForcibly();
      }
      pidFile.delete();
    }
  }

  @Test
  void reapsAdoptedOrphanUsingToken() throws Exception {
    Assumptions.assumeTrue(ProcessTreeReaper.isSupported(), "需要 /proc（Linux/Android）");
    String token = ProcessTreeReaper.newToken();
    File pidFile = tempPidFile("reaper-orphan");
    // 父 shell 立刻退出，sleep 会被 init 收养；ppid 子树抓不到，只能靠令牌。
    ProcessBuilder pb =
        new ProcessBuilder(
            "/bin/sh",
            "-c",
            "sleep 30 & echo $! > " + shellQuote(pidFile.getAbsolutePath()) + "; exit 0");
    pb.environment().put(ProcessTreeReaper.TOKEN_ENV, token);
    Process exited = pb.start();
    exited.getInputStream().close();
    assertTrue(exited.waitFor(3, java.util.concurrent.TimeUnit.SECONDS));
    long orphanPid = readPid(pidFile);
    assertTrue(isAlive(orphanPid), "孤儿进程应仍在运行");

    ProcessTreeReaper.CleanupReport report = ProcessTreeReaper.reap(token, exited, 200L);

    assertTrue(report.isConfirmed(), report.diagnostic());
    assertTrue(waitUntilGone(orphanPid, 3_000L), "孤儿进程应被令牌清理");
  }

  private static File tempPidFile(String prefix) throws IOException {
    File file = File.createTempFile(prefix, ".pid");
    assertTrue(file.delete());
    file.deleteOnExit();
    return file;
  }

  private static String shellQuote(String value) {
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
    return ProcessTreeReaper.isRunning(readStat(pid));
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
