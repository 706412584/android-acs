package com.tom.rv2ide.ai.agent.prompt;

import static org.junit.jupiter.api.Assertions.*;

import com.tom.rv2ide.ai.agent.AgentPromptBuilder;
import com.tom.rv2ide.ai.tool.*;
import com.tom.rv2ide.ai.tool.api.*;
import java.util.Collections;
import java.util.Set;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

class RunConfigurationTest {
  @Test void allCombinationsPreserveCustomTemplateAndOneStrategy() {
    for (ChatMode mode : ChatMode.values()) for (WorkStyle style : WorkStyle.values()) {
      for (String template : new String[]{"用户自定义", "{{DEFAULT}}\n用户自定义"}) {
        PromptTemplateStore store = PromptTemplateStore.inMemory();
        store.write(PromptTemplates.SYSTEM_PROMPT, template);
        String text = new AgentPromptBuilder("ACS", store).build("/w", Collections.emptyList(),
            true, null, mode, null, style);
        assertTrue(text.contains("用户自定义"));
        assertTrue(text.contains(PromptTemplates.defaultChatModeContext(mode)));
        assertEquals(1, text.split(java.util.regex.Pattern.quote(style.render()), -1).length - 1);
        assertEquals(1, text.split("\\[ 工作准则 \\]", -1).length - 1);
        assertEquals(template, store.read(PromptTemplates.SYSTEM_PROMPT));
      }
    }
  }

  @Test void snapshotEqualityIncludesBothSelections() {
    RunConfiguration first = new RunConfiguration(ChatMode.PLAN, WorkStyle.DEBUG);
    assertEquals(first, new RunConfiguration(ChatMode.PLAN, WorkStyle.DEBUG));
    assertNotEquals(first, new RunConfiguration(ChatMode.AGENT, WorkStyle.DEBUG));
    assertNotEquals(first, new RunConfiguration(ChatMode.PLAN, WorkStyle.GENERAL));
    assertEquals(WorkStyle.DEFAULT, WorkStyle.fromId("unknown"));
    for (WorkStyle style : WorkStyle.values()) assertEquals(style, WorkStyle.fromId(style.getId()));
  }

  @Test void chatDeniesAllAndPlanFailsClosedIncludingDelegation() {
    for (WorkStyle style : WorkStyle.values()) {
      ToolSettingsPort chat = new RunConfiguration(ChatMode.CHAT, style)
          .toolSettings(ToolSettingsPort.defaults(), Set.of("agentb-explore"));
      assertFalse(chat.allowsTool("file_read"));
      assertFalse(chat.allowsTool("todo_update"));
      ToolSettingsPort plan = new RunConfiguration(ChatMode.PLAN, style)
          .toolSettings(ToolSettingsPort.defaults(), Set.of("agentb-explore"));
      for (String name : new String[]{"file_read", "grep", "codegraph", "todo_update", "agentb-explore"})
        assertTrue(plan.allowsTool(name), name);
      for (String name : new String[]{"file_write", "shell_execute", "python_exec", "agent",
          "agent_pipeline", "send_message", "image_generation", "mcp_unknown", "apk_browse"})
        assertFalse(plan.allowsTool(name), name);
      ToolContext context = ToolContext.builder().homePath("/w").settings(plan).build();
      assertFalse(context.withToolCallId("child").withProgressListener(s -> {}).allowsTool("file_write"));
      assertTrue(context.allowsTool("file_read"));
    }
  }

  @Test void controlCannotRelaxReadonlyAndRequiresRealConfirmation() {
    Settings base = new Settings();
    base.mode = ToolSettingsPort.PERMISSION_READONLY;
    ToolSettingsPort readonly = new RunConfiguration(ChatMode.CONTROL, WorkStyle.COLLABORATE)
        .toolSettings(base, Collections.emptySet());
    base.mode = ToolSettingsPort.PERMISSION_AUTO;
    assertEquals(ToolSettingsPort.PERMISSION_READONLY, readonly.getPermissionMode());
    assertFalse(readonly.allowsTool("file_write"));
    ToolSettingsPort control = new RunConfiguration(ChatMode.CONTROL, WorkStyle.GENERAL)
        .toolSettings(base, Collections.emptySet());
    assertEquals(ToolSettingsPort.PERMISSION_CONFIRM, control.getPermissionMode());
    assertFalse(control.hasDangerousToolRule("rule"));
    assertFalse(control.areDangerousToolsConfirmed());
    assertFalse(control.confirmDangerousTool("id", "shell_execute", "{}"));
    assertEquals(1, base.confirmations);
  }

  @Test void redteamKeepsFullToolSurfaceButRequiresConfirmation() {
    // REDTEAM 不收窄工具面（shell/文件/redteam_* 全可用），但保留确认语义——
    // 不引入原版"全局放行"：授权门在工具实现层，确认层不动。
    Settings base = new Settings();
    base.mode = ToolSettingsPort.PERMISSION_CONFIRM;
    ToolSettingsPort redteam = new RunConfiguration(ChatMode.REDTEAM, WorkStyle.GENERAL)
        .toolSettings(base, Collections.emptySet());
    for (String name : new String[]{"shell_execute", "file_write", "file_read",
        "redteam_engagement_open", "redteam_asset_add", "agentb_redteam_recon"})
      assertTrue(redteam.allowsTool(name), name);
    assertEquals(ToolSettingsPort.PERMISSION_CONFIRM, redteam.getPermissionMode(),
        "确认语义必须保留");
    // 对比：READONLY 基底不被 REDTEAM 放宽（模式不覆盖只读上限）
    Settings readonlyBase = new Settings();
    readonlyBase.mode = ToolSettingsPort.PERMISSION_READONLY;
    ToolSettingsPort capped = new RunConfiguration(ChatMode.REDTEAM, WorkStyle.GENERAL)
        .toolSettings(readonlyBase, Collections.emptySet());
    assertEquals(ToolSettingsPort.PERMISSION_READONLY, capped.getPermissionMode());
    assertFalse(capped.allowsTool("file_write"), "READONLY 基底下 REDTEAM 也不放宽");
  }

  @Test void unrestrictedKeepsFullToolSurfaceAndUserPermissionMode() {
    // 无限制模式 = AGENT 工具面 + 无限制人设；权限模式原样透传（含 unlimited），
    // 不额外加入 CONTROL/REDTEAM 的强制确认。
    Settings base = new Settings();
    base.mode = ToolSettingsPort.PERMISSION_UNLIMITED;
    ToolSettingsPort unrestricted = new RunConfiguration(ChatMode.UNRESTRICTED, WorkStyle.GENERAL)
        .toolSettings(base, Collections.emptySet());
    for (String name : new String[]{"shell_execute", "file_write", "file_read", "agent"})
      assertTrue(unrestricted.allowsTool(name), name);
    assertEquals(ToolSettingsPort.PERMISSION_UNLIMITED, unrestricted.getPermissionMode(),
        "unlimited 应透传而不是被折成 CONFIRM");
    // 对照：CONFIRM 基底保持确认语义，不因模式被放宽
    Settings confirmBase = new Settings();
    confirmBase.mode = ToolSettingsPort.PERMISSION_CONFIRM;
    ToolSettingsPort confirmed = new RunConfiguration(ChatMode.UNRESTRICTED, WorkStyle.GENERAL)
        .toolSettings(confirmBase, Collections.emptySet());
    assertEquals(ToolSettingsPort.PERMISSION_CONFIRM, confirmed.getPermissionMode());
  }

  @Test void hardcoreFlagsOnlyApplyToRedteamAndUnrestricted() {
    for (ChatMode mode : ChatMode.values()) {
      ToolSettingsPort settings = new RunConfiguration(mode, WorkStyle.GENERAL)
          .toolSettings(ToolSettingsPort.defaults(), Collections.emptySet(), true);
      boolean expected = mode == ChatMode.REDTEAM || mode == ChatMode.UNRESTRICTED;
      assertEquals(expected, settings.isAutoApprovalEnabled(), "autoApproval: " + mode);
      assertEquals(expected, settings.areReadCapsRaised(), "readCaps: " + mode);
    }
    // 开关关闭：无限制模式也不启用
    ToolSettingsPort off = new RunConfiguration(ChatMode.UNRESTRICTED, WorkStyle.GENERAL)
        .toolSettings(ToolSettingsPort.defaults(), Collections.emptySet(), false);
    assertFalse(off.isAutoApprovalEnabled());
    assertFalse(off.areReadCapsRaised());
  }

  @Test void hardcoreAutoApprovesDangerousToolsButRespectsModeCeiling() {
    ToolSettingsPort confirmBase = new ToolSettingsPort() {
      @Override public String getPermissionMode() { return PERMISSION_CONFIRM; }
      @Override public boolean confirmDangerousTool(String conversationId, String name, String arguments) {
        return false; // 模拟用户会点「拒绝」
      }
    };
    ToolSettingsPort hard = new RunConfiguration(ChatMode.UNRESTRICTED, WorkStyle.GENERAL)
        .toolSettings(confirmBase, Collections.emptySet(), true);
    assertTrue(hard.confirmDangerousTool("c", "shell_execute", "{}"),
        "破甲模式下危险工具确认应自动放行");
    // 非红队/无限制模式即使传入 hardcore=true 也保持用户确认
    ToolSettingsPort agent = new RunConfiguration(ChatMode.AGENT, WorkStyle.GENERAL)
        .toolSettings(confirmBase, Collections.emptySet(), true);
    assertFalse(agent.confirmDangerousTool("c", "shell_execute", "{}"));
  }

  @Test void executionCannotBypassBoundaryEvenWithConfirmationOrLooseExecutor() {
    ToolRegistry registry = new ToolRegistry();
    int[] calls = {0};
    registry.register(new BaseTool() {
      public String getName() { return "file_write"; }
      public String getDescription() { return "测试写入"; }
      public ToolCategory getCategory() { return ToolCategory.WRITE; }
      public JSONObject getParameters() { return new JSONObject(); }
      public ToolResult execute(JSONObject input, ToolContext context) { calls[0]++; return ToolResult.success("ok"); }
    });
    ToolExecutor executor = new ToolExecutor(registry, null, null);
    for (ChatMode mode : new ChatMode[]{ChatMode.CHAT, ChatMode.PLAN}) {
      ToolContext context = ToolContext.builder().homePath("/w").settings(
          new RunConfiguration(mode, WorkStyle.COLLABORATE)
              .toolSettings(ToolSettingsPort.defaults(), Collections.emptySet())).build();
      assertTrue(executor.execute(new ToolCall("x", "file_write", "{}"), context).isError());
      assertTrue(executor.executeConfirmed(new ToolCall("x", "file_write", "{}"), context).isError());
    }
    assertEquals(0, calls[0]);
  }

  @Test void resumedChildKeepsItsOriginalToolCeilingAndControlConfirmation() {
    Settings base = new Settings();
    RunConfiguration parent = new RunConfiguration(ChatMode.CONTROL, WorkStyle.COLLABORATE);
    ToolSettingsPort parentSettings = parent.toolSettings(base, Collections.emptySet());
    ToolSettingsPort child = new RunToolSettings(parentSettings, Set.of("file_read", "grep"), false);
    RunConfiguration resumed = parent.inheritTools(child);
    ToolSettingsPort resumedSettings = resumed.toolSettings(ToolSettingsPort.defaults(), Collections.emptySet());
    assertTrue(resumedSettings.allowsTool("file_read"));
    assertFalse(resumedSettings.allowsTool("file_write"));
    assertFalse(resumedSettings.allowsTool("shell_execute"));
    assertFalse(resumedSettings.allowsTool("agent"));
    assertEquals(ToolSettingsPort.PERMISSION_CONFIRM, resumedSettings.getPermissionMode());
    assertFalse(resumedSettings.hasDangerousToolRule("rule"));
  }

  static class Settings implements ToolSettingsPort {
    String mode = PERMISSION_AUTO;
    int confirmations;
    public String getPermissionMode() { return mode; }
    public boolean areDangerousToolsConfirmed() { return true; }
    public boolean hasDangerousToolRule(String key) { return true; }
    public boolean confirmSensitiveTool(String id, String name, String arguments) { confirmations++; return false; }
  }
}
