# 生成具有真实业务特征的演示数据并发布数据中台快照，用于 AI 经营分析演示。
#
# 写入范围：
#   - 4 个演示店铺（抖音旗舰店 / 天猫旗舰店 / 拼多多官方店 / 微信小店）及 dc_mapping 店铺名称映射；
#   - 最近 33 天约 350 笔平台订单（oms_shop_order）、订单明细（oms_shop_order_item）和成功退款（oms_shop_refund）；
#   - 内置演示场景：3 天前销售高峰、2 天前销售骤降 + 高退款率、低库存 SKU 缺货风险、高库存 SKU 积压风险。
#
# 只清理并重建 order_id / after_id 以 DEMO- 开头的合成数据，不删除其它业务数据。可重复执行。
# 需要后端已启动（默认 http://127.0.0.1:8088）、MySQL 可连，并已执行 evaluation/import-catalog.ps1 准备商品与库存。
#
# 用法：
#   $env:MYSQL_PASSWORD = "your-mysql-password"
#   .\evaluation\seed-demo-analysis.ps1                  # before：重建演示数据并发布基线快照
#   .\evaluation\seed-demo-analysis.ps1 -Stage after     # after：当天恢复销售 + 给缺货 SKU 补库存，发布新快照用于决策回看
#
# 注意：-Stage after 需与 before 在同一天执行（当天回看库存，销售和退款需等三天窗口结束后再同步）。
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
    [int]$Days = 33,
    [ValidateSet("before", "after")]
    [string]$Stage = "before",
    [string]$RecoverSku = "",
    [switch]$NoSync
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "regression\test-guard.ps1")
Assert-IsolatedTestEnvironment -ScriptName $MyInvocation.MyCommand.Name -BaseUrl $BaseUrl -MysqlHost $MysqlHost -MysqlPort $MysqlPort -Database $Database
if (-not $MysqlPassword -and -not $PSBoundParameters.ContainsKey('MysqlPassword')) { throw "请先设置环境变量 MYSQL_PASSWORD，或显式传入 -MysqlPassword（空密码测试库传 -MysqlPassword `"`"）" }
if (-not (Test-Path -LiteralPath $MysqlPath) -and -not (Get-Command $MysqlPath -ErrorAction SilentlyContinue)) { throw "找不到 mysql 客户端：$MysqlPath，可用 -MysqlPath 指定" }

function Invoke-Sql {
    param([string]$Sql)
    $args = @("--host=$MysqlHost", "--port=$MysqlPort", "--user=$MysqlUser", "--password=$MysqlPassword", "--protocol=TCP", "--default-character-set=utf8mb4", "--batch", "--skip-column-names", "-D", $Database)
    $out = $Sql | & $MysqlPath @args 2>$null
    if ($LASTEXITCODE -ne 0) { throw "MySQL 执行失败（退出码 $LASTEXITCODE）" }
    return @($out)
}

function Sql-Scalar {
    param([string]$Sql)
    $rows = @(Invoke-Sql $Sql)
    if ($rows.Count -eq 0) { return "" }
    return ([string]$rows[-1]).Trim()
}

function Sql-Quote([string]$value) {
    if ($null -eq $value) { return "NULL" }
    return "'" + ($value -replace "\\", "\\\\" -replace "'", "''") + "'"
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

function Ok([object]$r) { return ($null -ne $r) -and ($r.code -eq 200) }

# ============================================================================
# Stage=after：决策回看用的“恢复期”数据（不重建基线，只在当天追加恢复订单并补库存）
#   - 恢复销售：当天追加 8 笔较高客单价订单（无退款），抬高异常日之后 3 天窗口的日均净销售额；
#   - 恢复库存：把基线简报中缺货风险 SKU（来自 insight_decision）的可用库存补到 70 件左右；
#   - 发布新的全量快照，供 POST /api/erp-api/insight/decisions/review?force=true 回看效果。
# ============================================================================
if ($Stage -eq "after") {
    $todayLocal = [DateTime]::UtcNow.AddHours(8).Date
    $today = $todayLocal.ToString("yyyy-MM-dd")
    $anchor = $todayLocal.AddDays(-2).ToString("yyyy-MM-dd")

    $shortageSkuCode = $RecoverSku
    if (-not $shortageSkuCode) {
        $shortageSkuCode = Sql-Scalar "SELECT target_key FROM insight_decision WHERE source_type='STOCK_SHORTAGE' AND target_key<>'' ORDER BY id DESC LIMIT 1"
    }
    if (-not $shortageSkuCode) {
        $shortageSkuCode = Sql-Scalar "SELECT sku_code FROM o_goods_inventory WHERE is_delete=0 AND sku_code LIKE 'DJ%' AND quantity>0 ORDER BY quantity ASC LIMIT 1"
    }
    if (-not $shortageSkuCode) { throw "找不到缺货演示 SKU，请先执行 -Stage before（默认阶段）" }

    Write-Host ("after 阶段：清理旧的 DEMO-AFTER- 恢复数据…（缺货恢复 SKU {0}，异常日 {1}）" -f $shortageSkuCode, $anchor)
    [void](Invoke-Sql @"
DELETE FROM oms_shop_order_item WHERE order_id LIKE 'DEMO-AFTER-%';
DELETE FROM oms_shop_refund WHERE after_id LIKE 'DEMO-AFTER-%' OR order_id LIKE 'DEMO-AFTER-%';
DELETE FROM oms_shop_order WHERE order_id LIKE 'DEMO-AFTER-%';
"@)

    $shops = @(Invoke-Sql "SELECT id, type FROM o_shop WHERE remark='demo-seed' ORDER BY id")
    $shopDefs = @()
    foreach ($line in $shops) {
        $p = [string]$line -split "`t", 2
        if ($p.Count -eq 2) { $shopDefs += [pscustomobject]@{ id = [long]$p[0]; shopType = [int]$p[1] } }
    }
    if ($shopDefs.Count -eq 0) { throw "找不到演示店铺（remark='demo-seed'），请先执行 -Stage before" }

    $goods = @(Invoke-Sql "SELECT i.sku_code, REPLACE(i.goods_name, '\t', ' '), COALESCE(g.retail_price, 29.90), i.quantity FROM o_goods_inventory i LEFT JOIN o_goods g ON g.id=i.goods_id WHERE i.is_delete=0 AND i.sku_code LIKE 'DJ%' AND i.quantity>0 AND i.sku_code<>'$shortageSkuCode' AND COALESCE(g.retail_price,0) BETWEEN 5 AND 120 ORDER BY COALESCE(g.retail_price,0) DESC, i.sku_code LIMIT 40")
    $skuRows = foreach ($line in $goods) {
        $p = [string]$line -split "`t", 4
        if ($p.Count -lt 4) { continue }
        [pscustomobject]@{ sku = $p[0]; name = $p[1]; price = [double]$p[2]; stock = [int]$p[3] }
    }
    $skuRows = @($skuRows)
    if ($skuRows.Count -lt 3) { throw "可用高价演示 SKU 不足，请先执行 evaluation/import-catalog.ps1" }

    # 当天 08:00~20:59 之间写入 8 笔恢复订单（每笔 1 个高价 SKU × 3~5 件，无退款）
    $rng = [System.Random]::new(20261219)
    $orders = [System.Collections.Generic.List[object]]::new()
    for ($i = 0; $i -lt 8; $i++) {
        $sku = $skuRows[$i % [Math]::Min(8, $skuRows.Count)]
        $qty = 3 + $rng.Next(0, 3)
        $unitCents = [int][Math]::Round([double]$sku.price * 100)
        $epoch = [DateTimeOffset]::new($todayLocal.Year, $todayLocal.Month, $todayLocal.Day, 8 + $i, 15, 0, [TimeSpan]::FromHours(8)).ToUnixTimeSeconds()
        $orders.Add([pscustomobject]@{
            orderId = ("DEMO-AFTER-{0}-{1:D3}" -f $todayLocal.ToString("yyyyMMdd"), ($i + 1))
            shop = $shopDefs[$i % $shopDefs.Count]; sku = $sku; qty = $qty; epoch = $epoch; amount = $unitCents * $qty
        })
    }

    $orderRows = New-Object System.Collections.Generic.List[string]
    $itemRows = New-Object System.Collections.Generic.List[string]
    foreach ($o in $orders) {
        $s = $o.shop
        $amount = [int]$o.amount
        $orderRows.Add(("({0},0,{1},{2},{3},3,{4},{4},{4},0)" -f (Sql-Quote $o.orderId), $s.id, $s.shopType, $o.epoch, $amount))
        $salePrice = [int]($amount / $o.qty)
        $itemRows.Add(("(0,{0},{1},{2},0,{3},{4},{5},{6},{7},{8},{9},{10},3,NOW())" -f $s.id, $s.shopType, (Sql-Quote $o.orderId), (Sql-Quote ("SKU-" + $o.sku.sku)), (Sql-Quote ("SPU-" + $o.sku.sku)), (Sql-Quote $o.sku.sku), (Sql-Quote $o.sku.name), $o.qty, $salePrice, $amount, $o.epoch))
    }
    $sql = New-Object System.Text.StringBuilder
    [void]$sql.AppendLine("SET NAMES utf8mb4;")
    [void]$sql.AppendLine("INSERT INTO oms_shop_order (order_id, merchant_id, shop_id, shop_type, pay_time, order_status, goods_amount, order_amount, payment_amount, order_mode) VALUES " + ($orderRows -join ",") + ";")
    [void]$sql.AppendLine("INSERT INTO oms_shop_order_item (merchant_id, shop_id, shop_type, order_id, shop_order_id, sku_id, product_id, sku_code, title, quantity, sale_price, item_amount, order_time, order_status, create_on) VALUES " + ($itemRows -join ",") + ";")

    # 给缺货 SKU 补库存：合计可用库存补到 70 件（按“可用 + 增量”写到库存最小的一行，保持 available=quantity-locked）
    $skuLiteral = Sql-Quote $shortageSkuCode
    $totalStock = [int](Sql-Scalar "SELECT COALESCE(SUM(available_quantity),0) FROM o_goods_inventory WHERE is_delete=0 AND sku_code=$skuLiteral")
    $targetRow = [long](Sql-Scalar "SELECT id FROM o_goods_inventory WHERE is_delete=0 AND sku_code=$skuLiteral ORDER BY available_quantity ASC, id ASC LIMIT 1")
    $delta = [Math]::Max(0, 70 - $totalStock)
    if ($targetRow -gt 0 -and $delta -gt 0) {
        [void]$sql.AppendLine(("UPDATE o_goods_inventory SET quantity=quantity+{0}, available_quantity=available_quantity+{0} WHERE id={1};" -f $delta, $targetRow))
    }

    $sqlTmp = Join-Path ([System.IO.Path]::GetTempPath()) ("ai-erp-demo-after-{0}.sql" -f [Guid]::NewGuid().ToString("N"))
    [System.IO.File]::WriteAllText($sqlTmp, $sql.ToString(), (New-Object System.Text.UTF8Encoding $false))
    try {
        Get-Content -LiteralPath $sqlTmp -Raw -Encoding UTF8 | & $MysqlPath "--host=$MysqlHost" "--port=$MysqlPort" "--user=$MysqlUser" "--password=$MysqlPassword" "--protocol=TCP" "--default-character-set=utf8mb4" $Database 2>$null
        if ($LASTEXITCODE -ne 0) { throw "恢复期演示数据写入失败（退出码 $LASTEXITCODE）" }
    } finally {
        Remove-Item -LiteralPath $sqlTmp -Force -ErrorAction SilentlyContinue
    }
    Write-Host ("已写入恢复期数据：今天 {0} 追加 {1} 笔订单（无退款）；SKU {2} 可用库存 {3} → {4} 件" -f $today, $orders.Count, $shortageSkuCode, $totalStock, ($totalStock + $delta))
    if ($NoSync) { Write-Host "已跳过数据中台同步（-NoSync）"; exit 0 }

    . "$PSScriptRoot/regression/test-login.ps1"
    $login = Invoke-TestLogin -BaseUrl $BaseUrl -User $Username -Pass $Password -InvokeApi { param($m, $p, $b, $t) Invoke-Api $m $p $b $t }
    if (-not $login.token) { throw "管理员登录失败：$($login.msg)" }
    $token = [string]$login.token
    $sync = Invoke-Api Post "/api/erp-api/data-center/sync?mode=full" $null $token
    if (-not (Ok $sync) -or "$($sync.data.status)" -ne "SUCCESS") { throw "数据中台同步失败：$($sync.msg) status=$($sync.data.status)" }
    Write-Host ("恢复期快照已发布：batch={0} rows={1} issues={2}" -f $sync.data.id, $sync.data.row_count, $sync.data.issue_count)

    # 输出预期效果，便于人工/脚本对照
    $replenish = Invoke-Api Get "/api/erp-api/insight/replenishment?windowDays=7" $null $token
    if (Ok $replenish) {
        $hit = @($replenish.data.rows | Where-Object { $_.skuCode -eq $shortageSkuCode }) | Select-Object -First 1
        if ($hit) { Write-Host ("恢复后补货预测：SKU {0} 可用库存 {1} 件，预计可售 {2} 天，风险 {3}" -f $hit.skuCode, $hit.availableStock, $hit.daysOfStock, $hit.riskLevel) }
    }
    $attr = Invoke-Api Get "/api/erp-api/insight/attribution?date=$anchor" $null $token
    if (Ok $attr) { Write-Host ("异常日 {0} 净销售额变化：{1}（{2}）" -f $anchor, $attr.data.delta.netSales, $attr.data.delta.netSalesChangeRate) }
    Write-Host "预期：调用 POST /api/erp-api/insight/decisions/review?force=true 后，库存缺货建议应为 IMPROVED，今天采纳的销售和退款建议应保持 PENDING。"
    exit 0
}

# ---------- 1. 基础检查：商品与库存 ----------
$goods = @(Invoke-Sql "SELECT i.sku_code, REPLACE(i.goods_name, '\t', ' '), COALESCE(g.retail_price, 29.90), i.quantity FROM o_goods_inventory i LEFT JOIN o_goods g ON g.id=i.goods_id WHERE i.is_delete=0 AND i.sku_code LIKE 'DJ%' AND i.quantity>0 AND COALESCE(g.retail_price,0) BETWEEN 5 AND 120 ORDER BY i.sku_code")
if ($goods.Count -lt 8) { throw "可用演示 SKU 不足（需要至少 8 个带库存且价格在 5~120 元的 DJ 商品），请先执行 evaluation/import-catalog.ps1" }

$skuRows = foreach ($line in $goods) {
    $p = [string]$line -split "`t", 4
    if ($p.Count -lt 4) { continue }
    [pscustomobject]@{ sku = $p[0]; name = $p[1]; price = [double]$p[2]; stock = [int]$p[3] }
}
$shortageSku = $skuRows | Where-Object { $_.sku -eq 'DJ0001' } | Select-Object -First 1
if (-not $shortageSku) { $shortageSku = $skuRows | Sort-Object stock | Select-Object -First 1 }
$overstockSku = $skuRows | Where-Object { $_.sku -eq 'DJ0138' } | Select-Object -First 1
if (-not $overstockSku) { $overstockSku = $skuRows | Sort-Object stock -Descending | Select-Object -First 1 }
$pool = @($skuRows | Where-Object { $_.sku -ne $shortageSku.sku -and $_.sku -ne $overstockSku.sku })
if ($pool.Count -eq 0) { $pool = $skuRows }

# ---------- 2. 清理旧演示数据 ----------
Write-Host "清理旧 DEMO- 演示订单 / 退款 / 明细…"
[void](Invoke-Sql @"
DELETE FROM oms_shop_order_item WHERE order_id LIKE 'DEMO-%';
DELETE FROM oms_shop_refund WHERE after_id LIKE 'DEMO-%' OR order_id LIKE 'DEMO-%';
DELETE FROM oms_shop_order WHERE order_id LIKE 'DEMO-%';
"@)

# ---------- 3. 演示店铺与 dc_mapping ----------
$shopDefs = @(
    [pscustomobject]@{ name = '抖音旗舰店';   canonical = 'DEMO-DY';  shopType = 4; weight = 38 },
    [pscustomobject]@{ name = '天猫旗舰店';   canonical = 'DEMO-TM';  shopType = 1; weight = 28 },
    [pscustomobject]@{ name = '拼多多官方店'; canonical = 'DEMO-PDD'; shopType = 3; weight = 20 },
    [pscustomobject]@{ name = '微信小店';     canonical = 'DEMO-WX';  shopType = 5; weight = 14 }
)
$nowEpoch = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
foreach ($s in $shopDefs) {
    [void](Invoke-Sql ("INSERT INTO o_shop (name, type, sort, status, remark, region_id, merchant_id, create_time, create_by, api_status, allow_inventory_share) SELECT {0},{1},1,1,'demo-seed',1,0,NOW(),'demo',0,0 FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM o_shop WHERE name={0} AND remark='demo-seed');" -f (Sql-Quote $s.name), $s.shopType))
    $s | Add-Member -NotePropertyName id -NotePropertyValue ([long](Sql-Scalar ("SELECT id FROM o_shop WHERE name={0} AND remark='demo-seed' ORDER BY id LIMIT 1" -f (Sql-Quote $s.name)))) -Force
    [void](Invoke-Sql ("INSERT INTO dc_mapping(entity_type,source_key,canonical_code,display_name,version,updated_at,actor_id) VALUES('shop','0:{0}',{1},{2},1,{3},1) ON DUPLICATE KEY UPDATE canonical_code=VALUES(canonical_code),display_name=VALUES(display_name),version=version+1,updated_at=VALUES(updated_at);" -f $s.id, (Sql-Quote $s.canonical), (Sql-Quote $s.name), $nowEpoch))
}
[void](Invoke-Sql "UPDATE dc_state SET mapping_version=mapping_version+1 WHERE id=1;")
Write-Host ("演示店铺：" + (($shopDefs | ForEach-Object { "$($_.name)(0:$($_.id) → $($_.canonical))" }) -join ' / '))

# ---------- 4. 生成订单 / 明细 / 退款 ----------
$todayLocal = [DateTime]::UtcNow.AddHours(8).Date
$today = $todayLocal.ToString("yyyy-MM-dd")
$from30 = $todayLocal.AddDays(-29).ToString("yyyy-MM-dd")
$from7 = $todayLocal.AddDays(-6).ToString("yyyy-MM-dd")
$rng = [System.Random]::new(20261217)

$orders = [System.Collections.Generic.List[object]]::new()
$seq = 0
for ($offset = -($Days - 1); $offset -le 0; $offset++) {
    $date = $todayLocal.AddDays($offset)
    $count = 10 + $rng.Next(0, 5)
    if ($date.DayOfWeek -eq [DayOfWeek]::Saturday -or $date.DayOfWeek -eq [DayOfWeek]::Sunday) { $count += 2 }
    if ($offset -eq -3) { $count = 22 }
    if ($offset -eq -2) { $count = 4 }

    $plan = [System.Collections.Generic.List[object]]::new()
    # 最近 7 天持续卖低库存 SKU：库存 8 件、区间销量 28 件 → 预计可售 2.0 天（HIGH 缺货）
    if ($offset -ge -6 -and $offset -le 0) {
        $plan.Add([pscustomobject]@{ sku = $shortageSku; qty = 2 })
        $plan.Add([pscustomobject]@{ sku = $shortageSku; qty = 2 })
        if ($count -lt 4) { $count = 4 }
    }
    # 3 天前卖 1 件高库存 SKU：库存 100 件、区间销量 1 件 → 预计可售 700 天（积压）
    if ($offset -eq -3) { $plan.Add([pscustomobject]@{ sku = $overstockSku; qty = 1 }) }

    while ($plan.Count -lt $count) {
        $roll = $rng.Next(100)
        $pick = $rng.Next($pool.Count)
        $plan.Add([pscustomobject]@{ sku = $pool[$pick]; qty = $rng.Next(1, 4) })
    }

    for ($i = 0; $i -lt $plan.Count; $i++) {
        $seq++
        $roll = $rng.Next(100)
        if ($roll -lt 38) { $shop = $shopDefs[0] }
        elseif ($roll -lt 66) { $shop = $shopDefs[1] }
        elseif ($roll -lt 86) { $shop = $shopDefs[2] }
        else { $shop = $shopDefs[3] }
        $line = $plan[$i]
        $hour = 9 + $rng.Next(0, 13)
        $minute = $rng.Next(0, 60)
        $second = $rng.Next(0, 60)
        $epoch = [DateTimeOffset]::new($date.Year, $date.Month, $date.Day, $hour, $minute, $second, [TimeSpan]::FromHours(8)).ToUnixTimeSeconds()
        $unitCents = [int][Math]::Round([double]$line.sku.price * 100)
        $amount = $unitCents * [int]$line.qty
        $orders.Add([pscustomobject]@{
            orderId = ("DEMO-{0}-{1:D5}" -f $todayLocal.ToString("yyyyMMdd"), $seq)
            shop = $shop; sku = $line.sku; qty = [int]$line.qty; epoch = $epoch; amount = $amount
            dayOffset = $offset; refund = 0
        })
    }
}

# 退款：2 天前（offset=-2）前 3 笔订单各退 55%，形成高退款率 + 销售额骤降演示；其余日期 8% / 拼多多 15% 概率退款
$dayMinus2 = @($orders | Where-Object { $_.dayOffset -eq -2 })
for ($i = 0; $i -lt [Math]::Min(3, $dayMinus2.Count); $i++) {
    $dayMinus2[$i].refund = [int][Math]::Floor($dayMinus2[$i].amount * 0.55)
}
foreach ($o in $orders) {
    if ($o.dayOffset -eq -2 -or $o.refund -gt 0) { continue }
    $p = if ($o.shop.canonical -eq 'DEMO-PDD') { 15 } else { 8 }
    if ($rng.Next(100) -lt $p) {
        $frac = 0.30 + $rng.NextDouble() * 0.65
        $o.refund = [int][Math]::Floor($o.amount * $frac)
        if ($o.refund -le 0) { $o.refund = 0 }
    }
}

$orderRows = New-Object System.Collections.Generic.List[string]
$itemRows = New-Object System.Collections.Generic.List[string]
$refundRows = New-Object System.Collections.Generic.List[string]
$refundSeq = 0
foreach ($o in $orders) {
    $s = $o.shop
    $amount = [int]$o.amount
    $orderRows.Add(("({0},0,{1},{2},{3},3,{4},{4},{4},0)" -f (Sql-Quote $o.orderId), $s.id, $s.shopType, $o.epoch, $amount))
    $salePrice = [int]($amount / $o.qty)
    $itemRows.Add(("(0,{0},{1},{2},0,{3},{4},{5},{6},{7},{8},{9},{10},3,NOW())" -f $s.id, $s.shopType, (Sql-Quote $o.orderId), (Sql-Quote ("SKU-" + $o.sku.sku)), (Sql-Quote ("SPU-" + $o.sku.sku)), (Sql-Quote $o.sku.sku), (Sql-Quote $o.sku.name), $o.qty, $salePrice, $amount, $o.epoch))
    if ($o.refund -gt 0) {
        $refundSeq++
        $afterId = ("DEMO-RF-{0}-{1:D5}" -f $todayLocal.ToString("yyyyMMdd"), $refundSeq)
        $refundRows.Add(("(0,{0},{1},{2},{3},3,{4},{5},{6},{7},0,{8},3,'AFTER_SALE',{9},2)" -f $s.id, $s.shopType, (Sql-Quote $afterId), (Sql-Quote $o.orderId), $o.refund, (Sql-Quote ("SKU-" + $o.sku.sku)), (Sql-Quote ("SPU-" + $o.sku.sku)), $o.qty, $o.amount, $o.qty))
    }
}

$sql = New-Object System.Text.StringBuilder
[void]$sql.AppendLine("SET NAMES utf8mb4;")
for ($i = 0; $i -lt $orderRows.Count; $i++) {
    if ($i % 200 -eq 0) { [void]$sql.Append("INSERT INTO oms_shop_order (order_id, merchant_id, shop_id, shop_type, pay_time, order_status, goods_amount, order_amount, payment_amount, order_mode) VALUES ") } else { [void]$sql.Append(",") }
    [void]$sql.Append($orderRows[$i])
    if (($i + 1) % 200 -eq 0 -or $i -eq $orderRows.Count - 1) { [void]$sql.AppendLine(";") }
}
for ($i = 0; $i -lt $itemRows.Count; $i++) {
    if ($i % 200 -eq 0) { [void]$sql.Append("INSERT INTO oms_shop_order_item (merchant_id, shop_id, shop_type, order_id, shop_order_id, sku_id, product_id, sku_code, title, quantity, sale_price, item_amount, order_time, order_status, create_on) VALUES ") } else { [void]$sql.Append(",") }
    [void]$sql.Append($itemRows[$i])
    if (($i + 1) % 200 -eq 0 -or $i -eq $itemRows.Count - 1) { [void]$sql.AppendLine(";") }
}
for ($i = 0; $i -lt $refundRows.Count; $i++) {
    if ($i % 200 -eq 0) { [void]$sql.Append("INSERT INTO oms_shop_refund (merchant_id, shop_id, shop_type, after_id, order_id, refund_status, refund_amount, sku_id, product_id, count, dispute_refund_status, order_amount, order_status, refund_phase, sell_count, user_ship_status) VALUES ") } else { [void]$sql.Append(",") }
    [void]$sql.Append($refundRows[$i])
    if (($i + 1) % 200 -eq 0 -or $i -eq $refundRows.Count - 1) { [void]$sql.AppendLine(";") }
}
$sqlTmp = Join-Path ([System.IO.Path]::GetTempPath()) ("ai-erp-demo-{0}.sql" -f [Guid]::NewGuid().ToString("N"))
[System.IO.File]::WriteAllText($sqlTmp, $sql.ToString(), (New-Object System.Text.UTF8Encoding $false))
try {
    Get-Content -LiteralPath $sqlTmp -Raw -Encoding UTF8 | & $MysqlPath "--host=$MysqlHost" "--port=$MysqlPort" "--user=$MysqlUser" "--password=$MysqlPassword" "--protocol=TCP" "--default-character-set=utf8mb4" $Database 2>$null
    if ($LASTEXITCODE -ne 0) { throw "演示数据写入失败（退出码 $LASTEXITCODE）" }
} finally {
    Remove-Item -LiteralPath $sqlTmp -Force -ErrorAction SilentlyContinue
}
Write-Host ("已写入演示数据：订单 {0} 笔 / 明细 {1} 条 / 退款 {2} 笔（最近 {3} 天；缺货演示 SKU {4} 库存 {5}，积压演示 SKU {6} 库存 {7}）" -f $orders.Count, $itemRows.Count, $refundRows.Count, $Days, $shortageSku.sku, $shortageSku.stock, $overstockSku.sku, $overstockSku.stock)

if ($NoSync) { Write-Host "已跳过数据中台同步（-NoSync）"; exit 0 }

# ---------- 5. 登录并发布数据中台快照 ----------
. "$PSScriptRoot/regression/test-login.ps1"
$login = Invoke-TestLogin -BaseUrl $BaseUrl -User $Username -Pass $Password -InvokeApi { param($m, $p, $b, $t) Invoke-Api $m $p $b $t }
if (-not $login.token) { throw "管理员登录失败：$($login.msg)" }
$token = [string]$login.token
$sync = Invoke-Api Post "/api/erp-api/data-center/sync?mode=full" $null $token
if (-not (Ok $sync) -or "$($sync.data.status)" -ne "SUCCESS") { throw "数据中台同步失败：$($sync.msg) status=$($sync.data.status)" }
Write-Host ("数据中台快照已发布：batch={0} rows={1} issues={2}" -f $sync.data.id, $sync.data.row_count, $sync.data.issue_count)

# ---------- 6. 快速验证演示场景 ----------
$m = Invoke-Api Get "/api/erp-api/data-center/metrics?from=$from30&to=$today" $null $token
$bd = Invoke-Api Get "/api/erp-api/data-center/breakdown?from=$from30&to=$today&dimension=shop&sortBy=netSales&limit=10" $null $token
$ins = Invoke-Api Get "/api/erp-api/data-center/insights?from=$from7&to=$today" $null $token
if (-not (Ok $m) -or -not (Ok $bd) -or -not (Ok $ins)) { throw "演示验证接口调用失败：metrics=$($m.code) breakdown=$($bd.code) insights=$($ins.code)" }
$rows = @($bd.data.rows)
$anomalies = @($ins.data.anomalies)
$shortage = @($ins.data.stockRisks.shortage)
$overstock = @($ins.data.stockRisks.overstock)
$demoRefundRate = if ([double]$m.data.paidAmount -gt 0) { [Math]::Round([double]$m.data.refundAmount / [double]$m.data.paidAmount, 4) } else { 0 }
Write-Host ("最近30天：支付 {0} 元 / {1} 单；退款 {2} 元；净销售额 {3} 元；退款率 {4}" -f $m.data.paidAmount, $m.data.paidOrders, $m.data.refundAmount, $m.data.netSales, $demoRefundRate)
Write-Host ("店铺净销售额排行：" + (($rows | ForEach-Object { "#$($_.rank) $($_.shopName) ¥$($_.netSales)（退款率 $($_.refundRate)）" }) -join ' / '))
Write-Host ("最近7天洞察：anomalyTotal={0}；缺货 SKU {1} 个；积压 SKU {2} 个" -f $ins.data.anomalyTotal, $shortage.Count, $overstock.Count)
foreach ($a in $anomalies) { Write-Host ("  异常 {0} [{1}] {2}: {3}" -f $a.date, $a.severity, $a.type, $a.message) }
foreach ($x in $shortage) { Write-Host ("  缺货 {0} 可用库存 {1}，预计可售 {2} 天" -f $x.skuCode, $x.availableStock, $x.daysOfStock) }
foreach ($x in $overstock) { Write-Host ("  积压 {0} 可用库存 {1}，预计可售 {2} 天" -f $x.skuCode, $x.availableStock, $x.daysOfStock) }

$ok = ($rows.Count -ge 4) -and ([int]$m.data.paidOrders -gt 200) -and ([int]$ins.data.anomalyTotal -ge 1) -and ($shortage.Count -ge 1) -and ($overstock.Count -ge 1)
if (-not $ok) { throw "演示数据验证未通过：rows=$($rows.Count) orders=$($m.data.paidOrders) anomalies=$($ins.data.anomalyTotal) shortage=$($shortage.Count) overstock=$($overstock.Count)" }
Write-Host "演示数据准备完成：4 个店铺、近 33 天订单、异常 / 缺货 / 积压场景均已生效。"