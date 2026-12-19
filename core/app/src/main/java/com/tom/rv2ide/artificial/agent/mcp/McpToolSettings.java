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

package com.tom.rv2ide.artificial.agent.mcp;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import com.tom.rv2ide.ai.tool.ControlledShellBackend;
import com.tom.rv2ide.ai.tool.ToolRegistry;
import com.tom.rv2ide.ai.tool.ToolSettingsPort;
import com.tom.rv2ide.ai.tool.api.ToolArgsCleaner;
import com.tom.rv2ide.ai.tool.api.ToolNames;
import com.tom.rv2ide.projects.IProjectManager;
import java.io.File;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import org.json.JSONObject;
import rikka.shizuku.Shizuku;

/**
 * 外部 MCP 会话的工具设置：白名单 + 手机侧确认。
 *
 * <p><b>权限模型</b>：
 * <ul>
 *   <li>白名单兜底：{@link #allowsTool} 只放行构造时给的集合（注册表本身也已裁剪，双保险）。
 *   <li>危险工具一律 {@code PERMISSION_CONFIRM}：{@code gradle_build} / {@code sdk_install} /
 *       {@code git_write} 等声明 {@code needsConfirmation()} 的工具每次调用都要手机侧点头。
 *   <li><b>方案 B + A 回退</b>：Shizuku 静默安装可用时，{@code install_apk} 只对「当前项目
 *       目录内的用户 APK」自动放行（避免令牌持有者静默装任意路径的 APK）；{@code launch_app}
 *       在 Shizuku 可用时自动放行。Shizuku 不可用时回退方案 A——弹通知等用户确认。
 *   <li>不持久化任何危险授权规则（{@link #rememberDangerousToolRule} 为空实现）：外部
 *       客户端的每次调用都重新问，不因为用户在某次应用内对话点过「始终允许」就放行。
 * </ul>
 *
 * <p><b>受控 shell 的单次票</b>：{@code confirmExecution} 不能被无条件放行——白名单里的
 * {@code logcat_read} / {@code launch_app} / {@code install_apk} 也走 {@code ControlledShellBackend}
 * 的逐条审批。这里用 ThreadLocal 记录「刚刚在 {@code confirmDangerousTool} 被批准的 toolName」
 * （ToolExecutor 的确认与工具执行在同一线程同步发生），{@code confirmExecution} 只放行
 * 与这个已批准工具对应的那一种原语（gradle / pm install / am start）；其它受控命令
 * （如无 adb 身份下的 logcat_read、root 身份探测）必须再经手机侧通知确认。
 */
public final class McpToolSettings implements ToolSettingsPort {

  private static final long CONFIRM_TIMEOUT_MS = 60_000L;

  /** app 层工具名（不在 ToolNames 里，由各自工具类硬编码）。 */
  public static final String TOOL_INSTALL_APK = "install_apk";
  public static final String TOOL_LAUNCH_APP = "launch_app";
  public static final String TOOL_LOGCAT_READ = "logcat_read";
  public static final String TOOL_GRADLE_BUILD = "gradle_build";

  private final Context appContext;
  private final Set<String> whitelist;

  /**
   * 「刚刚被 confirmDangerousTool 批准的 toolName」。ToolExecutor 的确认与
   * tool.execute 在同一线程同步发生；每次 confirmDangerousTool 开头先清空。
   */
  private final ThreadLocal<String> approvedTool = new ThreadLocal<>();

  public McpToolSettings(Context context, Set<String> whitelist) {
    this.appContext = context.getApplicationContext();
    this.whitelist =
        Collections.unmodifiableSet(
            whitelist == null ? new LinkedHashSet<String>() : new LinkedHashSet<>(whitelist));
  }

  @Override
  public String getPermissionMode() {
    return PERMISSION_CONFIRM;
  }

  @Override
  public boolean allowsTool(String toolName) {
    return toolName != null && whitelist.contains(ToolRegistry.canonicalName(toolName));
  }

  @Override
  public Set<String> getEnabledToolNames() {
    return whitelist;
  }

  /**
   * 供 InstallApkTool 选择受控 shell 后端：Shizuku 可用时选 shizuku（走静默 pm install），
   * 否则保持 termux（受控注册表解析不到 adb 后端 → 回落 PackageInstaller 系统确认）。
   */
  @Override
  public String getShellBackendId() {
    return isShizukuReady() ? "shizuku" : "termux";
  }

  /** 不设「全部放行」开关：外部调用逐次确认的一条贪心捷径会绕过白名单意图。 */
  @Override
  public boolean areDangerousToolsConfirmed() {
    return false;
  }

  /** 不读持久化规则：MCP 外部调用不继承应用内对话里点过的「始终允许」。 */
  @Override
  public boolean hasDangerousToolRule(String ruleKey) {
    return false;
  }

  @Override
  public void rememberDangerousToolRule(String ruleKey) {
    // 刻意不持久化。
  }

  @Override
  public boolean confirmDangerousTool(String toolName, String arguments) {
    return confirmDangerousTool("", toolName, arguments);
  }

  @Override
  public boolean confirmDangerousTool(
      String conversationId, String toolName, String arguments) {
    approvedTool.remove();

    // 方案 B：Shizuku 静默安装可用时的自动放行（仅限本工具语义内的安全子集）。
    if (TOOL_INSTALL_APK.equals(toolName)) {
      if (isShizukuReady() && isProjectBuildApk(arguments)) {
        approvedTool.set(toolName);
        return true;
      }
    } else if (TOOL_LAUNCH_APP.equals(toolName)) {
      if (isShizukuReady()) {
        approvedTool.set(toolName);
        return true;
      }
    }

    // 方案 A 回退：通知 + 等用户点允许，超时即拒绝。
    boolean allowed =
        McpConfirmPrompt.await(appContext, toolName, arguments, CONFIRM_TIMEOUT_MS);
    // 只有会进入受控 shell（confirmExecution）的 4 个工具记票据；其余工具（file_delete /
    // format_code / git_write / sdk_* 等）不留票据，避免在 worker 线程上残留。
    if (allowed && usesShellTicket(toolName)) {
      approvedTool.set(toolName);
    }
    return allowed;
  }

  private static boolean usesShellTicket(String toolName) {
    return TOOL_GRADLE_BUILD.equals(toolName)
        || ToolNames.BUILD_VARIANT.equals(toolName)
        || TOOL_INSTALL_APK.equals(toolName)
        || TOOL_LAUNCH_APP.equals(toolName);
  }

  private static final String PM_INSTALL_PREFIX = "pm install -r '";
  private static final String AM_START_PREFIX = "am start -W -n ";

  @Override
  public boolean confirmExecution(ControlledShellBackend.Approval request) {
    String approved = approvedTool.get();
    approvedTool.remove();

    // 只放行「刚刚被确认过的那个工具」对应的受控原语。
    if ("gradle".equals(request.backend)
        && (TOOL_GRADLE_BUILD.equals(approved) || ToolNames.BUILD_VARIANT.equals(approved))) {
      return true;
    }
    if (TOOL_INSTALL_APK.equals(approved) && request.command.startsWith(PM_INSTALL_PREFIX)) {
      // Approval.command 末尾可能追加文件摘要（"\n<path> sha256=..."），所以不能只判 endsWith("'")：
      // 找到命令里单引号结束的位置（"'\n" 或行尾）再截出实际路径。
      String cmd = request.command;
      int start = PM_INSTALL_PREFIX.length();
      int end = cmd.indexOf("'\n", start);
      if (end < 0 && cmd.endsWith("'")) {
        end = cmd.length() - 1;
      }
      if (end > start) {
        String rawPath = cmd.substring(start, end).replace("'\\''", "'");
        return isProjectApkFile(rawPath);
      }
    }
    if (TOOL_LAUNCH_APP.equals(approved) && request.command.startsWith(AM_START_PREFIX)) {
      String rest = request.command.substring(AM_START_PREFIX.length());
      int newline = rest.indexOf('\n');
      if (newline >= 0) {
        rest = rest.substring(0, newline);
      }
      rest = rest.trim();
      if (!rest.isEmpty() && rest.indexOf(' ') < 0) {
        return true;
      }
    }
    // 其它受控 shell 调用（无 adb 身份下的 logcat_read、root 身份探测等）仍需手机侧确认。
    return McpConfirmPrompt.await(
        appContext, "shell:" + request.backend, request.displayText(), CONFIRM_TIMEOUT_MS);
  }

  /** Shizuku 是否可用（binder 存活且已授权本应用）。 */
  public static boolean isShizukuReady() {
    try {
      return Shizuku.pingBinder()
          && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
    } catch (Throwable e) {
      return false;
    }
  }

  /**
   * install_apk 自动放行前的前置校验：APK 必须在当前打开的项目目录内、是 .apk 文件、
   * 且是用户应用（非系统包 / 非本应用）。外部令牌不能借 Shizuku 静默安装任意路径的 APK。
   */
  private boolean isProjectBuildApk(String arguments) {
    try {
      // 与 ToolExecutor 执行前对参数的清洗保持一致（NFKC 归一化 / 去零宽字符）：
      // 否则「原始参数里看着在项目内、清洗后变成项目外路径」能绕过本校验。
      String cleaned = ToolArgsCleaner.clean(arguments == null ? "{}" : arguments);
      JSONObject json = new JSONObject(cleaned);
      return isProjectApkFile(json.optString("apkPath", "").trim());
    } catch (Exception e) {
      return false;
    }
  }

  /** APK 文件必须位于当前打开的项目目录内、存在且是可安装的用户 APK。 */
  private boolean isProjectApkFile(String apkPath) {
    try {
      if (apkPath == null) {
        return false;
      }
      String path = apkPath.trim();
      if (path.isEmpty() || !path.endsWith(".apk")) {
        return false;
      }
      File project;
      try {
        project = IProjectManager.getInstance().getProjectDirOrNull();
      } catch (RuntimeException e) {
        return false;
      }
      if (project == null) {
        return false;
      }
      File apk = new File(path).getCanonicalFile();
      String root = project.getCanonicalPath();
      if (!apk.getPath().startsWith(root + File.separator)) {
        return false;
      }
      return apk.isFile() && isInstallableUserApk(apk.getPath());
    } catch (Exception e) {
      return false;
    }
  }

  @Override
  public boolean isUserApplication(String packageName) {
    if (packageName == null
        || packageName.equals(appContext.getPackageName())
        || packageName.equals("android")
        || packageName.startsWith("com.android.")
        || packageName.startsWith("android.")) {
      return false;
    }
    try {
      ApplicationInfo info =
          appContext.getPackageManager().getApplicationInfo(packageName, 0);
      return info.uid >= 10000
          && (info.flags
                  & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))
              == 0;
    } catch (PackageManager.NameNotFoundException | RuntimeException e) {
      return false;
    }
  }

  @Override
  public boolean isInstallableUserApk(String path) {
    try {
      PackageManager pm = appContext.getPackageManager();
      PackageInfo archive = pm.getPackageArchiveInfo(path, 0);
      if (archive == null || archive.packageName == null) {
        return false;
      }
      String name = archive.packageName;
      if (!name.matches("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+")
          || name.equals(appContext.getPackageName())
          || name.startsWith("com.android.")
          || name.startsWith("com.google.android.")
          || name.startsWith("android.")) {
        return false;
      }
      try {
        pm.getApplicationInfo(name, 0);
        return isUserApplication(name);
      } catch (PackageManager.NameNotFoundException e) {
        return true;
      }
    } catch (RuntimeException e) {
      return false;
    }
  }
}
