<#
.SYNOPSIS  停止实时链路（默认只停采集器/流量/API，-All 连 Flink/Kafka/MySQL 一起停）
#>
param([switch]$All)
function Say($m) { Write-Host "[rt] $m" -ForegroundColor Cyan }
Get-CimInstance Win32_Process -Filter "Name like '%python%'" -ErrorAction SilentlyContinue | Where-Object { $_.CommandLine -match 'binlog_to_kafka\.py|live_orders\.py|api[\\/]server\.py' } | ForEach-Object { Say ("停止 python: " + $_.ProcessId); Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
if ($All) {
  Say '停止 Flink / Kafka / MySQL'
  Get-CimInstance Win32_Process -ErrorAction SilentlyContinue | Where-Object { $_.CommandLine -match 'StandaloneSessionClusterEntrypoint|TaskManagerRunner|kafka\.Kafka|mysqld\.exe' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
}
Say '完成'
