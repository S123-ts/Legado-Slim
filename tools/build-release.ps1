#Requires -Version 5.1
<#
出包包装脚本：把「签名、预检、验签、防覆盖归档」固化成命令（打包/发布仍由用户确认）。

用法：
    .\tools\build-release.ps1                     # 正式包：自动签名 + 预检 + apksigner 验签 + 归档 release\（默认跳过 lintVital，省约 5 分钟）
    .\tools\build-release.ps1 -Lint               # 同上，但跑完整 lintVital（发版前需要时用）
    .\tools\build-release.ps1 -LanUpdate          # 打包归档后确保内网 8765 更新服务在跑（无线更新一条命令）
    .\tools\build-release.ps1 -Fast               # 内测包：跳过 lintVital 与正式预检/验签/归档，仅构建并打印产物路径
    .\tools\build-release.ps1 -Fast -Profile      # 同时出 profile 报告，并打印耗时前 5 的任务
    .\tools\build-release.ps1 -Task compileAppDebugKotlin   # 日常编译 Kotlin（非打包任务，不走打包门禁）
    .\tools\build-release.ps1 -SkipPrecheck       # 排障专用：正式包跳过预检（仍强制签名与验签）

安全约束：
  - 正式包只归档到 release\<versionName>_<versionCode>\（目录已存在则报错防覆盖）。
  - 脚本默认不发布；只有显式传 -LanUpdate 才会启动/复用本机 8765 内网更新服务（仍不碰 GitHub Release）。
  - 签名密码从本地签名信息文件读取，仅传给 Gradle -P 参数，任何日志均不输出密码。

固定带 --parallel --build-cache。不启用 configuration-cache：versionCode 在配置阶段取当前时间，缓存会冻住版本号。
#>
[CmdletBinding()]
param(
    [switch]$Fast,
    [switch]$Lint,
    [switch]$LanUpdate,
    [switch]$ArmOnly,
    [switch]$Profile,
    [switch]$SkipPrecheck,
    [switch]$NoArchive,
    [string]$Task = ":app:assembleRelease",
    [string]$RepoRoot = "",
    [string]$SigningFile = "D:/Android/legado-signing/签名信息.txt"
)

$ErrorActionPreference = "Stop"

# 统一使用 JDK 17（默认 JDK 25 会报 Unsupported class file）
$jdk17 = "C:/Program Files/Java/jdk-17.0.20.1"
if (Test-Path -LiteralPath (Join-Path $jdk17 "bin\java.exe")) {
    $env:JAVA_HOME = $jdk17
}

if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    $RepoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot "..")).Path
}
$gradlew = Join-Path $RepoRoot "gradlew.bat"
if (-not (Test-Path -LiteralPath $gradlew)) {
    throw "没有找到 $gradlew，请用 -RepoRoot 指定仓库根目录"
}

function Write-Step([string]$message) {
    Write-Host ("[{0}] {1}" -f (Get-Date -Format "HH:mm:ss"), $message)
}

function Write-Warn([string]$message) {
    Write-Host ("[警告] {0}" -f $message) -ForegroundColor Yellow
}

function Write-Fail([string]$message) {
    Write-Host ("[拦截] {0}" -f $message) -ForegroundColor Red
}

function Read-SigningConfig([string]$path) {
    if (-not (Test-Path -LiteralPath $path)) {
        throw "找不到签名配置文件：$path"
    }
    $map = @{}
    foreach ($line in [System.IO.File]::ReadAllLines($path)) {
        if ($line -match '^\s*(keystore|alias|storepass|keypass)\s*[:=]\s*(.+?)\s*$') {
            $map[$Matches[1]] = $Matches[2].Trim().Trim('"').Trim("'")
        }
    }
    foreach ($k in @("keystore", "alias", "storepass", "keypass")) {
        if ([string]::IsNullOrWhiteSpace($map[$k])) { throw "签名配置缺少 $k 键：$path" }
    }
    $store = $map["keystore"]
    if (-not (Test-Path -LiteralPath $store)) {
        $candidate = Join-Path (Split-Path -Parent $path) $store
        if (Test-Path -LiteralPath $candidate) { $store = $candidate }
    }
    if (-not (Test-Path -LiteralPath $store)) { throw "找不到 keystore 文件（请检查签名配置中的 keystore 路径）" }
    return @{
        storeFile = (Resolve-Path -LiteralPath $store).Path
        alias     = $map["alias"]
        storePass = $map["storepass"]
        keyPass   = $map["keypass"]
    }
}

function Invoke-Precheck([string]$repo) {
    Write-Step "开始正式出包预检"

    # 1. updateLog 非空（文案质量由人确认，这里只防空文件）
    $logPath = Join-Path $repo "app\src\main\assets\updateLog.md"
    if (-not (Test-Path -LiteralPath $logPath)) {
        Write-Fail "缺少 updateLog.md：$logPath"
        return $false
    }
    $logText = [System.IO.File]::ReadAllText($logPath).Trim()
    if ($logText.Length -lt 10) {
        Write-Fail "updateLog.md 内容为空或过短，请先写好当前版本更新说明再出包"
        return $false
    }

    # 2. git 信息检查（git 不可用则降级为警告，不阻断）
    $gitCmd = Get-Command git -ErrorAction SilentlyContinue
    if ($null -ne $gitCmd) {
        Push-Location $repo
        try {
            $uncommitted = @(& git status --porcelain 2>$null)
            Write-Step ("工作区未提交状态条目：{0} 个（出包前请确认改动范围符合预期）" -f $uncommitted.Count)
            $ddChanged = @(& git status --porcelain -- "app/src/main/assets/defaultData/" 2>$null)
            $lcChanged = @(& git status --porcelain -- "app/src/main/java/io/legado/app/help/config/LocalConfig.kt" 2>$null)
            if ($ddChanged.Count -gt 0 -and $lcChanged.Count -eq 0) {
                Write-Warn "检测到 defaultData 有未提交改动，但 LocalConfig.kt 未改动。请人工确认对应内置版本戳是否已在上一提交提升，否则覆盖安装不会更新！"
            }
            $logStatus = @(& git status --porcelain -- "app/src/main/assets/updateLog.md" 2>$null)
            if ($logStatus.Count -eq 0) {
                Write-Warn "updateLog.md 相对 HEAD 无未提交改动，请确认本次出包更新说明已就绪。"
            }
        } finally {
            Pop-Location
        }
    } else {
        Write-Warn "未找到 git 命令，跳过未提交文件数与 defaultData 版本戳提示检查"
    }

    # 3. Room schema 硬门禁：DB version 对应的导出 JSON 必须已存在
    $dbFile = Join-Path $repo "app\src\main\java\io\legado\app\data\AppDatabase.kt"
    $dbText = [System.IO.File]::ReadAllText($dbFile)
    $m = [regex]::Match($dbText, '(?s)@Database\s*\(.*?\bversion\s*=\s*(\d+)')
    if (-not $m.Success) {
        Write-Fail "未能从 AppDatabase.kt 解析 @Database version"
        return $false
    }
    $dbVer = $m.Groups[1].Value
    $schemaFile = Join-Path $repo ("app\schemas\io.legado.app.data.AppDatabase\{0}.json" -f $dbVer)
    if (-not (Test-Path -LiteralPath $schemaFile)) {
        Write-Fail ("AppDatabase 版本为 {0}，但未找到导出的 schema：{1}。升版后须先编译生成该文件再出包。" -f $dbVer, $schemaFile)
        return $false
    }
    Write-Step ("Room schema 检查通过（DB version {0}，schema JSON 已存在）" -f $dbVer)
    return $true
}

function Resolve-ApkSigner([string]$repo) {
    $cmd = Get-Command "apksigner.bat" -ErrorAction SilentlyContinue
    if ($null -ne $cmd) { return $cmd.Source }
    $cmd = Get-Command "apksigner" -ErrorAction SilentlyContinue
    if ($null -ne $cmd) { return $cmd.Source }

    $sdkDir = $env:ANDROID_HOME
    $localProps = Join-Path $repo "local.properties"
    if (Test-Path -LiteralPath $localProps) {
        foreach ($line in [System.IO.File]::ReadAllLines($localProps)) {
            if ($line -match '^\s*sdk\.dir\s*=\s*(.+?)\s*$') {
                $raw = $Matches[1]
                $raw = $raw.Replace('\:', ':').Replace('\\', '\')
                $sdkDir = $raw
                break
            }
        }
    }
    if ([string]::IsNullOrWhiteSpace($sdkDir)) { return "" }
    $btRoot = Join-Path $sdkDir "build-tools"
    if (-not (Test-Path -LiteralPath $btRoot)) { return "" }
    $candidates = Get-ChildItem -LiteralPath $btRoot -Directory |
        Sort-Object { [version]($_.Name -replace '[^0-9.].*$', '') } -Descending
    foreach ($dir in $candidates) {
        $p = Join-Path $dir.FullName "apksigner.bat"
        if (Test-Path -LiteralPath $p) { return $p }
    }
    return ""
}

# "1m 20.35s" / "350ms" / "2.5s" -> 秒
function ConvertTo-Seconds([string]$text) {
    $total = 0.0
    foreach ($m in [regex]::Matches($text, '(\d+(?:[.,]\d+)?)\s*(ms|s|m|h)')) {
        $v = [double]($m.Groups[1].Value.Replace(',', '.'))
        switch ($m.Groups[2].Value) {
            'ms' { $total += $v / 1000 }
            's' { $total += $v }
            'm' { $total += $v * 60 }
            'h' { $total += $v * 3600 }
        }
    }
    return $total
}

# profile html 是唯一的逐任务耗时来源，格式变了就只打印路径，不硬猜
function Show-ProfileTop([string]$repo) {
    $dir = Join-Path $repo "build\reports\profile"
    if (-not (Test-Path -LiteralPath $dir)) {
        Write-Host "没有找到 profile 报告目录：$dir"
        return
    }
    $report = Get-ChildItem -LiteralPath $dir -Filter "*.html" -File |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($null -eq $report) {
        Write-Host "profile 目录里还没有 html 报告"
        return
    }
    Write-Host ""
    Write-Step "profile 报告：$($report.FullName)"
    $tasks = @()
    try {
        $html = [System.IO.File]::ReadAllText($report.FullName)
        foreach ($row in [regex]::Matches($html, '(?s)<tr[^>]*>(.*?)</tr>')) {
            $cells = @([regex]::Matches($row.Groups[1].Value, '(?s)<td[^>]*>(.*?)</td>') |
                ForEach-Object { ($_.Groups[1].Value -replace '<[^>]+>', '').Trim() })
            if ($cells.Count -lt 2) { continue }
            $name = $cells[0]
            if ($name -notmatch ':') { continue }
            $seconds = 0.0
            foreach ($c in $cells) { $seconds += (ConvertTo-Seconds $c) }
            if ($seconds -le 0) { continue }
            $tasks += [pscustomobject]@{ Task = $name; Seconds = $seconds }
        }
    } catch {
        $tasks = @()
    }
    if ($tasks.Count -eq 0) {
        Write-Host "（报告已生成，但没解析出任务耗时，直接打开上面那个 html 看）"
        return
    }
    Write-Host "耗时前 5 的任务："
    $tasks | Sort-Object Seconds -Descending | Select-Object -First 5 |
        ForEach-Object { Write-Host ("  {0,-52} {1,8:N1}s" -f $_.Task, $_.Seconds) }
}

function Show-Apk([string]$repo) {
    $metaPath = Join-Path $repo "app\build\outputs\apk\app\release\output-metadata.json"
    if (-not (Test-Path -LiteralPath $metaPath)) { return $null }
    try {
        $meta = [System.IO.File]::ReadAllText($metaPath) | ConvertFrom-Json
        $element = $meta.elements | Select-Object -First 1
        if ($null -eq $element) { return $null }
        $apk = Join-Path (Split-Path -Parent $metaPath) ([string]$element.outputFile)
        $sizeMb = if (Test-Path -LiteralPath $apk) { [math]::Round((Get-Item -LiteralPath $apk).Length / 1MB, 1) } else { 0 }
        Write-Host ""
        Write-Step ("产物：{0}  {1} (versionCode {2}, {3} MB)" -f $apk, $element.versionName, $element.versionCode, $sizeMb)
        return @{
            apkPath     = $apk
            metaPath    = $metaPath
            versionName = [string]$element.versionName
            versionCode = [string]$element.versionCode
            fileName    = [string]$element.outputFile
        }
    } catch {
        return $null
    }
}

$isReleasePackage = (-not $Fast) -and ($Task -match 'assemble.*Release')
$gradleArgs = @("--console=plain", "--parallel", "--build-cache")

if ($Fast) {
    $gradleArgs = @("-PfastRelease=true") + $gradleArgs
    Write-Step "Fast 模式：跳过 lintVital 与正式预检/验签/归档（仅用于内测）"
} elseif (-not $Lint) {
    $gradleArgs = @("-PfastRelease=true") + $gradleArgs
    Write-Step "跳过 lintVital（省约 5 分钟）；需要完整 lint 检查时加 -Lint"
}
if ($ArmOnly) {
    $gradleArgs += "-ParmOnly=true"
    Write-Step "ArmOnly：只打 arm64-v8a/armeabi-v7a 原生库（不含 x86/x86_64）"
}

if ($isReleasePackage) {
    $sign = Read-SigningConfig $SigningFile
    Write-Step ("已加载签名配置：storeFile={0}, alias={1}（密码已隐藏）" -f $sign.storeFile, $sign.alias)
    $gradleArgs += @(
        ("-PRELEASE_STORE_FILE=" + $sign.storeFile),
        ("-PRELEASE_STORE_PASSWORD=" + $sign.storePass),
        ("-PRELEASE_KEY_ALIAS=" + $sign.alias),
        ("-PRELEASE_KEY_PASSWORD=" + $sign.keyPass)
    )
    if (-not $SkipPrecheck) {
        if (-not (Invoke-Precheck $RepoRoot)) {
            Write-Fail "出包预检未通过，已中止（未开始 Gradle 构建）。"
            exit 2
        }
    } else {
        Write-Warn "已指定 -SkipPrecheck，跳过出包预检（仅排障使用）"
    }
}

$gradleArgs += $Task
if ($Profile) { $gradleArgs += "--profile" }

$displayArgs = $gradleArgs | ForEach-Object {
    if ($_ -like "-PRELEASE_*PASSWORD=*") { "-PRELEASE_*PASSWORD=***" } else { $_ }
}
Write-Step ("gradlew {0}" -f ($displayArgs -join " "))

$start = Get-Date
Push-Location $RepoRoot
try {
    & $gradlew @gradleArgs
    $exitCode = $LASTEXITCODE
} finally {
    Pop-Location
}
$seconds = ((Get-Date) - $start).TotalSeconds
$elapsed = "{0}m {1:D2}s" -f [int][math]::Floor($seconds / 60), [int][math]::Floor($seconds % 60)

if ($exitCode -ne 0) {
    Write-Host ""
    Write-Fail ("构建失败（exit {0}），总耗时 {1}" -f $exitCode, $elapsed)
    exit $exitCode
}

Write-Step "构建成功，总耗时 $elapsed"
if ($Profile) { Show-ProfileTop $RepoRoot }
$apkInfo = Show-Apk $RepoRoot

if ($isReleasePackage -and $null -ne $apkInfo) {
    if (-not (Test-Path -LiteralPath $apkInfo.apkPath)) {
        Write-Fail "找不到构建出的 APK：$($apkInfo.apkPath)"
        exit 3
    }

    # apksigner 验签：未签名包在这里直接拦截，绝不流出
    $apksigner = Resolve-ApkSigner $RepoRoot
    if ([string]::IsNullOrWhiteSpace($apksigner)) {
        Write-Fail "未找到 apksigner.bat（请检查 local.properties 的 sdk.dir 下 build-tools），拒绝归档未验证签名的包"
        exit 3
    }
    $verifyOut = & $apksigner verify $apkInfo.apkPath 2>&1
    if ($LASTEXITCODE -ne 0) {
        Write-Fail "apksigner 验签失败，产物未签名或签名无效，拒绝归档："
        Write-Host ($verifyOut | Out-String)
        exit 3
    }
    Write-Step "apksigner 验签通过（APK 已正确签名）"

    if (-not $NoArchive) {
        $archiveDir = Join-Path $RepoRoot ("release\{0}_{1}" -f $apkInfo.versionName, $apkInfo.versionCode)
        if (Test-Path -LiteralPath $archiveDir) {
            Write-Fail "归档目录已存在（防覆盖保护）：$archiveDir。请确认后手动移走旧目录，或加 -NoArchive。"
            exit 4
        }
        New-Item -ItemType Directory -Path $archiveDir | Out-Null
        $dstApk = Join-Path $archiveDir $apkInfo.fileName
        Copy-Item -LiteralPath $apkInfo.apkPath -Destination $dstApk
        Copy-Item -LiteralPath $apkInfo.metaPath -Destination (Join-Path $archiveDir "output-metadata.json")
        $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $dstApk).Hash.ToLowerInvariant()
        $size = (Get-Item -LiteralPath $dstApk).Length
        $shaLine = "{0}  {1}" -f $hash, $apkInfo.fileName
        [System.IO.File]::WriteAllText((Join-Path $archiveDir "SHA256SUMS.txt"), $shaLine + "`r`n", [System.Text.Encoding]::ASCII)
        Write-Step ("已归档到：{0}（{1} 字节，SHA-256 {2}）" -f $archiveDir, $size, $hash)
        Write-Host ""
        Write-Host "后续发布须由你确认后手动执行（本脚本不会自动发布）："
        Write-Host ("  1. 内网更新：先确认 8765 服务在跑，再用 tools/intranet-update/serve-update.ps1 指定 -Apk 为上述目录内的 APK 路径（同目录已备 output-metadata.json）")
        Write-Host ("  2. 外网更新：tools/intranet-update/push-github.ps1（目标仓 S123-ts/Legado-Slim，与代码仓 origin 不同，需单独确认）")
    } else {
        Write-Step "已指定 -NoArchive，跳过归档；APK 保留在 build 输出目录"
    }

    if ($LanUpdate) {
        $serveScript = Join-Path $RepoRoot "tools\intranet-update\serve-update.ps1"
        $manifestUrl = "http://127.0.0.1:8765/update.json"
        function Get-ManifestVersionCode {
            try {
                $req = [System.Net.HttpWebRequest]::Create($manifestUrl)
                $req.Timeout = 1500
                $resp = $req.GetResponse()
                try {
                    $reader = New-Object System.IO.StreamReader($resp.GetResponseStream())
                    $json = $reader.ReadToEnd() | ConvertFrom-Json
                    return [string]$json.versionCode
                } finally { $resp.Close() }
            } catch { return "" }
        }
        $current = Get-ManifestVersionCode
        $needStart = $false
        if ([string]::IsNullOrEmpty($current)) {
            $needStart = $true
        } elseif ($current -ne [string]$apkInfo.versionCode) {
            # 运行中的服务固定了旧 APK（-Apk 模式），重启为自动扫描最新包模式
            Write-Step ("8765 服务当前清单 versionCode {0} 与本次 {1} 不一致，重启为自动扫描模式" -f $current, $apkInfo.versionCode)
            $listener = Get-NetTCPConnection -LocalPort 8765 -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
            if ($null -ne $listener) {
                Stop-Process -Id $listener.OwningProcess -Force -ErrorAction SilentlyContinue
                Start-Sleep -Milliseconds 600
            }
            $needStart = $true
        }
        if ($needStart) {
            Start-Process -FilePath "powershell.exe" -ArgumentList @(
                "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $serveScript, "-Port", "8765"
            ) -WindowStyle Hidden
            for ($i = 0; $i -lt 20; $i++) {
                Start-Sleep -Milliseconds 500
                $current = Get-ManifestVersionCode
                if ($current -eq [string]$apkInfo.versionCode) { break }
            }
        }
        if ($current -eq [string]$apkInfo.versionCode) {
            $lanIp = (Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
                Where-Object { $_.IPAddress -notlike "127.*" -and $_.IPAddress -notlike "169.254.*" } |
                Select-Object -First 1).IPAddress
            if ([string]::IsNullOrWhiteSpace($lanIp)) { $lanIp = "127.0.0.1" }
            Write-Step ("内网更新已就绪：http://{0}:8765 （清单 versionCode {1}，服务常驻自动扫描新包）" -f $lanIp, $apkInfo.versionCode)
        } else {
            Write-Warn ("8765 服务未就绪或清单版本不匹配（当前 {0}），请手动检查：{1}" -f $current, $serveScript)
        }
    }
}
