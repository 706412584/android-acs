package com.tom.rv2ide.ai.agent.prompt;

/** 发送时固定；运行、插入消息与队列使用同一份配置。 */
public final class RunConfiguration {
  private final ChatMode chatMode;
  private final WorkStyle workStyle;
  private final com.tom.rv2ide.ai.tool.ToolSettingsPort inheritedSettings;

  public RunConfiguration(ChatMode chatMode, WorkStyle workStyle) {
    this(chatMode, workStyle, null);
  }

  private RunConfiguration(ChatMode chatMode, WorkStyle workStyle,
      com.tom.rv2ide.ai.tool.ToolSettingsPort inheritedSettings) {
    this.inheritedSettings = inheritedSettings;
    this.chatMode = chatMode == null ? ChatMode.DEFAULT : chatMode;
    this.workStyle = workStyle == null ? WorkStyle.DEFAULT : workStyle;
  }

  public ChatMode getChatMode() { return chatMode; }
  public WorkStyle getWorkStyle() { return workStyle; }

  public RunConfiguration inheritTools(com.tom.rv2ide.ai.tool.ToolSettingsPort settings) {
    return new RunConfiguration(chatMode, workStyle, settings);
  }

  public com.tom.rv2ide.ai.tool.ToolSettingsPort toolSettings(
      com.tom.rv2ide.ai.tool.ToolSettingsPort base, java.util.Set<String> readOnlyAgents) {
    return toolSettings(base, readOnlyAgents, false);
  }

  /**
   * 带破甲开关的版本：{@code hardcore} 仅在红队/无限制模式下生效，其余模式行为不变。
   *
   * <p>生效时：危险工具/shell 执行确认自动放行、file_read 上限放宽（敏感档与
   * 硬性 DENY 仍拦截——见 {@link com.tom.rv2ide.ai.tool.RunToolSettings}）。
   */
  public com.tom.rv2ide.ai.tool.ToolSettingsPort toolSettings(
      com.tom.rv2ide.ai.tool.ToolSettingsPort base, java.util.Set<String> readOnlyAgents,
      boolean hardcore) {
    if (inheritedSettings != null) base = inheritedSettings;
    boolean hardcoreEffective = hardcore
        && (chatMode == ChatMode.REDTEAM || chatMode == ChatMode.UNRESTRICTED);
    java.util.Set<String> allowed = null;
    if (chatMode == ChatMode.CHAT) {
      allowed = java.util.Collections.emptySet();
    } else if (chatMode == ChatMode.PLAN
        || com.tom.rv2ide.ai.tool.ToolSettingsPort.PERMISSION_READONLY.equals(base.getPermissionMode())) {
      // 不按 READ/GENERATE 分类放行：部分混合工具也可写盘、启动任务或访问设备。
      allowed = new java.util.HashSet<>(java.util.Arrays.asList(
          "file_read", "list_dir", "glob", "grep", "codegraph", "diagnostics", "lsp_navigate",
          "workspace_symbol", "project_info", "web_search", "web_fetch", "skill", "todo_update",
          "ask_user_question", "request_project_binding", "conversation_read",
          // 只读环境工具（审查 R1）：与项目绑定无关，且查询无副作用——
          // PLAN/READONLY 模式的「查环境」诉求与 AGENT 一致；安装/卸载类不在
          // 这里（有副作用，PLAN 模式的语义就是不做修改）。
          "sdk_list", "ide_log_read", "ssh_info"));
      allowed.addAll(readOnlyAgents);
    }
    // REDTEAM 模式：allowed=null（不收窄工具面——红队需要 shell/文件/全套 redteam_*），
    // 保留确认语义（工具自声明的确认与敏感档照常生效，不引入原版"全局放行"语义）。
    // redteam_* 工具自身的授权门在工具实现层（未授权一律拒绝执行）。
    return new com.tom.rv2ide.ai.tool.RunToolSettings(base, allowed,
        chatMode == ChatMode.CONTROL || chatMode == ChatMode.REDTEAM,
        hardcoreEffective, hardcoreEffective);
  }

  @Override public boolean equals(Object other) {
    if (!(other instanceof RunConfiguration)) return false;
    RunConfiguration config = (RunConfiguration) other;
    return chatMode == config.chatMode && workStyle == config.workStyle
        && inheritedSettings == config.inheritedSettings;
  }

  @Override public int hashCode() {
    return 31 * (31 * chatMode.hashCode() + workStyle.hashCode()) + System.identityHashCode(inheritedSettings);
  }
}
