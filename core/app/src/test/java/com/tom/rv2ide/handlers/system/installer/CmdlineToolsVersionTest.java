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
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.handlers.system.installer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.tom.rv2ide.utils.Environment;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * cmdline-tools 升级判定的版本探测（[SdkManagerInstaller.selectedCmdlineToolsVersion]）。
 *
 * <p><b>为什么值得钉住</b>：升级开关依赖「读到选中目录的 Pkg.Revision 主版本」。
 * 解析写错有两种静默形态：把 19.0 读成 0（→ 每次都重下 60MB）、把 2.0 读成 20
 * （→ 永不升级，新包名安装永远失败）。目录名与内容不一致是真实场景：`latest/`
 * 被各种来源覆盖过，属性文件才是唯一事实。
 */
public class CmdlineToolsVersionTest {

  @Rule public TemporaryFolder temp = new TemporaryFolder();

  private File savedHome;

  @Before
  public void setUp() {
    savedHome = Environment.HOME;
    Environment.HOME = temp.getRoot();
    Environment.ANDROID_HOME = new File(temp.getRoot(), "android-sdk");
  }

  @After
  public void tearDown() {
    Environment.HOME = savedHome;
    Environment.ANDROID_HOME = null;
  }

  private File toolsDir(String name) throws IOException {
    File dir = new File(Environment.ANDROID_HOME, "cmdline-tools/" + name);
    Files.createDirectories(dir.toPath());
    return dir;
  }

  private void writeRevision(File dir, String revision) throws IOException {
    Files.write(
        new File(dir, "source.properties").toPath(),
        ("Pkg.Revision=" + revision + "\nPkg.Path=cmdline-tools;" + revision + "\n")
            .getBytes(StandardCharsets.UTF_8));
  }

  private void writeSdm(File dir) throws IOException {
    File bin = new File(dir, "bin");
    Files.createDirectories(bin.toPath());
    new File(bin, "sdkmanager").createNewFile();
  }

  @Test
  public void readsMajorVersionFromSelectedDirectory() throws IOException {
    // 19.0（带版本号目录）与 latest（内容是 2.0）并存：选 19.0。
    writeRevision(toolsDir("19.0"), "19.0");
    writeSdm(new File(Environment.ANDROID_HOME, "cmdline-tools/19.0"));
    writeRevision(toolsDir("latest"), "2.0");
    writeSdm(new File(Environment.ANDROID_HOME, "cmdline-tools/latest"));

    assertEquals(Integer.valueOf(19), SdkManagerInstaller.selectedCmdlineToolsVersion());
  }

  @Test
  public void legacyLatestHoldsOldVersion() throws IOException {
    // 只有 latest（存量设备形态）：内容是 2.0。
    writeRevision(toolsDir("latest"), "2.0");
    writeSdm(new File(Environment.ANDROID_HOME, "cmdline-tools/latest"));

    assertEquals(Integer.valueOf(2), SdkManagerInstaller.selectedCmdlineToolsVersion());
  }

  @Test
  public void missingPropertiesYieldsNull() throws IOException {
    // 没有 source.properties（异常安装）：返回 null（调用方按「未知版本」走升级尝试）。
    writeSdm(toolsDir("latest"));
    assertNull(SdkManagerInstaller.selectedCmdlineToolsVersion());
  }

  @Test
  public void emptyDirectoryYieldsNull() {
    assertNull(SdkManagerInstaller.selectedCmdlineToolsVersion());
  }

  @Test
  public void malformedRevisionYieldsNull() throws IOException {
    File dir = toolsDir("latest");
    Files.write(
        new File(dir, "source.properties").toPath(),
        "not-a-properties-line".getBytes(StandardCharsets.UTF_8));
    assertNull(SdkManagerInstaller.selectedCmdlineToolsVersion());
  }
}
