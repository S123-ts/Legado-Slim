#Requires -Version 5.1
<#
内网日志接收服务

用法（在电脑上运行，手机和电脑在同一个局域网）：
    .\serve-logs.ps1
    .\serve-logs.ps1 -Port 8766 -LogDir D:\legado-logs
    .\serve-logs.ps1 -Token mysecret        # 用固定口令，不写则每次随机生成

脚本会：
1. 在 -BindAddress:<Port> 收 POST，body 就是 zip 原始字节，文件名取 X-File-Name 头
   -BindAddress 默认取本机第一个私网 IPv4（不是 0.0.0.0），只有显式传
   -BindAddress 0.0.0.0 才会监听所有网卡
2. 落盘到 -LogDir（默认脚本目录下的 logs），重名自动加序号
3. 返回 {"url":"...","file":"...","size":...}，手机端会把这个 url 显示出来
4. 浏览器打开 http://<地址>:<Port>/?token=<口令> 能看到收到的日志列表

鉴权：启动时生成（或用 -Token 指定）一个口令，所有请求都要带
?token=<口令> 或 X-Auth-Token 头，否则返回 401。口令放在 URL 里，
手机端「上传日志」把启动时打印的地址整个粘进去就能用，App 不用改。
确实不要口令时传 -NoToken（仅限完全可信的局域网）。
#>
[CmdletBinding()]
param(
    [int]$Port = 8766,
    [string]$LogDir = "",
    [string]$BindAddress = "",
    [string]$Token = "",
    [switch]$NoToken
)

$ErrorActionPreference = "Stop"

$Script:MaxBytes = 64MB

# 口令：显式 -NoToken 才放行无鉴权；否则没给 -Token 就随机生成一个
if ($NoToken) {
    $Token = ""
} elseif ([string]::IsNullOrWhiteSpace($Token)) {
    $bytes = New-Object byte[] 12
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    $Token = -join ($bytes | ForEach-Object { $_.ToString("x2") })
}
$TokenQuery = ""
if (-not [string]::IsNullOrEmpty($Token)) {
    $TokenQuery = "?token=$([Uri]::EscapeDataString($Token))"
}

if ([string]::IsNullOrWhiteSpace($LogDir)) {
    $LogDir = Join-Path $PSScriptRoot "logs"
}
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null
$Script:LogDir = (Resolve-Path -LiteralPath $LogDir).Path

function Write-Step([string]$message) {
    Write-Host ("[{0}] {1}" -f (Get-Date -Format "HH:mm:ss"), $message)
}

# 逐字节读到行尾。不能直接用 StreamReader：它会把后面的请求体一起读进缓冲区
# 鉴权前就会走到这里，必须大小写/总长都设上限，防止未认证连接用超长行耗尽内存
function Read-RawLine($stream, [int]$maxBytes = 8192) {
    $script:RawLineTooLong = $false
    $bytes = New-Object System.Collections.Generic.List[byte]
    $one = New-Object byte[] 1
    while ($true) {
        $read = $stream.Read($one, 0, 1)
        if ($read -le 0) {
            if ($bytes.Count -eq 0) { return $null }
            break
        }
        if ($one[0] -eq 10) { break }
        if ($one[0] -ne 13) {
            if ($bytes.Count -ge $maxBytes) {
                $script:RawLineTooLong = $true
                return $null
            }
            [void]$bytes.Add($one[0])
        }
    }
    return [System.Text.Encoding]::ASCII.GetString($bytes.ToArray())
}

function Get-TargetPath([string]$rawName) {
    $name = ""
    if (-not [string]::IsNullOrWhiteSpace($rawName)) {
        $name = [System.Uri]::UnescapeDataString($rawName.Trim())
        $name = [System.IO.Path]::GetFileName($name)
        $name = $name -replace "[^A-Za-z0-9._-]", "_"
    }
    # 清洗后没有字母数字（例如纯中文名被剥成一片下划线）就用上传时间当名字
    $stem = $name.ToLower() -replace "\.zip$", ""
    if ([string]::IsNullOrWhiteSpace($stem) -or -not ($stem -match "[a-z0-9]")) {
        $name = "upload-{0}.zip" -f (Get-Date -Format "yyyyMMdd-HHmmss")
    }
    if (-not $name.ToLower().EndsWith(".zip")) { $name = "$name.zip" }
    $target = Join-Path $Script:LogDir $name
    if (Test-Path -LiteralPath $target) {
        $base = [System.IO.Path]::GetFileNameWithoutExtension($name)
        $ext = [System.IO.Path]::GetExtension($name)
        $index = 1
        while (Test-Path -LiteralPath $target) {
            $target = Join-Path $Script:LogDir ("{0}-{1}{2}" -f $base, $index, $ext)
            $index++
        }
    }
    return $target
}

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
    try {
        $file.CopyTo($stream)
    } finally {
        $file.Dispose()
    }
}

function Get-LanAddresses() {
    $result = New-Object System.Collections.ArrayList
    try {
        $interfaces = [System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()
        foreach ($nic in $interfaces) {
            if ($nic.OperationalStatus -ne "Up") { continue }
            if ($nic.NetworkInterfaceType -eq "Loopback") { continue }
            foreach ($unicast in $nic.GetIPProperties().UnicastAddresses) {
                $address = $unicast.Address
                if ($address.AddressFamily -ne "InterNetwork") { continue }
                $octets = $address.GetAddressBytes()
                $isPrivate = $octets[0] -eq 10 -or
                    ($octets[0] -eq 172 -and $octets[1] -ge 16 -and $octets[1] -le 31) -or
                    ($octets[0] -eq 192 -and $octets[1] -eq 168)
                if (-not $isPrivate) { continue }
                [void]$result.Add($address.ToString())
            }
        }
    } catch {
        # 拿不到网卡信息不影响服务
    }
    if ($result.Count -eq 0) { [void]$result.Add("127.0.0.1") }
    return $result
}

$addresses = Get-LanAddresses
if ([string]::IsNullOrWhiteSpace($BindAddress)) {
    # 默认只监听本机内网地址，避免整块网卡对外裸奔
    $BindAddress = $addresses[0]
}
$bindIp = $null
if ($BindAddress -eq "0.0.0.0" -or $BindAddress -eq "*" -or $BindAddress -eq "any") {
    $bindIp = [System.Net.IPAddress]::Any
} else {
    $parsedIp = $null
    if (-not [System.Net.IPAddress]::TryParse($BindAddress, [ref]$parsedIp)) {
        throw "-BindAddress 不是合法 IP：$BindAddress"
    }
    $bindIp = $parsedIp
}

$listener = [System.Net.Sockets.TcpListener]::new($bindIp, $Port)
try {
    $listener.Start()
} catch {
    throw "端口 $Port 无法在 $BindAddress 监听（可能被占用），试试 -Port 18766"
}

Write-Host ""
Write-Host ("内网日志接收服务已启动（监听 {0}:{1}），app 里「关于 → 上传日志」填下面这个地址：" -f $BindAddress, $Port)
if ($bindIp.Equals([System.Net.IPAddress]::Any)) {
    Write-Host "  警告：监听 0.0.0.0，所有网卡都可达，只应在完全可信的局域网使用" -ForegroundColor Yellow
    foreach ($address in $addresses) {
        Write-Host ("  http://{0}:{1}/logs{2}" -f $address, $Port, $TokenQuery) -ForegroundColor Green
    }
} else {
    Write-Host ("  http://{0}:{1}/logs{2}" -f $BindAddress, $Port, $TokenQuery) -ForegroundColor Green
}
Write-Host ""
Write-Host ("  收件目录: {0}" -f $Script:LogDir)
Write-Host ("  列表页面: http://{0}:{1}/{2}" -f $BindAddress, $Port, $TokenQuery)
if ([string]::IsNullOrEmpty($Token)) {
    Write-Host "  鉴权: 已关闭（-NoToken），任何能连上的人都能传/下日志" -ForegroundColor Yellow
} else {
    Write-Host ("  鉴权: 需要 ?token={0} 或 X-Auth-Token 头" -f $Token) -ForegroundColor DarkGray
}
Write-Host "  按 Ctrl+C 停止"
Write-Host ""

try {
    while ($true) {
        $client = $listener.AcceptTcpClient()
        $stream = $client.GetStream()
        try {
            $stream.ReadTimeout = 15000
            $stream.WriteTimeout = 120000
            $requestLine = Read-RawLine $stream
            if ($script:RawLineTooLong) {
                Send-Text $stream "431 Request Header Fields Too Large" "text/plain; charset=utf-8" "请求行过长"
                continue
            }
            if ([string]::IsNullOrWhiteSpace($requestLine)) { continue }

            $headers = @{}
            $headerBytes = $requestLine.Length
            $headerTooLarge = $false
            while ($true) {
                $line = Read-RawLine $stream
                # 内层 continue 只会重开本循环，因此用标志位跳出后再断开连接
                if ($script:RawLineTooLong -or $headerBytes -gt 65536) {
                    $headerTooLarge = $true
                    break
                }
                if ([string]::IsNullOrWhiteSpace($line)) { break }
                $headerBytes += $line.Length
                $index = $line.IndexOf(":")
                if ($index -gt 0) {
                    $key = $line.Substring(0, $index).Trim().ToLower()
                    $headers[$key] = $line.Substring($index + 1).Trim()
                }
            }
            if ($headerTooLarge) {
                Send-Text $stream "431 Request Header Fields Too Large" "text/plain; charset=utf-8" "请求头过大"
                continue
            }

            $parts = $requestLine.Split(" ")
            $method = ""
            if ($parts.Length -ge 1) { $method = $parts[0].ToUpper() }
            $rawPath = "/"
            if ($parts.Length -ge 2) { $rawPath = $parts[1] }
            $path = ([System.Uri]::UnescapeDataString($rawPath)).Split("?")[0]

            # 口令从 ?token= 或 X-Auth-Token 头取，两者都可以（URL 带口令手机端不用改）
            $provided = ""
            $queryIndex = $rawPath.IndexOf("?")
            if ($queryIndex -ge 0) {
                foreach ($pair in $rawPath.Substring($queryIndex + 1).Split("&")) {
                    $kv = $pair.Split([char]'=', 2)
                    if ($kv.Length -eq 2 -and $kv[0] -eq "token") {
                        $provided = [System.Uri]::UnescapeDataString($kv[1])
                    }
                }
            }
            if ([string]::IsNullOrEmpty($provided) -and $headers.ContainsKey("x-auth-token")) {
                $provided = $headers["x-auth-token"]
            }
            if (-not [string]::IsNullOrEmpty($Token) -and $provided -cne $Token) {
                Send-Text $stream "401 Unauthorized" "text/plain; charset=utf-8" "缺少或错误的 token，用启动时打印的地址（带 ?token=）"
                Write-Step ("拒绝未授权请求 {0} {1}" -f $method, $path)
                continue
            }

            $hostHeader = "127.0.0.1:$Port"
            if ($headers.ContainsKey("host")) {
                $candidate = $headers["host"]
                # Host 会拼进 JSON 返回值，只放行合法字符，避免引号/花括号破坏响应结构
                if ($candidate.Length -le 253 -and $candidate -cmatch '^[A-Za-z0-9.:\-\[\]_]+$') {
                    $hostHeader = $candidate
                }
            }
            $baseUrl = "http://$hostHeader"

            if ($method -eq "POST") {
                if ($headers.ContainsKey("transfer-encoding")) {
                    Send-Text $stream "411 Length Required" "text/plain; charset=utf-8" "需要 Content-Length，不支持 chunked"
                    continue
                }
                $length = [long]0
                if ($headers.ContainsKey("content-length")) {
                    $length = [long]$headers["content-length"]
                }
                if ($length -le 0) {
                    Send-Text $stream "400 Bad Request" "text/plain; charset=utf-8" "请求体为空"
                    continue
                }
                if ($length -gt $Script:MaxBytes) {
                    Send-Text $stream "413 Payload Too Large" "text/plain; charset=utf-8" ("超过上限 {0} 字节" -f $Script:MaxBytes)
                    continue
                }

                $target = Get-TargetPath $headers["x-file-name"]
                $written = [long]0
                $buffer = New-Object byte[] 8192
                $fileStream = [System.IO.File]::Create($target)
                try {
                    while ($written -lt $length) {
                        $need = [Math]::Min($buffer.Length, $length - $written)
                        $read = $stream.Read($buffer, 0, [int]$need)
                        if ($read -le 0) { break }
                        $fileStream.Write($buffer, 0, $read)
                        $written += $read
                    }
                } finally {
                    $fileStream.Dispose()
                    # 断连或读超时抛异常时走外层 catch，这里兜底删除半成品，避免占用正式文件名
                    if ($written -lt $length) {
                        Remove-Item -LiteralPath $target -Force -ErrorAction SilentlyContinue
                    }
                }

                if ($written -lt $length) {
                    Send-Text $stream "500 Internal Server Error" "text/plain; charset=utf-8" ("请求体不完整 {0}/{1}" -f $written, $length)
                    Write-Step ("POST 失败，只收到 {0}/{1} 字节" -f $written, $length)
                    continue
                }

                $fileName = [System.IO.Path]::GetFileName($target)
                # 返回的下载链接带上口令，手机端点开就能直接下
                $link = "{0}/logs/{1}{2}" -f $baseUrl, $fileName, $TokenQuery
                $json = '{{"url":"{0}","file":"{1}","size":{2}}}' -f $link, $fileName, $written
                Send-Text $stream "200 OK" "application/json; charset=utf-8" $json
                Write-Step ("收到日志 {0}  {1} bytes" -f $fileName, $written)
                continue
            }

            if ($path -eq "/" -or $path -eq "/index.html") {
                $items = Get-ChildItem -LiteralPath $Script:LogDir -Filter "*.zip" -File |
                    Sort-Object LastWriteTime -Descending |
                    Select-Object -First 50
                $rows = ""
                foreach ($item in $items) {
                    $rows += ('<li><a href="/logs/{0}{1}">{0}</a> · {2} bytes · {3}</li>' -f $item.Name, $TokenQuery, $item.Length, $item.LastWriteTime.ToString("yyyy-MM-dd HH:mm"))
                }
                $html = '<!doctype html><html lang="zh"><meta charset="utf-8"><title>legado 内网日志</title><body style="font-family:sans-serif;padding:24px"><h2>legado 内网日志</h2><p>收件目录：' + $Script:LogDir + '</p><ul>' + $rows + '</ul></body></html>'
                Send-Text $stream "200 OK" "text/html; charset=utf-8" $html
                continue
            }

            if ($path -like "/logs/*") {
                $fileName = [System.Uri]::UnescapeDataString($path.Substring(6))
                $fileName = [System.IO.Path]::GetFileName($fileName)
                # 只放行 zip，避免借 /logs/ 读到收件目录里的其他文件
                if ($fileName -notlike "*.zip") {
                    Send-Text $stream "404 Not Found" "text/plain; charset=utf-8" "not found"
                    continue
                }
                $target = Join-Path $Script:LogDir $fileName
                if (Test-Path -LiteralPath $target) {
                    Send-File $stream $target "application/zip"
                    Write-Step "GET logs/$fileName"
                } else {
                    Send-Text $stream "404 Not Found" "text/plain; charset=utf-8" "not found"
                }
                continue
            }

            Send-Text $stream "404 Not Found" "text/plain; charset=utf-8" "not found"
        } catch {
            # 单个连接出错不影响服务
        } finally {
            try { $client.Close() } catch { }
        }
    }
} finally {
    $listener.Stop()
}
