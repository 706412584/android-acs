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
import com.tom.rv2ide.ai.mcp.McpServer;
import com.tom.rv2ide.ai.mcp.McpServerConfig;
import com.tom.rv2ide.ai.mcp.McpToolSource;
import com.tom.rv2ide.ai.mcp.RegistryToolSource;
import com.tom.rv2ide.ai.tool.BaseTool;
import com.tom.rv2ide.ai.tool.BuildVariantPort;
import com.tom.rv2ide.ai.tool.CodeActionsPort;
import com.tom.rv2ide.ai.tool.CodeFormatPort;
import com.tom.rv2ide.ai.tool.DiagnosticsPort;
import com.tom.rv2ide.ai.tool.DocumentSyncPort;
import com.tom.rv2ide.ai.tool.LspNavigationPort;
import com.tom.rv2ide.ai.tool.ShellBackendRegistry;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.ToolExecutionAuditPort;
import com.tom.rv2ide.ai.tool.ToolExecutionScope;
import com.tom.rv2ide.ai.tool.ToolExecutor;
import com.tom.rv2ide.ai.tool.ToolNameFilter;
import com.tom.rv2ide.ai.tool.ToolPermissionService;
import com.tom.rv2ide.ai.tool.ToolRegistry;
import com.tom.rv2ide.ai.tool.WorkspaceSymbolPort;
import com.tom.rv2ide.ai.tool.api.ToolNames;
import com.tom.rv2ide.artificial.agent.AgentOrchestrator;
import com.tom.rv2ide.artificial.agent.AssistantOrchestratorProvider;
import com.tom.rv2ide.artificial.agent.ReportedBuildVariantPort;
import com.tom.rv2ide.artificial.agent.ReportedCodeActionsPort;
import com.tom.rv2ide.artificial.agent.ReportedCodeFormatPort;
import com.tom.rv2ide.artificial.agent.ReportedDiagnosticsPort;
import com.tom.rv2ide.artificial.agent.ReportedDocumentSyncPort;
import com.tom.rv2ide.artificial.agent.ReportedLspNavigationPort;
import com.tom.rv2ide.artificial.agent.ReportedWorkspaceSymbolPort;
import com.tom.rv2ide.artificial.agent.tool.LaunchAppTool;
import com.tom.rv2ide.artificial.agent.tool.LogcatReadTool;
import com.tom.rv2ide.logging.IdeLogBufferHolder;
import com.tom.rv2ide.projects.IProjectManager;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import org.json.JSONObject;

/**
 * 对外 MCP server 的生命周期管理（进程级单例）。
 *
 * <p><b>白名单</b>：暴露项目文件读写编辑、IDE 类型感知（诊断/导航/符号/格式化/代码动作）、
 * 构建闭环、SDK 管理器、git 与 apk_info 共 30 个工具（{@link #WHITELIST}）。
 * 危险工具（{@code shell_execute} / {@code phone_*} / 红队等）**不注册**——注册表裁剪
 * 发生在 {@code ToolRegistry.filtered} 一层，结构上不可达。
 *
 * <p><b>装配</b>：复用 {@link AgentOrchestrator#buildRegistry(boolean, java.util.List)}
 * 的完整工具装配（端口注入与内置对话一致），再按白名单裁剪。不要在控制器里手工
 * {@code new} 每个工具——会漏掉端口注入，工具一调就报「端口未注入」。
 *
 * <p><b>工具上下文按调用现建</b>：{@link #buildContext} 每次调用都重新取当前打开的
 * 项目路径（{@code IProjectManager.projectDirOrNull}）。项目切换后无需重启服务。
 *
 * <p><b>启停</b>：设置页改动偏好后调 {@link #applyFromPrefs()}；进程启动时
 * {@code IDEApplication.onCreate} 也会在后台线程调一次（已开启则恢复监听）。
 * 任何装配/绑定异常都落到 {@link #getLastError()}，不会崩溃应用。
 */
public final class McpServerController {

  /** 外部调用使用的伪会话 id（执行审计按会话分桶用）。 */
  private static final String CONVERSATION_ID = "mcp-external";

  /**
   * 暴露给外部客户端的工具白名单（30 个）。
   *
   * <p>范围：
   * <ul>
   *   <li><b>项目文件</b>：file_read / file_write / file_edit / file_delete / file_move /
   *       file_copy / list_dir / glob / grep —— 路径由 {@code FileToolPathPolicy} 限制在
   *       当前项目根目录内；写/改不逐次确认（同应用内助手），删除/移动逐次确认。
   *   <li><b>IDE 类型感知</b>：diagnostics / lsp_navigate / workspace_symbol / format_code /
   *       code_actions。
   *   <li><b>构建闭环</b>：project_info / build_variant / gradle_build / ide_log_read /
   *       logcat_read / logwire_read / logwire_status / install_apk / launch_app。
   *   <li><b>SDK 与仓库</b>：sdk_list / sdk_install / sdk_uninstall / install_build_tool /
   *       apk_info / git / git_write。
   * </ul>
   */
  public static final Set<String> WHITELIST =
      Collections.unmodifiableSet(
          new LinkedHashSet<>(
              Arrays.asList(
                  // 项目文件
                  ToolNames.FILE_READ,
                  ToolNames.FILE_WRITE,
                  ToolNames.FILE_EDIT,
                  ToolNames.FILE_DELETE,
                  ToolNames.FILE_MOVE,
                  ToolNames.FILE_COPY,
                  ToolNames.LIST_DIR,
                  ToolNames.GLOB,
                  ToolNames.GREP,
                  // IDE 类型感知
                  ToolNames.DIAGNOSTICS,
                  ToolNames.LSP_NAVIGATE,
                  ToolNames.WORKSPACE_SYMBOL,
                  ToolNames.FORMAT_CODE,
                  ToolNames.CODE_ACTIONS,
                  // 构建闭环
                  ToolNames.PROJECT_INFO,
                  ToolNames.BUILD_VARIANT,
                  McpToolSettings.TOOL_GRADLE_BUILD,
                  ToolNames.IDE_LOG_READ,
                  McpToolSettings.TOOL_LOGCAT_READ,
                  ToolNames.LOGWIRE_READ,
                  ToolNames.LOGWIRE_STATUS,
                  McpToolSettings.TOOL_INSTALL_APK,
                  McpToolSettings.TOOL_LAUNCH_APP,
                  // SDK 与仓库
                  ToolNames.SDK_LIST,
                  ToolNames.SDK_INSTALL,
                  ToolNames.SDK_UNINSTALL,
                  ToolNames.INSTALL_BUILD_TOOL,
                  ToolNames.APK_INFO,
                  ToolNames.GIT,
                  ToolNames.GIT_WRITE)));

  private static volatile McpServerController instance;

  public static McpServerController getInstance(Context context) {
    if (instance == null) {
      synchronized (McpServerController.class) {
        if (instance == null) {
          instance = new McpServerController(context.getApplicationContext());
        }
      }
    }
    return instance;
  }

  private final Context appContext;
  private final McpServerPrefs prefs;
  private final Object auditLock = new Object();

  // volatile：状态 getter 不加锁——否则 Compose 主线程读状态会与 applyFromPrefs 的
  // 工具装配（几十个工具构造 + bind）抢同一把锁而卡顿。
  private volatile McpServer server;
  private volatile ToolExecutionScope scope;
  private volatile String lastError = "";
  private volatile ShellBackendRegistry mcpShellBackends;

  private McpServerController(Context appContext) {
    this.appContext = appContext;
    this.prefs = new McpServerPrefs(appContext);
  }

  /**
   * 按当前偏好启停服务。设置页改动偏好后、进程启动时调用。
   *
   * <p>可在任意线程调用（内部有 IO/工具装配）；结果反映在 {@link #isRunning()} 与
   * {@link #getLastError()}。
   */
  public synchronized void applyFromPrefs() {
    if (!prefs.isEnabled()) {
      stopLocked();
      lastError = "";
      return;
    }
    try {
      startLocked();
      lastError = "";
    } catch (Exception e) {
      stopLocked();
      String message = e.getMessage();
      lastError = message == null || message.isEmpty() ? e.getClass().getSimpleName() : message;
    }
  }

  private void startLocked() throws Exception {
    stopLocked();

    McpServerConfig config =
        McpServerConfig.builder()
            .bindHost(prefs.isLanEnabled() ? "0.0.0.0" : "127.0.0.1")
            .port(prefs.getPort())
            .bearerToken(prefs.getOrCreateToken())
            .build();

    AgentOrchestrator orchestrator = AssistantOrchestratorProvider.get();
    ToolRegistry full = orchestrator.buildRegistry(false, null);
    ToolRegistry registry = full.filtered(ToolNameFilter.of(WHITELIST));

    final McpToolSettings settings = new McpToolSettings(appContext, WHITELIST);
    applyMcpToolGuards(registry, orchestrator, settings);

    ToolPermissionService permissions = new ToolPermissionService(settings, registry);
    ToolExecutor executor = new ToolExecutor(registry, permissions, null);

    final ToolExecutionScope runScope =
        ToolExecutionScope.forRun(CONVERSATION_ID, auditPort(), () -> false);
    runScope.startRun();

    final DiagnosticsPort diagnostics =
        new ReportedDiagnosticsPort(
            id ->
                com.tom.rv2ide.lsp.api.ILanguageServerRegistry.getDefault().getServer(id));
    final BuildVariantPort buildVariant = new ReportedBuildVariantPort();
    final DocumentSyncPort documentSync = new ReportedDocumentSyncPort();
    final LspNavigationPort lspNavigation =
        new ReportedLspNavigationPort(
            id -> com.tom.rv2ide.lsp.api.ILanguageServerRegistry.getDefault().getServer(id));
    final WorkspaceSymbolPort workspaceSymbol = new ReportedWorkspaceSymbolPort();
    final CodeFormatPort codeFormat =
        new ReportedCodeFormatPort(
            id -> com.tom.rv2ide.lsp.api.ILanguageServerRegistry.getDefault().getServer(id));
    // code_actions 写盘后要走同一条 documentSync 通知编辑器刷新（与内置对话一致）。
    final ReportedCodeActionsPort codeActions =
        new ReportedCodeActionsPort(
            id -> com.tom.rv2ide.lsp.api.ILanguageServerRegistry.getDefault().getServer(id));
    codeActions.setDocumentSync(documentSync);

    McpToolSource source =
        new RegistryToolSource(
            registry,
            executor,
            () ->
                buildContext(
                    settings,
                    runScope,
                    diagnostics,
                    buildVariant,
                    documentSync,
                    lspNavigation,
                    workspaceSymbol,
                    codeFormat,
                    codeActions));

    McpServer newServer = new McpServer(config, source);
    this.scope = runScope;
    this.server = newServer;
    newServer.start();
  }

  private void stopLocked() {
    mcpShellBackends = null;
    McpServer current = server;
    server = null;
    if (current != null) {
      try {
        current.stop();
      } catch (RuntimeException ignored) {
      }
    }
    ToolExecutionScope currentScope = scope;
    scope = null;
    if (currentScope != null) {
      try {
        currentScope.finishRun();
      } catch (RuntimeException ignored) {
      }
    }
  }

  /**
   * 在裁剪后的注册表上按名覆盖 MCP 专用守卫（不改原工具与内置对话行为）。
   *
   * <ul>
   *   <li>给 launch_app / logcat_read 换用专用 shell 注册表：活动后端取
   *       {@code settings.getShellBackendId()}（Shizuku 可用用 shizuku）。共享注册表的活动
   *       后端来自 AgentToolSettings 的全局选择（常为 termux），受控模式下不回退，否则会
   *       出现「Shizuku 可用却 launch_app 必败 / logcat_read 额外弹确认」。
   *   <li>launch_app 补确认门（原工具 needsConfirmation=false）。
   *   <li>format_code / code_actions 与 file_write 同写盘风险级，按用户选择免逐次确认。
   *   <li>敏感路径守卫（.git / Gradle 构建脚本等，写/改前弹确认）与 apk_info 项目内路径守卫。
   * </ul>
   */
  private void applyMcpToolGuards(
      ToolRegistry registry, AgentOrchestrator orchestrator, McpToolSettings settings) {
    ShellBackendRegistry shellBackends = orchestrator.buildShellBackends();
    shellBackends.setActiveId(settings.getShellBackendId());
    this.mcpShellBackends = shellBackends;
    registry.register(new LaunchAppTool(appContext, shellBackends));
    wrapConfirm(registry, McpToolSettings.TOOL_LAUNCH_APP, true);
    registry.register(new LogcatReadTool(appContext, shellBackends));

    wrapConfirm(registry, ToolNames.FORMAT_CODE, false);
    wrapConfirm(registry, ToolNames.CODE_ACTIONS, false);

    for (String name :
        new String[] {
          ToolNames.FILE_WRITE,
          ToolNames.FILE_EDIT,
          ToolNames.FILE_MOVE,
          ToolNames.FILE_COPY,
          ToolNames.FILE_DELETE
        }) {
      guardPath(registry, name, McpGuardTool.Kind.SENSITIVE_WRITE);
    }
    guardPath(registry, ToolNames.APK_INFO, McpGuardTool.Kind.PROJECT_APK);
  }

  private void wrapConfirm(ToolRegistry registry, String name, boolean confirmRequired) {
    BaseTool tool = registry.get(name);
    if (tool != null) {
      registry.register(new McpConfirmingTool(tool, confirmRequired));
    }
  }

  private void guardPath(ToolRegistry registry, String name, McpGuardTool.Kind kind) {
    BaseTool tool = registry.get(name);
    if (tool != null) {
      registry.register(new McpGuardTool(tool, appContext, kind));
    }
  }

  private ToolContext buildContext(
      McpToolSettings settings,
      ToolExecutionScope runScope,
      DiagnosticsPort diagnostics,
      BuildVariantPort buildVariant,
      DocumentSyncPort documentSync,
      LspNavigationPort lspNavigation,
      WorkspaceSymbolPort workspaceSymbol,
      CodeFormatPort codeFormat,
      CodeActionsPort codeActions) {
    // 每次调用按当前 Shizuku 可用性刷新活动后端：服务启动时 Shizuku 可能尚未就绪，
    // 之后才授权；若不刷新，受控 shell 的 activeId 会停在 termux，launch_app 必败。
    ShellBackendRegistry shells = mcpShellBackends;
    if (shells != null) {
      shells.setActiveId(settings.getShellBackendId());
    }
    String projectPath = currentProjectPath();
    return ToolContext.builder()
        .homePath(projectPath)
        .openProjectPath(projectPath)
        .conversationId(CONVERSATION_ID)
        .settings(settings)
        .executionScope(runScope)
        .cancellation(runScope)
        // 文件工具靠 homePath（当前项目）限定读写范围：FileToolPathPolicy 拒绝项目外路径。
        .documentSync(documentSync)
        .diagnostics(diagnostics)
        .lspNavigation(lspNavigation)
        .workspaceSymbol(workspaceSymbol)
        .codeFormat(codeFormat)
        .codeActions(codeActions)
        .ideLog(IdeLogBufferHolder.INSTANCE.get())
        .buildVariant(buildVariant)
        .build();
  }

  private static String currentProjectPath() {
    try {
      File dir = IProjectManager.getInstance().getProjectDirOrNull();
      return dir == null ? "" : dir.getAbsolutePath();
    } catch (RuntimeException e) {
      return "";
    }
  }

  /** 审计文件单文件上限：超过后轮换到 audit.1.jsonl（覆盖旧备份），避免无限增长。 */
  private static final long AUDIT_MAX_BYTES = 5L * 1024 * 1024;

  /**
   * 审计端口：每条工具执行事件以 JSONL 追加到 {@code files/mcp-server/audit.jsonl}，
   * fsync 后才算记录成功（与内置会话的 durable 语义一致）。
   *
   * <p>参数正文与工具结果正文**不落盘**：{@code ToolExecutor} 会把 arguments 与 content
   * 写进事件 details，这里把它们替换成长度 + 指纹（argumentsFingerprint），避免凭据/代码
   * 片段进入审计文件。文件超过 {@link #AUDIT_MAX_BYTES} 时轮换。
   */
  private ToolExecutionAuditPort auditPort() {
    final File dir = new File(appContext.getFilesDir(), "mcp-server");
    final File file = new File(dir, "audit.jsonl");
    return new ToolExecutionAuditPort() {
      @Override
      public void appendDurable(Event event) throws IOException {
        synchronized (auditLock) {
          if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建 MCP 审计目录: " + dir);
          }
          rotateIfNeeded(dir, file);
          String line;
          try {
            JSONObject json = event.toJson();
            sanitizeDetails(json.optJSONObject("details"));
            line = json.toString();
          } catch (org.json.JSONException e) {
            throw new IOException("无法序列化 MCP 审计事件", e);
          }
          try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write(line.getBytes(StandardCharsets.UTF_8));
            out.write('\n');
            out.getFD().sync();
          }
        }
      }
    };
  }

  /** 去掉 details 里的参数/结果/命令/文件脚本正文，只留长度与指纹。 */
  private static void sanitizeDetails(JSONObject details) throws org.json.JSONException {
    if (details == null) {
      return;
    }
    sanitizeField(details, "arguments", "argumentsLength", "argumentsFingerprint");
    sanitizeField(details, "content", "contentLength", null);
    sanitizeField(details, "command", "commandLength", "commandFingerprint");
    sanitizeField(details, "files", "filesLength", "filesFingerprint");
  }

  private static void sanitizeField(
      JSONObject details, String field, String lengthKey, String fingerprintKey)
      throws org.json.JSONException {
    Object value = details.opt(field);
    if (value == null) {
      return;
    }
    String text = String.valueOf(value);
    details.remove(field);
    details.put(lengthKey, text.length());
    if (fingerprintKey != null) {
      details.put(fingerprintKey, ToolExecutionScope.fingerprint(text));
    }
  }

  private static void rotateIfNeeded(File dir, File file) {
    if (!file.exists() || file.length() < AUDIT_MAX_BYTES) {
      return;
    }
    File backup = new File(dir, "audit.1.jsonl");
    if (backup.exists()) {
      backup.delete();
    }
    file.renameTo(backup);
  }

  public boolean isRunning() {
    McpServer current = server;
    return current != null && current.isRunning();
  }

  /** 最近一次启动失败的原因；成功启动或已停止时为相关状态。 */
  public String getLastError() {
    return lastError;
  }

  public String getBoundHost() {
    return prefs.isLanEnabled() ? "0.0.0.0" : "127.0.0.1";
  }

  public int getBoundPort() {
    McpServer current = server;
    return current == null ? prefs.getPort() : current.getPort();
  }

  public int getActiveRequests() {
    McpServer current = server;
    return current == null ? 0 : current.getActiveRequests();
  }

  public long getTotalRequests() {
    McpServer current = server;
    return current == null ? 0 : current.getTotalRequests();
  }

  public McpServerPrefs getPrefs() {
    return prefs;
  }
}
