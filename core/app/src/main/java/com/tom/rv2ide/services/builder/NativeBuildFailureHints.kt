/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.services.builder

/**
 * 原生构建失败的 x86-64 架构签名识别：把两个已知签名翻译成行动式提示。
 * （背景与实测证据见 SKILL.md android-native-build；Google SDK 仓库的
 * cmake/ndk 宿主包只有 x86-64，arm64 设备 exec 报 ENOEXEC，/bin/sh 把
 * ELF 当脚本解析即 "Syntax error"。）
 *
 * <p>**纯函数、无状态**：对单行做小写包含判断，廉价，可对构建输出每行调用。
 * 「同一签名每轮构建只提示一次」的去重由接入方负责（见 `GradleBuildService`
 * 的事件包装处），这样本类可在任何输出管道复用。
 */
internal object NativeBuildFailureHints {

  /** CMake 二进制本身无法执行（x86-64 官方包）的提示与修复路径。 */
  internal const val CMAKE_HINT =
      "检测到 CMake 无法执行——很可能是 x86-64 官方包（Google 仓库无 arm64 宿主包）。" +
          "修复：在工程的 externalNativeBuild.cmake 里钉住本设备可运行的版本" +
          "（可用 SDK 管理器安装镜像版 CMake 4.5.1），或在构建设置里换装镜像版本；" +
          "也可临时改用 ndk-build。"

  /** NDK 宿主工具链（clang）无法执行（x86-64 官方包）的提示与修复路径。 */
  internal const val NDK_HINT =
      "检测到 NDK 工具链无法执行——很可能是 x86-64 官方 NDK。" +
          "修复：把 build.gradle 的 ndkVersion 改为本设备可运行的版本" +
          "（可用 SDK 管理器安装镜像 NDK 29），或删除该行让模板/IDE 重选。"

  /** `/bin/sh` 把 x86-64 ELF 当脚本解析时的实测输出片段（小写比较）。 */
  private const val CMAKE_EXEC_SIGNATURE = "syntax error: \")\""

  /** CMake 探测不到可用 C 编译器时的实测输出片段（小写比较）。 */
  private const val NDK_COMPILER_SIGNATURE = "the c compiler identification is unknown"

  /**
   * 识别一行构建输出里的 x86-64 失败签名。
   *
   * @return 对应的行动式提示；不匹配返回 null
   */
  fun hintFor(line: String): String? {
    val lower = line.lowercase()
    return when {
      CMAKE_EXEC_SIGNATURE in lower || ("syntax error" in lower && "bin/cmake" in lower) ->
          CMAKE_HINT
      NDK_COMPILER_SIGNATURE in lower ||
          ("is not a full path to an existing compiler" in lower &&
              "toolchains/llvm/prebuilt" in lower) -> NDK_HINT
      else -> null
    }
  }
}
