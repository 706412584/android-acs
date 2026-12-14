---
name: android-native-build
description: 在本机编译含 C/C++（CMake/NDK）的 Android 项目时必读——CMake 与 NDK 版本必须显式钉住并实测可运行，否则会选中 x86-64 官方包，arm64 设备上必然失败。
---

# native 项目（CMake / NDK）在本机的构建约束

## 必须显式钉住 CMake 版本

生成的 `build.gradle` 里 `externalNativeBuild { cmake { ... } }` **必须写 `version`**：

```gradle
android {
    externalNativeBuild {
        cmake {
            path 'src/main/cpp/CMakeLists.txt'
            version '4.1.2'          // ← 不能省，且必须是实测可运行的版本
        }
    }
}
```

**为什么**：不写 `version` 时，AGP 会自己挑版本，本地没有还会从 Google 仓库自动下载——
下载到的是 x86-64 二进制，手机上跑不了。

本机 CMake 的可运行性**只能实测**：

```sh
$HOME/android-sdk/cmake/<版本>/bin/cmake --version
```

能正常输出版本号才可用。官方 sdkmanager/AGP 自动下载的 cmake 全部是 x86-64 Linux
二进制（Google 仓库从未发布 arm64 宿主包），arm64 设备上必然失败；只有 IDE 镜像
安装的版本是 arm64。**版本号不携带架构信息，禁止凭版本号判断**（例如 4.1.2 曾经
是镜像 arm64 版，后来官方渠道装的 4.1.2 同样是 x86-64）。

失败签名（构建输出里）：`Syntax error: ")" unexpected`——AGP 把 cmake ELF 交给
`/bin/sh` 解析了，报错看着像语法问题，真正原因是架构不对。

## NDK 版本同样要钉住并实测

`externalNativeBuild` 存在时 `build.gradle` 的 `ndkVersion` **必须写显式版本**。
官方仓库的 NDK（含 AGP 自动下载的）宿主工具是 x86-64，手机上跑不了；IDE 镜像安装的
NDK 29.0.14033849 目录虽然叫 linux-x86_64，但内含 arm64 工具，可用。

判定命令：

```sh
$HOME/android-sdk/ndk/<版本>/toolchains/llvm/prebuilt/*/bin/clang --version
```

失败签名（构建输出里）：`The C compiler identification is unknown` 或
`is not a full path to an existing compiler tool`（路径含
`ndk/<version>/toolchains/llvm/prebuilt`）；前者也见于 cmake 不可执行的场景。

## 不要试图装更多 CMake 版本

`sdkmanager` 装出来的（实测 3.22.1、3.31.6、4.1.2）**都是 x86-64**，装更多只会引入
更多坏选项。问题不在「版本不够」，在「架构不对」。要新版本走 IDE 的镜像安装。

## minSdk 与 API 可用性

模板自带的 `TextureAsset.cpp` 用到了 `AImageDecoder_*`，那是 **API 30** 才有的。
若项目 `minSdk < 30`，需要编译期守卫：

```cpp
#if __ANDROID_API__ >= 30
  // 真实图像解码
#else
  // 降级路径
#endif
```

注意：运行时 `if` 判断**不够**。`AImageDecoder` 的不可用性是编译期判定的
（`__INTRODUCED_IN(30)` 基于 `__ANDROID_API__`），即使加了运行时判断，minSdk 21
编译时仍会报 `error: 'AImageDecoder_delete' is unavailable`。必须用 `#if`。

## 新增源文件后要改 CMakeLists.txt

CMake 不会自动发现新文件。加了 `.cpp` 却没加进 `CMakeLists.txt` 的源文件列表，
链接时会报 `undefined symbol`——报错指向符号缺失，而真正的原因在构建脚本里。
