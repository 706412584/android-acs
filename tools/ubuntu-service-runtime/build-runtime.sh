#!/usr/bin/env bash
# Build minimal Ubuntu 26.04.1 + PHP runtime packs for standalone Android apps (proot).
#
# Usage: build-runtime.sh <arm64|armhf|all> [output-dir]
# Output dir defaults to <script dir>/dist.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MANIFEST_VERSION="ubuntu-service-runtime-v1"
USER_AGENT="AndroidCodeStudio/1.0 (Android; Linux container manager)"
RUNNER_IMAGE="${RUNNER_IMAGE:-ubuntu:26.04}"

usage() {
  cat <<'EOF'
Usage: build-runtime.sh <arm64|armhf|all> [output-dir]

Builds:
  ubuntu-service-php-26.04-<arch>.tar.gz
  runtime-manifest.json

output-dir defaults to <script dir>/dist.

Environment overrides:
  RUNNER_IMAGE  amd64 Docker image used as build container (default: ubuntu:26.04)
  CACHE_DIR     download cache directory (default: <output-dir>/.cache)
  APT_MIRRORS   space-separated ubuntu-ports mirror URLs tried in order
EOF
}

die() {
  printf 'ERROR: %s\n' "$*" >&2
  exit 1
}

[ "$#" -ge 1 ] && [ "$#" -le 2 ] || {
  usage
  exit 2
}

ARCH_ARG="$1"
case "$ARCH_ARG" in
  arm64 | armhf | all) ;;
  *)
    usage
    exit 2
    ;;
esac

OUT_ARG="${2:-$SCRIPT_DIR/dist}"
mkdir -p "$OUT_ARG"
OUT_DIR="$(cd "$OUT_ARG" && pwd)"
CACHE_DIR="${CACHE_DIR:-$OUT_DIR/.cache}"
mkdir -p "$CACHE_DIR"
CACHE_DIR="$(cd "$CACHE_DIR" && pwd)"

for cmd in docker curl sha256sum tar python3; do
  command -v "$cmd" >/dev/null 2>&1 || die "required command not found: $cmd"
done
docker info >/dev/null 2>&1 || die "Docker daemon is not available"
[ -f "$SCRIPT_DIR/build-rootfs-in-container.sh" ] ||
  die "missing helper: $SCRIPT_DIR/build-rootfs-in-container.sh"

base_file_for() {
  case "$1" in
    arm64) printf '%s\n' "ubuntu-base-26.04.1-base-arm64.tar.gz" ;;
    armhf) printf '%s\n' "ubuntu-base-26.04.1-base-armhf.tar.gz" ;;
  esac
}

base_sha_for() {
  case "$1" in
    arm64) printf '%s\n' "5a1906794ced63a71a8119c3f211ef5f0bbe0a243001b4bbd41fdf80c5b219fd" ;;
    armhf) printf '%s\n' "a40848e9c4ed72c22bdcb6a7bc9832e1ca8a30e5a3e2a0543dc56ed14e2e38b7" ;;
  esac
}

base_size_for() {
  case "$1" in
    arm64) printf '%s\n' "35092106" ;;
    armhf) printf '%s\n' "33351763" ;;
  esac
}

asset_for() {
  printf 'ubuntu-service-php-26.04-%s.tar.gz\n' "$1"
}

download_base() {
  local arch="$1"
  local file sha want_size cache_path url actual actual_size
  file="$(base_file_for "$arch")"
  sha="$(base_sha_for "$arch")"
  want_size="$(base_size_for "$arch")"
  cache_path="$CACHE_DIR/$file"

  if [ -f "$cache_path" ]; then
    actual="$(sha256sum "$cache_path" | awk '{print $1}')"
    actual_size="$(stat -c %s "$cache_path")"
    if [ "$actual" = "$sha" ] && [ "$actual_size" = "$want_size" ]; then
      printf '[download:%s] using cached %s\n' "$arch" "$file"
      return 0
    fi
    printf '[download:%s] cached %s failed verification; re-downloading\n' "$arch" "$file" >&2
    rm -f "$cache_path"
  fi

  local urls=(
    "https://mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage/ubuntu-base/releases/26.04/release/$file"
    "https://mirrors.aliyun.com/ubuntu-cdimage/ubuntu-base/releases/26.04/release/$file"
    "https://repo.huaweicloud.com/ubuntu-cdimage/ubuntu-base/releases/26.04/release/$file"
    "https://cdimage.ubuntu.com/ubuntu-base/releases/26.04/release/$file"
  )
  for url in "${urls[@]}"; do
    printf '[download:%s] %s\n' "$arch" "$url"
    rm -f "$cache_path.part"
    if ! curl -fL --connect-timeout 20 --retry 2 --retry-delay 2 \
        -A "$USER_AGENT" -o "$cache_path.part" "$url"; then
      printf '[download:%s] request failed, trying next mirror\n' "$arch" >&2
      rm -f "$cache_path.part"
      continue
    fi
    actual="$(sha256sum "$cache_path.part" | awk '{print $1}')"
    actual_size="$(stat -c %s "$cache_path.part")"
    if [ "$actual" = "$sha" ] && [ "$actual_size" = "$want_size" ]; then
      mv "$cache_path.part" "$cache_path"
      return 0
    fi
    printf '[download:%s] verification failed (size=%s sha256=%s), trying next mirror\n' \
      "$arch" "$actual_size" "$actual" >&2
    rm -f "$cache_path.part"
  done
  die "failed to download verified $file"
}

qemu_info_for() {
  local arch="$1"
  local binfmt_name binfmt_file interp host_bin
  case "$arch" in
    arm64) binfmt_name="qemu-aarch64" ;;
    armhf) binfmt_name="qemu-arm" ;;
    *) die "unsupported arch: $arch" ;;
  esac
  binfmt_file="/proc/sys/fs/binfmt_misc/$binfmt_name"
  [ -r "$binfmt_file" ] ||
    die "missing binfmt_misc entry $binfmt_file (install qemu-user-static / register binfmt)"
  grep -qx 'enabled' "$binfmt_file" ||
    die "binfmt_misc entry $binfmt_file is not enabled"
  interp="$(awk '$1 == "interpreter" {print $2; exit}' "$binfmt_file")"
  [ -n "$interp" ] || die "no interpreter in $binfmt_file"
  host_bin="$interp"
  if [ ! -x "$host_bin" ]; then
    case "$arch" in
      arm64)
        for cand in /usr/bin/qemu-aarch64-static /usr/bin/qemu-aarch64; do
          if [ -x "$cand" ]; then host_bin="$cand"; break; fi
        done
        ;;
      armhf)
        for cand in /usr/bin/qemu-arm-static /usr/bin/qemu-arm; do
          if [ -x "$cand" ]; then host_bin="$cand"; break; fi
        done
        ;;
    esac
  fi
  [ -x "$host_bin" ] || die "qemu user emulator for $arch not found (interpreter: $interp)"
  printf '%s %s\n' "$host_bin" "$interp"
}

ensure_runner_image() {
  if ! docker image inspect "$RUNNER_IMAGE" >/dev/null 2>&1; then
    printf '[docker] pulling %s (linux/amd64)\n' "$RUNNER_IMAGE"
    docker pull --platform linux/amd64 "$RUNNER_IMAGE"
  fi
}

meta_value() {
  local file="$1" key="$2" value
  value="$(sed -n "s/^${key}=//p" "$file" | head -n 1)"
  [ -n "$value" ] || die "missing $key in $file"
  printf '%s' "$value"
}

update_manifest() {
  local arch="$1" asset="$2" size="$3" sha="$4" ubuntu="$5" php="$6"
  local manifest="$OUT_DIR/runtime-manifest.json"
  python3 - "$manifest" "$arch" "$asset" "$size" "$sha" \
    "$MANIFEST_VERSION" "$ubuntu" "$php" <<'PY'
import json
import os
import sys

(manifest_path, arch, asset, size, sha, version, ubuntu, php) = sys.argv[1:9]
manifest = None
if os.path.exists(manifest_path):
    try:
        with open(manifest_path, encoding="utf-8") as f:
            manifest = json.load(f)
    except Exception as exc:
        print(f"[manifest] ignoring unreadable existing manifest: {exc}", file=sys.stderr)

if (
    not isinstance(manifest, dict)
    or manifest.get("version") != version
    or manifest.get("ubuntu") != ubuntu
    or manifest.get("php") != php
):
    if isinstance(manifest, dict) and manifest.get("assets"):
        print(
            "[manifest] existing manifest has different version/ubuntu/php; "
            "starting a fresh asset list",
            file=sys.stderr,
        )
    manifest = {"version": version, "ubuntu": ubuntu, "php": php, "assets": {}}

assets = manifest.get("assets")
if not isinstance(assets, dict):
    assets = {}
assets[arch] = {"file": asset, "sha256": sha, "size": int(size)}

ordered = {}
for key in ("arm64", "armhf"):
    if key in assets:
        ordered[key] = assets[key]
for key, value in assets.items():
    if key not in ordered:
        ordered[key] = value

out = {
    "version": version,
    "ubuntu": ubuntu,
    "php": php,
    "assets": ordered,
}
tmp_path = manifest_path + ".tmp"
with open(tmp_path, "w", encoding="utf-8", newline="\n") as f:
    json.dump(out, f, ensure_ascii=False, indent=2)
    f.write("\n")
os.replace(tmp_path, manifest_path)
print(f"[manifest] wrote {manifest_path} ({arch}: {size} bytes, sha256 {sha})")
PY
}

build_arch() {
  local arch="$1"
  local base_file asset meta qemu_line qemu_host_bin qemu_interp
  local asset_path meta_file size sha ubuntu_version php_version
  base_file="$(base_file_for "$arch")"
  asset="$(asset_for "$arch")"
  meta_file="$OUT_DIR/.build-meta-$arch.env"

  download_base "$arch"
  qemu_line="$(qemu_info_for "$arch")"
  qemu_host_bin="${qemu_line%% *}"
  qemu_interp="${qemu_line#* }"
  ensure_runner_image

  printf '[run:%s] building with %s\n' "$arch" "$RUNNER_IMAGE"
  rm -f "$meta_file"
  docker run --rm --privileged --platform linux/amd64 \
    -e "ARCH=$arch" \
    -e "BASE_TAR=/cache/$base_file" \
    -e "ASSET_NAME=$asset" \
    -e "OUT_DIR=/out" \
    -e "HOST_UID=$(id -u)" \
    -e "HOST_GID=$(id -g)" \
    -e "APT_MIRRORS=${APT_MIRRORS:-}" \
    -v "$CACHE_DIR:/cache:ro" \
    -v "$OUT_DIR:/out" \
    -v "$qemu_host_bin:$qemu_interp:ro" \
    -v "$SCRIPT_DIR/build-rootfs-in-container.sh:/build-rootfs-in-container.sh:ro" \
    "$RUNNER_IMAGE" bash /build-rootfs-in-container.sh

  asset_path="$OUT_DIR/$asset"
  [ -s "$asset_path" ] || die "build did not produce $asset_path"
  [ -f "$meta_file" ] || die "build did not produce $meta_file"
  size="$(stat -c %s "$asset_path")"
  [ "$size" -gt 0 ] || die "empty asset: $asset_path"
  sha="$(sha256sum "$asset_path" | awk '{print $1}')"
  ubuntu_version="$(meta_value "$meta_file" UBUNTU_VERSION)"
  php_version="$(meta_value "$meta_file" PHP_VERSION)"
  update_manifest "$arch" "$asset" "$size" "$sha" "$ubuntu_version" "$php_version"
  rm -f "$meta_file"
  printf '[done:%s] %s (%s bytes, sha256 %s)\n' "$arch" "$asset_path" "$size" "$sha"
}

case "$ARCH_ARG" in
  all)
    build_arch arm64
    build_arch armhf
    ;;
  *)
    build_arch "$ARCH_ARG"
    ;;
esac
