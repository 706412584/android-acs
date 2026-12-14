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

package com.tom.rv2ide.ai.tool;

/**
 * 为「调用 IDE 自带命令行工具」的工具选择后端。
 *
 * <p><b>为什么需要</b>：aapt、apksigner、apktool、codegraph 等都装在 Termux 的前缀里
 * （或由 Termux 环境里的 SDK 提供），Ubuntu 容器里没有。用户把默认后端设成 Ubuntu 之后，
 * 这类工具如果照旧用默认后端，就会报「找不到 aapt」，而用户和模型都看不出原因。
 *
 * <p><b>规则</b>：默认后端是 Ubuntu 且 Termux 可用时改用 Termux；其他情况与
 * {@link ShellBackendRegistry#resolveActive()} 完全相同。两个后端的执行身份一样（都是本 App
 * 的 uid），改用不会提升权限；受控模式下显式按 id 解析 Termux，审批与审计照常经过它。
 *
 * <p>改用时把说明写进 {@link ShellBackendRegistry.Resolution#getFallbackReason()}，
 * 展示回退原因的调用方会如实告诉模型。
 */
public final class ToolchainBackend {

  /** Ubuntu 后端的 id，与 app 层的 {@code UbuntuShellBackend.ID} 一致。 */
  public static final String UBUNTU_ID = "ubuntu";

  /** Termux 后端的 id，与 app 层的 {@code TermuxShellBackend.ID} 一致。 */
  public static final String TERMUX_ID = "termux";

  static final String SWITCH_REASON =
      "默认后端 Ubuntu 里没有 IDE 的命令行工具（aapt、apksigner 等），本次改用 Termux 执行。";

  private ToolchainBackend() {}

  /**
   * 解析本次调用使用的后端。
   *
   * @param registry 工具持有的注册表
   * @param context 本次调用的上下文，决定是否进入受控模式；可为 null
   */
  public static ShellBackendRegistry.Resolution resolve(
      ShellBackendRegistry registry, ToolContext context) {
    ShellBackendRegistry scoped = registry.forContext(context);
    ShellBackendRegistry.Resolution active = scoped.resolveActive();
    ShellBackend backend = active.getBackend();
    if (backend == null || !UBUNTU_ID.equals(backend.id())) {
      return active;
    }
    if (scoped.get(TERMUX_ID) == null) {
      // 没有注册 Termux（只在测试或裁剪过的构建里出现）：保留 Ubuntu，让工具自己报找不到命令。
      return active;
    }
    ShellBackendRegistry.Resolution termux = scoped.resolve(TERMUX_ID);
    ShellBackend chosen = termux.getBackend();
    if (chosen == null || !TERMUX_ID.equals(chosen.id())) {
      return active;
    }
    return new ShellBackendRegistry.Resolution(chosen, SWITCH_REASON);
  }
}
