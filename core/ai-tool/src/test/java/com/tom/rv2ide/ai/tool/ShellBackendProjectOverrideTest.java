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

package com.tom.rv2ide.ai.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

/** 项目级默认 shell 后端绑定：端口默认值、RunToolSettings 转发、注册表克隆覆盖。 */
final class ShellBackendProjectOverrideTest {

  private static final class FakeBackend implements ShellBackend {
    private final String id;

    FakeBackend(String id) {
      this.id = id;
    }

    @Override
    public String id() {
      return id;
    }

    @Override
    public String displayName() {
      return id;
    }

    @Override
    public boolean isAvailable() {
      return true;
    }

    @Override
    public String unavailableReason() {
      return "";
    }

    @Override
    public ShellRequest.ShellResult execute(
        ShellRequest request, ShellRequest.ShellOutputSink sink) {
      return ShellRequest.ShellResult.success("ran-by-" + id);
    }
  }

  private static final class ProjectSettings implements ToolSettingsPort {
    private final String global;
    private final Map<String, String> byProject;

    ProjectSettings(String global, Map<String, String> byProject) {
      this.global = global;
      this.byProject = byProject;
    }

    @Override
    public String getPermissionMode() {
      return PERMISSION_AUTO;
    }

    @Override
    public String getShellBackendId() {
      return global;
    }

    @Override
    public String getShellBackendId(String projectPath) {
      String value = byProject.get(projectPath);
      return value == null ? global : value;
    }
  }

  private static ShellBackendRegistry registry(String active, String... ids) {
    ShellBackendRegistry registry = new ShellBackendRegistry();
    for (String id : ids) {
      registry.register(new FakeBackend(id));
    }
    registry.setActiveId(active);
    return registry;
  }

  private static ToolContext contextWithProject(ProjectSettings settings, String home,
      String openProject) {
    return ToolContext.builder()
        .homePath(home)
        .openProjectPath(openProject)
        .settings(settings)
        .build();
  }

  @Test
  void toolSettingsPortProjectLookupDefaultsToGlobal() {
    ToolSettingsPort settings =
        new ToolSettingsPort() {
          @Override
          public String getPermissionMode() {
            return PERMISSION_AUTO;
          }

          @Override
          public String getShellBackendId() {
            return "ubuntu";
          }
        };

    assertEquals("ubuntu", settings.getShellBackendId("/any/project"));
    assertEquals("ubuntu", settings.getShellBackendId(null));
  }

  @Test
  void runToolSettingsForwardsProjectShellBackendLookup() {
    List<String> asked = new ArrayList<>();
    ToolSettingsPort delegate =
        new ToolSettingsPort() {
          @Override
          public String getPermissionMode() {
            return PERMISSION_AUTO;
          }

          @Override
          public String getShellBackendId() {
            return "termux";
          }

          @Override
          public String getShellBackendId(String projectPath) {
            asked.add(projectPath);
            return "/p/a".equals(projectPath) ? "ubuntu" : getShellBackendId();
          }
        };

    RunToolSettings run = new RunToolSettings(delegate, null, false);

    assertEquals("ubuntu", run.getShellBackendId("/p/a"));
    assertEquals(Collections.singletonList("/p/a"), asked);
    assertEquals("termux", run.getShellBackendId());
    assertEquals("termux", run.getShellBackendId("/p/b"));
  }

  @Test
  void forContextAppliesHomePathOverrideWithoutMutatingOriginal() {
    ProjectSettings settings =
        new ProjectSettings("termux", Collections.singletonMap("/projects/a", "ubuntu"));
    ShellBackendRegistry registry = registry("termux", "termux", "ubuntu");
    ToolContext context = contextWithProject(settings, "/projects/a", "");

    ShellBackendRegistry scoped = registry.forContext(context);

    assertNotSame(registry, scoped);
    assertEquals("ubuntu", scoped.activeId());
    assertEquals("ubuntu", scoped.resolveActive().getBackend().id());
    assertEquals("termux", registry.activeId(), "原注册表不应被改动");
  }

  @Test
  void openProjectPathTakesPrecedenceOverHomePath() {
    Map<String, String> byProject = new HashMap<>();
    byProject.put("/open/proj", "ubuntu");
    ProjectSettings settings = new ProjectSettings("termux", byProject);
    ShellBackendRegistry registry = registry("termux", "termux", "ubuntu");
    ToolContext context = contextWithProject(settings, "/session/proj", "/open/proj");

    ShellBackendRegistry scoped = registry.forContext(context);

    assertEquals("ubuntu", scoped.activeId());
  }

  @Test
  void unknownProjectBackendDoesNotOverrideRegistry() {
    ProjectSettings settings =
        new ProjectSettings("termux", Collections.singletonMap("/projects/a", "ghost"));
    ShellBackendRegistry registry = registry("termux", "termux", "ubuntu");
    ToolContext context = contextWithProject(settings, "/projects/a", "");

    ShellBackendRegistry scoped = registry.forContext(context);

    assertEquals("termux", scoped.activeId());
    assertEquals("termux", registry.activeId());
  }

  @Test
  void globalSettingLeavesExistingActiveBackendUnchanged() {
    // 默认 ToolSettingsPort 的按项目查询回退到全局值：不应把测试里直接 setActiveId
    // 设定的注册表指针改掉。
    ShellBackendRegistry registry = registry("shizuku", "termux", "ubuntu", "shizuku");
    ToolContext context =
        ToolContext.builder().homePath("/projects/a").settings(ToolSettingsPort.defaults()).build();

    ShellBackendRegistry scoped = registry.forContext(context);
    assertEquals("shizuku", scoped.activeId());
    assertSame(registry, scoped, "无项目级覆盖时应保持原有返回同一实例的行为");

    ShellBackendRegistry controlled = registry.forCall(null);
    ShellBackendRegistry controlledScoped = controlled.forContext(context);
    assertEquals("shizuku", controlledScoped.activeId());
    assertTrue(controlledScoped.isControlled());
  }

  @Test
  void controlledRegistryAppliesProjectOverrideAndPreservesWrapping() {
    ProjectSettings settings =
        new ProjectSettings("termux", Collections.singletonMap("/projects/a", "ubuntu"));
    ShellBackendRegistry registry = registry("termux", "termux", "ubuntu");
    ShellBackendRegistry controlled = registry.forCall(null);
    ToolContext context = contextWithProject(settings, "/projects/a", "");

    ShellBackendRegistry scoped = controlled.forContext(context);

    assertNotSame(controlled, scoped);
    assertTrue(scoped.isControlled());
    assertEquals("ubuntu", scoped.activeId());
    assertEquals("ubuntu", scoped.resolveActive().getBackend().id());
    assertTrue(scoped.get("ubuntu") instanceof ControlledShellBackend);
    assertEquals("termux", controlled.activeId(), "原受控注册表不应被改动");
  }

  @Test
  void withActiveOverrideClonesAndPreservesOriginal() {
    ShellBackendRegistry registry = registry("termux", "termux", "ubuntu");

    ShellBackendRegistry copy = registry.withActiveOverride("ubuntu");

    assertNotSame(registry, copy);
    assertEquals("ubuntu", copy.activeId());
    assertEquals("termux", registry.activeId());
    // 未登记的 id 不生效，原活动后端保留。
    assertEquals("termux", registry.withActiveOverride("ghost").activeId());
  }

  @Test
  void shellExecuteToolUsesProjectDefaultBackend() throws Exception {
    ProjectSettings settings =
        new ProjectSettings("termux", Collections.singletonMap("/projects/a", "ubuntu"));
    ShellBackendRegistry registry = registry("termux", "termux", "ubuntu");
    ToolContext context = contextWithProject(settings, "/projects/a", "");

    ToolResult result =
        new ShellExecuteTool(registry)
            .execute(new JSONObject().put("command", "php -v"), context);

    assertFalse(result.isError(), result.getContent());
    assertTrue(result.getContent().startsWith("[后端: ubuntu]"), result.getContent());
    assertTrue(result.getContent().contains("ran-by-ubuntu"), result.getContent());
    assertEquals("termux", registry.activeId());
  }
}
