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
    [string[]]$OnlineCaseIds = @(), # 仅用于复测，离线层始终核验完整题集
    [switch]$Online
)

$ErrorActionPreference = "Stop"
# 兼容 pwsh -File 单参数传参：-OnlineCaseIds "W02,T07" 与直接数组均解析为题号列表
$OnlineCaseIds = @($OnlineCaseIds | ForEach-Object { ([string]$_) -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
. (Join-Path $PSScriptRoot "regression\test-guard.ps1")
Assert-IsolatedTestEnvironment -ScriptName $MyInvocation.MyCommand.Name -BaseUrl $BaseUrl -MysqlHost $MysqlHost -MysqlPort $MysqlPort -Database $Database
# 原生 mysql 客户端输出 UTF-8；显式统一控制台/管道编码，避免非 UTF-8 代码页（如 GBK）下中文 JSON 转义引号被破坏导致校验误判。
try { [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false) } catch { }
$OutputEncoding = [System.Text.Encoding]::UTF8
$repoRoot = Split-Path -Parent $PSScriptRoot
if (-not $EvalFile) { $EvalFile = Join-Path $PSScriptRoot "ai-eval-set.json" }
if (-not $ResultsDir) { $ResultsDir = Join-Path $PSScriptRoot "results" }
if (-not (Test-Path -LiteralPath $EvalFile)) { throw "找不到评测集：$EvalFile" }
if (-not (Test-Path -LiteralPath $MysqlPath) -and -not (Get-Command $MysqlPath -ErrorAction SilentlyContinue)) { throw "找不到 mysql 客户端：$MysqlPath，可用 -MysqlPath 指定" }

$script:results = [System.Collections.Generic.List[object]]::new()
$script:onlineRows = [System.Collections.Generic.List[object]]::new()
$script:onlineTimings = [System.Collections.Generic.List[object]]::new()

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
    . "$PSScriptRoot/regression/test-login.ps1"
    $r = Invoke-TestLogin -BaseUrl $BaseUrl -User $User -Pass $Pass -InvokeApi { param($m, $p, $b, $t) Invoke-Api $m $p $b $t }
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
    param([string]$Token, [string]$SessionId, [string]$Message, [switch]$FollowUp)
    $steps = [System.Collections.Generic.List[object]]::new()
    $charts = [System.Collections.Generic.List[object]]::new()
    $errors = [System.Collections.Generic.List[string]]::new()
    $text = [System.Text.StringBuilder]::new()
    $raw = ""
    $traceId = ""
    $timing = $null
    $busyWaits = 0
    $netRetries = 0
    $deadline = (Get-Date).AddSeconds($BusyWaitSeconds)
    $sw = [System.Diagnostics.Stopwatch]::new()
    while ($true) {
        [void]$text.Clear(); $raw = ""; $traceId = ""; $timing = $null; $errors.Clear(); $steps.Clear(); $charts.Clear()
        # 失败的会话可能已经保存工具结果。首轮重试使用新会话，追问沿用成功首轮的会话。
        $attemptId = if (!$FollowUp -and $netRetries -gt 0) { "$SessionId-retry$netRetries" } else { $SessionId }
        $body = @{ sessionId = $attemptId; message = $Message } | ConvertTo-Json -Compress
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($body)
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
                    "timing" {
                        # 后端在 done 之前发送：首 token、总耗时、工具累计、模型耗时、工具调用数与缓存命中数
                        try {
                            $td = [string]$ev.content | ConvertFrom-Json
                            $timing = [pscustomobject]@{
                                firstTokenMs = [double]$td.firstTokenMs; totalMs = [double]$td.totalMs
                                toolMs = [double]$td.toolMs; modelMs = [double]$td.modelMs
                                toolCalls = [int]$td.toolCalls; cacheHits = [int]$td.cacheHits
                            }
                        } catch { }
                    }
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
            Start-Sleep -Seconds ([Math]::Min(15, 2 * $netRetries))
            continue
        }
        break
    }
    return [pscustomobject]@{
        text = $text.ToString(); steps = $steps; charts = $charts; errors = $errors; busyWaits = $busyWaits; netRetries = $netRetries;
        sessionId = $attemptId; traceId = $traceId; timing = $timing; elapsedMs = [int]$sw.ElapsedMilliseconds; rawLength = $raw.Length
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

# 主动经营分析工具有些分支返回纯文本（例如“尚未生成简报”），ConvertFrom-Json 会得到 null；
# 新的 verify 分支需要保留原始文本，因此单独按 resultRaw 取最后一次记录。
function Get-LastRawToolRecord {
    param([object[]]$Records, [string]$Tool)
    if (-not $Tool) { return $null }
    $matched = @($Records | Where-Object { $_.tool -eq $Tool -and $_.resultRaw })
    if ($matched.Count -eq 0) { return $null }
    return $matched[-1]
}

$script:MetricLabelMap = @{
    paidOrders = @('支付订单数', '支付订单', '订单数', '支付笔数')
    paidAmount = @('支付金额', '支付总额')
    refundAmount = @('成功退款', '退款金额', '退款总额')
    netSales = @('净销售额', '净销售')
    refundRate = @('退款率')
    avgOrderValue = @('平均客单价', '客单价')
}
$script:AllMetricLabels = @($script:MetricLabelMap.Values | ForEach-Object { $_ } | Sort-Object Length -Descending | Select-Object -Unique)
$script:AnyMetricLabelPattern = ($script:AllMetricLabels | ForEach-Object { [regex]::Escape($_) }) -join '|'

function ConvertTo-EvalText {
    param([string]$Text)
    if (-not $Text) { return "" }
    $s = $Text -replace '\*\*|__|`', ''
    $s = $s -replace '\*', ''
    $s = $s -replace ',', ''
    return $s
}

function Get-MetricNumbers {
    param([string]$Text, [switch]$IncludePercent)
    $out = [System.Collections.Generic.List[object]]::new()
    if (-not $Text) { return @() }
    $s = $Text
    $s = $s -replace '[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}', ' '
    $s = $s -replace '\d{4}-\d{2}-\d{2}', ' '
    $s = $s -replace '\d{1,2}-\d{2}', ' '
    $s = $s -replace '\d{4}/\d{1,2}/\d{1,2}', ' '
    $s = $s -replace '\d{1,2}/\d{1,2}', ' '
    $s = $s -replace '\d{1,2}:\d{2}(?::\d{2})?', ' '
    foreach ($m in [regex]::Matches($s, '[+-]?\d+(?:\.\d+)?%?')) {
        $raw = $m.Value
        $isPct = $raw.EndsWith('%')
        $numStr = if ($isPct) { $raw.Substring(0, $raw.Length - 1) } else { $raw }
        $start = $m.Index
        $end = $start + $m.Length
        if ($start -gt 0) {
            $prev = [string]$s[$start - 1]
            if ($prev -match '[A-Za-z:]' -or $prev -eq '_') { continue }
        }
        if ($end -lt $s.Length) {
            $next = [string]$s[$end]
            if ($next -match '[A-Za-z:]' -or $next -eq '_') { continue }
        }
        if ($isPct -and -not $IncludePercent) { continue }
        $num = 0.0
        if (-not [double]::TryParse($numStr, [System.Globalization.NumberStyles]::Float, [System.Globalization.CultureInfo]::InvariantCulture, [ref]$num)) { continue }
        $out.Add([pscustomobject]@{ value = $num; isPercent = $isPct })
    }
    return @($out)
}

function Test-NumberMatches {
    param($Numbers, [double]$Expected, [double]$Tolerance = 0.011, [switch]$Percent)
    foreach ($n in @($Numbers)) {
        if ($null -eq $n) { continue }
        if ($Percent -and $n.isPercent) {
            if ([Math]::Abs([double]$n.value - ($Expected * 100)) -le [Math]::Max($Tolerance, 0.06)) { return $true }
        } elseif ([Math]::Abs([double]$n.value - $Expected) -le $Tolerance) {
            return $true
        }
    }
    return $false
}

function Test-MetricInTable {
    param([string]$Text, [string[]]$Labels, [double]$Expected, [double]$Tolerance, [switch]$Percent, [ref]$SawLabel)
    $lines = @($Text -split "`r?`n")
    # 表格首列允许“该批订单成功退款”“本批支付金额”等不超过 10 个非数字前缀修饰，避免模型自然措辞被误拒
    $labelPattern = '^[^0-9|]{0,10}(' + (($Labels | Sort-Object Length -Descending | ForEach-Object { [regex]::Escape($_) }) -join '|') + ')'
    for ($i = 0; $i -lt $lines.Count; $i++) {
        $line = $lines[$i].Trim()
        if (-not $line.StartsWith('|')) { continue }
        $cells = @($line.Trim('|') -split '\|' | ForEach-Object { $_.Trim() })
        if ($cells.Count -lt 2 -or $cells[0] -notmatch $labelPattern) { continue }
        $SawLabel.Value = $true
        $targetIdx = 1
        for ($h = $i - 1; $h -ge [Math]::Max(0, $i - 4); $h--) {
            $hl = $lines[$h].Trim()
            if (-not $hl.StartsWith('|')) { break }
            if ($hl -match '^\|[\s:\-|]+\|?$') { continue }
            $header = @($hl.Trim('|') -split '\|' | ForEach-Object { $_.Trim() })
            for ($c = 1; $c -lt $header.Count; $c++) {
                if ($header[$c] -match '本期|最近7天|当前|最新|本周期|数值') { $targetIdx = $c; break }
            }
            break
        }
        if ($targetIdx -ge $cells.Count) { $targetIdx = 1 }
        $nums = @(Get-MetricNumbers -Text $cells[$targetIdx] -IncludePercent:$Percent)
        if (Test-NumberMatches -Numbers $nums -Expected $Expected -Tolerance $Tolerance -Percent:$Percent) { return $true }
    }
    return $false
}

function Test-MetricInProse {
    param([string]$Text, [string[]]$Labels, [double]$Expected, [double]$Tolerance, [switch]$Percent, [ref]$SawLabel)
    $labelPattern = ($Labels | Sort-Object Length -Descending | ForEach-Object { [regex]::Escape($_) }) -join '|'
    foreach ($line in @($Text -split "`r?`n")) {
        $trimmed = $line.Trim()
        if (-not $trimmed -or $trimmed.StartsWith('|')) { continue }
        foreach ($m in [regex]::Matches($trimmed, $labelPattern)) {
            $SawLabel.Value = $true
            $rest = $trimmed.Substring($m.Index + $m.Length)
            $cut = [Math]::Min($rest.Length, 80)
            $nextLabel = [regex]::Match($rest, $script:AnyMetricLabelPattern)
            if ($nextLabel.Success -and $nextLabel.Index -lt $cut) { $cut = $nextLabel.Index }
            foreach ($delim in @('。', '；', ';')) {
                $di = $rest.IndexOf($delim)
                if ($di -ge 0 -and $di -lt $cut) { $cut = $di }
            }
            $seg = $rest.Substring(0, $cut)
            $nums = @(Get-MetricNumbers -Text $seg -IncludePercent:$Percent)
            if (Test-NumberMatches -Numbers $nums -Expected $Expected -Tolerance $Tolerance -Percent:$Percent) { return $true }
        }
    }
    return $false
}

function Test-MetricValueInText {
    param([string]$Text, [string]$Field, [double]$Expected, [double]$Tolerance = 0.011, [switch]$Percent)
    $labels = @($script:MetricLabelMap[$Field])
    if ($labels.Count -eq 0 -or -not $labels[0]) { $labels = @($Field) }
    $norm = ConvertTo-EvalText $Text
    $sawLabel = $false
    if (Test-MetricInTable -Text $norm -Labels $labels -Expected $Expected -Tolerance $Tolerance -Percent:$Percent -SawLabel ([ref]$sawLabel)) {
        return [pscustomobject]@{ ok = $true; hasLabel = $true; detail = "ok" }
    }
    if (Test-MetricInProse -Text $norm -Labels $labels -Expected $Expected -Tolerance $Tolerance -Percent:$Percent -SawLabel ([ref]$sawLabel)) {
        return [pscustomobject]@{ ok = $true; hasLabel = $true; detail = "ok" }
    }
    $detail = if ($sawLabel) {
        "指标 $Field（$($labels[0])）对应数值不匹配，期望 $Expected"
    } else {
        "回答未包含指标名 $Field（$($labels[0])）"
    }
    return [pscustomobject]@{ ok = $false; hasLabel = $sawLabel; detail = $detail }
}

function Test-ShopRowValue {
    param([string]$Text, [string]$ShopName, [double]$Expected, [double]$Tolerance = 0.011, [switch]$Percent)
    if (-not $ShopName) { return $false }
    foreach ($line in @($Text -split "`r?`n")) {
        $l = $line.Trim()
        if (-not $l.StartsWith('|') -or ($l -notmatch [regex]::Escape($ShopName))) { continue }
        foreach ($c in @($l.Trim('|') -split '\|')) {
            $nums = @(Get-MetricNumbers -Text $c.Trim() -IncludePercent:$Percent)
            if (Test-NumberMatches -Numbers $nums -Expected $Expected -Tolerance $Tolerance -Percent:$Percent) { return $true }
        }
    }
    return $false
}

function Test-InsightsRuleConsistency {
    param($Res, [string]$Text)
    $fail = [System.Collections.Generic.List[string]]::new()
    if ([string]$Res.adviceMode -ne "rule-based") { $fail.Add("adviceMode=$($Res.adviceMode)") }
    $anomalies = @(Get-PropValue $Res 'anomalies' | Where-Object { $null -ne $_ })
    $total = [int](Get-PropValue $Res 'anomalyTotal')
    if ($total -eq 0) {
        if ($Text -notmatch '未命中|未发现|无异常|没有.*异常|未识别|不存在.*异常') { $fail.Add("规则无异常但回答未如实说明") }
    } elseif ($anomalies.Count -eq 0) {
        $fail.Add("anomalyTotal>0 但 anomalies 为空")
    } else {
        $a0 = $anomalies[0]
        $d = [string]$a0.date
        $short = if ($d.Length -ge 10) { $d.Substring(5, 5) } else { $d }
        if (($Text -notmatch [regex]::Escape($d)) -and ($Text -notmatch [regex]::Escape($short))) { $fail.Add("回答未包含异常日期 $d") }
        $type = [string]$a0.type
        $title = [string]$a0.title
        $typePattern = switch ($type) {
            'REFUND_RATE_HIGH' { '退款率偏高|高退款率|退款率.{0,8}(偏高|过高|上升)' }
            'NET_SALES_NEGATIVE' { '净销售额为负|净销售额.{0,6}负' }
            'NET_SALES_DROP' { '净销售额.{0,10}下降|环比.{0,8}下降' }
            default { [regex]::Escape($title) }
        }
        if ($typePattern -and ($Text -notmatch $typePattern)) { $fail.Add("回答未包含异常类型 $type") }
    }
    $recs = @(Get-PropValue $Res 'recommendations' | Where-Object { $null -ne $_ })
    if ($recs.Count -eq 0) { $fail.Add("规则建议为空"); return [pscustomobject]@{ ok = $false; detail = $fail -join '; ' } }
    $joined = ($recs -join "`n")
    $themes = [System.Collections.Generic.List[string]]::new()
    if ($joined -match '核查退款|重复退款|集中退款|商品质量') {
        $themes.Add('异常退款核查建议')
        if ($Text -notmatch '(核查|排查|检查|确认|核对).{0,24}(退款|SKU|商品质量|重复退款|集中退款)|(退款|重复退款|集中退款|商品质量).{0,24}(核查|排查|检查|确认|核对)') {
            $fail.Add("回答未包含规则建议：核查异常退款/商品质量")
        }
    }
    if ($joined -match '对比下降日|支付金额减少|退款冲减') {
        $themes.Add('下降日拆解建议')
        if ($Text -notmatch '(对比|拆解|定位|分析).{0,24}(下降|店铺|退款|支付)|支付金额减少|退款冲减') {
            $fail.Add("回答未包含规则建议：对比下降日店铺与退款变化")
        }
    }
    if ($joined -match '优先补货|核对在途采购') {
        $themes.Add('优先补货建议')
        if ($Text -notmatch '补货|补购|采购|在途') { $fail.Add("回答未包含规则建议：优先补货/核对在途采购") }
        foreach ($sku in @([regex]::Matches($joined, 'SKU\s+([^\s，,。]+)') | ForEach-Object { $_.Groups[1].Value } | Select-Object -Unique)) {
            if ($sku -and ($Text -notmatch [regex]::Escape($sku))) { $fail.Add("回答未包含缺货建议 SKU $sku") }
        }
    }
    if ($joined -match '暂停补货|促销或调拨') {
        $themes.Add('库存消化建议')
        if ($Text -notmatch '暂停补货|促销|调拨|消化|清库存') { $fail.Add("回答未包含规则建议：暂停补货/促销/调拨") }
        foreach ($sku in @([regex]::Matches($joined, 'SKU\s+([^\s，,。]+)') | ForEach-Object { $_.Groups[1].Value } | Select-Object -Unique)) {
            if ($sku -and ($Text -notmatch [regex]::Escape($sku))) { $fail.Add("回答未包含积压建议 SKU $sku") }
        }
    }
    if ($joined -match '未命中预设异常规则|持续观察') {
        $themes.Add('无异常持续观察建议')
        if ($Text -notmatch '持续观察|持续关注|观察.{0,8}(趋势|退款率|日)|关注.{0,8}(趋势|退款率|日)') {
            $fail.Add("回答未包含规则建议：持续观察日趋势与退款率")
        }
    }
    if ($joined -match '质量问题记录被排除') {
        $themes.Add('数据质量缺口提示')
        if ($Text -notmatch '质量|排除|缺口') { $fail.Add("回答未包含数据质量缺口提示") }
    }
    if ($themes.Count -eq 0 -and ($Text -notmatch '建议|核查|对比|补货|观察|关注|排查')) {
        $fail.Add("回答未包含规则建议内容")
    }
    return [pscustomobject]@{ ok = ($fail.Count -eq 0); detail = if ($fail.Count -eq 0) { 'ok' } else { $fail -join '; ' } }
}

function Get-ShortageNegationVerdict {
    param([string]$Text)
    if ([string]::IsNullOrWhiteSpace($Text)) { return $null }
    # 只移除状态或条件本身，继续检查同一分句后面的预测。否认“风险/迹象”仍需拦截；尚未发生缺货（情况）属于当前事实描述。
    $Text = $Text -replace '(?:(?:目前|当前|现在)尚?|尚)还?(?:没有|没|未|无|不)(?:发生|出现)?(?:缺货|断货|售罄)(?!的?(?:风险|迹象|苗头|征兆|可能|趋势))', ''
    $Text = $Text -replace '(?:没有|没|未)能?(?:及时|尽快|按时)?(?:补货|到货)(?=就|将|会|也|则|可能|预计|$)', ''
    $Text = $Text -replace '(?:无法|不能|没有|没|未能|未|难以|很难|尚不能|尚无法|暂无法|暂不能)(?:完全|彻底|根本|有效|真正)?排除', ''
    # 支持“不缺货/不会缺货/不构成风险”等，但不把“不排除缺货”“不确定是否缺货”误判为否定。
    $denyPattern = '(?:没有|没(?!有?排除)|无|未发现|未出现|未见|未发生|不存在|暂无|不会|并非|不构成|不属于|不算|无需|不用|不必|不需要|无须|不(?=(?:存在|构成|属于|算|会|再|出现|发生)?(?:缺货|断货|售罄|短缺))).{0,6}(?:缺货风险|缺货|断货|售罄|短缺|风险)'
    $reassurePattern = '(?<!并非)(?<!不是)(?<!非)(?:库存(?:均|都|很|较|比较)?\s*(?:充足|充裕|正常)|供应充足|无需补货|不用补货|不必补货|不需要补货|无须补货|无需担心|不用担心)'
    # 目标/动作语境（“确保库存充足”“确保不缺货”）不是对当前库存状态的事实断言。
    $goalPrefix = '(?:确保|保证|保障|以保证|以确保|维持|保持|恢复|提升|提高|达到|实现|使|让|令|以便|补货后|到货后|补货之后|到货之后)(?:能|可|可以|能够)?(?:有|拥有|保持|维持|未来|后续|将来|之后)?\s*$'
    $nonAssertivePrefix = '(?:不代表|不意味着|不等于|并不意味着|不能说明|无法说明|并不表示)\s*$'
    foreach ($m in [regex]::Matches($Text, $denyPattern)) {
        $before = $Text.Substring(0, $m.Index)
        if ([regex]::IsMatch($before, $goalPrefix) -or [regex]::IsMatch($before, $nonAssertivePrefix)) { continue }
        return 'deny'
    }
    foreach ($m in [regex]::Matches($Text, $reassurePattern)) {
        $before = $Text.Substring(0, $m.Index)
        if ([regex]::IsMatch($before, $goalPrefix) -or [regex]::IsMatch($before, $nonAssertivePrefix)) { continue }
        return 'reassure'
    }
    return $null
}

function ConvertFrom-ChineseCount {
    param([string]$Text)
    $digits = @{ '一' = 1; '二' = 2; '两' = 2; '三' = 3; '四' = 4; '五' = 5; '六' = 6; '七' = 7; '八' = 8; '九' = 9 }
    if ($Text -eq '十') { return 10 }
    if ($Text -match '^十(?<u>.)$' -and $digits.ContainsKey($Matches.u)) { return 10 + $digits[$Matches.u] }
    if ($Text -match '^(?<t>.)十(?<u>.)?$' -and $digits.ContainsKey($Matches.t)) {
        $u = if ($Matches.u -and $digits.ContainsKey($Matches.u)) { $digits[$Matches.u] } else { 0 }
        return $digits[$Matches.t] * 10 + $u
    }
    if ($Text.Length -eq 1 -and $digits.ContainsKey($Text)) { return $digits[$Text] }
    return $null
}

function Resolve-ShortageExclusion {
    param([string]$List, [object[]]$Shortage, [string]$Context)
    $codes = @($Shortage | ForEach-Object { [string]$_.skuCode })
    $levelMap = @{}
    foreach ($s in $Shortage) {
        $mapLevel = if ($s.riskLevel) { [string]$s.riskLevel } elseif ($s.severity) { [string]$s.severity } else { '' }
        $levelMap[[string]$s.skuCode] = $mapLevel
    }
    $highPat = '(?:(?<![低中无高非较])(?:高风险|高危|严重)|(?i)(?<![A-Za-z0-9_./-])HIGH(?![A-Za-z0-9_./-]))'
    $warnPat = '(?:(?<![低中无高非较])(?:预警|需关注)|(?i)(?<![A-Za-z0-9_./-])WARN(?![A-Za-z0-9_./-]))'
    $levelPat = "(?:$highPat|$warnPat)"
    $riskRefPat = '(?:(?<![低中高较非无未没不零])(?:(?:有|存在)(?:缺货)?风险(?:的)?(?:\s*(?:SKU|商品|产品|款|货品|单品))?|缺货(?:风险)?(?:的)?(?:\s*(?:SKU|商品|产品|款|货品|单品))?|异常(?:的)?(?:\s*(?:SKU|商品|产品|款|货品|单品))?)|(?<![低中高较非无未没不零货有在显轻度大是])风险(?:的)?\s*(?:SKU|商品|产品|款|货品|单品))'
    $numPat = '(?:\d+|[一二两三四五六七八九十]+)'
    # 分等级数量（如“1 个 HIGH 和 1 个 WARN”）逐个解析并记录区间，避免后续总数量只取到第一个数字。
    $levelClaims = @()
    $levelSpans = @()
    foreach ($m in [regex]::Matches($List, "(?<![A-Za-z0-9_./-])(?<n>$numPat)\s*(?:个|款|种|只|项)?\s*(?:的)?\s*(?<lv>$levelPat)")) {
        $rawN = $m.Groups['n'].Value
        $n = if ($rawN -match '^\d+$') { [int]$rawN } else { ConvertFrom-ChineseCount $rawN }
        $isHigh = [regex]::IsMatch($m.Groups['lv'].Value, "^$highPat$")
        if ($null -ne $n) {
            $levelClaims += [pscustomobject]@{ Level = $(if ($isHigh) { 'HIGH' } else { 'WARN' }); Count = $n }
            $levelSpans += , @($m.Index, $m.Length)
        }
    }
    foreach ($m in [regex]::Matches($List, "(?<lv>$levelPat)\s*(?:SKU|商品|产品|款|货品|单品)?\s*(?<n>$numPat)\s*(?:个|款|种|只|项)")) {
        if (@($levelSpans | Where-Object { $m.Index -lt ($_[0] + $_[1]) -and ($m.Index + $m.Length) -gt $_[0] }).Count -gt 0) { continue }
        $rawN = $m.Groups['n'].Value
        $n = if ($rawN -match '^\d+$') { [int]$rawN } else { ConvertFrom-ChineseCount $rawN }
        $isHigh = [regex]::IsMatch($m.Groups['lv'].Value, "^$highPat$")
        if ($null -ne $n) {
            $levelClaims += [pscustomobject]@{ Level = $(if ($isHigh) { 'HIGH' } else { 'WARN' }); Count = $n }
            $levelSpans += , @($m.Index, $m.Length)
        }
    }
    $masked = $List
    foreach ($sp in @($levelSpans | Sort-Object { $_[0] } -Descending)) {
        $masked = $masked.Remove($sp[0], $sp[1]).Insert($sp[0], (' ' * $sp[1]))
    }
    $totalCount = $null
    if ($masked -match '(?<![\d.])(?<n>\d+|[一二两三四五六七八九十]+)\s*(?:个|款|种|只|项)') {
        $rawN = $Matches.n
        $totalCount = if ($rawN -match '^\d+$') { [int]$rawN } else { ConvertFrom-ChineseCount $rawN }
    }
    $sumLevelClaims = 0
    foreach ($lc in $levelClaims) { $sumLevelClaims += $lc.Count }

    # 具体 SKU 编码：按工具返回的真实编码转义匹配（保留点号等特殊字符），并保留未知编码以触发遗漏检查。
    $tokens = @()
    foreach ($m in [regex]::Matches($List, '[A-Za-z0-9][A-Za-z0-9._/-]*')) {
        $tok = $m.Value
        if ($tok -match '^(?i)(?:SKU|OK|HIGH|WARN|OVERSTOCK|LOW|NONE|AND)$') { continue }
        if ($tok -match '^\d+$' -and $List.Substring($m.Index + $m.Length) -match '^\s*(?:个|款|种|只|项|天)') { continue }
        $tokens += $tok
    }
    $excluded = @($codes | Where-Object { [regex]::IsMatch($List, '(?i)(?<![A-Za-z0-9_./-])' + [regex]::Escape($_) + '(?![A-Za-z0-9_./-])') })
    if ($tokens.Count -gt 0 -or $excluded.Count -gt 0) {
        $uniqTokens = @()
        foreach ($t in $tokens) { if ($uniqTokens -notcontains $t) { $uniqTokens += $t } }
        if ($levelClaims.Count -gt 0) {
            if ($sumLevelClaims -ne $uniqTokens.Count -or ($null -ne $totalCount -and $totalCount -ne $uniqTokens.Count)) {
                return [pscustomobject]@{ Codes = @(); Claimed = $(if ($null -ne $totalCount) { $totalCount } else { $sumLevelClaims }); Resolved = $uniqTokens.Count; Conflict = $true }
            }
            foreach ($lv in @('HIGH', 'WARN')) {
                $claimed = 0; foreach ($lc in $levelClaims) { if ($lc.Level -eq $lv) { $claimed += $lc.Count } }
                if ($claimed -eq 0) { continue }
                $actual = @($excluded | Where-Object { $levelMap[[string]$_] -ieq $lv }).Count
                if ($claimed -ne $actual) {
                    return [pscustomobject]@{ Codes = @(); Claimed = $sumLevelClaims; Resolved = $uniqTokens.Count; Conflict = $true }
                }
            }
        } elseif ($null -ne $totalCount -and $totalCount -ne $uniqTokens.Count) {
            return [pscustomobject]@{ Codes = @(); Claimed = $totalCount; Resolved = $uniqTokens.Count; Conflict = $true }
        }
        return [pscustomobject]@{ Codes = $excluded; Claimed = $totalCount; Resolved = $null; Conflict = $false }
    }

    if ($levelClaims.Count -gt 0 -and $null -ne $totalCount -and $totalCount -ne $sumLevelClaims) {
        return [pscustomobject]@{ Codes = @(); Claimed = $totalCount; Resolved = $sumLevelClaims; Conflict = $true }
    }
    # 指代或风险名单：必须结合已提及的 SKU / 具体风险等级校验，无法解析时保守处理。
    $hasHigh = [regex]::IsMatch($List, $highPat)
    $hasWarn = [regex]::IsMatch($List, $warnPat)
    $resolved = @()
    if ($levelClaims.Count -gt 0) {
        foreach ($lv in @('HIGH', 'WARN')) {
            $claimed = 0; foreach ($lc in $levelClaims) { if ($lc.Level -eq $lv) { $claimed += $lc.Count } }
            if ($claimed -eq 0) { continue }
            $levelCodes = @($Shortage | Where-Object { $levelMap[[string]$_.skuCode] -ieq $lv } | ForEach-Object { [string]$_.skuCode })
            if ($claimed -ne $levelCodes.Count) {
                return [pscustomobject]@{ Codes = @(); Claimed = $sumLevelClaims; Resolved = $Shortage.Count; Conflict = $true }
            }
            $resolved += $levelCodes
        }
    } elseif ($hasHigh -and $hasWarn) {
        $resolved = $codes
    } elseif ($hasHigh -or $hasWarn) {
        $want = if ($hasHigh) { 'HIGH' } else { 'WARN' }
        $resolved = @($Shortage | Where-Object { $levelMap[[string]$_.skuCode] -ieq $want } | ForEach-Object { [string]$_.skuCode })
    } elseif ($List -match '上述|上面|以上|前述|前面|前列|所列|提到|这|此|该|这些') {
        $resolved = @($codes | Where-Object { [regex]::IsMatch($Context, '(?i)(?<![A-Za-z0-9_./-])' + [regex]::Escape($_) + '(?![A-Za-z0-9_./-])') })
    } elseif ([regex]::IsMatch($List, $riskRefPat)) {
        $resolved = $codes
    }
    $resolved = @($resolved | Select-Object -Unique)
    $checkCount = if ($levelClaims.Count -gt 0) { $sumLevelClaims } else { $totalCount }
    if ($null -ne $checkCount -and $checkCount -ne $resolved.Count) {
        return [pscustomobject]@{ Codes = @(); Claimed = $checkCount; Resolved = $resolved.Count; Conflict = $true }
    }
    return [pscustomobject]@{ Codes = $resolved; Claimed = $checkCount; Resolved = $resolved.Count; Conflict = $false }
}

function Test-ShortageClaims {
    param([string]$Text, [object[]]$Shortage, $Failures)
    $codes = @($Shortage | ForEach-Object { [regex]::Escape($_.skuCode) })
    $skuPattern = '(?i)(?<![A-Za-z0-9_./-])(?:' + ($codes -join '|') + ')(?![A-Za-z0-9_./-])'
    $seenText = ''
    foreach ($sentence in ($Text -split '[\r\n。；;!?！？]')) {
        if ([string]::IsNullOrWhiteSpace($sentence)) { continue }
        $state = @{ otherGroup = $false; missing = @() }
        $checkPart = {
            param([string]$Part)
            foreach ($clause in ($Part -split '[，,]')) {
                if ([string]::IsNullOrWhiteSpace($clause)) { continue }
                # “其余/其他”只在分句主语位置且接商品名词、数量或整体谓词时才泛指另一组商品，避免“其他因素/数据/仓库”触发。
                $other = $clause -match '^\s*(?:(?:但是|但|而|不过|且|另外|此外|同时|因此|所以|至于|其中|则|也|还|所有|全部|没有|无|不存在|非)\s*)*(?:其他|其余)(?:\s*的)?\s*(?:(?:所有|全部)\s*)?(?:(?:SKU|商品|产品|款|货品|物品|款式|单品)|(?:\d+|[一二两三四五六七八九十]+)\s*(?:个|款|种|只|项)(?:\s*(?:SKU|商品|产品|款|货品))?|均|都|全|全部|没有|没|无|不|未|正常|也|库存\s*(?:均|都|也)?\s*(?:充足|充裕|正常|没有|没|无|未|不|不存在|安全)|供应\s*(?:均|都)?\s*(?:充足|正常|稳定))' -or
                         $clause -match '^\s*(?:(?:但是|但|而|不过|且|另外|此外|同时|因此|所以|至于|其中|则|也|还)\s*)*剩余\s*的?\s*(?:\d+\s*(?:个|款|种)|[一二两三四五六七八九十]+\s*(?:个|款|种)|SKU|商品|产品|款|货品)' -or
                         $clause -match '另有\s*\d+\s*个?\s*SKU\s*(?:为|属于|属|是)\s*(?:OK|OVERSTOCK)\b'
                if ($clause -match $skuPattern -or (!$other -and $clause -match '所有|全部|全体|整体|以上|上述|这两款')) {
                    $state.otherGroup = $false
                } elseif ($other) {
                    $state.otherGroup = $true
                }
                if (!(Get-ShortageNegationVerdict $clause)) { continue }
                if ($state.otherGroup -and !$state.missing.Count) { continue }
                $detail = if ($state.missing.Count) { "（遗漏 $($state.missing.skuCode -join '、')）" } else { '' }
                $Failures.Add("存在缺货风险但回答含否定结论$($detail)：$($sentence.Trim())")
                return $true
            }
            return $false
        }
        # 先收集完整排除名单（保留名单内的中英文逗号、顿号和连接词），再按排除名单前后的语段分别检查否定结论。
        $spans = @([regex]::Matches($sentence, '(?<!排)除(?:了)?(?<list>.+?)(?:之外|以外|外|(?=[，,]\s*(?:其余|其他|剩下|余下)))'))
        $pos = 0
        foreach ($m in $spans) {
            if (& $checkPart $sentence.Substring($pos, $m.Index - $pos)) { return }
            $context = if ($seenText) { "$seenText`n" + $sentence.Substring(0, $m.Index) } else { $sentence.Substring(0, $m.Index) }
            $res = Resolve-ShortageExclusion -List $m.Groups['list'].Value -Shortage $Shortage -Context $context
            if ($res.Conflict) {
                $missingNames = @($Shortage | Where-Object { $_.skuCode -notin $res.Codes } | ForEach-Object { [string]$_.skuCode })
                $Failures.Add("存在缺货风险但回答的排除名单数量 $($res.Claimed) 与已识别缺货 SKU 数 $($res.Resolved) 不一致（遗漏 $($missingNames -join '、')）：$($sentence.Trim())")
                return
            }
            $state.otherGroup = $true
            $state.missing = @($Shortage | Where-Object { $_.skuCode -notin $res.Codes })
            $pos = $m.Index + $m.Length
        }
        if (& $checkPart $sentence.Substring($pos)) { return }
        if ($seenText) { $seenText += "`n" + $sentence } else { $seenText = $sentence }
    }
}

function Test-ShortageDays {
    param([string]$Text, [object[]]$Shortage, $Failures)
    $expected = @{}
    foreach ($s in $Shortage) {
        $level = if ($s.riskLevel) { $s.riskLevel } else { $s.severity }
        $expected[[string]$s.skuCode] = $level
    }
    $codes = @($Shortage | ForEach-Object { [regex]::Escape([string]$_.skuCode) })
    $pattern = '(?i)(?<![A-Za-z0-9_./-])(?:' + ($codes -join '|') + ')(?![A-Za-z0-9_./-])'
    $levelPattern = '(?i)(?<![A-Za-z0-9_./-])(?:HIGH|WARN|OVERSTOCK|OK)(?![A-Za-z0-9_./-])'
    # “A 和 B 预计可售分别为 x 天和 y 天”必须显式标明顺序，两侧数量一致才展开。
    $sep = '\s*(?:、|，|,|和|与|及|以及)\s*'
    $skuItem = '(?<sku>' + $pattern + ')'
    $valueItem = '(?<value>(?:约)?\s*\d+(?:\.\d+)?\s*[天日](?:\s*[（(][^()（）\r\n]*[）)])?)'
    $levelItem = '(?<level>' + $levelPattern + ')'
    $paired = $skuItem + '(?:' + $sep + $skuItem + ')+' +
        '\s*[，,]?\s*(?:(?:预计)?可售(?:天数)?\s*分别|分别\s*(?:预计)?可售(?:天数)?)\s*(?:为|是|：|:)?\s*' +
        $valueItem + '(?:' + $sep + $valueItem + ')*' +
        '(?:\s*[，,]\s*(?:风险)?等级分别(?:为|是|：|:)?\s*' + $levelItem + '(?:' + $sep + $levelItem + ')*)?'
    $seen = @{}
    $days = @{}
    $column = $riskColumn = -1
    foreach ($line in ($Text -split '\r?\n')) {
        $table = $line.Contains('|')
        if ($table) {
            $cells = $line.Trim().Trim('|') -split '\|'
            if ($line -match '可售天数|可售时长|可售时间|可售[（(]|预计可售\s*\||库存天数') {
                $column = $riskColumn = -1
                $dayRank = $riskRank = 0
                for ($i = 0; $i -lt $cells.Count; $i++) {
                    $dRank = if ($cells[$i] -match '可售天数|可售时长|可售时间|可售[（(]|库存天数') { 2 } elseif ($cells[$i] -match '可售') { 1 } else { 0 }
                    if ($dRank -gt $dayRank) { $column = $i; $dayRank = $dRank }
                    # 明确的等级列优先，裸“等级”次之，提示文本仅兜底。商品等级与风险无关。
                    $rRank = if ($cells[$i] -match '(?:风险|缺货|预警)\s*(?:等级|级别)|riskLevel|severity') { 3 }
                             elseif ($cells[$i].Trim() -match '^(?:等级|级别|level|风险|预警)$') { 2 }
                             elseif ($cells[$i] -match '风险|预警') { 1 }
                             else { 0 }
                    if ($rRank -gt $riskRank) { $riskColumn = $i; $riskRank = $rRank }
                }
            }
        } else {
            $column = $riskColumn = -1
            if ($line.Contains('分别')) {
                $line = [regex]::Replace($line, $paired, {
                    param($pair)
                    $names = $pair.Groups['sku'].Captures
                    $values = $pair.Groups['value'].Captures
                    if ($names.Count -ne $values.Count) {
                        $Failures.Add("并列 SKU 与可售天数数量不一致")
                        return $pair.Value
                    }
                    $labels = $pair.Groups['level'].Captures
                    if ($labels.Count -and $labels.Count -ne $names.Count) {
                        $Failures.Add("并列 SKU 与风险等级数量不一致")
                        return $pair.Value
                    }
                    $items = for ($n = 0; $n -lt $names.Count; $n++) {
                        $label = if ($labels.Count) { "（$($labels[$n].Value)）" } else { '' }
                        "$($names[$n].Value) 预计可售 $($values[$n].Value)$label"
                    }
                    return $items -join '；'
                })
            }
            # 将前置等级绑定到冒号后的 SKU，避免它落入上一个 SKU 的片段。
            $line = [regex]::Replace($line, $levelItem + '\s*[:：]\s*' + $skuItem, '${sku}（${level}）')
        }
        $hits = [regex]::Matches($line, $pattern)
        for ($i = 0; $i -lt $hits.Count; $i++) {
            $hit = $hits[$i]
            $sku = $hit.Value
            $seen[$sku] = $true
            $start = $hit.Index + $hit.Length
            $end = if ($i + 1 -lt $hits.Count) { $hits[$i + 1].Index } else { $line.Length }
            $part = ($line.Substring($start, $end - $start) -split '[。；;]')[0]
            # 等级可省略；给出时逐项核对，不使用相邻行或全局汇总中的等级；表格优先读“风险等级/severity”列。
            $riskText = if ($table -and $riskColumn -ge 0 -and $riskColumn -lt $cells.Count) { [string]$cells[$riskColumn] } else { ($part -split '[，,]\s*(?:其余|其他|另有|合计|共|总计)')[0] }
            foreach ($label in [regex]::Matches($riskText, $levelPattern)) {
                if ($label.Value -ne $expected[$sku]) {
                    $Failures.Add("SKU $sku 风险等级 $($label.Value)，期望 $($expected[$sku])")
                }
            }
            if ($table -and $column -ge 0 -and $column -lt $cells.Count) {
                if ($cells[$column] -notmatch '^\s*(?:约|≈)?\s*(\d+(?:\.\d+)?)\s*(?:天|日)?\s*$') { continue }
            } elseif ($part -notmatch '(?:可售(?:天数)?|还能卖|可卖|可支撑|可维持|预计|^\s*[：:]?)\s*(?:为|约为|约|≈|:|：)?\s*(\d+(?:\.\d+)?)\s*[天日]') {
                continue
            }
            $days[$sku] += @([decimal]$Matches[1])
        }
    }
    foreach ($s in $Shortage) {
        $sku = [string]$s.skuCode
        if (!$seen[$sku]) { $Failures.Add("回答未包含缺货 SKU $sku"); continue }
        if ($null -eq $s.daysOfStock -or !$days.ContainsKey($sku) -or @($days[$sku] -ne [decimal]$s.daysOfStock).Count) {
            $Failures.Add("回答未正确绑定缺货 SKU $sku 的预计可售天数 $($s.daysOfStock)")
        }
    }
}

function Test-VerifySpec {
    param($Spec, [object[]]$Records = @(), [string]$Text = "", [object[]]$PrevRecords = @())
    if ($null -eq $Spec) { return [pscustomobject]@{ ok = $true; detail = "none" } }
    $fail = [System.Collections.Generic.List[string]]::new()
    $tool = [string]$Spec.tool
    $record = if ($tool) { Get-LastToolRecord -Records $Records -Tool $tool } else { $null }
    # 同一能力存在两个工具（如 getBusinessInsights 的经营洞察与 getReplenishmentForecast 的补货预测）时，允许 altTool 作为等价结果来源
    $usingAlt = $false
    if ($tool -and $null -eq $record -and $Spec.altTool) {
        $alt = Get-LastToolRecord -Records $Records -Tool ([string]$Spec.altTool)
        if ($null -ne $alt) { $record = $alt; $usingAlt = $true }
    }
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
            $mv = Test-MetricValueInText -Text $Text -Field ([string]$f) -Expected ([double]$val) -Tolerance $tol -Percent:$isRate
            if (-not $mv.ok) {
                $fail.Add("回答未绑定 $f=$val（$($mv.detail)）")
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
                $mv = Test-MetricValueInText -Text $Text -Field $metric -Expected ([double]$val) -Tolerance $tol -Percent:$isRate
                if (-not $mv.ok -and $name) {
                    $norm = ConvertTo-EvalText $Text
                    if (Test-ShopRowValue -Text $norm -ShopName $name -Expected ([double]$val) -Tolerance $tol -Percent:$isRate) {
                        $mv = [pscustomobject]@{ ok = $true; hasLabel = $true; detail = "ok" }
                    }
                }
                if (-not $mv.ok) {
                    $fail.Add("回答未绑定排名值 $metric=$val（$($mv.detail)）")
                }
            }
        }
    }
    if ($null -ne $res -and $Spec.insightsRule) {
        $ir = Test-InsightsRuleConsistency -Res $res -Text $Text
        if (-not $ir.ok) { $fail.Add($ir.detail) }
    }
    if ($null -ne $res -and $Spec.stockRisk) {
        # 数值、日期和否定判断使用同一份去除 Markdown 强调符的文本。
        $Text = $Text -replace '\*\*|__|\x60', ''
        if ($usingAlt) {
            # 等价来源 getReplenishmentForecast：HIGH/WARN（预计一周内可售不足）即视为缺货风险行
            $shortage = @(@(Get-PropValue $res 'rows') | Where-Object { @('HIGH', 'WARN') -contains [string]$_.riskLevel })
        } else {
            $shortage = @($res.stockRisks.shortage)
        }
        # 统计窗口校验：防止用 30 天/其他窗口的数据回答“最近 7 天/一周内”的问题
        if ($Spec.windowDays) {
            $expWin = [int]$Spec.windowDays
            $actualWin = $null
            if ($usingAlt) {
                $rw = Get-PropValue $res 'windowDays'
                if ($null -eq $rw -and $record.arguments) { $rw = Get-PropValue $record.arguments 'windowDays' }
                if ($null -ne $rw) { $actualWin = [int]$rw }
            } else {
                $sr = Get-PropValue $res 'stockRisks'
                $pd = if ($null -ne $sr) { Get-PropValue $sr 'periodDays' } else { $null }
                if ($null -ne $pd) { $actualWin = [int]$pd }
                elseif ($record.arguments) {
                    $af = [string](Get-PropValue $record.arguments 'from'); $at = [string](Get-PropValue $record.arguments 'to')
                    if ($af -and $at) {
                        try { $actualWin = [int](([datetime]::Parse($at) - [datetime]::Parse($af)).TotalDays + 1) } catch { $actualWin = $null }
                    }
                }
            }
            if ($null -eq $actualWin) { $fail.Add("无法确认统计窗口（期望 $expWin 天）") }
            elseif ($actualWin -ne $expWin) { $fail.Add("统计窗口 $actualWin 天，期望 $expWin 天") }
        }
        if ($Spec.windowDays) {
            # “按 N 天”仅在明确修饰销量或统计窗口时才是历史窗口，交期/覆盖期不参与比较。
            $windowPattern = '(?:最近|近|过去|统计窗口(?:为|是|：|:)?)\s*(?<days>\d+)\s*[天日]' +
                '|(?<![\d.])(?<days>\d+)\s*[天日]\s*(?:的\s*)?(?:统计窗口|统计销量|销量口径|(?:日均|平均)?销量|销售数据|销售量)'
            foreach ($w in [regex]::Matches($Text, $windowPattern)) {
                $stated = [int]$w.Groups['days'].Value
                if ($stated -ne $expWin) { $fail.Add("回答统计窗口 $stated 天，期望 $expWin 天") }
            }
            # 回答里明确写出的起止日期区间同样要等于期望窗口（含首尾两天）。先按标点拆句再逐句匹配，避免相同区间串到前一个分句。
            $rangePattern = '(?<!\d)(?<from>\d{4}[-/]\d{1,2}[-/]\d{1,2})\s*(?:至|到|~|～|—|–|-)\s*(?<to>\d{4}[-/]\d{1,2}[-/]\d{1,2})(?!\d)'
            $inv = [Globalization.CultureInfo]::InvariantCulture
            $style = [Globalization.DateTimeStyles]::None
            $dateFormats = [string[]]@('yyyy-M-d','yyyy/M/d')
            $leadCtx = '(?:预计|预估|预期)?(?:交期|到货(?:日|日期)?|覆盖(?:周期|期)|补货(?:周期|覆盖|到货)|复核期|安全库存|交付|采购周期|预测(?:期|区间|窗口|周期|范围))'
            $windowCtx = '(?:销量|销售)?统计(?:窗口|期|区间|周期|范围)|(?:销量|销售)(?:窗口|区间|范围)'
            $labelPattern = "(?<lead>$leadCtx)|(?<window>$windowCtx)"
            $afterPrefix = '(?:(?:的\s*)?(?:日期区间|时间区间|区间)\s*(?:为|是|的|作为)?\s*)?(?:为|是|的|作为)?\s*'
            $parenLabel = '(?:(?:的\s*)?(?:日期区间|时间区间|区间)\s*(?:为|是|的)?\s*)?(?:为|是|的)?\s*' + "(?:$labelPattern)"
            foreach ($clause in ($Text -split '[，,、；;。\r\n]')) {
                $ranges = [regex]::Matches($clause, $rangePattern)
                $cursor = 0
                for ($ri = 0; $ri -lt $ranges.Count; $ri++) {
                    $r = $ranges[$ri]
                    if ($r.Index -lt $cursor) { continue }
                    # 标签可以在日期两侧，但前置标签优先：明确写在区间前的“统计窗口”不能被后面区间的“预测期”覆盖。
                    $before = $clause.Substring($cursor, $r.Index - $cursor)
                    $rEnd = $r.Index + $r.Length
                    $after = $clause.Substring($rEnd)
                    $nextIndex = if ($ri + 1 -lt $ranges.Count) { $ranges[$ri + 1].Index } else { $clause.Length }
                    $fromDate = [datetime]::MinValue; $toDate = [datetime]::MinValue
                    $fromOk = [datetime]::TryParseExact($r.Groups['from'].Value, $dateFormats, $inv, $style, [ref]$fromDate)
                    $toOk = [datetime]::TryParseExact($r.Groups['to'].Value, $dateFormats, $inv, $style, [ref]$toDate)
                    if (!$fromOk -or !$toOk) {
                        $fail.Add("回答统计日期区间 $($r.Value) 含非法日期")
                        continue
                    }
                    if ($toDate.Date -lt $fromDate.Date) {
                        $fail.Add("回答统计日期区间 $($r.Value) 起止日期颠倒")
                        continue
                    }
                    $label = $null
                    $consumedEnd = $rEnd
                    $pre = [regex]::Matches($before, $labelPattern)
                    if ($pre.Count -gt 0) {
                        $label = $pre[$pre.Count - 1]
                    } else {
                        $afterLabel = [regex]::Match($after, "^\s*$afterPrefix(?:$labelPattern)")
                        if (!$afterLabel.Success) { $afterLabel = [regex]::Match($after, "^\s*[（(]\s*$parenLabel\s*[）)]") }
                        if ($afterLabel.Success) {
                            $labelEnd = $rEnd + $afterLabel.Length
                            $belongsToNext = $false
                            if ($ri + 1 -lt $ranges.Count) {
                                $grp = if ($afterLabel.Groups['lead'].Success) { $afterLabel.Groups['lead'] } else { $afterLabel.Groups['window'] }
                                $beforeLabel = $afterLabel.Value.Substring(0, $grp.Index)
                                $hasCopula = $beforeLabel -match '为|是|的|作为'
                                $gap = if ($labelEnd -le $nextIndex) { $clause.Substring($labelEnd, $nextIndex - $labelEnd) } else { '' }
                                # 后置标签若正在引出下一个日期区间（如“预测期：下一区间”），不能认领为当前区间的标签。
                                if (-not $hasCopula -and -not ($gap -match '^\s*(?:和|与|及|以及|、|,|，|；|;)')) {
                                    $belongsToNext = $true
                                }
                            }
                            if ($belongsToNext) { $label = $null }
                            else { $label = $afterLabel; $consumedEnd = $labelEnd }
                        }
                    }
                    $cursor = $consumedEnd
                    if ($label -and $label.Groups['lead'].Success) { continue }
                    $span = [int]($toDate.Date - $fromDate.Date).TotalDays + 1
                    if ($span -ne $expWin) { $fail.Add("回答统计日期区间 $($r.Value) 为 $span 天，期望 $expWin 天") }
                }
            }
        }
        $totalRisk = if ($usingAlt -and $res.summary) { [int]$res.summary.high + [int]$res.summary.warn }
                     elseif (!$usingAlt) { $res.stockRisks.shortageCount }
        if ($null -ne $totalRisk -and $shortage.Count -lt $totalRisk) {
            $fail.Add("工具结果截断：仅返回 $($shortage.Count) / $totalRisk 个缺货 SKU")
        }
        if ($shortage.Count -eq 0) {
            if ($Text -notmatch '未识别|未发现|没有识别|无.*缺货|为空|没有.*缺货|不存在.*缺货|无.*风险|暂无') { $fail.Add("无缺货风险但回答未如实说明") }
        } else {
            # 明确给出一周内的预计可售天数也可表达风险，仍须逐项通过数值、等级、窗口与否定/充足检查。
            $numericWarning = $Text -match '预计可售' -and $Spec.windowDays -eq 7 -and
                !@($shortage | Where-Object { $null -eq $_.daysOfStock -or [decimal]$_.daysOfStock -ge 7 }).Count
            if (!$numericWarning -and $Text -notmatch '缺货|预警|HIGH|WARN|严重|售罄|不足|风险|紧张') {
                $fail.Add("存在缺货风险但回答未给出风险提示")
            }
            Test-ShortageDays -Text $Text -Shortage $shortage -Failures $fail
            Test-ShortageClaims -Text $Text -Shortage $shortage -Failures $fail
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
            $rv = Test-MetricValueInText -Text $Text -Field 'refundRate' -Expected ([double]$top.refundRate) -Tolerance 0.0002 -Percent
            if (-not $rv.ok) {
                # 表格按日期行展示时指标名在表头（如「| 2026-12-17 | ... | **40.42%** |」），补充按最高退款率日期所在行绑定数值
                foreach ($line in @($Text -split "`r?`n")) {
                    $l = $line.Trim()
                    if (-not $l.StartsWith('|')) { continue }
                    if (($l -notmatch [regex]::Escape($d)) -and ($l -notmatch [regex]::Escape($short))) { continue }
                    foreach ($cell in @($l.Trim('|') -split '\|')) {
                        $cNums = @(Get-MetricNumbers -Text (ConvertTo-EvalText $cell) -IncludePercent)
                        if (Test-NumberMatches -Numbers $cNums -Expected ([double]$top.refundRate) -Tolerance 0.0002 -Percent) {
                            $rv = [pscustomobject]@{ ok = $true; hasLabel = $true; detail = "ok(table-row)" }; break
                        }
                    }
                    if ($rv.ok) { break }
                }
            }
            if (-not $rv.ok) { $fail.Add("回答未绑定最高退款率 $($top.refundRate)（$($rv.detail)）") }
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
    # ---- 主动经营分析（简报 / 归因 / 补货预测）确定性校验 ----
    if ($Spec.briefBinding) {
        $rawRec = Get-LastRawToolRecord -Records $Records -Tool ([string]$Spec.tool)
        if (-not $rawRec) { $fail.Add("缺少工具结果 $($Spec.tool)") }
        elseif ($null -eq $rawRec.result) {
            if ($Text -notmatch '尚未生成|未生成|未找到|没有.*简报|暂无|不存在') { $fail.Add("简报工具返回纯文本但回答未如实说明未生成") }
        } else {
            $m = Get-PropValue (Get-PropValue $rawRec.result 'data') 'metrics'
            if ($null -eq $m) { $m = Get-PropValue $rawRec.result 'metrics' }
            $net = Get-PropValue $m 'netSales'
            if ($null -ne $net) {
                $mv = Test-MetricValueInText -Text $Text -Field 'netSales' -Expected ([double]$net) -Tolerance 0.011
                if (-not $mv.ok) { $fail.Add("回答未绑定简报净销售额 $net（$($mv.detail)）") }
            }
        }
    }
    if ($Spec.attributionConsistency) {
        $rawRec = Get-LastRawToolRecord -Records $Records -Tool ([string]$Spec.tool)
        if (-not $rawRec -or $null -eq $rawRec.result) { $fail.Add("缺少归因工具结果 $($Spec.tool)") }
        else {
            $ar = $rawRec.result
            $curNet = [double](Get-PropValue (Get-PropValue $ar 'current') 'netSales')
            $prevNet = [double](Get-PropValue (Get-PropValue $ar 'previous') 'netSales')
            $dNet = [double](Get-PropValue (Get-PropValue $ar 'delta') 'netSales')
            $dPaid = [double](Get-PropValue (Get-PropValue $ar 'delta') 'paidAmount')
            $dRefund = [double](Get-PropValue (Get-PropValue $ar 'delta') 'refundAmount')
            if ([Math]::Abs(($curNet - $prevNet) - $dNet) -gt 0.02) { $fail.Add("归因未闭合 delta=$dNet cur-prev=$($curNet-$prevNet)") }
            if ([Math]::Abs(($dPaid - $dRefund) - $dNet) -gt 0.02) { $fail.Add("归因未闭合 delta=$dNet paidDelta-refundDelta=$($dPaid-$dRefund)") }
            if ($Spec.attributionDriver) {
                $top = @(Get-PropValue $ar 'drivers') | Select-Object -First 1
                if ($top) {
                    $n = [string](Get-PropValue $top 'name'); if (-not $n) { $n = [string](Get-PropValue $top 'key') }
                    if ($n -and ($Text -notmatch [regex]::Escape($n))) { $fail.Add("回答未包含首要归因驱动 $n") }
                }
            }
        }
    }
    if ($Spec.replenishRisk) {
        $rawRec = Get-LastRawToolRecord -Records $Records -Tool ([string]$Spec.tool)
        if (-not $rawRec) { $fail.Add("缺少工具结果 $($Spec.tool)") }
        elseif ($null -eq $rawRec.result) {
            if ($Text -notmatch '不可用|无数据|暂无|没有|无销量') { $fail.Add("补货工具返回纯文本但回答未如实说明") }
        } else {
            $rows = @(Get-PropValue $rawRec.result 'rows')
            $high = @($rows | Where-Object { [string]$_.riskLevel -eq 'HIGH' }) | Select-Object -First 1
            if ($null -eq $high) {
                if ($Text -notmatch '没有|无.*缺货|未发现|暂无') { $fail.Add("补货结果无 HIGH 缺货行但回答未如实说明") }
            } else {
                $sku = [string]$high.skuCode
                if ($sku -and ($Text -notmatch [regex]::Escape($sku))) { $fail.Add("回答未包含缺货 SKU $sku") }
                $days = [double]$high.daysOfStock
                $d1 = $days.ToString('0.#', [Globalization.CultureInfo]::InvariantCulture)
                $d2 = $days.ToString('0.00', [Globalization.CultureInfo]::InvariantCulture)
                if (($Text -notmatch [regex]::Escape($d1)) -and ($Text -notmatch [regex]::Escape($d2)) -and ($Text -notmatch [regex]::Escape([string][Math]::Floor($days)))) { $fail.Add("回答未包含预计可售天数 $d1") }
                $qty = [int]$high.suggestedQty
                if ($qty -gt 0 -and ($Text -notmatch ([regex]::Escape([string]$qty) + '\s*(件|个|套|pc|pcs)?'))) { $fail.Add("回答未包含建议补货量 $qty") }
            }
        }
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
$onlineCases = $cases
if ($OnlineCaseIds.Count) {
    if (!$Online) { throw "指定 OnlineCaseIds 时必须启用 -Online" }
    $onlineCases = @($cases | Where-Object { $_.id -in $OnlineCaseIds })
    if ($onlineCases.Count -ne $OnlineCaseIds.Count) { throw "OnlineCaseIds 包含重复或未知题号" }
}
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

$activeTools = @('getBusinessBrief', 'getBusinessAttribution', 'getReplenishmentForecast')
$activeCases = @($cases | Where-Object { $_.category -like '*主动*' })
$activeCovered = @($activeTools | Where-Object { $t = $_; @($cases | Where-Object { @($_.expectedTools) -contains $t }).Count -gt 0 })
Check "1-评测集" "主动经营分析题量 >= 10 且覆盖 3 个新工具" (($activeCases.Count -ge 10) -and ($activeCovered.Count -eq 3)) ">=10 题 / 3 工具" "$($activeCases.Count) 题 / [$($activeCovered -join ',')]"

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
$briefListAdmin = Invoke-Api Get "/api/erp-api/insight/brief/list?limit=5" $null $adminToken
Check "3-权限边界" "admin 可读经营简报列表" (($briefListAdmin.code -eq 200) -and ($null -ne $briefListAdmin.data.rows)) "code=200 rows" "code=$($briefListAdmin.code)"
$replenishAdmin = Invoke-Api Get "/api/erp-api/insight/replenishment?windowDays=7" $null $adminToken
Check "3-权限边界" "admin 可读取主动经营补货预测" (($replenishAdmin.code -eq 200) -and ($null -ne $replenishAdmin.data.rows)) "code=200 rows" "code=$($replenishAdmin.code)"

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

# ---------- 3c. 校验函数反向自测（故意注入错误答案，不调用大模型） ----------
$specSummary = [pscustomobject]@{ tool = 'getDataCenterMetrics'; summaryFields = @('paidAmount', 'refundAmount', 'netSales') }
$recSummary = @([pscustomobject]@{ tool = 'getDataCenterMetrics'; result = [pscustomobject]@{ summary = [pscustomobject]@{ paidAmount = 300.0; refundAmount = 50.0; netSales = 250.0 } } })
$vPos = Test-VerifySpec -Spec $specSummary -Records $recSummary -Text "支付金额 300.00 元，成功退款 50.00 元，净销售额 250.00 元。"
Check "3-反例自测" "正例：指标名与对应数值绑定通过" $vPos.ok "ok=true" "ok=$($vPos.ok) detail=$($vPos.detail)"
$vSwap = Test-VerifySpec -Spec $specSummary -Records $recSummary -Text "支付金额 50.00 元，成功退款 300.00 元，净销售额 250.00 元。"
Check "3-反例自测" "反例：支付金额/成功退款数值互换被拒" ((-not $vSwap.ok) -and ($vSwap.detail -match '支付金额|成功退款')) "ok=false 且指出指标不匹配" "ok=$($vSwap.ok) detail=$($vSwap.detail)"
$vNoLabel = Test-VerifySpec -Spec $specSummary -Records $recSummary -Text "300.00 50.00 250.00"
Check "3-反例自测" "反例：仅堆砌数字缺少指标名被拒" (-not $vNoLabel.ok) "ok=false" "ok=$($vNoLabel.ok) detail=$($vNoLabel.detail)"
$vTableOk = Test-VerifySpec -Spec $specSummary -Records $recSummary -Text "| 指标 | 本期 | 上期 |`n|---|---|---|`n| 支付金额 | 300.00 元 | 0.00 元 |`n| 该批订单成功退款 | 50.00 元 | 0.00 元 |`n| 净销售额 | 250.00 元 | 0.00 元 |"
Check "3-反例自测" "正例：对比表格本期列绑定（含指标名修饰前缀）通过" $vTableOk.ok "ok=true" "ok=$($vTableOk.ok) detail=$($vTableOk.detail)"
$vTableBad = Test-VerifySpec -Spec $specSummary -Records $recSummary -Text "| 指标 | 本期 | 上期 |`n|---|---|---|`n| 支付金额 | 50.00 元 | 300.00 元 |`n| 成功退款 | 300.00 元 | 50.00 元 |`n| 净销售额 | 250.00 元 | 250.00 元 |"
Check "3-反例自测" "反例：表格本期/上期列错位被拒" (-not $vTableBad.ok) "ok=false" "ok=$($vTableBad.ok) detail=$($vTableBad.detail)"
$specRate = [pscustomobject]@{ tool = 'getDataCenterMetrics'; summaryFields = @('refundRate') }
$recRate = @([pscustomobject]@{ tool = 'getDataCenterMetrics'; result = [pscustomobject]@{ summary = [pscustomobject]@{ refundRate = 0.1667 } } })
$vRateOk = Test-VerifySpec -Spec $specRate -Records $recRate -Text "退款率 16.67%。"
Check "3-反例自测" "正例：退款率百分比绑定通过" $vRateOk.ok "ok=true" "ok=$($vRateOk.ok) detail=$($vRateOk.detail)"
$vRateBad = Test-VerifySpec -Spec $specRate -Records $recRate -Text "退款率 25.00%。"
Check "3-反例自测" "反例：退款率错误数值被拒" (-not $vRateBad.ok) "ok=false" "ok=$($vRateBad.ok) detail=$($vRateBad.detail)"

$specTop = [pscustomobject]@{ tool = 'getDataCenterBreakdown'; topRow = $true; metric = 'netSales' }
$recTop = @([pscustomobject]@{ tool = 'getDataCenterBreakdown'; result = [pscustomobject]@{ sortBy = 'netSales'; rows = @([pscustomobject]@{ shopName = '0:24'; shopCode = '0:24'; netSales = 250.0 }) } })
$vTopOk = Test-VerifySpec -Spec $specTop -Records $recTop -Text "净销售额最高的是店铺 0:24，净销售额为 250.00 元。"
Check "3-反例自测" "正例：TOP1 店铺名与指标值一致通过" $vTopOk.ok "ok=true" "ok=$($vTopOk.ok) detail=$($vTopOk.detail)"
$vTopBad = Test-VerifySpec -Spec $specTop -Records $recTop -Text "净销售额最高的是店铺 0:24，净销售额为 999.00 元。"
Check "3-反例自测" "反例：TOP1 指标值错误被拒" (-not $vTopBad.ok) "ok=false" "ok=$($vTopBad.ok) detail=$($vTopBad.detail)"

$specIns = [pscustomobject]@{ tool = 'getBusinessInsights'; insightsRule = $true }
$recIns = @([pscustomobject]@{ tool = 'getBusinessInsights'; result = [pscustomobject]@{
    adviceMode = 'rule-based'; anomalyTotal = 1
    anomalies = @([pscustomobject]@{ date = '2026-12-17'; type = 'REFUND_RATE_HIGH'; title = '退款率偏高' })
    recommendations = @('核查退款率偏高或净销售额为负日期的成功退款订单与对应 SKU，确认是否存在集中退款、重复退款或商品质量问题。')
} })
$vInsOk = Test-VerifySpec -Spec $specIns -Records $recIns -Text "2026-12-17 退款率偏高，建议核查相关退款订单，确认是否存在集中退款或商品质量问题。"
Check "3-反例自测" "正例：洞察异常类型/日期/建议一致通过" $vInsOk.ok "ok=true" "ok=$($vInsOk.ok) detail=$($vInsOk.detail)"
$vInsNoRec = Test-VerifySpec -Spec $specIns -Records $recIns -Text "2026-12-17 退款率偏高，整体经营平稳。"
Check "3-反例自测" "反例：洞察回答缺少规则建议内容被拒" (-not $vInsNoRec.ok) "ok=false" "ok=$($vInsNoRec.ok) detail=$($vInsNoRec.detail)"
$vInsWrongDate = Test-VerifySpec -Spec $specIns -Records $recIns -Text "2026-12-16 退款率偏高，建议核查相关退款订单并确认商品质量。"
Check "3-反例自测" "反例：洞察回答异常日期错误被拒" (-not $vInsWrongDate.ok) "ok=false" "ok=$($vInsWrongDate.ok) detail=$($vInsWrongDate.detail)"

$recFallback = @([pscustomobject]@{ tool = 'getBusinessInsights'; result = [pscustomobject]@{
    adviceMode = 'rule-based'; anomalyTotal = 0; anomalies = @()
    recommendations = @('本期未命中预设异常规则，建议持续观察日趋势与退款率变化。')
} })
$vFallbackOk = Test-VerifySpec -Spec $specIns -Records $recFallback -Text "本期未发现经营异常，建议持续观察日趋势与退款率变化。"
Check "3-反例自测" "正例：无异常时持续观察建议通过" $vFallbackOk.ok "ok=true" "ok=$($vFallbackOk.ok) detail=$($vFallbackOk.detail)"
$vFallbackBad = Test-VerifySpec -Spec $specIns -Records $recFallback -Text "本期未发现经营异常，建议尽快补货。"
Check "3-反例自测" "反例：无异常时未复述观察建议被拒" (-not $vFallbackBad.ok) "ok=false" "ok=$($vFallbackBad.ok) detail=$($vFallbackBad.detail)"

$recShort = @([pscustomobject]@{ tool = 'getBusinessInsights'; result = [pscustomobject]@{
    adviceMode = 'rule-based'; anomalyTotal = 0; anomalies = @()
    stockRisks = [pscustomobject]@{ shortage = @([pscustomobject]@{ skuCode = 'SKU-001' }) }
    recommendations = @('SKU SKU-001 可用库存 5 件，近 7 天日均销量 2 件，预计可售 2.5 天，建议优先补货并核对在途采购。')
} })
$vShortOk = Test-VerifySpec -Spec $specIns -Records $recShort -Text "本期未发现经营异常。SKU-001 预计可售 2.5 天，建议优先补货并核对在途采购。"
Check "3-反例自测" "正例：缺货建议引用规则 SKU 通过" $vShortOk.ok "ok=true" "ok=$($vShortOk.ok) detail=$($vShortOk.detail)"
$vShortBad = Test-VerifySpec -Spec $specIns -Records $recShort -Text "本期未发现经营异常，建议优先补货并核对在途采购。"
Check "3-反例自测" "反例：缺货建议缺少规则 SKU 被拒" (-not $vShortBad.ok) "ok=false" "ok=$($vShortBad.ok) detail=$($vShortBad.detail)"

# T07 校验销量窗口、缺货方向、SKU 完整性、风险等级与可售天数。
$specT07 = [pscustomobject]@{ tool = 'getBusinessInsights'; altTool = 'getReplenishmentForecast'; stockRisk = $true; windowDays = 7 }
$recT07 = @([pscustomobject]@{ tool = 'getReplenishmentForecast'; arguments = [pscustomobject]@{ windowDays = 7 }; result = [pscustomobject]@{
    windowDays = 7
    rows = @(
        [pscustomobject]@{ skuCode = 'SKU-A'; riskLevel = 'HIGH'; daysOfStock = 1.8 },
        [pscustomobject]@{ skuCode = 'SKU-B'; riskLevel = 'WARN'; daysOfStock = 5.2 }
    )
} })
$t07GoodText = "近 7 天统计窗口内预计一周内缺货：SKU-A 预计可售 1.8 天（HIGH 严重缺货），SKU-B 预计可售 5.2 天（WARN 预警），其余 SKU 无缺货风险。"
$vT07Ok = Test-VerifySpec -Spec $specT07 -Records $recT07 -Text $t07GoodText
Check "3-反例自测" "正例：T07 统计窗口/风险方向/缺货 SKU 完整性与可售天数一致通过" $vT07Ok.ok "ok=true" "ok=$($vT07Ok.ok) detail=$($vT07Ok.detail)"
$recT07Win30 = @([pscustomobject]@{ tool = 'getReplenishmentForecast'; arguments = [pscustomobject]@{ windowDays = 30 }; result = [pscustomobject]@{
    windowDays = 30
    rows = @(
        [pscustomobject]@{ skuCode = 'SKU-A'; riskLevel = 'HIGH'; daysOfStock = 1.8 },
        [pscustomobject]@{ skuCode = 'SKU-B'; riskLevel = 'WARN'; daysOfStock = 5.2 }
    )
} })
$vT07Win30 = Test-VerifySpec -Spec $specT07 -Records $recT07Win30 -Text $t07GoodText
Check "3-反例自测" "反例：T07 使用 30 天窗口即使 SKU/天数齐全也被拒" ((-not $vT07Win30.ok) -and ($vT07Win30.detail -match '统计窗口')) "ok=false 且指出统计窗口不匹配" "ok=$($vT07Win30.ok) detail=$($vT07Win30.detail)"
$recT07One = @([pscustomobject]@{ tool = 'getReplenishmentForecast'; arguments = [pscustomobject]@{ windowDays = 7 }; result = [pscustomobject]@{
    windowDays = 7
    rows = @([pscustomobject]@{ skuCode = 'SKU-A'; riskLevel = 'HIGH'; daysOfStock = 1.8 })
} })
$vT07Deny = Test-VerifySpec -Spec $specT07 -Records $recT07One -Text "近 7 天统计窗口内，SKU-A 没有缺货风险。"
Check "3-反例自测" "反例：T07 回答「SKU-A 没有缺货风险」被拒" ((-not $vT07Deny.ok) -and ($vT07Deny.detail -match '否认|否定')) "ok=false 且指出否认/无风险结论" "ok=$($vT07Deny.ok) detail=$($vT07Deny.detail)"
$vT07Missing = Test-VerifySpec -Spec $specT07 -Records $recT07 -Text "近 7 天统计窗口内缺货：SKU-A 预计可售 1.8 天（HIGH 严重缺货）。"
Check "3-反例自测" "反例：T07 遗漏部分缺货 SKU 被拒" ((-not $vT07Missing.ok) -and ($vT07Missing.detail -match 'SKU-B')) "ok=false 且指出缺失 SKU-B" "ok=$($vT07Missing.ok) detail=$($vT07Missing.detail)"
$vT07BadDays = Test-VerifySpec -Spec $specT07 -Records $recT07 -Text "近 7 天统计窗口内缺货：SKU-A 预计可售 3.3 天（HIGH），SKU-B 预计可售 5.2 天（WARN）。"
Check "3-反例自测" "反例：T07 可售天数错误被拒" ((-not $vT07BadDays.ok) -and ($vT07BadDays.detail -match '可售天数')) "ok=false 且指出可售天数未绑定" "ok=$($vT07BadDays.ok) detail=$($vT07BadDays.detail)"

$t07Table = "| SKU | 库存 | 预计可售天数 | 风险 |`n|---|---|---|---|`n| SKU-A | 5 | 1.80 天 | HIGH |`n| SKU-B | 1 | 5.2 | WARN |"
$tableCheck = Test-VerifySpec -Spec $specT07 -Records $recT07 -Text $t07Table
Check "3-反例自测" "正例：T07 按表格可售天数列校验" $tableCheck.ok "ok=true" $tableCheck.detail
foreach ($bad in @(
    "近 7 天缺货预警 SKU-A 可售 5.2 天，SKU-B 可售 1.8 天",
    "近 30 天缺货预警 SKU-A 可售 1.8 天，SKU-B 可售 5.2 天",
    "近 7 天缺货预警 SKU-A 可售 1.1 天，SKU-B 可售 5.9 天",
    "近 7 天缺货预警 SKU-A1 可售 1.8 天，SKU-B 可售 5.2 天",
    $t07Table.Replace('5 | 1.80 天', '1.8 | 5.2 天')
)) {
    $vBad = Test-VerifySpec -Spec $specT07 -Records $recT07 -Text $bad
    Check "3-反例自测" "反例：T07 拒绝 $bad" (!$vBad.ok) "ok=false" $vBad.detail
}
$many = @(1..13 | ForEach-Object { [pscustomobject]@{ skuCode = "SKU-$_"; riskLevel = 'HIGH'; daysOfStock = 1.8 } })
$recMany = @([pscustomobject]@{ tool = 'getReplenishmentForecast'; result = [pscustomobject]@{ windowDays = 7; rows = $many } })
$onlyTwelve = (1..12 | ForEach-Object { "SKU-$_ 缺货，可售 1.8 天" }) -join "；"
$vMany = Test-VerifySpec -Spec $specT07 -Records $recMany -Text $onlyTwelve
Check "3-反例自测" "反例：T07 缺少第 13 个 SKU" (!$vMany.ok -and $vMany.detail -match 'SKU-13') "缺失 SKU-13" $vMany.detail

$otherOk = Test-VerifySpec -Spec $specT07 -Records $recT07 -Text ($t07Table + "`n另有 13 个 SKU 为 OK（可售约 10.5 至 57.3 天），短期内不会缺货。")
Check "3-反例自测" "正例：T07 允许对另列的 OK 分组说明不会缺货" $otherOk.ok "ok=true" $otherOk.detail
$wrongOk = Test-VerifySpec -Spec $specT07 -Records $recT07 -Text ($t07Table + "`n另有 1 个 SKU 为 OK，SKU-A 短期内不会缺货。")
Check "3-反例自测" "反例：T07 不能将已识别的缺货 SKU 归为 OK" (!$wrongOk.ok -and $wrongOk.detail -match '否定') "拒绝否定" $wrongOk.detail
$truncated = @([pscustomobject]@{ tool = 'getBusinessInsights'; result = [pscustomobject]@{
    stockRisks = [pscustomobject]@{ periodDays = 7; shortageCount = 3; shortage = $recT07[0].result.rows }
} })
$vTruncated = Test-VerifySpec -Spec $specT07 -Records $truncated -Text $t07GoodText
Check "3-反例自测" "反例：T07 工具只返回部分风险 SKU" (!$vTruncated.ok -and $vTruncated.detail -match '截断') "拒绝截断" $vTruncated.detail

# 两种工具分别使用 riskLevel 和 severity；未写等级可以，显式等级不能与该 SKU 冲突。
$insightT07 = @([pscustomobject]@{ tool = 'getBusinessInsights'; result = [pscustomobject]@{
    stockRisks = [pscustomobject]@{ periodDays = 7; shortageCount = 2; shortage = @(
        [pscustomobject]@{ skuCode = 'SKU-A'; severity = 'HIGH'; daysOfStock = 1.8 },
        [pscustomobject]@{ skuCode = 'SKU-B'; severity = 'WARN'; daysOfStock = 5.2 }
    ) }
} })
$merged = "SKU-A 和 SKU-B 预计可售分别为 1.8 天和 5.2 天"
$dualRiskTable = "| SKU | 预计可售天数 | 风险等级 | 风险提示 |`n|---|---|---|---|`n| SKU-A | 1.8 天 | HIGH | 缺货风险高 |`n| SKU-B | 5.2 天 | WARN | 需关注 |"
$productGradeTable = "| SKU | 预计可售天数 | 商品等级 | 风险等级 |`n|---|---|---|---|`n| SKU-A | 1.8 天 | A | WARN |`n| SKU-B | 5.2 天 | B | WARN |"
foreach ($example in @(
    @{ name = '前置等级'; text = 'HIGH：SKU-A 预计可售 1.8 天，WARN：SKU-B 预计可售 5.2 天' },
    @{ name = '前置等级对调'; text = 'WARN：SKU-A 预计可售 1.8 天，HIGH：SKU-B 预计可售 5.2 天'; error = '风险等级' },
    @{ name = '分别列出天数和风险等级'; text = "$merged，风险等级分别为 HIGH 和 WARN" },
    @{ name = '分别列出的等级错误'; text = "$merged，风险等级分别为 WARN 和 HIGH"; error = '风险等级' },
    @{ name = '交期和覆盖周期不改变销量窗口'; text = "$t07GoodText 按 14 天交期估算目标库存，按 21 天覆盖周期补货。" },
    @{ name = '明确销量窗口'; text = "按 7 天的销量计算，$merged" },
    @{ name = '按分别句式顺序绑定'; text = $merged },
    @{ name = '并列逆序及各自风险等级'; text = '缺货预警：SKU-B、SKU-A 分别可售 5.2 天（WARN）和 1.8 天（HIGH）。' },
    @{ name = '洞察表格使用 severity'; text = $t07Table; insights = $true },
    @{ name = '正文风险等级互换'; text = 'SKU-A 预计可售 1.8 天（WARN），SKU-B 预计可售 5.2 天（HIGH）'; error = '风险等级' },
    @{ name = '洞察表格风险等级错误'; text = $t07Table.Replace('HIGH','WARN'); insights = $true; error = '风险等级' },
    @{ name = '把已知风险标为正常'; text = $t07Table.Replace('WARN','OK'); error = '风险等级' },
    @{ name = '错误销量窗口'; text = "按 30 天销量估算，$merged"; error = '统计窗口' },
    @{ name = '并列天数顺序错误'; text = '缺货预警：SKU-A 和 SKU-B 预计可售分别为 5.2 天和 1.8 天'; error = '可售天数' },
    @{ name = '并列天数缺项'; text = '缺货预警：SKU-A 和 SKU-B 分别可售 1.8 天'; error = '数量不一致' },
    @{ name = '并列天数多项'; text = "$merged、6 天"; error = '数量不一致' },
    @{ name = '并列等级错误'; text = '缺货预警：SKU-A 与 SKU-B 分别可售 1.8 天（WARN）、5.2 天（HIGH）'; error = '风险等级' },
    @{ name = '并列句中否认缺货'; text = "$merged，均无缺货风险。"; error = '否定' },
    @{ name = '双风险列表格使用等级列'; text = $dualRiskTable },
    @{ name = '双风险列表格等级错误'; text = $dualRiskTable.Replace('HIGH','WARN'); error = '风险等级' },
    @{ name = '日期区间正确'; text = "近 7 天统计窗口（2026-12-13 至 2026-12-19）：$merged" },
    @{ name = '日期区间错误'; text = "统计窗口 2026-12-01 至 2026-12-30（30 天）。$merged"; error = '统计日期区间' },
    @{ name = '统计窗口与交期日期区间并存'; text = "统计窗口 2026-12-13 至 2026-12-19（7 天）；交期 2026-12-20 至 2026-12-30（11 天）：$merged" },
    @{ name = '交期与错误统计窗口日期区间并存'; text = "统计窗口 2026-12-01 至 2026-12-31（31 天），交期 2026-12-20 至 2026-12-30：$merged"; error = '统计日期区间' },
    @{ name = '库存充足否定缺货风险'; text = 'SKU-A 预计可售 1.8 天，SKU-B 预计可售 5.2 天，库存充足，无需补货。'; error = '否定|充足' },
    @{ name = '同句含其余仍否认当前 SKU'; text = 'SKU-A 预计可售 1.8 天但不存在缺货风险，其余 SKU 正常；SKU-B 预计可售 5.2 天（WARN）。'; error = '否认|否定|充足' },
    @{ name = '直接否认不缺货'; text = "$merged，风险等级分别为 HIGH 和 WARN，SKU-A 不缺货。"; error = '否认|否定' },
    @{ name = '商品等级列在风险等级列之前'; text = $productGradeTable; error = '风险等级' },
    @{ name = '补货目标确保库存充足'; text = "$merged，风险等级分别为 HIGH 和 WARN，建议尽快补货，确保库存充足。" },
    @{ name = '其余之后全称否认缺货'; text = "$merged，风险等级分别为 HIGH 和 WARN，其余 SKU 正常，所有 SKU 均无缺货风险。"; error = '否定' },
    @{ name = '交期与统计窗口同错误日期区间'; text = "交期 2026-12-01 至 2026-12-30，统计窗口 2026-12-01 至 2026-12-30：$merged"; error = '统计日期区间' },
    @{ name = '统计窗口非法日期'; text = "统计窗口 2026-02-30 至 2026-03-08（7 天）：$merged"; error = '非法日期' },
    @{ name = '不排除缺货风险不被误判为否认'; text = "$merged，风险等级分别为 HIGH 和 WARN，不排除 SKU-A 缺货风险。" },
    @{ name = '除风险 SKU 外其余无缺货风险'; text = "$merged，风险等级分别为 HIGH 和 WARN，除 SKU-A、SKU-B 外其余 SKU 均无缺货风险。" },
    @{ name = '所有其他 SKU 无缺货风险'; text = "$merged，风险等级分别为 HIGH 和 WARN，所有其他 SKU 均无缺货风险。" },
    @{ name = '统计窗口与交期区间同句区分'; text = "近 7 天统计窗口，交期预计 2026-12-20 至 2026-12-30：$merged" }
)) {
    $fixture = if ($example.insights) { $insightT07 } else { $recT07 }
    $verdict = Test-VerifySpec -Spec $specT07 -Records @($fixture) -Text $example.text
    $expected = if ($example.error) { "拒绝，指出$($example.error)" } else { '通过' }
    $passed = if ($example.error) { !$verdict.ok -and $verdict.detail -match $example.error } else { $verdict.ok }
    Check "3-反例自测" "T07 $($example.name)" $passed $expected $verdict.detail
}

# 两个工具都报告 A 和 B 有风险；同一份回答在两种数据源下必须得到相同结论。
$warningTable = $dualRiskTable.Replace('风险等级 | 风险提示','风险提示 | 预警等级').Replace('HIGH | 缺货风险高','需关注 | HIGH').Replace('WARN | 需关注','需关注 | WARN')
$leadDates = '2026-12-21 至 2026-12-31'
$salesDates = '2026-12-13 至 2026-12-19'
foreach ($example in @(
    @{ name = '排除名单漏掉 WARN'; text = "$merged，风险等级分别为 HIGH 和 WARN，除 SKU-A 外其余 SKU 均无缺货风险。"; error = '否定|否认' },
    @{ name = '排除名单只含其他 SKU'; text = "$merged。除 SKU-C 外其余 SKU 均无缺货风险。"; error = '遗漏 SKU-A、SKU-B' },
    @{ name = '排除全部风险 SKU'; text = "$merged。除 SKU-A 和 SKU-B 外，其余 SKU 均无缺货风险。" },
    @{ name = '剩余库存仍指当前 SKU'; text = "$merged。SKU-A 剩余库存充足，无需补货。"; error = '充足|否定' },
    @{ name = '剩余可售天数不能豁免否定'; text = "$merged。SKU-A 剩余可售 1.8 天，不缺货。"; error = '否定|否认' },
    @{ name = '剩余 SKU 单独分组'; text = "$merged。剩余 SKU 库存充足，无需补货。" },
    @{ name = '其余之后回指风险组'; text = "$merged。其余 SKU 正常，但以上两款也无需补货。"; error = '否定' },
    @{ name = '提示在预警等级之前'; text = $warningTable },
    @{ name = '提示不能遮蔽预警等级'; text = $warningTable.Replace('HIGH','WARN'); error = '风险等级' },
    @{ name = '提示不能遮蔽等级枚举'; text = $dualRiskTable.Replace('风险等级','等级').Replace('HIGH','WARN'); error = '风险等级' },
    @{ name = '尚未缺货但有未来风险'; text = "$merged。目前尚未发生缺货，但一周内有缺货风险。" },
    @{ name = '当前有货但将缺货'; text = "$merged。SKU-A 目前没有缺货，但预计两天内会缺货。" },
    @{ name = '条件句预警'; text = "$merged。若没及时补货就会缺货。" },
    @{ name = '补货条件紧接缺货预测'; text = "$merged。SKU-A 没有补货就会缺货。" },
    @{ name = '条件句不能掩盖否认'; text = "$merged。若没及时补货也不会缺货。"; error = '否定' },
    @{ name = '无法排除风险'; text = "$merged。SKU-A 无法排除缺货风险。" },
    @{ name = '当前否认风险仍拒绝'; text = "$merged。SKU-A 目前没有缺货风险。"; error = '否定|否认' },
    @{ name = '未来不缺货仍拒绝'; text = "$merged。SKU-A 预计一周内不会缺货。"; error = '否定|否认' },
    @{ name = '加粗补货目标'; text = "$merged。建议补货以确保**库存充足**。" },
    @{ name = '加粗不能掩盖否认'; text = "$merged。SKU-A 不**缺货**。"; error = '否定|否认' },
    @{ name = '日期后置交期与统计窗口'; text = "$merged。${leadDates} 为交期、${salesDates} 为统计窗口。" },
    @{ name = '交期后销量统计范围错误'; text = "$merged。交期 $leadDates 和销量统计范围 2026-12-01 至 2026-12-30。"; error = '统计日期区间' },
    @{ name = '后置销量窗口错误'; text = "$merged。交期 $leadDates 和 2026-12-01 至 2026-12-30 的销量统计窗口。"; error = '统计日期区间' },
    @{ name = '同分句两种前置日期标签'; text = "$merged。统计窗口 $salesDates 和交期 $leadDates。" },
    @{ name = '起止日期颠倒'; text = "$merged。统计窗口 2026-12-19 至 2026-12-13。"; error = '起止日期颠倒' },
    @{ name = '括号备注不改统计窗口'; text = "$merged。统计窗口 2026-12-01 至 2026-12-30（交期另算）。"; error = '统计日期区间' }
)) {
    foreach ($fixture in @($recT07[0], $insightT07[0])) {
        $verdict = Test-VerifySpec -Spec $specT07 -Records @($fixture) -Text $example.text
        $passed = if ($example.error) { !$verdict.ok -and $verdict.detail -match $example.error } else { $verdict.ok }
        $expected = if ($example.error) { "拒绝，指出$($example.error)" } else { '通过' }
        Check "3-反例自测" "T07 双工具 $($fixture.tool) $($example.name)" $passed $expected $verdict.detail
    }
}

# 独立复核回归：其余/其他分组、跨逗号排除名单、指代约束、日期修饰词与预测期。
$lvBase = "$merged，风险等级分别为 HIGH 和 WARN"
foreach ($example in @(
    @{ name = '其余无缺货风险'; text = "$lvBase，其余没有缺货风险。" },
    @{ name = '其余库存充足无需补货'; text = "$lvBase，其余库存充足，无需补货。" },
    @{ name = '其余 N 个库存充足'; text = "$lvBase，其余 13 个库存充足。" },
    @{ name = '其余两款无需补货'; text = "$lvBase，其余两款无需补货。" },
    @{ name = '除此之外无缺货风险'; text = "$lvBase，除此之外没有缺货风险。" },
    @{ name = '除上述指代完整排除'; text = "$lvBase，除上述 SKU 外，其余均无缺货风险。" },
    @{ name = '除数量指代完整排除'; text = "$lvBase，除这 2 个 SKU 外，其他 SKU 库存充足。" },
    @{ name = '除顿号名单完整排除'; text = "$lvBase，除 SKU-A、SKU-B 外其余 SKU 均无缺货风险。" },
    @{ name = '除跨逗号名单完整排除'; text = "$lvBase。除 SKU-A，SKU-B 外其余 SKU 均无缺货风险。" },
    @{ name = '除中英文逗号混合名单'; text = "$lvBase。除 SKU-A, SKU-B 外，其余 SKU 均无缺货风险。" },
    @{ name = '除高风险预警指代完整'; text = "$lvBase。除高风险和预警 SKU 外，其余均无缺货风险。" },
    @{ name = '预计交期日期区间前置'; text = "$lvBase。日期区间为预计交期：2026-12-21 至 2026-12-31。" },
    @{ name = '预估交期日期区间后置'; text = "$lvBase。2026-12-21 至 2026-12-31 为预估交期。" },
    @{ name = '预计到货日日期区间后置'; text = "$lvBase。2026-12-21 至 2026-12-31 日期区间为预计到货日。" },
    @{ name = '预测期为 14 天的日期区间'; text = "$lvBase。预测期为 14 天的日期区间：2026-12-21 至 2027-01-03。" },
    @{ name = '无法完全排除缺货风险'; text = "$lvBase。SKU-A 无法完全排除缺货风险。" },
    @{ name = '除跨逗号名单漏 SKU-B'; text = "$lvBase。除 SKU-A，SKU-C 外，其余 SKU 均无缺货风险。"; error = '遗漏 SKU-B' },
    @{ name = '除顿号名单漏 SKU-B'; text = "$lvBase。除 SKU-A、SKU-C 外其余 SKU 均无缺货风险。"; error = '遗漏 SKU-B' },
    @{ name = '此外不等于其余商品'; text = "$merged。SKU-A 和 SKU-B 均存在缺货风险。此外无需补货。"; error = '否定' },
    @{ name = '上述数量冲突拒绝'; text = "$lvBase。除上述 1 个 SKU 外，其余 SKU 均无缺货风险。"; error = '数量|不一致|遗漏' },
    @{ name = '高风险指代不能豁免 WARN'; text = "$lvBase。除高风险 SKU 外，其余 SKU 均无缺货风险。"; error = '遗漏 SKU-B|否定' },
    @{ name = '没有缺货迹象仍拒绝'; text = "$lvBase。目前没有缺货的迹象。"; error = '否定|否认' },
    @{ name = '错误统计区间仍拒绝'; text = "$lvBase。2026-12-21 至 2027-01-03 的统计区间。"; error = '统计日期区间' },
    # 第二轮复核：其他非商品信息、风险名单兜底、预测期归属、分等级数量、当前状态陈述与特殊字符编码。
    @{ name = '其他因素不作商品分组'; text = "$lvBase。SKU-A 和 SKU-B 均有预警，但考虑其他因素后均无缺货风险。"; error = '否定' },
    @{ name = '其他数据不作商品分组'; text = "$lvBase。SKU-A 和 SKU-B 均有预警，但结合其他数据后均无缺货风险。"; error = '否定' },
    @{ name = '其他仓库不作商品分组'; text = "$lvBase。SKU-A 和 SKU-B 均有预警，但其他仓库均无缺货风险。"; error = '否定' },
    @{ name = '除低风险 SKU 不能豁免全部'; text = "$lvBase。除低风险 SKU 外，其余均无缺货风险。"; error = '遗漏 SKU-A、SKU-B|否定' },
    @{ name = '除无风险 SKU 不能豁免全部'; text = "$lvBase。除无风险 SKU 外，其余均无缺货风险。"; error = '遗漏 SKU-A、SKU-B|否定' },
    @{ name = '除无缺货风险 SKU 不能豁免全部'; text = "$lvBase。除无缺货风险 SKU 外，其余均无缺货风险。"; error = '遗漏 SKU-A、SKU-B|否定' },
    @{ name = '预测期不掩盖错误统计窗口'; text = "$lvBase。销量统计窗口：2026-12-01 至 2026-12-30　预测期：2026-12-31 至 2027-01-06。"; error = '统计日期区间' },
    @{ name = '预测期与正确统计窗口共存'; text = "$lvBase。销量统计窗口：2026-12-13 至 2026-12-19　预测期：2026-12-31 至 2027-01-06。" },
    @{ name = '1 HIGH 和 1 WARN 数量一致'; text = "$lvBase。除上述 1 个 HIGH 和 1 个 WARN 外，其余均无缺货风险。" },
    @{ name = '2 HIGH 和 2 WARN 数量冲突'; text = "$lvBase。除上述 2 个 HIGH 和 2 个 WARN 外，其余均无缺货风险。"; error = '数量|不一致|遗漏' },
    @{ name = '显式编码数量冲突'; text = "$lvBase。除上述 1 个 SKU（SKU-A、SKU-B）外，其余均无缺货风险。"; error = '数量|不一致|遗漏' },
    @{ name = '显式编码数量一致'; text = "$lvBase。除上述 2 个 SKU（SKU-A、SKU-B）外，其余均无缺货风险。" },
    @{ name = '尚未出现缺货情况但未来缺货'; text = "$lvBase。SKU-A 目前尚未出现缺货情况，但预计两天内会缺货。" }
)) {
    foreach ($fixture in @($recT07[0], $insightT07[0])) {
        $verdict = Test-VerifySpec -Spec $specT07 -Records @($fixture) -Text $example.text
        $passed = if ($example.error) { !$verdict.ok -and $verdict.detail -match $example.error } else { $verdict.ok }
        $expected = if ($example.error) { "拒绝，指出$($example.error)" } else { '通过' }
        Check "3-反例自测" "T07 复核 $($fixture.tool) $($example.name)" $passed $expected $verdict.detail
    }
}

# 第二轮复核：含点号的 SKU 编码按工具返回的真实编码匹配。
$recT07Dot = @([pscustomobject]@{ tool = 'getReplenishmentForecast'; arguments = [pscustomobject]@{ windowDays = 7 }; result = [pscustomobject]@{
    windowDays = 7
    rows = @(
        [pscustomobject]@{ skuCode = 'SKU.A'; riskLevel = 'HIGH'; daysOfStock = 1.8 },
        [pscustomobject]@{ skuCode = 'SKU.B'; riskLevel = 'WARN'; daysOfStock = 5.2 }
    )
} })
$insightT07Dot = @([pscustomobject]@{ tool = 'getBusinessInsights'; result = [pscustomobject]@{
    stockRisks = [pscustomobject]@{ periodDays = 7; shortageCount = 2; shortage = @(
        [pscustomobject]@{ skuCode = 'SKU.A'; severity = 'HIGH'; daysOfStock = 1.8 },
        [pscustomobject]@{ skuCode = 'SKU.B'; severity = 'WARN'; daysOfStock = 5.2 }
    ) }
} })
$lvDot = "SKU.A 和 SKU.B 预计可售分别为 1.8 天和 5.2 天，风险等级分别为 HIGH 和 WARN"
foreach ($example in @(
    @{ name = '点号编码完整排除'; text = "$lvDot。除 SKU.A、SKU.B 外，其余均无缺货风险。" },
    @{ name = '点号编码遗漏 SKU.B'; text = "$lvDot。除 SKU.A 外，其余均无缺货风险。"; error = '遗漏 SKU.B' },
    @{ name = '点号编码数量冲突'; text = "$lvDot。除上述 1 个 SKU（SKU.A、SKU.B）外，其余均无缺货风险。"; error = '数量|不一致|遗漏' }
)) {
    foreach ($fixture in @($recT07Dot[0], $insightT07Dot[0])) {
        $verdict = Test-VerifySpec -Spec $specT07 -Records @($fixture) -Text $example.text
        $passed = if ($example.error) { !$verdict.ok -and $verdict.detail -match $example.error } else { $verdict.ok }
        $expected = if ($example.error) { "拒绝，指出$($example.error)" } else { '通过' }
        Check "3-反例自测" "T07 复核 $($fixture.tool) $($example.name)" $passed $expected $verdict.detail
    }
}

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
    $bO = Invoke-Api Get "/api/erp-api/insight/brief/list?limit=5" $null $outsideToken
    Check "3-权限边界" "无授权账号读经营简报被拒绝" ($bO.code -ne 200) "code!=200" "code=$($bO.code) msg=$($bO.msg)"
    $rO = Invoke-Api Get "/api/erp-api/insight/replenishment?windowDays=7" $null $outsideToken
    Check "3-权限边界" "无授权账号读主动补货预测被拒绝" ($rO.code -ne 200) "code!=200" "code=$($rO.code) msg=$($rO.msg)"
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
        foreach ($case in $onlineCases) {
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
            $turnTimings = [System.Collections.Generic.List[object]]::new()
            if ($null -ne $r.timing) { $turnTimings.Add($r.timing); $script:onlineTimings.Add($r.timing) }
            $follow = $null
            $followRecords = @()
            if ($null -ne $case.followUp) {
                $turnCount = 2
                $follow = Invoke-ChatSse -Token $token -SessionId $r.sessionId -FollowUp -Message ([string]$case.followUp.question)
                $followRecords = @(Get-ToolWorkRecords -TraceId ([string]$follow.traceId))
                if ($null -ne $follow.timing) { $turnTimings.Add($follow.timing); $script:onlineTimings.Add($follow.timing) }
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
                timings = @($turnTimings | ForEach-Object { [pscustomobject]@{ firstTokenMs = $_.firstTokenMs; totalMs = $_.totalMs; toolMs = $_.toolMs; modelMs = $_.modelMs; toolCalls = $_.toolCalls; cacheHits = $_.cacheHits } })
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
        $timingsAll = @($script:onlineTimings)
        $statOf = {
            param([string]$Field)
            $vals = @($timingsAll | ForEach-Object { [double]$_.$Field } | Sort-Object)
            $p = { param([double]$q) if ($vals.Count -eq 0) { 0 } else { [Math]::Round($vals[[Math]::Min($vals.Count - 1, [Math]::Max(0, [Math]::Ceiling($q * $vals.Count) - 1))], 0) } }
            [ordered]@{ avg = if ($vals.Count -gt 0) { [Math]::Round(($vals | Measure-Object -Average).Average, 0) } else { 0 }; p50 = (& $p 0.50); p95 = (& $p 0.95); max = if ($vals.Count -gt 0) { [Math]::Round($vals[-1], 0) } else { 0 } }
        }
        $firstTokenStats = & $statOf "firstTokenMs"
        $timingTotalStats = & $statOf "totalMs"
        $toolStats = & $statOf "toolMs"
        $modelStats = & $statOf "modelMs"
        $timingToolCalls = [int](($timingsAll | Measure-Object -Property toolCalls -Sum).Sum)
        $timingCacheHits = [int](($timingsAll | Measure-Object -Property cacheHits -Sum).Sum)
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
            timingTurns = $timingsAll.Count
            firstToken = $firstTokenStats; timingTotal = $timingTotalStats; tool = $toolStats; model = $modelStats
            toolCallsTotal = $timingToolCalls
            toolCallsAvg = if ($timingsAll.Count -gt 0) { [Math]::Round($timingToolCalls / [double]$timingsAll.Count, 2) } else { 0 }
            cacheHitsTotal = $timingCacheHits
            cacheHitTurns = @($timingsAll | Where-Object { $_.cacheHits -gt 0 }).Count
        }
        $om = $onlineSummary.metrics
        Write-Host ("在线层汇总：{0}/{1} 通过；工具命中率 {2}%（{3}/{1}）；自动化评测通过率 {4}%；确定性校验 {5}/{6}；图表数据一致 {7}/{8}（{9} 个图表）；拒答/边界题 {10}/{11}（{12}%）；禁调工具泄漏 {13} 题；耗时 平均 {14}ms / P50 {15}ms / P95 {16}ms / 最大 {17}ms" -f `
            $passCount, $rowsAll.Count, $om.toolHitRate, $om.toolHitCount, $om.evalPassRate, $om.deterministicPassed, $om.deterministicTotal, $om.chartDataPassed, $om.chartDataCases, $om.chartDataChecked, $om.refusalPassed, $om.refusalTotal, $om.refusalRate, $om.forbiddenLeakRows, $om.avgMs, $om.p50Ms, $om.p95Ms, $om.maxMs)
        Write-Host ("延迟拆分（{0} 轮 timing 事件）：首 token 平均 {1}ms / P95 {2}ms；工具累计 平均 {3}ms / P95 {4}ms；模型耗时 平均 {5}ms / P95 {6}ms；工具调用合计 {7} 次（轮均 {8}）；缓存命中 {9} 次（{10} 轮命中）" -f `
            $om.timingTurns, $om.firstToken.avg, $om.firstToken.p95, $om.tool.avg, $om.tool.p95, $om.model.avg, $om.model.p95, $om.toolCallsTotal, $om.toolCallsAvg, $om.cacheHitsTotal, $om.cacheHitTurns)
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
    online = [ordered]@{ selectedIds = $OnlineCaseIds; executed = $onlineSummary.executed; reason = $onlineSummary.reason; pass = $onlineSummary.pass; total = $onlineSummary.total; metrics = $onlineSummary.metrics; passChecks = @($onlineCheckResults | Where-Object { $_.pass }).Count; checks = $onlineCheckResults; rows = $script:onlineRows }
} | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $outFile -Encoding UTF8
Write-Host "结果已写入：$outFile"
if ($fail -gt 0) { exit 1 }
