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

package com.tom.rv2ide.artificial.agent.tool.vd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.tom.rv2ide.ai.tool.ShellSafetyPolicy;
import com.tom.rv2ide.ai.tool.ToolSettingsPort;
import org.junit.Test;

/**
 * 影子屏（vscreen）接入 AI 受控 shell 后的回归测试：
 * <ul>
 *   <li>VdController 生成的 launch 命令必须与 {@link ShellSafetyPolicy} 的固定规则逐字对应
 *       （含 uid 0 的 {@code su 2000 -g 1015 -G 1078 sh -c} 降权包装）；</li>
 *   <li>策略只放行固定产物路径，越界/篡改一律拒绝；</li>
 *   <li>从完整 dumpsys / ps 输出解析回目标屏信息（不再经 shell 管道过滤）。</li>
 * </ul>
 */
public class VdControllerPolicyTest {

  private static final String VD_SHA =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  /** 只放行测试用到的 vd 路径与内置 runner 摘要。 */
  private static final class Settings implements ToolSettingsPort {
    @Override
    public String getPermissionMode() {
      return PERMISSION_AUTO;
    }

    @Override
    public boolean isVdArtifactPath(String path) {
      return "/app/vd/frame-1234abcd.png".equals(path);
    }

    @Override
    public boolean isVdRunnerSourcePath(String path) {
      return "/app/vd/acs-vd.jar".equals(path);
    }

    @Override
    public boolean isVdRunnerDigest(String sha256) {
      return VD_SHA.equals(sha256);
    }
  }

  @Test
  public void launchCommandMatchesPolicyForShellAndRootUid() {
    String shot = "/app/vd/frame-1234abcd.png";
    String launch = VdController.buildLaunchCommand(1080, 1920, 440, shot, VD_SHA);
    Settings settings = new Settings();

    ShellSafetyPolicy.Decision shell =
        ShellSafetyPolicy.classify(launch, 2000, settings);
    assertEquals(ShellSafetyPolicy.Tier.CONFIRM_ONCE, shell.tier);
    assertEquals(launch, shell.command);

    String wrapped = "su 2000 -g 1015 -G 1078 sh -c '" + launch + "'";
    ShellSafetyPolicy.Decision root = ShellSafetyPolicy.classify(wrapped, 0, settings);
    assertEquals(ShellSafetyPolicy.Tier.CONFIRM_ONCE, root.tier);
    assertEquals(wrapped, root.command);

    // 替换 jar 摘要或越界尺寸都由策略拒绝。
    String badDigest =
        VdController.buildLaunchCommand(1080, 1920, 440, shot, "b".repeat(64));
    assertEquals(ShellSafetyPolicy.Tier.DENY,
        ShellSafetyPolicy.classify(badDigest, 2000, settings).tier);
    String tooWide = VdController.buildLaunchCommand(99999, 1920, 440, shot, VD_SHA);
    assertEquals(ShellSafetyPolicy.Tier.DENY,
        ShellSafetyPolicy.classify(tooWide, 2000, settings).tier);
  }

  @Test
  public void resumedLinesForDisplayKeepsOnlyTargetDisplaySection() {
    String dump =
        "ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)\n"
            + "Display #0 (activities from top to bottom):\n"
            + "    mResumedActivity: ActivityRecord{ad3cbfc u0 com.android.settings/.MiuiSettings}\n"
            + " ResumedActivity:ActivityRecord{6aea874 u0 com.miui.home/.launcher.Launcher t1}\n"
            + "Display #3 (activities from top to bottom):\n"
            + "  topResumedActivity=ActivityRecord{bbb u0 com.example.app/.Main t2}\n"
            + " ResumedActivity:ActivityRecord{aaa u0 com.other/.Old t3}\n"
            + "  ActivityStackSupervisor: ...\n"
            + " ResumedActivity:ActivityRecord{ccc u0 com.outside/.No t4}\n";

    String display3 = VdController.resumedLinesForDisplay(dump, 3);
    assertTrue(display3.contains("com.example.app/.Main"));
    assertTrue(display3.contains("com.other/.Old"));
    assertTrue(!display3.contains("com.outside/.No"));
    assertTrue(!display3.contains("com.miui.home"));
    assertEquals(
        "topResumedActivity=ActivityRecord{bbb u0 com.example.app/.Main t2}",
        VdController.pickResumedLine(display3));

    String display0 = VdController.resumedLinesForDisplay(dump, 0);
    assertEquals(
        "ResumedActivity:ActivityRecord{6aea874 u0 com.miui.home/.launcher.Launcher t1}",
        VdController.pickResumedLine(display0));

    assertEquals("", VdController.resumedLinesForDisplay(dump, 9));
    assertEquals("", VdController.resumedLinesForDisplay(null, 0));
  }

  @Test
  public void runnerArgsFromPsFindsRunnerAndShotPath() {
    String ps =
        "ARGS\n"
            + "init\n"
            + "/system/bin/surfaceflinger\n"
            + "sh -c echo com.tom.rv2ide.vd.VdMain \"/tmp/spoof.png\"\n"
            + "app_process / com.tom.rv2ide.vd.VdMain 1080 1920 440 "
            + "\"/app/vd/frame-1234abcd.png\" /data/local/tmp/acs-vd.shot\n"
            + "com.miui.home\n";
    String runnerLine = VdController.runnerArgsFromPs(ps);
    assertTrue(runnerLine.contains("com.tom.rv2ide.vd.VdMain"));
    assertTrue("应跳过不是 app_process 开头、只在参数里含类名的伪造行", runnerLine.startsWith("app_process "));
    assertEquals("/app/vd/frame-1234abcd.png", VdController.parseRunnerShotPath(runnerLine));
    assertEquals("", VdController.runnerArgsFromPs("ARGS\ninit\n"));
    assertEquals("", VdController.runnerArgsFromPs(null));
  }

  @Test
  public void ownShotPathRequiresCanonicalVdDirectoryAndFrameName() throws Exception {
    java.nio.file.Path root = java.nio.file.Files.createTempDirectory("vd-shot-test");
    java.io.File ext = root.toFile();
    java.io.File vd = new java.io.File(ext, "vd");
    assertTrue(vd.mkdirs());
    assertTrue(VdController.isOwnShotPath(ext,
        new java.io.File(vd, "frame-1234abcd.png").getAbsolutePath()));
    assertTrue(!VdController.isOwnShotPath(ext,
        new java.io.File(vd, "shot-1234.png").getAbsolutePath()));
    assertTrue(!VdController.isOwnShotPath(ext,
        new java.io.File(ext, "frame-1234abcd.png").getAbsolutePath()));
    assertTrue(!VdController.isOwnShotPath(ext,
        new java.io.File(vd, "../frame-1234abcd.png").getAbsolutePath()));
    assertTrue(!VdController.isOwnShotPath(ext,
        new java.io.File(new java.io.File(ext, "vd2"), "frame-1234abcd.png").getAbsolutePath()));
    assertTrue(!VdController.isOwnShotPath(null, new java.io.File(vd, "frame-1234abcd.png").getAbsolutePath()));
  }

  @Test
  public void parseDisplayDumpPicksAcsVdDensityFromFullDump() {
    String physical =
        "  DisplayDeviceInfo{\"Built-in Screen\": uniqueId=\"local:0\", 1080 x 2340,"
            + " density 560, 560.0 x 560.0 dpi, type INTERNAL}\n";
    String vd =
        "  mViewports=[DisplayViewport{type=INTERNAL, valid=true, displayId=0,"
            + " uniqueId='local:0', deviceWidth=1080, deviceHeight=2340}, "
            + "DisplayViewport{type=VIRTUAL, valid=true, displayId=3,"
            + " uniqueId='virtual:com.android.shell,2000,acs-vd,0',"
            + " deviceWidth=1080, deviceHeight=1920}]\n"
            + "  DisplayDeviceInfo{\"acs-vd\": uniqueId=\"virtual:com.android.shell,2000,acs-vd,0\","
            + " 1080 x 1920, density 440, 440.0 x 440.0 dpi, type VIRTUAL}\n";
    VdController.VdInfo info = VdController.parseDisplayDump(physical + vd);
    assertEquals(3, info.displayId);
    assertEquals(1080, info.width);
    assertEquals(1920, info.height);
    assertEquals("完整 dumpsys display 中应取 acs-vd 块的密度，而不是前面物理屏的", 440, info.dpi);
    assertNull(VdController.parseDisplayDump(physical));
  }

  @Test
  public void policyStillRejectsTamperedVdArtifactPaths() {
    Settings settings = new Settings();
    assertEquals(false, settings.isVdArtifactPath("/app/vd/evil.jar"));
    assertEquals(false, settings.isVdRunnerSourcePath("/app/vd/frame-1234abcd.png"));
    String bad = "cp '/app/vd/frame-1234abcd.png' /data/local/tmp/acs-vd.jar";
    assertEquals(ShellSafetyPolicy.Tier.DENY,
        ShellSafetyPolicy.classify(bad, 2000, settings).tier);
  }
}
