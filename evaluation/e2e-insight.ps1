# AI 主动经营分析端到端验证（可重复执行）
#
# 覆盖：权限边界（无授权账号被拒绝）→ 生成经营简报（与数据中台指标一致、规则归因闭合、补货风险、建议入库、通知发布）
#       → 重复生成幂等（不重复落库、不重复推送）→ 采纳/拒绝状态机 → 无新快照时回看顺延（deferred）
#       → 切换恢复期快照（seed-demo-analysis.ps1 -Stage after）→ 强制回看确认库存改善、销售及退款窗口未满继续顺延 → 输出 JSON 结果
#
# 前提：
#   1) 后端已启动（默认 http://127.0.0.1:8088），MySQL 可连，且已执行 evaluation/import-catalog.ps1；
#   2) 当天已执行 evaluation/seed-demo-analysis.ps1（-Stage before），异常日固定为“今天 - 2 天”；
#   3) -Reset 默认开启（清空 insight_brief / insight_alert_log / insight_decision 三张分析表，保证结果可重复），可用 -Reset:$false 关闭。
#
# 用法：
#   $env:MYSQL_PASSWORD = "your-mysql-password"
#   .\evaluation\e2e-insight.ps1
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
    [string]$OutsiderUser = "insight_e2e_outsider",
    [string]$OutsiderPassword = "QHerp@23",
    [switch]$TestMessageWrites, # 仅在隔离测试库使用，会将普通通知标为已读
    [bool]$Reset = $true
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
    $tag = if ($Pass) { "PASS" } else { "FAIL" }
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
    $out = $Sql | & $MysqlPath "--host=$MysqlHost" "--port=$MysqlPort" "--user=$MysqlUser" "--password=$MysqlPassword" `
        "--protocol=TCP" "--default-character-set=utf8mb4" "--batch" "--skip-column-names" "-D" $Database 2>$null
    return @($out)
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

function Ok([object]$r) { return ($null -ne $r) -and ($r.code -eq 200) }

function Login {
    param([string]$User, [string]$Pass)
    . "$PSScriptRoot/regression/test-login.ps1"
    $r = Invoke-TestLogin -BaseUrl $BaseUrl -User $User -Pass $Pass -InvokeApi { param($m, $p, $b, $t) Invoke-Api $m $p $b $t }
    if ($r.code -eq 200 -and $r.token) { return [string]$r.token }
    return $null
}

function Ensure-OutsiderToken {
    param([string]$AdminToken)
    $t = Login $OutsiderUser $OutsiderPassword
    if ($t) { return $t }
    [void](Invoke-Api Post "/api/sys-api/system/user" @{ userName = $OutsiderUser; nickName = "洞察E2E无权限账号"; password = "placeholder"; status = "0"; roleIds = @(); deptId = 100; phonenumber = "13900000005" } $AdminToken)
    $uid = Sql-Scalar "SELECT user_id FROM sys_user WHERE user_name='$OutsiderUser'"
    if (-not $uid) { return $null }
    $hash = Sql-Scalar "SELECT password FROM sys_user WHERE user_id=1"
    Sql-Exec "UPDATE sys_user SET password='$hash' WHERE user_id=$uid"
    Sql-Exec "DELETE FROM sys_user_role WHERE user_id=$uid"
    Sql-Exec "DELETE FROM ef_scope WHERE user_id=$uid"
    return (Login $OutsiderUser $OutsiderPassword)
}

function Num([object]$v) {
    if ($null -eq $v) { return [double]0 }
    return [double]$v
}
function Close([object]$a, [object]$b, [double]$tol = 0.02) { return [Math]::Abs((Num $a) - (Num $b)) -le $tol }

$run = (Get-Date -Format "MMddHHmm") + (Get-Random -Minimum 10 -Maximum 99)
$todayLocal = [DateTime]::UtcNow.AddHours(8).Date
$today = $todayLocal.ToString("yyyy-MM-dd")
$anchorLocal = $todayLocal.AddDays(-2)
$anchor = $anchorLocal.ToString("yyyy-MM-dd")
$step = "准备"

Write-Host "===== 主动经营分析 E2E  run=$run  base=$BaseUrl  异常日=$anchor  今天=$today ====="

# ---------- 0. 登录、重置与前置条件 ----------
$admin = Login $Username $Password
if (-not $admin) { throw "管理员登录失败" }
Check $step "管理员登录" $true "token" "ok"

if ($Reset) {
    Sql-Exec "DELETE FROM insight_alert_log; DELETE FROM insight_decision; DELETE FROM insight_brief;"
    Write-Host "已清空 insight_brief / insight_alert_log / insight_decision（-Reset）"
}

$mAnchor = Invoke-Api Get "/api/erp-api/data-center/metrics?from=$anchor&to=$anchor" $null $admin
if (-not (Ok $mAnchor) -or [int]$mAnchor.data.paidOrders -le 0) { throw "异常日 $anchor 没有数据中台快照，请先执行 evaluation/seed-demo-analysis.ps1（当天 -Stage before）" }
$baseBatch = [string]$mAnchor.data.batchId
Check $step "异常日 $anchor 有已发布快照" ([bool]$baseBatch) "batchId" $baseBatch

# ---------- 1. 权限边界 ----------
$step = "1-权限边界"
$listAdmin = Invoke-Api Get "/api/erp-api/insight/brief/list?limit=5" $null $admin
Check $step "admin 可读简报列表" ((Ok $listAdmin) -and ($null -ne $listAdmin.data.rows)) "code=200 rows" "code=$($listAdmin.code)"
$outside = Ensure-OutsiderToken $admin
Check $step "无权限账号可登录" ([bool]$outside) "token" $(if ($outside) { "ok" } else { "fail" })
if ($outside) {
    $ro = Invoke-Api Get "/api/erp-api/insight/brief/list?limit=5" $null $outside
    Check $step "无权限账号读简报列表被拒绝" (-not (Ok $ro)) "code!=200" "code=$($ro.code) msg=$($ro.msg)"
    $go = Invoke-Api Post "/api/erp-api/insight/brief/generate?date=$anchor" $null $outside
    Check $step "无权限账号生成简报被拒绝" (-not (Ok $go)) "code!=200" "code=$($go.code) msg=$($go.msg)"
    $do = Invoke-Api Get "/api/erp-api/insight/decisions?page=1&size=5" $null $outside
    Check $step "无权限账号读决策列表被拒绝" (-not (Ok $do)) "code!=200" "code=$($do.code) msg=$($do.msg)"
}

# ---------- 2. 只读接口：补货预测与归因 ----------
$step = "2-只读分析"
$before = Invoke-Api Get "/api/erp-api/insight/replenishment?windowDays=7" $null $admin
$beforeRows = @($before.data.rows)
$shortBefore = @($beforeRows | Where-Object { [string]$_.riskLevel -eq 'HIGH' }) | Select-Object -First 1
Check $step "补货预测返回 SKU 行且有 HIGH 缺货风险" ((Ok $before) -and ($beforeRows.Count -ge 1) -and ($null -ne $shortBefore)) "rows>=1 & HIGH>=1" "code=$($before.code) rows=$($beforeRows.Count) high=$(if ($shortBefore) { $shortBefore.skuCode } else { '无' })"
$shortSku = if ($shortBefore) { [string]$shortBefore.skuCode } else { "" }
$shortDaysBefore = if ($shortBefore) { [double]$shortBefore.daysOfStock } else { 0 }
$attr = Invoke-Api Get "/api/erp-api/insight/attribution?date=$anchor" $null $admin
$attrData = if ($attr.data) { $attr.data } else { $null }
$attrDeltaNet = if ($attrData -and $attrData.delta) { $attrData.delta.netSales } else { $null }
$attrOk = (Ok $attr) -and ($null -ne $attrDeltaNet) -and
    (Close $attrDeltaNet ((Num $attrData.current.netSales) - (Num $attrData.previous.netSales))) -and
    (Close $attrDeltaNet ((Num $attrData.delta.paidAmount) - (Num $attrData.delta.refundAmount)))
Check $step "归因接口闭合：Δ净销售额 = 当期-基期 = Δ支付金额 − Δ成功退款" $attrOk "闭合" "delta=$attrDeltaNet conclusion=$(if ($attrData) { $attrData.conclusion })"
$attrShopSum = 0.0
foreach ($row in @(if ($attrData) { $attrData.byShop })) { $attrShopSum += Num $row.delta }
Check $step "按店铺拆分的 Δ净销售额 合计等于总 Δ净销售额" (($null -ne $attrDeltaNet) -and (Close $attrShopSum $attrDeltaNet 0.02)) "$attrDeltaNet" "$([Math]::Round($attrShopSum, 2))"

# ---------- 3. 生成简报：计算口径、归因、建议、入库与推送 ----------
$step = "3-生成简报"
$msgBefore = [int](Sql-Scalar "SELECT COUNT(*) FROM sys_message WHERE source='insight'")
$gen = Invoke-Api Post "/api/erp-api/insight/brief/generate?date=$anchor" $null $admin
$brief = $gen.data
Check $step "生成简报成功" ((Ok $gen) -and ($null -ne $brief.data) -and (@('SUCCESS', 'FALLBACK') -contains [string]$brief.status)) "code=200 status=SUCCESS/FALLBACK" "code=$($gen.code) status=$(if ($brief) { $brief.status }) msg=$($gen.msg)"
Check $step "首次生成 generated=true" ($brief.generated -eq $true) "true" "$($brief.generated)"
Check $step "简报叙事非空" ([bool]$brief.narrative -and ([string]$brief.narrative).Length -ge 30) "len>=30" "len=$([string]$brief.narrative | ForEach-Object { $_.Length }) mode=$($brief.adviceMode) model=$($brief.model)"
$bMetrics = $brief.data.metrics
Check $step "简报核心指标与数据中台同批次指标一致（净销售额/支付/退款/订单数）" (
    ((Close $bMetrics.netSales $mAnchor.data.netSales 0.01) -and (Close $bMetrics.paidAmount $mAnchor.data.paidAmount 0.01) -and
     (Close $bMetrics.refundAmount $mAnchor.data.refundAmount 0.01) -and ([int]$bMetrics.paidOrders -eq [int]$mAnchor.data.paidOrders))
) "net=$($mAnchor.data.netSales) paid=$($mAnchor.data.paidAmount) refund=$($mAnchor.data.refundAmount) orders=$($mAnchor.data.paidOrders)" "net=$($bMetrics.netSales) paid=$($bMetrics.paidAmount) refund=$($bMetrics.refundAmount) orders=$($bMetrics.paidOrders)"
$expectedRate = if ([double]$mAnchor.data.paidAmount -gt 0) { [Math]::Round([double]$mAnchor.data.refundAmount / [double]$mAnchor.data.paidAmount, 4) } else { 0 }
Check $step "简报退款率/客单价按公式计算" ((Close $bMetrics.refundRate $expectedRate 0.0002) -and ($null -ne $bMetrics.avgOrderValue)) "refundRate=$expectedRate" "refundRate=$($bMetrics.refundRate) avg=$($bMetrics.avgOrderValue)"
$anomalyTypes = @($brief.data.anomalies | ForEach-Object { [string]$_.type })
Check $step "规则异常包含净销售额下滑与退款率偏高" (($anomalyTypes -contains 'NET_SALES_DROP') -and ($anomalyTypes -contains 'REFUND_RATE_HIGH')) "NET_SALES_DROP+REFUND_RATE_HIGH" "[$($anomalyTypes -join ',')]"
$attrTypes = @($brief.data.attributions | ForEach-Object { [string]$_.type })
Check $step "简报内嵌归因覆盖异常类型且结论非空" (($attrTypes -contains 'NET_SALES_DROP') -and (@($brief.data.attributions | Where-Object { -not $_.conclusion }).Count -eq 0)) "含 NET_SALES_DROP 且结论非空" "[$($attrTypes -join ',')]"
$shortInBrief = @($brief.data.stockRisks.shortage | Where-Object { [string]$_.skuCode -eq $shortSku }) | Select-Object -First 1
Check $step "简报库存风险包含缺货 SKU $shortSku 且建议补货量 > 0" (($null -ne $shortInBrief) -and ([int]$shortInBrief.suggestedQty -gt 0)) "suggestedQty>0" "found=$(if ($shortInBrief) { $shortInBrief.skuCode } else { '无' }) days=$(if ($shortInBrief) { $shortInBrief.daysOfStock }) suggested=$(if ($shortInBrief) { $shortInBrief.suggestedQty })"
$sugs = @($brief.data.suggestions)
$allHaveDecision = ($sugs.Count -ge 3) -and (@($sugs | Where-Object { -not $_.decisionId }).Count -eq 0)
Check $step "行动建议 >= 3 且均已入库并回填 decisionId/OPEN" $allHaveDecision ">=3 & 全部有 decisionId" "count=$($sugs.Count) ids=[$(@($sugs | ForEach-Object { $_.decisionId }) -join ',')]"
$created = [int]$brief.decisionResult.created
Check $step "decisionResult.created 等于建议条数" ($created -eq $sugs.Count) "$($sugs.Count)" "$created"
$alerts = [int]$brief.alertsPublished
$logCount = [int](Sql-Scalar "SELECT COUNT(*) FROM insight_alert_log")
$msgAfter = [int](Sql-Scalar "SELECT COUNT(*) FROM sys_message WHERE source='insight'")
Check $step "首次生成发布通知且 alert_log 落库去重键" (($alerts -ge 3) -and ($logCount -eq $alerts) -and (($msgAfter - $msgBefore) -eq $alerts)) "alerts>=3 且 log=sys_message=alerts" "alerts=$alerts log=$logCount msgDelta=$($msgAfter - $msgBefore)"
if ($outside) {
    $outsideUnread = Invoke-Api Get "/api/sys/message/unread" $null $outside
    $leak = @($outsideUnread.data | Where-Object { [string]$_.source -eq 'insight' }).Count
    Check $step "无权限账号读取通知列表不包含经营分析消息（source=insight）" ((Ok $outsideUnread) -and ($leak -eq 0)) "leak=0" "code=$($outsideUnread.code) leak=$leak"
    $adminUnread = Invoke-Api Get "/api/sys/message/unread" $null $admin
    $adminInsight = @($adminUnread.data | Where-Object { [string]$_.source -eq 'insight' }).Count
    if ($TestMessageWrites) {
        $msgId = ($adminUnread.data | Where-Object { $_.source -eq 'insight' } | Select-Object -First 1).id
        $remainingSql = "SELECT COUNT(*) FROM sys_message WHERE source='insight' AND is_read=0"
        $single = Invoke-Api Post "/api/sys/message/read/$msgId" $null $outside
        Check $step "无权限账号单条已读不会清除经营消息" ((Ok $single) -and ([int](Sql-Scalar $remainingSql) -eq $adminInsight)) "$adminInsight" "$(Sql-Scalar $remainingSql)"
        $all = Invoke-Api Post "/api/sys/message/read-all" $null $outside
        Check $step "无权限账号全部已读保留经营消息" ((Ok $all) -and ([int](Sql-Scalar $remainingSql) -eq $adminInsight)) "$adminInsight" "$(Sql-Scalar $remainingSql)"
        $allowed = Invoke-Api Post "/api/sys/message/read/$msgId" $null $admin
        Check $step "管理员可标记单条经营消息已读" ((Ok $allowed) -and ([int](Sql-Scalar $remainingSql) -eq ($adminInsight - 1))) "$($adminInsight - 1)" "$(Sql-Scalar $remainingSql)"
    }
    Check $step "管理员通知列表可见经营分析消息（source=insight）" ((Ok $adminUnread) -and ($adminInsight -ge 1)) "insight>=1" "code=$($adminUnread.code) insight=$adminInsight"
}

# 幂等：同一日期/快照重复生成
$gen2 = Invoke-Api Post "/api/erp-api/insight/brief/generate?date=$anchor" $null $admin
$briefCount = [int](Sql-Scalar "SELECT COUNT(*) FROM insight_brief WHERE brief_date='$anchor'")
$decCount = [int](Sql-Scalar "SELECT COUNT(*) FROM insight_decision WHERE created_date='$anchor'")
$log2 = [int](Sql-Scalar "SELECT COUNT(*) FROM insight_alert_log")
$msg2 = [int](Sql-Scalar "SELECT COUNT(*) FROM sys_message WHERE source='insight'")
Check $step "重复生成返回已有简报 generated=false" ((Ok $gen2) -and ($gen2.data.generated -eq $false)) "generated=false" "code=$($gen2.code) generated=$($gen2.data.generated)"
Check $step "重复生成不重复落库、不重复推送" (($briefCount -eq 1) -and ($decCount -eq $sugs.Count) -and ($log2 -eq $alerts) -and ($msg2 -eq $msgAfter)) "brief=1 decisions=$($sugs.Count) alerts=$alerts" "brief=$briefCount decisions=$decCount alerts=$log2 msg=$msg2"

# ---------- 4. 决策追踪：状态机与回看顺延 ----------
$step = "4-决策追踪"
$list = Invoke-Api Get "/api/erp-api/insight/decisions?page=1&size=50" $null $admin
$decisions = @($list.data.rows)
Check $step "决策列表返回全部建议" ((Ok $list) -and ($decisions.Count -eq $sugs.Count)) "$($sugs.Count)" "code=$($list.code) total=$($list.data.total)"
$salesDec = @($decisions | Where-Object { [string]$_.sourceType -eq 'NET_SALES_DROP' -and [string]$_.status -eq 'OPEN' }) | Select-Object -First 1
$refundDec = @($decisions | Where-Object { [string]$_.sourceType -eq 'REFUND_RATE_HIGH' -and [string]$_.status -eq 'OPEN' }) | Select-Object -First 1
$stockDec = @($decisions | Where-Object { [string]$_.sourceType -eq 'STOCK_SHORTAGE' -and [string]$_.targetKey -eq $shortSku -and [string]$_.status -eq 'OPEN' }) | Select-Object -First 1
$otherDec = @($decisions | Where-Object { $_.id -ne $salesDec.id -and $_.id -ne $refundDec.id -and $_.id -ne $stockDec.id -and [string]$_.status -eq 'OPEN' }) | Select-Object -First 1
Check $step "找到待处理的销售/退款/缺货建议" (($null -ne $salesDec) -and ($null -ne $refundDec) -and ($null -ne $stockDec)) "3 条" "sales=$($salesDec.id) refund=$($refundDec.id) stock=$(if ($stockDec) { $stockDec.id })"
$targets = @($salesDec, $refundDec, $stockDec)
$adoptedCount = 0
foreach ($d in $targets) {
    $ad = Invoke-Api Post "/api/erp-api/insight/decisions/$($d.id)/adopt" @{ note = "e2e-$run 采纳" } $admin
    if ((Ok $ad) -and ([string]$ad.data.status -eq 'ADOPTED') -and [bool]$ad.data.reviewDate -and ([string]$ad.data.effectStatus -eq 'PENDING')) { $adoptedCount++ }
    Check $step "采纳建议 #$($d.id)（$($d.sourceType)）→ ADOPTED / PENDING / reviewDate" ((Ok $ad) -and ([string]$ad.data.status -eq 'ADOPTED') -and [bool]$ad.data.reviewDate) "ADOPTED+PENDING+reviewDate" "code=$($ad.code) status=$($ad.data.status) effect=$($ad.data.effectStatus) reviewDate=$($ad.data.reviewDate)"
}
Check $step "3 条建议全部采纳成功" ($adoptedCount -eq 3) "3" "$adoptedCount"
$dupAdopt = Invoke-Api Post "/api/erp-api/insight/decisions/$($salesDec.id)/adopt" @{ note = "重复采纳" } $admin
Check $step "已采纳建议不可重复采纳" (-not (Ok $dupAdopt)) "code!=200" "code=$($dupAdopt.code) msg=$($dupAdopt.msg)"
$dupReject = Invoke-Api Post "/api/erp-api/insight/decisions/$($salesDec.id)/reject" @{ note = "采纳后拒绝" } $admin
Check $step "已采纳建议不可再拒绝" (-not (Ok $dupReject)) "code!=200" "code=$($dupReject.code) msg=$($dupReject.msg)"
if ($otherDec) {
    $rj = Invoke-Api Post "/api/erp-api/insight/decisions/$($otherDec.id)/reject" @{ note = "e2e 忽略" } $admin
    Check $step "拒绝建议 #$($otherDec.id)（$($otherDec.sourceType)）→ REJECTED 且无回看日期" ((Ok $rj) -and ([string]$rj.data.status -eq 'REJECTED') -and (-not $rj.data.reviewDate)) "REJECTED & reviewDate=null" "code=$($rj.code) status=$($rj.data.status) effect=$($rj.data.effectStatus)"
} else {
    Check $step "没有额外的 OPEN 建议可测试拒绝（跳过）" $true "skip" "无"
}
$briefAfterAdopt = Invoke-Api Get "/api/erp-api/insight/brief?date=$anchor" $null $admin
$salesSug = @($briefAfterAdopt.data.data.suggestions | Where-Object { [string]$_.sourceType -eq 'NET_SALES_DROP' }) | Select-Object -First 1
Check $step "重新读取简报回填建议决策状态 ADOPTED" ((Ok $briefAfterAdopt) -and ($salesSug -and [string]$salesSug.decisionStatus -eq 'ADOPTED')) "ADOPTED" "status=$(if ($salesSug) { $salesSug.decisionStatus })"

# 无新批次：回看应顺延
$rv1 = Invoke-Api Post "/api/erp-api/insight/decisions/review?force=true" $null $admin
$adoptedTotal = [int](Sql-Scalar "SELECT COUNT(*) FROM insight_decision WHERE status='ADOPTED'")
Check $step "无新快照时回看全部顺延 deferred（不误判效果）" ((Ok $rv1) -and ([int]$rv1.data.attempted -eq $adoptedTotal) -and ([int]$rv1.data.deferred -eq $adoptedTotal) -and ([int]$rv1.data.reviewed -eq 0)) "attempted=$adoptedTotal deferred=$adoptedTotal reviewed=0" "attempted=$($rv1.data.attempted) reviewed=$($rv1.data.reviewed) deferred=$($rv1.data.deferred)"
$pending = [int](Sql-Scalar "SELECT COUNT(*) FROM insight_decision WHERE status='ADOPTED' AND effect_status='PENDING'")
Check $step "顺延后效果仍为 PENDING" ($pending -eq $adoptedTotal) "$adoptedTotal" "$pending"

# ---------- 5. 切换恢复期快照 ----------
$step = "5-恢复期快照"
$seedScript = Join-Path $PSScriptRoot "seed-demo-analysis.ps1"
& $seedScript -BaseUrl $BaseUrl -Username $Username -Password $Password -MysqlPath $MysqlPath -MysqlHost $MysqlHost -MysqlPort $MysqlPort -MysqlUser $MysqlUser -MysqlPassword $MysqlPassword -Database $Database -Stage after -RecoverSku $shortSku | Out-Host
if ($LASTEXITCODE -ne 0 -and $null -ne $LASTEXITCODE) { Check $step "执行 seed-demo-analysis.ps1 -Stage after" $false "exit 0" "exit=$LASTEXITCODE" }
$fresh = Invoke-Api Get "/api/erp-api/data-center/metrics?from=$anchor&to=$anchor" $null $admin
$newBatch = [string]$fresh.data.batchId
Check $step "恢复期发布新快照（batch 改变）" ($newBatch -and ($newBatch -ne $baseBatch)) "!= $baseBatch" "$newBatch"
$afterReplenish = Invoke-Api Get "/api/erp-api/insight/replenishment?windowDays=7" $null $admin
$shortAfter = @($afterReplenish.data.rows | Where-Object { [string]$_.skuCode -eq $shortSku }) | Select-Object -First 1
Check $step "恢复期 SKU $shortSku 补库存后可售天数显著上升" (($null -ne $shortAfter) -and ([double]$shortAfter.daysOfStock -gt $shortDaysBefore)) "> $shortDaysBefore" "days=$(if ($shortAfter) { $shortAfter.daysOfStock }) stock=$(if ($shortAfter) { $shortAfter.availableStock }) risk=$(if ($shortAfter) { $shortAfter.riskLevel })"

# ---------- 6. 有新批次：强制回看 ----------
$step = "6-效果回看"
$rv2 = Invoke-Api Post "/api/erp-api/insight/decisions/review?force=true" $null $admin
Check $step "仅库存回看完成，销售和退款窗口未满" ((Ok $rv2) -and $rv2.data.reviewed -eq 1 -and $rv2.data.deferred -eq 2) "reviewed=1 deferred=2" "reviewed=$($rv2.data.reviewed) deferred=$($rv2.data.deferred)"
$decAfter = @((Invoke-Api Get "/api/erp-api/insight/decisions?page=1&size=50" $null $admin).data.rows)
$salesNow = @($decAfter | Where-Object { $_.id -eq $salesDec.id }) | Select-Object -First 1
$stockNow = @($decAfter | Where-Object { $_.id -eq $stockDec.id }) | Select-Object -First 1
$refundNow = @($decAfter | Where-Object { $_.id -eq $refundDec.id }) | Select-Object -First 1
Check $step "销售窗口未满不提前结算" ($salesNow.effectStatus -eq 'PENDING' -and $null -eq $salesNow.after) "PENDING" "$($salesNow.effectStatus)"
Check $step "退款窗口未满不提前结算" ($refundNow.effectStatus -eq 'PENDING' -and $null -eq $refundNow.after) "PENDING" "$($refundNow.effectStatus)"
Check $step "缺货建议回看判定 IMPROVED 且结论含「判定：改善」" (([string]$stockNow.effectStatus -eq 'IMPROVED') -and ([string]$stockNow.effectConclusion -match '判定：改善')) "IMPROVED / 判定：改善" "$($stockNow.effectStatus) | $($stockNow.effectConclusion)"
Check $step "库存回看写入最新批次" ($stockNow.after.batchId -eq $newBatch -and $null -ne $stockNow.after.availableStock) "$newBatch" "$($stockNow.after.batchId)"
$rv3 = Invoke-Api Post "/api/erp-api/insight/decisions/review?force=true" $null $admin
Check $step "重复强制回看仅顺延两条未完成建议" ((Ok $rv3) -and $rv3.data.attempted -eq 2 -and $rv3.data.deferred -eq 2 -and $rv3.data.reviewed -eq 0) "attempted=2 deferred=2" "attempted=$($rv3.data.attempted) deferred=$($rv3.data.deferred)"
if ($otherDec) {
    $rejNow = @($decAfter | Where-Object { $_.id -eq $otherDec.id }) | Select-Object -First 1
    Check $step "已拒绝的建议不参与回看（仍为 PENDING 且无 after）" (([string]$rejNow.effectStatus -eq 'PENDING') -and ($null -eq $rejNow.after)) "PENDING / after=null" "$($rejNow.effectStatus)"
}

# ---------- 汇总与落盘 ----------
$pass = @($script:results | Where-Object { $_.pass }).Count
$fail = $script:results.Count - $pass
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$outDir = Join-Path $PSScriptRoot "results"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$out = Join-Path $outDir "e2e-insight-$stamp.json"
[pscustomobject]@{
    at = (Get-Date).ToString("s"); run = $run; baseUrl = $BaseUrl; anchorDate = $anchor; baseBatch = $baseBatch; afterBatch = $newBatch
    total = $script:results.Count; passed = $pass; failed = $fail; checks = $script:results
} | ConvertTo-Json -Depth 6 | Set-Content -Encoding utf8 $out

Write-Host ""
Write-Host "===== 汇总：$pass / $($script:results.Count) 通过，$fail 失败 ====="
if ($fail -gt 0) {
    $script:results | Where-Object { -not $_.pass } | ForEach-Object { Write-Host ("  FAIL {0} | {1} | 期望={2} 实际={3}" -f $_.step, $_.check, $_.expected, $_.actual) }
}
Write-Host "结果文件：$out"
if ($fail -gt 0) { exit 1 }