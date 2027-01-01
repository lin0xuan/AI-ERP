# AI ERP 写路径并发压测 + 读路径基准（可重复执行）
#
# 场景：
#   S1 同一出库单 100 并发 post            —— 仅 1 次成功，库存只扣一次
#   S2 同一采购单 100 并发 receive         —— 仅 1 次成功，库存只加一次
#   S3 100 张出库单并发 post 抢 10 件库存   —— 恰好 10 次成功，无超卖、无负库存
#   S4 同一 requestKey 100 并发创建草稿     —— 幂等，只生成一张单据
#   S5 订单列表分页查询（2500 单）           —— 200 次随机页查询 P50/P95/P99
#
# 用法：
#   $env:MYSQL_PASSWORD = "your-mysql-password"
#   .\evaluation\concurrency-stress.ps1
param(
    [string]$BaseUrl = "http://127.0.0.1:8088",
    [string]$Username = "admin",
    [string]$Password = "QHerp@23",
    [string]$ApproverName = "e2e_approver",
    [string]$ApproverPassword = "QHerp@23",
    [string]$FinanceName = "e2e_finance",
    [string]$FinancePassword = "QHerp@23",
    [int]$Concurrency = 100,
    [int]$PageSamples = 200,
    [string]$MysqlPath = "C:\00x_app\environment\mysql-8.4.11\mysql-8.4.11-winx64\bin\mysql.exe",
    [string]$MysqlHost = "127.0.0.1",
    [int]$MysqlPort = 3306,
    [string]$MysqlUser = "root",
    [string]$MysqlPassword = $env:MYSQL_PASSWORD,
    [string]$Database = "qihang-erp"
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "regression\test-guard.ps1")
Assert-IsolatedTestEnvironment -ScriptName $MyInvocation.MyCommand.Name -BaseUrl $BaseUrl -MysqlHost $MysqlHost -MysqlPort $MysqlPort -Database $Database
if (-not $MysqlPassword) { throw "请先设置环境变量 MYSQL_PASSWORD" }

$script:results = [System.Collections.Generic.List[object]]::new()
$script:metrics = [System.Collections.Generic.List[object]]::new()

function Check {
    param([string]$Step, [string]$Name, [bool]$Pass, [string]$Expected = "", [string]$Actual = "")
    $script:results.Add([pscustomobject]@{ step = $Step; check = $Name; pass = $Pass; expected = $Expected; actual = $Actual })
    $tag = "FAIL"; if ($Pass) { $tag = "PASS" }
    Write-Host ("[{0}] {1} | {2} | 期望={3} 实际={4}" -f $tag, $Step, $Name, $Expected, $Actual)
}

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
    # mysql.exe 客户端在 Windows 默认块缓冲 stdout，偶发进程退出时未刷新导致 exit=0 但 stdout 空（服务端 SUM_ROWS_SENT 已完整发送）；
    # 加 --unbuffered 强制逐行立即 fflush 到管道，并用 ProcessStartInfo 显式 UTF-8 读写、并发读 stdout/stderr 防死锁；
    # 非零退出或超时显式抛错（本脚本 SQL 均为预期成功语句，不放宽任何断言）。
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
            throw "mysql 客户端执行超时（120秒），已终止进程"
        }
        if ($p.ExitCode -ne 0) {
            $errClean = ([string]$tErr.Result -replace 'mysql: \[Warning\] Using a password on the command line interface can be insecure\.?', '').Trim()
            throw "mysql 执行失败（exit=$($p.ExitCode)）：$errClean"
        }
        return @(([string]$tOut.Result) -split "`r?`n" | Where-Object { $_ -ne '' } | ForEach-Object { $_.TrimEnd("`r") })
    } finally {
        if (-not $p.HasExited) { try { $p.Kill() } catch { } }
        $p.Dispose()
    }
}
function Sql-Scalar { param([string]$Sql) $rows = @(Invoke-Sql $Sql); if ($rows.Count -eq 0) { return "" }; return ([string]$rows[-1]).Trim() }
function Sql-Exec { param([string]$Sql) [void](Invoke-Sql $Sql) }
function Ok([object]$r) { return ($null -ne $r) -and ($r.code -eq 200) }

function Login {
    param([string]$User, [string]$Pass)
    . "$PSScriptRoot/regression/test-login.ps1"
    $r = Invoke-TestLogin -BaseUrl $BaseUrl -User $User -Pass $Pass -InvokeApi { param($m, $p, $b, $t) Invoke-Api $m $p $b $t }
    if ($r.code -eq 200 -and $r.token) { return $r.token }
    return $null
}

function Op-Action {
    param([string]$Token, [string]$Id, [long]$Version, [string]$Action, [string]$Reason, $Qty = $null)
    $body = @{ version = $Version; action = $Action; reason = $Reason }
    if ($null -ne $Qty) { $body.quantity = $Qty }
    return Invoke-Api Post "/api/erp-api/operations/documents/$Id/actions" $body $Token
}

function Percentile {
    param([double[]]$Values, [double]$P)
    if ($Values.Count -eq 0) { return 0 }
    $sorted = $Values | Sort-Object
    $idx = [Math]::Min($sorted.Count - 1, [Math]::Max(0, [Math]::Ceiling($P * $sorted.Count) - 1))
    return [Math]::Round($sorted[$idx], 1)
}

# 并发执行：$Bodies 中每个元素是一个 JSON 字符串（或 $null 表示无 body），全部并发发出
function Run-ConcurrentPost {
    param([string]$Path, [object[]]$Bodies, [string]$Token, [int]$Throttle = 100)
    $url = "$BaseUrl$Path"
    $bodies = @($Bodies)
    return @($bodies | ForEach-Object -Parallel {
        $body = $_
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        try {
            if ($null -ne $body -and "$body" -ne "") {
                $bytes = [System.Text.Encoding]::UTF8.GetBytes([string]$body)
                $r = Invoke-RestMethod -Uri $using:url -Method Post -Headers @{ Authorization = "Bearer $($using:Token)" } -ContentType "application/json; charset=utf-8" -Body $bytes -TimeoutSec 180
                $code = $r.code; $msg = $r.msg; $data = $r.data
            } else {
                $r = Invoke-RestMethod -Uri $using:url -Method Post -Headers @{ Authorization = "Bearer $($using:Token)" } -TimeoutSec 180
                $code = $r.code; $msg = $r.msg; $data = $r.data
            }
        } catch {
            $code = -1; $msg = "HTTP $($_.Exception.Message)"; $data = $null
        }
        $sw.Stop()
        [pscustomobject]@{ code = $code; msg = [string]$msg; ms = [Math]::Round($sw.Elapsed.TotalMilliseconds, 1); data = $data }
    } -ThrottleLimit $Throttle)
}

function Summarize-Run {
    param([string]$Id, [string]$Title, [object[]]$Responses, [double]$WallMs)
    $okCount = @($Responses | Where-Object { $_.code -eq 200 }).Count
    $bizResponses = @($Responses | Where-Object { $_.code -eq 2001 })
    $bizCount = $bizResponses.Count
    $badResponses = @($Responses | Where-Object { $_.code -ne 200 -and $_.code -ne 2001 })
    $badCount = $badResponses.Count
    $ms = [double[]]@($Responses | ForEach-Object { [double]$_.ms })
    $topBizMsg = ""
    if ($bizCount -gt 0) { $topBizMsg = [string](@($bizResponses | Group-Object msg | Sort-Object Count -Descending | Select-Object -First 1)[0]).Name }
    $badDetail = ""
    if ($badCount -gt 0) { $badDetail = (@($badResponses | Group-Object { "$($_.code):$($_.msg)" } | ForEach-Object { "$($_.Name) x$($_.Count)" }) -join "; ") }
    $m = [pscustomobject]@{
        id = $Id; title = $Title; concurrency = $Responses.Count; success = $okCount; rejected = $Responses.Count - $okCount
        bizRejected = $bizCount; unexpected = $badCount; unexpectedDetail = $badDetail
        wallMs = [Math]::Round($WallMs, 1); throughput = [Math]::Round($Responses.Count / ($WallMs / 1000.0), 1)
        p50 = (Percentile $ms 0.50); p95 = (Percentile $ms 0.95); p99 = (Percentile $ms 0.99); max = [Math]::Round(($ms | Measure-Object -Maximum).Maximum, 1)
        topMsg = $topBizMsg
    }
    $script:metrics.Add($m)
    Write-Host ("--- {0} {1}: 并发={2} 成功={3} 业务拒绝(2001)={4} 其他异常={5} 总耗时={6}ms 吞吐={7}req/s P50={8} P95={9} P99={10}ms 主要业务拒绝原因={11}" -f $Id, $Title, $m.concurrency, $m.success, $m.bizRejected, $m.unexpected, $m.wallMs, $m.throughput, $m.p50, $m.p95, $m.p99, $m.topMsg)
    if ($badCount -gt 0) { Write-Host ("    !! 非预期响应（HTTP 500/超时/其他）：{0}" -f $badDetail) }
    return $m
}

# 按实际响应分类：成功(code=200)、业务拒绝(code=2001)、其他异常（含 -1 的 HTTP 错误/超时及其它业务码）
function Code-Breakdown {
    param([object[]]$Responses)
    $ok = @($Responses | Where-Object { $_.code -eq 200 }).Count
    $biz = @($Responses | Where-Object { $_.code -eq 2001 }).Count
    $bad = @($Responses | Where-Object { $_.code -ne 200 -and $_.code -ne 2001 })
    $detail = (@($bad | Group-Object { "$($_.code):$($_.msg)" } | ForEach-Object { "$($_.Name) x$($_.Count)" }) -join "; ")
    return [pscustomobject]@{ ok = $ok; biz = $biz; bad = $bad.Count; badDetail = $detail }
}

# ---------- 0. 准备 ----------
$run = (Get-Date -Format "MMddHHmm") + (Get-Random -Minimum 10 -Maximum 99)
Write-Host "===== 写路径并发压测  run=$run  base=$BaseUrl  并发=$Concurrency ====="

$admin = Login $Username $Password
$approver = Login $ApproverName $ApproverPassword
$finance = Login $FinanceName $FinancePassword
if (-not $admin -or -not $approver -or -not $finance) { throw "账号登录失败：请先成功执行 evaluation/e2e-closure.ps1（它会创建 e2e_approver / e2e_finance）" }

$warehouseId = Sql-Scalar "SELECT id FROM erp_warehouse WHERE warehouse_no='EVAL-WH' LIMIT 1"
if (-not $warehouseId) { throw "找不到测评仓 EVAL-WH，请先执行 evaluation/import-catalog.ps1" }
$supplierId = Sql-Scalar "SELECT id FROM erp_supplier WHERE disable=0 AND COALESCE(is_delete,0)=0 ORDER BY id LIMIT 1"
if (-not $supplierId) { throw "找不到可用供应商，请先执行 evaluation/e2e-closure.ps1 或手工创建供应商" }

$approverId = Sql-Scalar "SELECT user_id FROM sys_user WHERE user_name='$ApproverName'"
$financeId = Sql-Scalar "SELECT user_id FROM sys_user WHERE user_name='$FinanceName'"
foreach ($uid in @($approverId, $financeId)) {
    [void](Invoke-Api Put "/api/erp-api/operations/grants" @{ userId = [long]$uid; merchantId = 0; shopId = 0; warehouseId = [long]$warehouseId; remove = $false } $admin)
}

function New-Inventory {
    param([string]$Tag, [int]$InitQty, [double]$UnitCost)
    $g = Invoke-Api Post "/api/erp-api/goods/add" @{
        name = "压力测试商品-$Tag"; number = $Tag; priceType = 0; inventoryMode = 0; shipType = 0; status = 1
        retailPrice = 19.9; purPrice = 9.9; merchantId = 0; image = "https://example.invalid/stress.png"; colorImages = @{}
        specList = @(@{ skuName = "默认"; specNum = $Tag; purPrice = 9.9; retailPrice = 19.9 })
    } $admin
    if (-not (Ok $g)) { throw "创建压测商品失败：$($g.msg)" }
    $goodsId = Sql-Scalar "SELECT id FROM o_goods WHERE goods_num='$Tag' LIMIT 1"
    $skuId = Sql-Scalar "SELECT id FROM o_goods_sku WHERE sku_code='$Tag' LIMIT 1"
    if (-not $goodsId -or -not $skuId) { throw "压测商品落库失败：$Tag" }
    Sql-Exec "INSERT INTO o_goods_inventory (goods_id, goods_num, sku_id, sku_code, goods_name, goods_img, sku_name, quantity, locked_quantity, available_quantity, warehouse_id, merchant_id, shop_id, stock_status, is_delete, create_by) VALUES ($goodsId, '$Tag', $skuId, '$Tag', '压力测试商品', '', '默认', 0, 0, 0, $warehouseId, 0, 0, 1, 0, 'stress')"
    $invId = [long](Sql-Scalar "SELECT id FROM o_goods_inventory WHERE sku_code='$Tag' AND is_delete=0 ORDER BY id DESC LIMIT 1")
    if ($InitQty -gt 0) {
        $d = Invoke-Api Post "/api/erp-api/operations/documents" @{
            kind = "PURCHASE"; inventoryId = $invId; quantity = $InitQty; unitCost = $UnitCost; extraCost = 0
            supplierId = [long]$supplierId; targetInventoryId = $null; reason = "压测初始库存"; attributes = @{}; requestKey = "stress-$Tag-init"
        } $admin
        if (-not (Ok $d)) { throw "初始采购草稿失败：$($d.msg)" }
        $id = [string]$d.data.id
        $r = Op-Action $admin $id ([long]$d.data.version) "submit" "提交"
        $r = Op-Action $approver $id ([long]$r.data.version) "approve" "审批"
        $r = Op-Action $admin $id ([long]$r.data.version) "post" "记账"
        $r = Op-Action $admin $id ([long]$r.data.version) "receive" "收货" $InitQty
        $q = Sql-Scalar "SELECT quantity FROM o_goods_inventory WHERE id=$invId"
        if ($q -ne "$InitQty") { throw "初始库存准备失败：期望 $InitQty 实际 $q（$($r.msg)）" }
    }
    return $invId
}

$tagPrefix = "ST$run"

# =====================================================================
# S1 同一出库单 100 并发 post —— 仅一次成功
# =====================================================================
Write-Host "`n[S1] 同一出库单 $Concurrency 并发记账"
$inv1 = New-Inventory "$($tagPrefix)A" 10 1.00
$d = Invoke-Api Post "/api/erp-api/operations/documents" @{
    kind = "ISSUE"; inventoryId = $inv1; quantity = 3; unitCost = $null; extraCost = 0
    supplierId = $null; targetInventoryId = $null; reason = "S1并发出库"; attributes = @{}; requestKey = "stress-$run-s1"
} $admin
$doc1 = [string]$d.data.id
$r = Op-Action $admin $doc1 ([long]$d.data.version) "submit" "提交"
$r = Op-Action $approver $doc1 ([long]$r.data.version) "approve" "审批"
$v1 = [long]$r.data.version
Check "S1" "出库单已到 APPROVED" ((Ok $r) -and "$($r.data.state)" -eq "APPROVED") "APPROVED" "$($r.data.state)"
$body = (@{ version = $v1; action = "post"; reason = "S1并发post" } | ConvertTo-Json -Compress)
$bodies = 1..$Concurrency | ForEach-Object { $body }
$sw = [System.Diagnostics.Stopwatch]::StartNew(); $res = Run-ConcurrentPost "/api/erp-api/operations/documents/$doc1/actions" $bodies $admin $Concurrency; $sw.Stop()
$m = Summarize-Run "S1" "同一出库单并发记账" $res $sw.Elapsed.TotalMilliseconds
Check "S1" "恰好 1 次成功，其余被乐观锁/状态机拒绝" ((@($res | Where-Object { $_.code -eq 200 }).Count -eq 1)) "1" (@($res | Where-Object { $_.code -eq 200 }).Count)
$b1 = Code-Breakdown $res
Check "S1" "其余 $($Concurrency - 1) 次均为业务拒绝 code=2001，无 HTTP 500/超时/其他异常" (($b1.biz -eq $Concurrency - 1) -and ($b1.bad -eq 0)) "$($Concurrency - 1)|0" "$($b1.biz)|$($b1.bad)"
Check "S1" "库存只扣一次：10→7" ((Sql-Scalar "SELECT quantity FROM o_goods_inventory WHERE id=$inv1") -eq "7") "7" (Sql-Scalar "SELECT quantity FROM o_goods_inventory WHERE id=$inv1")
Check "S1" "该单库存流水唯一（1 条 -3）" ((Sql-Scalar "SELECT CONCAT(COUNT(*),'|',COALESCE(SUM(quantity_delta),0)) FROM ef_stock_ledger WHERE source='$doc1'") -eq "1|-3") "1|-3" (Sql-Scalar "SELECT CONCAT(COUNT(*),'|',COALESCE(SUM(quantity_delta),0)) FROM ef_stock_ledger WHERE source='$doc1'")
Check "S1" "库存余额=7.00" ((Sql-Scalar "SELECT ROUND(stock_value,2) FROM ef_stock_balance WHERE inventory_id=$inv1") -eq "7.00") "7.00" (Sql-Scalar "SELECT ROUND(stock_value,2) FROM ef_stock_balance WHERE inventory_id=$inv1")

# =====================================================================
# S2 同一采购单 100 并发 receive —— 仅一次成功，库存只加一次
# =====================================================================
Write-Host "`n[S2] 同一采购单 $Concurrency 并发收货"
$inv2 = New-Inventory "$($tagPrefix)B" 0 0
$d = Invoke-Api Post "/api/erp-api/operations/documents" @{
    kind = "PURCHASE"; inventoryId = $inv2; quantity = 10; unitCost = 2.00; extraCost = 0
    supplierId = [long]$supplierId; targetInventoryId = $null; reason = "S2并发收货"; attributes = @{}; requestKey = "stress-$run-s2"
} $admin
$doc2 = [string]$d.data.id
$r = Op-Action $admin $doc2 ([long]$d.data.version) "submit" "提交"
$r = Op-Action $approver $doc2 ([long]$r.data.version) "approve" "审批"
$r = Op-Action $admin $doc2 ([long]$r.data.version) "post" "记账"
$v2 = [long]$r.data.version
Check "S2" "采购单已到 POSTED" ((Ok $r) -and "$($r.data.state)" -eq "POSTED") "POSTED" "$($r.data.state)"
$body = (@{ version = $v2; action = "receive"; reason = "S2并发收货"; quantity = 10 } | ConvertTo-Json -Compress)
$bodies = 1..$Concurrency | ForEach-Object { $body }
$sw = [System.Diagnostics.Stopwatch]::StartNew(); $res = Run-ConcurrentPost "/api/erp-api/operations/documents/$doc2/actions" $bodies $admin $Concurrency; $sw.Stop()
$m = Summarize-Run "S2" "同一采购单并发收货" $res $sw.Elapsed.TotalMilliseconds
Check "S2" "恰好 1 次成功，其余被拒" ((@($res | Where-Object { $_.code -eq 200 }).Count -eq 1)) "1" (@($res | Where-Object { $_.code -eq 200 }).Count)
$b2 = Code-Breakdown $res
Check "S2" "其余 $($Concurrency - 1) 次均为业务拒绝 code=2001，无 HTTP 500/超时/其他异常" (($b2.biz -eq $Concurrency - 1) -and ($b2.bad -eq 0)) "$($Concurrency - 1)|0" "$($b2.biz)|$($b2.bad)"
Check "S2" "库存只加一次：0→10" ((Sql-Scalar "SELECT quantity FROM o_goods_inventory WHERE id=$inv2") -eq "10") "10" (Sql-Scalar "SELECT quantity FROM o_goods_inventory WHERE id=$inv2")
Check "S2" "入库流水唯一（1 条 +10）" ((Sql-Scalar "SELECT CONCAT(COUNT(*),'|',COALESCE(SUM(quantity_delta),0)) FROM ef_stock_ledger WHERE source='$doc2'") -eq "1|10") "1|10" (Sql-Scalar "SELECT CONCAT(COUNT(*),'|',COALESCE(SUM(quantity_delta),0)) FROM ef_stock_ledger WHERE source='$doc2'")
Check "S2" "采购单状态=3（已完成）" ((Sql-Scalar "SELECT status FROM erp_purchase_order WHERE id=(SELECT purchase_id FROM ef_document WHERE id='$doc2')") -eq "3") "3" (Sql-Scalar "SELECT status FROM erp_purchase_order WHERE id=(SELECT purchase_id FROM ef_document WHERE id='$doc2')")

# =====================================================================
# S3 100 张出库单并发 post 抢 10 件库存 —— 恰好 10 次成功，不超卖
# =====================================================================
Write-Host "`n[S3] $Concurrency 张出库单并发抢 10 件库存"
$inv3 = New-Inventory "$($tagPrefix)C" 10 1.00
$docIds = [System.Collections.Generic.List[string]]::new()
$docVersions = @{}
for ($i = 0; $i -lt $Concurrency; $i++) {
    $d = Invoke-Api Post "/api/erp-api/operations/documents" @{
        kind = "ISSUE"; inventoryId = $inv3; quantity = 1; unitCost = $null; extraCost = 0
        supplierId = $null; targetInventoryId = $null; reason = "S3抢购-$i"; attributes = @{}; requestKey = "stress-$run-s3-$i"
    } $admin
    if (-not (Ok $d)) { throw "S3 创建草稿失败（i=$i）：$($d.msg)" }
    $id = [string]$d.data.id
    $r = Op-Action $admin $id ([long]$d.data.version) "submit" "提交"
    $r = Op-Action $approver $id ([long]$r.data.version) "approve" "审批"
    if (-not (Ok $r) -or "$($r.data.state)" -ne "APPROVED") { throw "S3 审批失败（i=$i）：$($r.msg)" }
    $docIds.Add($id); $docVersions[$id] = [long]$r.data.version
}
Check "S3" "$Concurrency 张出库单准备完成（APPROVED）" ($docIds.Count -eq $Concurrency) "$Concurrency" $docIds.Count
$sw = [System.Diagnostics.Stopwatch]::StartNew()
$tasks = @($docIds | ForEach-Object { [pscustomobject]@{ id = $_; version = [long]$docVersions[$_] } })
$res = @($tasks | ForEach-Object -Parallel {
    $taskId = $_.id
    $taskVer = $_.version
    $body = (@{ version = $taskVer; action = "post"; reason = "S3抢购并发post" } | ConvertTo-Json -Compress)
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($body)
    $s = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        $r = Invoke-RestMethod -Uri "$($using:BaseUrl)/api/erp-api/operations/documents/$taskId/actions" -Method Post -Headers @{ Authorization = "Bearer $($using:admin)" } -ContentType "application/json; charset=utf-8" -Body $bytes -TimeoutSec 180
        $code = $r.code; $msg = [string]$r.msg
    } catch { $code = -1; $msg = "HTTP $($_.Exception.Message)" }
    $s.Stop()
    [pscustomobject]@{ code = $code; msg = $msg; ms = [Math]::Round($s.Elapsed.TotalMilliseconds, 1) }
} -ThrottleLimit $Concurrency)
$sw.Stop()
$m = Summarize-Run "S3" "并发抢购 10 件库存" $res $sw.Elapsed.TotalMilliseconds
$ok3 = @($res | Where-Object { $_.code -eq 200 }).Count
Check "S3" "恰好 10 次成功，其余被库存不足拒绝" ($ok3 -eq 10) "10" $ok3
$b3 = Code-Breakdown $res
Check "S3" "其余 $($Concurrency - 10) 次均为业务拒绝 code=2001（库存不足），无 HTTP 500/超时/其他异常" (($b3.biz -eq $Concurrency - 10) -and ($b3.bad -eq 0)) "$($Concurrency - 10)|0" "$($b3.biz)|$($b3.bad)"
Check "S3" "库存归零、无负数、available=quantity-locked" ((Sql-Scalar "SELECT CONCAT(quantity,'|',locked_quantity,'|',available_quantity) FROM o_goods_inventory WHERE id=$inv3") -eq "0|0|0") "0|0|0" (Sql-Scalar "SELECT CONCAT(quantity,'|',locked_quantity,'|',available_quantity) FROM o_goods_inventory WHERE id=$inv3")
$issued = Sql-Scalar "SELECT CONCAT(COUNT(*),'|',COALESCE(SUM(quantity_delta),0)) FROM ef_stock_ledger WHERE inventory_id=$inv3 AND quantity_delta<0"
Check "S3" "出库流水 10 条、合计 -10" ($issued -eq "10|-10") "10|-10" $issued
Check "S3" "全表无负库存" ((Sql-Scalar "SELECT COUNT(*) FROM o_goods_inventory WHERE quantity<0 OR locked_quantity<0 OR available_quantity<0") -eq "0") "0" (Sql-Scalar "SELECT COUNT(*) FROM o_goods_inventory WHERE quantity<0 OR locked_quantity<0 OR available_quantity<0")

# =====================================================================
# S4 同一 requestKey 100 并发创建草稿 —— 只生成一张单据
# =====================================================================
Write-Host "`n[S4] 同一 requestKey $Concurrency 并发创建草稿"
$inv4 = New-Inventory "$($tagPrefix)D" 1 1.00
$idemKey = "stress-$run-idem"
$body = (@{ kind = "ISSUE"; inventoryId = $inv4; quantity = 1; unitCost = $null; extraCost = 0; supplierId = $null; targetInventoryId = $null; reason = "S4幂等创建"; attributes = @{}; requestKey = $idemKey } | ConvertTo-Json -Compress)
$bodies = 1..$Concurrency | ForEach-Object { $body }
$sw = [System.Diagnostics.Stopwatch]::StartNew(); $res = Run-ConcurrentPost "/api/erp-api/operations/documents" $bodies $admin $Concurrency; $sw.Stop()
$m = Summarize-Run "S4" "同 requestKey 并发创建" $res $sw.Elapsed.TotalMilliseconds
$rows = Sql-Scalar "SELECT COUNT(*) FROM ef_document WHERE request_key='$idemKey'"
$distinctIds = @($res | Where-Object { $_.code -eq 200 } | ForEach-Object { [string]$_.data.id } | Sort-Object -Unique).Count
Check "S4" "数据库只生成 1 张单据" ($rows -eq "1") "1" $rows
Check "S4" "所有成功响应指向同一张单据" ($distinctIds -le 1) "<=1" $distinctIds
Check "S4" "无 HTTP 500 / 未处理异常" ((@($res | Where-Object { $_.code -eq -1 }).Count) -eq 0) "0" (@($res | Where-Object { $_.code -eq -1 }).Count)
$b4 = Code-Breakdown $res
Check "S4" "全部响应均为成功或业务拒绝（200/2001），无其他异常" (($b4.ok + $b4.biz -eq $Concurrency) -and ($b4.bad -eq 0)) "$($Concurrency)|0" "$($b4.ok + $b4.biz)|$($b4.bad)"

# =====================================================================
# S5 订单列表分页查询基准（evaluation 数据集 2500 单）
# =====================================================================
Write-Host "`n[S5] 订单列表分页查询基准（$PageSamples 次随机页）"
$orderTotal = [int](Sql-Scalar "SELECT COUNT(*) FROM o_order")
$maxPage = [Math]::Max(1, [Math]::Floor($orderTotal / 10))
$lat = [System.Collections.Generic.List[double]]::new()
$okCount = 0
for ($i = 0; $i -lt $PageSamples; $i++) {
    $page = Get-Random -Minimum 1 -Maximum ($maxPage + 1)
    $s = [System.Diagnostics.Stopwatch]::StartNew()
    $r = Invoke-Api Get "/api/erp-api/order/list?pageNum=$page&pageSize=10" $null $admin
    $s.Stop()
    $lat.Add($s.Elapsed.TotalMilliseconds)
    if (Ok $r) { $okCount++ }
}
$ms5 = [double[]]$lat.ToArray()
$sum5 = ($ms5 | Measure-Object -Sum).Sum
$m5 = [pscustomobject]@{
    id = "S5"; title = "订单列表分页（$orderTotal 单）"; concurrency = 1; success = $okCount; rejected = $PageSamples - $okCount
    wallMs = [Math]::Round($sum5, 1); throughput = [Math]::Round($PageSamples / ($sum5 / 1000.0), 1)
    p50 = (Percentile $ms5 0.50); p95 = (Percentile $ms5 0.95); p99 = (Percentile $ms5 0.99); max = [Math]::Round(($ms5 | Measure-Object -Maximum).Maximum, 1); topMsg = ""
}
$script:metrics.Add($m5)
Write-Host ("--- S5 订单列表分页: 成功={0}/{1} 平均={2}ms P50={3} P95={4} P99={5}ms 最大={6}ms 吞吐={7}req/s" -f $okCount, $PageSamples, [Math]::Round($sum5 / $PageSamples, 1), $m5.p50, $m5.p95, $m5.p99, $m5.max, $m5.throughput)
Check "S5" "订单分页查询全部成功" ($okCount -eq $PageSamples) $PageSamples $okCount

# ---------- 汇总落盘 ----------
$pass = @($script:results | Where-Object { $_.pass }).Count
$fail = $script:results.Count - $pass
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$outDir = Join-Path (Split-Path -Parent $MyInvocation.MyCommand.Path) "results"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$jsonOut = Join-Path $outDir "concurrency-$stamp.json"
[pscustomobject]@{ at = (Get-Date).ToString("s"); run = $run; baseUrl = $BaseUrl; concurrency = $Concurrency; orderTotal = $orderTotal; total = $script:results.Count; passed = $pass; failed = $fail; metrics = $script:metrics; checks = $script:results } |
    ConvertTo-Json -Depth 8 | Set-Content -Encoding utf8 $jsonOut

$md = [System.Collections.Generic.List[string]]::new()
$md.Add("# 并发压测与读路径基准报告")
$md.Add("")
$md.Add("- 时间：$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')")
$md.Add("- 环境：本机 Windows / JDK 17 / Spring Boot 4.1 / MySQL 8.4（127.0.0.1）/ 默认 HikariCP 与 Tomcat 线程配置，未做任何调优")
$md.Add("- 数据规模：evaluation 测评数据集（o_order = $orderTotal 单）；压测库存为独立新建库存行")
$md.Add("- 运行参数：并发度 $Concurrency，分页采样 $PageSamples 次")
$md.Add("- 结果：**$pass / $($script:results.Count) 通过，$fail 失败**")
$md.Add("")
$md.Add("## 一、压测指标")
$md.Add("")
$md.Add("| 场景 | 并发 | 成功(200) | 业务拒绝(2001) | 其他异常 | 总耗时(ms) | 吞吐(req/s) | P50(ms) | P95(ms) | P99(ms) | 最大(ms) |")
$md.Add("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |")
foreach ($x in $script:metrics) {
    $bizCell = "-"; $badCell = "-"
    if ($null -ne $x.PSObject.Properties["bizRejected"] -and $null -ne $x.bizRejected) { $bizCell = $x.bizRejected }
    if ($null -ne $x.PSObject.Properties["unexpected"] -and $null -ne $x.unexpected) { $badCell = $x.unexpected }
    $md.Add("| $($x.id) $($x.title) | $($x.concurrency) | $($x.success) | $bizCell | $badCell | $($x.wallMs) | $($x.throughput) | $($x.p50) | $($x.p95) | $($x.p99) | $($x.max) |")
}
$md.Add("")
$md.Add("## 二、断言明细")
$md.Add("")
$md.Add("| 结果 | 场景 | 检查项 | 期望 | 实际 |")
$md.Add("| --- | --- | --- | --- | --- |")
foreach ($c in $script:results) { $st = "FAIL"; if ($c.pass) { $st = "PASS" }; $md.Add("| $st | $($c.step) | $($c.check) | $($c.expected) | $($c.actual) |") }
$md.Add("")
$md.Add("## 三、结论与说明")
$md.Add("")
$m1 = @($script:metrics | Where-Object { $_.id -eq "S1" })[0]
$m2 = @($script:metrics | Where-Object { $_.id -eq "S2" })[0]
$m3 = @($script:metrics | Where-Object { $_.id -eq "S3" })[0]
$m4 = @($script:metrics | Where-Object { $_.id -eq "S4" })[0]
$md.Add("- 写路径并发安全性由三层保障：ef_document.version 乐观锁（WHERE version=? 条件更新）、o_goods_inventory 行锁（FOR UPDATE）、ef_stock_ledger 以业务键为主键的幂等流水。")
$md.Add("- 响应分类（脚本按实际响应统计）：S1 成功 $($m1.success) / 业务拒绝(2001) $($m1.bizRejected) / 其他异常 $($m1.unexpected)；S2 成功 $($m2.success) / 业务拒绝(2001) $($m2.bizRejected) / 其他异常 $($m2.unexpected)；S3 成功 $($m3.success) / 业务拒绝(2001) $($m3.bizRejected) / 其他异常 $($m3.unexpected)；S4 成功 $($m4.success) / 业务拒绝(2001) $($m4.bizRejected) / 其他异常 $($m4.unexpected)。")
$bizTotal = $m1.bizRejected + $m2.bizRejected + $m3.bizRejected
$badTotal = $m1.unexpected + $m2.unexpected + $m3.unexpected + $m4.unexpected
if ($badTotal -eq 0 -and $bizTotal -gt 0) { $md.Add("- S1～S3 未成功的请求全部为业务拒绝（code=2001），四个并发场景均无 HTTP 500、超时或其他异常。") }
elseif ($badTotal -gt 0) { $md.Add("- **注意**：存在 $badTotal 条非预期响应（HTTP 500/超时/其他），明细见 JSON 的 unexpectedDetail 字段。") }
else { $md.Add("- 本次运行没有产生业务拒绝响应。") }
$topDetails = @($m1, $m2, $m3 | Where-Object { $_.topMsg } | ForEach-Object { "$($_.id): $($_.topMsg)" }) -join "；"
if ($topDetails) { $md.Add("- 主要业务拒绝原因：$topDetails") }
$md.Add("- S4 验证了同一 requestKey 的并发重试只落地一张单据；本次 $($m4.success) 个成功响应、$($m4.bizRejected) 个业务拒绝。")
$md.Add("- 同单并发电子面单取号（100 并发仅一次有效平台取号）依赖外部平台凭证，HTTP 压测无法直接覆盖；该路径已由 PlatformEwaybillControllerTest.getCodeRejectsWhenAtomicClaimLosesRace 与 PlatformEwaybillTransactionIntegrationTest 自动化用例验证（mvn test 中执行）。")
$md.Add("- 分页基准为 $orderTotal 单的测评数据集，不代表百万级；百万级需先造数后再测，报告中不虚报。")
$md.Add("")
$md.Add("原始数据：" + (Split-Path -Leaf $jsonOut))
$mdPath = Join-Path $outDir "concurrency-report-$stamp.md"
$md | Set-Content -Encoding utf8 $mdPath

Write-Host ""
Write-Host "===== 汇总：$pass / $($script:results.Count) 通过，$fail 失败 ====="
if ($fail -gt 0) { $script:results | Where-Object { -not $_.pass } | ForEach-Object { Write-Host ("  FAIL {0} | {1} | 期望={2} 实际={3}" -f $_.step, $_.check, $_.expected, $_.actual) } }
Write-Host "报告：$mdPath"
Write-Host "数据：$jsonOut"
if ($fail -gt 0) { exit 1 }