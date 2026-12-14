#!/usr/bin/env bash
# Runs inside the amd64 Docker build container as root.
# Extracts the official Ubuntu base rootfs, installs php-cli + ca-certificates
# through an ubuntu-ports mirror, cleans it, and repacks it as the runtime pack.
set -euo pipefail

: "${ARCH:?ARCH is required (arm64 or armhf)}"
: "${BASE_TAR:?BASE_TAR is required}"
: "${ASSET_NAME:?ASSET_NAME is required}"
: "${OUT_DIR:=/out}"
: "${HOST_UID:=0}"
: "${HOST_GID:=0}"

WORK=/work
ROOTFS="$WORK/rootfs"
META_FILE="$OUT_DIR/.build-meta-$ARCH.env"

log() { printf '[build:%s] %s\n' "$ARCH" "$*"; }
die() { printf '[build:%s] ERROR: %s\n' "$ARCH" "$*" >&2; exit 1; }

case "$ARCH" in
  arm64)
    EXPECTED_UNAME=aarch64
    ;;
  armhf)
    EXPECTED_UNAME=armv7l
    ;;
  *)
    die "unsupported arch: $ARCH"
    ;;
esac

[ -f "$BASE_TAR" ] || die "base tarball not found: $BASE_TAR"

rm -rf "$WORK"
mkdir -p "$ROOTFS"

log "extracting $(basename "$BASE_TAR")"
tar -xzpf "$BASE_TAR" -C "$ROOTFS" --numeric-owner

[ -L "$ROOTFS/bin" ] || die "base rootfs /bin is not a symlink"
[ "$(readlink "$ROOTFS/bin")" = "usr/bin" ] || die "unexpected /bin target: $(readlink "$ROOTFS/bin")"

# Keep the base file for restoring before repack; DNS is only needed while building.
cp -a "$ROOTFS/etc/resolv.conf" "$WORK/resolv.conf.orig"
cp -L /etc/resolv.conf "$ROOTFS/etc/resolv.conf"
chown 0:0 "$ROOTFS/etc/resolv.conf"
chmod 0644 "$ROOTFS/etc/resolv.conf"

unmount_all() {
  if mountpoint -q "$ROOTFS/dev" 2>/dev/null; then
    umount -R "$ROOTFS/dev" || die "failed to unmount $ROOTFS/dev"
  fi
  if mountpoint -q "$ROOTFS/proc" 2>/dev/null; then
    umount "$ROOTFS/proc" || die "failed to unmount $ROOTFS/proc"
  fi
}
trap 'unmount_all >/dev/null 2>&1 || true' EXIT

mount -t proc proc "$ROOTFS/proc"
mount --rbind /dev "$ROOTFS/dev"

log "checking $ARCH emulation"
UNAME_OUT="$(chroot "$ROOTFS" /usr/bin/uname -m)"
log "uname -m: $UNAME_OUT"
[ "$UNAME_OUT" = "$EXPECTED_UNAME" ] || die "expected uname -m $EXPECTED_UNAME, got $UNAME_OUT"

chroot_run() {
  chroot "$ROOTFS" /usr/bin/env -i \
    PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    HOME=/root TERM=dumb LC_ALL=C DEBIAN_FRONTEND=noninteractive \
    "$@"
}

write_sources() {
  local mirror="${1%/}"
  cat > "$ROOTFS/etc/apt/sources.list.d/ubuntu.sources" <<EOF
Types: deb
URIs: $mirror
Suites: resolute resolute-updates resolute-backports
Components: main universe restricted multiverse
Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg

Types: deb
URIs: $mirror
Suites: resolute-security
Components: main universe restricted multiverse
Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg
EOF
}

DEFAULT_MIRRORS=(
  "http://mirrors.tuna.tsinghua.edu.cn/ubuntu-ports"
  "http://mirrors.aliyun.com/ubuntu-ports"
  "http://repo.huaweicloud.com/ubuntu-ports"
  "http://mirrors.ustc.edu.cn/ubuntu-ports"
  "http://ports.ubuntu.com/ubuntu-ports"
)
if [ -n "${APT_MIRRORS:-}" ]; then
  read -r -a MIRRORS <<< "$APT_MIRRORS"
else
  MIRRORS=("${DEFAULT_MIRRORS[@]}")
fi

SELECTED_MIRROR=""
for mirror in "${MIRRORS[@]}"; do
  mirror="${mirror%/}"
  write_sources "$mirror"
  log "trying apt mirror $mirror"
  if chroot_run apt-get update \
      -o Acquire::Retries=1 -o Acquire::http::Timeout=20 >"$WORK/apt-update.log" 2>&1; then
    SELECTED_MIRROR="$mirror"
    break
  fi
  log "mirror failed: $(tail -n 3 "$WORK/apt-update.log" | tr '\n' ' ')"
  find "$ROOTFS/var/lib/apt/lists" -mindepth 1 -type f -delete 2>/dev/null || true
done
if [ -z "$SELECTED_MIRROR" ]; then
  cat "$WORK/apt-update.log" >&2 || true
  die "apt-get update failed on all mirrors"
fi
log "apt mirror: $SELECTED_MIRROR"

log "installing php-cli + ca-certificates"
chroot_run apt-get install -y --no-install-recommends \
  -o Acquire::Retries=3 \
  php-cli ca-certificates || die "apt-get install failed"

chroot_run test -e /usr/bin/php || die "/usr/bin/php missing after install"
chroot_run test -x /usr/bin/php || die "/usr/bin/php is not executable"
PHP_VERSION="$(chroot_run php -r 'echo PHP_VERSION;')"
[ -n "$PHP_VERSION" ] || die "unable to read PHP version"
PHP_CLI_PKG_VERSION="$(chroot_run dpkg-query -W -f='${Version}' php-cli)"
[ -n "$PHP_CLI_PKG_VERSION" ] || die "unable to read php-cli package version"
PHP_V_OUTPUT="$(chroot_run php -v)"
log "php -v: $(printf '%s\n' "$PHP_V_OUTPUT" | sed -n '1p')"

[ -f "$ROOTFS/var/lib/dpkg/status" ] || die "dpkg status missing"
[ -n "$(find "$ROOTFS/usr/share/doc" -name copyright -print -quit)" ] ||
  die "package copyright files missing"

unmount_all
trap - EXIT
[ -z "$(find "$ROOTFS/dev" -mindepth 1 -print -quit)" ] || die "$ROOTFS/dev is not empty after unmount"
[ -z "$(find "$ROOTFS/proc" -mindepth 1 -print -quit)" ] || die "$ROOTFS/proc is not empty after unmount"

# Restore the base file (empty regular file) so no host DNS config leaks into the pack.
rm -f "$ROOTFS/etc/resolv.conf"
cp -a "$WORK/resolv.conf.orig" "$ROOTFS/etc/resolv.conf"

log "cleaning rootfs"
if [ -d "$ROOTFS/var/lib/apt/lists" ]; then
  find "$ROOTFS/var/lib/apt/lists" -mindepth 1 -type f -delete
  if [ -d "$ROOTFS/var/lib/apt/lists/partial" ]; then
    find "$ROOTFS/var/lib/apt/lists/partial" -mindepth 1 -delete
  fi
fi
if [ -d "$ROOTFS/var/cache/apt/archives" ]; then
  find "$ROOTFS/var/cache/apt/archives" -mindepth 1 -type f -delete
  if [ -d "$ROOTFS/var/cache/apt/archives/partial" ]; then
    find "$ROOTFS/var/cache/apt/archives/partial" -mindepth 1 -delete
  fi
fi
if [ -d "$ROOTFS/var/cache/apt" ]; then
  find "$ROOTFS/var/cache/apt" -maxdepth 1 -type f -name '*.bin' -delete
fi
for d in tmp var/tmp var/log run; do
  if [ -d "$ROOTFS/$d" ]; then
    find "$ROOTFS/$d" -mindepth 1 -delete
  fi
done
rm -f "$ROOTFS/etc/machine-id" "$ROOTFS/var/lib/dbus/machine-id" "$ROOTFS/root/.bash_history"

[ -L "$ROOTFS/bin" ] && [ "$(readlink "$ROOTFS/bin")" = "usr/bin" ] ||
  die "/bin symlink broken"
if [ ! -L "$ROOTFS/usr/bin/php" ] && [ ! -e "$ROOTFS/usr/bin/php" ]; then
  die "/usr/bin/php missing before pack"
fi
[ ! -e "$ROOTFS/etc/machine-id" ] || die "/etc/machine-id still present"
[ ! -s "$ROOTFS/etc/resolv.conf" ] || die "/etc/resolv.conf is not empty"
[ -f "$ROOTFS/var/lib/dpkg/status" ] || die "dpkg status missing before pack"
[ -n "$(find "$ROOTFS/usr/share/doc" -name copyright -print -quit)" ] ||
  die "package copyright files missing before pack"
grep -qF "URIs: $SELECTED_MIRROR" "$ROOTFS/etc/apt/sources.list.d/ubuntu.sources" ||
  die "apt sources do not reference selected mirror"

UBUNTU_VERSION="$(sed -n 's/^VERSION="\([^ ]*\).*/\1/p' "$ROOTFS/etc/os-release")"
UBUNTU_SERIES="$(sed -n 's/^VERSION_ID="\([^"]*\)".*/\1/p' "$ROOTFS/etc/os-release")"
UBUNTU_CODENAME="$(sed -n 's/^VERSION_CODENAME=//p' "$ROOTFS/etc/os-release")"
[ "$UBUNTU_VERSION" = "26.04.1" ] || die "unexpected Ubuntu version: $UBUNTU_VERSION"
[ "$UBUNTU_SERIES" = "26.04" ] || die "unexpected Ubuntu series: $UBUNTU_SERIES"
[ "$UBUNTU_CODENAME" = "resolute" ] || die "unexpected Ubuntu codename: $UBUNTU_CODENAME"

log "packing $ASSET_NAME"
TMP_ASSET="$WORK/$ASSET_NAME"
(
  cd "$ROOTFS"
  find . -mindepth 1 -maxdepth 1 -printf '%f\0' |
    LC_ALL=C sort -z |
    tar -C "$ROOTFS" --numeric-owner --sort=name -czf "$TMP_ASSET" --null -T -
)

tar -tzf "$TMP_ASSET" > "$WORK/archive-list.txt"
grep -qx 'usr/bin/php' "$WORK/archive-list.txt" || die "archive is missing usr/bin/php"
grep -qx 'bin' "$WORK/archive-list.txt" || die "archive is missing bin symlink entry"
grep -qx 'var/lib/dpkg/status' "$WORK/archive-list.txt" || die "archive is missing dpkg status"
if grep -qx 'etc/machine-id' "$WORK/archive-list.txt"; then
  die "archive still contains etc/machine-id"
fi

cp "$TMP_ASSET" "$OUT_DIR/$ASSET_NAME.tmp"
mv -f "$OUT_DIR/$ASSET_NAME.tmp" "$OUT_DIR/$ASSET_NAME"
chmod 0644 "$OUT_DIR/$ASSET_NAME"

{
  printf 'UBUNTU_VERSION=%s\n' "$UBUNTU_VERSION"
  printf 'UBUNTU_SERIES=%s\n' "$UBUNTU_SERIES"
  printf 'UBUNTU_CODENAME=%s\n' "$UBUNTU_CODENAME"
  printf 'PHP_VERSION=%s\n' "$PHP_VERSION"
  printf 'PHP_CLI_PACKAGE_VERSION=%s\n' "$PHP_CLI_PKG_VERSION"
  printf 'APT_MIRROR=%s\n' "$SELECTED_MIRROR"
  printf 'ARCH=%s\n' "$ARCH"
  printf 'ASSET_FILE=%s\n' "$ASSET_NAME"
} > "$META_FILE.tmp"
mv "$META_FILE.tmp" "$META_FILE"
chmod 0644 "$META_FILE"
chown "$HOST_UID:$HOST_GID" "$OUT_DIR/$ASSET_NAME" "$META_FILE" 2>/dev/null || true

log "done: $OUT_DIR/$ASSET_NAME"
