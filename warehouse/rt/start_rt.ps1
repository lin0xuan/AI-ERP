<#
.SYNOPSIS
  一键启动数仓与实时链路（MySQL / Kafka / Flink / 采集器 / Flink 作业 / 看板）
.EXAMPLE
  .\rt\start_rt.ps1            # 启动全部（不产生演示流量）
  .\rt\start_rt.ps1 -Live      # 额外启动演示流量（3 单/秒）
  .\rt\start_rt.ps1 -Status    # 只看状态
#>
param([switch]$Live, [switch]$Status)

$ErrorActionPreference = 'Continue'
$Repo  = Split-Path -Parent (Split-Path -Parent $PSCommandPath)
$Conf  = Join-Path $Repo 'rt\conf'
$RT    = 'C:\rt'
$Java  = 'C:\00x_app\environment\jdk-17\jdk-17.0.20.1+1\bin\java.exe'
$MySQL = 'C:\00x_app\environment\mysql-8.4.11\mysql-8.4.11-winx64\bin\mysqld.exe'
$Py    = 'C:\Users\00xuan\.dsh\dsh-runtimes\dsh-primary-runtime\dependencies\python\python.exe'

function Test-Port($p) { return [bool](Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction SilentlyContinue) }
function Wait-Port($p, $sec = 40) {
  for ($i = 0; $i -lt $sec; $i++) { if (Test-Port $p) { return $true }; Start-Sleep -Seconds 1 }
  return $false
}
function Running($pattern) {
  return [bool](Get-CimInstance Win32_Process -Filter "Name like '%python%'" -ErrorAction SilentlyContinue | Where-Object { $_.CommandLine -like "*$pattern*" })
}
function Say($msg) { Write-Host "[rt] $msg" -ForegroundColor Cyan }

if ($Status) {
  foreach ($p in 3307, 9092, 8081, 8770) { Say ("port {0} = {1}" -f $p, (Test-Port $p)) }
  try {
    $ov = (Invoke-WebRequest -Uri 'http://127.0.0.1:8081/jobs/overview' -UseBasicParsing -TimeoutSec 5).Content | ConvertFrom-Json
    foreach ($j in $ov.jobs) { Say ("job {0} {1}" -f $j.state, $j.name) }
  } catch { Say 'Flink REST 不可用' }
  return
}

# ---------- 1. MySQL ----------
if (-not (Test-Port 3307)) {
  Say '启动 MySQL（--defaults-file=rt/conf/my.ini）'
  # datadir 等 path 配置在 my.ini 中，这里额外按脚本位置覆盖 datadir，仓库移动后也不会读写旧目录
  $dataDir = Join-Path $Repo '_runtime\mysql-data'
  Start-Process -FilePath $MySQL -ArgumentList @("--defaults-file=$Conf\my.ini", "--datadir=$dataDir") -WindowStyle Hidden -RedirectStandardOutput "$RT\mysql.out.log" -RedirectStandardError "$RT\mysql.err.log" | Out-Null
  if (-not (Wait-Port 3307 60)) { Say 'MySQL 启动失败，见 C:\rt\mysql.err.log'; exit 1 }
} else { Say 'MySQL 已在运行' }

# ---------- 2. Kafka ----------
Copy-Item "$Conf\kafka-server.properties" "$RT\kafka\config\server.properties" -Force
if (-not (Test-Port 9092)) {
  Say '启动 Kafka（KRaft）'
  Start-Process -FilePath $Java -ArgumentList @('-Xmx1G', '-cp', "$RT\kafka\libs\*", 'kafka.Kafka', "$RT\kafka\config\server.properties") -WindowStyle Hidden -RedirectStandardOutput "$RT\kafka.out.log" -RedirectStandardError "$RT\kafka.err.log" | Out-Null
  if (-not (Wait-Port 9092 45)) { Say 'Kafka 启动失败，见 C:\rt\kafka.out.log'; exit 1 }
} else { Say 'Kafka 已在运行' }

# ---------- 3. Flink ----------
Copy-Item "$Conf\flink-conf.yaml" "$RT\flink\conf\flink-conf.yaml" -Force
Copy-Item "$Conf\log4j2.properties" "$RT\flink\conf\log4j2.properties" -Force
$opens = @('java.base/java.util','java.base/java.lang','java.base/java.lang.invoke','java.base/java.util.concurrent','java.base/java.time','java.base/java.util.concurrent.atomic','java.base/java.net','java.base/java.io','java.base/java.nio') | ForEach-Object { "--add-opens=$_=ALL-UNNAMED" }
$cp = "$RT\flink\lib\*;$RT\flink\conf"
$jvm = $opens + @('-Dlog4j2.configurationFile=file:///C:/rt/flink/conf/log4j2.properties', '-Djava.io.tmpdir=C:\rt\tmp', '-cp', $cp)
if (-not (Test-Port 8081)) {
  Say '启动 Flink JobManager'
  Start-Process -FilePath $Java -ArgumentList ($jvm + @('-Xmx700m', 'org.apache.flink.runtime.entrypoint.StandaloneSessionClusterEntrypoint', '--configDir', "$RT\flink\conf")) -WindowStyle Hidden -RedirectStandardOutput "$RT\flink-jm.out.log" -RedirectStandardError "$RT\flink-jm.err.log" | Out-Null
  if (-not (Wait-Port 8081 45)) { Say 'JobManager 启动失败，见 C:\rt\flink-jm.out.log'; exit 1 }
}
$slots = 0
try { $ov = (Invoke-WebRequest -Uri 'http://127.0.0.1:8081/overview' -UseBasicParsing -TimeoutSec 5).Content | ConvertFrom-Json; $slots = [int]$ov.'slots-total' } catch { }
if ($slots -eq 0) {
  Say '启动 Flink TaskManager'
  Start-Process -FilePath $Java -ArgumentList ($jvm + @('-Xmx1024m', 'org.apache.flink.runtime.taskexecutor.TaskManagerRunner', '--configDir', "$RT\flink\conf")) -WindowStyle Hidden -RedirectStandardOutput "$RT\flink-tm.out.log" -RedirectStandardError "$RT\flink-tm.err.log" | Out-Null
  Start-Sleep -Seconds 20
} else { Say "TaskManager 已就绪（slots=$slots）" }

# ---------- 4. 采集器 ----------
if (-not (Running 'binlog_to_kafka.py')) {
  Say '启动 binlog 采集器'
  Start-Process -FilePath $Py -ArgumentList @('rt/binlog_to_kafka.py') -WorkingDirectory $Repo -WindowStyle Hidden -RedirectStandardOutput "$RT\collector.out.log" -RedirectStandardError "$RT\collector.err.log" | Out-Null
  Start-Sleep -Seconds 5
} else { Say '采集器已在运行' }

# ---------- 5. Flink 作业 ----------
$running = @()
try { $ov = (Invoke-WebRequest -Uri 'http://127.0.0.1:8081/jobs/overview' -UseBasicParsing -TimeoutSec 5).Content | ConvertFrom-Json; $running = @($ov.jobs | Where-Object { $_.state -eq 'RUNNING' } | ForEach-Object { $_.name }) } catch { }
if (-not ($running -match 'rt_sales_10s')) { Say '提交窗口作业'; & $Py 'rt/submit_sql.py' 'rt/flink/02_kafka_window.sql' }
if (-not ($running -match 'rt_order_cdc')) { Say '提交明细作业'; & $Py 'rt/submit_sql.py' 'rt/flink/03_detail_sink.sql' }

# ---------- 6. 看板 API ----------
if (-not (Test-Port 8770)) {
  Say '启动看板 API'
  Start-Process -FilePath $Py -ArgumentList @('api/server.py', '--port', '8770') -WorkingDirectory $Repo -WindowStyle Hidden -RedirectStandardOutput "$RT\api.out.log" -RedirectStandardError "$RT\api.err.log" | Out-Null
  Start-Sleep -Seconds 3
} else { Say 'API 已在运行' }

# ---------- 7. 演示流量 ----------
if ($Live -and -not (Running 'live_orders.py')) {
  Say '启动演示流量（3 单/秒）'
  Start-Process -FilePath $Py -ArgumentList @('rt/live_orders.py', '--rate', '3') -WorkingDirectory $Repo -WindowStyle Hidden -RedirectStandardOutput "$RT\live.out.log" -RedirectStandardError "$RT\live.err.log" | Out-Null
}

Say '完成。看板 http://127.0.0.1:8770/ ，Flink UI http://127.0.0.1:8081/'
