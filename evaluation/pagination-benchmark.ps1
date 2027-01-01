# 订单列表分页基准（默认 100 万单）：OFFSET 基准 vs (create_time, id) 游标分页
#
# 用途：对比深分页下 /order/list（ORDER BY order_time DESC, id DESC + LIMIT/OFFSET）与
#       /order/cursor（create_time, id 键集游标）延迟，校验同一页 ID 一致，并做性能验收阈值判定。
# 造数方式：MySQL 8 递归 CTE 批量写入 order_num 以 BENCH- 开头的合成订单，不写订单明细；
#           默认运行结束后删除这些 BENCH- 订单并查询确认清零（-KeepData 可保留）。
# 警告：会向 -Database 指定的库写入大量数据，请先在测试库/备份库上执行；不要对生产库运行。
# 前提：已执行 docs/migrations/20261218_order_cursor_index.sql 与 20261220_order_time_id_index.sql。
#
# 验收判定：随机页/深分页失败、同页比对未全部完成、缺少排序索引/filesort、性能 P95 超过阈值、
#           清理失败或 BENCH 残留不为 0，任一出现脚本退出码均为 1。
# 性能阈值可用 -MaxOffsetRandomP95Ms / -MaxOffsetDeepP95Ms / -MaxCursorDeepP95Ms 调整，<=0 表示不启用该阈值。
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
    [double]$MaxOffsetRandomP95Ms = 2000,
    [double]$MaxOffsetDeepP95Ms = 2000,
    [double]$MaxCursorDeepP95Ms = 200,
    [switch]$KeepData
)
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "regression\test-guard.ps1")
. (Join-Path $PSScriptRoot "regression\common.ps1")
Assert-IsolatedTestEnvironment -ScriptName $MyInvocation.MyCommand.Name -BaseUrl $BaseUrl -MysqlHost $MysqlHost -MysqlPort $MysqlPort -Database $Database
if (-not $MysqlPassword -and -not $PSBoundParameters.ContainsKey('MysqlPassword')) { throw "请先设置环境变量 MYSQL_PASSWORD，或显式传入 -MysqlPassword（空密码测试库传 -MysqlPassword `"`"）" }
if (-not (Test-Path -LiteralPath $MysqlPath) -and -not (Get-Command $MysqlPath -ErrorAction SilentlyContinue)) { throw "找不到 mysql 客户端：$MysqlPath，可用 -MysqlPath 指定" }
if ($BenchRows -lt 1000) { throw "BenchRows 至少 1000" }
if ($BenchRows -gt 5000000) { throw "BenchRows 上限 5000000，避免误写过多数据" }
if ($PageSize -lt 1 -or $PageSize -gt 200) { throw "PageSize 需在 1 到 200 之间" }
if ($Samples -lt 1) { throw "Samples 至少 1" }
if ($DeepSamples -lt 1) { throw "DeepSamples 至少 1" }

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
    # 实测根因（performance_schema SUM_ROWS_SENT 证实服务端 1200/1200 次均发满 10 行）：mysql.exe 客户端 stdout 默认 CRT 块缓冲，
    # 偶发在退出时未刷新导致 stdout 0 字节且 exit=0（与 stdin 无关，-e 与 stdin 均复现约 0.4%）；加 --unbuffered 强制立即 fflush（2000 次实测 0 异常）。
    # ProcessStartInfo 负责显式 UTF-8 与并发读取；非零退出或超时仍记 $script:lastSqlExitCode 非 0 交由上层记 SQL 失败（不放宽任何断言）。
    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $MysqlPath
    foreach ($a in @("--host=$MysqlHost", "--port=$MysqlPort", "--user=$MysqlUser", "--password=$MysqlPassword",
        "--protocol=TCP", "--default-character-set=utf8mb4", "--batch", "--unbuffered", "--skip-column-names", "-D", $Database)) {
        [void]$psi.ArgumentList.Add($a)
    }
    $psi.UseShellExecute = $false
    $psi.RedirectStandardInput = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.StandardInputEncoding = [System.Text.Encoding]::UTF8
    $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8
    $psi.StandardErrorEncoding = [System.Text.Encoding]::UTF8
    $psi.CreateNoWindow = $true
    $p = [System.Diagnostics.Process]::Start($psi)
    try {
        $tOut = $p.StandardOutput.ReadToEndAsync()
        $tErr = $p.StandardError.ReadToEndAsync()
        $p.StandardInput.WriteLine($Sql)
        $p.StandardInput.Close()
        $done = [System.Threading.Tasks.Task]::WaitAll(@($tOut, $tErr), 120000)
        if (-not $done -or -not $p.WaitForExit(10000)) {
            try { $p.Kill() } catch { }
            $script:lastSqlExitCode = -1
            $script:lastSqlStderr = "mysql 客户端执行超时（120秒）"
            return @()
        }
        $script:lastSqlExitCode = $p.ExitCode
        $script:lastSqlStderr = [string]$tErr.Result
        return @(([string]$tOut.Result) -split "`r?`n" | Where-Object { $_ -ne '' } | ForEach-Object { $_.TrimEnd("`r") })
    } catch {
        $script:lastSqlExitCode = -1
        $script:lastSqlStderr = [string]$_.Exception.Message
        return @()
    } finally {
        if (-not $p.HasExited) { try { $p.Kill() } catch { } }
        $p.Dispose()
    }
}
function Sql-Scalar { param([string]$Sql) $rows = @(Invoke-Sql $Sql); if ($rows.Count -eq 0) { return "" }; return ([string]$rows[-1]).Trim() }
function Get-SqlPageIds {
    param([string]$OrderBy, [int]$Offset, [int]$Limit)
    $out = @(Invoke-Sql "SELECT id FROM o_order ORDER BY $OrderBy LIMIT $Offset, $Limit")
    $code = $script:lastSqlExitCode
    if ($code -ne 0) { $errClean = ([string]$script:lastSqlStderr -replace 'mysql: \[Warning\] Using a password on the command line interface can be insecure\.?', '').Trim(); return @{ ok = $false; ids = @(); detail = "mysql exit=$code $errClean".Trim() } }
    $ids = @($out | ForEach-Object { ([string]$_).Trim() } | Where-Object { $_ })
    return @{ ok = $true; ids = $ids; detail = '' }
}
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
# 查询 (create_time DESC, id DESC) 排序下指定 offset 的边界订单，并生成游标 token
function Get-CursorTokenBeforeOffset {
    param([int]$Offset)
    $boundary = Sql-Scalar "SELECT CONCAT(DATE_FORMAT(create_time,'%Y-%m-%d %H:%i:%s'),'|',id) FROM o_order ORDER BY create_time DESC,id DESC LIMIT 1 OFFSET $Offset"
    $boundaryExit = $script:lastSqlExitCode
    if ($boundaryExit -ne 0 -or -not $boundary -or $boundary -notmatch '\|') {
        return @{ ok = $false; token = ''; exit = $boundaryExit; detail = "数据库边界查询失败（exit=$boundaryExit，value='$boundary'）" }
    }
    $parts = $boundary -split '\|', 2
    return @{ ok = $true; token = (New-CursorToken -TimeText $parts[0] -IdText $parts[1]); exit = 0; detail = '' }
}

# 任何异常退出都必须清理合成 BENCH- 订单，避免残留百万行污染测试库。
$mdPath = $null
$jsonOut = $null
$script:paginationIssues = [System.Collections.Generic.List[string]]::new()
$script:paginationCleanupOk = $true
$script:paginationCleanupDetail = ''
try {
. "$PSScriptRoot/regression/test-login.ps1"
$login = Invoke-TestLogin -BaseUrl $BaseUrl -User $Username -Pass $Password -InvokeApi { param($m, $p, $b, $t) Invoke-Api $m $p $b $t }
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
    if ($script:lastSqlExitCode -ne 0) { throw "清理旧 BENCH- 订单失败，mysql 退出码 $($script:lastSqlExitCode)" }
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
if ($benchCount -ne $BenchRows) { throw "造数校验失败：BENCH- 订单=$benchCount，目标=$BenchRows" }
$hasIndex = [int](Sql-Scalar "SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='o_order' AND index_name='idx_order_cursor_create_id'")
$hasOrderIndex = [int](Sql-Scalar "SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='o_order' AND index_name='idx_order_time_id'")
Write-Host "造数完成：总订单=$total  BENCH=$benchCount  逐日游标索引=$hasIndex  订单排序索引(idx_order_time_id)=$hasOrderIndex  耗时=$([Math]::Round($swSeed.Elapsed.TotalSeconds,1))s"
if ($hasOrderIndex -eq 0) { $script:paginationIssues.Add('缺少 idx_order_time_id 迁移（docs/migrations/20261220_order_time_id_index.sql），/order/list 排序会退化为 filesort') }

# 1) OFFSET 基准：随机页（保留旧基准，含 total 统计与 OFFSET 扫描）
#    每个样本必须：HTTP/业务成功 + 返回完整 PageSize 行 + 每行 ID 有效且页内不重复 +
#    与独立 SQL（ORDER BY order_time DESC, id DESC 同页 ID）逐项一致；任一不满足计为失败样本。
$maxPage = [Math]::Max(1, [int][Math]::Floor($total / $PageSize))
$lat = [System.Collections.Generic.List[double]]::new()
$okCount = 0; $failCount = 0; $firstFail = ""
$randomVerified = 0; $randomSqlFailures = 0
for ($i = 0; $i -lt $Samples; $i++) {
    $page = Get-Random -Minimum 1 -Maximum ($maxPage + 1)
    $s = [System.Diagnostics.Stopwatch]::StartNew()
    $r = Invoke-Api Get "/api/erp-api/order/list?pageNum=$page&pageSize=$PageSize" $null $token
    $s.Stop()
    $lat.Add($s.Elapsed.TotalMilliseconds)
    $pageCheck = Test-OrderPageRows -Response $r -ExpectedCount $PageSize -Context "OFFSET 随机页 page=$page" -ExpectedTotal $total
    $sampleOk = $pageCheck.ok
    $sampleDetail = $pageCheck.detail
    if ($sampleOk) {
        $expPage = Get-SqlPageIds -OrderBy "order_time DESC, id DESC" -Offset (($page - 1) * $PageSize) -Limit $PageSize
        if (-not $expPage.ok) {
            $randomSqlFailures++
            $sampleOk = $false
            $sampleDetail = "独立 SQL 执行失败：$($expPage.detail)"
        }
        else {
            $cmp = Compare-OrderPageIds -ActualIds $pageCheck.ids -ExpectedIds $expPage.ids -Context "OFFSET 随机页 page=$page"
            if (-not $cmp.ok) { $sampleOk = $false; $sampleDetail = $cmp.detail }
        }
    }
    if ($sampleOk) {
        $okCount++; $randomVerified++
    }
    else {
        $failCount++
        if (-not $firstFail) { $firstFail = "page=$page $sampleDetail" }
    }
}
$ms = [double[]]$lat.ToArray()
$sum = ($ms | Measure-Object -Sum).Sum
$offsetAll = Summarize $ms
$offsetAll.throughputReqPerSec = [Math]::Round($Samples / ($sum / 1000.0), 1)

# 2) 深分页对照：同一页号分别走 OFFSET 与游标，并比对返回的订单 ID 顺序。
#   排序口径说明：/order/list 按 order_time DESC, id DESC；/order/cursor 按 create_time DESC, id DESC。
#   真实订单两时间可能不同，直接比对任意页会假失败；因此同页 ID 比对只在合成 BENCH- 数据区内进行
#   （BENCH- 的 order_time=create_time 且秒级唯一，且 order_time=2030 年排在所有真实订单之前），
#   其他深分页仍逐个校验“当前页行数/ID + 与独立 SQL 期望一致”，但不做跨口径的顺序比对。
$deepFrom = [Math]::Max(2, [int]($maxPage * 0.9))
$benchMaxPage = [int][Math]::Floor($benchCount / $PageSize)
$compareFrom = [Math]::Min($deepFrom, $benchMaxPage)
$compareTo = $benchMaxPage
$offsetDeepLat = [System.Collections.Generic.List[double]]::new()
$cursorDeepLat = [System.Collections.Generic.List[double]]::new()
$cursorOk = 0; $cursorFail = 0; $cursorFirstFail = ""
$offsetDeepOk = 0; $offsetDeepFail = 0; $offsetDeepFirstFail = ""
$offsetDeepSqlFailures = 0; $cursorDeepSqlFailures = 0; $boundarySqlFailures = 0
$boundaryChecked = 0; $boundaryMatched = 0
$compareTarget = [Math]::Min(5, $DeepSamples)
for ($i = 0; $i -lt $DeepSamples; $i++) {
    $page = $null
    if ($i -lt $compareTarget -and $compareTo -ge $compareFrom -and $compareFrom -ge 1) {
        # 前几次深分页采样固定在合成数据区（仍属于深分页范围），用于确定性的同页 ID 比对
        $page = Get-Random -Minimum $compareFrom -Maximum ($compareTo + 1)
    } else {
        $page = Get-Random -Minimum $deepFrom -Maximum ($maxPage + 1)
    }
    $eligibleForCompare = ($i -lt $compareTarget -and $page -ge $compareFrom -and $page -le $compareTo)
    $offsetOffset = ($page - 1) * $PageSize
    $s = [System.Diagnostics.Stopwatch]::StartNew()
    $offsetResp = Invoke-Api Get "/api/erp-api/order/list?pageNum=$page&pageSize=$PageSize" $null $token
    $s.Stop()
    $offsetPageCheck = Test-OrderPageRows -Response $offsetResp -ExpectedCount $PageSize -Context "OFFSET 深分页 page=$page" -ExpectedTotal $total
    $offsetThisOk = $false
    $offsetProblem = $offsetPageCheck.detail
    if ($offsetPageCheck.ok) {
        $expOff = Get-SqlPageIds -OrderBy "order_time DESC, id DESC" -Offset $offsetOffset -Limit $PageSize
        if (-not $expOff.ok) {
            $offsetDeepSqlFailures++
            $offsetProblem = "独立 SQL 执行失败：$($expOff.detail)"
        }
        else {
            $cmpOff = Compare-OrderPageIds -ActualIds $offsetPageCheck.ids -ExpectedIds $expOff.ids -Context "OFFSET 深分页 page=$page"
            if ($cmpOff.ok) { $offsetThisOk = $true } else { $offsetProblem = $cmpOff.detail }
        }
    }
    if ($offsetThisOk) {
        $offsetDeepOk++; $offsetDeepLat.Add($s.Elapsed.TotalMilliseconds)
    }
    else {
        $offsetDeepFail++
        if (-not $offsetDeepFirstFail) { $offsetDeepFirstFail = "page=$page $offsetProblem" }
    }

    $boundaryOffset = [Math]::Max(0, ($page - 1) * $PageSize - 1)
    $boundaryInfo = Get-CursorTokenBeforeOffset -Offset $boundaryOffset
    if (-not $boundaryInfo.ok) {
        $boundarySqlFailures++
        $cursorFail++
        if (-not $cursorFirstFail) { $cursorFirstFail = "page=$page $($boundaryInfo.detail)" }
        continue
    }
    $cursorToken = $boundaryInfo.token
    $encoded = [uri]::EscapeDataString($cursorToken)
    $s2 = [System.Diagnostics.Stopwatch]::StartNew()
    $cursorResp = Invoke-Api Get "/api/erp-api/order/cursor?pageSize=$PageSize&includeTotal=false&cursor=$encoded" $null $token
    $s2.Stop()
    $cursorPageCheck = Test-OrderPageRows -Response $cursorResp -ExpectedCount $PageSize -Context "游标深分页 page=$page"
    $cursorStateCheck = Test-OrderCursorState -Response $cursorResp -ExpectedCount $PageSize -ExpectedTotal $total -Offset $offsetOffset -Context "游标深分页 page=$page"
    $cursorThisOk = $false
    $cursorProblem = $cursorPageCheck.detail
    if (-not $cursorPageCheck.ok) { }
    elseif (-not $cursorStateCheck.ok) {
        $cursorProblem = $cursorStateCheck.detail
    }
    else {
        $expCur = Get-SqlPageIds -OrderBy "create_time DESC, id DESC" -Offset $offsetOffset -Limit $PageSize
        if (-not $expCur.ok) {
            $cursorDeepSqlFailures++
            $cursorProblem = "独立 SQL 执行失败：$($expCur.detail)"
        }
        else {
            $cmpCur = Compare-OrderPageIds -ActualIds $cursorPageCheck.ids -ExpectedIds $expCur.ids -Context "游标深分页 page=$page"
            if ($cmpCur.ok) { $cursorThisOk = $true } else { $cursorProblem = $cmpCur.detail }
        }
    }
    if ($cursorThisOk) {
        $cursorOk++; $cursorDeepLat.Add($s2.Elapsed.TotalMilliseconds)
        if ($eligibleForCompare -and $offsetThisOk) {
            $boundaryChecked++
            $sameCmp = Compare-OrderPageIds -ActualIds $offsetPageCheck.ids -ExpectedIds $cursorPageCheck.ids -Context "合成数据区同页 page=$page"
            if ($sameCmp.ok) { $boundaryMatched++ }
        }
    }
    else {
        $cursorFail++
        if (-not $cursorFirstFail) { $cursorFirstFail = "page=$page $cursorProblem" }
    }
}
if ($boundaryChecked -ne $compareTarget) {
    $script:paginationIssues.Add("同页 ID 顺序校验未完成：计划 $compareTarget 次，实际完成 $boundaryChecked 次（OFFSET 深分页失败 $offsetDeepFail，游标失败 $cursorFail，边界 SQL 失败 $boundarySqlFailures）")
}
if ($boundaryMatched -ne $boundaryChecked) {
    $script:paginationIssues.Add("合成数据区同页 ID 顺序不一致：$boundaryMatched/$boundaryChecked（/order/list 应按 order_time DESC,id DESC，/order/cursor 按 create_time DESC,id DESC）")
}
foreach ($iss in @(Get-PaginationCoverageIssues -Planned $Samples -Verified $randomVerified -Failed $failCount -SqlFailures $randomSqlFailures -Label 'OFFSET 随机页')) {
    $script:paginationIssues.Add($iss)
}
foreach ($iss in @(Get-PaginationCoverageIssues -Planned $DeepSamples -Verified $offsetDeepOk -Failed $offsetDeepFail -SqlFailures $offsetDeepSqlFailures -Label 'OFFSET 深分页')) {
    $script:paginationIssues.Add($iss)
}
foreach ($iss in @(Get-PaginationCoverageIssues -Planned $DeepSamples -Verified $cursorOk -Failed $cursorFail -SqlFailures ($boundarySqlFailures + $cursorDeepSqlFailures) -Label '游标深分页')) {
    $script:paginationIssues.Add($iss)
}
if ($boundarySqlFailures -gt 0) {
    $script:paginationIssues.Add("数据库边界查询失败 $boundarySqlFailures 次，不能判定游标深分页完整采样")
}

# 首页游标（带 total 统计）单独测量一次；同时校验完整行数、ID 与独立 SQL 期望
$s = [System.Diagnostics.Stopwatch]::StartNew()
$firstPage = Invoke-Api Get "/api/erp-api/order/cursor?pageSize=$PageSize&includeTotal=true" $null $token
$s.Stop()
$cursorFirstPageMs = [Math]::Round($s.Elapsed.TotalMilliseconds, 1)
$firstPageCheck = Test-OrderPageRows -Response $firstPage -ExpectedCount $PageSize -Context "游标首页" -ExpectedTotal $total
$firstPageState = Test-OrderCursorState -Response $firstPage -ExpectedCount $PageSize -ExpectedTotal $total -Offset 0 -Context "游标首页"
$firstPageOk = $false
$firstPageProblem = ''
if (-not $firstPageCheck.ok) {
    $firstPageProblem = $firstPageCheck.detail
}
elseif (-not $firstPageState.ok) {
    $firstPageProblem = $firstPageState.detail
}
else {
    $expFirst = Get-SqlPageIds -OrderBy "create_time DESC, id DESC" -Offset 0 -Limit $PageSize
    if (-not $expFirst.ok) {
        $cursorDeepSqlFailures++
        $firstPageProblem = "独立 SQL 执行失败：$($expFirst.detail)"
    }
    else {
        $cmpFirst = Compare-OrderPageIds -ActualIds $firstPageCheck.ids -ExpectedIds $expFirst.ids -Context "游标首页"
        if ($cmpFirst.ok) { $firstPageOk = $true } else { $firstPageProblem = $cmpFirst.detail }
    }
}
if (-not $firstPageOk) {
    $script:paginationIssues.Add("游标首页或总数校验失败：$firstPageProblem（首屏 $cursorFirstPageMs ms，仅计耗时）")
}

# 3) 连续翻页：同一接口连续取多页，逐页与独立 SQL 校验且合并后不得重复/漏单
$continuousPages = [Math]::Min(3, $maxPage)
$continuousStartPage = 1
if ($compareTo -ge $compareFrom -and ($compareTo - $compareFrom + 1) -ge $continuousPages) {
    $continuousStartPage = Get-Random -Minimum $compareFrom -Maximum ($compareTo - $continuousPages + 2)
}
$continuousOffsetOk = $false
$continuousOffsetProblem = ''
$continuousOffsetIds = [System.Collections.Generic.List[string]]::new()
for ($k = 0; $k -lt $continuousPages; $k++) {
    $p = $continuousStartPage + $k
    $resp = Invoke-Api Get "/api/erp-api/order/list?pageNum=$p&pageSize=$PageSize" $null $token
    $pc = Test-OrderPageRows -Response $resp -ExpectedCount $PageSize -Context "OFFSET 连续翻页 page=$p" -ExpectedTotal $total
    if (-not $pc.ok) { $continuousOffsetProblem = $pc.detail; break }
    $expCont = Get-SqlPageIds -OrderBy "order_time DESC, id DESC" -Offset (($p - 1) * $PageSize) -Limit $PageSize
    if (-not $expCont.ok) { $continuousOffsetProblem = "独立 SQL 执行失败（$($expCont.detail)）"; break }
    $cmpCont = Compare-OrderPageIds -ActualIds $pc.ids -ExpectedIds $expCont.ids -Context "OFFSET 连续翻页 page=$p"
    if (-not $cmpCont.ok) { $continuousOffsetProblem = $cmpCont.detail; break }
    foreach ($id in $pc.ids) { $continuousOffsetIds.Add([string]$id) }
}
if (-not $continuousOffsetProblem) {
    $seqOff = Test-OrderIdSequence -Ids $continuousOffsetIds.ToArray() -ExpectedCount ($continuousPages * $PageSize) -Context "OFFSET 连续翻页（页 $continuousStartPage..$($continuousStartPage + $continuousPages - 1)）"
    if (-not $seqOff.ok) { $continuousOffsetProblem = $seqOff.detail }
    else {
        $expCombined = Get-SqlPageIds -OrderBy "order_time DESC, id DESC" -Offset (($continuousStartPage - 1) * $PageSize) -Limit ($continuousPages * $PageSize)
        if (-not $expCombined.ok) { $continuousOffsetProblem = "独立 SQL 执行失败（$($expCombined.detail)）" }
        else {
            $cmpCombined = Compare-OrderPageIds -ActualIds $continuousOffsetIds.ToArray() -ExpectedIds $expCombined.ids -Context "OFFSET 连续翻页合并结果"
            if (-not $cmpCombined.ok) { $continuousOffsetProblem = $cmpCombined.detail }
            else { $continuousOffsetOk = $true }
        }
    }
}
if (-not $continuousOffsetOk) {
    $script:paginationIssues.Add("连续翻页校验失败（OFFSET，起始页 $continuousStartPage，计划 $continuousPages 页）：$continuousOffsetProblem")
}

$continuousCursorOk = $false
$continuousCursorProblem = ''
$continuousCursorIds = [System.Collections.Generic.List[string]]::new()
if (-not $firstPageOk) {
    $continuousCursorProblem = "首页校验未通过（$firstPageProblem）"
}
else {
    foreach ($id in $firstPageCheck.ids) { $continuousCursorIds.Add([string]$id) }
    $nextCursor = [string]$firstPage.nextCursor
    for ($pageNo = 1; $pageNo -lt $continuousPages; $pageNo++) {
        if (-not $nextCursor) {
            $continuousCursorProblem = "第 $($pageNo + 1) 页缺少 nextCursor，提前结束（已完成 $pageNo/$continuousPages 页）"
            break
        }
        $encNext = [uri]::EscapeDataString($nextCursor)
        $cResp = Invoke-Api Get "/api/erp-api/order/cursor?pageSize=$PageSize&includeTotal=false&cursor=$encNext" $null $token
        $cPc = Test-OrderPageRows -Response $cResp -ExpectedCount $PageSize -Context "游标连续翻页 page=$($pageNo + 1)"
        $cState = Test-OrderCursorState -Response $cResp -ExpectedCount $PageSize -ExpectedTotal $total -Offset ($pageNo * $PageSize) -Context "游标连续翻页 page=$($pageNo + 1)"
        if (-not $cPc.ok) { $continuousCursorProblem = $cPc.detail; break }
        if (-not $cState.ok) { $continuousCursorProblem = $cState.detail; break }
        $expCurCont = Get-SqlPageIds -OrderBy "create_time DESC, id DESC" -Offset ($pageNo * $PageSize) -Limit $PageSize
        if (-not $expCurCont.ok) { $continuousCursorProblem = "独立 SQL 执行失败（$($expCurCont.detail)）"; break }
        $cmpCurCont = Compare-OrderPageIds -ActualIds $cPc.ids -ExpectedIds $expCurCont.ids -Context "游标连续翻页 page=$($pageNo + 1)"
        if (-not $cmpCurCont.ok) { $continuousCursorProblem = $cmpCurCont.detail; break }
        foreach ($id in $cPc.ids) { $continuousCursorIds.Add([string]$id) }
        $nextCursor = if ($null -ne $cResp.nextCursor) { [string]$cResp.nextCursor } else { '' }
    }
    if (-not $continuousCursorProblem) {
        $seqCur = Test-OrderIdSequence -Ids $continuousCursorIds.ToArray() -ExpectedCount ($continuousPages * $PageSize) -Context "游标连续翻页（前 $continuousPages 页）"
        if (-not $seqCur.ok) { $continuousCursorProblem = $seqCur.detail }
        else { $continuousCursorOk = $true }
    }
}
if (-not $continuousCursorOk) {
    $script:paginationIssues.Add("连续翻页校验失败（游标，计划 $continuousPages 页）：$continuousCursorProblem")
}

if ($failCount -gt 0) { $script:paginationIssues.Add("OFFSET 随机页存在失败请求或数据不一致：$failCount/$Samples（$firstFail）") }
if ($offsetDeepFail -gt 0) { $script:paginationIssues.Add("OFFSET 深分页存在失败请求或数据不一致：$offsetDeepFail/$DeepSamples（$offsetDeepFirstFail）") }
if ($cursorFail -gt 0) { $script:paginationIssues.Add("游标深分页存在失败请求或数据不一致：$cursorFail/$DeepSamples（$cursorFirstFail）") }

# 4) 末页 / 非完整末页 / 超出末页校验：业务码、total、行数、ID 顺序、hasMore/nextCursor 均必须与真实剩余数据一致
$lastPageNo = [int][Math]::Ceiling($total / $PageSize)
$lastOffset = ($lastPageNo - 1) * $PageSize
$lastCount = $total - $lastOffset
$lastPageProblems = [System.Collections.Generic.List[string]]::new()
$lastPageBoundaryFailures = 0

# 4.1 OFFSET 末页
$lastOffsetResp = Invoke-Api Get "/api/erp-api/order/list?pageNum=$lastPageNo&pageSize=$PageSize" $null $token
$lastOffsetPc = Test-OrderPageRows -Response $lastOffsetResp -ExpectedCount $lastCount -Context "OFFSET 末页 page=$lastPageNo pageSize=$PageSize" -ExpectedTotal $total
if (-not $lastOffsetPc.ok) {
    $lastPageProblems.Add("OFFSET 末页失败：$($lastOffsetPc.detail)")
}
else {
    $expLastOffset = Get-SqlPageIds -OrderBy "order_time DESC, id DESC" -Offset $lastOffset -Limit $lastCount
    if (-not $expLastOffset.ok) {
        $lastPageProblems.Add("OFFSET 末页独立 SQL 失败：$($expLastOffset.detail)")
    }
    else {
        $cmpLastOffset = Compare-OrderPageIds -ActualIds $lastOffsetPc.ids -ExpectedIds $expLastOffset.ids -Context "OFFSET 末页 page=$lastPageNo"
        if (-not $cmpLastOffset.ok) { $lastPageProblems.Add($cmpLastOffset.detail) }
    }
}

# 4.2 游标末页：hasMore 必须为 false，nextCursor 必须为空
$lastCursorQuery = "/api/erp-api/order/cursor?pageSize=$PageSize&includeTotal=false"
$lastCursorReady = $true
if ($lastOffset -gt 0) {
    $lb = Get-CursorTokenBeforeOffset -Offset ($lastOffset - 1)
    if (-not $lb.ok) {
        $lastPageBoundaryFailures++
        $lastPageProblems.Add("游标末页 $($lb.detail)")
        $lastCursorReady = $false
    }
    else {
        $lastCursorQuery += "&cursor=" + [uri]::EscapeDataString($lb.token)
    }
}
if ($lastCursorReady) {
    $lastCurResp = Invoke-Api Get $lastCursorQuery $null $token
    $lastCurPc = Test-OrderPageRows -Response $lastCurResp -ExpectedCount $lastCount -Context "游标末页 pageSize=$PageSize"
    $lastCurState = Test-OrderCursorState -Response $lastCurResp -ExpectedCount $lastCount -ExpectedTotal $total -Offset $lastOffset -Context "游标末页 pageSize=$PageSize"
    if (-not $lastCurPc.ok) {
        $lastPageProblems.Add("游标末页失败：$($lastCurPc.detail)")
    }
    elseif (-not $lastCurState.ok) {
        $lastPageProblems.Add("游标末页状态失败：$($lastCurState.detail)")
    }
    else {
        $expLastCur = Get-SqlPageIds -OrderBy "create_time DESC, id DESC" -Offset $lastOffset -Limit $lastCount
        if (-not $expLastCur.ok) {
            $lastPageProblems.Add("游标末页独立 SQL 失败：$($expLastCur.detail)")
        }
        else {
            $cmpLastCur = Compare-OrderPageIds -ActualIds $lastCurPc.ids -ExpectedIds $expLastCur.ids -Context "游标末页 pageSize=$PageSize"
            if (-not $cmpLastCur.ok) { $lastPageProblems.Add($cmpLastCur.detail) }
        }
    }
}
$lastPageOk = ($lastPageProblems.Count -eq 0)
$lastPageProblem = ($lastPageProblems -join '；')

# 4.3 OFFSET 超出末页：必须 rows=0 且 total 仍等于真实总数
$beyondLastPageOk = $false
$beyondLastPageProblem = ''
$beyondResp = Invoke-Api Get "/api/erp-api/order/list?pageNum=$($lastPageNo + 1)&pageSize=$PageSize" $null $token
$beyondPc = Test-OrderPageRows -Response $beyondResp -ExpectedCount 0 -Context "OFFSET 超出末页 page=$($lastPageNo + 1)" -ExpectedTotal $total
if ($beyondPc.ok) { $beyondLastPageOk = $true } else { $beyondLastPageProblem = $beyondPc.detail }

# 4.4 非完整末页：选一个不能整除总订单数的 pageSize，确保末页行数 < pageSize
$nonFullLastPageOk = $false
$nonFullLastPageProblem = ''
$nonFullLastPageSize = 0
$tailPageSize = 0
for ($ps = $PageSize + 1; $ps -le 200; $ps++) {
    if (($total % $ps) -ne 0) { $tailPageSize = $ps; break }
}
if ($tailPageSize -eq 0) {
    $startPs = [Math]::Min(200, $PageSize - 1)
    for ($ps = $startPs; $ps -ge 2; $ps--) {
        if ($ps -ne $PageSize -and ($total % $ps) -ne 0) { $tailPageSize = $ps; break }
    }
}
if ($tailPageSize -le 0) {
    $nonFullLastPageProblem = "无法选择不整除总订单数 $total 的 pageSize（当前 $PageSize）"
}
else {
    $nonFullLastPageSize = $tailPageSize
    $tailLastPageNo = [int][Math]::Ceiling($total / $tailPageSize)
    $tailOffset = ($tailLastPageNo - 1) * $tailPageSize
    $tailCount = $total - $tailOffset
    $nonFullProblems = [System.Collections.Generic.List[string]]::new()
    $tailOffsetResp = Invoke-Api Get "/api/erp-api/order/list?pageNum=$tailLastPageNo&pageSize=$tailPageSize" $null $token
    $tailOffsetPc = Test-OrderPageRows -Response $tailOffsetResp -ExpectedCount $tailCount -Context "OFFSET 非完整末页 page=$tailLastPageNo pageSize=$tailPageSize" -ExpectedTotal $total
    if (-not $tailOffsetPc.ok) {
        $nonFullProblems.Add("OFFSET 非完整末页失败：$($tailOffsetPc.detail)")
    }
    else {
        $expTailOffset = Get-SqlPageIds -OrderBy "order_time DESC, id DESC" -Offset $tailOffset -Limit $tailCount
        if (-not $expTailOffset.ok) {
            $nonFullProblems.Add("OFFSET 非完整末页独立 SQL 失败：$($expTailOffset.detail)")
        }
        else {
            $cmpTailOffset = Compare-OrderPageIds -ActualIds $tailOffsetPc.ids -ExpectedIds $expTailOffset.ids -Context "OFFSET 非完整末页 pageSize=$tailPageSize"
            if (-not $cmpTailOffset.ok) { $nonFullProblems.Add($cmpTailOffset.detail) }
        }
    }
    $tailCursorQuery = "/api/erp-api/order/cursor?pageSize=$tailPageSize&includeTotal=false"
    $tailCursorReady = $true
    if ($tailOffset -gt 0) {
        $tb = Get-CursorTokenBeforeOffset -Offset ($tailOffset - 1)
        if (-not $tb.ok) {
            $lastPageBoundaryFailures++
            $nonFullProblems.Add("游标非完整末页 $($tb.detail)")
            $tailCursorReady = $false
        }
        else {
            $tailCursorQuery += "&cursor=" + [uri]::EscapeDataString($tb.token)
        }
    }
    if ($tailCursorReady) {
        $tailCurResp = Invoke-Api Get $tailCursorQuery $null $token
        $tailCurPc = Test-OrderPageRows -Response $tailCurResp -ExpectedCount $tailCount -Context "游标非完整末页 pageSize=$tailPageSize"
        $tailCurState = Test-OrderCursorState -Response $tailCurResp -ExpectedCount $tailCount -ExpectedTotal $total -Offset $tailOffset -Context "游标非完整末页 pageSize=$tailPageSize"
        if (-not $tailCurPc.ok) {
            $nonFullProblems.Add("游标非完整末页失败：$($tailCurPc.detail)")
        }
        elseif (-not $tailCurState.ok) {
            $nonFullProblems.Add("游标非完整末页状态失败：$($tailCurState.detail)")
        }
        else {
            $expTailCur = Get-SqlPageIds -OrderBy "create_time DESC, id DESC" -Offset $tailOffset -Limit $tailCount
            if (-not $expTailCur.ok) {
                $nonFullProblems.Add("游标非完整末页独立 SQL 失败：$($expTailCur.detail)")
            }
            else {
                $cmpTailCur = Compare-OrderPageIds -ActualIds $tailCurPc.ids -ExpectedIds $expTailCur.ids -Context "游标非完整末页 pageSize=$tailPageSize"
                if (-not $cmpTailCur.ok) { $nonFullProblems.Add($cmpTailCur.detail) }
            }
        }
    }
    $nonFullLastPageOk = ($nonFullProblems.Count -eq 0)
    $nonFullLastPageProblem = ($nonFullProblems -join '；')
}
if (-not $lastPageOk) { $script:paginationIssues.Add("末页校验失败（pageSize=$PageSize，page=$lastPageNo）：$lastPageProblem") }
if (-not $beyondLastPageOk) { $script:paginationIssues.Add("超出末页校验失败：$beyondLastPageProblem") }
if (-not $nonFullLastPageOk) { $script:paginationIssues.Add("非完整末页校验失败（pageSize=$nonFullLastPageSize）：$nonFullLastPageProblem") }

# 5) 执行计划验证：深分页必须使用 (order_time, id) 索引且不出现 filesort/Sort
$explainOffset = [Math]::Max(0, ($deepFrom - 1) * $PageSize)
$explainText = ""
$explainUsesIndex = $false
$explainHasSort = $false
try {
    $explainText = ((Invoke-Sql "EXPLAIN ANALYZE SELECT id FROM o_order ORDER BY order_time DESC, id DESC LIMIT $explainOffset, $PageSize") -join "`n")
    $explainUsesIndex = ($explainText -match 'idx_order_time_id')
    $explainHasSort = ($explainText -match '(?im)(^|\s)(Sort|filesort)(:|\s)' -or $explainText -match '\bfilesort\b')
} catch { $explainText = "EXPLAIN ANALYZE 执行失败：$($_.Exception.Message)" }
if (-not $explainUsesIndex) { $script:paginationIssues.Add("EXPLAIN ANALYZE 未使用 idx_order_time_id：$($explainText -replace "`r?`n", ' | ')") }
if ($explainHasSort) { $script:paginationIssues.Add("EXPLAIN ANALYZE 仍出现 Sort/filesort：$($explainText -replace "`r?`n", ' | ')") }

$offsetDeep = Summarize ([double[]]$offsetDeepLat.ToArray())
$cursorDeep = Summarize ([double[]]$cursorDeepLat.ToArray())

# 4) 性能验收阈值（防止修复排序后性能退化仍显示 PASS）
if ($MaxOffsetRandomP95Ms -le 0) { $MaxOffsetRandomP95Ms = 0 }
if ($MaxOffsetDeepP95Ms -le 0) { $MaxOffsetDeepP95Ms = 0 }
if ($MaxCursorDeepP95Ms -le 0) { $MaxCursorDeepP95Ms = 0 }
if ($MaxOffsetRandomP95Ms -gt 0 -and $offsetAll.p95 -gt $MaxOffsetRandomP95Ms) { $script:paginationIssues.Add("OFFSET 随机页 P95=$($offsetAll.p95)ms 超过阈值 $MaxOffsetRandomP95Ms ms") }
if ($MaxOffsetDeepP95Ms -gt 0 -and $offsetDeep.p95 -gt $MaxOffsetDeepP95Ms) { $script:paginationIssues.Add("OFFSET 深分页 P95=$($offsetDeep.p95)ms 超过阈值 $MaxOffsetDeepP95Ms ms") }
if ($MaxCursorDeepP95Ms -gt 0 -and $cursorDeep.p95 -gt $MaxCursorDeepP95Ms) { $script:paginationIssues.Add("游标深分页 P95=$($cursorDeep.p95)ms 超过阈值 $MaxCursorDeepP95Ms ms") }

Write-Host ("OFFSET 随机页：总订单={0}  采样={1}  校验通过={2}  失败={3}  平均={4}ms  P50={5}ms  P95={6}ms  P99={7}ms  最大={8}ms" -f $total, $Samples, $okCount, $failCount, $offsetAll.avg, $offsetAll.p50, $offsetAll.p95, $offsetAll.p99, $offsetAll.max)
Write-Host ("深分页（页号 >= {0}，{1} 次）：OFFSET 通过={2} 失败={3} 平均={4}ms P95={5}ms；游标 通过={6} 失败={7} 平均={8}ms P95={9}ms；同页 ID 比对 {10}/{11}（计划 {12}）；边界 SQL 失败={13}" -f $deepFrom, $DeepSamples, $offsetDeepOk, $offsetDeepFail, $offsetDeep.avg, $offsetDeep.p95, $cursorOk, $cursorFail, $cursorDeep.avg, $cursorDeep.p95, $boundaryMatched, $boundaryChecked, $compareTarget, $boundarySqlFailures)
Write-Host ("数据校验：随机页每页满 {0} 行且与独立 SQL 一致；连续翻页 OFFSET={1} 游标={2}；游标首页={3}" -f $PageSize, $continuousOffsetOk, $continuousCursorOk, $firstPageOk)
Write-Host ("状态校验：业务code=200、OFFSET total、游标 hasMore/nextCursor；末页={0} 超出末页={1} 非完整末页(pageSize={2})={3}；末页边界SQL失败={4}" -f $lastPageOk, $beyondLastPageOk, $nonFullLastPageSize, $nonFullLastPageOk, $lastPageBoundaryFailures)
Write-Host ("执行计划：idx_order_time_id={0}  Sort/filesort={1}；性能阈值：随机P95<={2}ms 深OFFSET P95<={3}ms 深游标 P95<={4}ms" -f $explainUsesIndex, $explainHasSort, $MaxOffsetRandomP95Ms, $MaxOffsetDeepP95Ms, $MaxCursorDeepP95Ms)

$stamp = Get-Date -Format "yyyyMMdd-HHmmss-fff"
$reportId = [guid]::NewGuid().ToString('N').Substring(0, 6)
$outDir = Join-Path (Split-Path -Parent $MyInvocation.MyCommand.Path) "results"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$jsonOut = Join-Path $outDir "pagination-benchmark-$stamp-$PID-$reportId.json"
[pscustomobject]@{
    at = (Get-Date).ToString("s"); baseUrl = $BaseUrl; database = $Database; rows = $total; benchRows = $benchCount
    samples = $Samples; deepSamples = $DeepSamples; pageSize = $PageSize; maxPage = $maxPage
    seedSeconds = [Math]::Round($swSeed.Elapsed.TotalSeconds, 1); cursorIndexPresent = ($hasIndex -gt 0); orderTimeIndexPresent = ($hasOrderIndex -gt 0)
    # 兼容旧字段（OFFSET 基准）
    success = $okCount; failed = $failCount; firstFail = $firstFail
    latencyMs = [ordered]@{ avg = $offsetAll.avg; p50 = $offsetAll.p50; p95 = $offsetAll.p95; p99 = $offsetAll.p99; max = $offsetAll.max; throughputReqPerSec = $offsetAll.throughputReqPerSec }
    deepPaging = $offsetDeep
    offsetRandomPaging = [ordered]@{ success = $okCount; failed = $failCount; verified = $randomVerified; sqlFailures = $randomSqlFailures; latencyMs = [ordered]@{ avg = $offsetAll.avg; p50 = $offsetAll.p50; p95 = $offsetAll.p95; p99 = $offsetAll.p99; max = $offsetAll.max; throughputReqPerSec = $offsetAll.throughputReqPerSec } }
    deepComparison = [ordered]@{
        pageFrom = $deepFrom; pageSize = $PageSize
        offset = $offsetDeep; cursor = $cursorDeep
        offsetSuccess = $offsetDeepOk; offsetFailed = $offsetDeepFail; offsetFirstFail = $offsetDeepFirstFail; offsetSqlFailures = $offsetDeepSqlFailures
        cursorSuccess = $cursorOk; cursorFailed = $cursorFail; cursorFirstFail = $cursorFirstFail; cursorSqlFailures = $cursorDeepSqlFailures; boundarySqlFailures = $boundarySqlFailures
        samePageIdsPlanned = $compareTarget; samePageIdsChecked = $boundaryChecked; samePageIdsMatched = $boundaryMatched
        cursorFirstPageWithTotalMs = $cursorFirstPageMs
        cursorRequestNote = "后续页 includeTotal=false，仅索引键集范围扫描；首页按需统计一次总数"
    }
    dataValidation = [ordered]@{
        fullPageSize = $PageSize
        requireValidUniqueIds = $true
        requireBusinessCode200 = $true
        verifyOffsetTotal = $true
        verifyCursorState = $true
        verifyWithIndependentSql = $true
        randomPlanned = $Samples; randomVerified = $randomVerified
        offsetDeepPlanned = $DeepSamples; offsetDeepVerified = $offsetDeepOk
        cursorDeepPlanned = $DeepSamples; cursorDeepVerified = $cursorOk
        boundaryQueryFailures = $boundarySqlFailures
        lastPageBoundaryFailures = $lastPageBoundaryFailures
        firstPageOk = $firstPageOk; firstPageProblem = $firstPageProblem
        continuousPages = $continuousPages; continuousStartPage = $continuousStartPage
        continuousOffsetOk = $continuousOffsetOk; continuousOffsetProblem = $continuousOffsetProblem
        continuousCursorOk = $continuousCursorOk; continuousCursorProblem = $continuousCursorProblem
        lastPageNo = $lastPageNo; lastPageExpectedCount = $lastCount
        lastPageOk = $lastPageOk; lastPageProblem = $lastPageProblem
        beyondLastPageOk = $beyondLastPageOk; beyondLastPageProblem = $beyondLastPageProblem
        nonFullLastPageSize = $nonFullLastPageSize
        nonFullLastPageOk = $nonFullLastPageOk; nonFullLastPageProblem = $nonFullLastPageProblem
    }
    explainAnalyze = [ordered]@{ offset = $explainOffset; usesOrderTimeIndex = $explainUsesIndex; hasSort = $explainHasSort; output = $explainText }
    performanceThresholdsMs = [ordered]@{ offsetRandomP95 = $MaxOffsetRandomP95Ms; offsetDeepP95 = $MaxOffsetDeepP95Ms; cursorDeepP95 = $MaxCursorDeepP95Ms }
    acceptanceIssues = @($script:paginationIssues)
} | ConvertTo-Json -Depth 8 | Set-Content -Encoding utf8 $jsonOut

$mdPath = Join-Path $outDir "pagination-benchmark-$stamp-$PID-$reportId.md"
$speedup = if ($cursorDeep.avg -gt 0) { [Math]::Round($offsetDeep.avg / $cursorDeep.avg, 1) } else { 0 }
$issueMd = if ($script:paginationIssues.Count -eq 0) { "- 验收问题：无" } else { "- 验收问题：`n" + (($script:paginationIssues | ForEach-Object { "  - $_" }) -join "`n") }
$md = @"
# 订单分页查询基准（$total 单）

- 时间：$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')
- 环境：$BaseUrl / 库 $Database / pageSize=$PageSize / 游标复合索引存在=$hasIndex / 排序索引 idx_order_time_id 存在=$hasOrderIndex
- 数据：总订单 $total 条（其中本次合成 BENCH- 订单 $benchCount 条，写入耗时 $([Math]::Round($swSeed.Elapsed.TotalSeconds,1))s）
- 随机页（OFFSET 基准）：$Samples 次；深分页对照（页号 >= $deepFrom）：$DeepSamples 次（OFFSET 与游标同一页）
- 数据验收：每个完整页必须返回 $PageSize 行、业务 code=200、ID 有效且页内不重复、与独立 SQL 查询逐项一致；OFFSET 响应 total 必须等于真实总数；游标 hasMore/nextCursor 必须与剩余订单一致且 nextCursor 指向本页最后一条订单；实际完成随机 $randomVerified/$Samples、深分页 OFFSET $offsetDeepOk/$DeepSamples、游标 $cursorOk/$DeepSamples（边界 SQL 失败 $boundarySqlFailures 次）；游标首页校验=$firstPageOk；连续翻页（$continuousPages 页）OFFSET=$continuousOffsetOk / 游标=$continuousCursorOk；末页(page=$lastPageNo, count=$lastCount)=$lastPageOk；超出末页=$beyondLastPageOk；非完整末页(pageSize=$nonFullLastPageSize)=$nonFullLastPageOk（末页边界 SQL 失败 $lastPageBoundaryFailures 次）
- 性能验收阈值（P95，<=0 表示不启用该阈值）：随机页 $MaxOffsetRandomP95Ms ms / 深分页 OFFSET $MaxOffsetDeepP95Ms ms / 深分页游标 $MaxCursorDeepP95Ms ms
$issueMd

| 指标 | OFFSET `/order/list` | 游标 `/order/cursor` |
| --- | ---: | ---: |
| 深分页平均 | $($offsetDeep.avg) ms | $($cursorDeep.avg) ms |
| 深分页 P50 | $($offsetDeep.p50) ms | $($cursorDeep.p50) ms |
| 深分页 P95 | $($offsetDeep.p95) ms | $($cursorDeep.p95) ms |
| 深分页 P99 | $($offsetDeep.p99) ms | $($cursorDeep.p99) ms |
| 深分页最大 | $($offsetDeep.max) ms | $($cursorDeep.max) ms |
| 深分页成功 / 失败 | $offsetDeepOk / $offsetDeepFail | $cursorOk / $cursorFail |
| 同页 ID 顺序一致 | - | $boundaryMatched / $boundaryChecked（计划 $compareTarget） |

OFFSET 随机页基准：成功（校验通过）$okCount / 失败 $failCount，平均 $($offsetAll.avg) ms、P50 $($offsetAll.p50) ms、P95 $($offsetAll.p95) ms、P99 $($offsetAll.p99) ms、最大 $($offsetAll.max) ms、吞吐 $($offsetAll.throughputReqPerSec) req/s。

执行计划（EXPLAIN ANALYZE，OFFSET=$explainOffset）：使用 idx_order_time_id=$explainUsesIndex，出现 Sort/filesort=$explainHasSort。

```
$explainText
```

说明：
- /order/list 使用 ORDER BY order_time DESC, id DESC 与 (order_time, id) 复合索引（idx_order_time_id），保留 pageNum/pageSize 为 OFFSET 基准，包含全表 COUNT 与 OFFSET 扫描。
- /order/cursor 使用 (create_time, id) 复合索引做键集条件查询；首页按需返回 total（本次首页含总数 ${cursorFirstPageMs} ms），后续页 includeTotal=false 不再重复 COUNT。
- 排序口径说明：/order/list 按 order_time DESC,id DESC，/order/cursor 按 create_time DESC,id DESC；真实订单两时间可能不同，因此跨接口同页 ID 比对只在合成 BENCH- 数据区进行（本次采样页号范围 ${compareFrom}~${compareTo}，BENCH- 的 order_time=create_time 且秒级唯一）；各接口自身仍逐页与独立 SQL 期望核对，并在连续翻页检查中确认无重复、无漏单。平均耗时约 $speedup 倍差距（或说明：游标未优于 OFFSET 时如实记录）。
- 原始数据：$(Split-Path -Leaf $jsonOut)
"@
$md | Set-Content -Encoding utf8 $mdPath
}
finally {
    if (-not $KeepData) {
        Write-Host "清理合成订单（BENCH-%）并查询确认清零..."
        $script:paginationCleanupOk = $false
        try {
            [void](Invoke-Sql "DELETE FROM o_order WHERE order_num LIKE 'BENCH-%'")
            $delCode = $script:lastSqlExitCode
            $remainText = Sql-Scalar "SELECT COUNT(*) FROM o_order WHERE order_num LIKE 'BENCH-%'"
            $verifyCode = $script:lastSqlExitCode
            $remaining = -1
            if ($remainText -match '^\d+$') { $remaining = [int]$remainText }
            $script:paginationCleanupDetail = "deleteExit=$delCode verifyExit=$verifyCode remaining=$remaining"
            if ($delCode -eq 0 -and $verifyCode -eq 0 -and $remaining -eq 0) {
                $script:paginationCleanupOk = $true
                Write-Host "清理校验通过：BENCH- 订单剩余 0 条"
            }
            else {
                Write-Host "清理校验失败：$($script:paginationCleanupDetail)"
            }
        }
        catch {
            $script:paginationCleanupDetail = "清理异常：$($_.Exception.Message)"
            Write-Host $script:paginationCleanupDetail
        }
    } else {
        $script:paginationCleanupOk = $true
        $script:paginationCleanupDetail = "保留合成订单（-KeepData）"
        Write-Host "保留合成订单（-KeepData）"
    }
}
if (-not $script:paginationCleanupOk) {
    $script:paginationIssues.Add("合成订单清理校验失败：$($script:paginationCleanupDetail)")
}
Write-Host ("清理状态：{0}（{1}）" -f $script:paginationCleanupOk, $script:paginationCleanupDetail)
Write-Host "报告：$mdPath"
Write-Host "数据：$jsonOut"
# 将清理结果回写到本次报告（清理在 finally 中执行，晚于初次写报告）
if ($jsonOut -and (Test-Path -LiteralPath $jsonOut)) {
    try {
        $reportObj = Get-Content -LiteralPath $jsonOut -Raw -Encoding UTF8 | ConvertFrom-Json
        $reportObj | Add-Member -NotePropertyName cleanup -NotePropertyValue ([ordered]@{ ok = $script:paginationCleanupOk; detail = $script:paginationCleanupDetail }) -Force
        $reportObj.acceptanceIssues = @($script:paginationIssues)
        $reportObj | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $jsonOut -Encoding utf8
    }
    catch { }
}
if ($mdPath -and (Test-Path -LiteralPath $mdPath)) {
    Add-Content -LiteralPath $mdPath -Encoding utf8 -Value ("`n清理校验：ok=$($script:paginationCleanupOk)，$($script:paginationCleanupDetail)。")
}
if ($script:paginationIssues.Count -gt 0) {
    Write-Host ("验收失败（{0} 项）：{1}" -f $script:paginationIssues.Count, ($script:paginationIssues -join '；'))
    exit 1
}
Write-Host "验收通过：无失败请求、执行计划与性能阈值均满足、清理校验通过。"
exit 0