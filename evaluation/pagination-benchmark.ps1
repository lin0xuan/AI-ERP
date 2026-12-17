# 订单列表分页基准（默认 100 万单）：OFFSET 基准 vs (create_time, id) 游标分页
#
# 用途：对比深分页下 /order/list（LIMIT/OFFSET）与 /order/cursor（键集游标）延迟，并校验同一页 ID 一致。
# 造数方式：MySQL 8 递归 CTE 批量写入 order_num 以 BENCH- 开头的合成订单，不写订单明细；
#           默认运行结束后删除这些 BENCH- 订单（-KeepData 可保留）。
# 警告：会向 -Database 指定的库写入大量数据，请先在测试库/备份库上执行；不要对生产库运行。
# 前提：已执行 docs/migrations/20261218_order_cursor_index.sql 建立 idx_order_cursor_create_id。
#
# 用法：
#   $env:MYSQL_PASSWORD = "your-mysql-password"
#   .\evaluation\pagination-benchmark.ps1 -BenchRows 1000000 -Samples 200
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
    [int]$DeepSamples = 20,
    [int]$PageSize = 10,
    [switch]$KeepData
)
$ErrorActionPreference = "Stop"
if (-not $MysqlPassword -and -not $PSBoundParameters.ContainsKey('MysqlPassword')) { throw "请先设置环境变量 MYSQL_PASSWORD，或显式传入 -MysqlPassword（空密码测试库传 -MysqlPassword `"`"）" }
if (-not (Test-Path -LiteralPath $MysqlPath) -and -not (Get-Command $MysqlPath -ErrorAction SilentlyContinue)) { throw "找不到 mysql 客户端：$MysqlPath，可用 -MysqlPath 指定" }
if ($BenchRows -lt 1000) { throw "BenchRows 至少 1000" }
if ($BenchRows -gt 5000000) { throw "BenchRows 上限 5000000，避免误写过多数据" }
if ($PageSize -lt 1 -or $PageSize -gt 200) { throw "PageSize 需在 1 到 200 之间" }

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
function Summarize {
    param([double[]]$Values)
    if ($Values.Count -eq 0) { return [ordered]@{ samples = 0; avg = 0; p50 = 0; p95 = 0; p99 = 0; max = 0 } }
    return [ordered]@{
        samples = $Values.Count
        avg = [Math]::Round(($Values | Measure-Object -Average).Average, 1)
        p50 = (Percentile $Values 0.50); p95 = (Percentile $Values 0.95); p99 = (Percentile $Values 0.99)
        max = [Math]::Round(($Values | Measure-Object -Maximum).Maximum, 1)
    }
}
# 生成与 OrderCursor 相同格式的游标 token：base64url("v1|<createTime epoch ms +08:00>|<id>")
function New-CursorToken {
    param([string]$TimeText, [string]$IdText)
    $time = [datetime]::ParseExact($TimeText, "yyyy-MM-dd HH:mm:ss", [System.Globalization.CultureInfo]::InvariantCulture)
    $epochMs = ([datetimeoffset]::new([datetime]::SpecifyKind($time, [System.DateTimeKind]::Unspecified), [TimeSpan]::FromHours(8))).ToUnixTimeMilliseconds()
    $raw = "v1|$epochMs|$IdText"
    return [Convert]::ToBase64String([System.Text.Encoding]::UTF8.GetBytes($raw)).Replace('+', '-').Replace('/', '_').TrimEnd('=')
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
       DATE_SUB('2030-01-01 00:00:00', INTERVAL n SECOND), DATE_SUB('2030-01-01 00:00:00', INTERVAL n SECOND), 2, 0, NOW()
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
$hasIndex = [int](Sql-Scalar "SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='o_order' AND index_name='idx_order_cursor_create_id'")
Write-Host "造数完成：总订单=$total  BENCH=$benchCount  逐日游标索引=$hasIndex  耗时=$([Math]::Round($swSeed.Elapsed.TotalSeconds,1))s"

# 1) OFFSET 基准：随机页（保留旧基准，含 total 统计与 OFFSET 扫描）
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
$offsetAll = Summarize $ms
$offsetAll.throughputReqPerSec = [Math]::Round($Samples / ($sum / 1000.0), 1)

# 2) 深分页对照：同一页号分别走 OFFSET 与游标，并逐项比对返回的订单 ID 顺序
$deepFrom = [Math]::Max(2, [int]($maxPage * 0.9))
$offsetDeepLat = [System.Collections.Generic.List[double]]::new()
$cursorDeepLat = [System.Collections.Generic.List[double]]::new()
$cursorOk = 0; $cursorFail = 0; $cursorFirstFail = ""; $boundaryChecked = 0; $boundaryMatched = 0
for ($i = 0; $i -lt $DeepSamples; $i++) {
    $page = Get-Random -Minimum $deepFrom -Maximum ($maxPage + 1)
    $s = [System.Diagnostics.Stopwatch]::StartNew()
    $offsetResp = Invoke-Api Get "/api/erp-api/order/list?pageNum=$page&pageSize=$PageSize" $null $token
    $s.Stop()
    if ($offsetResp -and $offsetResp.code -eq 200) { $offsetDeepLat.Add($s.Elapsed.TotalMilliseconds) }
    $boundaryOffset = [Math]::Max(0, ($page - 1) * $PageSize - 1)
    $boundary = Sql-Scalar "SELECT CONCAT(DATE_FORMAT(create_time,'%Y-%m-%d %H:%i:%s'),'|',id) FROM o_order ORDER BY create_time DESC,id DESC LIMIT 1 OFFSET $boundaryOffset"
    if (-not $boundary -or $boundary -notmatch '\|') { continue }
    $parts = $boundary -split '\|', 2
    $cursorToken = New-CursorToken -TimeText $parts[0] -IdText $parts[1]
    $encoded = [uri]::EscapeDataString($cursorToken)
    $s2 = [System.Diagnostics.Stopwatch]::StartNew()
    $cursorResp = Invoke-Api Get "/api/erp-api/order/cursor?pageSize=$PageSize&includeTotal=false&cursor=$encoded" $null $token
    $s2.Stop()
    if ($cursorResp -and $cursorResp.code -eq 200) {
        $cursorOk++; $cursorDeepLat.Add($s2.Elapsed.TotalMilliseconds)
        if ($offsetResp -and $offsetResp.code -eq 200 -and $i -lt 5) {
            $boundaryChecked++
            $oids = (@($offsetResp.rows) | ForEach-Object { [string]$_.id }) -join ','
            $cids = (@($cursorResp.rows) | ForEach-Object { [string]$_.id }) -join ','
            if ($oids -eq $cids) { $boundaryMatched++ }
        }
    } else {
        $cursorFail++; if (-not $cursorFirstFail) { $cursorFirstFail = "page=$page code=$($cursorResp.code) msg=$($cursorResp.msg)" }
    }
}
if ($boundaryChecked -gt 0 -and $boundaryMatched -ne $boundaryChecked) { throw "同页 ID 顺序不一致：$boundaryMatched/$boundaryChecked，游标分页排序需与基准一致" }
# 首页游标（带 total 统计）单独测量一次
$s = [System.Diagnostics.Stopwatch]::StartNew()
$firstPage = Invoke-Api Get "/api/erp-api/order/cursor?pageSize=$PageSize&includeTotal=true" $null $token
$s.Stop()
$cursorFirstPageMs = [Math]::Round($s.Elapsed.TotalMilliseconds, 1)
if (-not ($firstPage -and $firstPage.code -eq 200 -and $firstPage.total -eq $total)) { throw "游标首页或总数校验失败：$($firstPage.msg)" }

$offsetDeep = Summarize ([double[]]$offsetDeepLat.ToArray())
$cursorDeep = Summarize ([double[]]$cursorDeepLat.ToArray())

Write-Host ("OFFSET 随机页：总订单={0}  采样={1}  成功={2}  失败={3}  平均={4}ms  P50={5}ms  P95={6}ms  P99={7}ms  最大={8}ms" -f $total, $Samples, $okCount, $failCount, $offsetAll.avg, $offsetAll.p50, $offsetAll.p95, $offsetAll.p99, $offsetAll.max)
Write-Host ("深分页（页号 >= {0}，{1} 次）：OFFSET 平均={2}ms P95={3}ms；游标 平均={4}ms P95={5}ms；同页 ID 比对 {6}/{7}" -f $deepFrom, $DeepSamples, $offsetDeep.avg, $offsetDeep.p95, $cursorDeep.avg, $cursorDeep.p95, $boundaryMatched, $boundaryChecked)

$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$outDir = Join-Path (Split-Path -Parent $MyInvocation.MyCommand.Path) "results"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$jsonOut = Join-Path $outDir "pagination-benchmark-$stamp.json"
[pscustomobject]@{
    at = (Get-Date).ToString("s"); baseUrl = $BaseUrl; database = $Database; rows = $total; benchRows = $benchCount
    samples = $Samples; deepSamples = $DeepSamples; pageSize = $PageSize; maxPage = $maxPage
    seedSeconds = [Math]::Round($swSeed.Elapsed.TotalSeconds, 1); cursorIndexPresent = ($hasIndex -gt 0)
    # 兼容旧字段（OFFSET 基准）
    success = $okCount; failed = $failCount; firstFail = $firstFail
    latencyMs = [ordered]@{ avg = $offsetAll.avg; p50 = $offsetAll.p50; p95 = $offsetAll.p95; p99 = $offsetAll.p99; max = $offsetAll.max; throughputReqPerSec = $offsetAll.throughputReqPerSec }
    deepPaging = $offsetDeep
    offsetRandomPaging = [ordered]@{ success = $okCount; failed = $failCount; latencyMs = [ordered]@{ avg = $offsetAll.avg; p50 = $offsetAll.p50; p95 = $offsetAll.p95; p99 = $offsetAll.p99; max = $offsetAll.max; throughputReqPerSec = $offsetAll.throughputReqPerSec } }
    deepComparison = [ordered]@{
        pageFrom = $deepFrom; pageSize = $PageSize
        offset = $offsetDeep; cursor = $cursorDeep
        cursorSuccess = $cursorOk; cursorFailed = $cursorFail; cursorFirstFail = $cursorFirstFail
        samePageIdsChecked = $boundaryChecked; samePageIdsMatched = $boundaryMatched
        cursorFirstPageWithTotalMs = $cursorFirstPageMs
        cursorRequestNote = "后续页 includeTotal=false，仅索引键集范围扫描；首页按需统计一次总数"
    }
} | ConvertTo-Json -Depth 7 | Set-Content -Encoding utf8 $jsonOut

$mdPath = Join-Path $outDir "pagination-benchmark-$stamp.md"
$speedup = if ($cursorDeep.avg -gt 0) { [Math]::Round($offsetDeep.avg / $cursorDeep.avg, 1) } else { 0 }
$md = @"
# 订单分页查询基准（$total 单）

- 时间：$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')
- 环境：$BaseUrl / 库 $Database / pageSize=$PageSize / 游标复合索引存在=$hasIndex
- 数据：总订单 $total 条（其中本次合成 BENCH- 订单 $benchCount 条，写入耗时 $([Math]::Round($swSeed.Elapsed.TotalSeconds,1))s）
- 随机页（OFFSET 基准）：$Samples 次；深分页对照（页号 >= $deepFrom）：$DeepSamples 次（OFFSET 与游标同一页）

| 指标 | OFFSET `/order/list` | 游标 `/order/cursor` |
| --- | ---: | ---: |
| 深分页平均 | $($offsetDeep.avg) ms | $($cursorDeep.avg) ms |
| 深分页 P50 | $($offsetDeep.p50) ms | $($cursorDeep.p50) ms |
| 深分页 P95 | $($offsetDeep.p95) ms | $($cursorDeep.p95) ms |
| 深分页 P99 | $($offsetDeep.p99) ms | $($cursorDeep.p99) ms |
| 深分页最大 | $($offsetDeep.max) ms | $($cursorDeep.max) ms |
| 深分页成功 / 失败 | - | $cursorOk / $cursorFail |
| 同页 ID 顺序一致 | - | $boundaryMatched / $boundaryChecked |

OFFSET 随机页基准：成功 $okCount / 失败 $failCount，平均 $($offsetAll.avg) ms、P50 $($offsetAll.p50) ms、P95 $($offsetAll.p95) ms、P99 $($offsetAll.p99) ms、最大 $($offsetAll.max) ms、吞吐 $($offsetAll.throughputReqPerSec) req/s。

说明：
- /order/list 保留 pageNum/pageSize 为 OFFSET 基准，包含全表 COUNT 与 OFFSET 扫描。
- /order/cursor 使用 (create_time, id) 复合索引做键集条件查询；首页按需返回 total（本次首页含总数 ${cursorFirstPageMs} ms），后续页 includeTotal=false 不再重复 COUNT。
- 同一页比较使用等价排序结果：合成数据每行 order_time = create_time 且秒级唯一（无并列值），因此 /order/list 的 ORDER BY order_time DESC 与 /order/cursor 的 ORDER BY create_time DESC, id DESC 返回同一顺序；平均耗时约 $speedup 倍差距（或说明：游标未优于 OFFSET 时如实记录）。
- 原始数据：$(Split-Path -Leaf $jsonOut)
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
if ($failCount -gt 0 -or $cursorFail -gt 0 -or $boundaryMatched -ne $boundaryChecked -or $boundaryChecked -eq 0) { exit 1 }