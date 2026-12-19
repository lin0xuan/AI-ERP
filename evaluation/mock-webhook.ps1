# 本地 Mock Webhook 接收器（纯 TcpListener，无需管理员权限或 URL ACL）。
# 用途：本地验收 NotifierService / SpringAlertPublisher 的 Webhook 推送（飞书/钉钉/企微等），把每次 POST 的路径与请求体落盘为 JSONL。
#
# 用法：
#   pwsh -NoProfile -File evaluation/mock-webhook.ps1 -Port 18089 -MaxEvents 1 -DurationSeconds 120
# 收到的事件写入 evaluation/results/webhook-<时间戳>.jsonl；终端打印 output= 路径，便于脚本与人工核对。
param(
    [int]$Port = 18089,
    [int]$MaxEvents = 0,          # 0 表示不按条数停止
    [int]$DurationSeconds = 0,    # 0 表示不按时间停止（Ctrl+C 退出）
    [string]$OutputFile = ""
)

$ErrorActionPreference = "Stop"
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
if (-not $OutputFile) {
    $outDir = Join-Path $PSScriptRoot "results"
    New-Item -ItemType Directory -Force -Path $outDir | Out-Null
    $OutputFile = Join-Path $outDir "webhook-$stamp.jsonl"
} else {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $OutputFile) | Out-Null
}

$listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, $Port)
$listener.Start()
$started = Get-Date
$received = 0
Write-Host "mock-webhook 监听 http://127.0.0.1:$Port/ ，输出 $OutputFile"

function Read-HttpRequest {
    param([System.Net.Sockets.NetworkStream]$Stream)
    $buffer = New-Object System.Collections.Generic.List[byte]
    $one = New-Object byte[] 1
    $marker = [byte[]](13, 10, 13, 10)
    while ($true) {
        $n = $Stream.Read($one, 0, 1)
        if ($n -le 0) { return $null }
        $buffer.Add($one[0])
        if ($buffer.Count -ge 4) {
            $c = $buffer.Count
            if ($buffer[$c - 4] -eq $marker[0] -and $buffer[$c - 3] -eq $marker[1] -and $buffer[$c - 2] -eq $marker[2] -and $buffer[$c - 1] -eq $marker[3]) { break }
        }
        if ($buffer.Count -gt 65536) { return $null }
    }
    $headText = [System.Text.Encoding]::ASCII.GetString($buffer.ToArray())
    $lines = $headText -split "`r`n"
    $requestLine = $lines[0]
    $contentLength = 0
    foreach ($line in $lines) {
        if ($line -match '^(?i)Content-Length:\s*(\d+)') { $contentLength = [int]$Matches[1] }
    }
    $bodyBytes = New-Object byte[] $contentLength
    $read = 0
    while ($read -lt $contentLength) {
        $n = $Stream.Read($bodyBytes, $read, $contentLength - $read)
        if ($n -le 0) { break }
        $read += $n
    }
    $body = [System.Text.Encoding]::UTF8.GetString($bodyBytes, 0, $read)
    return [pscustomobject]@{ requestLine = $requestLine; body = $body }
}

try {
    while ($true) {
        if ($MaxEvents -gt 0 -and $received -ge $MaxEvents) { break }
        if ($DurationSeconds -gt 0 -and ((Get-Date) - $started).TotalSeconds -ge $DurationSeconds) { break }
        if (-not $listener.Pending()) { Start-Sleep -Milliseconds 80; continue }
        $client = $listener.AcceptTcpClient()
        try {
            $client.ReceiveTimeout = 5000
            $stream = $client.GetStream()
            $req = Read-HttpRequest -Stream $stream
            if ($null -ne $req) {
                $received++
                $record = [pscustomobject]@{ at = (Get-Date).ToString("o"); requestLine = $req.requestLine; body = $req.body }
                Add-Content -LiteralPath $OutputFile -Value ($record | ConvertTo-Json -Depth 6 -Compress) -Encoding utf8
                Write-Host ("[{0}] {1} {2}" -f $received, $req.requestLine, $req.body)
                $respBody = '{"code":0,"msg":"ok"}'
                $resp = "HTTP/1.1 200 OK`r`nContent-Type: application/json; charset=utf-8`r`nContent-Length: $([System.Text.Encoding]::UTF8.GetByteCount($respBody))`r`nConnection: close`r`n`r`n$respBody"
                $bytes = [System.Text.Encoding]::UTF8.GetBytes($resp)
                $stream.Write($bytes, 0, $bytes.Length)
                $stream.Flush()
            }
        } finally {
            $client.Close()
        }
    }
} finally {
    $listener.Stop()
}
Write-Host ("mock-webhook 结束：收到 {0} 个事件；output={1}" -f $received, $OutputFile)