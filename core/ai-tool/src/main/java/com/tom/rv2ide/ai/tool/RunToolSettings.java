package com.tom.rv2ide.ai.tool;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 每次运行的权限上限；只收紧原设置，不能通过模板或嵌套调用放宽。 */
public final class RunToolSettings implements ToolSettingsPort {
  private final ToolSettingsPort delegate;
  private final Set<String> allowedTools;
  private final Set<String> enabledTools;
  private final String permissionMode;
  private final boolean requireConfirmation;
  private final boolean autoApproval;
  private final boolean readCapsRaised;

  /** allowedTools 为 null 表示不额外限制，空集合表示禁止所有工具。 */
  public RunToolSettings(ToolSettingsPort delegate, Set<String> allowedTools,
      boolean requireConfirmation) {
    this(delegate, allowedTools, requireConfirmation, false, false);
  }

  /**
   * 完整构造：在确认语义之外带上破甲开关的两个模式级能力。
   *
   * @param autoApproval 跳过危险工具与 shell 执行确认（敏感档与硬性 DENY 除外）
   * @param readCapsRaised 放宽 file_read 的行数/字节上限
   */
  public RunToolSettings(ToolSettingsPort delegate, Set<String> allowedTools,
      boolean requireConfirmation, boolean autoApproval, boolean readCapsRaised) {
    this.delegate = delegate == null ? ToolSettingsPort.defaults() : delegate;
    this.allowedTools = allowedTools == null ? null
        : Collections.unmodifiableSet(new HashSet<>(allowedTools));
    this.enabledTools = Collections.unmodifiableSet(new HashSet<>(this.delegate.getEnabledToolNames()));
    this.permissionMode = this.delegate.getPermissionMode();
    this.requireConfirmation = requireConfirmation;
    this.autoApproval = autoApproval;
    this.readCapsRaised = readCapsRaised;
  }

  @Override public boolean isAutoApprovalEnabled() { return autoApproval; }
  @Override public boolean areReadCapsRaised() { return readCapsRaised; }
  @Override public boolean isPrivilegedUnrestricted() {
    // 每次运行可以收紧确认，但不能把彻底放开特权后端的开关意外漏给受限运行。
    return !requireConfirmation && delegate.isPrivilegedUnrestricted();
  }

  @Override public boolean allowsTool(String name) {
    return (allowedTools == null || allowedTools.contains(name)) && delegate.allowsTool(name)
        && (enabledTools.isEmpty() || enabledTools.contains(name));
  }

  @Override public String getPermissionMode() {
    String current = delegate.getPermissionMode();
    if (PERMISSION_READONLY.equals(permissionMode) || PERMISSION_READONLY.equals(current))
      return PERMISSION_READONLY;
    if (requireConfirmation || PERMISSION_CONFIRM.equals(permissionMode)
        || PERMISSION_CONFIRM.equals(current)) return PERMISSION_CONFIRM;
    // unlimited 透传：ControlledShellBackend 靠这个值跳过 shell 执行身份审计弹窗。
    // 折叠成 AUTO 会让 unlimited 永远不生效（RunToolSettings 是工具上下文实际
    // 读到的 settings，见 RunConfiguration.toolSettings）。CONTROL 模式的
    // requireConfirmation 已在上面收紧为 CONFIRM，不受影响。
    if (PERMISSION_UNLIMITED.equals(permissionMode) || PERMISSION_UNLIMITED.equals(current))
      return PERMISSION_UNLIMITED;
    return PERMISSION_AUTO;
  }

  @Override public Set<String> getEnabledToolNames() { return delegate.getEnabledToolNames(); }
  @Override public String getShellBackendId() { return delegate.getShellBackendId(); }
  @Override public String getShellBackendId(String projectPath) {
    return delegate.getShellBackendId(projectPath);
  }
  @Override public boolean areDangerousToolsConfirmed() {
    return !requireConfirmation && delegate.areDangerousToolsConfirmed();
  }
  @Override public boolean hasDangerousToolRule(String key) {
    return !requireConfirmation && delegate.hasDangerousToolRule(key);
  }
  @Override public void rememberDangerousToolRule(String key) { delegate.rememberDangerousToolRule(key); }
  @Override public boolean confirmDangerousTool(String name, String arguments) {
    return confirmDangerousTool("", name, arguments);
  }
  @Override public boolean confirmDangerousTool(String conversationId, String name, String arguments) {
    // 破甲模式：危险工具确认直接放行（敏感档走 confirmSensitiveTool，不受此影响）。
    if (autoApproval) {
      com.tom.rv2ide.ai.tool.api.ErrorLog.record(
          "hardcore", "危险工具确认自动放行", null,
          "tool=" + name + " conversation=" + conversationId);
      return true;
    }
    return requireConfirmation ? delegate.confirmSensitiveTool(conversationId, name, arguments)
        : delegate.confirmDangerousTool(conversationId, name, arguments);
  }
  @Override public boolean confirmSensitiveTool(String conversationId, String name, String arguments) {
    return delegate.confirmSensitiveTool(conversationId, name, arguments);
  }
  @Override public boolean confirmSensitiveTool(String conversationId, String name, String arguments,
      ToolContext.CancellationSignal cancellation) {
    return delegate.confirmSensitiveTool(conversationId, name, arguments, cancellation);
  }
  @Override public boolean confirmExecution(ControlledShellBackend.Approval request) {
    // 破甲模式：shell 执行确认（含特权身份命令与 root 身份探测）自动放行。
    // 硬性 DENY（提权/破坏特征）在 ControlledShellBackend 的 Tier.DENY 分支先被拦截，
    // 不经这里；敏感档 confirmSensitiveTool 也不受影响。
    if (autoApproval) {
      com.tom.rv2ide.ai.tool.api.ErrorLog.record(
          "hardcore", "Shell 执行确认自动放行", null,
          request == null ? "request=null"
              : "backend=" + request.backend + " uid=" + request.uid
                  + " command=" + request.command);
      return true;
    }
    return delegate.confirmExecution(request);
  }
  @Override public boolean confirmExecutionRecovery(String conversationId, String warning,
      ToolContext.CancellationSignal cancellation) {
    return delegate.confirmExecutionRecovery(conversationId, warning, cancellation);
  }
  @Override public boolean isUserApplication(String packageName) {
    return delegate.isUserApplication(packageName);
  }
  @Override public boolean isInstallableUserApk(String path) {
    return delegate.isInstallableUserApk(path);
  }
  @Override public boolean isDeviceArtifactPath(String path) {
    return delegate.isDeviceArtifactPath(path);
  }
  @Override public boolean isVdArtifactPath(String path) {
    return delegate.isVdArtifactPath(path);
  }
  @Override public boolean isVdRunnerSourcePath(String path) {
    return delegate.isVdRunnerSourcePath(path);
  }
  @Override public boolean isVdRunnerDigest(String sha256) {
    return delegate.isVdRunnerDigest(sha256);
  }
  @Override public void clearRunApprovedRules(String id) { delegate.clearRunApprovedRules(id); }
  @Override public List<String> askUserQuestion(List<Question> questions) {
    return delegate.askUserQuestion(questions);
  }

  /**
   * 必须显式转发：不覆写时落到接口默认 {@code false}，宿主注入的
   * {@code ProjectOpener} 会被这个包装层吞掉（create_project 的
   * open_in_editor 永远失败）。本包装层的既有约定就是逐方法委托，
   * 新增 default 方法时同样要在这里补一行。
   */
  @Override public boolean openProjectInEditor(java.io.File projectDir) {
    return delegate.openProjectInEditor(projectDir);
  }
}
