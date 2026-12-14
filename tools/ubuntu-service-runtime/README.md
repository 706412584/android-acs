# Ubuntu 26.04.1 + PHP service runtime packs

Reproducible builder for the minimal Ubuntu 26.04.1 (`resolute`) + PHP rootfs
packs used by standalone Android apps running under proot.

Outputs:

- `ubuntu-service-php-26.04-arm64.tar.gz`
- `ubuntu-service-php-26.04-armhf.tar.gz`
- `runtime-manifest.json`

## Requirements

- Linux or WSL2 host with `bash`, `curl`, `tar`, `sha256sum`, `python3`, and a
  working Docker daemon (Linux containers, `docker info` succeeds).
- `binfmt_misc` entries enabled for the target architecture:
  `qemu-aarch64` for `arm64`, `qemu-arm` for `armhf`, with the qemu user
  emulator installed on the host. The build container runs
  `linux/amd64` (`ubuntu:26.04` by default) and chroots into the target rootfs;
  the host qemu binary is mounted into the container at the binfmt interpreter
  path.
- Outbound network from the host (for the Ubuntu base download) and from the
  Docker container (for `apt-get` against an `ubuntu-ports` mirror).

## Usage

```bash
# arm64, default output dir: tools/ubuntu-service-runtime/dist
bash tools/ubuntu-service-runtime/build-runtime.sh arm64

# explicit output dir (as used for the current build cache)
bash tools/ubuntu-service-runtime/build-runtime.sh arm64 /mnt/f/acs-build-cache/ubuntu-service-runtime
bash tools/ubuntu-service-runtime/build-runtime.sh armhf /mnt/f/acs-build-cache/ubuntu-service-runtime

# both architectures in one invocation
bash tools/ubuntu-service-runtime/build-runtime.sh all /mnt/f/acs-build-cache/ubuntu-service-runtime
```

The output directory is created if missing; relative paths are resolved
normally. Running one architecture at a time merges the architecture entry into
an existing `runtime-manifest.json` with the same `version`/`ubuntu`/`php`
values.

Environment overrides:

- `CACHE_DIR`: download cache directory (default: `<output-dir>/.cache`). The
  verified Ubuntu base tarball is cached there and reused on later runs.
- `RUNNER_IMAGE`: amd64 Docker image for the build container (default:
  `ubuntu:26.04`).
- `APT_MIRRORS`: space-separated `ubuntu-ports` mirror URLs tried in order.

## What the build does

1. Downloads the pinned official Ubuntu base tarball and verifies both sha256
   and byte size:

   | arch  | file | sha256 | size |
   |---|---|---|---|
   | arm64 | `ubuntu-base-26.04.1-base-arm64.tar.gz` | `5a1906794ced63a71a8119c3f211ef5f0bbe0a243001b4bbd41fdf80c5b219fd` | 35092106 |
   | armhf | `ubuntu-base-26.04.1-base-armhf.tar.gz` | `a40848e9c4ed72c22bdcb6a7bc9832e1ca8a30e5a3e2a0543dc56ed14e2e38b7` | 33351763 |

   Mirrors tried in order: tsinghua, aliyun, huaweicloud,
   `cdimage.ubuntu.com`. Requests use the tool-style User-Agent
   `AndroidCodeStudio/1.0 (Android; Linux container manager)` (tsinghua
   rejects browser UAs).
2. Inside the amd64 Docker container (`--privileged` so `/proc` and `/dev` can
   be mounted into the target rootfs), extracts the base rootfs with numeric
   ownership and checks the emulated `uname -m`.
3. Rewrites `/etc/apt/sources.list.d/ubuntu.sources` to a working
   `ubuntu-ports` mirror (`resolute`, `resolute-updates`, `resolute-backports`,
   `resolute-security`; `main universe restricted multiverse`) and tries
   mirrors in order until `apt-get update` succeeds. Defaults: tsinghua,
   aliyun, huaweicloud, ustc, `ports.ubuntu.com` (HTTP; apt package metadata is
   still verified with `ubuntu-archive-keyring`).
4. Runs `DEBIAN_FRONTEND=noninteractive apt-get install -y
   --no-install-recommends php-cli ca-certificates`.
5. Restores the base empty `/etc/resolv.conf`, removes apt lists/archives and
   caches, empties `/tmp`, `/var/tmp`, `/var/log`, `/run`, removes
   `/etc/machine-id` and `/var/lib/dbus/machine-id`. Keeps dpkg state
   (`/var/lib/dpkg`) and package copyright files (`/usr/share/doc`).
6. Repacks the rootfs as gzip tar with GNU tar (`--numeric-owner`,
   `--sort=name`, entries relative to rootfs without `./`, preserving
   symlinks, hardlinks, permissions and modes; `/bin` remains a symlink to
   `usr/bin`). The archive is checked to contain `usr/bin/php`,
   `var/lib/dpkg/status`, `bin`, and no `etc/machine-id`.
7. Computes size/sha256 on the host and merges `runtime-manifest.json`.

## Manifest

`runtime-manifest.json`:

```json
{
  "version": "ubuntu-service-runtime-v1",
  "ubuntu": "26.04.1",
  "php": "8.x.y",
  "assets": {
    "arm64": {
      "file": "ubuntu-service-php-26.04-arm64.tar.gz",
      "sha256": "<64 hex>",
      "size": 12345678
    },
    "armhf": {
      "file": "ubuntu-service-php-26.04-armhf.tar.gz",
      "sha256": "<64 hex>",
      "size": 12345678
    }
  }
}
```

`version` matches `UbuntuServiceRuntimePacks.TAG`; `ubuntu` is the point release
from `/etc/os-release` (`26.04.1`); `php` is `PHP_VERSION` reported by the
installed `php` binary.

## Verification

`verify-runtime.sh` re-extracts a produced pack inside the same Docker + qemu
setup and checks the archive layout, `/etc/os-release`, `bin` symlink,
`php -v`, and a brief `php -S 127.0.0.1:18080` request over loopback:

```bash
bash tools/ubuntu-service-runtime/verify-runtime.sh arm64 \
  /mnt/f/acs-build-cache/ubuntu-service-runtime/ubuntu-service-php-26.04-arm64.tar.gz
bash tools/ubuntu-service-runtime/verify-runtime.sh armhf \
  /mnt/f/acs-build-cache/ubuntu-service-runtime/ubuntu-service-php-26.04-armhf.tar.gz
```
