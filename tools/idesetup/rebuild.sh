#!/usr/bin/env bash
# 重编 idesetup wrapper（shc 编译明文脚本 + NDK clang 交叉编译）。
#
# 运行环境：Linux / WSL，需安装 shc、readelf，并准备 Android NDK 工具链。
# 不要把宿主 cc 编出来的产物入库——那会得到 EM_X86_64（见 audit checklist §8）。
#
# 用法：
#   NDK_BIN=/path/to/ndk/toolchains/llvm/prebuilt/linux-x86_64/bin ./rebuild.sh
#
# NDK_BIN 目录需同时包含：
#   aarch64-linux-android-clang
#   armv7a-linux-androideabi-clang
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
REPO=$(cd "$HERE/../.." && pwd)
ASSETS="$REPO/termux/application/src/main/assets/data/common"
: "${NDK_BIN:?请设置 NDK_BIN 指向 NDK 的 bin 目录}"

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

# 明文源可能带 CRLF；构建前统一成 LF 并做语法检查。
tr -d '\r' < "$HERE/idesetup.sh" > "$WORK/idesetup.sh"
bash -n "$WORK/idesetup.sh"

(
  cd "$WORK"
  rm -f idesetup.sh.x.c
  shc -r -U -f idesetup.sh
  test -f idesetup.sh.x.c
)

"$NDK_BIN/aarch64-linux-android-clang" -O2 -o "$ASSETS/arm64/idesetup" \
  "$WORK/idesetup.sh.x.c" -lm
"$NDK_BIN/armv7a-linux-androideabi-clang" -O2 -o "$ASSETS/arm/idesetup" \
  "$WORK/idesetup.sh.x.c" -lm

echo "== ELF 头校验（arm64: ELF64 + Machine AArch64；arm: ELF32 + Machine ARM） =="
readelf -h "$ASSETS/arm64/idesetup" | grep -E 'Class:|Machine:'
readelf -h "$ASSETS/arm/idesetup" | grep -E 'Class:|Machine:'
file "$ASSETS/arm64/idesetup" "$ASSETS/arm/idesetup"
sha256sum "$ASSETS/arm64/idesetup" "$ASSETS/arm/idesetup"
