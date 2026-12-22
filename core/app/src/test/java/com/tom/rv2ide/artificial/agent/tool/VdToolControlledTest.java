/*
 * This file is part of AndroidCodeStudio.
 *
 * AndroidCodeStudio is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidCodeStudio is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.artificial.agent.tool;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;
import com.tom.rv2ide.ai.tool.ControlledShellBackend;
import com.tom.rv2ide.ai.tool.ShellBackend;
import com.tom.rv2ide.ai.tool.ShellBackendRegistry;
import com.tom.rv2ide.ai.tool.ShellRequest;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.ToolExecutionScope;
import com.tom.rv2ide.ai.tool.ToolSettingsPort;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * 影子屏在 AI 受控执行作用域下的回归测试。
 *
 * <p>曾经的 bug：{@link VdTool#execute} 见到 {@code executionScope} 就直接返回
 * 「影子屏使用脱管后台 runner…AI 暂不执行」。现在 vscreen 的每条命令都必须经
 * {@code shellBackends.forContext(context)} 绑定的 {@link ControlledShellBackend}
 * 走完策略判定、单次批准与审计，而不是被一刀切拦截。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class VdToolControlledTest {

  private static final String DISPLAY_DUMP =
      "  mViewports=[DisplayViewport{type=INTERNAL, valid=true, displayId=0,"
          + " uniqueId='local:0', deviceWidth=1080, deviceHeight=2340}, "
          + "DisplayViewport{type=VIRTUAL, valid=true, displayId=3,"
          + " uniqueId='virtual:com.android.shell,2000,acs-vd,0',"
          + " deviceWidth=1080, deviceHeight=1920}]\n"
          + "  DisplayDeviceInfo{\"acs-vd\": uniqueId=\"virtual:com.android.shell,2000,acs-vd,0\","
          + " 1080 x 1920, density 440, 440.0 x 440.0 dpi, type VIRTUAL}\n";

  /** 记录实际派发到后端的命令（已过 ControlledShellBackend 的策略与审批）。 */
  private static final class FakeBackend implements ShellBackend {
    final List<String> commands = new ArrayList<>();
    private final Identity identity = new Identity(2000, "shizuku-binder-1");
    boolean started;

    @Override
    public String id() {
      return "shizuku";
    }

    @Override
    public String displayName() {
      return "Shizuku";
    }

    @Override
    public boolean isAvailable() {
      return true;
    }

    @Override
    public boolean isPresent() {
      return true;
    }

    @Override
    public String unavailableReason() {
      return "";
    }

    @Override
    public boolean hasAdbPrivileges() {
      return true;
    }

    @Override
    public Identity identity() {
      return identity;
    }

    @Override
    public ShellRequest.ShellResult execute(
        ShellRequest request, ShellRequest.ShellOutputSink sink) {
      commands.add(request.getCommand());
      assertTrue(request.matchesIdentity(identity));
      String cmd = request.getCommand();
      if (cmd.contains("md5sum")) {
        // 首次视为远端尚无 jar，触发部署。
        return new ShellRequest.ShellResult(1, "", "No such file or directory", false, false);
      }
      if (cmd.contains("CLASSPATH=")) {
        started = true;
        return new ShellRequest.ShellResult(0, "", "", false, false);
      }
      if (cmd.contains("cat") && cmd.contains("acs-vd.log")) {
        return started
            ? new ShellRequest.ShellResult(0, "VD_READY id=7\n", "", false, false)
            : new ShellRequest.ShellResult(1, "", "No such file or directory", false, false);
      }
      if (cmd.contains("SurfaceFlinger")) {
        return new ShellRequest.ShellResult(
            0, "Display 5 (Virtual display): displayName=\"acs-vd\"\n", "", false, false);
      }
      if (cmd.contains("dumpsys") && cmd.contains("display")) {
        return new ShellRequest.ShellResult(
            0, started ? DISPLAY_DUMP : "  mViewports=[]\n", "", false, false);
      }
      return new ShellRequest.ShellResult(0, "", "", false, false);
    }
  }

  private static final class Settings implements ToolSettingsPort {
    final List<String> approvals = new ArrayList<>();
    boolean allow = true;
    String runnerDigest = "";

    @Override
    public String getPermissionMode() {
      return PERMISSION_AUTO;
    }

    @Override
    public boolean confirmExecution(ControlledShellBackend.Approval request) {
      approvals.add(request.command);
      return allow;
    }

    @Override
    public boolean isVdArtifactPath(String path) {
      return path != null && path.matches(".*[\\\\/]vd[\\\\/]frame-[0-9a-f]{8}\\.png$");
    }

    @Override
    public boolean isVdRunnerSourcePath(String path) {
      return path != null && path.matches(".*[\\\\/]vd[\\\\/]acs-vd\\.jar$");
    }

    @Override
    public boolean isVdRunnerDigest(String sha256) {
      return sha256 != null && sha256.equalsIgnoreCase(runnerDigest);
    }
  }

  private static String assetSha256(Context app) throws Exception {
    try (java.io.InputStream in = app.getAssets().open("vd/acs-vd.jar")) {
      java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
      byte[] buf = new byte[4096];
      int n;
      while ((n = in.read(buf)) > 0) {
        digest.update(buf, 0, n);
      }
      StringBuilder hex = new StringBuilder();
      for (byte b : digest.digest()) {
        hex.append(String.format("%02x", b));
      }
      return hex.toString();
    }
  }

  private static Settings settings(Context app) throws Exception {
    Settings settings = new Settings();
    settings.runnerDigest = assetSha256(app);
    return settings;
  }

  private ToolContext context(Settings settings) {
    return ToolContext.builder()
        .homePath("/w")
        .conversationId("c")
        .settings(settings)
        .executionScope(
            ToolExecutionScope.forRun("c", event -> {}, () -> false).child("call-1", "vscreen"))
        .build();
  }

  @Test
  public void statusRunsThroughControlledShellInsteadOfBeingBlocked() throws Exception {
    Context app = RuntimeEnvironment.getApplication();
    ShellBackendRegistry raw = new ShellBackendRegistry();
    FakeBackend backend = new FakeBackend();
    backend.started = true;
    raw.register(backend);
    // 与 AgentOrchestrator.buildShellBackends() 相同的受控注册表。
    VdTool tool = new VdTool(app, raw.forCall(null));
    Settings settings = settings(app);

    ToolResult result =
        tool.execute(new JSONObject().put("action", "status"), context(settings));

    assertFalse(result.getContent(), result.isError());
    assertTrue(result.getContent(), result.getContent().contains("运行中"));
    assertTrue(result.getContent(), result.getContent().contains("displayId=3"));
    assertFalse(result.getContent().contains("脱管后台 runner"));
    // dumpsys display + SurfaceFlinger --display-id 都真正派发到了后端。
    assertTrue("应至少派发两条只读命令: " + backend.commands, backend.commands.size() >= 2);
    assertTrue(backend.commands.stream().anyMatch(c -> c.contains("display")));
    // 只读诊断命令不需要单次批准。
    assertTrue(settings.approvals.isEmpty());
  }

  @Test
  public void startDeploysLaunchesAndAppliesDisplaySizeUnderControlledShell() throws Exception {
    Context app = RuntimeEnvironment.getApplication();
    ShellBackendRegistry raw = new ShellBackendRegistry();
    FakeBackend backend = new FakeBackend();
    raw.register(backend);
    VdTool tool = new VdTool(app, raw.forCall(null));
    Settings settings = settings(app);

    ToolResult result =
        tool.execute(
            new JSONObject().put("action", "start").put("width", 1080).put("height", 1920)
                .put("dpi", 440),
            context(settings));

    assertFalse(result.getContent(), result.isError());
    assertTrue(result.getContent(), result.getContent().contains("已就绪"));
    assertTrue(result.getContent(), result.getContent().contains("displayId=3"));
    assertTrue(
        "应真正派发 launch 命令: " + backend.commands,
        backend.commands.stream().anyMatch(c -> c.contains("CLASSPATH=")));
    assertTrue(
        "应设置虚拟屏尺寸: " + backend.commands,
        backend.commands.stream().anyMatch(c -> c.contains("wm") && c.contains("size")));
    assertTrue(
        "应设置虚拟屏密度: " + backend.commands,
        backend.commands.stream().anyMatch(c -> c.contains("wm") && c.contains("density")));
    // 部署/启动/尺寸设置都是修改型命令，必须走过单次批准。
    assertTrue("应经过审批: " + settings.approvals, settings.approvals.size() >= 4);
  }

  @Test
  public void tapOutOfRangeAndNonUserLaunchAreRejectedBeforeDispatch() throws Exception {
    Context app = RuntimeEnvironment.getApplication();
    ShellBackendRegistry raw = new ShellBackendRegistry();
    FakeBackend backend = new FakeBackend();
    backend.started = true;
    raw.register(backend);
    VdTool tool = new VdTool(app, raw.forCall(null));
    Settings settings = settings(app);

    ToolResult tap =
        tool.execute(
            new JSONObject().put("action", "tap").put("x", -5).put("y", 10), context(settings));
    assertTrue(tap.getContent(), tap.isError());
    assertTrue(tap.getContent(), tap.getContent().contains("0..16384"));

    ToolResult launch =
        tool.execute(
            new JSONObject().put("action", "launch").put("component", "com.example.app/.Main"),
            context(settings));
    assertTrue(launch.getContent(), launch.isError());
    assertTrue(
        "非用户应用不应派发 am start: " + backend.commands,
        backend.commands.stream().noneMatch(c -> c.contains("am") || c.contains("start")));
  }

  @Test
  public void keycodeNameIsAcceptedByPolicyThroughControlledPath() throws Exception {
    Context app = RuntimeEnvironment.getApplication();
    ShellBackendRegistry raw = new ShellBackendRegistry();
    FakeBackend backend = new FakeBackend();
    backend.started = true;
    raw.register(backend);
    VdTool tool = new VdTool(app, raw.forCall(null));
    Settings settings = settings(app);

    ToolResult result =
        tool.execute(
            new JSONObject().put("action", "key").put("keycode", "KEYCODE_BACK"),
            context(settings));
    assertFalse(result.getContent(), result.isError());
    assertTrue(
        backend.commands.stream().anyMatch(c -> c.contains("input") && c.contains("KEYCODE_BACK")));
    assertTrue(settings.approvals.size() == 1);
  }

  @Test
  public void deniedStopReportsReadableApprovalReason() throws Exception {
    Context app = RuntimeEnvironment.getApplication();
    ShellBackendRegistry raw = new ShellBackendRegistry();
    FakeBackend backend = new FakeBackend();
    raw.register(backend);
    VdTool tool = new VdTool(app, raw.forCall(null));
    Settings settings = settings(app);
    settings.allow = false;

    ToolResult result =
        tool.execute(new JSONObject().put("action", "stop"), context(settings));

    assertTrue(result.isError());
    assertTrue(result.getContent(), result.getContent().contains("用户未允许本次执行"));
    assertTrue(backend.commands.isEmpty());
    assertTrue(settings.approvals.size() == 1);
  }
}
