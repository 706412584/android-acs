#!/usr/bin/env bash
# Verify a built Ubuntu + PHP runtime pack in the same qemu/chroot setup.
#
# Usage: verify-runtime.sh <arm64|armhf> <path-to-pack.tar.gz>
set -euo pipefail

MANUAL_ARCH="${1:-}"
PACK="${2:-}"
if [ -z "$MANUAL_ARCH" ] || [ -z "$PACK" ]; then
  echo "Usage: verify-runtime.sh <arm64|armhf> <path-to-pack.tar.gz>" >&2
  exit 2
fi
case "$MANUAL_ARCH" in
  arm64 | armhf) ;;
  *)
    echo "Usage: verify-runtime.sh <arm64|armhf> <path-to-pack.tar.gz>" >&2
    exit 2
    ;;
esac
[ -f "$PACK" ] || {
  echo "ERROR: pack not found: $PACK" >&2
  exit 1
}
PACK="$(cd "$(dirname "$PACK")" && pwd)/$(basename "$PACK")"
RUNNER_IMAGE="${RUNNER_IMAGE:-ubuntu:26.04}"

for cmd in docker tar sha256sum; do
  command -v "$cmd" >/dev/null 2>&1 || {
    echo "ERROR: required command not found: $cmd" >&2
    exit 1
  }
done

case "$MANUAL_ARCH" in
  arm64)
    BINFMT_NAME=qemu-aarch64
    FALLBACK_BINS=(/usr/bin/qemu-aarch64-static /usr/bin/qemu-aarch64)
    ;;
  armhf)
    BINFMT_NAME=qemu-arm
    FALLBACK_BINS=(/usr/bin/qemu-arm-static /usr/bin/qemu-arm)
    ;;
esac
BINFMT_FILE="/proc/sys/fs/binfmt_misc/$BINFMT_NAME"
[ -r "$BINFMT_FILE" ] || {
  echo "ERROR: missing binfmt_misc entry $BINFMT_FILE" >&2
  exit 1
}
QEMU_INTERP="$(awk '$1 == "interpreter" {print $2; exit}' "$BINFMT_FILE")"
[ -n "$QEMU_INTERP" ] || {
  echo "ERROR: no interpreter in $BINFMT_FILE" >&2
  exit 1
}
QEMU_HOST_BIN="$QEMU_INTERP"
if [ ! -x "$QEMU_HOST_BIN" ]; then
  for cand in "${FALLBACK_BINS[@]}"; do
    if [ -x "$cand" ]; then
      QEMU_HOST_BIN="$cand"
      break
    fi
  done
fi
[ -x "$QEMU_HOST_BIN" ] || {
  echo "ERROR: qemu user emulator for $MANUAL_ARCH not found" >&2
  exit 1
}

echo "== host archive checks"
LIST="$(tar -tzf "$PACK")"
grep -qx 'usr/bin/php' <<<"$LIST" || {
  echo "ERROR: archive does not contain usr/bin/php" >&2
  exit 1
}
grep -qx 'bin' <<<"$LIST" || {
  echo "ERROR: archive does not contain bin symlink entry" >&2
  exit 1
}
grep -qx 'var/lib/dpkg/status' <<<"$LIST" || {
  echo "ERROR: archive does not contain var/lib/dpkg/status" >&2
  exit 1
}
if grep -qx 'etc/machine-id' <<<"$LIST"; then
  echo "ERROR: archive still contains etc/machine-id" >&2
  exit 1
fi
echo "size=$(stat -c %s "$PACK") sha256=$(sha256sum "$PACK" | awk '{print $1}')"
echo "archive has usr/bin/php, bin, var/lib/dpkg/status; no etc/machine-id"

if ! docker image inspect "$RUNNER_IMAGE" >/dev/null 2>&1; then
  docker pull --platform linux/amd64 "$RUNNER_IMAGE"
fi

docker run --rm -i --privileged --platform linux/amd64 \
  -e "ARCH=$MANUAL_ARCH" \
  -v "$PACK:/pack.tar.gz:ro" \
  -v "$QEMU_HOST_BIN:$QEMU_INTERP:ro" \
  "$RUNNER_IMAGE" bash -s <<'CONTAINER_EOF'
set -euo pipefail
: "${ARCH:?}"
WORK=/work
ROOTFS="$WORK/rootfs"
rm -rf "$WORK"
mkdir -p "$ROOTFS"
tar -xzpf /pack.tar.gz -C "$ROOTFS" --numeric-owner

echo "== extracted checks"
[ -L "$ROOTFS/bin" ] || { echo "bin is not a symlink" >&2; exit 1; }
[ "$(readlink "$ROOTFS/bin")" = "usr/bin" ] || { echo "bin symlink target is not usr/bin" >&2; exit 1; }
if [ ! -L "$ROOTFS/usr/bin/php" ] && [ ! -e "$ROOTFS/usr/bin/php" ]; then
  echo "usr/bin/php missing" >&2
  exit 1
fi
[ ! -e "$ROOTFS/etc/machine-id" ] || { echo "etc/machine-id present" >&2; exit 1; }
[ -f "$ROOTFS/var/lib/dpkg/status" ] || { echo "dpkg status missing" >&2; exit 1; }
[ -n "$(find "$ROOTFS/usr/share/doc" -name copyright -print -quit)" ] || {
  echo "copyright files missing" >&2
  exit 1
}
echo "bin -> $(readlink "$ROOTFS/bin"); usr/bin/php present; machine-id absent; dpkg status + copyright present"

mount -t proc proc "$ROOTFS/proc"
mount --rbind /dev "$ROOTFS/dev"

echo "== /etc/os-release"
cat "$ROOTFS/etc/os-release"
echo "== uname -m"
chroot "$ROOTFS" /usr/bin/uname -m
echo "== php -v"
chroot "$ROOTFS" /usr/bin/php -v
echo "== php -S 127.0.0.1:18080 test"
printf '<?php echo "php-server-ok";\n' > "$ROOTFS/tmp/index.php"
chroot "$ROOTFS" /usr/bin/php -S 127.0.0.1:18080 -t /tmp >"$WORK/php-server.log" 2>&1 &
PHP_PID=$!
trap 'kill "$PHP_PID" 2>/dev/null || true' EXIT
READY=0
for _ in $(seq 1 50); do
  if bash -c 'exec 3<>/dev/tcp/127.0.0.1/18080' 2>/dev/null; then
    READY=1
    break
  fi
  sleep 0.2
done
if [ "$READY" != 1 ]; then
  cat "$WORK/php-server.log" || true
  echo "php -S did not start listening" >&2
  exit 1
fi
RESPONSE="$(bash -c 'exec 3<>/dev/tcp/127.0.0.1/18080; printf "GET /index.php HTTP/1.0\r\nHost: localhost\r\n\r\n" >&3; timeout 3 cat <&3' 2>/dev/null || true)"
printf '%s\n' "$RESPONSE"
[[ "$RESPONSE" == *php-server-ok* ]] || {
  echo "php -S response did not contain php-server-ok" >&2
  cat "$WORK/php-server.log" || true
  exit 1
}
kill "$PHP_PID" 2>/dev/null || true
wait "$PHP_PID" 2>/dev/null || true
trap - EXIT
cat "$WORK/php-server.log"
echo "== verify OK ($ARCH)"
CONTAINER_EOF
