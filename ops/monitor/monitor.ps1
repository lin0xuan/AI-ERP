# 健康检查轮询与告警脚本
# 用法示例：
#   pwsh -NoProfile -File ops/monitor/monitor.ps1 -BaseUrl http://127.0.0.1:8088 -Count 1
#   pwsh -NoProfile -File ops/monitor/monitor.ps1 -BaseUrl http://127.0.0.1:8088 -Count 0 -IntervalSeconds 60 -FailThreshold 3 -WebhookUrl $env:OPS_ALERT_WEBHOOK
param(
    [string]$BaseUrl = "http://127.0.0.1:8088",
    [int]$IntervalSeconds = 60,
    [int]$Count = 1,
    [int]$FailThreshold = 3,
    [int]$MaxHeapPercent = 90,
    [int]$TimeoutSec = 10,
    [string]$WebhookUrl = $env:OPS_ALERT_WEBHOOK,
    [string]$OutputDir = ""
)
$ErrorActionPreference = "Stop"
$repoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
if (-not $OutputDir) { $OutputDir = Join-Path $repoRoot "logs" }
New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
$logFile = Join-Path $OutputDir ("health-" + (Get-Date -Format "yyyyMMdd") + ".jsonl")
$consecutiveFailures = 0
$iteration = 0

function Write-Log {
    param($Record)
    $line = $Record | ConvertTo-Json -Depth 8 -Compress
    Add-Content -Path $logFile -Value $line -Encoding utf8
}

function Send-Webhook {
    param([string]$Text)
    if (-not $WebhookUrl) { return }
    try {
        $body = @{ source = "ai-erp-api"; status = "ALERT"; text = $Text; timestamp = (Get-Date).ToString("o") } | ConvertTo-Json -Compress
        Invoke-RestMethod -Uri $WebhookUrl -Method Post -ContentType "application/json; charset=utf-8" -Body ([Text.Encoding]::UTF8.GetBytes($body)) -TimeoutSec 10 | Out-Null
    } catch { Write-Warning "告警 webhook 发送失败：$($_.Exception.Message)" }
}

while ($true) {
    $iteration++
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $healthy = $false; $status = "DOWN"; $reason = ""; $heapPercent = $null; $httpCode = 0; $body = $null
    try {
        $resp = Invoke-WebRequest -Uri "$BaseUrl/api/ops/health" -Method Get -TimeoutSec $TimeoutSec -SkipHttpErrorCheck
        $httpCode = [int]$resp.StatusCode
        $body = $resp.Content | ConvertFrom-Json
        $status = [string]$body.status
        $reason = [string]$body.reason
        if ($body.jvm) { $heapPercent = [int]$body.jvm.heapUsedPercent }
        $healthy = ($status -eq "UP" -and $httpCode -eq 200 -and ($null -eq $heapPercent -or $heapPercent -lt $MaxHeapPercent))
        if (-not $healthy -and $status -eq "UP" -and $null -ne $heapPercent -and $heapPercent -ge $MaxHeapPercent) {
            $status = "DEGRADED"; $reason = "JVM 堆使用率 $heapPercent% 达到阈值 $MaxHeapPercent%"
        }
    } catch {
        $status = "DOWN"; $reason = "无法访问健康检查接口：$($_.Exception.Message)"
    }
    $sw.Stop()
    if ($healthy) { $consecutiveFailures = 0 } else { $consecutiveFailures++ }
    $record = [ordered]@{
        timestamp = (Get-Date).ToString("o"); baseUrl = $BaseUrl; status = $status; healthy = $healthy
        reason = $reason; httpCode = $httpCode; responseMs = [Math]::Round($sw.Elapsed.TotalMilliseconds, 1)
        heapUsedPercent = $heapPercent; consecutiveFailures = $consecutiveFailures
        checks = if ($body) { $body.checks } else { $null }
    }
    Write-Log $record
    if (-not $healthy -and $consecutiveFailures -ge $FailThreshold) {
        Send-Webhook "AI-ERP 健康检查连续 $consecutiveFailures 次异常：status=$status，reason=$reason，baseUrl=$BaseUrl"
    }
    if ($Count -gt 0 -and $iteration -ge $Count) {
        if (-not $healthy) { exit 1 } else { exit 0 }
    }
    Start-Sleep -Seconds ([Math]::Max(1, $IntervalSeconds))
}