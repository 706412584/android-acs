<#
.SYNOPSIS
    把离线文档内容包（documentation.db.br + .sha256）发布到 GitHub 与 Gitee 的 docdb-v2 Release。

.DESCRIPTION
    App 的 DocumentationDbUpdater 按渠道顺序从 docdb-v2 下载这些资产：
      - documentation.db.br          tools/docdb/pack.py 产出的外层 Brotli 包（无字典）
      - documentation.db.br.sha256   `<hex>  documentation.db.br` 校验文件
    两侧必须同名同内容（CLAUDE.md 三源同步规则）。脚本上传前核对：
      1) 本地文件存在、.sha256 与文件实际 sha256 一致；
      2) DocumentationDbUpdater.kt 的 PINNED_SHA256 与之一致（否则先改常量，-SkipPinCheck 可跳过）；
      3) 没有 *.part.* 分卷、单个文件不超过 Gitee 100MB 上限（App 当前按单文件下载）。
    默认拒绝覆盖同名附件；确认覆盖加 -Replace。

.EXAMPLE
    python tools/docdb/build.py --out build/docdb/documentation.db
    python tools/docdb/verify.py build/docdb/documentation.db
    python tools/docdb/pack.py build/docdb/documentation.db
    .\tools\publish-docdb.ps1 -DryRun -SkipPinCheck
    .\tools\publish-docdb.ps1
#>
[CmdletBinding()]
param(
    [string]$Tag = 'docdb-v2',
    [string]$Branch = '',
    [string]$GiteeRepo = 'wu-yongchengsvip_admin/android-acs-mirror',
    [string]$GithubRepo = '706412584/android-acs',
    [string]$ReleaseAssetsSource = 'core/app/src/main/java/com/tom/rv2ide/documentation/DocumentationDbUpdater.kt',
    [string]$DbPath = 'build/docdb/documentation.db',
    [switch]$Build,
    [switch]$Replace,
    [switch]$SkipGitee,
    [switch]$SkipGithub,
    [switch]$SkipPinCheck,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$repoRoot = Split-Path $PSScriptRoot -Parent
Set-Location $repoRoot

if ($Build) {
    python tools/docdb/build.py --out $DbPath
    if ($LASTEXITCODE -ne 0) { throw 'build.py 失败' }
    python tools/docdb/verify.py $DbPath
    if ($LASTEXITCODE -ne 0) { throw 'verify.py 失败' }
    python tools/docdb/pack.py $DbPath
    if ($LASTEXITCODE -ne 0) { throw 'pack.py 失败' }
}

# build/docdb/documentation.db -> build/docdb/documentation.db.br
$brPath = "$DbPath.br"
$shaPath = "$brPath.sha256"

foreach ($p in @($brPath, $shaPath)) {
    if (-not (Test-Path $p)) { throw "找不到 $p（先运行 tools/docdb/build.py + verify.py + pack.py，或加 -Build）" }
}

$parts = @(Get-ChildItem -Path (Split-Path $brPath -Parent) -Filter 'documentation.db.br.part.*' -ErrorAction SilentlyContinue)
if ($parts.Count -gt 0) {
    throw "发现分卷 $($parts[0].Name)：App 当前只下载单文件 documentation.db.br，请先缩小内容包或扩展分卷下载。"
}

$shaText = (Get-Content $shaPath -Raw).Trim()
$expectedFromFile = ($shaText -split '\s+')[0].ToLower()
$actualSha = (Get-FileHash $brPath -Algorithm SHA256).Hash.ToLower()
if ($expectedFromFile -ne $actualSha) {
    throw "sha256 不一致：$shaPath 写的是 $expectedFromFile，$brPath 实际是 $actualSha"
}

$brItem = Get-Item $brPath
$shaItem = Get-Item $shaPath
if ($brItem.Length -gt 100MB) {
    throw "$($brItem.Name) 超过 Gitee 100MB 单文件上限，需要先扩展分卷下载。"
}

if (-not $SkipPinCheck) {
    if (-not (Test-Path $ReleaseAssetsSource)) { throw "找不到 $ReleaseAssetsSource" }
    $sourceText = Get-Content $ReleaseAssetsSource -Raw
    $pinned = [regex]::Match($sourceText, 'PINNED_SHA256(?:\s*:\s*String)?\s*=\s*"([0-9a-fA-F]*)"').Groups[1].Value.ToLower()
    if ([string]::IsNullOrWhiteSpace($pinned)) {
        throw "请先把 $actualSha 填入 $ReleaseAssetsSource 的 PINNED_SHA256（发布前钉死 sha256）。"
    }
    if ($pinned -ne $actualSha) {
        throw "PINNED_SHA256 与 $brItem.Name 不一致：`n  文件 $actualSha`n  代码 $pinned"
    }
}

$releaseNotes = 'AndroidIDE-ACS 离线文档内容包（documentation.db.br + sha256）。App 在「帮助中心 → 检查文档更新」按渠道顺序下载并校验后原子替换。'
$upload = @(
    [pscustomobject]@{ Path = $brItem.FullName; Name = $brItem.Name; Sha256 = $actualSha; SizeMb = [math]::Round($brItem.Length / 1MB, 2) },
    [pscustomobject]@{ Path = $shaItem.FullName; Name = $shaItem.Name; Sha256 = (Get-FileHash $shaItem.FullName -Algorithm SHA256).Hash.ToLower(); SizeMb = [math]::Round($shaItem.Length / 1MB, 2) }
)

Write-Host "Tag   : $Tag"
foreach ($u in $upload) {
    Write-Host ("资产  : {0}  {1} MB  {2}" -f $u.Name, $u.SizeMb, $u.Sha256)
}
Write-Host ''

if ($DryRun) {
    Write-Host '[DryRun] 校验通过，不实际上传。'
    foreach ($u in $upload) {
        Write-Host "  https://github.com/$GithubRepo/releases/download/$Tag/$($u.Name)"
        Write-Host "  https://gitee.com/$GiteeRepo/releases/download/$Tag/$($u.Name)"
    }
    return
}

function Get-GiteeToken {
    if ($env:GITEE_KEY) { return $env:GITEE_KEY.Trim() }
    $tokenPath = Join-Path $env:USERPROFILE '.gitee_token'
    if (Test-Path $tokenPath) { return (Get-Content $tokenPath -Raw).Trim() }
    $secure = Read-Host -Prompt 'Gitee 访问令牌' -AsSecureString
    return [Runtime.InteropServices.Marshal]::PtrToStringAuto(
        [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)).Trim()
}

function Publish-ToGitee {
    $token = Get-GiteeToken
    $api = "https://gitee.com/api/v5/repos/$GiteeRepo"
    $headers = @{ Authorization = "token $token" }

    $releaseId = $null
    try {
        $releaseId = (Invoke-RestMethod -Uri "$api/releases/tags/$Tag" -Headers $headers -Method Get).id
        Write-Host "Gitee：Release 已存在（id=$releaseId）"
    }
    catch {
        Write-Host 'Gitee：创建 Release…'
        $target = $Branch
        if (-not $target) { $target = (Invoke-RestMethod -Uri $api -Headers $headers -Method Get).default_branch }
        $body = @{ tag_name = $Tag; name = $Tag; body = $releaseNotes; target_commitish = $target } | ConvertTo-Json
        $releaseId = (Invoke-RestMethod -Uri "$api/releases" -Headers $headers -Method Post `
            -ContentType 'application/json' -Body $body).id
        Write-Host "Gitee：已创建（id=$releaseId）"
    }
    if (-not $releaseId) { throw '未能取得 Gitee release id。' }

    $existing = @()
    try {
        $listed = Invoke-RestMethod -Uri "$api/releases/$releaseId/attach_files" -Headers $headers -Method Get
        $existing = @($listed | ForEach-Object { $_ })
    }
    catch { $existing = @() }

    if (-not (Get-Command curl.exe -ErrorAction SilentlyContinue)) { throw '需要 curl.exe（Windows 10+ 自带）。' }
    foreach ($u in $upload) {
        $same = @($existing | Where-Object { $_.name -eq $u.Name })
        if ($same.Count -gt 0) {
            if (-not $Replace) { throw "Gitee 的 $Tag 上已有 $($u.Name)。旧版 App 钉着它的 sha256，确认覆盖请加 -Replace。" }
            foreach ($asset in $same) {
                Write-Host "Gitee：删除旧的 $($asset.name)（id=$($asset.id)）"
                Invoke-RestMethod -Uri "$api/releases/$releaseId/attach_files/$($asset.id)" -Headers $headers -Method Delete | Out-Null
            }
        }
        Write-Host "Gitee：上传 $($u.Name)（$($u.SizeMb) MB）…"
        $response = "$env:TEMP\gitee-docdb-upload-$($u.Name).json"
        & curl.exe -sS --http1.1 -X POST "$api/releases/$releaseId/attach_files" `
            -F "access_token=$token" -F "file=@$($u.Path)" -o $response -w "HTTP %{http_code}`n"
        if ($LASTEXITCODE -ne 0) { throw "curl 退出码 $LASTEXITCODE（$($u.Name)）" }
        $json = Get-Content $response -Raw
        $received = $null
        try { $received = ($json | ConvertFrom-Json).name } catch { $received = $null }
        if ($received -ne $u.Name) { throw "Gitee 没有确认收到 $($u.Name)，响应：$json" }
    }
    Write-Host "Gitee：完成。https://gitee.com/$GiteeRepo/releases/tag/$Tag"
}

function Publish-ToGithub {
    if (-not (Get-Command gh -ErrorAction SilentlyContinue)) { throw '需要 gh CLI，或加 -SkipGithub 只传 Gitee。' }
    $assets = @()
    $exists = $true
    try {
        $release = gh release view $Tag -R $GithubRepo --json assets | ConvertFrom-Json
        if ($release.assets) { $assets = @($release.assets | ForEach-Object { $_.name }) }
    }
    catch { $exists = $false }
    $paths = @($upload | ForEach-Object { $_.Path })
    if ($exists) {
        foreach ($u in $upload) {
            if ($assets -contains $u.Name -and -not $Replace) {
                throw "GitHub 的 $Tag 上已有 $($u.Name)。确认覆盖请加 -Replace。"
            }
        }
        gh release upload $Tag @paths --clobber -R $GithubRepo
    }
    else {
        Write-Host 'GitHub：创建 Release…'
        $target = @(); if ($Branch) { $target = @('--target', $Branch) }
        gh release create $Tag @paths @target --title $Tag --notes $releaseNotes --latest=false -R $GithubRepo
    }
    if ($LASTEXITCODE -ne 0) { throw "gh 退出码 $LASTEXITCODE" }
    Write-Host "GitHub：完成。https://github.com/$GithubRepo/releases/tag/$Tag"
}

if (-not $SkipGitee) { Publish-ToGitee }
if (-not $SkipGithub) { Publish-ToGithub }
Write-Host ''
Write-Host '全部完成。抽查两个下载源的文件名与 sha256 后再发对应 APK。'
