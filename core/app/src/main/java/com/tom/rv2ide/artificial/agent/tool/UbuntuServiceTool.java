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
import com.tom.rv2ide.ubuntu.LocalPreview;
import com.tom.rv2ide.ubuntu.UbuntuServiceManager;
import com.tom.rv2ide.ubuntu.UbuntuServiceProfiles;
import com.tom.rv2ide.ubuntu.UbuntuServiceSpec;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * 管理 Ubuntu（proot）里的本地常驻服务：列表、启动、停止、状态、日志与本地预览地址。
 *
 * <p>服务进程与日志由 {@link UbuntuServiceManager} 统一管理；`autoRestart=true` 的服务
 * 启动后会拉起保活前台服务，异常退出按退避自动重启。`preview` 只返回
 * `http://127.0.0.1:<port>/`（默认不打开界面，可传 open=true 主动打开内置 WebView）。
 */
public final class UbuntuServiceTool extends BaseTool {

  private final Context appContext;

  public UbuntuServiceTool(Context context) {
    this.appContext = context.getApplicationContext();
  }

  @Override
  public String getName() {
    return ToolNames.UBUNTU_SERVICE;
  }

  @Override
  public String getDescription() {
    return "管理 Ubuntu（proot）里的本地服务（内置 redis / nginx / python-http 及自定义服务）。"
        + "动作：list（列出服务与状态）、start（service=id 启动，同步等待端口就绪最多 12 秒）、"
        + "stop、status、logs（lines 取尾部行数）、preview（返回 http://127.0.0.1:<port>/，"
        + "可传 service 或直接传 port；open=true 时打开内置预览页）。"
        + "服务需要先安装 Ubuntu 环境（install_build_tool tool=ubuntu）；启动前通常先用 "
        + "ubuntu_apt 或 ubuntu_component 装好对应包。";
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
    // 权限层只按工具（不看 action）判定确认；本工具含 start/stop 等写动作，统一走确认。
    return true;
  }

  @Override
  public JSONObject getParameters() throws JSONException {
    JSONObject action =
        new JSONObject()
            .put("type", "string")
            .put("description", "动作：list / start / stop / status / logs / preview（默认 list）")
            .put(
                "enum",
                new JSONArray()
                    .put("list")
                    .put("start")
                    .put("stop")
                    .put("status")
                    .put("logs")
                    .put("preview"));
    return new JSONObject()
        .put("type", "object")
        .put(
            "properties",
            new JSONObject()
                .put("action", action)
                .put(
                    "service",
                    new JSONObject()
                        .put("type", "string")
                        .put("description", "服务 id（start/stop/status/logs/preview 使用，如 redis）"))
                .put(
                    "lines",
                    new JSONObject()
                        .put("type", "number")
                        .put("description", "仅 logs：返回尾部行数，默认 200"))
                .put(
                    "port",
                    new JSONObject()
                        .put("type", "number")
                        .put("description", "仅 preview：直接指定要预览的本地端口（1..65535）"))
                .put(
                    "open",
                    new JSONObject()
                        .put("type", "boolean")
                        .put("description", "仅 preview：true 时打开内置预览页（默认 false 只返回 URL）")))
        .put("required", new JSONArray());
  }

  @Override
  public ToolResult execute(JSONObject input, ToolContext toolContext) {
    String action = input.optString("action", "list").trim().toLowerCase(Locale.ROOT);
    if (action.isEmpty()) {
      action = "list";
    }
    if ("list".equals(action)) {
      return doList();
    }
    if ("start".equals(action)) {
      return doStart(input, toolContext);
    }
    if ("stop".equals(action)) {
      return doStop(input);
    }
    if ("status".equals(action)) {
      return doStatus(input);
    }
    if ("logs".equals(action)) {
      return doLogs(input);
    }
    if ("preview".equals(action)) {
      return doPreview(input);
    }
    return error("未知 action：" + action + "。可用：list / start / stop / status / logs / preview");
  }

  private ToolResult doList() {
    List<UbuntuServiceSpec> specs = UbuntuServiceProfiles.listSpecs(appContext);
    List<UbuntuServiceManager.Status> statuses = UbuntuServiceManager.list(appContext);
    Map<String, UbuntuServiceManager.Status> byId = new HashMap<>();
    for (UbuntuServiceManager.Status status : statuses) {
      byId.put(status.getId(), status);
    }
    StringBuilder sb = new StringBuilder("Ubuntu 服务：\n");
    java.util.HashSet<String> seen = new java.util.HashSet<>();
    for (UbuntuServiceSpec spec : specs) {
      seen.add(spec.getId());
      UbuntuServiceManager.Status status = byId.get(spec.getId());
      sb.append("- ").append(spec.getId()).append(" — ").append(spec.getTitle()).append('\n');
      if (status == null) {
        sb.append("  状态：STOPPED");
      } else {
        sb.append("  状态：").append(status.getState());
      }
      if (status != null && status.getPid() != null) {
        sb.append(" pid=").append(status.getPid());
      }
      if (spec.getPort() != null) {
        sb.append(" port=").append(spec.getPort());
      }
      sb.append(" autoRestart=").append(spec.getAutoRestart()).append('\n');
      sb.append("  命令：").append(spec.getCommand()).append('\n');
      if (status != null && status.getLastError() != null) {
        sb.append("  最近错误：").append(status.getLastError()).append('\n');
      }
    }
    for (UbuntuServiceManager.Status status : statuses) {
      if (seen.contains(status.getId())) {
        continue;
      }
      UbuntuServiceSpec spec = UbuntuServiceManager.spec(appContext, status.getId());
      sb.append("- ").append(status.getId());
      if (spec != null) {
        sb.append(" — ").append(spec.getTitle()).append('\n');
        sb.append("  命令：").append(spec.getCommand()).append('\n');
      } else {
        sb.append('\n');
      }
      sb.append("  状态：").append(status.getState());
      if (status.getPid() != null) {
        sb.append(" pid=").append(status.getPid());
      }
      if (status.getPort() != null) {
        sb.append(" port=").append(status.getPort());
      }
      sb.append('\n');
      if (status.getLastError() != null) {
        sb.append("  最近错误：").append(status.getLastError()).append('\n');
      }
    }
    sb.append("启动：action=start service=<id>；日志：action=logs service=<id>。");
    return ok(ToolResult.truncateContent(sb.toString()));
  }

  private ToolResult doStart(JSONObject input, ToolContext toolContext) {
    String id = serviceId(input);
    if (id.isEmpty()) {
      return error("start 需要 service 参数（服务 id，如 redis / nginx / python-http）");
    }
    UbuntuServiceSpec spec = UbuntuServiceProfiles.findSpec(appContext, id);
    if (spec == null) {
      spec = UbuntuServiceManager.spec(appContext, id);
    }
    if (spec == null) {
      StringBuilder ids = new StringBuilder();
      for (UbuntuServiceSpec item : UbuntuServiceProfiles.listSpecs(appContext)) {
        if (ids.length() > 0) {
          ids.append(" / ");
        }
        ids.append(item.getId());
      }
      return error("未知服务：" + id + "。可用：" + ids);
    }
    if (toolContext != null) {
      toolContext.reportProgress("启动 Ubuntu 服务 " + spec.getId());
    }
    StringBuilder startupLog = new StringBuilder();
    Function1<String, Unit> onLog =
        line -> {
          synchronized (startupLog) {
            if (startupLog.length() < 4_000) {
              startupLog.append(line).append('\n');
            }
          }
          if (toolContext != null) {
            toolContext.reportProgress(line);
          }
          return Unit.INSTANCE;
        };
    UbuntuServiceManager.Status status;
    try {
      status = UbuntuServiceManager.start(appContext, spec, onLog);
    } catch (RuntimeException e) {
      audit("service_tool_start", "id=" + id + " exception=" + e.getMessage(), false);
      return error("启动服务失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
    }
    audit(
        "service_tool_start",
        "id=" + id + " state=" + status.getState() + " pid=" + status.getPid(),
        status.getState() == UbuntuServiceManager.State.RUNNING);
    if (status.getState() == UbuntuServiceManager.State.RUNNING) {
      StringBuilder sb = new StringBuilder("服务已启动：").append(status.getId());
      sb.append("\n").append(formatStatus(spec, status));
      if (spec.getPort() != null) {
        sb.append("\n预览地址：").append(LocalPreview.previewUrl(spec.getPort()));
      }
      String log = UbuntuServiceManager.logs(appContext, spec.getId(), 15);
      if (!log.isEmpty()) {
        sb.append("\n最近日志：\n").append(log);
      }
      return ok(ToolResult.truncateContent(sb.toString()));
    }
    StringBuilder sb = new StringBuilder("服务启动失败：").append(status.getId());
    sb.append("\n状态：").append(status.getState());
    if (status.getLastError() != null) {
      sb.append("\n原因：").append(status.getLastError());
    }
    String log = UbuntuServiceManager.logs(appContext, spec.getId(), 30);
    if (log.isEmpty()) {
      synchronized (startupLog) {
        log = startupLog.toString().trim();
      }
    }
    if (!log.isEmpty()) {
      sb.append("\n日志：\n").append(log);
    }
    return error(ToolResult.truncateContent(sb.toString()));
  }

  private ToolResult doStop(JSONObject input) {
    String id = serviceId(input);
    if (id.isEmpty()) {
      return error("stop 需要 service 参数（服务 id）");
    }
    UbuntuServiceManager.Status status = UbuntuServiceManager.stop(appContext, id);
    audit("service_tool_stop", "id=" + id + " state=" + status.getState(), true);
    UbuntuServiceSpec spec = UbuntuServiceManager.spec(appContext, id);
    StringBuilder sb = new StringBuilder("服务已停止：").append(id);
    if (spec != null) {
      sb.append("\n").append(formatStatus(spec, status));
    } else {
      sb.append("\n状态：").append(status.getState());
    }
    return ok(ToolResult.truncateContent(sb.toString()));
  }

  private ToolResult doStatus(JSONObject input) {
    String id = serviceId(input);
    if (id.isEmpty()) {
      return error("status 需要 service 参数（服务 id）");
    }
    UbuntuServiceSpec spec = UbuntuServiceManager.spec(appContext, id);
    if (spec == null) {
      return error("未知服务：" + id + "。先用 action=list 查看可用服务。");
    }
    UbuntuServiceManager.Status status = UbuntuServiceManager.status(appContext, id);
    StringBuilder sb = new StringBuilder();
    sb.append(spec.getId()).append(" — ").append(spec.getTitle()).append('\n');
    sb.append("命令：").append(spec.getCommand()).append('\n');
    sb.append(formatStatus(spec, status));
    if (spec.getPort() != null) {
      sb.append("\n预览地址：").append(LocalPreview.previewUrl(spec.getPort()));
    }
    return ok(ToolResult.truncateContent(sb.toString()));
  }

  private ToolResult doLogs(JSONObject input) {
    String id = serviceId(input);
    if (id.isEmpty()) {
      return error("logs 需要 service 参数（服务 id）");
    }
    int lines = input.optInt("lines", input.optInt("limit", 200));
    if (lines <= 0) {
      lines = 200;
    }
    lines = Math.min(lines, 2000);
    String log = UbuntuServiceManager.logs(appContext, id, lines);
    if (log.trim().isEmpty()) {
      return ok("服务 " + id + " 暂无日志。日志文件：" + com.tom.rv2ide.ubuntu.UbuntuPaths.serviceLogFile(appContext, id).getAbsolutePath());
    }
    return ok(ToolResult.truncateContent("服务 " + id + " 最近日志：\n" + log));
  }

  private ToolResult doPreview(JSONObject input) {
    Integer port = null;
    if (input.has("port") && !input.isNull("port")) {
      int rawPort = input.optInt("port", 0);
      if (rawPort > 0) {
        if (rawPort > 65535) {
          return error("端口超出范围（1..65535）：" + rawPort);
        }
        port = rawPort;
      }
    }
    String id = serviceId(input);
    UbuntuServiceSpec spec = null;
    if (port == null) {
      if (id.isEmpty()) {
        return error("preview 需要 service 参数，或直接传 port（1..65535）");
      }
      spec = UbuntuServiceManager.spec(appContext, id);
      if (spec == null) {
        return error("未知服务：" + id + "。先用 action=list 查看可用服务。");
      }
      port = spec.getPort();
      if (port == null) {
        return error("服务 " + id + " 没有配置端口，无法生成预览地址；可以直接传 port 参数。");
      }
    }
    String url = LocalPreview.previewUrl(port);
    boolean open = input.optBoolean("open", false);
    String openedNote = "";
    if (open) {
      try {
        LocalPreview.open(appContext, port);
        openedNote = "\n已打开本地预览页。";
      } catch (RuntimeException e) {
        openedNote =
            "\n打开预览页失败："
                + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
      }
    }
    StringBuilder sb = new StringBuilder();
    sb.append("预览地址：").append(url).append(openedNote);
    sb.append("\n说明：proot 与宿主共享回环，服务监听 127.0.0.1:").append(port)
        .append(" 即可直接访问；默认只返回地址（open=true 可打开内置 WebView）。");
    if (spec != null) {
      sb.append("\n服务：").append(spec.getId()).append(" — ").append(spec.getTitle());
    }
    return ok(ToolResult.truncateContent(sb.toString()));
  }

  private String formatStatus(
      UbuntuServiceSpec spec, UbuntuServiceManager.Status status) {
    StringBuilder sb = new StringBuilder();
    sb.append("状态：").append(status.getState());
    if (status.getPid() != null) {
      sb.append(" pid=").append(status.getPid());
    }
    if (status.getPort() != null) {
      sb.append(" port=").append(status.getPort());
    }
    if (spec != null) {
      sb.append(" autoRestart=").append(spec.getAutoRestart());
    }
    if (status.getLastError() != null) {
      sb.append("\n最近错误：").append(status.getLastError());
    }
    if (status.getLogFile() != null) {
      sb.append("\n日志文件：").append(status.getLogFile());
    }
    return sb.toString();
  }

  private static String serviceId(JSONObject input) {
    String id = input.optString("service", "").trim();
    if (id.isEmpty()) {
      id = input.optString("id", "").trim();
    }
    if (id.isEmpty()) {
      id = input.optString("name", "").trim();
    }
    return id;
  }

  private void audit(String action, String detail, boolean success) {
    try {
      com.tom.rv2ide.utils.UbuntuAuditLog.record(appContext, action, detail, success);
    } catch (RuntimeException ignored) {
    }
  }
}
