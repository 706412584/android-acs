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
import com.tom.rv2ide.templates.android.etc.NativeCpp.Check;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/**
 * 列出 Android SDK 组件的已装与可装版本。
 *
 * <p><b>为什么需要它</b>：AI 修「AGP 要求 build-tools ≥ 36 但设备只有 35」这类问题时，
 * 此前只能靠 {@code shell_execute} 手敲 {@code sdkmanager --list}（还得自己拼
 * {@code sh} 调起与 JAVA_HOME，见 {@link SdkManagerInstaller} 的说明），拿到的是一大段
 * 原始文本。本工具直接把结果整理成「已装（ndk/cmake 带试跑标注）/ 可装（官方仓库）/
 * 镜像可装（arm64）」三组，模型一眼看出缺哪个版本、哪些能跑。
 *
 * <p><b>线程模型</b>：{@link #execute} 由 agent 工具线程调用（{@code AgentSession} 的
 * 串行/并行执行路径，宿主 UI 入口都在 IO 协程或后台 Thread 上跑，见
 * FloatingAssistantView 的 {@code startRun}），绝不在主线程。已装 ndk/cmake 的试跑
 * （真跑 {@code clang --version} / {@code cmake --version}，各 10s 超时）因此可以同步
 * 执行，无需再切线程——但每组件最多 {@link #MAX_RUNNABLE_CHECKS} 个版本控制总耗时。
 *
 * <p>只读、无副作用，只读模式下也放行（同 {@link ProjectInfoTool}）。
 */
public final class SdkListTool extends BaseTool {

  /** 单组件的可装版本上限，避免把 sdkmanager 的完整列表（几十项）倒进上下文。 */
  private static final int MAX_AVAILABLE = 40;

  /**
   * 单组件（ndk / cmake）试跑上限：每个版本最坏 10s 超时，全量试跑会拖垮工具响应。
   * 超出的版本只按目录列出，标注「未试跑」。
   */
  private static final int MAX_RUNNABLE_CHECKS = 4;

  /**
   * IDE 镜像（GitHub/Gitee Release）提供的 arm64 NDK 版本。
   *
   * <p><b>与 acs-manifest-github.json 同步维护</b>（根目录该文件是生成源；改 Release 后
   * 两边都要更新）。镜像清单是发布侧静态数据，install_build_tool 那边动态读在线清单，
   * 这里静态列出仅作展示。
   */
  private static final String[] MIRROR_NDK_VERSIONS = {
    "31.0.16996043", "29.0.14033849", "28.2.13676358", "27.3.13750724",
  };

  /**
   * IDE 镜像提供的 arm64 CMake 版本：{@code ReleaseAssets.CMAKE_451} 的 4.5.1，加上
   * ndk-r28 Release 里的 4.1.2（{@code cmake-aarch64-linux-musl.tar.xz}）。
   *
   * <p><b>与 acs-manifest-github.json 同步维护</b>。
   */
  private static final String[] MIRROR_CMAKE_VERSIONS = {"4.5.1", "4.1.2"};

  @Override
  public String getName() {
    return ToolNames.SDK_LIST;
  }

  @Override
  public String getDescription() {
    return "列出 Android SDK 组件（build-tools / platforms / NDK / CMake / platform-tools）的"
        + "**已安装版本**（ndk/cmake 带「✓可运行 / ✗x86-64」实测标注，以试跑结果为准、"
        + "不要按版本号猜架构）与**可安装版本**（官方仓库 + IDE 镜像 arm64 两段）。"
        + "构建报「要求 build-tools x.y.z」或「找不到 platform android-NN」时先调它，"
        + "看清设备上有什么、还差什么，再用 sdk_install 装缺的那个。只读，不需要确认。"
        + "可安装段查的是官方 sdkmanager 的可用列表（直连 Google 仓库）"
        + "——镜像的 build-tools 最高只到 35.0.1，AGP 9 要 ≥36。"
        + "**注意：官方仓库的 ndk/cmake 宿主工具都是 x86-64 Linux 二进制，arm64 设备上无法"
        + "运行；arm64 设备请用 IDE 镜像提供的 NDK/CMake（构建工具安装 install_build_tool"
        + " 或设置页），不要用 sdk_install 装 cmake/ndk**。";
  }

  @Override
  public ToolCategory getCategory() {
    return ToolCategory.READ;
  }

  @Override
  public ToolDisplayCategory getDisplayCategory() {
    return ToolDisplayCategory.GENERIC;
  }

  @Override
  public boolean isAllowedInReadonlyMode() {
    return true;
  }

  @Override
  public boolean isConcurrencySafe() {
    return true;
  }

  @Override
  public JSONObject getParameters() throws org.json.JSONException {
    return new JSONObject()
        .put("type", "object")
        .put("properties", new JSONObject())
        .put("required", new org.json.JSONArray());
  }

  @Override
  public ToolResult execute(JSONObject input, ToolContext context) {
    // sdkmanager 不可用时（未装 cmdline-tools / 目录不可读 / 缺 JDK）明确说明原因，
    // 而不是回一个空列表让模型以为「什么都装好了」。
    String unavailable = SdkManagerInstaller.unavailableReason();
    if (unavailable != null) {
      return error("sdkmanager 不可用：" + unavailable);
    }

    if (context != null) {
      context.reportProgress("查询 SDK 可用版本");
    }

    SdkManagerInstaller.AvailableSdk available;
    try {
      // Kotlin 的默认实参在 Java 侧不可见，显式传 null 表示「不要逐行输出」。
      available = new SdkManagerInstaller().listAvailable(null);
    } catch (RuntimeException e) {
      return error("查询 SDK 版本失败：" + e.getMessage());
    }
    if (available == null) {
      return error(
          "无法获取可安装版本（sdkmanager --list 失败，通常是网络不通）。已安装的如下：\n"
              + installedSection());
    }

    StringBuilder sb = new StringBuilder();
    sb.append(installedSection()).append('\n');
    sb.append("可安装（来自官方仓库；某项为空表示已装齐或该组件不适用）：\n");
    appendAvailable(sb, "build-tools", available.getBuildTools());
    appendAvailable(sb, "platforms", available.getPlatforms());
    appendAvailable(sb, "ndk", available.getNdk());
    appendAvailable(sb, "cmake", available.getCmake());
    appendAvailable(sb, "platform-tools", available.getPlatformTools());
    sb.append("\n镜像可装（arm64，IDE Release，走 install_build_tool 装或设置页）：\n");
    sb.append("  ndk: ").append(String.join(", ", MIRROR_NDK_VERSIONS)).append('\n');
    sb.append("  cmake: ").append(String.join(", ", MIRROR_CMAKE_VERSIONS)).append('\n');
    sb.append("\n官方仓库的 ndk/cmake 是 x86-64，arm64 设备装了跑不了"
        + "——原生组件一律从上面这行选。");
    sb.append("\n安装用 sdk_install，包名形如 build-tools;36.0.0 / platforms;android-37.2 / "
        + "ndk;26.1.10909125 / cmake;4.1.2。");
    sb.append("\n平台包名**必须与上面列出的完全一致**：API 36 起有次要版本"
        + "（android-36.1 / android-37.0 / 37.1 / 37.2），少写小数后缀会因包不存在而失败。");
    sb.append("\n注意（实测）：官方仓库的 CMake 只有 x86-64，arm64 设备装了也跑不了；"
        + "本机当前可运行的 CMake 见上方已装清单的试跑标注。原生项目要显式钉住可运行的版本"
        + "（见 android-native-build skill）。");
    return ok(ToolResult.truncateContent(sb.toString()));
  }

  /** 已安装组件的清单（读 $ANDROID_HOME 下对应目录）。 */
  private static String installedSection() {
    StringBuilder sb = new StringBuilder("已安装：\n");
    appendInstalled(sb, "build-tools", SdkManagerInstaller.installedBuildTools());

    // platforms 的目录名是 android-NN，这里只显示 NN（与 sdk_install 的版本参数一致）。
    List<String> platforms = new ArrayList<>();
    for (String platform : SdkManagerInstaller.installedPlatforms()) {
      platforms.add(
          platform.startsWith("android-") ? platform.substring("android-".length()) : platform);
    }
    appendInstalled(sb, "platforms", platforms);

    appendInstalledWithRunnable(sb, "ndk", SdkManagerInstaller.installedNdk(), true);
    appendInstalledWithRunnable(sb, "cmake", SdkManagerInstaller.installedCmake(), false);

    // platform-tools 无版本号，只报有没有。
    sb.append("  platform-tools: ")
        .append(SdkManagerInstaller.isPlatformToolsInstalled() ? "已安装" : "(无)")
        .append('\n');
    return sb.toString();
  }

  private static void appendInstalled(StringBuilder sb, String label, List<String> versions) {
    sb.append("  ").append(label).append(": ")
        .append(versions.isEmpty() ? "(无)" : String.join(", ", versions))
        .append('\n');
  }

  /**
   * 已装 ndk / cmake 的带试跑标注清单。ndk 用 {@link Check#validateNdkRunnable}，cmake 用
   * {@link Check#validateCMakeVersion}（返回非 null 即可运行）。
   *
   * <p><b>为什么必须试跑而不是按来源猜</b>：同一版本号可能来自官方 x86-64 渠道，也可能来自
   * 镜像 arm64 渠道（如 cmake 4.1.2 两边都有）；且镜像装的 NDK 目录名可能仍叫
   * {@code linux-x86_64} 而内部是 arm64 工具（见 {@link Check#validateNdkRunnable} 的实测
   * 依据）。试跑结果是唯一真相，标注跟着试跑走。
   *
   * <p><b>线程模型</b>：试跑是秒级阻塞操作（每个版本最坏 10s 超时）。本方法在 agent 工具
   * 线程同步执行（见 {@link SdkListTool} 类注释的线程说明），不碰主线程；每组件最多试
   * {@link #MAX_RUNNABLE_CHECKS} 个版本控制总耗时。
   *
   * @param isNdk true=ndk（clang --version），false=cmake（cmake --version）
   */
  private static void appendInstalledWithRunnable(
      StringBuilder sb, String label, List<String> versions, boolean isNdk) {
    sb.append("  ").append(label).append(": ");
    if (versions.isEmpty()) {
      sb.append("(无)\n");
      return;
    }
    List<String> annotated = new ArrayList<>();
    int checked = 0;
    for (String version : versions) {
      if (checked < MAX_RUNNABLE_CHECKS) {
        boolean runnable =
            isNdk
                ? Check.INSTANCE.validateNdkRunnable(version)
                : Check.INSTANCE.validateCMakeVersion(version) != null;
        annotated.add(version + (runnable ? "(✓可运行)" : "(✗x86-64,本机跑不了)"));
        checked++;
      } else {
        annotated.add(version + "(未试跑)");
      }
    }
    sb.append(String.join(", ", annotated)).append('\n');
  }

  private static void appendAvailable(StringBuilder sb, String label, List<String> list) {
    if (list == null || list.isEmpty()) {
      return;
    }
    sb.append("  ").append(label).append(": ");
    if (list.size() > MAX_AVAILABLE) {
      // 列表按升序，最新的才有升级意义，只列尾部。
      sb.append("(共 ").append(list.size()).append(" 项，列最新的 ").append(MAX_AVAILABLE).append(") ");
      sb.append(String.join(", ", list.subList(list.size() - MAX_AVAILABLE, list.size())));
    } else {
      sb.append(String.join(", ", list));
    }
    sb.append('\n');
  }
}
