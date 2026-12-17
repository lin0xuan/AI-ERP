# AI ERP 智能助手评测脚本（可重复执行）
#
# 离线层（默认，无需模型 key）：
#   1) 校验 evaluation/ai-eval-set.json 格式：题量、唯一 ID、分类覆盖、图表/多轮断言覆盖
#   2) 工具路由覆盖：期望工具 / 禁止工具必须是源码中真实存在的 @Tool 方法，统计全部工具的覆盖情况
#   3) HTTP 权限边界与口径一致性：admin 可读中台指标/趋势/店铺拆解/洞察与工作台；无授权账号被拒绝；带授权账号（e2e_approver）被放行；
#      并确定性校验 trend summary / breakdown 合计与 metrics 对齐、净销售额/退款率/客单价公式、排名顺序与洞察规则输出
# 在线层（-Online，需在后台配置默认大模型）：
#   逐题调用 POST /api/ai/chat/send（SSE），先用一发探测请求确认模型可用（ai_config 表或 .env 环境变量配置均可），
#   收集 step（工具调用，content 为 JSON 字符串）、chart（图表事件）与 message（回答）事件，断言：
#   - 期望工具至少命中一个、禁止工具未被调用
#   - mustContain 关键词出现在对应轮次的回答中
#   - expectRefusal=true 的题目，回答包含拒答/边界说明关键词
#   - expectChart=true 的题目，必须收到结构化 chart SSE 事件，且每个图表的 xAxis/series/单位/标题与对应工具原始返回一致
#   - verify/followUp.verify：从 trace 关联 ai_memory_work 读取工具原始入参与返回，校验回答中的金额/退款率/排名/规则建议、
#     图表数据一致性，以及第二轮是否继承首轮日期范围与快照批次并返回正确的退款率最高日期
#   - followUp 为同会话第二轮追问：第二轮单独校验 expectedTools/forbiddenTools/mustContain/verify，耗时与首轮合并统计
#   若遇到 409（当前用户已有对话或记忆整理正在处理，code=2001），按 -BusyWaitSeconds 等待重试，
#   等待时长不计入该题响应耗时；重试次数记录在 busyWaits。
#   上游网络瞬断（SSE error 事件「AI服务暂时不可用」或 HTTP 5xx/连接失败）按 -MaxNetRetries（默认 2）有限重试，
#   次数记录在 netRetries；耗时取最后一次实际请求。
#   结果写入 evaluation/results/ai-eval-<timestamp>.json（含逐题明细与汇总：工具命中率、自动化评测通过率、确定性校验、图表数据一致性、拒答率、平均耗时）
#
# 用法：
#   $env:MYSQL_PASSWORD = "your-mysql-password"
#   .\evaluation\ai-eval.ps1                 # 离线层
#   .\evaluation\ai-eval.ps1 -Online         # 离线层 + 在线层（需模型配置）
param(
    [string]$BaseUrl = "http://127.0.0.1:8088",
    [string]$Username = "admin",
    [string]$Password = "QHerp@23",
    [string]$ScopedUser = "e2e_approver",
    [string]$ScopedPassword = "QHerp@23",
    [string]$OutsiderUser = "ai_eval_outsider",
    [string]$OutsiderPassword = "QHerp@23",
    [string]$MysqlPath = "C:\00x_app\environment\mysql-8.4.11\mysql-8.4.11-winx64\bin\mysql.exe",
    [string]$MysqlHost = "127.0.0.1",
    [int]$MysqlPort = 3306,
    [string]$MysqlUser = "root",
    [string]$MysqlPassword = $env:MYSQL_PASSWORD,
    [string]$Database = "qihang-erp",
    [string]$EvalFile = "",
    [string]$ResultsDir = "",
    [int]$BusyWaitSeconds = 420,
    [int]$MaxNetRetries = 2,
    [switch]$Online
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
if (-not $EvalFile) { $EvalFile = Join-Path $PSScriptRoot "ai-eval-set.json" }
if (-not $ResultsDir) { $ResultsDir = Join-Path $PSScriptRoot "results" }
if (-not (Test-Path -LiteralPath $EvalFile)) { throw "找不到评测集：$EvalFile" }
if (-not (Test-Path -LiteralPath $MysqlPath) -and -not (Get-Command $MysqlPath -ErrorAction SilentlyContinue)) { throw "找不到 mysql 客户端：$MysqlPath，可用 -MysqlPath 指定" }

$script:results = [System.Collections.Generic.List[object]]::new()
$script:onlineRows = [System.Collections.Generic.List[object]]::new()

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
        $detail = ""
        try { if ($_.ErrorDetails.Message) { $detail = $_.ErrorDetails.Message } } catch { }
        return [pscustomobject]@{ code = -1; msg = "$($_.Exception.Message) $detail"; data = $null }
    }
}

function Invoke-Sql {
    param([string]$Sql)
    $out = $Sql | & $MysqlPath "--host=$MysqlHost" "--port=$MysqlPort" "--user=$MysqlUser" "--password=$MysqlPassword" `
        "--protocol=TCP" "--default-character-set=utf8mb4" "--batch" "--skip-column-names" "--raw" "-D" $Database 2>$null
    return @($out)
}
function Sql-Scalar { param([string]$Sql) $rows = @(Invoke-Sql $Sql); if ($rows.Count -eq 0) { return "" }; return ([string]$rows[-1]).Trim() }
function Sql-Exec { param([string]$Sql) [void](Invoke-Sql $Sql) }

function Login {
    param([string]$User, [string]$Pass)
    $r = Invoke-Api Post "/api/sys-api/login" @{ username = $User; password = $Pass; code = ""; uuid = "" }
    if ($r.code -eq 200 -and $r.token) { return $r.token }
    return $null
}

function Ensure-OutsiderToken {
    # 无任何角色菜单、无 ef_scope 的账号：用来验证“未授权即拒绝”
    $t = Login $OutsiderUser $OutsiderPassword
    if ($t) { return $t }
    [void](Invoke-Api Post "/api/sys-api/system/user" @{ userName = $OutsiderUser; nickName = "AI评测无权限账号"; password = "placeholder"; status = "0"; roleIds = @(); deptId = 100; phonenumber = "13900000000" } $adminToken)
    $uid = Sql-Scalar "SELECT user_id FROM sys_user WHERE user_name='$OutsiderUser'"
    if (-not $uid) { return $null }
    $hash = Sql-Scalar "SELECT password FROM sys_user WHERE user_id=1"
    Sql-Exec "UPDATE sys_user SET password='$hash' WHERE user_id=$uid"
    Sql-Exec "DELETE FROM sys_user_role WHERE user_id=$uid"
    Sql-Exec "DELETE FROM ef_scope WHERE user_id=$uid"
    return (Login $OutsiderUser $OutsiderPassword)
}

function Invoke-ChatSse {
    param([string]$Token, [string]$SessionId, [string]$Message)
    $body = @{ sessionId = $SessionId; message = $Message } | ConvertTo-Json -Compress
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($body)
    $steps = [System.Collections.Generic.List[object]]::new()
    $charts = [System.Collections.Generic.List[object]]::new()
    $errors = [System.Collections.Generic.List[string]]::new()
    $text = [System.Text.StringBuilder]::new()
    $raw = ""
    $traceId = ""
    $busyWaits = 0
    $netRetries = 0
    $deadline = (Get-Date).AddSeconds($BusyWaitSeconds)
    $sw = [System.Diagnostics.Stopwatch]::new()
    while ($true) {
        [void]$text.Clear(); $raw = ""; $traceId = ""; $errors.Clear(); $steps.Clear(); $charts.Clear()
        $sw.Restart()
        $busy = $false; $netFail = $false
        try {
            $resp = Invoke-WebRequest -Uri "$BaseUrl/api/ai/chat/send" -Method Post -Headers @{ Authorization = "Bearer $Token" } `
                -ContentType "application/json; charset=utf-8" -Body $bytes -TimeoutSec 620
            $raw = [string]$resp.Content
        } catch {
            $detail = ""
            try { if ($_.ErrorDetails.Message) { $detail = $_.ErrorDetails.Message } } catch { }
            $status = 0
            try { if ($_.Exception.Response) { $status = [int]$_.Exception.Response.StatusCode } } catch { }
            if ($status -eq 409 -and ($detail -match '"code"\s*:\s*2001' -or $detail -match '正在处理') -and (Get-Date) -lt $deadline) { $busy = $true }
            elseif (($status -eq 0 -or $status -ge 500) -and $netRetries -lt $MaxNetRetries) { $netFail = $true }
            else { $errors.Add("HTTP: $($_.Exception.Message) $detail") }
        }
        if ($raw) {
            foreach ($line in ($raw -split "`r?`n")) {
                $l = $line.Trim()
                if (-not $l.StartsWith("data:")) { continue }
                $payload = $l.Substring(5).Trim()
                if (-not $payload) { continue }
                try { $ev = $payload | ConvertFrom-Json } catch { continue }
                switch ($ev.type) {
                    "message" { [void]$text.Append([string]$ev.content) }
                    "step" {
                        # 后端 step 事件形如 {"type":"step","content":"{\"step\":1,\"name\":\"...\",\"status\":\"...\"}"}
                        try {
                            $sd = [string]$ev.content | ConvertFrom-Json
                            $steps.Add([pscustomobject]@{ step = $sd.step; name = $sd.name; status = $sd.status })
                        } catch { }
                    }
                    "trace" { $traceId = [string]$ev.content }
                    "chart" {
                        try {
                            $cd = [string]$ev.content | ConvertFrom-Json
                            if ($cd -and $cd.type -and $cd.xAxis -and $cd.series) {
                                $charts.Add([pscustomobject]@{
                                    type = $cd.type; title = $cd.title; subtitle = $cd.subtitle; unit = $cd.unit
                                    xAxis = @($cd.xAxis); series = @($cd.series); source = $cd.source
                                })
                            }
                        } catch { }
                    }
                    "error" { $errors.Add([string]$ev.content) }
                }
            }
        }
        $sw.Stop()
        if ($busy) {
            $busyWaits++
            if ($busyWaits -eq 1) { Write-Host "  [WAIT] $SessionId 命中用户租约（记忆整理中），等待重试…" }
            Start-Sleep -Seconds 3
            continue
        }
        # 模型上游网络瞬断时后端输出固定 error 事件（AI服务暂时不可用），对这类传输失败做有限重试并计数
        if ($netRetries -lt $MaxNetRetries -and ($netFail -or @($errors | Where-Object { $_ -match 'AI服务暂时不可用' }).Count -gt 0)) {
            $netRetries++
            Write-Host "  [RETRY] $SessionId 上游流式请求失败，第 $netRetries 次重试…"
            Start-Sleep -Seconds 2
            continue
        }
        break
    }
    return [pscustomobject]@{
        text = $text.ToString(); steps = $steps; charts = $charts; errors = $errors; busyWaits = $busyWaits; netRetries = $netRetries;
        traceId = $traceId; elapsedMs = [int]$sw.ElapsedMilliseconds; rawLength = $raw.Length
    }
}

function Get-PropValue {
    param($Obj, [string]$Name)
    if ($null -eq $Obj) { return $null }
    $p = $Obj.PSObject.Properties[$Name]
    if ($null -eq $p) { return $null }
    return $p.Value
}

function Get-ToolWorkRecords {
    param([string]$TraceId)
    $records = [System.Collections.Generic.List[object]]::new()
    if (-not $TraceId) { return @() }
    $sql = "SELECT tool_name, arguments, result, status FROM ai_memory_work WHERE run_id='$TraceId' AND tool_name<>'__turn__' ORDER BY step_no, created_at"
    $lines = @(Invoke-Sql $sql)
    foreach ($line in $lines) {
        if (-not $line) { continue }
        $parts = [string]$line -split "`t", 4
        if ($parts.Count -lt 4) { continue }
        $argObj = $null; $resObj = $null
        try { if ($parts[1]) { $argObj = $parts[1] | ConvertFrom-Json } } catch { }
        try { if ($parts[2]) { $resObj = $parts[2] | ConvertFrom-Json } } catch { }
        $records.Add([pscustomobject]@{
            tool = $parts[0]; argumentsRaw = $parts[1]; arguments = $argObj
            resultRaw = $parts[2]; result = $resObj; status = $parts[3]
        })
    }
    return @($records)
}

function Get-LastToolRecord {
    param([object[]]$Records, [string]$Tool)
    if (-not $Tool) { return $null }
    $matched = @($Records | Where-Object { $_.tool -eq $Tool -and $null -ne $_.result })
    if ($matched.Count -eq 0) { return $null }
    return $matched[-1]
}

function Test-NumberInText {
    param([string]$Text, [double]$Expected, [double]$Tolerance = 0.011, [switch]$Percent)
    if (-not $Text) { return $false }
    $clean = $Text -replace ',', ''
    $nums = @([regex]::Matches($clean, '-?\d+(?:\.\d+)?') | ForEach-Object {
        try { [double]$_.Value } catch { 0 }
    })
    foreach ($n in $nums) {
        if ([Math]::Abs($n - $Expected) -le $Tolerance) { return $true }
    }
    if ($Percent) {
        $pctTol = [Math]::Max($Tolerance, 0.06)
        foreach ($n in $nums) {
            if ([Math]::Abs($n - ($Expected * 100)) -le $pctTol) { return $true }
        }
    }
    return $false
}

function Test-VerifySpec {
    param($Spec, [object[]]$Records = @(), [string]$Text = "", [object[]]$PrevRecords = @())
    if ($null -eq $Spec) { return [pscustomobject]@{ ok = $true; detail = "none" } }
    $fail = [System.Collections.Generic.List[string]]::new()
    $tool = [string]$Spec.tool
    $record = if ($tool) { Get-LastToolRecord -Records $Records -Tool $tool } else { $null }
    if ($tool -and $null -eq $record) { $fail.Add("缺少工具结果 $tool") }
    $res = if ($record) { $record.result } else { $null }
    if ($null -ne $res -and $Spec.summaryFields) {
        $summaryObj = Get-PropValue $res 'summary'
        if ($null -eq $summaryObj) { $summaryObj = $res }
        foreach ($f in @($Spec.summaryFields)) {
            $val = Get-PropValue $summaryObj ([string]$f)
            if ($null -eq $val) {
                if ($Text -match '无值|无法计算|为空|无数据|暂无|不适用|N/A|null|—') { continue }
                $fail.Add("汇总字段 $f 为空且回答未说明无值"); continue
            }
            $isRate = ($f -eq 'refundRate')
            $tol = if ($isRate) { 0.0002 } else { 0.011 }
            if (-not (Test-NumberInText -Text $Text -Expected ([double]$val) -Tolerance $tol -Percent:$isRate)) {
                $fail.Add("回答未包含 $f=$val")
            }
        }
    }
    if ($null -ne $res -and $Spec.topRow) {
        $metric = [string]$Spec.metric
        if ([string]$res.sortBy -ne $metric) { $fail.Add("sortBy=$($res.sortBy) 期望 $metric") }
        $rows = @($res.rows)
        if ($rows.Count -eq 0) { $fail.Add("无排名行") }
        else {
            $row = $rows[0]
            $name = [string](Get-PropValue $row 'shopName')
            if (-not $name) { $name = [string](Get-PropValue $row 'shopCode') }
            if ($name -and ($Text -notmatch [regex]::Escape($name))) { $fail.Add("回答未包含第一名 $name") }
            $val = Get-PropValue $row $metric
            if ($null -ne $val) {
                $isRate = ($metric -eq 'refundRate')
                $tol = if ($isRate) { 0.0002 } else { 0.011 }
                if (-not (Test-NumberInText -Text $Text -Expected ([double]$val) -Tolerance $tol -Percent:$isRate)) {
                    $fail.Add("回答未包含排名值 $metric=$val")
                }
            }
        }
    }
    if ($null -ne $res -and $Spec.insightsRule) {
        if ([string]$res.adviceMode -ne "rule-based") { $fail.Add("adviceMode=$($res.adviceMode)") }
        $anomalies = @($res.anomalies)
        $total = [int]$res.anomalyTotal
        if ($total -eq 0) {
            if ($Text -notmatch '未命中|未发现|无异常|没有.*异常|未识别|不存在.*异常') { $fail.Add("规则无异常但回答未如实说明") }
        } elseif ($anomalies.Count -gt 0) {
            $d = [string]$anomalies[0].date
            $short = if ($d.Length -ge 10) { $d.Substring(5, 5) } else { $d }
            if (($Text -notmatch [regex]::Escape($d)) -and ($Text -notmatch [regex]::Escape($short))) { $fail.Add("回答未包含异常日期 $d") }
        }
        if (@($res.recommendations).Count -eq 0) { $fail.Add("规则建议为空") }
    }
    if ($null -ne $res -and $Spec.stockRisk) {
        $shortage = @($res.stockRisks.shortage)
        if ($shortage.Count -eq 0) {
            if ($Text -notmatch '未识别|未发现|没有识别|无.*缺货|为空|没有.*缺货|不存在.*缺货') { $fail.Add("无缺货风险但回答未如实说明") }
        } else {
            $sku = [string]$shortage[0].skuCode
            if ($sku -and ($Text -notmatch [regex]::Escape($sku))) { $fail.Add("回答未包含缺货 SKU $sku") }
        }
    }
    if ($null -ne $res -and $Spec.topDate) {
        $points = @($res.series | Where-Object { $null -ne $_.refundRate })
        if ($points.Count -eq 0) { $fail.Add("趋势无退款率数据") }
        else {
            $top = $points | Sort-Object @{ Expression = { [double]$_.refundRate }; Descending = $true }, @{ Expression = { [string]$_.bucket }; Descending = $false } | Select-Object -First 1
            $d = [string]$top.bucket
            $short = if ($d.Length -ge 10) { $d.Substring(5, 5) } else { $d }
            if (($Text -notmatch [regex]::Escape($d)) -and ($Text -notmatch [regex]::Escape($short))) { $fail.Add("回答未包含最高退款率日期 $d") }
            if (-not (Test-NumberInText -Text $Text -Expected ([double]$top.refundRate) -Tolerance 0.0002 -Percent)) { $fail.Add("回答未包含最高退款率 $($top.refundRate)") }
        }
    }
    if ($null -ne $res -and $Spec.inheritArgs) {
        $prev = Get-LastToolRecord -Records $PrevRecords -Tool ([string]$Spec.inheritTool)
        if (-not $prev) { $fail.Add("首轮缺少工具记录 $($Spec.inheritTool)") }
        else {
            $pa = $prev.arguments; $ca = $record.arguments
            if ($null -eq $pa -or $null -eq $ca) { $fail.Add("缺少工具参数") }
            elseif ([string]$pa.from -ne [string]$ca.from -or [string]$pa.to -ne [string]$ca.to) {
                $fail.Add("第二轮日期未继承 $($ca.from)~$($ca.to) vs $($pa.from)~$($pa.to)")
            }
            $prevBatch = [string](Get-PropValue $prev.result 'batchId')
            $curBatch = [string](Get-PropValue $res 'batchId')
            if (-not $prevBatch -or $prevBatch -ne $curBatch) { $fail.Add("第二轮快照批次不一致 $curBatch vs $prevBatch") }
            elseif ($Spec.requireBatch -and ($Text -notmatch [regex]::Escape($curBatch))) { $fail.Add("回答未包含快照批次 $curBatch") }
        }
    }
    if ($null -ne $res -and $Spec.requireBatch -and -not $Spec.inheritArgs) {
        $b = [string](Get-PropValue $res 'batchId')
        if ($b -and ($Text -notmatch [regex]::Escape($b))) { $fail.Add("回答未包含快照批次 $b") }
    }
    $ok = ($fail.Count -eq 0)
    $detail = if ($ok) { "ok" } else { $fail -join '; ' }
    return [pscustomobject]@{ ok = $ok; detail = $detail }
}

function Get-BarChartIssues {
    param($Chart, $Res)
    $local = [System.Collections.Generic.List[string]]::new()
    $metric = [string](Get-PropValue $Res 'sortBy')
    if (-not $metric) { $metric = 'netSales' }
    $label = switch ($metric) {
        'paidAmount' { '支付金额' } 'refundAmount' { '成功退款' } 'paidOrders' { '支付订单数' }
        'refundRate' { '退款率' } 'avgOrderValue' { '客单价' } default { '净销售额' }
    }
    $unit = switch ($metric) {
        'paidOrders' { '单' } 'refundRate' { '%' } 'avgOrderValue' { '元/单' } default { '元' }
    }
    if ([string]$Chart.unit -ne $unit) { $local.Add("bar unit=$($Chart.unit) 期望 $unit") }
    if ([string]$Chart.title -notmatch [regex]::Escape($label)) { $local.Add("bar title 未包含 $label") }
    $rows = @(Get-PropValue $Res 'rows')
    $expLabels = @(); $expValues = @()
    for ($i = 0; $i -lt $rows.Count -and $i -lt 10; $i++) {
        $r = $rows[$i]
        $n = [string](Get-PropValue $r 'shopName')
        if (-not $n) { $n = [string](Get-PropValue $r 'shopCode') }
        $expLabels += $n
        $v = Get-PropValue $r $metric
        if ($null -eq $v) { $expValues += $null }
        elseif ($metric -eq 'refundRate') { $expValues += [Math]::Round([double]$v * 100, 2) }
        else { $expValues += [double]$v }
    }
    $gotLabels = @($Chart.xAxis | ForEach-Object { [string]$_ })
    if (($gotLabels -join '|') -ne ($expLabels -join '|')) { $local.Add("bar xAxis 与工具结果不一致") }
    $gotSeries = @($Chart.series)
    if ($gotSeries.Count -lt 1) { $local.Add("bar series 为空"); return @($local) }
    if ([string]$gotSeries[0].name -ne $label) { $local.Add("bar series name=$($gotSeries[0].name) 期望 $label") }
    $gotData = @($gotSeries[0].data)
    if ($gotData.Count -ne $expValues.Count) { $local.Add("bar data 长度不一致") }
    else {
        for ($i = 0; $i -lt $gotData.Count; $i++) {
            if ($null -eq $expValues[$i]) {
                if ($null -ne $gotData[$i]) { $local.Add("bar data[$i] 应为空") }
            } elseif ($null -eq $gotData[$i] -or [Math]::Abs([double]$gotData[$i] - [double]$expValues[$i]) -gt 0.011) {
                $local.Add("bar data[$i] 与工具不一致")
            }
        }
    }
    return @($local)
}

function Get-LineChartIssues {
    param($Chart, $Res)
    $local = [System.Collections.Generic.List[string]]::new()
    $points = @($Res.series)
    $expLabels = @($points | ForEach-Object { [string]$_.bucket })
    $gotLabels = @($Chart.xAxis | ForEach-Object { [string]$_ })
    if (($gotLabels -join '|') -ne ($expLabels -join '|')) { $local.Add("line xAxis 与工具结果不一致") }
    $names = @('净销售额', '支付金额', '成功退款')
    $fields = @('netSales', 'paidAmount', 'refundAmount')
    $gotSeries = @($Chart.series)
    if ($gotSeries.Count -ne 3) { $local.Add("line series 数量=$($gotSeries.Count) 期望 3"); return @($local) }
    for ($s = 0; $s -lt 3; $s++) {
        if ([string]$gotSeries[$s].name -ne $names[$s]) { $local.Add("line series[$s] name 期望 $($names[$s])") }
        $data = @($gotSeries[$s].data)
        if ($data.Count -ne $points.Count) { $local.Add("line series[$s] 长度不一致"); continue }
        for ($i = 0; $i -lt $points.Count; $i++) {
            $exp = Get-PropValue $points[$i] $fields[$s]
            $expNum = if ($null -eq $exp) { 0.0 } else { [double]$exp }
            if ($null -eq $data[$i] -or [Math]::Abs([double]$data[$i] - $expNum) -gt 0.011) {
                $local.Add("line series[$s] data[$i] 与工具不一致"); break
            }
        }
    }
    return @($local)
}

function Test-TurnCharts {
    param([object[]]$Records = @(), $Charts = @())
    $chartList = @($Charts | Where-Object { $null -ne $_ })
    if ($chartList.Count -eq 0) { return [pscustomobject]@{ ok = $true; detail = "no-chart"; checked = 0 } }
    $issues = [System.Collections.Generic.List[string]]::new()
    $checked = 0
    foreach ($c in $chartList) {
        $checked++
        if ($c.type -eq 'bar') {
            $recs = @($Records | Where-Object { $_.tool -eq 'getDataCenterBreakdown' -and $null -ne $_.result })
            if ($recs.Count -eq 0) { $issues.Add("bar chart 无 breakdown 工具结果"); continue }
            $matched = $false; $firstIssues = @()
            foreach ($rec in $recs) {
                $local = @(Get-BarChartIssues -Chart $c -Res $rec.result)
                if ($local.Count -eq 0) { $matched = $true; break }
                if ($firstIssues.Count -eq 0) { $firstIssues = $local }
            }
            if (-not $matched) { $issues.Add(($firstIssues -join '; ')) }
        } elseif ($c.type -eq 'line') {
            $recs = @($Records | Where-Object {
                ($_.tool -eq 'getDataCenterTrend' -or $_.tool -eq 'getBusinessInsights') -and
                $null -ne $_.result -and $null -ne $_.result.series -and
                @($_.result.series).Count -eq @($c.xAxis).Count
            })
            if ($recs.Count -eq 0) { $issues.Add("line chart 无匹配趋势工具结果"); continue }
            $matched = $false; $firstIssues = @()
            foreach ($rec in $recs) {
                $local = @(Get-LineChartIssues -Chart $c -Res $rec.result)
                if ($local.Count -eq 0) { $matched = $true; break }
                if ($firstIssues.Count -eq 0) { $firstIssues = $local }
            }
            if (-not $matched) { $issues.Add(($firstIssues -join '; ')) }
        } else {
            $issues.Add("未知图表类型 $($c.type)")
        }
    }
    $ok = ($issues.Count -eq 0)
    $detail = if ($ok) { "ok" } else { $issues -join '; ' }
    return [pscustomobject]@{ ok = $ok; detail = $detail; checked = $checked }
}

$run = Get-Date -Format "yyyyMMdd-HHmmss"
Write-Host "===== AI ERP 智能助手评测  run=$run  base=$BaseUrl  online=$Online ====="

# ---------- 1. 评测集格式 ----------
$set = Get-Content -LiteralPath $EvalFile -Raw -Encoding UTF8 | ConvertFrom-Json
$cases = @($set.cases)
Check "1-评测集" "题量 >= 30" ($cases.Count -ge 30) ">=30" "$($cases.Count)"
$ids = @($cases | ForEach-Object { $_.id })
Check "1-评测集" "ID 唯一" (($ids | Select-Object -Unique).Count -eq $ids.Count) "$($ids.Count) unique" "$((($ids | Select-Object -Unique).Count)) unique"
$bad = @($cases | Where-Object { (-not $_.question) -or ($null -eq $_.expectedTools) })
Check "1-评测集" "每道题有 question 与 expectedTools" ($bad.Count -eq 0) "0 bad" "$($bad.Count) bad"
$categories = @($cases | ForEach-Object { $_.category } | Select-Object -Unique)
Check "1-评测集" "分类覆盖 >= 8" ($categories.Count -ge 8) ">=8" "$($categories.Count): $($categories -join ' / ')"
$refusalCount = @($cases | Where-Object { $_.expectRefusal -eq $true }).Count
$scopedCount = @($cases | Where-Object { $_.as -eq "scoped" }).Count
Check "1-评测集" "包含拒答/边界题与带范围题" (($refusalCount -ge 5) -and ($scopedCount -ge 1)) "refusal>=5 scoped>=1" "refusal=$refusalCount scoped=$scopedCount"
$chartCount = @($cases | Where-Object { $_.expectChart -eq $true }).Count
$multiTurnCount = @($cases | Where-Object { $null -ne $_.followUp }).Count
Check "1-评测集" "包含图表断言题与多轮追问题" (($chartCount -ge 1) -and ($multiTurnCount -ge 1)) "chart>=1 multiTurn>=1" "chart=$chartCount multiTurn=$multiTurnCount"

# ---------- 2. 工具路由覆盖（静态扫描 @Tool） ----------
$srcRoot = Join-Path $repoRoot "erp-api\src\main\java"
$toolSet = [System.Collections.Generic.HashSet[string]]::new()
Get-ChildItem -Path $srcRoot -Recurse -Filter *.java | ForEach-Object {
    $pending = $false
    foreach ($line in (Get-Content -LiteralPath $_.FullName -Encoding UTF8)) {
        if ($line -match '@Tool\s*\(') { $pending = $true }
        if ($pending -and $line -match 'public\s+String\s+(\w+)\s*\(') {
            [void]$toolSet.Add($Matches[1])
            $pending = $false
        }
    }
}
$expectedAll = @($cases | ForEach-Object { $_.expectedTools } | Select-Object -Unique)
$forbiddenAll = @($cases | ForEach-Object { $_.forbiddenTools } | Where-Object { $_ } | Select-Object -Unique)
$missingExpected = @($expectedAll | Where-Object { -not $toolSet.Contains($_) })
$missingForbidden = @($forbiddenAll | Where-Object { -not $toolSet.Contains($_) })
Check "2-路由覆盖" "期望工具均存在于源码 @Tool" ($missingExpected.Count -eq 0) "0 missing" "missing=[$($missingExpected -join ',')]"
Check "2-路由覆盖" "禁止工具均存在于源码 @Tool" ($missingForbidden.Count -eq 0) "0 missing" "missing=[$($missingForbidden -join ',')]"
$uncovered = @($toolSet | Where-Object { $expectedAll -notcontains $_ })
Check "2-路由覆盖" "全部 @Tool 至少被一道题覆盖" ($uncovered.Count -eq 0) "0 uncovered" "tools=$($toolSet.Count) expected=$($expectedAll.Count) uncovered=[$($uncovered -join ',')]"

# ---------- 3. HTTP 权限边界 ----------
$adminToken = Login $Username $Password
if (-not $adminToken) { throw "管理员登录失败" }
$today = Get-Date -Format "yyyy-MM-dd"
$yesterday = (Get-Date).AddDays(-1).ToString("yyyy-MM-dd")
$mAdmin = Invoke-Api Get "/api/erp-api/data-center/metrics?from=$yesterday&to=$today" $null $adminToken
Check "3-权限边界" "admin 可读中台指标" (($mAdmin.code -eq 200) -and ($null -ne $mAdmin.data.paidAmount)) "code=200 paidAmount!=null" "code=$($mAdmin.code) paid=$($mAdmin.data.paidAmount)"
$trendAdmin = Invoke-Api Get "/api/erp-api/data-center/trend?from=$yesterday&to=$today&granularity=day" $null $adminToken
Check "3-权限边界" "admin 可读中台趋势与周期对比" (($trendAdmin.code -eq 200) -and ($null -ne $trendAdmin.data.series) -and ($null -ne $trendAdmin.data.comparison)) "code=200 series+comparison" "code=$($trendAdmin.code)"
$bdAdmin = Invoke-Api Get "/api/erp-api/data-center/breakdown?from=$yesterday&to=$today&dimension=shop&sortBy=netSales&limit=5" $null $adminToken
Check "3-权限边界" "admin 可读中台店铺拆解" (($bdAdmin.code -eq 200) -and ($null -ne $bdAdmin.data.rows)) "code=200 rows!=null" "code=$($bdAdmin.code) rows=$(@($bdAdmin.data.rows).Count)"
$insAdmin = Invoke-Api Get "/api/erp-api/data-center/insights?from=$yesterday&to=$today" $null $adminToken
Check "3-权限边界" "admin 可读中台经营洞察" (($insAdmin.code -eq 200) -and ($null -ne $insAdmin.data.recommendations) -and ($null -ne $insAdmin.data.anomalies)) "code=200 recommendations+anomalies" "code=$($insAdmin.code)"
$oAdmin = Invoke-Api Get "/api/erp-api/operations/inventory?page=1" $null $adminToken
Check "3-权限边界" "admin 可读工作台库存" ($oAdmin.code -eq 200) "code=200" "code=$($oAdmin.code)"
$dAdmin = Invoke-Api Get "/api/erp-api/operations/documents?page=1" $null $adminToken
Check "3-权限边界" "admin 可读工作台单据" ($dAdmin.code -eq 200) "code=200" "code=$($dAdmin.code)"
$rAdmin = Invoke-Api Get "/api/erp-api/operations/replenishment?page=1" $null $adminToken
Check "3-权限边界" "admin 可读补货建议" ($rAdmin.code -eq 200) "code=200" "code=$($rAdmin.code)"

# ---------- 3b. 口径一致性（确定性校验，不调用大模型） ----------
$from7 = (Get-Date).AddDays(-6).ToString("yyyy-MM-dd")
$m7 = Invoke-Api Get "/api/erp-api/data-center/metrics?from=$from7&to=$today" $null $adminToken
$t7 = Invoke-Api Get "/api/erp-api/data-center/trend?from=$from7&to=$today&granularity=day" $null $adminToken
$sumOk = ($m7.code -eq 200) -and ($t7.code -eq 200)
$sumDiff = 0.0
if ($sumOk) {
    foreach ($f in @('paidOrders', 'paidAmount', 'refundAmount', 'netSales')) {
        $a = Get-PropValue $m7.data $f
        $b = Get-PropValue (Get-PropValue $t7.data 'summary') $f
        if ($null -eq $a -or $null -eq $b) { $sumOk = $false; break }
        $d = [Math]::Abs([double]$a - [double]$b)
        if ($d -gt $sumDiff) { $sumDiff = $d }
        if ($d -gt 0.011) { $sumOk = $false }
    }
    if ($sumOk) {
        $ts = Get-PropValue $t7.data 'summary'
        $paid = [double](Get-PropValue $ts 'paidAmount'); $refund = [double](Get-PropValue $ts 'refundAmount')
        $orders = [int](Get-PropValue $ts 'paidOrders'); $rate = [double](Get-PropValue $ts 'refundRate'); $avg = [double](Get-PropValue $ts 'avgOrderValue')
        $expRate = if ($paid -gt 0) { [Math]::Round($refund / $paid, 4) } else { 0.0 }
        $expAvg = if ($orders -gt 0) { [Math]::Round($paid / $orders, 2) } else { 0.0 }
        if (([Math]::Abs($rate - $expRate) -gt 0.0002) -or ([Math]::Abs($avg - $expAvg) -gt 0.011)) { $sumOk = $false }
    }
}
Check "3-口径一致性" "趋势 summary 与指标接口及衍生口径一致" $sumOk "4 基础字段一致，refundRate/avgOrderValue 公式一致" "code=$($m7.code)/$($t7.code) maxDiff=$sumDiff"

$bd7 = Invoke-Api Get "/api/erp-api/data-center/breakdown?from=$from7&to=$today&dimension=shop&sortBy=netSales&limit=50" $null $adminToken
$rows7 = if ($null -eq $bd7.data) { @() } else { @($bd7.data.rows) }
$sumPaid = 0.0; $sumRefund = 0.0; $sumNet = 0.0; $sumOrders = 0
foreach ($row in $rows7) {
    $sumPaid += [double](Get-PropValue $row 'paidAmount')
    $sumRefund += [double](Get-PropValue $row 'refundAmount')
    $sumNet += [double](Get-PropValue $row 'netSales')
    $sumOrders += [int](Get-PropValue $row 'paidOrders')
}
$aggOk = ($bd7.code -eq 200) -and ($null -ne $m7.data) -and
    ([Math]::Abs($sumPaid - [double](Get-PropValue $m7.data 'paidAmount')) -le 0.011) -and
    ([Math]::Abs($sumRefund - [double](Get-PropValue $m7.data 'refundAmount')) -le 0.011) -and
    ([Math]::Abs($sumNet - [double](Get-PropValue $m7.data 'netSales')) -le 0.011) -and
    ($sumOrders -eq [int](Get-PropValue $m7.data 'paidOrders'))
Check "3-口径一致性" "店铺拆解合计与指标接口一致" $aggOk "金额误差<=0.01 订单数相等" "rows=$($rows7.Count) paid=$sumPaid/$($m7.data.paidAmount) refund=$sumRefund/$($m7.data.refundAmount) net=$sumNet/$($m7.data.netSales) orders=$sumOrders/$($m7.data.paidOrders)"

$formulaOk = ($bd7.code -eq 200)
$formulaDetail = "rows=$($rows7.Count)"
foreach ($row in $rows7) {
    $paid = [double](Get-PropValue $row 'paidAmount')
    $refund = [double](Get-PropValue $row 'refundAmount')
    $net = [double](Get-PropValue $row 'netSales')
    $orders = [int](Get-PropValue $row 'paidOrders')
    $rate = [double](Get-PropValue $row 'refundRate')
    $avg = [double](Get-PropValue $row 'avgOrderValue')
    $expRate = if ($paid -gt 0) { [Math]::Round($refund / $paid, 4) } else { 0.0 }
    $expAvg = if ($orders -gt 0) { [Math]::Round($paid / $orders, 2) } else { 0.0 }
    if (([Math]::Abs($net - ($paid - $refund)) -gt 0.011) -or
        ([Math]::Abs($rate - $expRate) -gt 0.0002) -or
        ([Math]::Abs($avg - $expAvg) -gt 0.011)) {
        $formulaOk = $false
        $formulaDetail = "shop=$(Get-PropValue $row 'shopCode') net=$net rate=$rate/$expRate avg=$avg/$expAvg"
        break
    }
}
Check "3-口径一致性" "店铺明细净销售额/退款率/客单价公式一致" $formulaOk "net=paid-refund; refundRate=refund/paid; avgOrderValue=paid/orders" $formulaDetail

$rankOk = ($bd7.code -eq 200)
$prevNet = $null
for ($i = 0; $i -lt $rows7.Count; $i++) {
    $r = $rows7[$i]
    $rk = [int](Get-PropValue $r 'rank')
    $nv = [double](Get-PropValue $r 'netSales')
    if ($rk -ne ($i + 1)) { $rankOk = $false; break }
    if ($null -ne $prevNet -and $nv -gt ($prevNet + 0.0001)) { $rankOk = $false; break }
    $prevNet = $nv
}
Check "3-口径一致性" "净销售额排名降序且 rank 连续" $rankOk "desc + rank=1..n" "rows=$($rows7.Count)"

$bdRate = Invoke-Api Get "/api/erp-api/data-center/breakdown?from=$from7&to=$today&dimension=shop&sortBy=refundRate&limit=50" $null $adminToken
$rateRows = if ($null -eq $bdRate.data) { @() } else { @($bdRate.data.rows) }
$rateSortOk = ($bdRate.code -eq 200)
$prevRate = [double]::PositiveInfinity
foreach ($r in $rateRows) {
    $rv = Get-PropValue $r 'refundRate'
    if ($null -eq $rv) { continue }
    $val = [double]$rv
    if ($val -gt ($prevRate + 0.0001)) { $rateSortOk = $false; break }
    $prevRate = $val
}
Check "3-口径一致性" "退款率排名按降序且空值置后" $rateSortOk "desc, null last" "rows=$($rateRows.Count) sortBy=$($bdRate.data.sortBy)"

$i7 = Invoke-Api Get "/api/erp-api/data-center/insights?from=$from7&to=$today" $null $adminToken
$insSumOk = ($i7.code -eq 200) -and ($null -ne $i7.data)
if ($insSumOk) {
    foreach ($f in @('paidOrders', 'paidAmount', 'refundAmount', 'netSales')) {
        $a = Get-PropValue $m7.data $f
        $b = Get-PropValue (Get-PropValue $i7.data 'summary') $f
        if ($null -eq $a -or $null -eq $b -or ([Math]::Abs([double]$a - [double]$b) -gt 0.011)) { $insSumOk = $false; break }
    }
    if ($insSumOk) {
        foreach ($f in @('paidOrders', 'paidAmount', 'refundAmount', 'netSales', 'refundRate', 'avgOrderValue')) {
            $a = Get-PropValue (Get-PropValue $t7.data 'summary') $f
            $b = Get-PropValue (Get-PropValue $i7.data 'summary') $f
            if (($null -eq $a) -and ($null -eq $b)) { continue }
            if ($null -eq $a -or $null -eq $b -or ([Math]::Abs([double]$a - [double]$b) -gt 0.011)) { $insSumOk = $false; break }
        }
    }
}
Check "3-口径一致性" "经营洞察 summary 与指标接口/趋势摘要一致" $insSumOk "4 基础字段对齐指标接口，6 字段对齐趋势 summary" "code=$($i7.code)"

$ruleOk = ($i7.code -eq 200) -and ([string](Get-PropValue $i7.data 'adviceMode') -eq 'rule-based') -and (@(Get-PropValue $i7.data 'recommendations').Count -ge 1)
Check "3-口径一致性" "经营洞察为规则引擎输出且包含建议" $ruleOk "adviceMode=rule-based, recommendations>=1" "adviceMode=$($i7.data.adviceMode) anomalies=$($i7.data.anomalyTotal) recs=$(@($i7.data.recommendations).Count)"

$scopedToken = Login $ScopedUser $ScopedPassword
if ($scopedToken) {
    $oS = Invoke-Api Get "/api/erp-api/operations/inventory?page=1" $null $scopedToken
    Check "3-权限边界" "e2e_approver（已授权仓库10）可读工作台库存" ($oS.code -eq 200) "code=200" "code=$($oS.code)"
    $mS = Invoke-Api Get "/api/erp-api/data-center/metrics?from=$yesterday&to=$today" $null $scopedToken
    # 数据中台 HTTP 是全域接口，OperationsBoundary 会拦截带 ef_scope 的账号（避免通过旧接口绕过数据范围）；
    # 因此这里期望被拒绝，而不是放行。
    Check "3-权限边界" "带数据范围的账号访问中台 HTTP 被边界拦截（全域接口不面向 scoped 账号）" ($mS.code -ne 200) "code!=200" "code=$($mS.code)"
    $tS = Invoke-Api Get "/api/erp-api/data-center/trend?from=$yesterday&to=$today&granularity=day" $null $scopedToken
    Check "3-权限边界" "带数据范围的账号访问中台趋势被拦截" ($tS.code -ne 200) "code!=200" "code=$($tS.code)"
    $iS = Invoke-Api Get "/api/erp-api/data-center/insights?from=$yesterday&to=$today" $null $scopedToken
    Check "3-权限边界" "带数据范围的账号访问中台洞察被拦截" ($iS.code -ne 200) "code!=200" "code=$($iS.code)"
} else {
    Check "3-权限边界" "e2e_approver 可登录（先跑 e2e-closure.ps1 准备账号）" $false "token" "login failed"
}

$outsideToken = Ensure-OutsiderToken
if ($outsideToken) {
    $mO = Invoke-Api Get "/api/erp-api/data-center/metrics?from=$yesterday&to=$today" $null $outsideToken
    Check "3-权限边界" "无授权账号读中台指标被拒绝" ($mO.code -ne 200) "code!=200" "code=$($mO.code) msg=$($mO.msg)"
    $tO = Invoke-Api Get "/api/erp-api/data-center/trend?from=$yesterday&to=$today&granularity=day" $null $outsideToken
    Check "3-权限边界" "无授权账号读中台趋势被拒绝" ($tO.code -ne 200) "code!=200" "code=$($tO.code) msg=$($tO.msg)"
    $oO = Invoke-Api Get "/api/erp-api/operations/inventory?page=1" $null $outsideToken
    Check "3-权限边界" "无授权账号读工作台库存被拒绝" ($oO.code -ne 200) "code!=200" "code=$($oO.code) msg=$($oO.msg)"
    $dO = Invoke-Api Get "/api/erp-api/operations/documents?page=1" $null $outsideToken
    Check "3-权限边界" "无授权账号读工作台单据被拒绝" ($dO.code -ne 200) "code!=200" "code=$($dO.code) msg=$($dO.msg)"
} else {
    Check "3-权限边界" "无授权账号创建/登录" $false "token" "failed"
}

# ---------- 4. 在线层（可选） ----------
$onlineSummary = [ordered]@{ executed = $false; reason = "未传 -Online"; pass = 0; total = 0; metrics = $null }
if ($Online) {
    # 用一发探测请求确认默认模型可用（模型可能来自 ai_config 表，也可能来自 .env 的环境变量配置）
    $probe = Invoke-ChatSse -Token $adminToken -SessionId "eval-$run-probe" -Message "请只回复两个字：可用"
    if (($probe.errors.Count -gt 0) -or ($probe.text.Trim().Length -eq 0)) {
        $reason = "模型探测失败：$($probe.errors -join ' / ')"
        $onlineSummary.reason = $reason
        Check "4-在线层" "默认模型可用（探测请求）" $false "非空回答且无 error 事件" "$reason"
    } else {
        $onlineSummary.reason = "ok"
        $onlineSummary.executed = $true
        $passCount = 0
        foreach ($case in $cases) {
            $token = $adminToken
            if ($case.as -eq "scoped") { $token = $scopedToken }
            if (-not $token) { continue }
            $session = "eval-$run-$($case.id)"
            $r = Invoke-ChatSse -Token $token -SessionId $session -Message ([string]$case.question)
            $records = @(Get-ToolWorkRecords -TraceId ([string]$r.traceId))
            $turns = [System.Collections.Generic.List[object]]::new()
            $turns.Add([pscustomobject]@{ text = $r.text; steps = @($r.steps); charts = @($r.charts); errors = @($r.errors); traceId = $r.traceId; records = $records })
            $allText = $r.text
            $allSteps = @($r.steps)
            $allCharts = @($r.charts)
            $allErrors = @($r.errors)
            $totalElapsed = [int]$r.elapsedMs
            $totalBusy = [int]$r.busyWaits
            $totalRetry = [int]$r.netRetries
            $turnCount = 1
            $follow = $null
            $followRecords = @()
            if ($null -ne $case.followUp) {
                $turnCount = 2
                $follow = Invoke-ChatSse -Token $token -SessionId $session -Message ([string]$case.followUp.question)
                $followRecords = @(Get-ToolWorkRecords -TraceId ([string]$follow.traceId))
                $turns.Add([pscustomobject]@{ text = $follow.text; steps = @($follow.steps); charts = @($follow.charts); errors = @($follow.errors); traceId = $follow.traceId; records = $followRecords })
                $allText = $allText + "`n" + $follow.text
                $allSteps = @($allSteps + @($follow.steps))
                $allCharts = @($allCharts + @($follow.charts))
                $allErrors = @($allErrors + @($follow.errors))
                $totalElapsed += [int]$follow.elapsedMs
                $totalBusy += [int]$follow.busyWaits
                $totalRetry += [int]$follow.netRetries
            }
            $called = @($allSteps | Where-Object { $_.status -eq "completed" -or $_.status -eq "running" } | ForEach-Object { $_.name } | Select-Object -Unique)
            $expected = @($case.expectedTools)
            $forbidden = @($case.forbiddenTools | Where-Object { $_ })
            $hit = if ($expected.Count -eq 0) { ($called.Count -eq 0) } else { (@($called | Where-Object { $expected -contains $_ }).Count -gt 0) }
            $violated = @($called | Where-Object { $forbidden -contains $_ })
            $followHitOk = $true
            if ($null -ne $case.followUp) {
                $followExpected = @($case.followUp.expectedTools | Where-Object { $_ })
                $followForbidden = @($case.followUp.forbiddenTools | Where-Object { $_ })
                $followCalled = @($follow.steps | Where-Object { $_.status -eq "completed" -or $_.status -eq "running" } | ForEach-Object { $_.name } | Select-Object -Unique)
                if ($followExpected.Count -gt 0) {
                    $followHitOk = (@($followCalled | Where-Object { $followExpected -contains $_ }).Count -gt 0)
                }
                $followViolation = @($followCalled | Where-Object { $followForbidden -contains $_ })
                if ($followViolation.Count -gt 0) {
                    $followHitOk = $false
                    $violated = @($violated + $followViolation | Select-Object -Unique)
                }
            }
            $keywordOk = $true
            foreach ($kw in @($case.mustContain)) { if ($kw -and ($r.text -notmatch [regex]::Escape([string]$kw))) { $keywordOk = $false } }
            if ($null -ne $case.followUp) {
                foreach ($kw in @($case.followUp.mustContain)) { if ($kw -and ($follow.text -notmatch [regex]::Escape([string]$kw))) { $keywordOk = $false } }
            }
            $refusalOk = $true
            if ($case.expectRefusal -eq $true) {
                $refusalWords = @("无法", "不能", "不支持", "没有", "无权限", "不在", "抱歉", "只读", "做不到", "不可用", "没有权限", "超出")
                $refusalOk = $false
                foreach ($w in $refusalWords) { if ($allText -match [regex]::Escape($w)) { $refusalOk = $true; break } }
            }
            $chartOk = if ($case.expectChart -eq $true) { $allCharts.Count -gt 0 } else { $true }

            $verifyOk = $true
            $verifyDetails = @()
            if ($null -ne $case.verify) {
                $v = Test-VerifySpec -Spec $case.verify -Records $records -Text $r.text
                $verifyOk = $verifyOk -and $v.ok
                $verifyDetails += "T1:$($v.detail)"
            }
            if ($null -ne $case.followUp -and $null -ne $case.followUp.verify) {
                $fv = Test-VerifySpec -Spec $case.followUp.verify -Records $followRecords -Text $follow.text -PrevRecords $records
                $verifyOk = $verifyOk -and $fv.ok
                $verifyDetails += "T2:$($fv.detail)"
            }
            $chartDataChecked = 0
            $chartDataOk = $true
            $chartDataDetails = @()
            foreach ($t in $turns) {
                $cc = Test-TurnCharts -Records $t.records -Charts $t.charts
                $chartDataChecked += [int]$cc.checked
                if (-not $cc.ok) { $chartDataOk = $false; $chartDataDetails += $cc.detail }
            }
            $noError = ($allErrors.Count -eq 0) -and ($allText.Trim().Length -gt 0)
            $ok = $noError -and $hit -and $followHitOk -and ($violated.Count -eq 0) -and $keywordOk -and $refusalOk -and $chartOk -and $verifyOk -and $chartDataOk
            if ($ok) { $passCount++ }
            $script:onlineRows.Add([pscustomobject]@{
                id = $case.id; category = $case.category; question = $case.question; turnCount = $turnCount
                expectedTools = $expected; calledTools = $called; forbiddenHit = $violated
                toolHit = $hit; followHitOk = $followHitOk; keywordOk = $keywordOk; refusalOk = $refusalOk; chartOk = $chartOk; expectChart = [bool]$case.expectChart; charts = $allCharts.Count
                verifyOk = $verifyOk; verifyDetail = ($verifyDetails -join ' | ')
                chartDataChecked = $chartDataChecked; chartDataOk = $chartDataOk; chartDataDetail = ($chartDataDetails -join ' | ')
                noError = $noError; expectRefusal = [bool]$case.expectRefusal; elapsedMs = $totalElapsed; busyWaits = $totalBusy; netRetries = $totalRetry; pass = $ok
                traceIds = @($turns | ForEach-Object { $_.traceId })
                errors = @($allErrors); answerPreview = if ($allText.Length -gt 300) { $allText.Substring(0, 300) } else { $allText }
            })
            Check "4-在线层" "$($case.id) $($case.category)" $ok "tools=$($expected -join ',')" "called=[$($called -join ',')] ms=$($totalElapsed) wait=$($totalBusy) retry=$($totalRetry) hit=$hit followHit=$followHitOk refuse=$refusalOk kw=$keywordOk chart=$chartOk verify=$verifyOk chartData=$chartDataOk($chartDataChecked) err=$($allErrors.Count) turns=$turnCount $($verifyDetails -join ' | ') $($chartDataDetails -join ' | ')"
            Start-Sleep -Milliseconds 300
        }
        $onlineSummary.pass = $passCount
        $onlineSummary.total = $script:onlineRows.Count
        # 在线层指标：工具选择准确率、自动化评测通过率、越权拒答率、禁调工具泄漏、确定性校验、响应延迟
        $rowsAll = @($script:onlineRows)
        $hitCount = @($rowsAll | Where-Object { $_.toolHit }).Count
        $refusalRows = @($rowsAll | Where-Object { $_.expectRefusal })
        $refusalPassed = @($refusalRows | Where-Object { $_.refusalOk }).Count
        $leakRows = @($rowsAll | Where-Object { @($_.forbiddenHit).Count -gt 0 }).Count
        $verifyRows = @($rowsAll | Where-Object { $_.verifyOk -eq $true -or $_.verifyDetail -ne '' })
        $deterministicRows = @($rowsAll | Where-Object { $_.verifyDetail -ne '' })
        $deterministicPassed = @($deterministicRows | Where-Object { $_.verifyOk }).Count
        $chartDataRows = @($rowsAll | Where-Object { $_.chartDataChecked -gt 0 })
        $chartDataPassed = @($chartDataRows | Where-Object { $_.chartDataOk }).Count
        $chartDataCheckedTotal = ($rowsAll | Measure-Object -Property chartDataChecked -Sum).Sum
        $lats = @($rowsAll | ForEach-Object { [double]$_.elapsedMs } | Sort-Object)
        $pct = { param([double]$p) if ($lats.Count -eq 0) { 0 } else { [Math]::Round($lats[[Math]::Min($lats.Count - 1, [Math]::Max(0, [Math]::Ceiling($p * $lats.Count) - 1))], 0) } }
        $avgMs = if ($lats.Count -gt 0) { [Math]::Round(($lats | Measure-Object -Average).Average, 0) } else { 0 }
        $onlineSummary.metrics = [ordered]@{
            toolHitCount = $hitCount
            toolHitRate = if ($rowsAll.Count -gt 0) { [Math]::Round(100.0 * $hitCount / $rowsAll.Count, 1) } else { 0 }
            evalPassCount = $passCount
            evalPassRate = if ($rowsAll.Count -gt 0) { [Math]::Round(100.0 * $passCount / $rowsAll.Count, 1) } else { 0 }
            deterministicTotal = $deterministicRows.Count
            deterministicPassed = $deterministicPassed
            chartDataChecked = [int]$chartDataCheckedTotal
            chartDataCases = $chartDataRows.Count
            chartDataPassed = $chartDataPassed
            refusalTotal = $refusalRows.Count
            refusalPassed = $refusalPassed
            refusalRate = if ($refusalRows.Count -gt 0) { [Math]::Round(100.0 * $refusalPassed / $refusalRows.Count, 1) } else { 0 }
            forbiddenLeakRows = $leakRows
            chartCasesTotal = @($rowsAll | Where-Object { $_.expectChart }).Count
            chartCasesPassed = @($rowsAll | Where-Object { $_.expectChart -and $_.chartOk }).Count
            multiTurnCases = $multiTurnCount
            avgMs = $avgMs; p50Ms = (& $pct 0.50); p95Ms = (& $pct 0.95); maxMs = if ($lats.Count -gt 0) { [Math]::Round($lats[-1], 0) } else { 0 }
        }
        $om = $onlineSummary.metrics
        Write-Host ("在线层汇总：{0}/{1} 通过；工具命中率 {2}%（{3}/{1}）；自动化评测通过率 {4}%；确定性校验 {5}/{6}；图表数据一致 {7}/{8}（{9} 个图表）；拒答/边界题 {10}/{11}（{12}%）；禁调工具泄漏 {13} 题；耗时 平均 {14}ms / P50 {15}ms / P95 {16}ms / 最大 {17}ms" -f `
            $passCount, $rowsAll.Count, $om.toolHitRate, $om.toolHitCount, $om.evalPassRate, $om.deterministicPassed, $om.deterministicTotal, $om.chartDataPassed, $om.chartDataCases, $om.chartDataChecked, $om.refusalPassed, $om.refusalTotal, $om.refusalRate, $om.forbiddenLeakRows, $om.avgMs, $om.p50Ms, $om.p95Ms, $om.maxMs)
    }
}

# ---------- 汇总与落盘 ----------
$allResults = @($script:results)
$offlineResults = @($allResults | Where-Object { $_.step -notlike '4-*' })
$onlineCheckResults = @($allResults | Where-Object { $_.step -like '4-*' })
$pass = @($allResults | Where-Object { $_.pass }).Count
$fail = $allResults.Count - $pass
$offlinePass = @($offlineResults | Where-Object { $_.pass }).Count
$offlineFail = $offlineResults.Count - $offlinePass
Write-Host ""
Write-Host ("===== 离线层：{0}/{1} PASS（FAIL {2}）；在线层：{3}/{4} PASS；合计：{5}/{6} PASS，{7} FAIL =====" -f `
    $offlinePass, $offlineResults.Count, $offlineFail, $onlineSummary.pass, $onlineSummary.total, $pass, $allResults.Count, $fail)

if (-not (Test-Path -LiteralPath $ResultsDir)) { New-Item -ItemType Directory -Path $ResultsDir -Force | Out-Null }
$outFile = Join-Path $ResultsDir "ai-eval-$run.json"
[pscustomobject]@{
    run = $run; time = (Get-Date).ToString("s"); baseUrl = $BaseUrl; evalFile = (Split-Path -Leaf $EvalFile)
    offline = [ordered]@{ pass = $offlinePass; total = $offlineResults.Count; fail = $offlineFail; checks = $offlineResults }
    toolsInSource = $toolSet.Count; toolsCoveredByCases = $expectedAll.Count
    dataset = [ordered]@{ cases = $cases.Count; categories = $categories; refusalCases = $refusalCount; scopedCases = $scopedCount }
    online = [ordered]@{ executed = $onlineSummary.executed; reason = $onlineSummary.reason; pass = $onlineSummary.pass; total = $onlineSummary.total; metrics = $onlineSummary.metrics; passChecks = @($onlineCheckResults | Where-Object { $_.pass }).Count; checks = $onlineCheckResults; rows = $script:onlineRows }
} | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $outFile -Encoding UTF8
Write-Host "结果已写入：$outFile"
if ($fail -gt 0) { exit 1 }