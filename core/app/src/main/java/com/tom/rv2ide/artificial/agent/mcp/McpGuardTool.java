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
import com.tom.rv2ide.ai.tool.BaseTool;
import com.tom.rv2ide.ai.tool.FileToolPathPolicy;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * MCP 专用的路径守卫包装（只覆盖本服务的注册表，不改原工具与内置对话行为）。
 *
 * <ul>
 *   <li>{@link Kind#SENSITIVE_WRITE}：用于 file_write / file_edit / file_move / file_copy /
 *       file_delete。这些工具的写/改按用户选择不逐次确认，因此对「改完会影响后续执行或
 *       外泄凭据」的敏感路径额外要求手机侧通知确认：{@code .git}（配置与钩子）、
 *       Gradle 构建脚本（{@code build.gradle(.kts)}、{@code settings.gradle(.kts)}、
 *       {@code gradle.properties}、{@code gradle/wrapper/**}、{@code buildSrc/**}）、
 *       {@code local.properties} / {@code key.properties}、{@code *.jks} / {@code *.keystore}。
 *       否则令牌持有者可以无确认地改构建脚本，等用户批准一次 gradle_build 就执行任意代码。
 *   <li>{@link Kind#PROJECT_APK}：用于 apk_info。要求 {@code apk_path} 位于当前项目内且
 *       以 {@code .apk} 结尾——apk_info 会走 PackageManager / aapt 回退，不受其它文件工具
 *       的路径策略约束，不加守卫可读取项目外任意 APK 元数据（甚至把任意脚本送给 aapt）。
 * </ul>
 */
final class McpGuardTool extends McpDelegatingTool {

  enum Kind {
    SENSITIVE_WRITE,
    PROJECT_APK
  }

  private static final long CONFIRM_TIMEOUT_MS = 60_000L;

  private final Context appContext;
  private final Kind kind;

  McpGuardTool(BaseTool delegate, Context appContext, Kind kind) {
    super(delegate);
    this.appContext = appContext.getApplicationContext();
    this.kind = kind;
  }

  @Override
  public ToolResult execute(JSONObject input, ToolContext context) {
    if (kind == Kind.PROJECT_APK) {
      String apkPath = input == null ? "" : input.optString("apk_path", "").trim();
      if (!apkPath.isEmpty()) {
        try {
          File resolved = FileToolPathPolicy.resolve(context, apkPath);
          if (!resolved.getPath().toLowerCase(Locale.ROOT).endsWith(".apk")) {
            return errorResult(context, "apk_path 必须是当前项目内的 .apk 文件");
          }
        } catch (Exception e) {
          String message = e.getMessage() == null ? "" : "：" + e.getMessage();
          return errorResult(context, "拒绝：apk_path 必须位于当前项目内" + message);
        }
      }
      return delegate.execute(input, context);
    }

    List<String> hits = sensitiveInputs(input, context);
    if (!hits.isEmpty()) {
      String args = input == null ? "" : input.toString();
      boolean allowed = McpConfirmPrompt.await(appContext, getName(), args, CONFIRM_TIMEOUT_MS);
      if (!allowed) {
        return errorResult(context, "用户拒绝修改敏感路径: " + hits);
      }
    }
    return delegate.execute(input, context);
  }

  private ToolResult errorResult(ToolContext context, String message) {
    String callId = context == null ? "" : context.getToolCallId();
    return ToolResult.of(callId == null ? "" : callId, getName(), message, true);
  }

  /** 收集命中敏感路径的输入项（仅项目内的路径；项目外的留给原工具的路径策略拒绝）。 */
  private static List<String> sensitiveInputs(JSONObject input, ToolContext context) {
    List<String> hits = new ArrayList<>();
    if (input == null) {
      return hits;
    }
    String[] keys = {"file_path", "path", "source", "target"};
    for (String key : keys) {
      String value = input.optString(key, "").trim();
      if (!value.isEmpty()) {
        checkCandidate(value, context, hits);
      }
    }
    JSONArray paths = input.optJSONArray("paths");
    if (paths != null) {
      for (int i = 0; i < paths.length(); i++) {
        String value = paths.optString(i, "").trim();
        if (!value.isEmpty()) {
          checkCandidate(value, context, hits);
        }
      }
    }
    // move/copy 的 target 是已存在目录时，实际落点是 target/<source 文件名>，
    // 也要检查（例如 file_copy source=evil/settings.gradle target=.）。
    String target = input.optString("target", "").trim();
    String source = input.optString("source", "").trim();
    if (!target.isEmpty() && !source.isEmpty()) {
      try {
        File resolvedTarget = FileToolPathPolicy.resolve(context, target);
        File resolvedSource = FileToolPathPolicy.resolve(context, source);
        if (resolvedTarget.isDirectory()) {
          checkResolved(new File(resolvedTarget, resolvedSource.getName()), context, hits);
        }
      } catch (Exception ignored) {
        // 路径无法解析：原工具会报错，不在这里处理。
      }
    }
    return hits;
  }

  private static void checkCandidate(String candidate, ToolContext context, List<String> hits) {
    try {
      File resolved = FileToolPathPolicy.resolve(context, candidate);
      checkResolved(resolved, context, hits);
    } catch (Exception ignored) {
      // 工作区外 / 无法解析：原工具会拒绝。
    }
  }

  private static void checkResolved(File target, ToolContext context, List<String> hits) {
    try {
      String display = displayRelative(target, context);
      if (display != null && !hits.contains(display)) {
        hits.add(display);
      }
    } catch (Exception ignored) {
    }
  }

  /**
   * 若目标在项目内且命中敏感模式，返回项目内相对路径；否则 null。
   */
  private static String displayRelative(File target, ToolContext context) {
    try {
      File root = new File(context.getHomePath()).getCanonicalFile();
      File canonical = target.getCanonicalFile();
      String rootPath = root.getPath();
      String path = canonical.getPath();
      if (!path.startsWith(rootPath + File.separator)) {
        return null;
      }
      String rel = path.substring(rootPath.length() + 1).replace('\\', '/');
      String lower = rel.toLowerCase(Locale.ROOT);
      String name = canonical.getName().toLowerCase(Locale.ROOT);

      if (lower.equals(".git") || lower.startsWith(".git/")
          || lower.equals(".gradle") || lower.startsWith(".gradle/")
          || lower.equals("buildsrc") || lower.startsWith("buildsrc/")
          || lower.startsWith("gradle/wrapper/")) {
        return rel;
      }
      if (name.equals("build.gradle") || name.equals("build.gradle.kts")
          || name.equals("settings.gradle") || name.equals("settings.gradle.kts")
          || name.equals("gradle.properties") || name.equals("local.properties")
          || name.equals("key.properties")
          || name.endsWith(".jks") || name.endsWith(".keystore")) {
        return rel;
      }
      return null;
    } catch (Exception e) {
      return null;
    }
  }
}
