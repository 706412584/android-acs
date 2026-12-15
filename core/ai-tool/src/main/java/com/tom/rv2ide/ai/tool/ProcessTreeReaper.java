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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 清理一次 shell 命令派生的整棵进程树。
 *
 * <p><b>为什么需要它</b>：{@code Process.destroyForcibly()} 只能结束直接持有的进程。
 * {@code sh -c "sleep 100 & ..."} 这类命令的后代在父 shell 退出后会被 init 收养，
 * 单靠 ppid 遍历抓不到；它们会继续占着 CPU、内存与 stdout/stderr 管道写端，
 * 让后端的 reader 线程长期阻塞。
 *
 * <p><b>做法</b>：每次执行注入唯一环境变量 {@code ACS_SHELL_TOKEN=<uuid>}。所有后代
 * 默认继承这个变量（即使已被 init 收养、或自己 setsid 脱离会话），取消/超时时扫描
 * {@code /proc/<pid>/environ} 找出带令牌的进程，再并上以直接进程为根的 ppid 子树。
 * 先发 SIGTERM，等待一小段宽限期，仍活着的再 SIGKILL；重复扫描几轮以覆盖清理期间
 * 新 fork 出来的进程。令牌唯一，因此不会误杀无关进程。
 *
 * <p><b>已知盲区</b>：主动清空环境的进程（如 {@code env -i}）抓不到；
 * 扫描和 kill 之间如果 pid 恰好被复用存在极小的竞态窗口（确认 pid、启动时刻与令牌
 * 都吻合才动手，窗口已尽量收窄）。非 Linux/Android 平台没有 {@code /proc}，
 * 报告会如实标记为「未确认」。
 *
 * <p>纯 Java、不依赖 Android，可在 JVM 上单测。需要 root 权限的场景由
 * {@link #rootCleanupScript(String)} 生成脚本，经 {@code su -c} 执行，因为 app uid
 * 既读不到 root 进程的 environ，也无权向它们发信号。
 */
public final class ProcessTreeReaper {

  /** 注入到每次命令环境里的令牌变量名。 */
  public static final String TOKEN_ENV = "ACS_SHELL_TOKEN";

  public static final int SIGTERM = 15;
  public static final int SIGKILL = 9;

  /** 发出 SIGTERM 后留给进程自行退出的默认宽限期。 */
  public static final long DEFAULT_GRACE_MS = 300L;

  private static final int MAX_ROUNDS = 3;
  private static final long KILL_SETTLE_MS = 50L;
  private static final String KILL_SETTLE_SECONDS = "0.05";
  private static final long CHECK_POLL_MS = 20L;
  private static final int MAX_ENVIRON_BYTES = 512 * 1024;
  private static final int MAX_STAT_BYTES = 8 * 1024;

  private ProcessTreeReaper() {}

  /** 一次清理的结果；区分「没有残留」「已清理」「无法确认」。 */
  public static final class CleanupReport {
    private final boolean supported;
    private final int found;
    private final int signaled;
    private final int remaining;
    private final String detail;

    CleanupReport(
        boolean supported, int found, int signaled, int remaining, String detail) {
      this.supported = supported;
      this.found = found;
      this.signaled = signaled;
      this.remaining = remaining;
      this.detail = detail == null ? "" : detail;
    }

    public static CleanupReport unsupported(String detail) {
      return new CleanupReport(false, 0, 0, -1, detail);
    }

    public static CleanupReport clean(int found, int signaled) {
      return new CleanupReport(true, found, signaled, 0, "");
    }

    public boolean isSupported() {
      return supported;
    }

    /** 是否确认整棵进程树已无残留（不支持或仍有残留都算未确认）。 */
    public boolean isConfirmed() {
      return supported && remaining == 0;
    }

    public int getFound() {
      return found;
    }

    public int getSignaled() {
      return signaled;
    }

    /** 清理后仍带令牌或仍处于子树中的进程数；未知时为 -1。 */
    public int getRemaining() {
      return remaining;
    }

    public String getDetail() {
      return detail;
    }

    /** 面向调用方/模型的诊断文本。 */
    public String diagnostic() {
      if (!supported) {
        return "子进程清理未确认：" + (detail.isEmpty() ? "当前平台不支持 /proc 扫描" : detail);
      }
      if (remaining != 0) {
        StringBuilder sb = new StringBuilder("子进程清理未确认：");
        if (remaining > 0) {
          sb.append("仍有 ").append(remaining).append(" 个残留进程");
        } else {
          sb.append(detail.isEmpty() ? "清理结果未知" : detail);
        }
        if (!detail.isEmpty() && remaining > 0) {
          sb.append("（").append(detail).append("）");
        }
        return sb.toString();
      }
      if (!detail.isEmpty()) {
        return detail;
      }
      if (found > 0) {
        return "已清理 " + found + " 个残留子进程";
      }
      return "无残留子进程";
    }
  }

  /** 平台是否支持基于 /proc 的进程树扫描（Linux/Android）。 */
  public static boolean isSupported() {
    // /proc 下的文件 size 恒为 0，不能拿 length() 判断是否有内容，只能看是否可读。
    return new File("/proc/self/stat").canRead() && new File("/proc/self/environ").canRead();
  }

  /** 生成一次执行专用的令牌。 */
  public static String newToken() {
    return UUID.randomUUID().toString();
  }

  /** 直接进程的 pid；Android 的 Process 没有公开 pid()，反射读取 pid 字段或 pid() 方法。 */
  public static int pidOf(Process process) {
    if (process == null) {
      return -1;
    }
    try {
      Field field = process.getClass().getDeclaredField("pid");
      field.setAccessible(true);
      return field.getInt(process);
    } catch (Throwable ignored) {
      // Android 走上面；桌面 JDK 9+ 因模块封装反射失败，改走公开的 pid() 方法。
    }
    try {
      java.lang.reflect.Method method = Process.class.getMethod("pid");
      Object value = method.invoke(process);
      if (value instanceof Long) {
        return ((Long) value).intValue();
      }
    } catch (Throwable ignored) {
      // 非 Linux/旧 JDK：取不到
    }
    return -1;
  }

  /**
   * 清理某个 {@link Process} 及其后代。
   *
   * <p>调用前不要先 {@code destroyForcibly()}：需要从它活着时的 stat 取 pid 与启动时刻，
   * 避免 pid 已被系统复用后误杀无关进程。
   */
  public static CleanupReport reap(String token, Process process, long graceMs) {
    if (!isSupported()) {
      return CleanupReport.unsupported("当前平台不支持 /proc 扫描");
    }
    if (token == null || token.isEmpty()) {
      return CleanupReport.unsupported("缺少清理令牌");
    }
    int selfPid = readSelfPid();
    int rootPid = -1;
    long rootStart = -1L;
    boolean alive = false;
    try {
      alive = process != null && process.isAlive();
    } catch (Throwable ignored) {
      // 视为已退出，仅按令牌清理
    }
    if (alive) {
      rootPid = pidOf(process);
      if (rootPid > 1) {
        String stat = readFileQuietly(new File("/proc/" + rootPid + "/stat"), MAX_STAT_BYTES);
        rootStart = stat == null ? -1L : startTimeTicks(stat);
        // 取不到启动时刻（进程可能刚好退出）时不要按 ppid 子树处理，交给令牌扫描。
        if (rootStart < 0) {
          rootPid = -1;
        }
      }
    }
    return reapInternal(token, rootPid, rootStart, graceMs, new RealProc(selfPid));
  }

  /** 测试用入口：通过可注入的 /proc 视图执行同一套清理逻辑。 */
  static CleanupReport reapInternal(
      String token, int rootPid, long rootStartTicks, long graceMs, Proc proc) {
    if (token == null || token.isEmpty()) {
      return CleanupReport.unsupported("缺少清理令牌");
    }
    int selfPid = proc.selfPid();
    List<Integer> current = collectTargets(token, rootPid, rootStartTicks, proc, selfPid);
    if (current.isEmpty()) {
      return CleanupReport.clean(0, 0);
    }
    Set<Integer> everFound = new LinkedHashSet<Integer>(current);
    int signaled = 0;
    boolean termSent = false;
    for (int round = 0; round < MAX_ROUNDS && !current.isEmpty(); round++) {
      if (!termSent) {
        proc.signal(current, SIGTERM);
        signaled += current.size();
        termSent = true;
        waitForExit(proc, current, graceMs);
        List<Integer> stillAlive = filterRunning(proc, current);
        if (!stillAlive.isEmpty()) {
          proc.signal(stillAlive, SIGKILL);
          signaled += stillAlive.size();
        }
      } else {
        proc.signal(current, SIGKILL);
        signaled += current.size();
      }
      proc.sleep(KILL_SETTLE_MS);
      current = collectTargets(token, rootPid, rootStartTicks, proc, selfPid);
      everFound.addAll(current);
    }
    int remaining = current.size();
    return new CleanupReport(true, everFound.size(), signaled, remaining, "");
  }

  /**
   * 收集一次清理应覆盖的进程号：ppid 子树 ∪ 带令牌的进程，叶子在前。
   *
   * <p>{@code rootPid} 只有在启动时刻与 {@code rootStartTicks} 吻合时才按子树展开，
   * 避免 pid 复用导致误伤；令牌扫描本身不依赖根进程仍存在。
   */
  static List<Integer> collectTargets(
      String token, int rootPid, long rootStartTicks, Proc proc, int selfPid) {
    List<Integer> pids = proc.listPids();
    Map<Integer, String> stats = new HashMap<Integer, String>();
    Map<Integer, Integer> parents = new HashMap<Integer, Integer>();
    for (int pid : pids) {
      String stat = proc.statOf(pid);
      if (stat == null) {
        continue;
      }
      stats.put(pid, stat);
      Integer ppid = parentPid(stat);
      if (ppid != null) {
        parents.put(pid, ppid);
      }
    }
    Set<Integer> targets = new LinkedHashSet<Integer>();
    if (rootPid > 1 && rootPid != selfPid) {
      String rootStat = stats.get(rootPid);
      long actualStart = rootStat == null ? -1L : startTimeTicks(rootStat);
      boolean sameStart =
          actualStart >= 0 && (rootStartTicks < 0 || actualStart == rootStartTicks);
      if (sameStart) {
        Map<Integer, List<Integer>> children = new HashMap<Integer, List<Integer>>();
        for (Map.Entry<Integer, Integer> entry : parents.entrySet()) {
          if (entry.getKey() == selfPid) {
            continue;
          }
          List<Integer> list = children.get(entry.getValue());
          if (list == null) {
            list = new ArrayList<Integer>();
            children.put(entry.getValue(), list);
          }
          list.add(entry.getKey());
        }
        // 广度优先再反转，保证子进程在父进程之前；visited 防止成环。
        List<Integer> order = new ArrayList<Integer>();
        Set<Integer> visited = new HashSet<Integer>();
        List<Integer> queue = new ArrayList<Integer>();
        queue.add(rootPid);
        for (int head = 0; head < queue.size(); head++) {
          int pid = queue.get(head);
          if (!visited.add(pid)) {
            continue;
          }
          order.add(pid);
          List<Integer> kids = children.get(pid);
          if (kids != null) {
            queue.addAll(kids);
          }
        }
        Collections.reverse(order);
        for (int pid : order) {
          if (pid > 1 && pid != selfPid && isRunning(stats.get(pid))) {
            targets.add(pid);
          }
        }
      }
    }
    for (int pid : pids) {
      if (pid <= 1 || pid == selfPid || pid == rootPid) {
        continue;
      }
      if (!isRunning(stats.get(pid))) {
        continue;
      }
      if (!targets.contains(pid) && hasToken(proc.environOf(pid), token)) {
        targets.add(pid);
      }
    }
    List<Integer> result = new ArrayList<Integer>(targets);
    Collections.sort(
        result,
        new java.util.Comparator<Integer>() {
          @Override
          public int compare(Integer a, Integer b) {
            int da = depthOf(a, parents);
            int db = depthOf(b, parents);
            if (da != db) {
              return db - da;
            }
            return a.compareTo(b);
          }
        });
    return result;
  }

  private static int depthOf(int pid, Map<Integer, Integer> parents) {
    int depth = 0;
    int current = pid;
    Set<Integer> seen = new HashSet<Integer>();
    while (depth < 64 && seen.add(current)) {
      Integer parent = parents.get(current);
      if (parent == null || parent <= 1) {
        break;
      }
      current = parent;
      depth++;
    }
    return depth;
  }

  private static void waitForExit(Proc proc, List<Integer> pids, long graceMs) {
    long deadline = System.nanoTime() + Math.max(0L, graceMs) * 1_000_000L;
    while (System.nanoTime() < deadline) {
      boolean anyAlive = false;
      for (int pid : pids) {
        if (isRunning(proc.statOf(pid))) {
          anyAlive = true;
          break;
        }
      }
      if (!anyAlive) {
        return;
      }
      proc.sleep(CHECK_POLL_MS);
    }
  }

  private static List<Integer> filterRunning(Proc proc, List<Integer> pids) {
    List<Integer> alive = new ArrayList<Integer>();
    for (int pid : pids) {
      if (isRunning(proc.statOf(pid))) {
        alive.add(pid);
      }
    }
    return alive;
  }

  /** environ 中是否存在完整的 {@code ACS_SHELL_TOKEN=<token>} 项（不匹配前缀）。 */
  public static boolean hasToken(String environ, String token) {
    if (environ == null || environ.isEmpty() || token == null || token.isEmpty()) {
      return false;
    }
    String needle = TOKEN_ENV + "=" + token;
    int from = 0;
    while (from < environ.length()) {
      int index = environ.indexOf(needle, from);
      if (index < 0) {
        return false;
      }
      boolean startOk = index == 0 || environ.charAt(index - 1) == '\0';
      int end = index + needle.length();
      boolean endOk = end == environ.length() || environ.charAt(end) == '\0';
      if (startOk && endOk) {
        return true;
      }
      from = index + 1;
    }
    return false;
  }

  static Integer parentPid(String stat) {
    if (stat == null) {
      return null;
    }
    int end = stat.lastIndexOf(')');
    if (end < 0) {
      return null;
    }
    String[] fields = stat.substring(end + 1).trim().split("\\s+");
    if (fields.length < 2) {
      return null;
    }
    try {
      return Integer.valueOf(fields[1]);
    } catch (NumberFormatException e) {
      return null;
    }
  }

  /** 进程是否仍在运行；读不到 stat 或状态为 Z（僵尸）都算已结束。 */
  static boolean isRunning(String stat) {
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

  /** `/proc/<pid>/stat` 的第 22 项（starttime，时钟滴答数）；解析失败返回 -1。 */
  static long startTimeTicks(String stat) {
    if (stat == null) {
      return -1L;
    }
    int end = stat.lastIndexOf(')');
    if (end < 0) {
      return -1L;
    }
    String[] fields = stat.substring(end + 1).trim().split("\\s+");
    if (fields.length < 20) {
      return -1L;
    }
    try {
      return Long.parseLong(fields[19]);
    } catch (NumberFormatException e) {
      return -1L;
    }
  }

  /**
   * 生成以 root 身份执行的清理脚本（POSIX sh + toybox 兼容）。
   *
   * <p>app uid 读不到 root 进程的 environ，也无权向它们发信号，因此 root 后端要再经一次
   * {@code su -c} 执行这段脚本。脚本扫描带令牌的 root 进程并 SIGKILL，重复几轮后输出
   * {@code ACS_REAPER found=N remaining=M}；仍有残留时退出码非 0。
   */
  public static String rootCleanupScript(String token) {
    if (token == null || token.isEmpty()) {
      throw new IllegalArgumentException("token is empty");
    }
    String line = TOKEN_ENV + "=" + token;
    return "TOKEN_LINE="
        + shellQuote(line)
        + "\n"
        + "found=0\n"
        + "round=0\n"
        + "while [ \"$round\" -lt "
        + MAX_ROUNDS
        + " ]; do\n"
        + "  pids=\"\"\n"
        + "  for e in /proc/[0-9]*/environ; do\n"
        + "    [ -r \"$e\" ] || continue\n"
        + "    p=\"${e#/proc/}\"\n"
        + "    p=\"${p%/environ}\"\n"
        + "    [ \"$p\" = \"$$\" ] && continue\n"
        + "    if tr '\\0' '\\n' < \"$e\" 2>/dev/null | grep -Fqx \"$TOKEN_LINE\"; then\n"
        + "      pids=\"$pids $p\"\n"
        + "    fi\n"
        + "  done\n"
        + "  [ -z \"$pids\" ] && break\n"
        + "  for p in $pids; do\n"
        + "    kill -9 \"$p\" 2>/dev/null\n"
        + "    found=$((found + 1))\n"
        + "  done\n"
        + "  sleep "
        + KILL_SETTLE_SECONDS
        + "\n"
        + "  round=$((round + 1))\n"
        + "done\n"
        + "remaining=0\n"
        + "for e in /proc/[0-9]*/environ; do\n"
        + "  [ -r \"$e\" ] || continue\n"
        + "  p=\"${e#/proc/}\"\n"
        + "  p=\"${p%/environ}\"\n"
        + "  [ \"$p\" = \"$$\" ] && continue\n"
        + "  if tr '\\0' '\\n' < \"$e\" 2>/dev/null | grep -Fqx \"$TOKEN_LINE\"; then\n"
        + "    remaining=$((remaining + 1))\n"
        + "  fi\n"
        + "done\n"
        + "echo \"ACS_REAPER found=$found remaining=$remaining\"\n"
        + "[ \"$remaining\" -eq 0 ] || exit 1\n";
  }

  /** 解析 root 清理脚本的输出。 */
  public static CleanupReport parseRootReport(String output) {
    if (output == null || output.isEmpty()) {
      return new CleanupReport(true, 0, 0, -1, "root 清理脚本没有输出");
    }
    int found = -1;
    int remaining = -1;
    for (String raw : output.split("\n")) {
      String line = raw.trim();
      if (!line.startsWith("ACS_REAPER ")) {
        continue;
      }
      String[] parts = line.split("\\s+");
      for (String part : parts) {
        int eq = part.indexOf('=');
        if (eq <= 0) {
          continue;
        }
        String key = part.substring(0, eq);
        String value = part.substring(eq + 1);
        try {
          if ("found".equals(key)) {
            found = Integer.parseInt(value);
          } else if ("remaining".equals(key)) {
            remaining = Integer.parseInt(value);
          }
        } catch (NumberFormatException ignored) {
          // 继续找别的字段
        }
      }
    }
    if (remaining < 0) {
      return new CleanupReport(true, 0, 0, -1, "root 清理脚本未返回可解析结果");
    }
    if (found < 0) {
      found = 0;
    }
    return new CleanupReport(true, found, found, remaining, "");
  }

  /** 把字符串包成 shell 单引号字面量。 */
  public static String shellQuote(String value) {
    return "'" + value.replace("'", "'\\''") + "'";
  }

  private static int readSelfPid() {
    String stat = readFileQuietly(new File("/proc/self/stat"), MAX_STAT_BYTES);
    if (stat == null) {
      return -1;
    }
    int space = stat.indexOf(' ');
    if (space <= 0) {
      return -1;
    }
    try {
      return Integer.parseInt(stat.substring(0, space));
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  private static String readFileQuietly(File file, int maxBytes) {
    FileInputStream in = null;
    try {
      in = new FileInputStream(file);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[4096];
      int total = 0;
      int read;
      while (total < maxBytes && (read = in.read(buffer)) != -1) {
        int keep = Math.min(read, maxBytes - total);
        out.write(buffer, 0, keep);
        total += keep;
        if (keep < read) {
          break;
        }
      }
      return new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
    } catch (IOException | RuntimeException e) {
      return null;
    } finally {
      if (in != null) {
        try {
          in.close();
        } catch (IOException ignored) {
          // 已关闭
        }
      }
    }
  }

  /** 可注入的 /proc 与信号操作，便于在 JVM 上验证逻辑与顺序。 */
  interface Proc {
    int selfPid();

    List<Integer> listPids();

    String statOf(int pid);

    String environOf(int pid);

    void signal(List<Integer> pids, int signal);

    void sleep(long ms);
  }

  private static final class RealProc implements Proc {
    private final int selfPid;

    RealProc(int selfPid) {
      this.selfPid = selfPid;
    }

    @Override
    public int selfPid() {
      return selfPid;
    }

    @Override
    public List<Integer> listPids() {
      File[] files = new File("/proc").listFiles();
      if (files == null) {
        return Collections.emptyList();
      }
      List<Integer> pids = new ArrayList<Integer>();
      for (File file : files) {
        String name = file.getName();
        if (name.isEmpty()) {
          continue;
        }
        boolean digits = true;
        for (int i = 0; i < name.length(); i++) {
          char c = name.charAt(i);
          if (c < '0' || c > '9') {
            digits = false;
            break;
          }
        }
        if (!digits) {
          continue;
        }
        try {
          pids.add(Integer.valueOf(name));
        } catch (NumberFormatException ignored) {
          // 超出 int 范围的名字不可能是有效 pid
        }
      }
      return pids;
    }

    @Override
    public String statOf(int pid) {
      return readFileQuietly(new File("/proc/" + pid + "/stat"), MAX_STAT_BYTES);
    }

    @Override
    public String environOf(int pid) {
      return readFileQuietly(new File("/proc/" + pid + "/environ"), MAX_ENVIRON_BYTES);
    }

    @Override
    public void signal(List<Integer> pids, int signal) {
      if (pids == null || pids.isEmpty()) {
        return;
      }
      StringBuilder cmd = new StringBuilder("kill -").append(signal);
      for (int pid : pids) {
        cmd.append(' ').append(pid);
      }
      Process kill = null;
      try {
        ProcessBuilder builder = new ProcessBuilder("sh", "-c", cmd.toString());
        builder.redirectErrorStream(true);
        kill = builder.start();
        try {
          kill.getInputStream().close();
        } catch (IOException ignored) {
          // 无输出
        }
        kill.waitFor(2, TimeUnit.SECONDS);
      } catch (IOException | InterruptedException ignored) {
        if (ignored instanceof InterruptedException) {
          Thread.currentThread().interrupt();
        }
      } finally {
        if (kill != null) {
          try {
            kill.destroyForcibly();
          } catch (Throwable ignored) {
            // 已退出
          }
        }
      }
    }

    @Override
    public void sleep(long ms) {
      if (ms <= 0) {
        return;
      }
      try {
        Thread.sleep(ms);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }
}
