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

package com.tom.rv2ide.ai.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tom.rv2ide.ai.tool.BaseTool;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.ToolExecutor;
import com.tom.rv2ide.ai.tool.ToolNameFilter;
import com.tom.rv2ide.ai.tool.ToolPermissionService;
import com.tom.rv2ide.ai.tool.ToolRegistry;
import com.tom.rv2ide.ai.tool.ToolSettingsPort;
import com.tom.rv2ide.ai.tool.api.ToolCategory;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

/**
 * 白名单裁剪与经 ToolExecutor 的真实调用路径。
 *
 * <p>这些测试走的是与 app 层相同的装配：{@code ToolRegistry.filtered(ToolNameFilter)}
 * → {@code ToolExecutor} → {@code RegistryToolSource}。
 */
final class RegistryToolSourceTest {

  /** 一个最小工具：回显输入并可选声明需要确认。 */
  private static final class EchoTool extends BaseTool {
    private final String name;
    private final boolean confirm;

    EchoTool(String name, boolean confirm) {
      this.name = name;
      this.confirm = confirm;
    }

    @Override
    public String getName() {
      return name;
    }

    @Override
    public String getDescription() {
      return "echo " + name;
    }

    @Override
    public ToolCategory getCategory() {
      return ToolCategory.READ;
    }

    @Override
    public boolean needsConfirmation() {
      return confirm;
    }

    @Override
    public JSONObject getParameters() {
      try {
        return new JSONObject()
            .put("type", "object")
            .put("properties", new JSONObject().put("text", new JSONObject().put("type", "string")));
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    }

    @Override
    public ToolResult execute(JSONObject input, ToolContext context) {
      return ToolResult.of(
          context == null ? "" : context.getToolCallId(),
          name,
          "echo:" + input.optString("text", ""),
          false);
    }
  }

  private static ToolRegistry filteredRegistry() {
    ToolRegistry full = new ToolRegistry();
    full.register(new EchoTool("project_info", false));
    full.register(new EchoTool("shell_execute", false));
    full.register(new EchoTool("sdk_install", true));
    full.register(new EchoTool("redteam_poc_list", false));
    LinkedHashSet<String> whitelist = new LinkedHashSet<>(Collections.singletonList("project_info"));
    return full.filtered(ToolNameFilter.of(whitelist));
  }

  private static ToolContext autoContext() {
    return ToolContext.builder().homePath("/tmp/mcp-test-workspace").build();
  }

  @Test
  void filteredRegistryOnlyExposesWhitelistedTools() {
    ToolRegistry registry = filteredRegistry();
    ToolExecutor executor = new ToolExecutor(registry, null, null);
    RegistryToolSource source = new RegistryToolSource(registry, executor, autoContext());

    List<com.tom.rv2ide.ai.tool.api.ToolInfo> tools = source.listTools();
    assertEquals(1, tools.size());
    assertEquals("project_info", tools.get(0).getName());

    assertTrue(source.hasTool("project_info"));
    assertFalse(source.hasTool("shell_execute"));
    assertFalse(source.hasTool("sdk_install"));
    assertFalse(source.hasTool("redteam_poc_list"));
  }

  @Test
  void callToolExecutesThroughExecutor() {
    ToolRegistry registry = filteredRegistry();
    ToolExecutor executor = new ToolExecutor(registry, null, null);
    RegistryToolSource source = new RegistryToolSource(registry, executor, autoContext());

    ToolResult result =
        source.callTool("project_info", new JSONObject().put("text", "hi"));
    assertFalse(result.isError());
    assertEquals("echo:hi", result.getContent());
  }

  @Test
  void nonWhitelistedToolNameIsUnknownToSource() {
    ToolRegistry registry = filteredRegistry();
    ToolExecutor executor = new ToolExecutor(registry, null, null);
    RegistryToolSource source = new RegistryToolSource(registry, executor, autoContext());

    assertFalse(source.hasTool("shell_execute"));
    // 即使直接调 callTool，执行器也查不到工具——返回可读错误而不是执行。
    ToolResult result = source.callTool("shell_execute", new JSONObject());
    assertTrue(result.isError());
    assertTrue(result.getContent().contains("未知工具"));
  }

  @Test
  void confirmationGateBlocksNeedsConfirmationToolInConfirmMode() {
    ToolRegistry registry = new ToolRegistry();
    registry.register(new EchoTool("sdk_install", true));
    ToolSettingsPort confirmMode =
        () -> ToolSettingsPort.PERMISSION_CONFIRM;
    ToolExecutor executor =
        new ToolExecutor(registry, new ToolPermissionService(confirmMode, registry), null);
    ToolContext context =
        ToolContext.builder().homePath("/tmp/mcp-test-workspace").settings(confirmMode).build();
    RegistryToolSource source = new RegistryToolSource(registry, executor, context);

    ToolResult result = source.callTool("sdk_install", new JSONObject());
    // 默认 ToolSettingsPort 无法弹确认 → 拒绝，绝不静默放行。
    assertTrue(result.isError());
    assertTrue(result.getContent().contains("用户拒绝"));
  }

  @Test
  void confirmationGatePassesWhenSettingsApprove() {
    ToolRegistry registry = new ToolRegistry();
    registry.register(new EchoTool("sdk_install", true));
    ToolSettingsPort approveMode =
        new ToolSettingsPort() {
          @Override
          public String getPermissionMode() {
            return PERMISSION_CONFIRM;
          }

          @Override
          public boolean areDangerousToolsConfirmed() {
            return true;
          }
        };
    ToolExecutor executor =
        new ToolExecutor(registry, new ToolPermissionService(approveMode, registry), null);
    ToolContext context =
        ToolContext.builder().homePath("/tmp/mcp-test-workspace").settings(approveMode).build();
    RegistryToolSource source = new RegistryToolSource(registry, executor, context);

    ToolResult result = source.callTool("sdk_install", new JSONObject());
    assertFalse(result.isError());
    assertEquals("echo:", result.getContent());
  }

  @Test
  void listToolsOrderMatchesRegistrationOrder() {
    ToolRegistry full = new ToolRegistry();
    full.register(new EchoTool("sdk_list", false));
    full.register(new EchoTool("project_info", false));
    full.register(new EchoTool("gradle_build", false));
    ToolRegistry filtered =
        full.filtered(
            ToolNameFilter.of(
                new LinkedHashSet<>(Arrays.asList("project_info", "sdk_list", "gradle_build"))));
    ToolExecutor executor = new ToolExecutor(filtered, null, null);
    RegistryToolSource source = new RegistryToolSource(filtered, executor, autoContext());

    List<com.tom.rv2ide.ai.tool.api.ToolInfo> tools = source.listTools();
    assertEquals(3, tools.size());
    assertEquals("sdk_list", tools.get(0).getName());
    assertEquals("project_info", tools.get(1).getName());
    assertEquals("gradle_build", tools.get(2).getName());
  }
}
