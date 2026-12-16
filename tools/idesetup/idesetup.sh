#!/data/data/dev.acs.ide/files/usr/bin/bash

# ACS: pin prefix-local apt source; disable pkg auto mirror selection.
# (Termux official mirrors ship debs with hardcoded com.termux paths.)
export TERMUX_PKG_NO_MIRROR_SELECT=1

# ACS: 三源探测，顺序与 MirrorSources.kt 一致：
#   GitHub 直连 -> GitHub 转发域名（gh-proxy.com / ghproxy.net） -> Gitee。
# 每个源只拉几 KB 的 dists/stable/Release 做可达性检查（curl 在 bootstrap 里自带）；
# 全都不通时回落 Gitee，保证行为不比原来的单源版本差。
# 注意：GitHub 侧目前没有托管 apt/ 目录（raw 返回 404），直连与转发站会快速失败后落到 Gitee；
# 一旦把 apt/ 推到 GitHub dev 分支，这段代码无需再改。
acs_apt_direct="https://github.com/706412584/android-acs/raw/dev/apt"
acs_apt_gitee="https://gitee.com/wu-yongchengsvip_admin/android-acs-mirror/raw/master/apt"
acs_apt_base=""
for acs_apt_candidate in \
  "$acs_apt_direct" \
  "https://gh-proxy.com/$acs_apt_direct" \
  "https://ghproxy.net/$acs_apt_direct" \
  "$acs_apt_gitee"
do
  echo "[apt] probing $acs_apt_candidate"
  if curl -fsSL -m 8 -o /dev/null "$acs_apt_candidate/dists/stable/Release" 2>/dev/null; then
    acs_apt_base="$acs_apt_candidate"
    break
  fi
done
if [ -z "$acs_apt_base" ]; then
  acs_apt_base="$acs_apt_gitee"
fi
echo "[apt] using $acs_apt_base"
printf 'deb [trusted=yes] %s stable main\n' "$acs_apt_base" > "${PREFIX:-/data/data/dev.acs.ide/files/usr}/etc/apt/sources.list"

# Modified by Mohammed-baqer-null @ https://github.com/Mohammed-baqer-null
# ++ ndk support 


Color_Off='\033[0m'
Red='\033[0;31m'
Green='\033[0;32m'
Blue='\033[0;34m'
Orange="\e[38;5;208m"

yes='^[Yy][Ee]?[Ss]?$'

# Defualt values
arch=$(uname -m)
install_dir=$HOME
sdkver_org=34.0.4
with_cmdline=true
assume_yes=false
manifest="https://raw.githubusercontent.com/AndroidIDE-Rv2Official/androidide-rv2-tools/main/manifest.json"
pkgm="pkg"
pkg_curl="libcurl"
pkgs="jq tar wget"
jdk_version="17"
ndk_version="0"
ndk=false


# echo "This IDE SETUP FOR armeabi-v7a is hd=[$ndk_version] | from args=[$1, $2, $3]"

if apt update -y; then
    apt --fix-broken install -y
fi

npr() {
    local TAG="$Green[ NDK SETUP ]$Color_Off"
    echo -e "$TAG $1"
}

this_abort() {
    local TAG="$Red[ ERROR ]$Color_Off"
    echo -e "$TAG $1"
    exit 1
}

grep_prop() {
  local REGEX="s/^$1=//p"
  shift
  local FILES=$@
  [ -z "$FILES" ] && FILES='/system/build.prop'
  cat $FILES 2>/dev/null | dos2unix | sed -n "$REGEX" | head -n 1
}

grep_get_prop() {
  local result=$(grep_prop $@)
  if [ -z "$result" ]; then
    # Fallback to getprop
    getprop "$1"
  else
    echo $result
  fi
}

api_level_arch_detect() {
  API=$(grep_get_prop ro.build.version.sdk)
  ABI=$(grep_get_prop ro.product.cpu.abi)
  if [ "$ABI" = "arm64-v8a" ]; then
    ARCH=arm64
    ABI32=armeabi-v7a
    IS64BIT=true
  elif [ "$ABI" = "x86_64" ]; then
    ARCH=x64
    ABI32=x86
    IS64BIT=true
  elif [ "$ABI" = "armeabi-v7a" ]; then
    ARCH=arm
    ABI32=armeabi-v7a
    IS64BIT=false
  elif [ "$ABI" = "x86" ]; then
    ARCH=x86
    ABI32=x86
    IS64BIT=false
  elif [ "$ABI" = "riscv64" ]; then
    ARCH=riscv64
    ABI32=riscv32
    IS64BIT=true
  fi
}
    
ensure_ndk() {
    local ndkVersion="$ndk_version"
    if [ -f "$HOME/android-sdk/ndk/$ndkVersion/ndk-build" ]; then
        return 0
    fi
    return 1
}

setup_ndk_extractor() {
    api_level_arch_detect
    
    if [[ "$ndk_version" != "0" ]]; then
        NDK_MANIFEST_FILE_URL="https://raw.githubusercontent.com/AndroidCSOfficial/acs-build-system/refs/heads/main/acs-manifest.json"
        PACKAGE_ID="android-native-kit"
            
        NDK_FILENAME=$(acs -r $NDK_MANIFEST_FILE_URL -a "$ABI" -i "$PACKAGE_ID" -v "$ndk_version" -f filename)
        NDK_OUTPUTDIR="$HOME/acs/$NDK_FILENAME"
        NDK_VERSION=$(acs -r $NDK_MANIFEST_FILE_URL -a "$ABI" -i "$PACKAGE_ID" -v "$ndk_version" -f version)   
        NDK_CHECKSUM=$(acs -r $NDK_MANIFEST_FILE_URL -a "$ABI" -i "$PACKAGE_ID" -v "$ndk_version" -f sha256)
        
        echo
        npr "- Native Development Kit Manager - "
        npr "\t - Device abi: $ABI"
        npr "\t - Artifact name: $NDK_FILENAME"
        npr "\t - NDK version: $NDK_VERSION"
        npr "\t - NDK sha256sum: ${NDK_CHECKSUM:0:8}..."
        echo
        npr "Downloading $NDK_FILENAME..."
    
        # First of all put it in home for verification
        OUTPUT_BIN="$PREFIX/bin/ndk_extractor"
        
        # Run the acs system for downloading the native kit
        if ! acs -r $NDK_MANIFEST_FILE_URL -a "$ABI" -i "$PACKAGE_ID" -v "$ndk_version" --download; then
            this_abort "Failed to download Native Development Kit, Version: $NDK_VERSION ! Please try again..."
        fi
        
        # Rename the native kit bundle
        mv "$NDK_OUTPUTDIR" "$OUTPUT_BIN" || this_abort "Something went wrong while renaming $NDK_FILENAME"
        
        npr "Setting up token chain..."
        if chmod +x $OUTPUT_BIN; then
            npr "Splendid. every operation succeeded"
        fi
    else
        npr "NDK Installation skipped."
    fi

}

ndk_extractor() {
    local _arch="$1"
    local _token="795203ab38cefaa8663642d85fdb22bb8c7fc0e10d079da3209adec3ce39e0e3"
    local _dest="$HOME/android-sdk/ndk"
    [ ! -d "$_dest" ] && mkdir -p "$_dest"
    if $PREFIX/bin/ndk_extractor --extract "$_token" "$_arch" "$_dest" --decompress; then
        return 0
    fi
    return 1
}

setup_ndk() {

    npr "Running environmental check..."
    [ ! -f $PREFIX/bin/ndk_extractor ] && setup_ndk_extractor
    local ndkUrl="https://github.com/Mohammed-Baqer-null/AndroidIDE-Rv2-ndk/releases/download/v27.1.12297006/android-ndk-r27b-aarch64.zip"
    local ndkVersion="28.2.13676358"
    local not_supported=("x86" "riscv64")
    local ndk_file_structure=""
    api_level_arch_detect
    
if [[ "$ndk_version" != "0" ]]; then
    npr "Checking device architecture..."
    for isSupportedArch in ${not_supported[@]}; do
        if [[ "$ARCH" == "$isSupportedArch" ]]; then
            this_abort "Unsupported architecture $ARCH ! ❌"
        fi
    done
    npr "Device architecture: $ARCH ✅"
    if ! ensure_ndk; then
        if ndk_extractor $ARCH; then
            npr "Successfully extracted"
            npr "Applying ndk patches..."
            if echo '#!/bin/sh
DIR=$(cd "$(dirname "$0")" && pwd)
/data/data/dev.acs.ide/files/usr/bin/bash "$DIR/build/ndk-build" "$@"' > "$HOME/android-sdk/ndk/$ndkVersion/ndk-build"; then
        npr "Successfully applied 2 patches"
        fi
        else
            this_abort "Failed to extract NDK"
        fi
    else
        npr "NDK:$ndk_version Already installed! SETUP Skipped"
    fi
fi
}

print_info() {
  # shellcheck disable=SC2059
  printf "${Blue}$1$Color_Off\n"
}

print_err() {
  # shellcheck disable=SC2059
  printf "${Red}$1$Color_Off\n"
}

print_warn() {
  # shellcheck disable=SC2059
  printf "${Orange}$1$Color_Off\n"
}

print_success() {
  # shellcheck disable=SC2059
  printf "${Green}$1$Color_Off\n"
}

is_yes() {

  msg=$1

  printf "%s ([y]es/[n]o): " "$msg"

  if [ "$assume_yes" == "true" ]; then
    ans="y"
    echo $ans
  else
    read -r ans
  fi

  if [[ "$ans" =~ $yes ]]; then
    return 0
  fi

  return 1
}

check_arg_value() {
  option_name="$1"
  arg_value="$2"
  if [[ -z "$arg_value" ]]; then
    print_err "No value provided for $option_name!" >&2
    exit 1
  fi
}

check_command_exists() {
  if command -v "$1" &>/dev/null; then
    return
  else
    print_err "Command '$1' not found!"
    exit 1
  fi
}

# shellcheck disable=SC2068
install_packages() {
  if [ "$assume_yes" == "true" ]; then
    $pkgm install $@ -y
  else
    $pkgm install $@
  fi
}

print_help() {
  echo "AndroidIDE build tools installer"
  echo "This script helps you easily install build tools in AndroidIDE."
  echo ""
  echo "Usage:"
  echo "${0} -s 34.0.4 -c -j 17"
  echo "This will install Android SDK 34.0.4 with command line tools and JDK 17."
  echo ""
  echo "Options :"
  echo "-i   Set the installation directory. Defaults to \$HOME."
  echo "-s   Android SDK version to download."
  echo "-c   Download Android SDK with command line tools."
  echo "-m   Manifest file URL. Defaults to 'manifest.json' in 'androidide-tools' GitHub repository."
  echo "-j   OpenJDK version to install. Values can be '17' or '21'"
  echo "-g   Install package: 'git'."
  echo "-o   Install package: 'git'."
  echo "-y   Assume \"yes\" as answer to all prompts and run non-interactively."
  echo ""
  echo "For testing purposes:"
  echo "-a   CPU architecture. Extracted using 'uname -m' by default."
  echo "-p   Package manager. Defaults to 'pkg'."
  echo "-l   Name of curl package that will be installed before starting installation process. Defaults to 'libcurl'."
  echo ""
  echo "-h   Prints this message."
}

# 可靠下载：失败重试 + wget 兜底。
#
# 背景（实机首装失败）：原实现直接 `curl -L -o dest url` 且不检查退出码——
# VPN 切换/网络抖动时 curl 56 (Recv failure: Connection reset by peer) 只会在
# 终端留下一行红字，随后仍打印「已下载」，最后在文件不存在处 exit 1。
# 这里每次尝试都检查退出码与非空文件；保留 `.part` 以支持断点续传，
# 续传失败时再尝试一次从零下载，最后用 wget -c 兜底。
fetch_file() {
  # 全部用 local：调用方（如 JDK 分段循环）也有同名变量，
  # 不加 local 会被这里覆盖，导致 cat 拼出 ".part.00.part" 的无效路径。
  local url=$1
  local dest=$2
  local part="$dest.part"
  local attempts=4
  local i=1
  while [ "$i" -le "$attempts" ]; do
    print_info "Downloading (attempt $i/$attempts): $url"
    # 1) 断点续传（跨 VPN 切换保留已下载部分）
    if curl -fL --http1.1 --connect-timeout 20 --retry 2 --retry-delay 2 \
        --retry-connrefused --retry-all-errors -C - -o "$part" "$url"; then
      if [ -s "$part" ]; then
        mv -f "$part" "$dest"
        return 0
      fi
    fi
    # 2) 续传失败（服务器不支持 Range 等）：清掉半成品后从零重下
    rm -f "$part"
    if curl -fL --http1.1 --connect-timeout 20 --retry 2 --retry-delay 2 \
        --retry-connrefused --retry-all-errors -o "$part" "$url"; then
      if [ -s "$part" ]; then
        mv -f "$part" "$dest"
        return 0
      fi
    fi
    # 3) wget 兜底（bootstrap 已预装 wget）
    if command -v wget >/dev/null 2>&1 && wget -c -O "$part" "$url"; then
      if [ -s "$part" ]; then
        mv -f "$part" "$dest"
        return 0
      fi
    fi
    rm -f "$part"
    i=$((i + 1))
    [ "$i" -le "$attempts" ] && sleep $((i * 3))
  done
  return 1
}

download_and_extract() {
  # Display name to use in print messages
  name=$1

  # URL to download from
  url=$2

  # Directory in which the downloaded archive will be extracted
  dir=$3

  # Destination path for downloading the file
  dest=$4
  
  if [ $# -ge 5 ]; then
    extract_with=$5
  else
    extract_with="xz"
  fi

  if [ ! -d "$dir" ]; then
    mkdir -p "$dir"
  fi

  cd "$dir"

  do_download=true
  # 旧版脚本 curl 失败也会留下 0 字节文件；空文件不能当作「已下载」跳过。
  if [ -f "$dest" ] && [ ! -s "$dest" ]; then
    print_warn "Removing empty file ${dest} from a previous failed attempt."
    rm -f "$dest"
  fi
  if [ -f "$dest" ]; then
    name=$(basename "$dest")
    print_info "File ${name} already exists."
    if is_yes "Do you want to skip the download process?"; then
      do_download=false
    fi
    echo ""
  fi

  if [ "$do_download" = "true" ]; then
    print_info "Downloading $name..."
    if ! fetch_file "$url" "$dest"; then
      print_err "Failed to download $name after retries. Reconnect the network/VPN and run the installer again."
      exit 1
    fi
    print_success "$name has been downloaded."
    echo ""
  fi

  if [ ! -f "$dest" ]; then
    print_err "The downloaded file $name does not exist. Cannot proceed..."
    exit 1
  fi

  # Extract the downloaded archive
  if [[ "$extract_with" == "xz" ]]; then
    print_info "Extracting downloaded archive with xz..."
    if ! tar xvJf "$dest"; then
      print_err "Failed to extract $name (archive may be incomplete). Removed the archive; rerun to download again."
      rm -f "$dest"
      exit 1
    fi
    print_info "Extracted successfully"
  else
    print_info "Extracting downloaded archive with unzip..."
    if ! unzip "$dest"; then
      print_err "Failed to extract $name (archive may be incomplete). Removed the archive; rerun to download again."
      rm -f "$dest"
      exit 1
    fi
    print_info "Extracted successfully"
  fi
  echo ""

  # Delete the downloaded file
  rm -vf "$dest"

  # cd into the previous working directory
  cd -
}

download_comp() {
  nm=$1
  jq_query=$2
  mdir=$3
  dname=$4

  # Extract the Android SDK URL
  print_info "Extracting URL for $nm from manifest..."
  url=$(jq -r "${jq_query}" "$downloaded_manifest")
  if [ -z "$url" ] || [ "$url" = "null" ]; then
    print_err "Manifest has no download URL for $nm ($jq_query). Check the manifest or network."
    exit 1
  fi
  print_success "Found URL: $url"
  echo ""

  # Download and extract the Android SDK build tools
  download_and_extract "$nm" "$url" "$mdir" "$mdir/$dname.tar.xz" "xz"
}

# setup_ndk
# setup_ndk_extractor
# exit 0
## NOTE!
## When adding more installation configuration arguments,
# add them in com.itsaky.andridide.models.IdeSetupArgument as well
while [ $# -gt 0 ]; do
  case $1 in
  -c | --with-cmdline-tools)
    shift
    with_cmdline=false
    ;;
  -g | --with-git)
    shift
    pkgs+=" git"
    ;;
  -o | --with-openssh)
    shift
    pkgs+=" openssh"
    ;;
  -wn | --with-ndk)
    shift
    ndk=true
    ;;
  -y | --assume-yes)
    shift
    assume_yes=true
    ;;
  -i | --install-dir)
    shift
    check_arg_value "--install-dir" "${1:-}"
    install_dir="$1"
    ;;
  -m | --manifest)
    shift
    check_arg_value "--manifest" "${1:-}"
    manifest="$1"
    ;;
  -s | --sdk)
    shift
    check_arg_value "--sdk" "${1:-}"
    sdkver_org="$1"
    ;;
  -j | --jdk)
    shift
    check_arg_value "--jdk" "${1:-}"
    jdk_version="$1"
    ;;
  -n | --ndk)
    shift
    check_arg_value "--ndk" "${1:-}"
    ndk_version="$1"
    ;;
  -a | --arch)
    shift
    check_arg_value "--arch" "${1:-}"
    arch="$1"
    ;;
  -p | --package-manager)
    shift
    check_arg_value "--package-manager" "${1:-}"
    pkgm="$1"
    ;;
  -l | --curl)
    shift
    check_arg_value "--curl" "${1:-}"
    pkg_curl="$1"
    ;;
  -h | --help)
    print_help
    exit 0
    ;;
  -*)
    echo "Invalid option: $1" >&2
    exit 1
    ;;
  *) break ;;
  esac
  shift
done

if [ "$arch" = "armv7l" ]; then
  arch="arm"
fi

# 64-bit CPU in 32-bit mode
if [ "$arch" = "armv8l" ]; then
  arch="arm"
fi

check_command_exists "$pkgm"

if [ "$jdk_version" == "21" ]; then
  print_warn "OpenJDK 21 support in AndroidIDE is experimental. It may or may not work properly."
  print_warn "Also, OpenJDK 21 is only supported in Gradle v8.4 and newer. Older versions of Gradle will NOT work!"
  if ! is_yes "Do you still want to install OpenJDK 21?"; then
    jdk_version="17"
    print_info "OpenJDK version has been reset to '17'"
  fi
fi

if [ "$jdk_version" != "17" ] && [ "$jdk_version" != "21" ]; then
  print_err "Invalid JDK version '$jdk_version'. Value can be '17' or '21'."
  exit 1
fi

sdk_version="_${sdkver_org//'.'/'_'}"

pkgs+=" $pkg_curl"

echo "------------------------------------------"
echo "Installation directory    : ${install_dir}"
echo "SDK version               : ${sdkver_org}"
echo "JDK version               : ${jdk_version}"
echo "With command line tools   : ${with_cmdline}"
echo "Extra packages            : ${pkgs}"
echo "CPU architecture          : ${arch}"
echo "------------------------------------------"

if ! is_yes "Confirm configuration"; then
  print_err "Aborting..."
  exit 1
fi

if [ ! -f "$install_dir" ]; then
  print_info "Installation directory does not exist. Creating directory..."
  mkdir -p "$install_dir"
fi

if [ ! command -v "$pkgm" ] &>/dev/null; then
  print_err "'$pkgm' command not found. Try installing 'termux-tools' and 'apt'."
  exit 1
fi

# Update repositories and packages
print_info "Update packages..."

$pkgm update
if [ "$assume_yes" == "true" ]; then
  $pkgm upgrade -y
else
  $pkgm upgrade
fi

# Install required packages
print_info "Installing required packages.."
# shellcheck disable=SC2086
install_packages $pkgs && print_success "Packages installed"
echo ""

# Download the manifest.json file
print_info "Downloading manifest file..."
downloaded_manifest="$install_dir/manifest.json"
rm -f "$downloaded_manifest"
if fetch_file "$manifest" "$downloaded_manifest"; then
  print_success "Manifest file downloaded"
else
  print_err "Failed to download the manifest after retries. Check network/VPN and rerun."
  exit 1
fi
echo ""

# Install the Android SDK
download_comp "Android SDK" ".android_sdk" "$install_dir" "android-sdk"

#sdkmanager "build-tools;35.0.1" "build-tools;36.0.0"

# Install build tools
download_comp "Android SDK Build Tools" ".build_tools | .${arch} | .${sdk_version}" "$install_dir/android-sdk" "android-sdk-build-tools"

# Install platform tools
download_comp "Android SDK Platform Tools" ".platform_tools | .${arch} | .${sdk_version}" "$install_dir/android-sdk" "android-sdk-platform-tools"

if [ "$with_cmdline" = true ]; then
  # Install the Command Line tools
  download_comp "Command-line tools" ".cmdline_tools" "$install_dir/android-sdk" "cmdline-tools"
fi

# Install JDK
# ACS: the raw apt host rejects files over ~50MB (403), so openjdk debs cannot live in
# the prefix-local apt source. Install straight from the jdk-debs-v1 release instead
# (same debs the IDE's SDK Manager / JdkMirror uses), then let apt fix up dependencies.
if command -v java >/dev/null 2>&1; then
  print_info "JDK already available: $(java -version 2>&1 | head -1)"
else
  JDK_BASE="https://gitee.com/wu-yongchengsvip_admin/android-acs-mirror/releases/download/jdk-debs-v1"
  case "$jdk_version" in
    17) JDK_DEB="openjdk-17_17.0.21.1_aarch64.deb"
        JDK_SHA="88272d46b83a384f7ee36ceaf3349bb7c21bafd6953af6f0246965d2ca1407d9" ;;
    21) JDK_DEB_PARTS="openjdk-21_21.0.13.1_aarch64.deb.part.00 openjdk-21_21.0.13.1_aarch64.deb.part.01"
        JDK_SHA="d4f9f1b09c42834c6edf82de338d9a9719c918d5651383db3b56f0c897f55911" ;;
    25) JDK_DEB_PARTS="openjdk-25_25.0.5.1_aarch64.deb.part.00 openjdk-25_25.0.5.1_aarch64.deb.part.01"
        JDK_SHA="5d8a5690e155097fe26eddcbc6390bd5e5d38c361e2e53a2655d832de718bdd1" ;;
    *) print_err "Unknown JDK version: $jdk_version" ;;
  esac
  JDK_WORK="$install_dir/acs/jdk-setup"
  mkdir -p "$JDK_WORK"
  JDK_DEST="$JDK_WORK/$jdk_version.deb"
  # JDK 下载与 SDK 走同一套重试/续传/兜底；失败必须中止，不能假装完成。
  jdk_ok=1
  if [ -n "${JDK_DEB:-}" ]; then
    print_info "Downloading JDK $jdk_version ($JDK_DEB)..."
    fetch_file "$JDK_BASE/$JDK_DEB" "$JDK_DEST" || jdk_ok=0
  elif [ -n "${JDK_DEB_PARTS:-}" ]; then
    print_info "Downloading JDK $jdk_version (2 parts)..."
    rm -f "$JDK_DEST"
    for jdk_part in $JDK_DEB_PARTS; do
      if ! fetch_file "$JDK_BASE/$jdk_part" "$JDK_WORK/$jdk_part"; then
        jdk_ok=0
        break
      fi
      cat "$JDK_WORK/$jdk_part" >> "$JDK_DEST"
    done
    rm -f "$JDK_WORK"/openjdk-*.deb.part.*
  fi
  if [ "$jdk_ok" != 1 ] || [ ! -s "$JDK_DEST" ]; then
    print_err "JDK download failed after retries. Reconnect network/VPN and rerun."
    exit 1
  fi
  actual=$(sha256sum "$JDK_DEST" 2>/dev/null | cut -d' ' -f1)
  if [ "$actual" != "$JDK_SHA" ]; then
    print_err "JDK checksum mismatch: expected $JDK_SHA got $actual"
    rm -f "$JDK_DEST"
    exit 1
  fi
  print_info "Checksum OK. Installing (apt fixes deps)..."
  dpkg -i --force-overwrite "$JDK_DEST" >/dev/null 2>&1 || true
  apt-get install -y -f 2>&1 | tail -2
  rm -rf "$JDK_WORK"
  if ! command -v java >/dev/null 2>&1; then
    print_err "JDK $jdk_version installation failed; install via IDE Settings -> SDK manager"
    exit 1
  fi
  print_success "JDK $jdk_version installed: $(java -version 2>&1 | head -1)"
fi

jdk_dir="${JAVA_HOME:-}"
# ACS: the SDK tarball only ships the android-33 platform, but the project wizard
# defaults new projects to compileSdk 36 (AGP-9-era dependencies require >=34).
# Fetch the missing platform with sdkmanager so first builds pass out of the box.
CT="$install_dir/android-sdk/cmdline-tools/latest/bin/sdkmanager"
if [ -f "$CT" ] && [ ! -d "$install_dir/android-sdk/platforms/android-36" ]; then
  print_info "Installing platforms;android-36 (required by project templates)..."
  # sdkmanager ships with a `#!/usr/bin/env sh` shebang, which does not exist on
  # Android. Point it at this prefix's bash before invoking.
  sed -i "1s|.*|#!/data/data/dev.acs.ide/files/usr/bin/bash|" "$CT" 2>/dev/null || true
  # sdkmanager 是 Java 程序：不设 JAVA_HOME 起不来；不设 TMPDIR 时 JVM 往只读的
  # /tmp 写临时文件而失败（manifest 拉取残缺、列表缺 36.1+/37.x，2026-12-11 黑鲨
  # 实测）。用 prefix 里已装的 JDK 与 tmp 目录。
  ACS_PREFIX="${PREFIX:-/data/data/dev.acs.ide/files/usr}"
  ACS_JAVA_HOME="$ACS_PREFIX/lib/jvm/java-17-openjdk"
  if [ ! -d "$ACS_JAVA_HOME" ] && command -v java >/dev/null 2>&1; then
    ACS_JAVA_HOME="$(cd "$(dirname "$(command -v java)")/.." && pwd)"
  fi
  if [ -d "$ACS_JAVA_HOME" ]; then
    mkdir -p "$ACS_PREFIX/tmp"
    ACS_SAVED_PATH="$PATH"; ACS_SAVED_JH="${JAVA_HOME:-}"; ACS_SAVED_TMP="${TMPDIR:-}"
    export JAVA_HOME="$ACS_JAVA_HOME"
    export TMPDIR="$ACS_PREFIX/tmp"
    export PATH="$ACS_JAVA_HOME/bin:$ACS_PREFIX/bin:$PATH"
    (yes | "$CT" "platforms;android-36" >/dev/null 2>&1) || print_info "platform android-36 install skipped (can install later via SDK manager)"
    export PATH="$ACS_SAVED_PATH"
    if [ -n "$ACS_SAVED_JH" ]; then export JAVA_HOME="$ACS_SAVED_JH"; else unset JAVA_HOME; fi
    if [ -n "$ACS_SAVED_TMP" ]; then export TMPDIR="$ACS_SAVED_TMP"; else unset TMPDIR; fi
    ls "$install_dir/android-sdk/platforms/" 2>/dev/null
  else
    print_info "java not found; platform 36 install skipped (can install later via SDK manager)"
  fi
else
  # cmdline tools absent: try the direct zip download as a fallback
  print_info "cmdline tools not found; skipping platform 36 fetch"
fi

print_info "NDK $ndk_version"

print_info "Updating ide-environment.properties..."
print_info "JAVA_HOME=$jdk_dir"
echo ""
props_dir="$SYSROOT/etc"
props="$props_dir/ide-environment.properties"

if [ ! -d "$props_dir" ]; then
  mkdir -p "$props_dir"
fi

if [ ! -e "$props" ]; then
  printf "JAVA_HOME=%s" "$jdk_dir" >"$props" && print_success "Properties file updated successfully!"
else
  if is_yes "$props file already exists. Would you like to overwrite it?"; then
    printf "JAVA_HOME=%s" "$jdk_dir" >"$props" && print_success "Properties file updated successfully!"
  else
    print_err "Manually edit $SYSROOT/etc/ide-environment.properties file and set JAVA_HOME and ANDROID_SDK_ROOT."
  fi
fi

setup_ndk

rm -vf "$downloaded_manifest"
print_success "Downloads completed. You are ready to go!"
