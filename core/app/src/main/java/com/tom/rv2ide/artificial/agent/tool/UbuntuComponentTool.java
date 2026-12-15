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
import com.tom.rv2ide.ubuntu.UbuntuComponent;
import com.tom.rv2ide.ubuntu.UbuntuComponentCatalog;
import java.util.List;
import java.util.Locale;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Ubuntu 常用组件栈目录与一键安装（Python/Node/Web/Rust/Go/常用工具）。
 *
 * <p>配方与安装执行全部在 {@link UbuntuComponentCatalog}，本工具只做参数分发与结果整理；
 * 安装会下载 apt 包，因此需要确认。
 */
public final class UbuntuComponentTool extends BaseTool {

  private final Context appContext;

  public UbuntuComponentTool(Context context) {
    this.appContext = context.getApplicationContext();
  }

  @Override
  public String getName() {
    return ToolNames.UBUNTU_COMPONENT;
  }

  @Override
  public String getDescription() {
    return "Ubuntu（proot）常用组件栈目录与一键安装。"
        + "action=list 列出可用组件（id/说明/apt 包）；"
        + "action=install component=<id> 通过 apt 自动安装（先 apt-get update），"
        + "适合一次装齐 Python 数据栈、Node.js、Web、Rust、Go、常用命令行工具。"
        + "需要已安装 Ubuntu 环境（install_build_tool tool=ubuntu）。";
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
    // 安装会下载并改动 Ubuntu 环境，统一走确认。
    return true;
  }

  @Override
  public JSONObject getParameters() throws JSONException {
    JSONObject action =
        new JSONObject()
            .put("type", "string")
            .put("description", "动作：list（列出组件）或 install（安装组件，需 component）")
            .put("enum", new JSONArray().put("list").put("install"));
    return new JSONObject()
        .put("type", "object")
        .put(
            "properties",
            new JSONObject()
                .put("action", action)
                .put(
                    "component",
                    new JSONObject()
                        .put("type", "string")
                        .put("description", "仅 install：组件 id（先用 action=list 查看）")))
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
    if ("install".equals(action)) {
      return doInstall(input, toolContext);
    }
    return error("未知 action：" + action + "。可用：list / install");
  }

  private ToolResult doList() {
    List<UbuntuComponent> components = UbuntuComponentCatalog.list(appContext);
    StringBuilder sb = new StringBuilder("Ubuntu 组件目录：\n");
    for (UbuntuComponent component : components) {
      sb.append("- ")
          .append(component.getId())
          .append(" — ")
          .append(component.getTitle())
          .append('\n');
      if (!component.getDescription().isEmpty()) {
        sb.append("  ").append(component.getDescription()).append('\n');
      }
      sb.append("  packages: ").append(String.join(", ", component.getPackages())).append('\n');
      if (!component.getPostCommands().isEmpty()) {
        sb.append("  post: ").append(String.join("; ", component.getPostCommands())).append('\n');
      }
    }
    sb.append("安装：action=install component=<id>");
    return ok(ToolResult.truncateContent(sb.toString()));
  }

  private ToolResult doInstall(JSONObject input, ToolContext toolContext) {
    String id = input.optString("component", "").trim();
    if (id.isEmpty()) {
      id = input.optString("id", "").trim();
    }
    if (id.isEmpty()) {
      id = input.optString("component_id", "").trim();
    }
    if (id.isEmpty()) {
      return error("install 需要 component 参数（组件 id，先 action=list 查看）");
    }
    UbuntuComponent component = UbuntuComponentCatalog.get(appContext, id);
    if (component == null) {
      StringBuilder ids = new StringBuilder();
      for (UbuntuComponent item : UbuntuComponentCatalog.list(appContext)) {
        if (ids.length() > 0) {
          ids.append(" / ");
        }
        ids.append(item.getId());
      }
      return error("未知组件：" + id + "。可用：" + ids);
    }
    if (toolContext != null) {
      toolContext.reportProgress("安装 Ubuntu 组件 " + component.getId());
    }
    StringBuilder output = new StringBuilder();
    Function1<String, Unit> onOutput =
        line -> {
          synchronized (output) {
            output.append(line).append('\n');
          }
          if (toolContext != null) {
            toolContext.reportProgress(line);
          }
          return Unit.INSTANCE;
        };
    boolean success;
    try {
      success = UbuntuComponentCatalog.install(appContext, component.getId(), onOutput);
    } catch (RuntimeException e) {
      return error(
          "安装异常："
              + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
    }
    String log;
    synchronized (output) {
      log = output.toString().trim();
    }
    if (success) {
      StringBuilder sb = new StringBuilder("组件安装完成：").append(component.getId());
      if (!log.isEmpty()) {
        sb.append('\n').append(log);
      }
      return ok(ToolResult.truncateContent(sb.toString()));
    }
    StringBuilder sb = new StringBuilder("组件安装失败：").append(component.getId());
    if (!log.isEmpty()) {
      sb.append('\n').append(log);
    }
    return error(ToolResult.truncateContent(sb.toString()));
  }
}
