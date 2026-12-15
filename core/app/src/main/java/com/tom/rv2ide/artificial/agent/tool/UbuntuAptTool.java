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

package com.tom.rv2ide.artificial.agent.tool;

import android.content.Context;
import com.tom.rv2ide.ai.tool.BaseTool;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.api.ToolCategory;
import com.tom.rv2ide.ai.tool.api.ToolDisplayCategory;
import com.tom.rv2ide.ai.tool.api.ToolNames;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import com.tom.rv2ide.proot.ProotResult;
import com.tom.rv2ide.ubuntu.UbuntuAptHistory;
import com.tom.rv2ide.ubuntu.UbuntuShell;
import com.tom.rv2ide.utils.UbuntuAuditLog;
import com.tom.rv2ide.utils.UbuntuEnvironment;
import com.tom.rv2ide.utils.UbuntuNetworkPolicy;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Ubuntu（proot）环境里的结构化 apt 操作。
 *
 * <p>把 apt-cache / dpkg-query / apt-get 包成固定动作，模型不用拼 shell；install/remove
 * 前自动保存 `dpkg --get-selections` 快照并写 JSONL 历史，rollback 可恢复到最新或指定快照。
 * 网络操作统一经 {@link UbuntuNetworkPolicy}，每个动作写入 {@link UbuntuAuditLog}。
 */
public final class UbuntuAptTool extends BaseTool {

  private static final long QUERY_TIMEOUT_MS = 30_000L;
  private static final long SNAPSHOT_TIMEOUT_MS = 30_000L;
  private static final long UPDATE_TIMEOUT_MS = 10 * 60 * 1000L;
  private static final long MUTATE_TIMEOUT_MS = 15 * 60 * 1000L;

  private static final int DEFAULT_SEARCH_LIMIT = 30;
  private static final int MAX_SEARCH_LIMIT = 200;
  private static final int DEFAULT_INSTALLED_LIMIT = 100;
  private static final int MAX_INSTALLED_LIMIT = 500;
  private static final int DEFAULT_HISTORY_LIMIT = 20;
  private static final int MAX_HISTORY_LIMIT = 100;

  private static final Pattern PACKAGE_PATTERN =
      Pattern.compile("^[A-Za-z0-9][A-Za-z0-9+._:~=-]*$");

  private final Context appContext;

  public UbuntuAptTool(Context context) {
    this.appContext = context.getApplicationContext();
  }

  @Override
  public String getName() {
    return ToolNames.UBUNTU_APT;
  }

  @Override
  public String getDescription() {
    return "Ubuntu（proot）环境里的结构化 apt 工具，不用 shell_execute 手敲 apt。"
        + "动作：search（apt-cache search query）、installed（dpkg-query 已装包）、"
        + "update（apt-get update）、install/remove（安装/卸载 packages，操作前自动保存 "
        + "dpkg selections 快照并记录历史）、history（最近操作记录）、rollback（恢复最新或指定快照）。"
        + "使用前需已安装 Ubuntu 环境（install_build_tool tool=ubuntu）。"
        + "packages 可传数组或空格/逗号分隔的字符串；rollback 可用 snapshot 指定文件名/路径。"
        + "search/installed/history 只读，其余动作会修改环境。";
  }

  @Override
  public ToolCategory getCategory() {
    return ToolCategory.SYSTEM;
  }

  @Override
  public ToolDisplayCategory getDisplayCategory() {
    return ToolDisplayCategory.GENERIC;
  }

  @Override
  public boolean needsConfirmation() {
    return true;
  }

  @Override
  public JSONObject getParameters() throws JSONException {
    JSONObject action =
        new JSONObject()
            .put("type", "string")
            .put(
                "description",
                "动作：search / installed / update / install / remove / history / rollback")
            .put(
                "enum",
                new JSONArray()
                    .put("search")
                    .put("installed")
                    .put("update")
                    .put("install")
                    .put("remove")
                    .put("history")
                    .put("rollback"));
    JSONObject packages =
        new JSONObject()
            .put("type", "array")
            .put("items", new JSONObject().put("type", "string"))
            .put(
                "description",
                "install/remove 需要：包名列表；也接受空格或逗号分隔的单个字符串");
    JSONObject query =
        new JSONObject()
            .put("type", "string")
            .put("description", "search 需要：搜索关键词/正则");
    JSONObject limit =
        new JSONObject()
            .put("type", "number")
            .put("description", "search/installed/history 返回条数上限（默认 30/100/20）");
    JSONObject snapshot =
        new JSONObject()
            .put("type", "string")
            .put("description", "仅 rollback：快照文件名或路径；省略则使用最新快照");
    return new JSONObject()
        .put("type", "object")
        .put(
            "properties",
            new JSONObject()
                .put("action", action)
                .put("packages", packages)
                .put("query", query)
                .put("limit", limit)
                .put("snapshot", snapshot))
        .put("required", new JSONArray().put("action"));
  }

  @Override
  public ToolResult execute(JSONObject input, ToolContext toolContext) {
    String action = input.optString("action", "").trim().toLowerCase(Locale.ROOT);
    if (action.isEmpty()) {
      return error("缺少 action 参数。可用：search / installed / update / install / remove / history / rollback");
    }
    if (!isKnownAction(action)) {
      return error("未知 action：" + action + "。可用：search / installed / update / install / remove / history / rollback");
    }
    if (!UbuntuEnvironment.isInstalled(appContext)) {
      audit(action, "ubuntu not installed", false);
      return error(
          "Ubuntu 环境未安装。请先调用 install_build_tool（tool=ubuntu）或在「构建环境 → 工具链」安装。");
    }

    if ("search".equals(action)) {
      return doSearch(input, toolContext);
    }
    if ("installed".equals(action)) {
      return doInstalled(input, toolContext);
    }
    if ("update".equals(action)) {
      return doUpdate(toolContext);
    }
    if ("install".equals(action) || "remove".equals(action)) {
      return doMutate(action, input, toolContext);
    }
    if ("history".equals(action)) {
      return doHistory(input);
    }
    return doRollback(input, toolContext);
  }

  private static boolean isKnownAction(String action) {
    return "search".equals(action)
        || "installed".equals(action)
        || "update".equals(action)
        || "install".equals(action)
        || "remove".equals(action)
        || "history".equals(action)
        || "rollback".equals(action);
  }

  private ToolResult doSearch(JSONObject input, ToolContext toolContext) {
    String query = input.optString("query", "").trim();
    if (query.isEmpty()) {
      return error("search 需要 query 参数（搜索关键词/正则）");
    }
    int limit = clampLimit(input, DEFAULT_SEARCH_LIMIT, MAX_SEARCH_LIMIT);
    String script =
        "set -o pipefail\napt-cache search " + shellQuote(query) + " | head -n " + limit;
    if (toolContext != null) {
      toolContext.reportProgress("apt-cache search " + query);
    }
    ProotResult result = UbuntuShell.runBash(appContext, script, QUERY_TIMEOUT_MS, progress(toolContext));
    boolean success = result.isSuccess();
    audit("search", "query=" + query + " limit=" + limit + " exit=" + result.getExitCode(), success);
    if (!success) {
      return error(ToolResult.truncateContent(failureMessage("搜索失败", result)));
    }
    String output = outputOf(result).trim();
    if (output.isEmpty()) {
      output = "没有找到匹配的包。";
    }
    return ok(ToolResult.truncateContent(output));
  }

  private ToolResult doInstalled(JSONObject input, ToolContext toolContext) {
    int limit = clampLimit(input, DEFAULT_INSTALLED_LIMIT, MAX_INSTALLED_LIMIT);
    String script = "dpkg-query -W -f='${Package} ${Version}\\n' | head -n " + limit;
    if (toolContext != null) {
      toolContext.reportProgress("查询已安装的包");
    }
    ProotResult result =
        UbuntuShell.runBash(appContext, script, QUERY_TIMEOUT_MS, progress(toolContext));
    boolean success = result.isSuccess();
    audit("installed", "limit=" + limit + " exit=" + result.getExitCode(), success);
    if (!success) {
      return error(ToolResult.truncateContent(failureMessage("查询已安装包失败", result)));
    }
    String output = outputOf(result).trim();
    if (output.isEmpty()) {
      output = "（没有已安装的包）";
    }
    return ok(ToolResult.truncateContent(output));
  }

  private ToolResult doUpdate(ToolContext toolContext) {
    String networkError = checkNetwork("apt update");
    if (networkError != null) {
      audit("update", "network=" + networkError, false);
      return error("网络不可用，无法执行 apt update：" + networkError);
    }
    if (toolContext != null) {
      toolContext.reportProgress("apt-get update");
    }
    ProotResult result =
        UbuntuShell.runApt(appContext, "apt-get update", UPDATE_TIMEOUT_MS, progress(toolContext));
    boolean success = result.isSuccess();
    recordHistory("update", Collections.emptyList(), result.getExitCode(), success, "");
    audit("update", "exit=" + result.getExitCode() + " success=" + success, success);
    if (!success) {
      return error(ToolResult.truncateContent(failureMessage("apt update 失败", result)));
    }
    String output = outputOf(result).trim();
    return ok(ToolResult.truncateContent(output.isEmpty() ? "apt update 完成。" : output));
  }

  private ToolResult doMutate(String action, JSONObject input, ToolContext toolContext) {
    List<String> packages = readPackages(input);
    if (packages == null) {
      return error("packages 含有非法包名或类型（应为字符串数组，或空格/逗号分隔的字符串）");
    }
    if (packages.isEmpty()) {
      return error(action + " 需要 packages 参数（例如 [\"curl\", \"vim\"]）");
    }
    String networkError = checkNetwork("apt " + action);
    if (networkError != null) {
      audit(action, "packages=" + String.join(" ", packages) + " network=" + networkError, false);
      return error("网络不可用，无法执行 apt " + action + "：" + networkError);
    }

    if (toolContext != null) {
      toolContext.reportProgress("保存当前包列表快照");
    }
    SnapshotResult snapshot = captureSnapshot();
    if (snapshot.error != null) {
      audit(action, "packages=" + String.join(" ", packages) + " snapshot failed=" + snapshot.error, false);
      return error(ToolResult.truncateContent("操作前快照失败，已中止：" + snapshot.error));
    }
    String snapshotPath = snapshot.file == null ? "" : snapshot.file.getAbsolutePath();

    StringBuilder quoted = new StringBuilder();
    for (String pkg : packages) {
      if (quoted.length() > 0) {
        quoted.append(' ');
      }
      quoted.append(shellQuote(pkg));
    }
    String command;
    if ("install".equals(action)) {
      command = "apt-get install -y " + quoted;
    } else {
      command = "apt-get remove -y " + quoted;
    }
    if (toolContext != null) {
      toolContext.reportProgress("apt-get " + action + " " + String.join(" ", packages));
    }
    ProotResult result =
        UbuntuShell.runApt(appContext, command, MUTATE_TIMEOUT_MS, progress(toolContext));
    boolean success = result.isSuccess();
    recordHistory(action, packages, result.getExitCode(), success, snapshotPath);
    audit(
        action,
        "packages="
            + String.join(" ", packages)
            + " exit="
            + result.getExitCode()
            + " success="
            + success
            + " snapshot="
            + snapshotPath,
        success);
    String output = outputOf(result).trim();
    if (!success) {
      String message = failureMessage("apt " + action + " 失败", result);
      if (!snapshotPath.isEmpty()) {
        message += "\n已保存回滚快照：" + snapshotPath;
      }
      return error(ToolResult.truncateContent(message));
    }
    StringBuilder content = new StringBuilder();
    if (!output.isEmpty()) {
      content.append(tail(output, 12_000)).append('\n');
    }
    content.append("apt ").append(action).append(" 完成：").append(String.join(" ", packages));
    if (!snapshotPath.isEmpty()) {
      content.append("\n回滚快照：").append(snapshotPath);
    }
    return ok(ToolResult.truncateContent(content.toString()));
  }

  private ToolResult doHistory(JSONObject input) {
    int limit = clampLimit(input, DEFAULT_HISTORY_LIMIT, MAX_HISTORY_LIMIT);
    List<JSONObject> entries =
        UbuntuAptHistory.readHistory(
            UbuntuAptHistory.historyFile(appContext.getFilesDir()), limit);
    StringBuilder sb = new StringBuilder();
    if (entries.isEmpty()) {
      sb.append("暂无 apt 操作历史。");
    } else {
      for (JSONObject entry : entries) {
        sb.append(UbuntuAptHistory.formatEntry(entry)).append('\n');
      }
    }
    audit("history", "limit=" + limit + " entries=" + entries.size(), true);
    return ok(ToolResult.truncateContent(sb.toString().trim()));
  }

  private ToolResult doRollback(JSONObject input, ToolContext toolContext) {
    String requested = input.optString("snapshot", "").trim();
    if (requested.isEmpty()) {
      requested = input.optString("snapshotFile", input.optString("snapshot_file", "")).trim();
    }
    File snapshotsDir = UbuntuAptHistory.snapshotsDir(appContext.getFilesDir());
    File snapshot = UbuntuAptHistory.resolveSnapshot(snapshotsDir, requested);
    if (snapshot == null) {
      audit("rollback", "requested=" + requested + " no snapshot", false);
      return error("没有可用的 apt 快照，无法回滚。请先执行 install 或 remove（会自动创建快照）。");
    }
    String content;
    try {
      content =
          new String(Files.readAllBytes(snapshot.toPath()), StandardCharsets.UTF_8);
    } catch (IOException e) {
      audit("rollback", "snapshot=" + snapshot.getName() + " read failed", false);
      return error("读取快照失败：" + e.getMessage());
    }
    if (content.trim().isEmpty()) {
      audit("rollback", "snapshot=" + snapshot.getName() + " empty", false);
      return error("快照为空，拒绝回滚：" + snapshot.getAbsolutePath());
    }
    String networkError = checkNetwork("apt rollback");
    if (networkError != null) {
      audit("rollback", "snapshot=" + snapshot.getName() + " network=" + networkError, false);
      return error("网络不可用，无法执行回滚：" + networkError);
    }

    File tmpDir = new File(UbuntuShell.containerRootfs(appContext), "tmp");
    if (!tmpDir.exists() && !tmpDir.mkdirs()) {
      return error("无法创建容器临时目录：" + tmpDir.getAbsolutePath());
    }
    String tmpName = "acs-apt-rollback-" + System.nanoTime() + ".txt";
    File tmpFile = new File(tmpDir, tmpName);
    try {
      if (!writeText(tmpFile, content)) {
        return error("写入容器临时文件失败：" + tmpFile.getAbsolutePath());
      }
      if (toolContext != null) {
        toolContext.reportProgress("恢复快照 " + snapshot.getName());
      }
      // dpkg --set-selections 只覆盖快照里出现的包，快照之后新装的包不会自动去掉
      // （实测 apt-get dselect-upgrade 后 hello 仍在）；而且 dselect-upgrade 会把
      // 其它包顺带升到候选版本。这里改为对比两份 selections 的差异：新装的移除、
      // 缺的补装（--no-upgrade 避免动其它包）。
      String prefix = "/tmp/" + tmpName.substring(0, tmpName.length() - ".txt".length());
      // 快照文件来自模型可控路径/容器内 dpkg 状态，展开成 apt 参数前必须逐条校验包名，
      // 防止形如 "x;id>/tmp/pwn" 的行把结构化回滚变成任意命令执行。
      String command =
          "snap="
              + shellQuote("/tmp/" + tmpName)
              + "\n"
              + "base="
              + shellQuote(prefix)
              + "\n"
              + "trap 'rm -f \"$snap\" \"${base}-cur\" \"${base}-keep\" \"${base}-curname\" \"${base}-rm\" \"${base}-in\"' EXIT\n"
              + "dpkg --get-selections > \"${base}-cur\" || exit 1\n"
              + "awk '$2 == \"install\" {print $1}' \"$snap\" | sort -u > \"${base}-keep\"\n"
              + "awk '$2 == \"install\" {print $1}' \"${base}-cur\" | sort -u > \"${base}-curname\"\n"
              + "comm -23 \"${base}-curname\" \"${base}-keep\" > \"${base}-rm\"\n"
              + "comm -13 \"${base}-curname\" \"${base}-keep\" > \"${base}-in\"\n"
              + "validate_pkgs() {\n"
              + "  while IFS= read -r p; do\n"
              + "    [ -z \"$p\" ] && continue\n"
              + "    case \"$p\" in\n"
              + "      -*) echo \"非法包名：$p\" >&2; exit 2;;\n"
              + "      *[!A-Za-z0-9+._:~=-]*) echo \"非法包名：$p\" >&2; exit 2;;\n"
              + "    esac\n"
              + "  done < \"$1\"\n"
              + "}\n"
              + "validate_pkgs \"${base}-rm\" || exit 2\n"
              + "validate_pkgs \"${base}-in\" || exit 2\n"
              + "remove=$(tr '\\n' ' ' < \"${base}-rm\")\n"
              + "install=$(tr '\\n' ' ' < \"${base}-in\")\n"
              + "rc=0\n"
              + "if [ -n \"$remove\" ]; then echo \"移除多余包：$remove\"; apt-get remove -y $remove || rc=$?; fi\n"
              + "if [ \"$rc\" -eq 0 ] && [ -n \"$install\" ]; then echo \"补齐缺失包：$install\"; apt-get install -y --no-upgrade $install || rc=$?; fi\n"
              + "if [ \"$rc\" -eq 0 ] && [ -z \"$remove\" ] && [ -z \"$install\" ]; then echo \"当前包状态已与快照一致。\"; fi\n"
              + "exit $rc\n";
      ProotResult result =
          UbuntuShell.runApt(appContext, command, MUTATE_TIMEOUT_MS, progress(toolContext));
      boolean success = result.isSuccess();
      recordHistory(
          "rollback",
          Collections.emptyList(),
          result.getExitCode(),
          success,
          snapshot.getAbsolutePath());
      audit(
          "rollback",
          "snapshot="
              + snapshot.getName()
              + " exit="
              + result.getExitCode()
              + " success="
              + success,
          success);
      if (!success) {
        return error(ToolResult.truncateContent(failureMessage("回滚失败", result)));
      }
      String output = outputOf(result).trim();
      StringBuilder message = new StringBuilder("已从快照回滚：").append(snapshot.getName());
      if (!output.isEmpty()) {
        message.append('\n').append(tail(output, 12_000));
      }
      return ok(ToolResult.truncateContent(message.toString()));
    } finally {
      if (tmpFile.exists()) {
        tmpFile.delete();
      }
    }
  }

  private static final class SnapshotResult {
    final File file;
    final String error;

    SnapshotResult(File file, String error) {
      this.file = file;
      this.error = error;
    }
  }

  private SnapshotResult captureSnapshot() {
    long timestamp = System.currentTimeMillis();
    ProotResult result =
        UbuntuShell.runBash(
            appContext, "dpkg --get-selections", SNAPSHOT_TIMEOUT_MS, null);
    if (!result.isSuccess()) {
      return new SnapshotResult(null, failureMessage("获取当前包列表失败", result));
    }
    try {
      File dir = UbuntuAptHistory.snapshotsDir(appContext.getFilesDir());
      File file = UbuntuAptHistory.writeSnapshot(dir, timestamp, result.getStdout());
      return new SnapshotResult(file, null);
    } catch (IOException e) {
      return new SnapshotResult(null, "保存快照失败：" + e.getMessage());
    }
  }

  private void recordHistory(
      String action, List<String> packages, int exitCode, boolean success, String snapshotFile) {
    JSONObject entry =
        UbuntuAptHistory.createEntry(
            action, packages, System.currentTimeMillis(), exitCode, success, snapshotFile);
    try {
      UbuntuAptHistory.appendHistory(
          UbuntuAptHistory.historyFile(appContext.getFilesDir()), entry);
    } catch (IOException ignored) {
      // 历史写入失败不覆盖本次操作结果；审计日志仍有记录。
    }
  }

  private String checkNetwork(String operation) {
    try {
      UbuntuNetworkPolicy.requireNetwork(appContext, operation);
      return null;
    } catch (Exception e) {
      // Kotlin 侧 requireNetwork 抛的是 IOException（不受 Java 编译器约束），
      // 不能只 catch RuntimeException，否则策略拦截会冒泡成通用异常。
      String message = e.getMessage();
      return message == null || message.trim().isEmpty() ? "当前网络不可用" : message;
    }
  }

  private void audit(String action, String detail, boolean success) {
    try {
      UbuntuAuditLog.record(appContext, "apt_" + action, detail, success);
    } catch (RuntimeException ignored) {
    }
  }

  private static Consumer<String> progress(ToolContext toolContext) {
    if (toolContext == null) {
      return null;
    }
    return line -> toolContext.reportProgress(line);
  }

  private static int clampLimit(JSONObject input, int defaultValue, int max) {
    int value = input.optInt("limit", defaultValue);
    if (value <= 0) {
      return defaultValue;
    }
    return Math.min(value, max);
  }

  /** 返回 null 表示 packages 类型不对或包含非法字符；空列表表示未提供。 */
  private static List<String> readPackages(JSONObject input) {
    Object raw = input.opt("packages");
    if (raw == null || JSONObject.NULL.equals(raw)) {
      return Collections.emptyList();
    }
    LinkedHashSet<String> unique = new LinkedHashSet<>();
    if (raw instanceof JSONArray) {
      JSONArray array = (JSONArray) raw;
      for (int i = 0; i < array.length(); i++) {
        Object item = array.opt(i);
        if (item == null || JSONObject.NULL.equals(item)) {
          continue;
        }
        if (!(item instanceof String)) {
          return null;
        }
        addPackageTokens(unique, (String) item);
      }
    } else if (raw instanceof String) {
      addPackageTokens(unique, (String) raw);
    } else {
      return null;
    }
    List<String> out = new ArrayList<>(unique);
    for (String pkg : out) {
      if (!PACKAGE_PATTERN.matcher(pkg).matches()) {
        return null;
      }
    }
    return out;
  }

  private static void addPackageTokens(LinkedHashSet<String> out, String raw) {
    if (raw == null) {
      return;
    }
    for (String part : raw.trim().split("[\\s,]+")) {
      if (!part.isEmpty()) {
        out.add(part);
      }
    }
  }

  private static String outputOf(ProotResult result) {
    StringBuilder sb = new StringBuilder();
    if (result.getFailure() != null && !result.getFailure().isEmpty()) {
      sb.append(result.getFailure()).append('\n');
    }
    if (result.getStdout() != null && !result.getStdout().isEmpty()) {
      sb.append(result.getStdout());
    }
    if (result.getStderr() != null && !result.getStderr().isEmpty()) {
      if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') {
        sb.append('\n');
      }
      sb.append(result.getStderr());
    }
    return sb.toString();
  }

  private static String failureMessage(String prefix, ProotResult result) {
    StringBuilder sb = new StringBuilder(prefix).append("：");
    if (result.getFailure() != null && !result.getFailure().isEmpty()) {
      sb.append(result.getFailure());
    } else if (result.getTimedOut()) {
      sb.append("超时");
    } else if (result.getCancelled()) {
      sb.append("已取消");
    } else {
      sb.append("退出码 ").append(result.getExitCode());
    }
    String output = outputOf(result).trim();
    if (!output.isEmpty()) {
      sb.append('\n').append(tail(output, 12_000));
    }
    return sb.toString();
  }

  private static String tail(String text, int maxChars) {
    String trimmed = text.trim();
    if (trimmed.length() <= maxChars) {
      return trimmed;
    }
    int omitted = trimmed.length() - maxChars;
    return "…(前 " + omitted + " 字符已省略)…\n" + trimmed.substring(trimmed.length() - maxChars);
  }

  private static String shellQuote(String value) {
    return "'" + value.replace("'", "'\\''") + "'";
  }

  private static boolean writeText(File file, String text) {
    try (OutputStreamWriter writer =
        new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
      writer.write(text);
      return true;
    } catch (IOException e) {
      return false;
    }
  }
}
