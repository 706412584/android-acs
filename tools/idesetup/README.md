# idesetup wrapper 源码与重编说明

`termux/application/src/main/assets/data/common/{arm64,arm}/idesetup` 不是手写 ELF，
而是用 [shc](https://github.com/neurobin/shc) 把 `idesetup.sh` 转成 C，再用 NDK clang
交叉编译出来的。入库的明文源就是本目录的 `idesetup.sh`。

## 它做什么

App 首次安装/引导时把对应架构的 `idesetup` 释放到 `files/temp/idesetup` 并执行，同时覆盖
`$PREFIX/bin/idesetup`（apt 包 androidide-tools 里的旧版参数不全，必须覆盖）。

脚本开头固定做两件事（不要在重编时丢掉）：

1. `export TERMUX_PKG_NO_MIRROR_SELECT=1`——禁止 `pkg` 的 select_mirror 把源改写成
   Termux 官方镜像（官方 deb 硬编码 `com.termux` 前缀，装进来会 Permission denied）。
2. 写 `$PREFIX/etc/apt/sources.list`。v7 起按以下顺序探测，第一个 `dists/stable/Release`
   可下载的源写进 sources.list：

   ```
   GitHub 直连  https://github.com/706412584/android-acs/raw/dev/apt
   gh-proxy     https://gh-proxy.com/https://github.com/706412584/android-acs/raw/dev/apt
   ghproxy.net  https://ghproxy.net/https://github.com/706412584/android-acs/raw/dev/apt
   Gitee        https://gitee.com/wu-yongchengsvip_admin/android-acs-mirror/raw/master/apt
   ```

   全不通回落 Gitee，并打印 `[apt] using <url>`，便于实机确认实际选中的源。

   > 现状：GitHub `android-acs` 仓库没有 `apt/` 目录，前两个 GitHub 源会 404；
   > 把 apt 目录推到 GitHub 后无需改脚本即可生效。

## 重编

要求：Linux/WSL + `shc` + `readelf` + Android NDK（API 28 工具链）。
**必须用 NDK clang**，宿主 `cc` 会产出 `EM_X86_64`。

```bash
NDK_BIN=/path/to/android-ndk/toolchains/llvm/prebuilt/linux-x86_64/bin \
  bash tools/idesetup/rebuild.sh
```

脚本会：

1. 去 CRLF、`bash -n` 语法检查；
2. `shc -r -U -f idesetup.sh` 生成 `idesetup.sh.x.c`；
3. 分别用 `aarch64-linux-android-clang` 和 `armv7a-linux-androideabi-clang -O2`
   编译，覆盖两个 asset；
4. 打印 ELF 头与 sha256。

验收硬指标：

| 架构 | ELF | e_machine |
| --- | --- | --- |
| arm64 | ELF64 | AArch64 (183) |
| arm | ELF32 | ARM (40) |

## 当前产物（v7）

构建后把 `sha256sum` 的结果更新到这里：

```
eca17411478d1bc516530b960f16d19fe78e4c1dd1004f11578181cc3fbe1d94  arm64/idesetup
acdae3f57e8d23992265e1c6978adaf5c9088bab562c88c266ae23f7d75cf201  arm/idesetup
```

构建环境：NDK r30（16248370），API 28 工具链；产物 ELF64 AArch64 / ELF32 ARM。
