#Requires -Version 5.1
<#
统一更新工具：书源包生成、内网更新服务、GitHub Release 发布三合一。

书源、应用共用同一套更新通道（内网 / GitHub），工具侧也只保留这一个脚本：
  - booksource：把书源产物过滤成在线包并生成清单（可写回内置 assets）
  - serve     ：生成应用清单并启动内网 8765 服务，同时提供应用与书源清单/包
  - push      ：生成应用与书源产物，发布到 GitHub Release（同一 release 携带全部资产）

用法：
  .\update.ps1                                    # 等同 serve：启动 8765 服务（应用 + 书源）
  .\update.ps1 serve -Port 8765 -Apk D:\build\app-release.apk
  .\update.ps1 serve -GenerateOnly                # 只生成清单和改名后的 apk，不起服务
  .\update.ps1 serve -NoBookSource                # 只提供应用更新
  .\update.ps1 push                               # 发布应用到 GitHub Release（同时带书源包）
  .\update.ps1 push -Repo S123-ts/Legado-Slim -Tag 3.26123015 -Proxy http://127.0.0.1:7890
  .\update.ps1 push -NoBookSource                 # 只发应用
  .\update.ps1 booksource                         # 只生成书源在线包到 build\booksource-update
  .\update.ps1 booksource -SyncAssets -BumpVersion
  .\update.ps1 booksource -Source xxx.json -Version 12 -UpdateLogFile xxx.md

书源过滤规则（与 AGENTS.md 书源口径一致）：
  1. 只保留 bookSourceType = 0（内置书源硬约束）
  2. 剔除 DefaultData.kt 里 removedDefaultBookSourceUrls 登记的下架源
  3. 按 bookSourceUrl 去重，保留最后一条

产物：
  build\booksource-update\bookSources.json + booksource.json
  build\intranet-update\update.json + legado_<versionName>_<versionCode>.apk

注意：
  - booksource 的 -SyncAssets 会覆盖内置 assets，执行前请确认工作区干净
  - push 需要 GITHUB_TOKEN（classic 勾 repo 或 fine-grained 给 Contents: Read and write），
    只走环境变量，避免 token 进入命令行历史；没有 token 时只生成本地产物
#>
[CmdletBinding()]
param(
    [Parameter(Position = 0)]
    [ValidateSet("serve", "push", "booksource")]
    [string]$Action = "serve",
    [string]$RepoRoot = "",
    [string]$UpdateLogFile = "",
    [string]$Source = "",
    [int]$Version = 0,
    [switch]$SyncAssets,
    [switch]$BumpVersion,
    [string]$Apk = "",
    [long]$VersionCode = 0,
    [string]$VersionName = "",
    [switch]$GenerateOnly,
    [int]$Port = 8765,
    [string]$Repo = "",
    [string]$Tag = "",
    [string]$Proxy = "",
    [switch]$Draft,
    [switch]$NoBookSource
)

$ErrorActionPreference = "Stop"

function Write-Step([string]$message) {
    Write-Host ("[{0}] {1}" -f (Get-Date -Format "HH:mm:ss"), $message)
}

function Write-Fail([string]$message) {
    Write-Host $message -ForegroundColor Red
}

# ---------- 基础路径 ----------

if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    $RepoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot "..\..")).Path
}
if (-not (Test-Path -LiteralPath (Join-Path $RepoRoot "app\build.gradle"))) {
    throw "没有在 $RepoRoot 找到 app\build.gradle，请用 -RepoRoot 指定仓库根目录"
}
$RepoRoot = (Resolve-Path -LiteralPath $RepoRoot).Path
$Script:RepoRoot = $RepoRoot
$Script:AppDistDir = Join-Path $RepoRoot "build\intranet-update"
$Script:BookSourceDistDir = Join-Path $RepoRoot "build\booksource-update"

$Script:AppApkName = ""
$Script:AppJsonPath = ""
$Script:AppVersionName = ""
$Script:AppVersionCode = 0L
$Script:AppSize = 0L
$Script:AppSha256 = ""
$Script:AppUpdateLog = ""
$Script:AppStamp = ""

function Get-UtcMillis {
    return [long]([DateTime]::UtcNow - [DateTime]::new(1970, 1, 1, 0, 0, 0, [DateTimeKind]::Utc)).TotalMilliseconds
}

function Get-FileSha256([string]$path) {
    $sha = [System.Security.Cryptography.SHA256]::Create()
    $stream = [System.IO.File]::OpenRead($path)
    try {
        $hash = $sha.ComputeHash($stream)
    } finally {
        $stream.Dispose()
        $sha.Dispose()
    }
    return ([System.BitConverter]::ToString($hash) -replace "-", "").ToLower()
}

function Read-UpdateLog([string]$file) {
    $logFile = $file
    if ([string]::IsNullOrWhiteSpace($logFile)) {
        $logFile = Join-Path $RepoRoot "app\src\main\assets\updateLog.md"
    }
    if (Test-Path -LiteralPath $logFile) {
        return [System.IO.File]::ReadAllText($logFile).Trim()
    }
    Write-Step "没有找到更新日志 $logFile，清单里留空"
    return ""
}

# ---------- 书源包生成 ----------

function Build-BookSourcePackage {
    param([switch]$AllowAssetSync)

    $assetsFile = Join-Path $RepoRoot "app\src\main\assets\defaultData\bookSources.json"
    $sourcePath = $Source
    if ([string]::IsNullOrWhiteSpace($sourcePath)) {
        $scannerSource = "D:\Programs\legado-booksource-scanner\docs\legado-booksource\书源-可用-46条.json"
        if (Test-Path -LiteralPath $scannerSource) {
            $sourcePath = $scannerSource
        } else {
            # 扫描器程序已从磁盘移除，回退到内置清单作为发布源
            $sourcePath = $assetsFile
        }
    }
    if (-not (Test-Path -LiteralPath $sourcePath)) {
        throw "找不到书源产物：$sourcePath，请用 -Source 指定"
    }

    $defaultDataFile = Join-Path $RepoRoot "app\src\main\java\io\legado\app\help\DefaultData.kt"
    $localConfigFile = Join-Path $RepoRoot "app\src\main\java\io\legado\app\help\config\LocalConfig.kt"
    $distDir = $Script:BookSourceDistDir
    New-Item -ItemType Directory -Force -Path $distDir | Out-Null

    # 下架名单：从 DefaultData.kt 提取，作为唯一真源
    if (-not (Test-Path -LiteralPath $defaultDataFile)) {
        throw "找不到 $defaultDataFile"
    }
    $defaultSrc = [System.IO.File]::ReadAllText($defaultDataFile)
    $blockMatch = [regex]::Match($defaultSrc, '(?s)removedDefaultBookSourceUrls\s*=\s*setOf\((.*?)\n\s*\)')
    if (-not $blockMatch.Success) {
        throw "没能从 DefaultData.kt 提取 removedDefaultBookSourceUrls，请检查格式"
    }
    $removed = @{}
    foreach ($m in [regex]::Matches($blockMatch.Groups[1].Value, '"([^"]+)"')) {
        $removed[$m.Groups[1].Value] = $true
    }
    Write-Step ("下架名单 {0} 条（来自 DefaultData.kt）" -f $removed.Count)

    $sources = [System.IO.File]::ReadAllText($sourcePath) | ConvertFrom-Json
    Write-Step ("源产物 {0} 条：{1}" -f @($sources).Count, (Split-Path -Leaf $sourcePath))

    $kept = @()
    $dropType = 0
    $dropRemoved = 0
    $seen = @{}
    foreach ($s in $sources) {
        $type = [string]$s.bookSourceType
        if ($type -ne "0") { $dropType++; continue }
        $url = [string]$s.bookSourceUrl
        if ($removed.ContainsKey($url)) { $dropRemoved++; continue }
        if ($seen.ContainsKey($url)) { continue }
        $seen[$url] = $true
        $kept += $s
    }
    Write-Step ("过滤后 {0} 条（剔除 type!=0 共 {1}，下架源 {2}）" -f $kept.Count, $dropType, $dropRemoved)
    if ($kept.Count -eq 0) { throw "过滤后没有书源，终止" }

    # 内置书源编号：同一 URL 跨版本保持同一个编号
    $idMapFile = Join-Path $PSScriptRoot "builtin-ids.json"
    $idMap = @{}
    if (Test-Path -LiteralPath $idMapFile) {
        $saved = [System.IO.File]::ReadAllText($idMapFile) | ConvertFrom-Json
        foreach ($prop in $saved.PSObject.Properties) {
            $idMap[[string]$prop.Name] = [int]$prop.Value
        }
    } else {
        # 首次运行：用当前内置 assets 的 URL 顺序作为初始编号（1..N）
        if (Test-Path -LiteralPath $assetsFile) {
            $assetsSources = [System.IO.File]::ReadAllText($assetsFile) | ConvertFrom-Json
            $i = 1
            foreach ($s in $assetsSources) {
                $url = [string]$s.bookSourceUrl
                if (-not $idMap.ContainsKey($url)) { $idMap[$url] = $i }
                $i++
            }
        }
    }
    $maxId = 0
    foreach ($v in $idMap.Values) { if ($v -gt $maxId) { $maxId = $v } }

    $assigned = 0
    $reused = 0
    foreach ($s in $kept) {
        $url = [string]$s.bookSourceUrl
        if ($idMap.ContainsKey($url)) {
            $reused++
        } else {
            $maxId++
            $idMap[$url] = $maxId
            $assigned++
        }
        # 把编号写回书源对象；BookSource 实体无此字段，GSON 解析时会忽略
        $s | Add-Member -NotePropertyName "builtinId" -NotePropertyValue ([int]$idMap[$url]) -Force
    }
    Write-Step ("内置编号：沿用 {0}，新分配 {1}，最大编号 {2}" -f $reused, $assigned, $maxId)

    $idMapJson = ($idMap | ConvertTo-Json -Depth 3)
    if (-not (Test-Path -LiteralPath $idMapFile) -or
        ([System.IO.File]::ReadAllText($idMapFile) -ne $idMapJson)) {
        [System.IO.File]::WriteAllText($idMapFile, $idMapJson, (New-Object System.Text.UTF8Encoding($false)))
    }

    # 紧凑 JSON；单条时 ConvertTo-Json 会输出对象而非数组，统一包成数组
    $json = ($kept | ConvertTo-Json -Depth 20 -Compress)
    if (-not $json.TrimStart().StartsWith("[")) {
        $json = "[" + $json + "]"
    }
    $packagePath = Join-Path $distDir "bookSources.json"
    [System.IO.File]::WriteAllText($packagePath, $json, (New-Object System.Text.UTF8Encoding($false)))

    $bytes = [System.IO.File]::ReadAllBytes($packagePath)
    $sha256 = Get-FileSha256 $packagePath
    Write-Step ("包体积 {0} bytes，sha256 {1}" -f $bytes.Length, $sha256)

    # 版本：默认取内置版本戳 +1，也可 -Version 指定
    $ver = $Version
    if ($ver -le 0) {
        $lcSrc = [System.IO.File]::ReadAllText($localConfigFile)
        $vMatch = [regex]::Match($lcSrc, 'isLastVersion\((\d+),\s*"bookSourceVersion"\)')
        if (-not $vMatch.Success) {
            throw "没能从 LocalConfig.kt 读取 bookSourceVersion，请用 -Version 指定"
        }
        $ver = [int]$vMatch.Groups[1].Value + 1
    }
    Write-Step ("清单版本 version = $ver")

    $updateLog = Read-UpdateLog $UpdateLogFile
    $manifest = [ordered]@{
        version   = $ver
        count     = $kept.Count
        sha256    = $sha256
        fileName  = "bookSources.json"
        size      = $bytes.Length
        updateLog = $updateLog
        createdAt = Get-UtcMillis
    }
    $manifestPath = Join-Path $distDir "booksource.json"
    [System.IO.File]::WriteAllText(
        $manifestPath,
        ($manifest | ConvertTo-Json -Depth 5),
        (New-Object System.Text.UTF8Encoding($false))
    )
    Write-Step "书源清单：$manifestPath"

    if ($AllowAssetSync -and $SyncAssets) {
        $backupDir = Join-Path $distDir "backup"
        New-Item -ItemType Directory -Force -Path $backupDir | Out-Null
        $stamp = Get-Date -Format "yyyyMMdd-HHmmss"
        Copy-Item -LiteralPath $assetsFile -Destination (Join-Path $backupDir "bookSources-$stamp.json") -Force
        Write-Step "已备份原 assets 到 $backupDir"

        [System.IO.File]::WriteAllText($assetsFile, $json, (New-Object System.Text.UTF8Encoding($false)))
        Write-Step "已写回 assets：$assetsFile"

        if ($BumpVersion) {
            if (-not (Test-Path -LiteralPath $localConfigFile)) {
                throw "找不到 $localConfigFile，无法提升版本戳"
            }
            $lc = [System.IO.File]::ReadAllText($localConfigFile)
            $newVersion = $ver + 1
            $updated = [regex]::Replace(
                $lc,
                'isLastVersion\((\d+),\s*"bookSourceVersion"\)',
                ('isLastVersion(' + $newVersion + ', "bookSourceVersion")')
            )
            if ($updated -eq $lc) { throw "版本戳替换失败，请检查 LocalConfig.kt" }
            [System.IO.File]::WriteAllText($localConfigFile, $updated, (New-Object System.Text.UTF8Encoding($false)))
            Write-Step "bookSourceVersion：$ver -> $newVersion（请同步更新注释）"
        }
    }

    return @{
        Version      = $ver
        Count        = $kept.Count
        Sha256       = $sha256
        Size         = $bytes.Length
        UpdateLog    = $updateLog
        ManifestPath = $manifestPath
        PackagePath  = $packagePath
    }
}

# ---------- 应用清单生成 ----------

function Resolve-Aapt2 {
    $candidates = @()
    if ($env:AAPT2) { $candidates += $env:AAPT2 }
    $sdk = $env:ANDROID_HOME
    if ([string]::IsNullOrWhiteSpace($sdk)) { $sdk = $env:ANDROID_SDK_ROOT }
    if ([string]::IsNullOrWhiteSpace($sdk)) {
        $lp = Join-Path $RepoRoot "local.properties"
        if (Test-Path -LiteralPath $lp) {
            $line = Get-Content -LiteralPath $lp |
                Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
            if ($line) { $sdk = $line.Substring(8).Trim().Replace('\:', ':').Replace('\\', '\') }
        }
    }
    if (-not [string]::IsNullOrWhiteSpace($sdk)) {
        $btRoot = Join-Path $sdk "build-tools"
        if (Test-Path -LiteralPath $btRoot) {
            $versions = Get-ChildItem -LiteralPath $btRoot -Directory -ErrorAction SilentlyContinue |
                Where-Object { $_.Name -match '^\d+(\.\d+)+$' } |
                Sort-Object { [version]$_.Name } -Descending
            foreach ($v in $versions) { $candidates += (Join-Path $v.FullName "aapt2.exe") }
        }
    }
    foreach ($c in $candidates) {
        if ($c -and (Test-Path -LiteralPath $c)) { return $c }
    }
    return ""
}

function Get-VersionCodeFromApk([string]$apkPath) {
    $aapt2 = Resolve-Aapt2
    if ([string]::IsNullOrWhiteSpace($aapt2)) {
        Write-Step "找不到 aapt2，读不出 apk 的 versionCode；可设 AAPT2 环境变量，或直接传 -VersionCode"
        return [long]0
    }
    $badging = ""
    try {
        $badging = & $aapt2 dump badging $apkPath 2>$null | Select-Object -First 1
    } catch {
        $badging = ""
    }
    if ($badging -match "versionCode='([0-9]+)'") { return [long]$Matches[1] }
    Write-Step "aapt2 没能解析出 versionCode：$apkPath"
    return [long]0
}

function Get-VersionNameFromApk([string]$path) {
    $name = [System.IO.Path]::GetFileName($path)
    if ($name -match "(20\d{6}[0-9]{0,2})") { return $Matches[1] }
    if ($name -match "(3\.\d{6,})") { return $Matches[1] }
    return ""
}

function Find-LatestApk([string]$repo) {
    $roots = @(
        (Join-Path $repo "app\build\outputs\apk"),
        (Join-Path $repo "build\outputs\apk")
    )
    $found = New-Object System.Collections.ArrayList
    foreach ($root in $roots) {
        if (Test-Path -LiteralPath $root) {
            Get-ChildItem -LiteralPath $root -Recurse -Filter "*.apk" -File |
                Where-Object { $_.Name -notlike "*debug*" } |
                ForEach-Object { [void]$found.Add($_) }
        }
    }
    if ($found.Count -eq 0) { return "" }
    $latest = $found | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    return $latest.FullName
}

function Get-OutputMetadata([string]$apkPath) {
    $result = @{ versionName = ""; versionCode = [long]0 }
    $metaPath = Join-Path ([System.IO.Path]::GetDirectoryName($apkPath)) "output-metadata.json"
    if (-not (Test-Path -LiteralPath $metaPath)) { return $result }
    try {
        $meta = [System.IO.File]::ReadAllText($metaPath) | ConvertFrom-Json
        $element = $meta.elements | Select-Object -First 1
        if ($null -ne $element) {
            if ($element.versionName) { $result.versionName = [string]$element.versionName }
            if ($element.versionCode) { $result.versionCode = [long]$element.versionCode }
        }
    } catch {
        Write-Step "output-metadata.json 读取失败，改为推导版本号"
    }
    return $result
}

function Resolve-ApkPath {
    if (-not [string]::IsNullOrWhiteSpace($Apk)) {
        return (Resolve-Path -LiteralPath $Apk).Path
    }
    $found = Find-LatestApk $RepoRoot
    if ([string]::IsNullOrWhiteSpace($found)) { return "" }
    return (Resolve-Path -LiteralPath $found).Path
}

function Build-AppRelease {
    param([switch]$Force)

    $apkPath = Resolve-ApkPath
    if ([string]::IsNullOrWhiteSpace($apkPath)) {
        throw "没找到 release apk（app\build\outputs\apk），请先出包，或用 -Apk 指定文件"
    }

    $item = Get-Item -LiteralPath $apkPath
    $stamp = "{0}|{1}" -f $item.LastWriteTimeUtc.Ticks, $item.Length
    if (-not $Force -and $stamp -eq $Script:AppStamp -and (Test-Path -LiteralPath $Script:AppJsonPath)) {
        return $false
    }

    $metadata = Get-OutputMetadata $apkPath
    $verCode = $VersionCode
    $verName = $VersionName
    if ($verCode -le 0 -and $metadata.versionCode -gt 0) { $verCode = $metadata.versionCode }
    if ([string]::IsNullOrWhiteSpace($verName) -and -not [string]::IsNullOrWhiteSpace($metadata.versionName)) {
        $verName = $metadata.versionName
    }
    if ([string]::IsNullOrWhiteSpace($verName)) { $verName = Get-VersionNameFromApk $apkPath }
    if ([string]::IsNullOrWhiteSpace($verName)) {
        throw "无法解析版本名，请用 -VersionName 指定，例如 -VersionName 2026111601"
    }
    $verName = $verName.Trim()
    if ($verCode -le 0) { $verCode = Get-VersionCodeFromApk $apkPath }
    if ($verCode -le 0) {
        throw "versionCode 无法确定：请传 -VersionCode，或把 apk 同目录的 output-metadata.json 一起带上"
    }

    Write-Step "apk       : $apkPath"
    Write-Step "版本      : $verName (versionCode $verCode)"

    New-Item -ItemType Directory -Force -Path $Script:AppDistDir | Out-Null

    # 文件名带上 versionCode：同一小时内多次出包时 versionName 相同，只有 versionCode 不同
    $apkName = "legado_${verName}_${verCode}.apk"
    $apkTarget = Join-Path $Script:AppDistDir $apkName
    Copy-Item -LiteralPath $apkPath -Destination $apkTarget -Force

    $size = (Get-Item -LiteralPath $apkTarget).Length
    $sha256 = Get-FileSha256 $apkTarget
    $updateLog = Read-UpdateLog $UpdateLogFile

    $manifest = [ordered]@{
        versionName = $verName
        versionCode = $verCode
        apkName     = $apkName
        apkUrl      = ""
        size        = $size
        sha256      = $sha256
        updateLog   = $updateLog
        createdAt   = Get-UtcMillis
    }
    $json = $manifest | ConvertTo-Json -Depth 5
    $jsonPath = Join-Path $Script:AppDistDir "update.json"
    [System.IO.File]::WriteAllText($jsonPath, $json, (New-Object System.Text.UTF8Encoding($false)))

    $Script:AppApkName = $apkName
    $Script:AppJsonPath = $jsonPath
    $Script:AppVersionName = $verName
    $Script:AppVersionCode = $verCode
    $Script:AppSize = $size
    $Script:AppSha256 = $sha256
    $Script:AppUpdateLog = $updateLog
    $Script:AppStamp = $stamp

    Write-Step "体积      : $size bytes"
    Write-Step "sha256    : $sha256"
    Write-Step "清单      : $jsonPath"
    return $true
}

# ---------- 内网更新服务 ----------

function Send-Head($stream, [string]$status, [string]$contentType, [long]$length) {
    $head = "HTTP/1.1 $status`r`nContent-Type: $contentType`r`nContent-Length: $length`r`nCache-Control: no-store`r`nConnection: close`r`n`r`n"
    $headBytes = [System.Text.Encoding]::UTF8.GetBytes($head)
    $stream.Write($headBytes, 0, $headBytes.Length)
}

function Send-Text($stream, [string]$status, [string]$contentType, [string]$text) {
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($text)
    Send-Head $stream $status $contentType $bytes.Length
    $stream.Write($bytes, 0, $bytes.Length)
}

function Send-File($stream, [string]$path, [string]$contentType) {
    $length = (Get-Item -LiteralPath $path).Length
    Send-Head $stream "200 OK" $contentType $length
    $file = [System.IO.File]::OpenRead($path)
    $watch = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        $file.CopyTo($stream)
    } finally {
        $file.Dispose()
        $watch.Stop()
        $mb = $length / 1MB
        $seconds = $watch.Elapsed.TotalSeconds
        $rate = if ($seconds -gt 0) { $mb / $seconds } else { 0 }
        Write-Step ("发送 {0} 共 {1:N1} MB，用时 {2:N2}s，{3:N1} MB/s" -f [System.IO.Path]::GetFileName($path), $mb, $seconds, $rate)
    }
}

function Get-LanAddresses {
    $result = New-Object System.Collections.ArrayList
    try {
        $interfaces = [System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()
        foreach ($nic in $interfaces) {
            if ($nic.OperationalStatus -ne "Up") { continue }
            if ($nic.NetworkInterfaceType -eq "Loopback") { continue }
            foreach ($unicast in $nic.GetIPProperties().UnicastAddresses) {
                $address = $unicast.Address
                if ($address.AddressFamily -ne "InterNetwork") { continue }
                $text = $address.ToString()
                if ($text -notlike "127.*" -and $text -notlike "169.254.*") {
                    [void]$result.Add($text)
                }
            }
        }
    } catch {
        # 拿不到网卡信息不影响服务
    }
    if ($result.Count -eq 0) { [void]$result.Add("127.0.0.1") }
    return $result
}

function Invoke-Serve {
    $null = Build-AppRelease -Force

    if (-not $NoBookSource) {
        try {
            $null = Build-BookSourcePackage
        } catch {
            Write-Step "书源包生成失败（服务仍提供应用更新）：$($_.Exception.Message)"
        }
    }

    if ($GenerateOnly) {
        Write-Step "只生成产物，不启动服务"
        Write-Host ""
        Write-Host "产物目录：$($Script:AppDistDir)"
        Write-Host "  update.json      清单"
        Write-Host "  $($Script:AppApkName)  包（已改名）"
        if (-not $NoBookSource) {
            Write-Host "书源产物目录：$($Script:BookSourceDistDir)"
            Write-Host "  booksource.json  书源清单"
            Write-Host "  bookSources.json 书源包"
        }
        return
    }

    $listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Any, $Port)
    try {
        $listener.Start()
    } catch {
        throw "端口 $Port 无法监听（可能被占用或需要换端口），试试 -Port 18765"
    }

    $addresses = Get-LanAddresses
    Write-Host ""
    Write-Host "内网更新服务已启动（应用 + 书源），app 里填下面任意一个地址："
    foreach ($address in $addresses) {
        Write-Host ("  http://{0}:{1}" -f $address, $Port) -ForegroundColor Green
    }
    Write-Host ""
    Write-Host ("  应用清单: http://<地址>:{0}/update.json" -f $Port)
    Write-Host ("  书源清单: http://<地址>:{0}/booksource.json" -f $Port)
    Write-Host ("  apk     : http://<地址>:{0}/{1}" -f $Port, $Script:AppApkName)
    Write-Host "  出包或改书源后不用重启，app 下次检测会自动拿到新版本"
    Write-Host "  按 Ctrl+C 停止"
    Write-Host ""

    try {
        while ($true) {
            $client = $listener.AcceptTcpClient()
            $stream = $client.GetStream()
            try {
                $stream.ReadTimeout = 5000
                $stream.WriteTimeout = 120000
                $reader = [System.IO.StreamReader]::new($stream, [System.Text.Encoding]::ASCII, $false, 1024, $true)
                $requestLine = $reader.ReadLine()
                if ([string]::IsNullOrWhiteSpace($requestLine)) { continue }
                while ($true) {
                    $line = $reader.ReadLine()
                    if ([string]::IsNullOrWhiteSpace($line)) { break }
                }
                $parts = $requestLine.Split(" ")
                if ($parts.Length -lt 2) {
                    Send-Text $stream "400 Bad Request" "text/plain; charset=utf-8" "bad request"
                    continue
                }
                $rawPath = $parts[1]
                $path = ([System.Uri]::UnescapeDataString($rawPath)).Split("?")[0]
                if ($path -eq "/") { $path = "/index.html" }

                switch ($path) {
                    "/update.json" {
                        try {
                            $built = Build-AppRelease
                            if ($built) { Write-Step "检测到新包，清单已更新为 $($Script:AppVersionName)" }
                        } catch {
                            Write-Step "刷新应用清单失败（继续用上一份）：$($_.Exception.Message)"
                        }
                        Send-File $stream $Script:AppJsonPath "application/json; charset=utf-8"
                        Write-Step "GET update.json -> $($Script:AppVersionName) ($($Script:AppVersionCode))"
                    }
                    "/booksource.json" {
                        if ($NoBookSource) {
                            Send-Text $stream "404 Not Found" "text/plain; charset=utf-8" "not found"
                            Write-Step "GET booksource.json -> 404（已禁用书源）"
                        } else {
                            try {
                                $null = Build-BookSourcePackage
                            } catch {
                                Write-Step "刷新书源清单失败（继续用上一份）：$($_.Exception.Message)"
                            }
                            $bsManifest = Join-Path $Script:BookSourceDistDir "booksource.json"
                            if (Test-Path -LiteralPath $bsManifest) {
                                Send-File $stream $bsManifest "application/json; charset=utf-8"
                                Write-Step "GET booksource.json"
                            } else {
                                Send-Text $stream "404 Not Found" "text/plain; charset=utf-8" "not found"
                                Write-Step "GET booksource.json -> 404"
                            }
                        }
                    }
                    "/bookSources.json" {
                        $bsPackage = Join-Path $Script:BookSourceDistDir "bookSources.json"
                        if (-not $NoBookSource -and (Test-Path -LiteralPath $bsPackage)) {
                            Send-File $stream $bsPackage "application/json; charset=utf-8"
                            Write-Step "GET bookSources.json"
                        } else {
                            Send-Text $stream "404 Not Found" "text/plain; charset=utf-8" "not found"
                            Write-Step "GET bookSources.json -> 404"
                        }
                    }
                    "/index.html" {
                        $bsLine = "未启用"
                        $bsManifestPath = Join-Path $Script:BookSourceDistDir "booksource.json"
                        if (-not $NoBookSource -and (Test-Path -LiteralPath $bsManifestPath)) {
                            try {
                                $bsManifest = [System.IO.File]::ReadAllText($bsManifestPath) | ConvertFrom-Json
                                $bsLine = "版本 $($bsManifest.version)（$($bsManifest.count) 条）"
                            } catch {
                                $bsLine = "清单读取失败"
                            }
                        }
                        $html = @"
<!doctype html><html lang="zh"><meta charset="utf-8">
<title>legado 内网更新</title>
<body style="font-family:sans-serif;padding:24px">
<h2>legado 内网更新</h2>
<p>应用版本：$($Script:AppVersionName)（versionCode $($Script:AppVersionCode)）</p>
<p><a href="/$($Script:AppApkName)">$($Script:AppApkName)</a> · $($Script:AppSize) bytes</p>
<p>sha256: <code>$($Script:AppSha256)</code></p>
<p>书源：$bsLine · <a href="/booksource.json">booksource.json</a></p>
<pre style="white-space:pre-wrap">$($Script:AppUpdateLog)</pre>
</body></html>
"@
                        Send-Text $stream "200 OK" "text/html; charset=utf-8" $html
                    }
                    default {
                        $fileName = $path.TrimStart("/")
                        if ($fileName -eq $Script:AppApkName -and (Test-Path -LiteralPath $Script:AppJsonPath)) {
                            Send-File $stream (Join-Path $Script:AppDistDir $Script:AppApkName) "application/vnd.android.package-archive"
                            Write-Step "GET $fileName"
                        } else {
                            Send-Text $stream "404 Not Found" "text/plain; charset=utf-8" "not found"
                            Write-Step "GET $path -> 404"
                        }
                    }
                }
            } catch {
                # 单个连接出错不影响服务
            } finally {
                try { $client.Close() } catch { }
            }
        }
    } finally {
        $listener.Stop()
    }
}

# ---------- GitHub Release 发布 ----------

function Resolve-Repo([string]$repo, [string]$root) {
    if (-not [string]::IsNullOrWhiteSpace($repo)) {
        $text = $repo.Trim()
        if ($text -match "github\.com[:/]([^/]+)/([^/]+?)(\.git)?$") {
            return "$($Matches[1])/$($Matches[2])"
        }
        if ($text -match "^([^/\s]+)/([^/\s]+)$") {
            return "$($Matches[1])/$($Matches[2])"
        }
        throw "认不出仓库名：$repo，请写成 owner/repo"
    }
    if (Test-Path -LiteralPath (Join-Path $root ".git")) {
        $url = (& git -C $root remote get-url origin 2>$null)
        if ($LASTEXITCODE -eq 0 -and $url) {
            $text = $url.ToString().Trim()
            if ($text -match "github\.com[:/]([^/]+)/([^/]+?)(\.git)?$") {
                return "$($Matches[1])/$($Matches[2])"
            }
        }
    }
    throw "没拿到仓库地址，请用 -Repo owner/repo 指定"
}

function Invoke-Push {
    # 生成本地发布产物：应用清单 + apk，书源清单 + 包
    $null = Build-AppRelease -Force
    $jsonPath = $Script:AppJsonPath
    if (-not (Test-Path -LiteralPath $jsonPath)) { throw "没有生成 $jsonPath" }
    $manifest = [System.IO.File]::ReadAllText($jsonPath) | ConvertFrom-Json
    $apkName = [string]$manifest.apkName
    $apkPath = Join-Path $Script:AppDistDir $apkName
    if (-not (Test-Path -LiteralPath $apkPath)) { throw "没有生成 $apkPath" }

    $bsManifestPath = ""
    $bsPackagePath = ""
    if (-not $NoBookSource) {
        Write-Step "生成书源发布包…"
        $bs = Build-BookSourcePackage
        $bsManifestPath = $bs.ManifestPath
        $bsPackagePath = $bs.PackagePath
    }

    $resolvedRepo = Resolve-Repo $Repo $RepoRoot
    Write-Step "仓库      : $resolvedRepo"

    if ([string]::IsNullOrWhiteSpace($Tag)) { $Tag = [string]$manifest.versionName }
    Write-Step "tag       : $Tag (versionCode $($manifest.versionCode))"

    # token 只从环境变量读取，避免 token 出现在进程命令行与 shell 历史中
    $Token = ""
    if (-not [string]::IsNullOrWhiteSpace($env:GITHUB_TOKEN)) {
        $Token = $env:GITHUB_TOKEN
    } elseif (-not [string]::IsNullOrWhiteSpace($env:GH_TOKEN)) {
        $Token = $env:GH_TOKEN
    }

    if ([string]::IsNullOrWhiteSpace($Token)) {
        Write-Host ""
        Write-Host "没有可用的 GitHub token，本次只生成了本地文件：" -ForegroundColor Yellow
        Write-Host "  $jsonPath"
        Write-Host "  $apkPath"
        if (-not [string]::IsNullOrWhiteSpace($bsManifestPath)) {
            Write-Host "  $bsManifestPath"
            Write-Host "  $bsPackagePath"
        }
        Write-Host ""
        Write-Host "两种继续方式：" -ForegroundColor Yellow
        Write-Host "  1) 给一个 token 后重跑："
        Write-Host '       $env:GITHUB_TOKEN = "ghp_xxxx"; .\update.ps1 push'
        Write-Host "     生成地址 https://github.com/settings/tokens（classic 勾 repo）"
        Write-Host "  2) 网页手动发布："
        Write-Host "     打开 https://github.com/$resolvedRepo/releases/new"
        Write-Host "     Tag 填 $Tag，标题随意，正文贴 update.json 里的 updateLog"
        Write-Host "     把资产拖进 assets：update.json、$apkName"
        if (-not [string]::IsNullOrWhiteSpace($bsManifestPath)) {
            Write-Host "     （以及书源：booksource.json、bookSources.json）"
        }
        Write-Host "     勾选 Set as the latest release 后发布"
        Write-Host ""
        Write-Host "发布后 app 里的 GitHub 通道填 $resolvedRepo 即可检测到 $($manifest.versionName)"
        exit 2
    }

    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

    $apiBase = "https://api.github.com"
    $proxyArgs = @{}
    if (-not [string]::IsNullOrWhiteSpace($Proxy)) {
        $proxyArgs["Proxy"] = $Proxy
        Write-Step "走代理 $Proxy"
    }
    $headers = @{
        "Authorization"        = "Bearer $Token"
        "User-Agent"           = "legado-update-push"
        "Accept"               = "application/vnd.github+json"
        "X-GitHub-Api-Version" = "2022-11-28"
    }

    # 仓库可能改过名，以 API 返回的 full_name 为准
    try {
        $repoInfo = Invoke-RestMethod -Method Get -Uri "$apiBase/repos/$resolvedRepo" -Headers $headers -TimeoutSec 60 @proxyArgs
    } catch {
        Write-Fail "读取仓库失败：$($_.Exception.Message)"
        Write-Fail "确认 token 有效、有 repo（或 Contents: Read and write）权限，且仓库名正确"
        exit 1
    }
    $fullName = $repoInfo.full_name
    if ($fullName -ne $resolvedRepo) {
        Write-Step "仓库已改名，实际为 $fullName"
    }

    # 建或复用 release
    $releaseUrl = "$apiBase/repos/$fullName/releases"
    $existing = $null
    try {
        $existing = Invoke-RestMethod -Method Get -Uri "$releaseUrl/tags/$Tag" -Headers $headers -TimeoutSec 60 @proxyArgs -ErrorAction Stop
    } catch {
        $existing = $null
    }

    if ($null -ne $existing) {
        Write-Step "release 已存在，覆盖资产"
        $release = $existing
        $patch = @{ name = $Tag; body = [string]$manifest.updateLog } | ConvertTo-Json
        $patchBytes = [System.Text.Encoding]::UTF8.GetBytes($patch)
        try {
            Invoke-RestMethod -Method Patch -Uri "$releaseUrl/$($release.id)" -Headers $headers -Body $patchBytes -ContentType "application/json; charset=utf-8" -TimeoutSec 60 @proxyArgs | Out-Null
        } catch {
            Write-Step "更新 release 说明失败（不影响资产）：$($_.Exception.Message)"
        }
    } else {
        $body = @{
            tag_name         = $Tag
            name             = $Tag
            body             = [string]$manifest.updateLog
            draft            = [bool]$Draft
            prerelease       = $false
            target_commitish = "master"
        } | ConvertTo-Json
        $bodyBytes = [System.Text.Encoding]::UTF8.GetBytes($body)
        $release = Invoke-RestMethod -Method Post -Uri $releaseUrl -Headers $headers -Body $bodyBytes -ContentType "application/json; charset=utf-8" -TimeoutSec 60 @proxyArgs
        Write-Step "release 已创建: $($release.html_url)"
    }

    $releaseId = $release.id

    # 清掉旧资产（应用与书源资产一起清，避免 release 里堆两份包）
    $assets = Invoke-RestMethod -Method Get -Uri "$releaseUrl/$releaseId/assets" -Headers $headers -TimeoutSec 60 @proxyArgs
    foreach ($asset in $assets) {
        if ($asset.name -eq "update.json" -or $asset.name -like "legado_*.apk" -or
            $asset.name -eq "booksource.json" -or $asset.name -eq "bookSources.json") {
            Write-Step "删除旧资产 $($asset.name)"
            try {
                Invoke-RestMethod -Method Delete -Uri "$apiBase/repos/$fullName/releases/assets/$($asset.id)" -Headers $headers -TimeoutSec 60 @proxyArgs | Out-Null
            } catch {
                Write-Fail "删除 $($asset.name) 失败：$($_.Exception.Message)"
            }
        }
    }

    function Send-Asset([string]$name, [string]$path) {
        $size = (Get-Item -LiteralPath $path).Length
        Write-Step ("上传 {0} ({1:N1} MB)…" -f $name, ($size / 1MB))
        $url = "https://uploads.github.com/repos/$fullName/releases/$releaseId/assets?name=" + [uri]::EscapeDataString($name)
        $result = Invoke-RestMethod -Method Post -Uri $url -Headers $headers `
            -ContentType "application/octet-stream" -InFile $path -TimeoutSec 900 @proxyArgs
        Write-Step "已上传 $($result.name) ($($result.size) bytes)"
        return $result
    }

    $null = Send-Asset "update.json" $jsonPath
    $null = Send-Asset $apkName $apkPath
    if (-not [string]::IsNullOrWhiteSpace($bsManifestPath)) {
        $null = Send-Asset "booksource.json" $bsManifestPath
        $null = Send-Asset "bookSources.json" $bsPackagePath
    }

    # 验证
    if (-not $Draft) {
        try {
            $latest = Invoke-RestMethod -Method Get -Uri "$apiBase/repos/$fullName/releases/latest" -Headers $headers -TimeoutSec 60 @proxyArgs
            Write-Step "latest release = $($latest.tag_name)"
            if ($latest.tag_name -ne $Tag) {
                Write-Fail "注意：latest 当前指向 $($latest.tag_name)，不是 $Tag"
            }
        } catch {
            Write-Step "读取 latest 失败：$($_.Exception.Message)"
        }

        $checkUrl = "https://github.com/$fullName/releases/latest/download/update.json"
        try {
            $remote = Invoke-RestMethod -Method Get -Uri $checkUrl -TimeoutSec 60 @proxyArgs -Headers @{ "User-Agent" = "legado-update-push" }
            if ([long]$remote.versionCode -eq [long]$manifest.versionCode) {
                Write-Step "公网清单可读，versionCode $($remote.versionCode) 与本地一致"
            } else {
                Write-Fail "公网清单 versionCode $($remote.versionCode) 与本地 $($manifest.versionCode) 不一致"
            }
        } catch {
            Write-Fail "公网清单读取失败：$($_.Exception.Message)（CDN 可能还没刷新，稍后重试）"
        }
    }

    # 只保留本次 release；旧 release 连资产一起删除，旧 tag 保留供代码追溯
    if (-not $Draft) {
        try {
            $allReleases = Invoke-RestMethod -Method Get -Uri "$($releaseUrl)?per_page=100" -Headers $headers -TimeoutSec 60 @proxyArgs
            foreach ($old in @($allReleases)) {
                if ($old.id -eq $releaseId) { continue }
                Write-Step "删除旧版本 $($old.tag_name)"
                try {
                    Invoke-RestMethod -Method Delete -Uri "$releaseUrl/$($old.id)" -Headers $headers -TimeoutSec 60 @proxyArgs | Out-Null
                } catch {
                    Write-Fail "删除旧版本 $($old.tag_name) 失败：$($_.Exception.Message)"
                }
            }
        } catch {
            Write-Fail "读取旧版本列表失败：$($_.Exception.Message)"
        }
    }

    Write-Host ""
    Write-Host "发布完成" -ForegroundColor Green
    Write-Host "  release : https://github.com/$fullName/releases/tag/$Tag"
    Write-Host "  清单    : https://github.com/$fullName/releases/latest/download/update.json"
    Write-Host "  包      : https://github.com/$fullName/releases/latest/download/$apkName"
    if (-not [string]::IsNullOrWhiteSpace($bsManifestPath)) {
        Write-Host "  书源清单: https://github.com/$fullName/releases/latest/download/booksource.json"
    }
    Write-Host ""
    Write-Host "app 里「关于 → 检查更新 → GitHub」填 $fullName 即可"
}

# ---------- 入口 ----------

switch ($Action) {
    "booksource" {
        $null = Build-BookSourcePackage -AllowAssetSync
        Write-Host ""
        Write-Host "完成。产物目录：$($Script:BookSourceDistDir)"
        if (-not $SyncAssets) {
            Write-Host "如需写回内置 assets，加 -SyncAssets；若同时升版本戳，再加 -BumpVersion。"
        }
    }
    "serve" { Invoke-Serve }
    "push" { Invoke-Push }
}
