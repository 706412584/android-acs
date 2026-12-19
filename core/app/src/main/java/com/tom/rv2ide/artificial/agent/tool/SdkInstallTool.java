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

import com.tom.rv2ide.ai.tool.BaseTool;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.api.ToolCategory;
import com.tom.rv2ide.ai.tool.api.ToolDisplayCategory;
import com.tom.rv2ide.ai.tool.api.ToolNames;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import com.tom.rv2ide.handlers.system.installer.SdkManagerInstaller;
import org.json.JSONObject;

/**
 * 安装一个 Android SDK 组件包。
 *
 * <p><b>为什么不让 AI 直接用 {@code idesetup --sdk}</b>：那走 IDE 的镜像 manifest，
 * build-tools 最高只到 35.0.1，而 AGP 9 要求 ≥ 36——镜像链路给不了。本工具走官方
 * {@code sdkmanager} 直连 Google 仓库（可装 build-tools 至 37、platforms 至 android-36、
 * ndk/cmake），也省掉模型自己拼 {@code sh} 调起与 JAVA_HOME 的坑。
 *
 * <p>下载几十 MB 且改变设备环境，需用户确认。
 */
public final class SdkInstallTool extends BaseTool {

  /** 保留的输出尾部长上限（字符）：sdkmanager 会打大量进度行，全量倒给模型无信息量。 */
  private static final int MAX_OUTPUT_CHARS = 4000;

  /**
   * 镜像清单里有的 arm64 NDK 版本（android-native-kit），用于拦截提示。与
   * acs-manifest-github.json 同步；InstallBuildToolTool.MIRROR_NDK_VERSIONS 是同一份
   * 数据的另一份拷贝——重复是有意的，两个文件各自独立演进，改一处记得同步另一处。
   */
  private static final String MIRROR_NDK_VERSIONS_FOR_HINT =
      "31.0.16996043 / 29.0.14033849 / 28.2.13676358 / 27.3.13750724";

  private final SdkManagerInstaller installer = new SdkManagerInstaller();

  @Override
  public String getName() {
    return ToolNames.SDK_INSTALL;
  }

  @Override
  public String getDescription() {
    return "安装一个 Android SDK 组件包（走官方 sdkmanager，直连 Google 仓库）。"
        + "packageId 用分号形式的完整包名，例如 build-tools;36.0.0、platforms;android-37.2、"
        + "ndk;26.1.10909125、cmake;4.1.2、platform-tools。"
        + "**平台包名必须与 sdk_list 列出的完全一致**：API 36 起 Google 引入次要版本，"
        + "仓库里是 platforms;android-36.1 / android-37.0 / android-37.1 / android-37.2 "
        + "这类带小数后缀的包，写 platforms;android-37 会因包不存在而失败。"
        + "先调 sdk_list 看有哪些版本可装。"
        + "**不要用 idesetup --sdk 或镜像源装 SDK**——镜像的 build-tools 最高 35.0.1，"
        + "AGP 9 要 ≥36，那条路装不出来。"
        + "**注意：官方仓库的 ndk/cmake 宿主工具都是 x86-64 Linux 二进制，arm64 设备上无法"
        + "运行；arm64 设备装 ndk/cmake 会被直接拒绝，原生组件一律用 install_build_tool"
        + "（arm64 镜像 NDK/CMake），不要用 sdk_install 装 cmake/ndk**。"
        + "安装会自动接受许可；需要下载几十 MB，耗时以分钟计。";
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
    // 改变设备 SDK 环境（写 $ANDROID_HOME），且要下几十 MB。
    return true;
  }

  @Override
  public JSONObject getParameters() throws org.json.JSONException {
    return new JSONObject()
        .put("type", "object")
        .put(
            "properties",
            new JSONObject()
                .put(
                    "packageId",
                    new JSONObject()
                        .put("type", "string")
                        .put(
                            "description",
                            "完整包名，形如 build-tools;36.0.0 / platforms;android-37.2 / "
                                + "ndk;26.1.10909125 / cmake;4.1.2 / platform-tools")))
        .put("required", new org.json.JSONArray().put("packageId"));
  }

  @Override
  public ToolResult execute(JSONObject input, ToolContext context) {
    String packageId = input.optString("packageId", "").trim();
    if (packageId.isEmpty()) {
      return error("packageId 不能为空，例如 build-tools;36.0.0。");
    }
    if (!SdkUninstallTool.isValidPackageId(packageId)) {
      return error(
          "非法的 packageId: \"" + packageId + "\"。应形如 build-tools;36.0.0 / platforms;android-37.2。");
    }

    // arm 设备拦截官方 ndk/cmake：sdkmanager 装的是 x86-64 Linux 宿主工具，安装会
    // 「成功」但构建必炸（Syntax error / compiler identification is unknown），且 AI
    // 从安装输出看不出问题——必须在入口拒绝并指路镜像版。x86_64（云端 CI）放行。
    if ((packageId.startsWith("ndk;") || packageId.startsWith("cmake;"))
        && android.os.Build.SUPPORTED_ABIS.length > 0
        && android.os.Build.SUPPORTED_ABIS[0].startsWith("arm")) {
      return error(
          "拒绝对 arm64 设备安装 "
              + packageId
              + "：官方仓库的 ndk/cmake 宿主工具是 x86-64 Linux 二进制，本机执行不了"
              + "（构建会报 Syntax error / compiler identification is unknown）。"
              + "请改用 install_build_tool：ndk 用 "
              + MIRROR_NDK_VERSIONS_FOR_HINT
              + "，cmake 用 4.1.2（4.5.1 到设置→构建环境装）。"
              + "如果只是工程 build.gradle 引用了缺失版本，构建预检会自动从镜像装，"
              + "无需手动安装。");
    }

    String unavailable = SdkManagerInstaller.unavailableReason();
    if (unavailable != null) {
      return error("sdkmanager 不可用，无法安装：" + unavailable);
    }

    if (context != null) {
      context.reportProgress("安装 SDK 组件 " + packageId);
    }

    StringBuilder tail = new StringBuilder();
    // 与 SdkManagerFragment.startInstall 一致：安装前确保 cmdline-tools ≥ 19
    // （存量设备的 2.0 解析器装不了 36.1+/37.x/38 的包名）。幂等，失败不阻断。
    try {
      SdkManagerInstaller.upgradeCmdlineToolsIfNeeded(
          line -> {
            tail.append(line).append('\n');
            return kotlin.Unit.INSTANCE;
          });
    } catch (RuntimeException e) {
      // 升级失败沿用旧版：装旧包名仍可用，错误会在随后的 install 里如实暴露。
      tail.append("[cmdline-tools] 升级检查失败：").append(e.getMessage()).append('\n');
    }
    boolean installed;
    try {
      installed =
          installer.install(
              packageId,
              line -> {
                tail.append(line).append('\n');
                if (tail.length() > MAX_OUTPUT_CHARS) {
                  tail.delete(0, tail.length() - MAX_OUTPUT_CHARS);
                }
                // Kotlin 的 (String) -> Unit 在 Java 侧要求返回 kotlin.Unit。
                return kotlin.Unit.INSTANCE;
              });
    } catch (RuntimeException e) {
      return error("安装 " + packageId + " 失败（异常）：" + e.getMessage());
    }

    if (!installed) {
      return error("安装 " + packageId + " 失败。sdkmanager 输出尾部：\n" + tail);
    }
    return ok(
        "已安装 " + packageId + "。\n"
            + "（环境变化：Gradle/AGP 可能需要重新同步才能用上该组件。）\n"
            + "sdkmanager 输出尾部：\n"
            + tail);
  }
}
