# AI ERP 全链路闭环验证脚本（可重复执行）
#
# 覆盖：商品创建 → 采购草稿/审批/记账/收货入库 → 重复入库幂等 → 出库扣减 → 取消释放库存
#       → 超量出库不超卖 → 数据中台快照同步 → 退款后净销售额更新 → 全局库存不变量
#
# 数据隔离：本次运行生成的所有业务数据都带 E2E<时间戳> 前缀；测试单使用独立库存行，
# 不影响概览数据。需要本机后端已启动（默认 http://127.0.0.1:8088）且 MySQL 可连。
#
# 用法：
#   $env:MYSQL_PASSWORD = "your-mysql-password"
#   .\evaluation\e2e-closure.ps1
param(
    [string]$BaseUrl = "http://127.0.0.1:8088",
    [string]$Username = "admin",
    [string]$Password = "QHerp@23",
    [string]$ApproverName = "e2e_approver",
    [string]$ApproverPassword = "QHerp@23",
    [string]$FinanceName = "e2e_finance",
    [string]$FinancePassword = "QHerp@23",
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
if (-not $MysqlPassword -and -not $PSBoundParameters.ContainsKey('MysqlPassword')) { throw "请先设置环境变量 MYSQL_PASSWORD，或显式传入 -MysqlPassword（空密码测试库传 -MysqlPassword `"`"）" }
if (-not (Test-Path -LiteralPath $MysqlPath) -and -not (Get-Command $MysqlPath -ErrorAction SilentlyContinue)) { throw "找不到 mysql 客户端：$MysqlPath，可用 -MysqlPath 指定" }

$script:results = [System.Collections.Generic.List[object]]::new()

function Check {
    param([string]$Step, [string]$Name, [bool]$Pass, [string]$Expected = "", [string]$Actual = "")
    $script:results.Add([pscustomobject]@{ step = $Step; check = $Name; pass = $Pass; expected = $Expected; actual = $Actual })
    $tag = "FAIL"
    if ($Pass) { $tag = "PASS" }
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
            return Invoke-RestMethod -Uri $uri -Method $Method -Headers $headers -ContentType "application/json; charset=utf-8" -Body $bytes -TimeoutSec 60
        }
        return Invoke-RestMethod -Uri $uri -Method $Method -Headers $headers -TimeoutSec 60
    } catch {
        # 非 2xx 响应：保留 code=-1 传输/HTTP 失败语义（Ok 必为 false），同时把响应体 JSON 的 msg 解码为可读中文，
        # 避免后端以 \uXXXX 转义输出 JSON 时，断言里的中文业务关键词匹配到未解码转义符而误判。
        $httpStatus = 0
        $detail = ""
        $bodyMsg = ""
        try {
            if ($_.Exception.Response) { $httpStatus = [int]$_.Exception.Response.StatusCode }
        } catch { }
        try {
            if ($_.ErrorDetails.Message) {
                $detail = [string]$_.ErrorDetails.Message
                $parsed = $null
                try { $parsed = $detail | ConvertFrom-Json -ErrorAction Stop } catch { $parsed = $null }
                if ($null -ne $parsed -and $null -ne $parsed.PSObject.Properties['msg'] -and -not [string]::IsNullOrWhiteSpace([string]$parsed.msg)) {
                    $bodyMsg = [string]$parsed.msg
                }
            }
        } catch { }
        $msg = if ($bodyMsg) { "$bodyMsg (HTTP $httpStatus)" } else { "$($_.Exception.Message) $detail".Trim() }
        return [pscustomobject]@{ code = -1; msg = $msg; data = $null; httpStatus = $httpStatus }
    }
}

function Invoke-Sql {
    param([string]$Sql)
    # 实测根因（performance_schema 按 digest 核对 SUM_ROWS_SENT 证实服务端每次均完整发送结果）：
    # Windows mysql.exe 客户端默认对 stdout 管道做 CRT 块缓冲，偶发在进程退出时未刷新缓冲（exit=0、stderr 仅密码警告、stdout 0 字节，
    # 原 PowerShell 管道与 ProcessStartInfo 写 stdin 及 -e 参数传 SQL 均会复现，约 0.2%~0.4% 概率）。
    # 加 --unbuffered 强制每行输出立即 fflush 到 OS 管道（同分布 2000 次实测 0 异常），并用 ProcessStartInfo 显式 UTF-8 读写避免中文编码与管道死锁；
    # 非零退出或超时显式抛错并附 stderr（本脚本 SQL 均为预期成功语句，不放宽任何断言）。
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

function Sql-Scalar {
    param([string]$Sql)
    $rows = @(Invoke-Sql $Sql)
    if ($rows.Count -eq 0) { return "" }
    return ([string]$rows[-1]).Trim()
}

function Sql-Exec {
    param([string]$Sql)
    [void](Invoke-Sql $Sql)
}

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

function Ok([object]$r) { return ($null -ne $r) -and ($r.code -eq 200) }

function Ensure-UserToken {
    param([string]$Name, [string]$Nick, [string]$Pass, [string]$Phone)
    $t = Login $Name $Pass
    if ($t) { return $t }
    # 首次运行：通过用户管理接口创建账号，再复用演示密码哈希并补齐角色菜单与演示数据
    [void](Invoke-Api Post "/api/sys-api/system/user" @{ userName = $Name; nickName = $Nick; password = "placeholder"; status = "0"; roleIds = @(1); deptId = 100; phonenumber = $Phone } $admin)
    $hash = Sql-Scalar "SELECT password FROM sys_user WHERE user_id=1"
    $uid = Sql-Scalar "SELECT user_id FROM sys_user WHERE user_name='$Name'"
    if ($uid) { Sql-Exec "UPDATE sys_user SET password='$hash' WHERE user_id=$uid" }
    Sql-Exec "INSERT IGNORE INTO sys_role_menu (role_id, menu_id) SELECT 1, menu_id FROM sys_menu"
    return (Login $Name $Pass)
}

# 短 runId：保证 tag 13 位、SUP-<tag> 17 位（erp_supplier.number 为 varchar(18)）
$run = (Get-Date -Format "MMddHHmm") + (Get-Random -Minimum 10 -Maximum 99)
$tag = "E2E$run"
$step = "准备"

Write-Host "===== 全链路闭环验证  run=$run  base=$BaseUrl ====="

# ---------- 0. 登录与审批人准备 ----------
$admin = Login $Username $Password
if (-not $admin) { throw "管理员登录失败" }
Check "0-准备" "管理员登录" $true "token" "ok"

$approver = Ensure-UserToken $ApproverName "E2E审批人" $ApproverPassword "13800000001"
Check "0-准备" "一级审批人 $ApproverName 可用" ([bool]$approver) "token" $(if ($approver) { "ok" } else { "fail" })
$finance = Ensure-UserToken $FinanceName "E2E财务审批" $FinancePassword "13800000002"
Check "0-准备" "二级审批人 $FinanceName 可用" ([bool]$finance) "token" $(if ($finance) { "ok" } else { "fail" })
if (-not $approver -or -not $finance) { throw "审批人账号不可用，无法执行多级审批流程" }

$warehouseId = Sql-Scalar "SELECT id FROM erp_warehouse WHERE warehouse_no='EVAL-WH' LIMIT 1"
if (-not $warehouseId) { throw "找不到测评仓 EVAL-WH，请先执行 evaluation/import-catalog.ps1" }
$shopId = Sql-Scalar "SELECT id FROM o_shop WHERE name='测评线下店' LIMIT 1"
if (-not $shopId) { $shopId = Sql-Scalar "SELECT id FROM o_shop ORDER BY id LIMIT 1" }
if (-not $shopId) { throw "找不到店铺数据" }

# ---------- 1. 商品创建 ----------
$step = "1-商品创建"
$goods = Invoke-Api Post "/api/erp-api/goods/add" @{
    name          = "E2E闭环商品-$run"
    number        = $tag
    priceType     = 0
    inventoryMode = 0
    shipType      = 0
    status        = 1
    retailPrice   = 19.9
    purPrice      = 9.9
    merchantId    = 0
    image         = "https://example.invalid/e2e.png"
    colorImages   = @{}
    specList      = @(@{ skuName = "默认"; specNum = $tag; purPrice = 9.9; retailPrice = 19.9 })
} $admin
Check $step "通过接口创建商品及SKU" (Ok $goods) "code=200" "code=$($goods.code) msg=$($goods.msg)"
$goodsId = Sql-Scalar "SELECT id FROM o_goods WHERE goods_num='$tag' LIMIT 1"
$skuId = Sql-Scalar "SELECT id FROM o_goods_sku WHERE sku_code='$tag' LIMIT 1"
Check $step "商品/SKU 已落库" ([bool]$goodsId -and [bool]$skuId) "goods>0,sku>0" "goodsId=$goodsId skuId=$skuId"

# 供应商与初始库存行（0 库存）属于场景数据准备，使用独立 E2E 编号
Sql-Exec "INSERT INTO erp_supplier (name, number, disable, is_delete, merchant_id, shop_id, create_time, create_by) VALUES ('E2E供应商', 'SUP-$tag', 0, 0, 0, 0, NOW(), 'e2e')"
$supplierId = Sql-Scalar "SELECT id FROM erp_supplier WHERE number='SUP-$tag' LIMIT 1"
Sql-Exec "INSERT INTO o_goods_inventory (goods_id, goods_num, sku_id, sku_code, goods_name, goods_img, sku_name, quantity, locked_quantity, available_quantity, warehouse_id, merchant_id, shop_id, stock_status, is_delete, create_by) VALUES ($goodsId, '$tag', $skuId, '$tag', 'E2E闭环商品', '', '默认', 0, 0, 0, $warehouseId, 0, 0, 1, 0, 'e2e')"
$invId = Sql-Scalar "SELECT id FROM o_goods_inventory WHERE sku_code='$tag' AND is_delete=0 ORDER BY id DESC LIMIT 1"
Check $step "准备供应商与库存行" ([bool]$supplierId -and [bool]$invId) "supplier>0,inventory>0" "supplierId=$supplierId inventoryId=$invId"

# 给审批人授予该库存行所属范围（商户 0 / 店铺 0 / 仓库）的业务工作台数据权限，使其可审批该单据
$approverId = Sql-Scalar "SELECT user_id FROM sys_user WHERE user_name='$ApproverName'"
$financeId = Sql-Scalar "SELECT user_id FROM sys_user WHERE user_name='$FinanceName'"
$g1 = Invoke-Api Put "/api/erp-api/operations/grants" @{ userId = [long]$approverId; merchantId = 0; shopId = 0; warehouseId = [long]$warehouseId; remove = $false } $admin
$g2 = Invoke-Api Put "/api/erp-api/operations/grants" @{ userId = [long]$financeId; merchantId = 0; shopId = 0; warehouseId = [long]$warehouseId; remove = $false } $admin
Check $step "授予审批人数据范围权限(0/0/$warehouseId)" ((Ok $g1) -and (Ok $g2)) "code=200" "g1=$($g1.code) g2=$($g2.code)"

# ---------- 2. 采购闭环：采购下单 → 供应商确认/审批 → 采购入库 ----------
$step = "2-采购闭环"
$create = Invoke-Api Post "/api/erp-api/operations/documents" @{
    kind = "PURCHASE"; inventoryId = [long]$invId; quantity = 10; unitCost = 12.50; extraCost = 5.00
    supplierId = [long]$supplierId; targetInventoryId = $null; reason = "E2E采购入库"; attributes = @{}; requestKey = "e2e-$run-pur"
} $admin
Check $step "创建采购草稿" (Ok $create) "code=200" "code=$($create.code) msg=$($create.msg)"
$docId = [string]$create.data.id
$v = [long]$create.data.version
$r = Op-Action $admin $docId $v "submit" "提交审批"; Check $step "提交审批 submit" (Ok $r) "PENDING" "$($r.data.state)"
$v = [long]$r.data.version
$r = Op-Action $approver $docId $v "approve" "审批通过"; Check $step "审批人 approve（双人分离）" (Ok $r) "APPROVED" "$($r.data.state) msg=$($r.msg)"
$v = [long]$r.data.version
$r = Op-Action $admin $docId $v "post" "记账生成采购单"; Check $step "记账 post 生成采购单" (Ok $r) "POSTED" "$($r.data.state) msg=$($r.msg)"
$rData = $r.data
$v = [long]$rData.version
$poCheck = Sql-Scalar "SELECT CASE WHEN p.id IS NOT NULL AND p.status=1 AND ROUND(p.order_amount,2)=125.00 AND ROUND(p.ship_amount,2)=5.00 THEN 1 ELSE 0 END FROM ef_document d JOIN erp_purchase_order p ON p.id=d.purchase_id WHERE d.id='$docId'"
Check $step "采购单已生成且金额正确（125 元货款 + 5 元运费）" ($poCheck -eq "1") "1" "$poCheck"
$invBeforeReceive = Sql-Scalar "SELECT CONCAT(quantity,'|',locked_quantity,'|',available_quantity) FROM o_goods_inventory WHERE id=$invId"
Check $step "记账阶段不提前加库存" ($invBeforeReceive -eq "0|0|0") "0|0|0" $invBeforeReceive

$r = Op-Action $admin $docId $v "receive" "确认收货入库" 10
Check $step "收货入库 receive 10 件" (Ok $r) "code=200" "code=$($r.code) msg=$($r.msg)"
$v = [long]$r.data.version
$invAfter = Sql-Scalar "SELECT CONCAT(quantity,'|',locked_quantity,'|',available_quantity) FROM o_goods_inventory WHERE id=$invId"
Check $step "库存 +10 且 available=quantity-locked" ($invAfter -eq "10|0|10") "10|0|10" $invAfter
$ledger = Sql-Scalar "SELECT CONCAT(COUNT(*),'|',COALESCE(SUM(quantity_delta),0),'|',COALESCE(SUM(value_delta),0)) FROM ef_stock_ledger WHERE source='$docId' AND quantity_delta>0"
Check $step "库存流水唯一且入账成本 130.00（12.5×10+5）" ($ledger -eq "1|10|130.000000") "1|10|130.000000" $ledger
$bal = Sql-Scalar "SELECT ROUND(stock_value,2) FROM ef_stock_balance WHERE inventory_id=$invId"
Check $step "库存余额 130.00" ($bal -eq "130.00") "130.00" $bal
$poStatus = Sql-Scalar "SELECT status FROM erp_purchase_order WHERE id=(SELECT purchase_id FROM ef_document WHERE id='$docId')"
Check $step "采购单状态=已完成(3)" ($poStatus -eq "3") "3" $poStatus

# ---------- 3. 重复入库幂等 ----------
$step = "3-重复入库幂等"
$r = Op-Action $admin $docId 3 "receive" "重复提交（旧版本）" 10
Check $step "旧版本号重复收货被拒" (-not (Ok $r)) "拒绝" "code=$($r.code) msg=$($r.msg)"
$r = Op-Action $admin $docId $v "receive" "重复提交（新版本）" 10
Check $step "超剩余量再次收货被拒" (-not (Ok $r)) "拒绝" "code=$($r.code) msg=$($r.msg)"
$invRepeat = Sql-Scalar "SELECT CONCAT(quantity,'|',locked_quantity,'|',available_quantity) FROM o_goods_inventory WHERE id=$invId"
Check $step "重复入库后库存仍为 10（未重复加）" ($invRepeat -eq "10|0|10") "10|0|10" $invRepeat
$ledgerRepeat = Sql-Scalar "SELECT COUNT(*) FROM ef_stock_ledger WHERE source='$docId' AND quantity_delta>0"
Check $step "入库流水仍为 1 条" ($ledgerRepeat -eq "1") "1" $ledgerRepeat

# ---------- 4. 出库扣减 + 取消释放库存 ----------
$step = "4-出库与取消释放"
$createIssue = Invoke-Api Post "/api/erp-api/operations/documents" @{
    kind = "ISSUE"; inventoryId = [long]$invId; quantity = 4; unitCost = $null; extraCost = 0
    supplierId = $null; targetInventoryId = $null; reason = "E2E销售出库"; attributes = @{}; requestKey = "e2e-$run-issue"
} $admin
Check $step "创建出库草稿（4 件）" (Ok $createIssue) "code=200" "code=$($createIssue.code) msg=$($createIssue.msg)"
$issueId = [string]$createIssue.data.id
$r = Op-Action $admin $issueId ([long]$createIssue.data.version) "submit" "提交"
$r = Op-Action $approver $issueId ([long]$r.data.version) "approve" "审批通过"
$r = Op-Action $admin $issueId ([long]$r.data.version) "post" "出库记账"
Check $step "出库 post 成功" (Ok $r) "POSTED" "$($r.data.state) msg=$($r.msg)"
$issueVersion = [long]$r.data.version
$invAfterIssue = Sql-Scalar "SELECT CONCAT(quantity,'|',locked_quantity,'|',available_quantity) FROM o_goods_inventory WHERE id=$invId"
Check $step "出库后库存 10→6" ($invAfterIssue -eq "6|0|6") "6|0|6" $invAfterIssue
$valueAfterIssue = Sql-Scalar "SELECT ROUND(stock_value,2) FROM ef_stock_balance WHERE inventory_id=$invId"
Check $step "移动平均出库成本 52.00（13.00×4），余额 78.00" ($valueAfterIssue -eq "78.00") "78.00" $valueAfterIssue

$r = Op-Action $admin $issueId $issueVersion "cancel" "撤销出库，释放库存"
Check $step "取消已记账出库单" (Ok $r) "CANCELLED" "$($r.data.state) msg=$($r.msg)"
$invAfterCancel = Sql-Scalar "SELECT CONCAT(quantity,'|',locked_quantity,'|',available_quantity) FROM o_goods_inventory WHERE id=$invId"
Check $step "取消后库存恢复 6→10" ($invAfterCancel -eq "10|0|10") "10|0|10" $invAfterCancel
$valueAfterCancel = Sql-Scalar "SELECT ROUND(stock_value,2) FROM ef_stock_balance WHERE inventory_id=$invId"
Check $step "取消后库存成本恢复 78.00→130.00" ($valueAfterCancel -eq "130.00") "130.00" $valueAfterCancel
$revRows = Sql-Scalar "SELECT COUNT(*) FROM ef_stock_ledger WHERE reversal_of IS NOT NULL AND inventory_id=$invId"
Check $step "撤销以反向流水留痕（不是物理删除）" ([int]$revRows -ge 1) ">=1" $revRows

# ---------- 5. 超量出库不超卖 ----------
$step = "5-超量出库保护"
$bigIssue = Invoke-Api Post "/api/erp-api/operations/documents" @{
    kind = "ISSUE"; inventoryId = [long]$invId; quantity = 999; unitCost = $null; extraCost = 0
    supplierId = $null; targetInventoryId = $null; reason = "E2E超量出库"; attributes = @{}; requestKey = "e2e-$run-over"
} $admin
$bigIssueId = [string]$bigIssue.data.id
$r = Op-Action $admin $bigIssueId ([long]$bigIssue.data.version) "submit" "提交"
$r = Op-Action $approver $bigIssueId ([long]$r.data.version) "approve" "审批通过（一级）"
if ((Ok $r) -and "$($r.data.state)" -eq "PENDING_SECOND") {
    $r = Op-Action $finance $bigIssueId ([long]$r.data.version) "approve" "财务审批（二级）"
}
Check $step "大额出库单完成审批（触发二级财务审批）" ((Ok $r) -and "$($r.data.state)" -eq "APPROVED") "APPROVED" "$($r.data.state) msg=$($r.msg)"
$ledgerBefore = Sql-Scalar "SELECT COUNT(*) FROM ef_stock_ledger WHERE inventory_id=$invId"
$r = Op-Action $admin $bigIssueId ([long]$r.data.version) "post" "超量出库记账"
Check $step "库存不足 999 件时 post 被拒" ((-not (Ok $r)) -and ($r.msg -match '库存|余额|不足')) "拒绝" "code=$($r.code) msg=$($r.msg)"
$invAfterBig = Sql-Scalar "SELECT CONCAT(quantity,'|',locked_quantity,'|',available_quantity) FROM o_goods_inventory WHERE id=$invId"
Check $step "被拒后库存保持 10|0|10 且无负数" ($invAfterBig -eq "10|0|10") "10|0|10" $invAfterBig
$ledgerAfter = Sql-Scalar "SELECT COUNT(*) FROM ef_stock_ledger WHERE inventory_id=$invId"
Check $step "被拒后未产生新流水（事务回滚）" ($ledgerAfter -eq $ledgerBefore) $ledgerBefore $ledgerAfter

# ---------- 6. 数据中台快照：ERP 统计与看板/净销售额一致，退款后更新 ----------
$step = "6-数据中台与退款"
$today = [DateTime]::UtcNow.AddHours(8).ToString("yyyy-MM-dd")
$epoch = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
$scope = "0:$shopId"
$baseSync = Invoke-Api Post "/api/erp-api/data-center/sync" $null $admin
$baseMetrics = Invoke-Api Get "/api/erp-api/data-center/metrics?from=$today&to=$today&shop=$scope" $null $admin
$basePaid = [decimal]$baseMetrics.data.paidAmount
$baseRefund = [decimal]$baseMetrics.data.refundAmount
$baseNet = [decimal]$baseMetrics.data.netSales
Check $step "基线快照读取（同步 + 指标）" ((Ok $baseSync) -and (Ok $baseMetrics)) "code=200" "sync=$($baseSync.code) metrics=$($baseMetrics.code) basePaid=$basePaid"

$oa = 900000000 + (Get-Random -Minimum 1000 -Maximum 90000000)
$ob = $oa + 1
$rf1 = $oa + 2
$rf2 = $oa + 3
Sql-Exec "INSERT INTO oms_shop_order (id, merchant_id, shop_id, shop_type, order_id, pay_time, order_status, goods_amount, order_amount, payment_amount, order_mode, update_on) VALUES ($oa, 0, $shopId, 999, 'E2E-$run-A', $epoch, 3, 10000, 10000, 10000, 0, NOW()), ($ob, 0, $shopId, 999, 'E2E-$run-B', $epoch, 3, 20000, 20000, 20000, 0, NOW())"
Sql-Exec "INSERT INTO oms_shop_refund (id, merchant_id, shop_id, shop_type, after_id, order_id, refund_status, refund_amount, sku_id, product_id, count, dispute_refund_status, order_amount, order_status, refund_phase, sell_count, user_ship_status, update_on) VALUES ($rf1, 0, $shopId, 999, 'E2E-$run-REF1', 'E2E-$run-A', 3, 4000, 0, 0, 0, 0, 10000, 3, 0, 0, 0, NOW())"
$sync1 = Invoke-Api Post "/api/erp-api/data-center/sync" $null $admin
$m1 = Invoke-Api Get "/api/erp-api/data-center/metrics?from=$today&to=$today&shop=$scope" $null $admin
$dPaid = [decimal]$m1.data.paidAmount - $basePaid
$dRefund = [decimal]$m1.data.refundAmount - $baseRefund
$dNet = [decimal]$m1.data.netSales - $baseNet
Check $step "同步后支付金额 +300.00" ($dPaid -eq 300) "300" $dPaid
Check $step "同步后成功退款 +40.00" ($dRefund -eq 40) "40" $dRefund
Check $step "净销售额 +260.00（300-40）" ($dNet -eq 260) "260" $dNet

$sqlPaid = [decimal](Sql-Scalar "SELECT ROUND(COALESCE(SUM(payment_amount),0)/100,2) FROM oms_shop_order WHERE merchant_id=0 AND shop_id=$shopId AND pay_time>=$epoch AND pay_time<=$epoch")
$sqlRefund = [decimal](Sql-Scalar "SELECT ROUND(COALESCE(SUM(refund_amount),0)/100,2) FROM oms_shop_refund WHERE merchant_id=0 AND shop_id=$shopId AND refund_status=3 AND order_id IN ('E2E-$run-A','E2E-$run-B')")
$snapNet = [decimal]$m1.data.netSales
Check $step "ERP 业务表 SUM 与数据中台快照一致（全量口径复核）" ([Math]::Abs(($sqlPaid - $sqlRefund) - $snapNet) -lt 0.01) "等于快照 $snapNet" ("paid=$sqlPaid refund=$sqlRefund net=$($sqlPaid - $sqlRefund)")

Sql-Exec "INSERT INTO oms_shop_refund (id, merchant_id, shop_id, shop_type, after_id, order_id, refund_status, refund_amount, sku_id, product_id, count, dispute_refund_status, order_amount, order_status, refund_phase, sell_count, user_ship_status, update_on) VALUES ($rf2, 0, $shopId, 999, 'E2E-$run-REF2', 'E2E-$run-B', 3, 1000, 0, 0, 0, 0, 20000, 3, 0, 0, 0, NOW())"
$sync2 = Invoke-Api Post "/api/erp-api/data-center/sync" $null $admin
$sync2Job = Invoke-Api Get "/api/erp-api/data-center/jobs" $null $admin
$latestJob = @($sync2Job.data) | Select-Object -First 1
Check $step "退款追加走增量同步且只重算受影响支付日" ((Ok $sync2) -and ("$($latestJob.mode)" -eq "INCREMENTAL") -and ("$($latestJob.changed_partitions)" -match [regex]::Escape($today))) "mode=INCREMENTAL 分区含 $today" "mode=$($latestJob.mode) changed=$($latestJob.changed_rows) reused=$($latestJob.reused_rows) partitions=$($latestJob.changed_partitions)"
$m2 = Invoke-Api Get "/api/erp-api/data-center/metrics?from=$today&to=$today&shop=$scope" $null $admin
$dNet2 = [decimal]$m2.data.netSales - [decimal]$m1.data.netSales
Check $step "追加退款 10.00 后净销售额 -10.00（250.00）" (($dNet2 -eq -10) -and (([decimal]$m2.data.netSales - $baseNet) -eq 250)) "-10 / 累计+250" "$dNet2 / 累计+$([decimal]$m2.data.netSales - $baseNet)"

# 清理本场景写入的数据中台测试订单（保留操作单据审计记录，不清理库存账本）
Sql-Exec "DELETE FROM oms_shop_refund WHERE after_id LIKE 'E2E-$run-%'"
Sql-Exec "DELETE FROM oms_shop_order WHERE order_id LIKE 'E2E-$run-%'"
# 源记录硬删除无法被增量水位发现，用全量对账清理本场景测试事实
[void](Invoke-Api Post "/api/erp-api/data-center/sync?mode=full" $null $admin)

# ---------- 7. 全局库存不变量 ----------
$step = "7-全局不变量"
$neg = Sql-Scalar "SELECT COUNT(*) FROM o_goods_inventory WHERE quantity<0 OR locked_quantity<0 OR available_quantity<0 OR available_quantity<>quantity-locked_quantity"
Check $step "全表无负库存且 available=quantity-locked" ($neg -eq "0") "0" $neg
$mismatch = Sql-Scalar "SELECT COUNT(*) FROM ef_stock_balance b JOIN o_goods_inventory i ON i.id=b.inventory_id WHERE b.quantity<>i.quantity OR b.locked_quantity<>i.locked_quantity"
Check $step "库存余额表与库存表数量一致" ($mismatch -eq "0") "0" $mismatch
$ledgerMismatch = Sql-Scalar "SELECT COUNT(*) FROM (SELECT l.inventory_id, SUM(l.quantity_delta) sd FROM ef_stock_ledger l GROUP BY l.inventory_id) t JOIN o_goods_inventory i ON i.id=t.inventory_id WHERE t.sd<>i.quantity"
Check $step "流水累计数量=当前库存（已纳管库存）" ($ledgerMismatch -eq "0") "0" $ledgerMismatch

# ---------- 8. 订单游标分页：无重复、无遗漏、总数只首页统计、非法游标拒绝 ----------
$step = "8-订单游标分页"
$listHead = Invoke-Api Get "/api/erp-api/order/list?pageNum=1&pageSize=20" $null $admin
$listTotal = [int]$listHead.total
$cp = Invoke-Api Get "/api/erp-api/order/cursor?pageSize=20&includeTotal=true" $null $admin
Check $step "游标首页返回成功且总数与 OFFSET 列表一致" ((Ok $cp) -and ([int]$cp.total -eq $listTotal)) "code=200 total=$listTotal" "code=$($cp.code) total=$($cp.total) msg=$($cp.msg)"
$seenIds = [System.Collections.Generic.HashSet[string]]::new()
$dupCount = 0; $pageCount = 0; $cursorVal = ""; $hasMore = $true; $traverseOk = $true; $laterTotalNull = $true
while ($hasMore -and $pageCount -lt 3000) {
    if ($pageCount -eq 0) {
        $pageResp = $cp
    } else {
        $q = "/api/erp-api/order/cursor?pageSize=20&includeTotal=false&cursor=$([uri]::EscapeDataString($cursorVal))"
        $pageResp = Invoke-Api Get $q $null $admin
    }
    if (-not ($pageResp -and $pageResp.code -eq 200)) { $traverseOk = $false; break }
    if ($pageCount -gt 0 -and $null -ne $pageResp.total) { $laterTotalNull = $false }
    foreach ($row in @($pageResp.rows)) {
        if (-not $seenIds.Add([string]$row.id)) { $dupCount++ }
    }
    $cursorVal = [string]$pageResp.nextCursor
    $hasMore = [bool]$pageResp.hasMore
    $pageCount++
    if ($hasMore -and -not $cursorVal) { $traverseOk = $false; break }
}
Check $step "游标逐页遍历无重复且覆盖全部订单" ($traverseOk -and ($dupCount -eq 0) -and ($seenIds.Count -eq $listTotal) -and (-not $hasMore)) "code=200 dup=0 count=$listTotal" "ok=$traverseOk dup=$dupCount count=$($seenIds.Count) pages=$pageCount hasMore=$hasMore"
Check $step "后续页 includeTotal=false 不再返回 total" $laterTotalNull "total=null" "laterTotalNull=$laterTotalNull"
$badCursor = Invoke-Api Get "/api/erp-api/order/cursor?pageSize=20&cursor=not-a-valid-cursor" $null $admin
Check $step "非法游标被拒绝并提示从第一页重新查询" ((-not (Ok $badCursor)) -and ("$($badCursor.msg)" -match '游标')) "code!=200 且提示游标无效" "code=$($badCursor.code) msg=$($badCursor.msg)"

# ---------- 汇总与落盘 ----------
$pass = @($script:results | Where-Object { $_.pass }).Count
$fail = $script:results.Count - $pass
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$outDir = Join-Path (Split-Path -Parent $MyInvocation.MyCommand.Path) "results"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$out = Join-Path $outDir "e2e-closure-$stamp.json"
[pscustomobject]@{ at = (Get-Date).ToString("s"); run = $run; baseUrl = $BaseUrl; total = $script:results.Count; passed = $pass; failed = $fail; checks = $script:results } |
    ConvertTo-Json -Depth 6 | Set-Content -Encoding utf8 $out

Write-Host ""
Write-Host "===== 汇总：$pass / $($script:results.Count) 通过，$fail 失败 ====="
if ($fail -gt 0) {
    $script:results | Where-Object { -not $_.pass } | ForEach-Object { Write-Host ("  FAIL {0} | {1} | 期望={2} 实际={3}" -f $_.step, $_.check, $_.expected, $_.actual) }
}
Write-Host "结果文件：$out"
if ($fail -gt 0) { exit 1 }