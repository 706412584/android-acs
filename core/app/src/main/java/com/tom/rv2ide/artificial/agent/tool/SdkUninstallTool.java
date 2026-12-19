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
import com.tom.rv2ide.utils.Environment;
import java.io.File;
import org.json.JSONObject;

/**
 * 卸载一个 Android SDK 组件包。
 *
 * <p><b>为什么单独成工具</b>：卸载不可逆——SDK 目录在 app 私有空间，用户删不掉也恢复不了，
 * 删了只能重新下载。混进 {@code sdk_install} 按 action 分派的话，权限层无法只对「装」
 * 放行而对「卸」收紧（同 {@code git}/{@code git_write}、{@code file_delete} 的拆分理由）。
 *
 * <p>典型用途：清理装错的版本（如误装了 35.0.1 占空间）、回滚到某个 build-tools。
 */
public final class SdkUninstallTool extends BaseTool {

  private static final int MAX_OUTPUT_CHARS = 4000;

  private final SdkManagerInstaller installer = new SdkManagerInstaller();

  @Override
  public String getName() {
    return ToolNames.SDK_UNINSTALL;
  }

  @Override
  public String getDescription() {
    return "卸载一个 Android SDK 组件包（官方 sdkmanager --uninstall；镜像装的目录由本工具直接清理）。"
        + "packageId 用分号形式的完整包名，例如 build-tools;35.0.1、platforms;android-37.2、"
        + "ndk;29.0.14033849、cmake;4.1.2、cmake;4.5.1、platform-tools。"
        + "用 sdk_list 查已装的确切包名（API 36 起平台有次要版本，"
        + "如 android-36.1 / android-37.2，包名必须带小数后缀才匹配得上）。"
        + "**官方与镜像装的都支持**：sdkmanager 不认的目录（IDE 镜像装的 ndk/cmake，"
        + "含 4.5.1 可选版）会直接删除对应 $ANDROID_HOME/<组件>/<版本> 目录。"
        + "**不可逆**：删掉后只能重新下载，且 SDK 目录在应用私有空间、用户无法手动恢复。"
        + "只该在「清理装错的版本」或「用户明确要求」时使用；不要为了省空间删除项目构建需要的版本"
        + "（build-tools 低于 AGP 要求的版本会让构建直接失败）。"
        + "**注意：官方仓库的 ndk/cmake 宿主工具都是 x86-64 Linux 二进制，arm64 设备上无法"
        + "运行；arm64 设备请用 IDE 镜像提供的 NDK/CMake（构建工具安装 install_build_tool"
        + " 或设置页），不要用 sdk_install 装 cmake/ndk**。";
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
    // 破坏性且不可逆，与 file_delete 同级。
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
                            "完整包名，形如 build-tools;35.0.1 / platforms;android-37.2 / "
                                + "ndk;26.1.10909125 / cmake;4.1.2 / platform-tools")))
        .put("required", new org.json.JSONArray().put("packageId"));
  }

  /**
   * packageId 格式白名单：sdkmanager 的包 id 由 {@code ;} 分隔的 1–4 段组成
   * （如 {@code build-tools;35.0.1}、{@code extras;google;webview}、
   * {@code system-images;android-34;google_apis;x86_64}）。
   *
   * <p><b>为什么必须校验</b>：下面的镜像目录兜底清理会按 {@code packageId} 拼出
   * {@code $ANDROID_HOME/<component>/<version>} 并递归删除。若允许 {@code ndk;..} 这类
   * 值，规范化后目标会等于 SDK 根甚至更上层——等于给了外部调用删除整个工具链的路径。
   * 只允许字母数字与 . _ -，且拒绝含 {@code ..}、{@code /}、{@code \} 的值。
   */
  public static boolean isValidPackageId(String packageId) {
    if (packageId == null || packageId.isEmpty() || packageId.length() > 120) {
      return false;
    }
    if (packageId.contains("/") || packageId.contains("\\") || packageId.contains("..")) {
      return false;
    }
    String[] parts = packageId.split(";", -1);
    if (parts.length > 4) {
      return false;
    }
    for (String part : parts) {
      if (!part.matches("[A-Za-z0-9][A-Za-z0-9._-]*")) {
        return false;
      }
    }
    return true;
  }

  @Override
  public ToolResult execute(JSONObject input, ToolContext context) {
    String packageId = input.optString("packageId", "").trim();
    if (packageId.isEmpty()) {
      return error("packageId 不能为空，例如 build-tools;35.0.1。");
    }
    if (!isValidPackageId(packageId)) {
      return error(
          "非法的 packageId: \"" + packageId + "\"。应形如 build-tools;35.0.1 / platforms;android-37.2。");
    }

    if (context != null) {
      context.reportProgress("卸载 SDK 组件 " + packageId);
    }

    StringBuilder tail = new StringBuilder();
    boolean ok;
    // sdkmanager 不可用时不再直接失败：镜像装的目录本来就不归它管，
    // 直接目录清理也能完成卸载（PJA110 实测：镜像装的 cmake 4.5.1 无 sdkmanager 记录）。
    if (SdkManagerInstaller.unavailableReason() != null) {
      tail.append("[sdkmanager 不可用，跳过官方渠道：").append(SdkManagerInstaller.unavailableReason()).append("]\n");
      ok = false;
    } else {
      try {
        ok =
            installer.uninstall(
                packageId,
                line -> {
                  tail.append(line).append('\n');
                  if (tail.length() > MAX_OUTPUT_CHARS) {
                    tail.delete(0, tail.length() - MAX_OUTPUT_CHARS);
                  }
                  return kotlin.Unit.INSTANCE;
                });
      } catch (RuntimeException e) {
        return error("卸载 " + packageId + " 失败（异常）：" + e.getMessage());
      }
    }

    // ---- 镜像目录兜底清理 ----
    // sdkmanager 卸载失败/未执行，且目标目录仍存在：直接删除（镜像装的 ndk/cmake
    // 不在 sdkmanager 的注册表里，官方渠道对它们必然失败；cmake 4.5.1 带 .acs-cmake
    // 标记同样不认——AcsSdkPackageInstaller/CMakeOptionalInstaller 装的都走这里）。
    // 破坏性与官方卸载同级，needsConfirmation 已覆盖。
    String[] parts = packageId.split(";", 2);
    if (parts.length == 2 && parts[1].indexOf(';') < 0 && parts[0].matches("ndk|cmake")) {
      File targetDir = new File(new File(Environment.ANDROID_HOME, parts[0]), parts[1]);
      boolean insideTree = false;
      try {
        String sdkCanonical = Environment.ANDROID_HOME.getCanonicalPath();
        String targetCanonical = targetDir.getCanonicalPath();
        insideTree = targetCanonical.startsWith(sdkCanonical + File.separator);
      } catch (Exception ignored) {
        // canonical 失败按不安全处理，拒绝删除。
      }
      if (!insideTree) {
        return error("拒绝卸载 " + packageId + "：解析出的目录不在 SDK 树内：" + targetDir);
      }
      if (targetDir.isDirectory()) {
        if (deleteRecursively(targetDir)) {
          return ok(
              "已卸载 " + packageId + "（镜像目录已删除：" + targetDir + "）。\n"
                  + "（若项目仍引用该版本，下次构建预检会尝试从镜像重装。）\n"
                  + tail);
        }
        return error("卸载 " + packageId + " 失败：目录删除不彻底：" + targetDir + "\n" + tail);
      }
      // 目录不存在：sdkmanager 成功（已由它处理）或本来就未装。
      if (ok) {
        return ok(
            "已卸载 " + packageId + "。\n"
                + "（若项目仍引用该版本，下次构建会报缺少组件——需要的话用 sdk_install 装回。）\n"
                + "sdkmanager 输出尾部：\n"
                + tail);
      }
      return error(
          "未找到 " + packageId + " 的安装目录（sdkmanager 亦未报告成功卸载）。"
              + "确认包名与 sdk_list 的已装清单一致。\n" + tail);
    }

    if (!ok) {
      return error("卸载 " + packageId + " 失败。sdkmanager 输出尾部：\n" + tail);
    }
    return ok(
        "已卸载 " + packageId + "。\n"
            + "（若项目仍引用该版本，下次构建会报缺少组件——需要的话用 sdk_install 装回。）\n"
            + "sdkmanager 输出尾部：\n"
            + tail);
  }

  /** 递归删除；任何一级失败返回 false（不谎报成功，剩余目录留给用户核查）。 */
  private static boolean deleteRecursively(File dir) {
    File[] children = dir.listFiles();
    if (children != null) {
      for (File child : children) {
        if (child.isDirectory()) {
          if (!deleteRecursively(child)) {
            return false;
          }
        } else if (!child.delete()) {
          return false;
        }
      }
    }
    return dir.delete();
  }
}
