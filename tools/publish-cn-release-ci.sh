#!/usr/bin/env bash
# CI 用 CN 版发布脚本（asm_build.yml 调用）。
#
# 与 tools/publish-cn-apk.ps1 语义一致（本地发布那份），移植成 bash 以便
# 在 GitHub Actions 的 ubuntu runner 上执行。产物来自 CI 的 apk-staging
# （-PcnMirror=true 构建的 *-cn-*.apk），不重新构建。
#
# 环境变量（必填）：
#   GITEE_TOKEN   Gitee 私人令牌（需能访问分卷仓 acs-cn-releases 与清单仓 android-acs）
#   APK_DIR       CN APK 所在目录（CI 传 apk-staging）
#   VERSION_NAME  版本名（如 1.0.0+gh.r02）
#   VERSION_CODE  versionCode（必须与 APK 内一致）
#
# 发布内容（与本地脚本一致）：
#   1. 配额清理：acs-cn-releases 保留最近 N 版的附件（Gitee 附件配额 1GB，
#      每版约 280MB）；只删附件不删 release 壳
#   2. 创建 release cn-v<版本>（target_commitish 必须是分卷仓唯一的 master——
#      指到不存在的分支会报「创建标签失败」，r02 本地发布实测）
#   3. APK 分卷（95MB/卷）上传；附件名把 + 换成 -（App 端 UpdateSources 硬校验）
#   4. changelog 与 updater-cn.json 推到 android-acs dev（contents API）
#
# 幂等：重跑时已存在的同名附件先删再传，清单覆盖更新——发布中途失败重跑安全。

set -euo pipefail

: "${GITEE_TOKEN:?需要 GITEE_TOKEN}"
: "${APK_DIR:?需要 APK_DIR}"
: "${VERSION_NAME:?需要 VERSION_NAME}"
: "${VERSION_CODE:?需要 VERSION_CODE}"

CN_REPO="wu-yongchengsvip_admin/acs-cn-releases"    # 分卷仓（App 端硬校验，不能换）
MANIFEST_REPO="wu-yongchengsvip_admin/android-acs"  # 清单仓（raw 国内匿名可访问）
MANIFEST_BRANCH="dev"                               # App 端 CN_MANIFEST 读 /raw/dev/
TAG_BRANCH="master"                                 # 分卷仓唯一分支
PART_SIZE=$((95 * 1024 * 1024))                     # Gitee 单附件上限 100MB
KEEP_RELEASES=2                                     # 1GB / 280MB 每版，保 2 版
API="https://gitee.com/api/v5"
TAG="cn-v$VERSION_NAME"
DOWNLOAD_BASE="https://gitee.com/$CN_REPO/releases/download/$TAG"

log() { echo "  $*"; }
die() { echo "  XX $*" >&2; exit 1; }
json_field() { python3 -c "import json,sys; d=json.load(sys.stdin); print(d.get('$1','') if isinstance(d,dict) else '')" 2>/dev/null || true; }

# ---------- 定位 CN APK ----------
arm64_apk="$APK_DIR/android-acs-arm64-v8a-cn-$VERSION_NAME.apk"
armv7_apk="$APK_DIR/android-acs-armeabi-v7a-cn-$VERSION_NAME.apk"
[ -f "$arm64_apk" ] || die "缺少 arm64 CN APK: $arm64_apk"
[ -f "$armv7_apk" ] || die "缺少 armv7 CN APK: $armv7_apk"
log "arm64  : $(basename "$arm64_apk") ($(du -m "$arm64_apk" | cut -f1) MB)"
log "armeabi: $(basename "$armv7_apk") ($(du -m "$armv7_apk" | cut -f1) MB)"

# ---------- versionCode 校验（清单必须与 APK 一致，否则用户端每次启动误报更新） ----------
aapt2=$(find "${ANDROID_HOME:-$HOME/android-sdk}/build-tools" -name aapt2 -type f 2>/dev/null | sort -V | tail -1 || true)
if [ -n "$aapt2" ] && [ -x "$aapt2" ]; then
  apk_vc=$("$aapt2" dump badging "$arm64_apk" 2>/dev/null | grep -oE "versionCode='[0-9]+'" | head -1 | grep -oE '[0-9]+')
  [ "$apk_vc" = "$VERSION_CODE" ] || die "APK versionCode($apk_vc) != 注入值($VERSION_CODE)"
  log "versionCode 校验通过: $apk_vc"
else
  log "警告：未找到 aapt2，跳过 versionCode 校验（信任 workflow 注入值）"
fi

# ---------- 配额清理：只清新仓版本（按本次版本号向前保留 KEEP_RELEASES 个） ----------
# 分卷仓里还留着旧仓（android-code-studio）的 release：旧仓 r09~r41 与新仓编号
# 重叠，r40 仍带旧版分卷附件（旧版 CN 清单 acs-mirror/updater-cn.json 指向它；
# r35 已删）。因此清理必须满足两点：
#   1. 保留窗口按「本次发布的版本号向前数」计算，不能对全仓 tag 数字排序——
#      旧仓 r12~r40 的数字比新仓 r02~r11 大，按数字保留前 N 会把当前新版本全删掉
#      （r11 发布时实测：r02~r10 附件被清空，正在广告的 r10 链接短暂 404）；
#   2. 只删 `android-acs-*` 命名的附件（新仓）；`android-code-studio-*` 是旧仓
#      资产，不动。壳 release 无附件成本，不删。
# 注意：不能写成 `echo "$releases_json" | python3 - ... <<'PY'`——管道与 heredoc
# 都重定向 stdin，heredoc 优先，脚本从 heredoc 读完后 json.load(sys.stdin) 只能
# 读到空（r03 发布实测：Expecting value: char 0）。JSON 走环境变量，stdin 专供脚本。
log "清理旧版本附件（保留 $KEEP_RELEASES 个新仓版本，从 $VERSION_NAME 向前数）…"
releases_json=$(curl -sS --fail "${API}/repos/${CN_REPO}/releases?access_token=${GITEE_TOKEN}&per_page=100" || die "拉取 release 列表失败")
to_clean=$(RELEASES_JSON="$releases_json" python3 - "$KEEP_RELEASES" "$VERSION_NAME" <<'PY'
import json, os, re, sys
keep = int(sys.argv[1])
m = re.search(r'\+gh\.r(\d+)$', sys.argv[2])
if not m:
    sys.exit('无法从 VERSION_NAME 解析修订号: ' + sys.argv[2])
cur = int(m.group(1))
keep_revs = set(range(max(cur - keep + 1, 0), cur + 1))
rows = []
for r in json.loads(os.environ['RELEASES_JSON']):
    mt = re.match(r'^cn-v1\.0\.0\+gh\.r(\d+)$', r.get('tag_name', ''))
    if not mt:
        continue
    if int(mt.group(1)) in keep_revs:
        continue
    rows.append(r['id'])
for rid in rows:
    print(rid)
PY
)
for rid in $to_clean; do
  # 只挑新仓附件（android-acs-*）；旧仓的 android-code-studio-* 不属于本次清理范围。
  attach_ids=$(curl -sS "${API}/repos/${CN_REPO}/releases/${rid}/attach_files?access_token=${GITEE_TOKEN}" \
    | python3 -c "import json,sys; print(' '.join(str(a['id']) for a in json.load(sys.stdin) if str(a.get('name','')).startswith('android-acs-')))" 2>/dev/null || true)
  [ -n "$attach_ids" ] || continue
  for aid in $attach_ids; do
    curl -sS -X DELETE "${API}/repos/${CN_REPO}/releases/${rid}/attach_files/${aid}?access_token=${GITEE_TOKEN}" -o /dev/null \
      || log "警告：删附件 $aid 失败（继续）"
  done
  log "release id=$rid 新仓附件已清理"
done

# ---------- 确保 release 存在 ----------
release_id=$(curl -sS "${API}/repos/${CN_REPO}/releases/tags/${TAG}?access_token=${GITEE_TOKEN}" | json_field id || true)
if [ -z "$release_id" ]; then
  log "创建 release $TAG（target_commitish=$TAG_BRANCH）…"
  release_id=$(curl -sS -X POST "${API}/repos/${CN_REPO}/releases" \
    -H "Content-Type: application/json" \
    -d "{\"access_token\":\"${GITEE_TOKEN}\",\"tag_name\":\"${TAG}\",\"name\":\"${TAG}\",\"body\":\"Android Code Studio CN 版 ${VERSION_NAME}。APK 分卷下载后拼接：cat *.part.* > app.apk\",\"target_commitish\":\"${TAG_BRANCH}\"}" \
    | json_field id || true)
  [ -n "$release_id" ] || die "创建 release 失败"
  log "已创建 release id=$release_id"
else
  log "release 已存在 id=$release_id"
fi

# ---------- 分卷上传（单个 APK） ----------
# stdout 只输出分卷名列表（+ → - 已替换）供清单拼接；**所有日志必须走
# stderr**——此函数整体被命令替换捕获，log(echo) 进 stdout 会污染 parts
# 数组（r03 实测：清单里混入「上传 xxx (95 MB)…」片段，用户端必 404）。
upload_apk_parts() {
  local apk="$1"
  local work="/tmp/cn-parts-$(basename "$apk" | tr '+' '-')"
  rm -rf "$work"; mkdir -p "$work"

  # 95MB 分卷。split 的数字后缀（-d）从 00 起，与本地脚本 .part.NN 一致；
  # 前缀补 .part. 后手动拼最终名，保证与本地产物名逐字节一致。
  split -b "$PART_SIZE" -d "$apk" "$work/x"
  local names=()
  local idx=0
  while [ -e "$work/x$(printf '%02d' "$idx")" ]; do
    local part_name="$(basename "$apk").part.$(printf '%02d' "$idx")"
    mv "$work/x$(printf '%02d' "$idx")" "$work/$part_name"
    names+=("$part_name")
    idx=$((idx + 1))
  done

  for p in "${names[@]}"; do
    local upload_name="${p//+/-}"    # 附件名 + → -（App 端 UpdateSources 硬校验）
    # 幂等：删旧同名附件再传
    local old_id
    old_id=$(curl -sS "${API}/repos/${CN_REPO}/releases/${release_id}/attach_files?access_token=${GITEE_TOKEN}" \
      | python3 -c "import json,sys; print(next((str(a['id']) for a in json.load(sys.stdin) if a.get('name')=='$upload_name'),''))" 2>/dev/null || true)
    if [ -n "$old_id" ]; then
      curl -sS -X DELETE "${API}/repos/${CN_REPO}/releases/${release_id}/attach_files/${old_id}?access_token=${GITEE_TOKEN}" -o /dev/null
      log "删除旧附件 $upload_name" >&2
    fi
    log "上传 $upload_name ($(du -m "$work/$p" | cut -f1) MB)…" >&2
    local resp
    # filename= 必须显式给：multipart 里不带它时 Gitee 按 form 编码规则把文件名里的
    # + 解码成空格（r03 实测附件名变成「...1.0.0 gh.r03...」，清单手拼的连字符 URL 404）。
    resp=$(curl -sS --http1.1 -X POST "${API}/repos/${CN_REPO}/releases/${release_id}/attach_files" \
      -F "access_token=${GITEE_TOKEN}" -F "file=@${work}/$p;filename=${upload_name}" || echo '')
    echo "$resp" | grep -q '"id"' || die "上传 $upload_name 失败: $resp"
    echo "$resp" | grep -qi 'malicious' && die "Gitee 误判 $upload_name 为恶意文件"
    # 服务端实际存储名必须与预期逐字一致（空格版附件也带 id，只查 id 不够——
    # r03 实测：附件存成「...1.0.0 gh.r03...」，带 id 的成功响应掩盖了坏名）。
    local stored_name
    stored_name=$(echo "$resp" | python3 -c "import json,sys; print(json.load(sys.stdin).get('name',''))" 2>/dev/null || true)
    [ "$stored_name" = "$upload_name" ] || die "附件存储名不符：期望 $upload_name，实际 '$stored_name'"
  done

  # stdout 输出上传后的附件名（+ 已替换 -）
  for p in "${names[@]}"; do echo "${p//+/-}"; done
}

log "上传 arm64 分卷…"
arm64_parts=$(upload_apk_parts "$arm64_apk")
arm64_sha=$(sha256sum "$arm64_apk" | cut -d' ' -f1)

log "上传 armeabi-v7a 分卷…"
armv7_parts=$(upload_apk_parts "$armv7_apk")
armv7_sha=$(sha256sum "$armv7_apk" | cut -d' ' -f1)

# ---------- changelog 与 updater-cn.json ----------
changelog_file="whatsnew/$VERSION_NAME.md"
if [ -f "$changelog_file" ]; then
  changelog_content=$(cat "$changelog_file")
else
  log "警告：$changelog_file 不存在，使用占位文案"
  changelog_content="CN 版 $VERSION_NAME 发布。"
fi
changelog_path="whatsnew-cn/$VERSION_NAME.md"

push_gitee_file() {
  local repo="$1" path="$2" content="$3" message="$4"
  local encoded_path
  encoded_path=$(python3 -c "import urllib.parse,sys; print(urllib.parse.quote(sys.argv[1], safe='/'))" "$path")
  local api_path="${API}/repos/${repo}/contents/${encoded_path}"
  # 已存在 → PUT+sha；不存在 → POST（Gitee 语义，与 GitHub 不同：新建 PUT 报 sha missing）
  local existing_sha
  existing_sha=$(curl -sS "${api_path}?access_token=${GITEE_TOKEN}&ref=${MANIFEST_BRANCH}" \
    | python3 -c "import json,sys; d=json.load(sys.stdin); print(d.get('sha','') if isinstance(d,dict) else '')" 2>/dev/null || true)
  local b64
  b64=$(printf '%s' "$content" | base64 -w 0)
  if [ -n "$existing_sha" ]; then
    curl -sS -X PUT "$api_path" -H "Content-Type: application/json" \
      -d "{\"access_token\":\"${GITEE_TOKEN}\",\"content\":\"${b64}\",\"message\":\"${message}\",\"branch\":\"${MANIFEST_BRANCH}\",\"sha\":\"${existing_sha}\"}" \
      | grep -q '"sha"' || die "更新 $repo/$path 失败"
    log "更新 $repo/$path 完成"
  else
    curl -sS -X POST "$api_path" -H "Content-Type: application/json" \
      -d "{\"access_token\":\"${GITEE_TOKEN}\",\"content\":\"${b64}\",\"message\":\"${message}\",\"branch\":\"${MANIFEST_BRANCH}\"}" \
      | grep -q '"sha"' || die "新建 $repo/$path 失败"
    log "新建 $repo/$path 完成"
  fi
}

log "推送 changelog 与 updater-cn.json…"
push_gitee_file "$MANIFEST_REPO" "$changelog_path" "$changelog_content" "docs(cn): $VERSION_NAME changelog"

manifest=$(python3 - "$VERSION_NAME" "$VERSION_CODE" "$arm64_sha" "$armv7_sha" "$arm64_parts" "$armv7_parts" <<'PY'
import json, sys
version_name, version_code = sys.argv[1], int(sys.argv[2])
arm64_sha, armv7_sha = sys.argv[3], sys.argv[4]
arm64_parts = sys.argv[5].split()
armv7_parts = sys.argv[6].split()
base = "https://gitee.com/wu-yongchengsvip_admin/acs-cn-releases/releases/download/cn-v{versionName}"
manifest = {
    "baseVersionCode": version_code,
    "baseVersionName": version_name,
    "baseUrl": base,
    "variants": {
        "arm64-v8a": {
            "versionCode": version_code,
            "versionName": version_name,
            "apkUrl": "",
            "parts": [base.replace("{versionName}", version_name) + "/" + p for p in arm64_parts],
            "sha256": arm64_sha,
        },
        "armeabi-v7a": {
            "versionCode": version_code,
            "versionName": version_name,
            "apkUrl": "",
            "parts": [base.replace("{versionName}", version_name) + "/" + p for p in armv7_parts],
            "sha256": armv7_sha,
        },
    },
    "changelog": "https://gitee.com/wu-yongchengsvip_admin/android-acs/raw/dev/whatsnew-cn/" + version_name + ".md",
}
print(json.dumps(manifest, ensure_ascii=False, indent=4))
PY
)
push_gitee_file "$MANIFEST_REPO" "updater-cn.json" "$manifest" "chore(cn-release): $VERSION_NAME"

log ""
log "==== CN 发布完成 ===="
log "updater-cn.json : https://gitee.com/$MANIFEST_REPO/raw/$MANIFEST_BRANCH/updater-cn.json"
log "Release         : $DOWNLOAD_BASE"
