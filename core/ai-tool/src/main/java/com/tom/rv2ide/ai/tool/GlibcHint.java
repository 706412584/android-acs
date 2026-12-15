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
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ai.tool;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 识别「命令在 bionic / Termux 环境下因缺少 glibc 而失败」的典型输出。
 *
 * <p>纯文本匹配辅助：只给提示，不自动重试（同一条命令在另一个后端再跑一次可能重复
 * 副作用）。判定刻意收紧——普通的非零退出、找不到普通文件都不算。
 */
public final class GlibcHint {

  private static final Pattern APT_GET =
      toolInvocation("apt-get");
  private static final Pattern APT = toolInvocation("apt");
  private static final Pattern PHP = toolInvocation("php");

  private GlibcHint() {}

  /**
   * 命令输出是否像 glibc 环境缺失导致的失败。
   *
   * <p>强特征（任何命令）：{@code libc.so.6}、{@code GLIBC_}、
   * {@code error while loading shared libraries}、{@code cannot execute binary file}。
   *
   * <p>上下文特征：输出含 {@code not found} / {@code no such file or directory}，
   * 且涉及 {@code /usr/bin/...} 或命令调用了 {@code apt-get} / {@code apt} / {@code php}
   * （这些工具的二进制通常期待 glibc）。
   *
   * @param command 原始命令文本，可为 null
   * @param output 合并后的 stdout / stderr，可为 null
   */
  public static boolean looksLikeGlibcFailure(String command, String output) {
    String out = output == null ? "" : output;
    if (out.isEmpty()) {
      return false;
    }
    String lower = out.toLowerCase(Locale.ROOT);
    if (lower.contains("libc.so.6")
        || lower.contains("glibc_")
        || lower.contains("error while loading shared libraries")
        || lower.contains("cannot execute binary file")) {
      return true;
    }
    if (!lower.contains("not found") && !lower.contains("no such file or directory")) {
      return false;
    }
    String cmd = command == null ? "" : command;
    if (out.contains("/usr/bin/") || cmd.contains("/usr/bin/")) {
      return true;
    }
    String lowerCmd = cmd.toLowerCase(Locale.ROOT);
    return APT_GET.matcher(lowerCmd).find()
        || APT.matcher(lowerCmd).find()
        || PHP.matcher(lowerCmd).find();
  }

  /** 面向模型的切换后端提示。 */
  public static String suggestion() {
    return "检测到命令可能需要 glibc 环境，可切换到 Ubuntu 后端"
        + "（AI 设置中选择，或在 shell_execute 中指定 backend=ubuntu）重试。";
  }

  /** 匹配「作为命令词出现」的工具名（可带路径前缀，避免命中 adapter 之类子串）。 */
  private static Pattern toolInvocation(String tool) {
    return Pattern.compile(
        "(?:^|[\\s;&|(`'\"])(?:[^\\s;&|(`'\"]*/)?"
            + Pattern.quote(tool)
            + "(?=$|[\\s;&|)`'\"])");
  }
}
