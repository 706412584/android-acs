#!/usr/bin/env bash
# 用 Android NDK r30 的 Linux 工具链构建 ACS 私有前缀的 arm64 包，不上传产物。
# 用法：NDK_BIN=/path/to/ndk/bin bash tools/llama-runtime/build.sh /absolute/output
set -euo pipefail
: "${NDK_BIN:?请指定 NDK r30 工具链的 bin 目录}"
OUT=${1:?请指定产物目录}
[[ "$OUT" = /* && "$OUT" != / ]]
[[ "$NDK_BIN" = /* ]]
HERE=$(cd -- "$(dirname -- "$0")" && pwd)
VERSION=1.1.1
COMMIT=1579b02545274244eb159d204218d8dfab37baf0
SOURCE_SHA=fc070bab744397dba8bff7caf1b14346ff6305418da6a456ac5b74e293e4ed7b
PREFIX=/data/data/dev.acs.ide/files/usr
BACKEND=${ACS_LLAMA_BACKEND:-cpu}
# 实验性 OpenCL（Adreno）包：另加 ACS_LLAMA_BACKEND=opencl OPENCL_INCLUDE_DIR=/abs/OpenCL-Headers
# OPENCL_LIBRARY=/abs/libOpenCL.so（只用于链接，取自目标机 /vendor/lib64，不进包）。默认 cpu，参数与原包一致。
# CPU 变体按设备指令集分开打包，运行时按 /proc/cpuinfo 选择；通用包保留作回退。
CPU_ARCH=armv8-a
case "$BACKEND" in
  cpu)
    NAME=llama-server
    BACKEND_FLAGS=(-DGGML_OPENCL=OFF)
    ;;
  cpu-dotprod)
    NAME=llama-server-dotprod
    CPU_ARCH=armv8.2-a+dotprod+fp16
    BACKEND_FLAGS=(-DGGML_OPENCL=OFF)
    ;;
  cpu-i8mm)
    NAME=llama-server-i8mm
    CPU_ARCH=armv8.6-a+dotprod+i8mm+fp16
    BACKEND_FLAGS=(-DGGML_OPENCL=OFF)
    ;;
  opencl)
    : "${OPENCL_INCLUDE_DIR:?请指定 OpenCL 头文件目录}" "${OPENCL_LIBRARY:?请指定仅用于链接的 libOpenCL.so}"
    [[ "$OPENCL_INCLUDE_DIR" = /* && "$OPENCL_LIBRARY" = /* ]]
    [[ -f "$OPENCL_INCLUDE_DIR/CL/cl.h" && -f "$OPENCL_LIBRARY" ]]
    NAME=llama-server-opencl
    # 内嵌 Adreno kernel 源码；高通预编译 kernel 只发布了 Windows 版，关掉加载和下载。
    # 链接用的 libOpenCL.so 在构建机上，跳过 RPATH，手机上用系统自带的库。
    BACKEND_FLAGS=(-DGGML_OPENCL=ON -DGGML_OPENCL_EMBED_KERNELS=ON -DGGML_OPENCL_USE_ADRENO_KERNELS=ON
      -DGGML_OPENCL_USE_ADRENO_BIN_KERNELS=OFF -DGGML_OPENCL_ADRENO_BIN_KERNELS_FETCH=OFF
      -DGGML_OPENCL_PROFILING=OFF "-DOpenCL_INCLUDE_DIR:PATH=$OPENCL_INCLUDE_DIR"
      "-DOpenCL_LIBRARY:FILEPATH=$OPENCL_LIBRARY" -DCMAKE_SKIP_RPATH=ON)
    ;;
  *) echo "未知后端：$BACKEND" >&2; exit 1 ;;
esac
export SOURCE_DATE_EPOCH=1796947200 LC_ALL=C TZ=UTC
mkdir -p -- "$OUT"
SRC="$OUT/llama.cpp-$VERSION"
ARCHIVE="$OUT/llama.cpp-$VERSION.tar.gz"
if [[ ! -f "$ARCHIVE" ]]; then
  curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
    --connect-timeout 15 --max-time 240 -o "$ARCHIVE.part" \
    "https://codeload.github.com/ggml-org/llama.cpp/tar.gz/refs/tags/v$VERSION"
  printf '%s  %s\n' "$SOURCE_SHA" "$ARCHIVE.part" | sha256sum -c -
  mv -- "$ARCHIVE.part" "$ARCHIVE"
fi
printf '%s  %s\n' "$SOURCE_SHA" "$ARCHIVE" | sha256sum -c -
tar -xzf "$ARCHIVE" -C "$OUT"
# v1.1.1 在关闭子进程时仍无条件包含 spawn.h；API 26 不提供此头文件。
# 只编译原有的「子进程不可用」分支；ACS 的工具由 Agent 执行，不启用服务端 Shell。
patch --batch -d "$SRC" -p1 <<'PATCH'
--- a/tools/server/server-tools.cpp
+++ b/tools/server/server-tools.cpp
@@ -36,7 +36,9 @@
 #   include <csignal>
 #   include <fcntl.h>
 #   include <poll.h>
+#   if defined(LLAMA_SUBPROCESS)
 #   include <spawn.h>
+#   endif
 #   include <sys/wait.h>
 #   include <unistd.h>
 #endif
--- a/tools/server/main.cpp
+++ b/tools/server/main.cpp
@@ -1,5 +1,20 @@
+#ifdef __ANDROID__
+#include <cstdlib>
+#include <signal.h>
+#include <sys/prctl.h>
+#include <unistd.h>
+#endif
+
 int llama_server(int argc, char ** argv);

 int main(int argc, char ** argv) {
+#ifdef __ANDROID__
+    // ACS 的常驻服务线程创建此进程；设置后再次核对父 PID，覆盖启动竞态。
+    if (const char * parent = std::getenv("ACS_LLAMA_PARENT_PID")) {
+        if (prctl(PR_SET_PDEATHSIG, SIGKILL, 0L, 0L, 0L) != 0 || getppid() != std::strtol(parent, nullptr, 10)) {
+            return EXIT_FAILURE;
+        }
+    }
+#endif
     return llama_server(argc, argv);
 }
PATCH

# Termux 的独立 NDK 工具链没有官方的 android.toolchain.cmake；用 API 26 编译包装器，
# 目标仍为 Bionic/Android。明确关闭设备探测、下载预置 Web UI 和附加后端。
cmake -S "$SRC" -B "$OUT/build-arm64" -G Ninja \
  -DCMAKE_SYSTEM_NAME=Linux -DCMAKE_SYSTEM_PROCESSOR=aarch64 \
  -DCMAKE_C_COMPILER="$NDK_BIN/aarch64-linux-android26-clang" \
  -DCMAKE_CXX_COMPILER="$NDK_BIN/aarch64-linux-android26-clang++" \
  -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PREFIX" \
  -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
  -DCMAKE_C_FLAGS="-ffile-prefix-map=$OUT=./llama-build" \
  -DCMAKE_CXX_FLAGS="-ffile-prefix-map=$OUT=./llama-build" \
  -DCMAKE_EXE_LINKER_FLAGS='-static-libstdc++ -Wl,-z,max-page-size=16384' \
  -DLLAMA_BUILD_NUMBER=0 -DLLAMA_BUILD_COMMIT="$COMMIT" \
  -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_APP=OFF \
  -DLLAMA_BUILD_TOOLS=ON -DLLAMA_BUILD_SERVER=ON -DLLAMA_BUILD_UI=OFF \
  -DLLAMA_USE_PREBUILT_UI=OFF -DLLAMA_SUBPROCESS=OFF -DLLAMA_CONNECT=OFF -DLLAMA_OPENSSL=OFF \
  -DBUILD_SHARED_LIBS=OFF -DGGML_NATIVE=OFF -DGGML_CPU_ARM_ARCH="$CPU_ARCH" \
  -DGGML_BACKEND_DL=OFF -DGGML_OPENMP=OFF -DGGML_VULKAN=OFF "${BACKEND_FLAGS[@]}" \
  -DGGML_CPU_KLEIDIAI=OFF -DGGML_CPU_REPACK=OFF -DGGML_CCACHE=OFF
cmake --build "$OUT/build-arm64" --target llama-server llama-bench --parallel "${JOBS:-4}"
"$NDK_BIN/llvm-strip" -o "$OUT/$NAME" "$OUT/build-arm64/bin/llama-server"
python3 "$HERE/package.py" "$OUT" "$SRC" "$VERSION-1+acs1" "$COMMIT" "$BACKEND"
