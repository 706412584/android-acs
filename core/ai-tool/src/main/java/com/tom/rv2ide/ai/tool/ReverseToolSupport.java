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
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ai.tool;

import java.util.ArrayList;
import java.util.List;

/**
 * 逆向工具链的公共支撑：命令防注入、输出截断、二进制探测与执行。
 *
 * <p><b>为什么单独抽出来</b>：jadx / apktool / radare2 / frida 这组工具共享同一套
 * 「探测可执行文件 → 拼命令 → 执行 → 解析输出」骨架，抽在这里避免四个工具各写一遍。
 * 全部为纯 Java、只依赖 {@link ShellBackend} 接口，因此可在 JVM 上用 fake backend 单测。
 *
 * <p>探测不加载 login profile，避免查询路径时执行启动脚本；PATH 未配置时检查固定候选路径。
 */
final class ReverseToolSupport {

  /** 探测命令的超时：很短，探测应当立即返回。 */
  private static final long PROBE_TIMEOUT_MS = 15_000L;

  private ReverseToolSupport() {}

  /** 单引号包裹并转义内部单引号，安全传给 `/system/bin/sh -c`。 */
  static String quote(String s) {
    return "'" + s.replace("'", "'\\''") + "'";
  }

  /** 输出上限截断：保留首尾，中间标注省略。 */
  static String truncate(String s, int maxChars) {
    if (s == null) {
      return "";
    }
    if (s.length() <= maxChars) {
      return s;
    }
    int head = maxChars * 2 / 3;
    int tail = maxChars - head;
    return s.substring(0, head)
        + "\n… [已截断 "
        + (s.length() - maxChars)
        + " 字符] …\n"
        + s.substring(s.length() - tail);
  }

  /** 执行一条命令并返回结果；调用方负责解析 stdout/stderr/exitCode。 */
  static ShellRequest.ShellResult run(
      ShellBackend backend,
      String command,
      String cwd,
      long timeoutMs,
      ShellRequest.CancellationSignal cancel) {
    ShellRequest request = new ShellRequest(command, cwd, timeoutMs, null, cancel);
    return backend.execute(request, ShellRequest.ShellOutputSink.NOOP);
  }

  /**
   * 探测一个可执行文件的绝对路径；找不到返回 null（调用方据此给出安装提示）。
   *
   * <p>先用 command -v，再逐个检查候选绝对路径；不启动 login shell。
   */
  static String probeExecutable(ShellBackend backend, String name, String cwd) {
    // 不加载 profile；可执行文件探测不能顺带运行用户启动脚本。
    ShellRequest.ShellResult r =
        run(backend, "command -v " + quote(name), cwd, PROBE_TIMEOUT_MS, null);
    String path = r.getStdout() == null ? "" : r.getStdout().trim();
    if (r.getExitCode() == 0 && path.startsWith("/")) {
      return path;
    }
    // 2) 候选绝对路径：覆盖 Termux 官方前缀与常见安装位置。
    for (String candidate : candidatePaths(name)) {
      ShellRequest.ShellResult probe =
          run(backend, "test -x " + quote(candidate), cwd, PROBE_TIMEOUT_MS, null);
      if (probe.getExitCode() == 0) {
        return candidate;
      }
    }
    return null;
  }

  /**
   * 本应用的私有数据目录 `/data/data/<安装身份>`；拿不到时返回 null。
   *
   * <p>本模块是纯 Java、没有 Context，安装身份（applicationId）从进程名推出。不能写死：
   * 新旧版同机时，写死的旧包名会探测到另一个应用的沙箱。
   */
  static String ownDataDir() {
    try (java.io.FileInputStream in = new java.io.FileInputStream("/proc/self/cmdline")) {
      byte[] buf = new byte[256];
      int n = in.read(buf);
      if (n <= 0) {
        return null;
      }
      int end = 0;
      while (end < n && buf[end] != 0 && buf[end] != ':') {
        end++;
      }
      String pkg = new String(buf, 0, end, java.nio.charset.StandardCharsets.UTF_8).trim();
      if (pkg.isEmpty() || pkg.indexOf('/') >= 0) {
        return null;
      }
      return "/data/data/" + pkg;
    } catch (java.io.IOException | RuntimeException e) {
      return null;
    }
  }

  /** 候选安装路径（Termux 官方前缀 + 自定义 usr 前缀）。 */
  private static List<String> candidatePaths(String name) {
    List<String> paths = new ArrayList<>();
    paths.add("/data/data/com.termux/files/usr/bin/" + name);
    String own = ownDataDir();
    if (own != null) {
      paths.add(own + "/files/usr/bin/" + name);
      paths.add(own + "/files/home/.termux/bin/" + name);
    }
    return paths;
  }

  /** 「命令未安装」的统一提示，引导用户安装。 */
  static String notInstalled(String toolName, String installHint) {
    return "未检测到可用的 " + toolName + "。\n" + installHint;
  }

  /**
   * 探测一个 **jar 形态**的工具（jadx/apktool 主要以 jar 分发，没有 apktool/jadx 命令）。
   *
   * <p>先找到 java，再在候选路径里找 jar。fat jar（mainClass=null）用 `java -jar`；
   * 需要依赖的（mainClass 非空，如 jadx.cli.JadxCLI）用 `java -cp <dir>/* <mainClass>`。
   *
   * @return 命令前缀（含 java 与 jar/classpath），找不到返回 null
   */
  static String probeJarTool(ShellBackend backend, String jarName, String mainClass, String cwd) {
    String java = probeExecutable(backend, "java", cwd);
    if (java == null) {
      return null;
    }
    for (String jarPath : jarCandidates(jarName)) {
      if (run(backend, "test -f " + quote(jarPath), cwd, PROBE_TIMEOUT_MS, null).getExitCode() == 0) {
        if (mainClass == null) {
          return quote(java) + " -jar " + quote(jarPath);
        }
        String dir = jarPath.substring(0, jarPath.lastIndexOf('/'));
        return quote(java) + " -cp " + quote(dir + "/*") + " " + mainClass;
      }
    }
    return null;
  }

  /** jar 的候选路径（/sdcard、/sdcard/lib、Termux share、工作区）。 */
  private static List<String> jarCandidates(String jarName) {
    List<String> paths = new ArrayList<>();
    paths.add("/sdcard/lib/" + jarName);
    paths.add("/sdcard/" + jarName);
    paths.add("/data/data/com.termux/files/usr/share/" + jarName);
    String own = ownDataDir();
    if (own != null) {
      paths.add(own + "/files/usr/share/" + jarName);
    }
    paths.add(jarName);
    return paths;
  }
}
