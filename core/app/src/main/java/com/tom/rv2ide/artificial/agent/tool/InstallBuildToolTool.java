/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */
package com.tom.rv2ide.artificial.agent.tool;

import com.blankj.utilcode.util.Utils;
import com.tom.rv2ide.ai.tool.BaseTool;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.api.ToolCategory;
import com.tom.rv2ide.ai.tool.api.ToolDisplayCategory;
import com.tom.rv2ide.ai.tool.api.ToolNames;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import com.tom.rv2ide.handlers.system.AcsSdkPackageInstaller;
import com.tom.rv2ide.utils.FlutterMirror;
import com.tom.rv2ide.utils.HermesMirror;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 安装构建环境工具链（与「构建环境 → 工具链」同一批安装器）。
 *
 * <p><b>为什么要有这个工具</b>：RN/Flutter 构建预检会报「缺 arm64 hermesc /
 * Flutter SDK」，手动路径要用户自己去设置页找对应行。AI 助手收到错误后应能
 * 就地补全：调用本工具 → 走同一 Gitee 镜像 + sha256 校验 → 装完直接重试
 * gradle_build。用户与 AI 共享同一条真实安装链路，不存在两套环境。
 *
 * <p><b>安装动作与手动入口完全同源</b>（HermesMirror/FlutterMirror/NodeMirror，
 * ndk/cmake 走 AcsSdkPackageInstaller——SDK 管理器镜像兜底用的同一条链路），
 * 已安装的跳过（幂等），失败返回真实原因。下载量从 2MB（hermesc）到 1.3GB
 * （Flutter SDK）不等，因此 {@link #needsConfirmation()} 为 true——由现有权限
 * 层弹确认，不在这里重复实现。
 *
 * <p><b>ndk/cmake 为什么必须走这里而不是 sdk_install</b>：官方仓库的宿主工具是
 * x86-64 Linux 二进制，arm64 设备上装了也跑不起来；镜像清单里的 arm64 分卷包
 * 才是本机可运行的。CMake 4.5.1 是另一个可选包（CMakeOptionalInstaller，Kotlin
 * internal），不在此列——引导用户走设置页。
 */
public final class InstallBuildToolTool extends BaseTool {

  /** 安装过程中的单行输出回调。 */
  interface OnLine {
    void accept(String line);
  }

  /**
   * 安装动作：输出行回调 → 是否成功。全部为长耗时操作，必须异步执行。
   *
   * <p>InterruptedException：ndk/cmake 走 runBlocking 桥接 Kotlin suspend 安装，
   * 中断时向上抛给 execute 统一恢复中断标记并报错。
   */
  private interface Installer {
    boolean install(String arg, OnLine onLine) throws InterruptedException;
  }

  /** 登记表里的一项：显示名、说明、参数说明与安装动作。 */
  private static class ToolEntry {
    final String displayName;
    final String description;
    final Installer installer;
    /** 参数含义；不需要版本参数的填 null。 */
    final String argDescription;

    ToolEntry(String displayName, String description, String argDescription, Installer installer) {
      this.displayName = displayName;
      this.description = description;
      this.argDescription = argDescription;
      this.installer = installer;
    }
  }

  /**
   * 镜像清单里有的 arm64 NDK 版本（android-native-kit）。与 acs-manifest-github.json 同步；
   * 不在表里的版本直接报错列版本，不发起注定失败的安装（清单拉取会空转一轮）。
   */
  private static final java.util.List<String> MIRROR_NDK_VERSIONS =
      Arrays.asList("31.0.16996043", "29.0.14033849", "28.2.13676358", "27.3.13750724");

  /** 镜像清单里有的 CMake 版本（android-cmake）。4.5.1 是可选包，走设置页，见 cmake 项说明。 */
  private static final String MIRROR_CMAKE_VERSION = "4.1.2";

  /**
   * 调 [AcsSdkPackageInstaller.install]（Kotlin suspend）。agent 工具的 execute 是同步
   * 返回 ToolResult 的模型，现有 flutter-sdk/node 项也是同步阻塞——安装本来就分钟级，
   * 工具线程阻塞可接受，用 runBlocking 桥接。
   *
   * <p>Java 没有 suspend 语法：suspend 函数编译成带尾参 Continuation 的普通方法，
   * 因此 lambda 直接把 runBlocking 给的 Continuation 透传给 install（标准的
   * Java→Kotlin suspend 桥接写法），返回值由 runBlocking 解包成 Boolean。
   *
   * <p>context 取 [Utils.getApp]：与 NativeToolchainPreflight 同理由——install 目前不消费
   * context（仅签名占位），utilcodex 的 Application 全局引用在 Java/Kotlin 两侧都可用。
   *
   * @throws InterruptedException runBlocking 的标准行为（工作线程被中断时抛出）
   */
  private static boolean installSdkPackage(String componentId, String version, OnLine onLine)
      throws InterruptedException {
    return kotlinx.coroutines.BuildersKt.runBlocking(
        kotlinx.coroutines.Dispatchers.getIO(),
        (kotlinx.coroutines.CoroutineScope scope,
            kotlin.coroutines.Continuation<? super Boolean> continuation) ->
            AcsSdkPackageInstaller.INSTANCE.install(
                Utils.getApp(),
                componentId,
                version,
                line -> {
                  onLine.accept(line);
                  return kotlin.Unit.INSTANCE;
                },
                continuation));
  }

  private static Map<String, ToolEntry> buildToolTable() {
    Map<String, ToolEntry> table = new LinkedHashMap<>();
    // hermesc：arg = RN 版本（从工程 node_modules 读，预检文案里已带版本号）。
    table.put(
        "hermesc",
        new ToolEntry(
            "Hermes 工具链",
            "RN 的 arm64 hermesc 编译器（npm 包只带 x86-64）。构建预检报「缺少 arm64 hermesc」时安装。",
            "RN 版本号，如 0.81.4",
            new Installer() {
              @Override
              public boolean install(String version, OnLine onLine) {
                if (version == null || version.trim().isEmpty()) {
                  onLine.accept("hermesc 需要 RN 版本参数（预检错误文案里有，如 0.81.4）。");
                  return false;
                }
                return HermesMirror.INSTANCE.install(version.trim(),
                      line -> {
                        onLine.accept(line);
                        return kotlin.Unit.INSTANCE;
                      });
              }
            }));
    table.put(
        "flutter-sdk",
        new ToolEntry(
            "Flutter SDK 3.51",
            "Flutter 工程本地构建必需（debug/release APK）。下载 122MB，解压后约 1.3GB。",
            null,
            new Installer() {
              @Override
              public boolean install(String arg, OnLine onLine) {
                return FlutterMirror.INSTANCE.install(
                      line -> {
                        onLine.accept(line);
                        return kotlin.Unit.INSTANCE;
                      });
              }
            }));
    // ubuntu：arg 可选，填 base-tools 时装好后接着安装基础工具。安装与工具链页、设置页同源
    // （UbuntuEnvironment），context 取 Utils.getApp()，理由见 installSdkPackage。
    table.put(
        "ubuntu",
        new ToolEntry(
            "Ubuntu 26.04（proot）",
            "完整的 Ubuntu 用户空间，有 apt，可装 Termux 装不上的 glibc 软件。装好后 shell_execute "
                + "可用 backend=ubuntu。下载约 35MB，安装后约 150MB。",
            "可选。填 base-tools 时装好后再安装基础工具（curl、git、python3-pip 等）",
            new Installer() {
              @Override
              public boolean install(String arg, OnLine onLine) {
                android.content.Context app = Utils.getApp();
                kotlin.jvm.functions.Function1<String, kotlin.Unit> out =
                    line -> {
                      onLine.accept(line);
                      return kotlin.Unit.INSTANCE;
                    };
                if (!com.tom.rv2ide.utils.UbuntuEnvironment.install(app, out)) {
                  return false;
                }
                if (arg != null && "base-tools".equals(arg.trim())) {
                  return com.tom.rv2ide.utils.UbuntuEnvironment.installBaseTools(app, out);
                }
                return true;
              }
            }));
    table.put(
        "node",
        new ToolEntry(
            "Node.js (Termux)",
            "RN 工程的 npm/Metro 运行时。含 npm 与配套运行库。",
            null,
            new Installer() {
              @Override
              public boolean install(String arg, OnLine onLine) {
                return com.tom.rv2ide.artificial.agent.codegraph.NodeMirror.INSTANCE
                    .install(
                        line -> {
                          onLine.accept(line);
                          return kotlin.Unit.INSTANCE;
                        });
              }
            }));
    table.put(
        "ndk",
        new ToolEntry(
            "NDK (arm64 镜像)",
            "原生工程的 NDK 工具链。arm64 镜像版，本机可运行（官方仓库的 NDK 是 x86-64"
                + " 跑不了）。版本必须传镜像清单里有的："
                + String.join(" / ", MIRROR_NDK_VERSIONS)
                + "。构建报『The C compiler identification is unknown』或工程 ndkVersion"
                + " 指向缺失版本时安装对应版本。",
            "NDK 版本号（必填），如 29.0.14033849",
            new Installer() {
              @Override
              public boolean install(String version, OnLine onLine) throws InterruptedException {
                if (version == null || version.trim().isEmpty()) {
                  onLine.accept("ndk 需要版本参数。可用版本：" + String.join(" / ", MIRROR_NDK_VERSIONS));
                  return false;
                }
                String v = version.trim();
                if (!MIRROR_NDK_VERSIONS.contains(v)) {
                  onLine.accept(
                      "ndk 版本 " + v + " 不在镜像清单里。可用版本："
                          + String.join(" / ", MIRROR_NDK_VERSIONS));
                  return false;
                }
                return installSdkPackage("ndk", v, onLine);
              }
            }));
    table.put(
        "cmake",
        new ToolEntry(
            "CMake 4.1.2 (arm64 镜像)",
            "原生工程的 CMake。arm64 镜像版 4.1.2，本机可运行。构建报『Syntax error: \")\""
                + " unexpected』或工程 cmake version 指向缺失/官方版本时安装。要 4.5.1 请到"
                + " 设置→构建环境→CMake 安装可选版。",
            "固定传 4.1.2（当前镜像只有这个版本）",
            new Installer() {
              @Override
              public boolean install(String version, OnLine onLine) throws InterruptedException {
                if (!version.trim().isEmpty() && !MIRROR_CMAKE_VERSION.equals(version.trim())) {
                  onLine.accept(
                      "镜像只有 CMake " + MIRROR_CMAKE_VERSION + "。要装 " + version.trim()
                          + "：若是 4.5.1 可选版，请到设置→构建环境→CMake 安装可选版；"
                          + "其他版本镜像没有。");
                  return false;
                }
                return installSdkPackage("cmake", MIRROR_CMAKE_VERSION, onLine);
              }
            }));
    return table;
  }

  /**
   * 可安装项登记表。key 是模型传的 tool 名。
   *
   * <p>新增可装项时在 {@link #listTools} 的输出里自动出现——描述与安装器同源，
   * 不会漂移成两套文案。
   */
  private static final Map<String, ToolEntry> TOOLS = buildToolTable();


  @Override
  public String getName() {
    return ToolNames.INSTALL_BUILD_TOOL;
  }

  @Override
  public String getDescription() {
    return "安装构建环境工具链（与「构建环境 → 工具链」同一安装器，含镜像下载与 sha256 校验）。"
        + "构建预检报缺 hermesc / Flutter SDK / Node.js 时调用安装，装完可重试构建。"
        + "已安装的会跳过。list 模式可查当前支持哪些工具。"
        + "NDK/CMake 是 arm64 镜像版（官方仓库的是 x86-64 跑不了）；arm64 设备的原生组件"
        + "一律用这里装，不要用 sdk_install。";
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
    // 下载改变设备状态（最大 1.3GB），逐次经用户确认；确认 UI 由权限层统一提供。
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
                    "tool",
                    new JSONObject()
                        .put("type", "string")
                        .put(
                            "description",
                            "要安装的工具：" + String.join(" / ", TOOLS.keySet())))
                .put(
                    "version",
                    new JSONObject()
                        .put("type", "string")
                        .put(
                            "description",
                            "hermesc 传 RN 版本号（如 0.81.4）；ndk 传镜像版本号（必填，"
                                + "如 29.0.14033849）；cmake 固定传 4.1.2；其余工具忽略")))
        .put("required", new JSONArray().put("tool"));
  }

  @Override
  public ToolResult execute(JSONObject input, ToolContext context) {
    String tool = input.optString("tool", "").trim();
    if (tool.isEmpty()) {
      return listTools();
    }
    if ("list".equals(tool)) {
      return listTools();
    }
    ToolEntry entry = TOOLS.get(tool);
    if (entry == null) {
      return error("未知工具: " + tool + "。可用：" + String.join(" / ", TOOLS.keySet()));
    }
    String version = input.optString("version", "").trim();

    StringBuilder output = new StringBuilder();
    OnLine onLine =
        line -> {
          synchronized (output) {
            output.append(line).append('\n');
            if (context != null) {
              context.reportProgress(line);
            }
          }
        };

    if (context != null) {
      context.reportProgress("安装 " + entry.displayName + "…");
    }
    boolean ok;
    try {
      ok = entry.installer.install(version, onLine);
    } catch (RuntimeException e) {
      return error("安装失败: " + e.getMessage());
    } catch (InterruptedException e) {
      // runBlocking 桥接 suspend 安装时可能抛；恢复中断标记，向模型报安装被中断。
      Thread.currentThread().interrupt();
      return error("安装被中断: " + entry.displayName);
    }
    String log = output.toString();
    if (ok) {
      return ok("安装完成：" + entry.displayName + "\n" + log);
    }
    return error("安装失败：" + entry.displayName + "\n" + log);
  }

  private ToolResult listTools() {
    StringBuilder sb = new StringBuilder("可安装的构建工具：\n");
    for (Map.Entry<String, ToolEntry> e : TOOLS.entrySet()) {
      sb.append("- ").append(e.getKey())
          .append("（").append(e.getValue().displayName).append("）：")
          .append(e.getValue().description).append('\n');
      if (e.getValue().argDescription != null) {
        sb.append("  参数：").append(e.getValue().argDescription).append('\n');
      }
    }
    sb.append("传 {\"tool\": \"list\"} 可再次查看本清单。");
    return ok(sb.toString());
  }
}
