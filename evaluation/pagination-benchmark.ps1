# 订单列表分页查询基准（可指定数据规模，默认 100 万单）
#
# 用途：验证订单列表接口在百万级数据量下的分页响应（P50/P95/P99），补充 concurrency-stress.ps1 S5 的 2500 单小数据基准。
# 造数方式：使用 MySQL 8 递归 CTE 批量写入 order_num 以 BENCH- 开头的合成订单，不写订单明细；
#           默认运行结束后删除这些 BENCH- 订单（-KeepData 可保留）。
# 警告：会向 -Database 指定的库写入大量数据，请先在测试库/备份库上执行；不要对生产库运行。
#
# 用法：
#   $env:MYSQL_PASSWORD = "your-mysql-password"
#   .\evaluation\pagination-benchmark.ps1 -BenchRows 1000000 -Samples 200
#
# 结果：evaluation/results/pagination-benchmark-<timestamp>.json / .md
param(
    [string]$BaseUrl = "http://127.0.0.1:8088",
    [string]$Username = "admin",
    [string]$Password = "QHerp@23",
    [string]$MysqlPath = "C:\00x_app\environment\mysql-8.4.11\mysql-8.4.11-winx64\bin\mysql.exe",
    [string]$MysqlHost = "127.0.0.1",
    [int]$MysqlPort = 3306,
    [string]$MysqlUser = "root",
    [string]$MysqlPassword = $env:MYSQL_PASSWORD,
    [string]$Database = "qihang-erp",
    [int]$BenchRows = 1000000,
    [int]$Samples = 200,
    [int]$PageSize = 10,
    [switch]$KeepData
)

$ErrorActionPreference = "Stop"
if (-not $MysqlPassword) { throw "请先设置环境变量 MYSQL_PASSWORD" }
if (-not (Test-Path -LiteralPath $MysqlPath) -and -not (Get-Command $MysqlPath -ErrorAction SilentlyContinue)) { throw "找不到 mysql 客户端：$MysqlPath，可用 -MysqlPath 指定" }
if ($BenchRows -lt 1000) { throw "BenchRows 至少 1000" }
if ($BenchRows -gt 5000000) { throw "BenchRows 上限 5000000，避免误写过多数据" }

function Invoke-Api {
    param([string]$Method, [string]$Path, $Body = $null, [string]$Token = "")
    $headers = @{}
    if ($Token) { $headers["Authorization"] = "Bearer $Token" }
    $uri = "$BaseUrl$Path"
    try {
        if ($null -ne $Body) {
            $json = $Body | ConvertTo-Json -Depth 10 -Compress
            $bytes = [System.Text.Encoding]::UTF8.GetBytes($json)
            return Invoke-RestMethod -Uri $uri -Method $Method -Headers $headers -ContentType "application/json; charset=utf-8" -Body $bytes -TimeoutSec 120
        }
        return Invoke-RestMethod -Uri $uri -Method $Method -Headers $headers -TimeoutSec 120
    } catch {
        $detail = ""
        try { if ($_.ErrorDetails.Message) { $detail = $_.ErrorDetails.Message } } catch { }
        return [pscustomobject]@{ code = -1; msg = "$($_.Exception.Message) $detail"; data = $null }
    }
}

function Invoke-Sql {
    param([string]$Sql)
    $out = $Sql | & $MysqlPath "--host=$MysqlHost" "--port=$MysqlPort" "--user=$MysqlUser" "--password=$MysqlPassword" `
        "--protocol=TCP" "--default-character-set=utf8mb4" "--batch" "--skip-column-names" "-D" $Database 2>$null
    return @($out)
}
function Sql-Scalar { param([string]$Sql) $rows = @(Invoke-Sql $Sql); if ($rows.Count -eq 0) { return "" }; return ([string]$rows[-1]).Trim() }
function Percentile {
    param([double[]]$Values, [double]$P)
    if ($Values.Count -eq 0) { return 0 }
    $sorted = $Values | Sort-Object
    $idx = [Math]::Min($sorted.Count - 1, [Math]::Max(0, [Math]::Ceiling($P * $sorted.Count) - 1))
    return [Math]::Round($sorted[$idx], 1)
}

$login = Invoke-Api Post "/api/sys-api/login" @{ username = $Username; password = $Password; code = ""; uuid = "" }
if (-not ($login.code -eq 200 -and $login.token)) { throw "管理员登录失败：$($login.msg)" }
$token = $login.token

$shopId = Sql-Scalar "SELECT id FROM o_shop ORDER BY id LIMIT 1"
if (-not $shopId) { $shopId = 0 }

$script:started = Get-Date
$before = [int](Sql-Scalar "SELECT COUNT(*) FROM o_order")
$existingBench = [int](Sql-Scalar "SELECT COUNT(*) FROM o_order WHERE order_num LIKE 'BENCH-%'")
Write-Host "===== 分页基准  base=$BaseUrl  库=$Database  现有订单=$before  其中 BENCH=$existingBench  目标 BENCH=$BenchRows ====="

if ($existingBench -ne $BenchRows) {
    Write-Host "清理旧的 BENCH- 订单并写入 $BenchRows 条合成订单（递归 CTE）..."
    $swSeed = [System.Diagnostics.Stopwatch]::StartNew()
    [void](Invoke-Sql "DELETE FROM o_order WHERE order_num LIKE 'BENCH-%'")
    $seedSql = @"
SET SESSION cte_max_recursion_depth = $($BenchRows + 100);
INSERT INTO o_order (order_num, order_mode, shop_type, shop_id, merchant_id, order_status, goods_amount, amount, payment, receiver_name, receiver_mobile, address, province, city, town, order_time, create_time, ship_status, dist_status, update_time)
WITH RECURSIVE seq(n) AS (
  SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < $BenchRows
)
SELECT CONCAT('BENCH-', LPAD(n, 8, '0')), 0, 999, $shopId, 0, 3, 100.00, 100.00, 100.00, CONCAT('压测用户', n % 1000), '13800000000', '压测地址', '上海', '上海', '城区',
       DATE_SUB(NOW(), INTERVAL (n % 20000) HOUR), DATE_SUB(NOW(), INTERVAL (n % 20000) HOUR), 2, 0, NOW()
FROM seq;
"@
    $seedSql | & $MysqlPath "--host=$MysqlHost" "--port=$MysqlPort" "--user=$MysqlUser" "--password=$MysqlPassword" `
        "--protocol=TCP" "--default-character-set=utf8mb4" "--batch" "-D" $Database 2>$null
    if ($LASTEXITCODE -ne 0) { throw "造数失败，退出码 $LASTEXITCODE" }
    $swSeed.Stop()
} else {
    $swSeed = [System.Diagnostics.Stopwatch]::StartNew(); $swSeed.Stop()
}
$total = [int](Sql-Scalar "SELECT COUNT(*) FROM o_order")
$benchCount = [int](Sql-Scalar "SELECT COUNT(*) FROM o_order WHERE order_num LIKE 'BENCH-%'")
Write-Host "造数完成：总订单=$total  BENCH=$benchCount  耗时=$([Math]::Round($swSeed.Elapsed.TotalSeconds,1))s"

$maxPage = [Math]::Max(1, [Math]::Floor($total / $PageSize))
$lat = [System.Collections.Generic.List[double]]::new()
$okCount = 0; $failCount = 0; $firstFail = ""
for ($i = 0; $i -lt $Samples; $i++) {
    $page = Get-Random -Minimum 1 -Maximum ($maxPage + 1)
    $s = [System.Diagnostics.Stopwatch]::StartNew()
    $r = Invoke-Api Get "/api/erp-api/order/list?pageNum=$page&pageSize=$PageSize" $null $token
    $s.Stop()
    if ($r -and $r.code -eq 200) { $okCount++ } else { $failCount++; if (-not $firstFail) { $firstFail = "page=$page code=$($r.code) msg=$($r.msg)" } }
    $lat.Add($s.Elapsed.TotalMilliseconds)
}
$ms = [double[]]$lat.ToArray()
$sum = ($ms | Measure-Object -Sum).Sum
$maxMs = ($ms | Measure-Object -Maximum).Maximum
$avg = [Math]::Round($sum / [Math]::Max(1, $ms.Count), 1)
$m = [pscustomobject]@{
    rows = $total; benchRows = $benchCount; samples = $Samples; pageSize = $PageSize; maxPage = $maxPage
    success = $okCount; failed = $failCount; avgMs = $avg
    p50 = (Percentile $ms 0.50); p95 = (Percentile $ms 0.95); p99 = (Percentile $ms 0.99); maxMs = [Math]::Round($maxMs, 1)
    throughput = [Math]::Round($Samples / ($sum / 1000.0), 1); seedSeconds = [Math]::Round($swSeed.Elapsed.TotalSeconds, 1)
}

# 深分页对比：最大页附近（OFFSET 很大）抽样 20 次
$deepLat = [System.Collections.Generic.List[double]]::new()
$deepFrom = [Math]::Max(1, [int]($maxPage * 0.9))
for ($i = 0; $i -lt 20; $i++) {
    $page = Get-Random -Minimum $deepFrom -Maximum ($maxPage + 1)
    $s = [System.Diagnostics.Stopwatch]::StartNew()
    $r = Invoke-Api Get "/api/erp-api/order/list?pageNum=$page&pageSize=$PageSize" $null $token
    $s.Stop()
    if ($r -and $r.code -eq 200) { $deepLat.Add($s.Elapsed.TotalMilliseconds) }
}
$dms = [double[]]$deepLat.ToArray()
$deepAvg = if ($dms.Count -gt 0) { [Math]::Round(($dms | Measure-Object -Average).Average, 1) } else { 0 }
$deepP95 = (Percentile $dms 0.95)

Write-Host ("分页基准：总订单={0}  采样={1}  成功={2}  失败={3}  平均={4}ms  P50={5}ms  P95={6}ms  P99={7}ms  最大={8}ms  吞吐={9}req/s" -f $total, $Samples, $okCount, $failCount, $avg, $m.p50, $m.p95, $m.p99, $m.maxMs, $m.throughput)
Write-Host ("深分页（页号 >= {0}，{1} 次）：平均={2}ms  P95={3}ms" -f $deepFrom, $dms.Count, $deepAvg, $deepP95)

$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$outDir = Join-Path (Split-Path -Parent $MyInvocation.MyCommand.Path) "results"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$jsonOut = Join-Path $outDir "pagination-benchmark-$stamp.json"
[pscustomobject]@{
    at = (Get-Date).ToString("s"); baseUrl = $BaseUrl; database = $Database; rows = $total; benchRows = $benchCount
    samples = $Samples; pageSize = $PageSize; maxPage = $maxPage; seedSeconds = $m.seedSeconds
    success = $okCount; failed = $failCount; firstFail = $firstFail
    latencyMs = [ordered]@{ avg = $avg; p50 = $m.p50; p95 = $m.p95; p99 = $m.p99; max = $m.maxMs; throughputReqPerSec = $m.throughput }
    deepPaging = [ordered]@{ pageFrom = $deepFrom; samples = $dms.Count; avg = $deepAvg; p95 = $deepP95; max = if ($dms.Count -gt 0) { [Math]::Round(($dms | Measure-Object -Maximum).Maximum, 1) } else { 0 } }
} | ConvertTo-Json -Depth 6 | Set-Content -Encoding utf8 $jsonOut

$mdPath = Join-Path $outDir "pagination-benchmark-$stamp.md"
$md = @"
# 订单分页查询基准（$total 单）

- 时间：$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')
- 环境：$BaseUrl / 库 $Database / pageSize=$PageSize / 未做任何调优
- 数据：总订单 $total 条（其中本次合成 BENCH- 订单 $benchCount 条，写入耗时 $($m.seedSeconds)s）
- 采样：随机页 $Samples 次；深分页（页号 >= $deepFrom）20 次

| 指标 | 值 |
| --- | ---: |
| 成功 / 失败 | $okCount / $failCount |
| 平均 | $avg ms |
| P50 | $($m.p50) ms |
| P95 | $($m.p95) ms |
| P99 | $($m.p99) ms |
| 最大 | $($m.maxMs) ms |
| 吞吐 | $($m.throughput) req/s |
| 深分页平均 | $deepAvg ms |
| 深分页 P95 | $deepP95 ms |

说明：`/api/erp-api/order/list` 的 `pageNum/pageSize` 为 OFFSET 分页；数据量越大、页号越靠后 OFFSET 越大，深分页耗时反映该实现方式的固有成本，本报告不做美化。
原始数据：$(Split-Path -Leaf $jsonOut)
"@
$md | Set-Content -Encoding utf8 $mdPath

if (-not $KeepData) {
    Write-Host "清理合成订单（BENCH-%）..."
    [void](Invoke-Sql "DELETE FROM o_order WHERE order_num LIKE 'BENCH-%'")
} else {
    Write-Host "保留合成订单（-KeepData）"
}

Write-Host "报告：$mdPath"
Write-Host "数据：$jsonOut"
if ($failCount -gt 0) { exit 1 }