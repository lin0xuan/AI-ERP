# 回归测试运行器公共函数（dot-source 使用）
# 提供：凭据脱敏、仓库级文件互斥锁、Surefire XML 解析、evaluation 脚本检查行解析。

$script:CommonRepoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent

# ---------------------------------------------------------------------------
# 凭据脱敏：命令行参数展示 / 日志输出前统一调用
# ---------------------------------------------------------------------------
$script:SensitiveArgNames = @(
    '-MysqlPassword', '-Password', '-ApproverPassword', '-FinancePassword',
    '-ScopedPassword', '-OutsiderPassword', '-ApiKey', '-Token', '-Secret',
    '--password', '--pass', '--token', '--secret'
)

function Format-RedactedArgList {
    param([object[]]$Arguments)

    $out = [System.Collections.Generic.List[string]]::new()
    $maskNext = $false
    foreach ($item in @($Arguments)) {
        if ($null -eq $item) { continue }
        $a = [string]$item
        if ($maskNext) {
            $out.Add('***')
            $maskNext = $false
            continue
        }
        $isFlag = $false
        foreach ($s in $script:SensitiveArgNames) {
            if ($a -ieq $s) { $isFlag = $true; break }
        }
        if ($isFlag) {
            $out.Add($a)
            $maskNext = $true
            continue
        }
        $masked = $false
        foreach ($s in $script:SensitiveArgNames) {
            if ($a -imatch ('^' + [regex]::Escape($s) + '[:=].+$')) {
                $out.Add($s + '=***')
                $masked = $true
                break
            }
        }
        if (-not $masked) {
            if ($a -imatch '^(--password|--pass|--token|--secret|password|secret)[:=].+$') {
                $out.Add(($a -replace '[:=].*$', '=***'))
                $masked = $true
            }
        }
        if (-not $masked) { $out.Add($a) }
    }

    $parts = foreach ($a in $out) {
        if ($a -match '\s') { '"' + ($a -replace '"', '\"') + '"' } else { $a }
    }
    return ($parts -join ' ')
}

# 对任意文本做凭据脱敏（用于日志回显/异常信息）
function Protect-LogText {
    param([string]$Text)

    if ([string]::IsNullOrEmpty($Text)) { return $Text }
    $t = $Text
    foreach ($s in $script:SensitiveArgNames) {
        $escaped = [regex]::Escape($s)
        # -Flag value  /  -Flag:value  /  -Flag=value
        $t = [regex]::Replace($t, "($escaped)(\s+|[:=])([^\s`"'<>]+)", '$1$2***', 'IgnoreCase')
        # key=value / key: value 形式的常见凭据键
    }
    $t = [regex]::Replace($t, '(?i)\b(password|passwd|pwd|token|secret|access[_-]?key)(\s*[:=]\s*)([^\s,;''"<>]+)', '$1$2***')
    # URL 中 user:pass@host
    $t = [regex]::Replace($t, '(?i)([a-z][a-z0-9+.-]*://[^:/\s]+):([^@\s/]+)@', '$1:***@')
    return $t
}

# ---------------------------------------------------------------------------
# 仓库级互斥锁（同一仓库目录内 Maven 构建 / 隔离测试环境操作串行）
# ---------------------------------------------------------------------------
function Enter-RepoLock {
    param(
        [string]$Name = 'maven',
        [int]$TimeoutSeconds = 900,
        [string]$RepoRoot = $script:CommonRepoRoot
    )
    $lockDir = Join-Path $RepoRoot '.runtime\locks'
    if (-not (Test-Path -LiteralPath $lockDir)) {
        New-Item -ItemType Directory -Path $lockDir -Force | Out-Null
    }
    $lockPath = Join-Path $lockDir "$Name.lock"
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $announced = $false
    while ($true) {
        try {
            $fs = [System.IO.File]::Open($lockPath, [System.IO.FileMode]::OpenOrCreate, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
            $bytes = [System.Text.Encoding]::UTF8.GetBytes("pid=$PID started=$(Get-Date -Format o)")
            $fs.SetLength(0)
            $fs.Write($bytes, 0, $bytes.Length)
            $fs.Flush()
            return $fs
        }
        catch [System.IO.IOException] {
            if (-not $announced) {
                Write-Host "   [锁] 等待同类操作释放锁（$Name.lock）..."
                $announced = $true
            }
            if ($sw.Elapsed.TotalSeconds -ge $TimeoutSeconds) {
                throw "等待仓库锁 $Name 超时（${TimeoutSeconds}s），锁文件：$lockPath"
            }
            Start-Sleep -Milliseconds 500
        }
    }
}

function Exit-RepoLock {
    param($LockStream)
    if ($null -ne $LockStream) {
        try { $LockStream.Dispose() } catch { }
    }
}

# ---------------------------------------------------------------------------
# Surefire XML：清理、解析、汇总
# ---------------------------------------------------------------------------
function Clear-SurefireReports {
    param([string]$RepoRoot = $script:CommonRepoRoot)

    Get-ChildItem -LiteralPath $RepoRoot -Directory -ErrorAction SilentlyContinue | ForEach-Object {
        $sr = Join-Path $_.FullName 'target\surefire-reports'
        if (Test-Path -LiteralPath $sr) {
            Get-ChildItem -LiteralPath $sr -File -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue
        }
    }
}

function Get-SurefireTestCases {
    param([string]$RepoRoot = $script:CommonRepoRoot)

    $list = [System.Collections.Generic.List[object]]::new()
    $modules = Get-ChildItem -LiteralPath $RepoRoot -Directory -ErrorAction SilentlyContinue
    foreach ($m in $modules) {
        $sr = Join-Path $m.FullName 'target\surefire-reports'
        if (-not (Test-Path -LiteralPath $sr)) { continue }
        $files = Get-ChildItem -LiteralPath $sr -Filter 'TEST-*.xml' -File -ErrorAction SilentlyContinue
        foreach ($f in $files) {
            try {
                [xml]$xml = Get-Content -LiteralPath $f.FullName -Raw -Encoding UTF8
            }
            catch {
                continue
            }
            $suite = $xml.testsuite
            if ($null -eq $suite) { continue }
            foreach ($tc in @($suite.testcase)) {
                if ($null -eq $tc) { continue }
                $status = 'PASS'
                if ($null -ne $tc.failure -or $null -ne $tc.error) { $status = 'FAIL' }
                elseif ($null -ne $tc.skipped) { $status = 'SKIP' }
                $method = [string]$tc.name
                $method = $method -replace '\(\)$', ''
                $list.Add([pscustomobject]@{
                    class  = [string]$tc.classname
                    method = $method
                    status = $status
                    module = $m.Name
                    file   = $f.Name
                })
            }
        }
    }
    return $list
}

function Get-SurefireSummary {
    param([object[]]$TestCases)

    $cases = @($TestCases)
    $failed = @($cases | Where-Object { $_.status -eq 'FAIL' }).Count
    $skipped = @($cases | Where-Object { $_.status -eq 'SKIP' }).Count
    $passed = @($cases | Where-Object { $_.status -eq 'PASS' }).Count
    return [pscustomobject]@{
        total    = $cases.Count
        passed   = $passed
        failed   = $failed
        skipped  = $skipped
        executed = ($passed + $failed)
    }
}

# 按 "类名#方法名" 列表汇总状态；返回 @{ status; detail }
function Resolve-JunitExpectations {
    param(
        [object[]]$TestCases,
        [object[]]$Expectations   # 每项 @{ class=..; method=.. }
    )
    $cases = @($TestCases)
    $mismatch = [System.Collections.Generic.List[string]]::new()
    $missing = [System.Collections.Generic.List[string]]::new()
    $passed = 0; $skipped = 0; $failed = 0
    foreach ($exp in @($Expectations)) {
        $matches = @($cases | Where-Object { $_.class -eq $exp.class -and $_.method -eq $exp.method })
        if ($matches.Count -eq 0) {
            $missing.Add(("{0}#{1}" -f $exp.class, $exp.method))
            continue
        }
        # 同名方法重载/参数化：任意失败即失败，否则全部跳过才跳过
        if (@($matches | Where-Object { $_.status -eq 'FAIL' }).Count -gt 0) { $failed++ }
        elseif (@($matches | Where-Object { $_.status -eq 'PASS' }).Count -gt 0) { $passed++ }
        else { $skipped++ }
    }
    $total = @($Expectations).Count
    $severity = [ordered]@{ PASS = 0; PARTIAL = 1; SKIP = 2; NOT_RUN = 3; FAIL = 4 }
    if ($total -eq 0) {
        return [pscustomobject]@{ status = 'NOT_RUN'; detail = '台账未登记 JUnit 断言'; passed = 0; skipped = 0; failed = 0; missing = @(); total = 0 }
    }
    $status = 'PASS'
    $notes = [System.Collections.Generic.List[string]]::new()
    if ($failed -gt 0) { $status = 'FAIL'; $notes.Add("失败 $failed") }
    if ($passed -gt 0 -and ($failed -gt 0 -or $skipped -gt 0 -or $missing.Count -gt 0)) {
        if ($status -ne 'FAIL') { $status = 'PARTIAL' }
        $notes.Add("通过 $passed/$total")
    }
    if ($passed -eq 0 -and $failed -eq 0) {
        if ($skipped -gt 0) { $status = 'SKIP'; $notes.Add("跳过 $skipped/$total（环境条件不满足）") }
        elseif ($missing.Count -gt 0) { $status = 'NOT_RUN'; $notes.Add("未执行 $($missing.Count)/$total") }
        else { $status = 'NOT_RUN' }
    }
    else {
        if ($skipped -gt 0) { $notes.Add("跳过 $skipped") }
        if ($missing.Count -gt 0) { $notes.Add("未执行 $($missing.Count)") }
    }
    if ($passed -gt 0 -and $status -eq 'PASS') { $notes.Insert(0, "通过 $passed/$total") }
    if ($missing.Count -gt 0) {
        $sample = ($missing | Select-Object -First 3) -join ', '
        $notes.Add("缺失方法: $sample")
    }
    return [pscustomobject]@{
        status  = $status
        detail  = ($notes -join '；')
        passed  = $passed; skipped = $skipped; failed = $failed
        missing = @($missing); total = $total
    }
}

# ---------------------------------------------------------------------------
# 前端 node:test JUnit XML：解析与预期断言汇总
# 结构化报告由 vue3/scripts/run-unit-tests.mjs 生成（--test-reporter=junit），
# 逐个用例区分 PASS / FAIL / SKIP，禁止仅凭测试名称出现在日志中就判 PASS。
# ---------------------------------------------------------------------------
function Get-FrontendTestCases {
    param([string]$ReportPath)

    $list = [System.Collections.Generic.List[object]]::new()
    if (-not $ReportPath -or -not (Test-Path -LiteralPath $ReportPath -PathType Leaf)) { return $list }
    try {
        [xml]$xml = Get-Content -LiteralPath $ReportPath -Raw -Encoding UTF8
    }
    catch {
        return $list
    }
    $nodes = @($xml.SelectNodes('//testcase'))
    foreach ($tc in $nodes) {
        if ($null -eq $tc) { continue }
        $status = 'PASS'
        if ($null -ne $tc.SelectSingleNode('./failure') -or $null -ne $tc.SelectSingleNode('./error')) { $status = 'FAIL' }
        elseif ($null -ne $tc.SelectSingleNode('./skipped')) { $status = 'SKIP' }
        $list.Add([pscustomobject]@{
            name      = [string]$tc.GetAttribute('name')
            classname = [string]$tc.GetAttribute('classname')
            status    = $status
            report    = $ReportPath
        })
    }
    return $list
}

function Get-FrontendSummary {
    param([object[]]$TestCases)
    $cases = @($TestCases)
    return [pscustomobject]@{
        total    = $cases.Count
        passed   = @($cases | Where-Object { $_.status -eq 'PASS' }).Count
        failed   = @($cases | Where-Object { $_.status -eq 'FAIL' }).Count
        skipped  = @($cases | Where-Object { $_.status -eq 'SKIP' }).Count
        executed = @($cases | Where-Object { $_.status -ne 'SKIP' }).Count
    }
}

# 按前端测试名称汇总状态；每个名称必须能在结构化报告中找到真实状态
function Resolve-FrontendExpectations {
    param(
        [object[]]$TestCases,
        [string[]]$ExpectedNames
    )
    $cases = @($TestCases)
    $names = @($ExpectedNames | ForEach-Object { [string]$_ } | Select-Object -Unique)
    $passed = 0; $skipped = 0; $failed = 0; $missing = [System.Collections.Generic.List[string]]::new()
    foreach ($n in $names) {
        $hits = @($cases | Where-Object { $_.name -eq $n })
        if ($hits.Count -eq 0) { $missing.Add($n); continue }
        if (@($hits | Where-Object { $_.status -eq 'FAIL' }).Count -gt 0) { $failed++ }
        elseif (@($hits | Where-Object { $_.status -eq 'PASS' }).Count -gt 0) { $passed++ }
        else { $skipped++ }
    }
    $total = $names.Count
    if ($total -eq 0) { return [pscustomobject]@{ status = 'NOT_RUN'; detail = '未登记前端断言'; passed = 0; skipped = 0; failed = 0; missing = @(); total = 0 } }
    $status = 'PASS'
    $notes = [System.Collections.Generic.List[string]]::new()
    if ($failed -gt 0) { $status = 'FAIL'; $notes.Add("失败 $failed") }
    if ($passed -gt 0 -and ($failed -gt 0 -or $skipped -gt 0 -or $missing.Count -gt 0)) {
        if ($status -ne 'FAIL') { $status = 'PARTIAL' }
    }
    if ($passed -eq 0 -and $failed -eq 0) {
        if ($skipped -gt 0) { $status = 'SKIP'; $notes.Add("跳过 $skipped/$total（环境条件不满足，不等同通过）") }
        elseif ($missing.Count -gt 0) { $status = 'NOT_RUN'; $notes.Add("未执行 $($missing.Count)/$total") }
        else { $status = 'NOT_RUN' }
    }
    else {
        if ($skipped -gt 0) { $notes.Add("跳过 $skipped") }
        if ($missing.Count -gt 0) { $notes.Add("未执行 $($missing.Count)") }
        if ($passed -gt 0) { $notes.Insert(0, "通过 $passed/$total") }
    }
    if ($missing.Count -gt 0) {
        $notes.Add("缺失用例: " + (($missing | Select-Object -First 3) -join ', '))
    }
    return [pscustomobject]@{
        status  = $status
        detail  = ($notes -join '；')
        passed  = $passed; skipped = $skipped; failed = $failed
        missing = @($missing); total = $total
    }
}

# 单条 Bug 回归需要的数据准备计划（纯函数，便于框架自测）
# 规则与 L5 对齐：在线评测题（eval-case）需要 测评目录(import-catalog) + E2E 账号(e2e-closure) + 经营分析演示数据(seed before)。
function Get-BugDataPrepPlan {
    param(
        [object[]]$ScriptChecks = @(),
        [object[]]$EvalChecks = @(),
        [bool]$Online = $false
    )
    $scripts = [System.Collections.Generic.List[string]]::new()
    foreach ($c in @($ScriptChecks)) {
        $s = [string]$c.script
        if ($s -and -not $scripts.Contains($s)) { $scripts.Add($s) }
    }
    if (@($EvalChecks).Count -gt 0 -and $Online -and -not $scripts.Contains('evaluation/ai-eval.ps1')) {
        $scripts.Add('evaluation/ai-eval.ps1')
    }
    $nonMonitor = @($scripts | Where-Object { $_ -ne 'ops/monitor/monitor.ps1' })
    if ($nonMonitor.Count -eq 0) {
        return [pscustomobject]@{ needImport = $false; needActors = $false; needSeed = $false; scripts = @() }
    }
    $needActors = @($scripts | Where-Object { $_ -in @('evaluation/e2e-insight.ps1', 'evaluation/concurrency-stress.ps1', 'evaluation/ai-eval.ps1') }).Count -gt 0
    $needSeed = @($scripts | Where-Object { $_ -in @('evaluation/e2e-insight.ps1', 'evaluation/ai-eval.ps1') }).Count -gt 0
    return [pscustomobject]@{ needImport = $true; needActors = $needActors; needSeed = $needSeed; scripts = @($scripts) }
}

# ---------------------------------------------------------------------------
# 分页验收数据校验（分页基准与框架自测共用）
# 目标：空页、短页、非法/重复 ID、与独立 SQL 期望不一致、采样不足必须判定失败。
# ---------------------------------------------------------------------------
function Get-OrderIdsFromRows {
    param([object[]]$Rows, [string]$Context = '')
    $issues = [System.Collections.Generic.List[string]]::new()
    $ids = [System.Collections.Generic.List[string]]::new()
    $seen = @{}
    $idx = 0
    foreach ($row in @($Rows)) {
        $idx++
        $idText = ''
        if ($null -ne $row -and ($row.PSObject.Properties.Name -contains 'id')) {
            $idText = ([string]$row.id).Trim()
        }
        $num = 0L
        if (-not $idText -or -not [long]::TryParse($idText, [ref]$num) -or $num -le 0) {
            $issues.Add(("{0}第 {1} 行订单 ID 非法：'{2}'" -f $Context, $idx, $idText))
            continue
        }
        if ($seen.ContainsKey($idText)) {
            $issues.Add(("{0}第 {1} 行订单 ID 重复：{2}" -f $Context, $idx, $idText))
            continue
        }
        $seen[$idText] = $true
        $ids.Add($idText)
    }
    return [pscustomobject]@{ ids = @($ids); detail = ($issues -join '；') }
}

function Test-OrderPageRows {
    param($Response, [int]$ExpectedCount = -1, [string]$Context = '分页响应', [long]$ExpectedTotal = -1)
    $issues = [System.Collections.Generic.List[string]]::new()
    if ($null -eq $Response) {
        return [pscustomobject]@{ ok = $false; ids = @(); detail = "$Context 响应为空" }
    }
    $props = @($Response.PSObject.Properties.Name)
    if ($props -notcontains 'code') {
        $issues.Add("$Context 响应缺少 code 字段")
    }
    elseif ([string]$Response.code -ne '200') {
        $issues.Add(("{0} 业务状态码={1} msg={2}" -f $Context, $Response.code, $Response.msg))
    }
    if ($ExpectedTotal -ge 0) {
        if ($props -notcontains 'total') {
            $issues.Add("$Context 响应缺少 total 字段（期望 total=$ExpectedTotal）")
        }
        else {
            $totalText = ([string]$Response.total).Trim()
            $totalNum = 0L
            if (-not [long]::TryParse($totalText, [ref]$totalNum)) {
                $issues.Add("$Context total 非法：'$totalText'（期望 $ExpectedTotal）")
            }
            elseif ($totalNum -ne $ExpectedTotal) {
                $issues.Add("$Context total=$totalNum，期望=$ExpectedTotal")
            }
        }
    }
    $rows = @()
    if ($props -notcontains 'rows') {
        $issues.Add("$Context 响应缺少 rows 字段")
    }
    elseif ($null -ne $Response.rows) {
        $rows = @($Response.rows)
    }
    if ($ExpectedCount -ge 0 -and $rows.Count -ne $ExpectedCount) {
        if ($rows.Count -eq 0 -and $ExpectedCount -gt 0) { $issues.Add("$Context 返回空订单列表（0 行，期望 $ExpectedCount 行）") }
        else { $issues.Add("$Context 返回行数=$($rows.Count)，期望=$ExpectedCount") }
    }
    $idRes = Get-OrderIdsFromRows -Rows $rows -Context ($Context + ' ')
    if ($idRes.detail) { $issues.Add($idRes.detail) }
    return [pscustomobject]@{
        ok     = ($issues.Count -eq 0)
        ids    = @($idRes.ids)
        detail = ($issues -join '；')
    }
}

# 游标分页状态校验：hasMore 必须与剩余订单数一致，nextCursor 必须与 hasMore 对应且指向本页最后一条订单。
# 约定调用方已通过 Test-OrderPageRows 校验响应非空/业务码/rows；本函数独立再做字段完整性保护。
function Test-OrderCursorState {
    param(
        $Response,
        [int]$ExpectedCount,
        [int]$ExpectedTotal,
        [int]$Offset,
        [string]$Context = '游标分页状态'
    )
    $issues = [System.Collections.Generic.List[string]]::new()
    if ($null -eq $Response) {
        return [pscustomobject]@{ ok = $false; detail = "$Context 响应为空" }
    }
    $props = @($Response.PSObject.Properties.Name)
    $actualHasMore = $null
    if ($props -notcontains 'hasMore') {
        $issues.Add("$Context 响应缺少 hasMore 字段")
    }
    else {
        $rawHasMore = $Response.hasMore
        if ($rawHasMore -isnot [bool]) {
            $issues.Add("$Context hasMore 类型非法（期望布尔值，实际='$rawHasMore'）")
        }
        else {
            $actualHasMore = [bool]$rawHasMore
        }
    }
    $expectedHasMore = (($Offset + $ExpectedCount) -lt $ExpectedTotal)
    $remaining = [Math]::Max(0, $ExpectedTotal - $Offset - $ExpectedCount)
    if ($null -ne $actualHasMore -and $actualHasMore -ne $expectedHasMore) {
        $issues.Add(("{0} hasMore={1}，期望={2}（offset={3}，本页={4}，total={5}，剩余={6}）" -f $Context, ([string]$actualHasMore).ToLowerInvariant(), ([string]$expectedHasMore).ToLowerInvariant(), $Offset, $ExpectedCount, $ExpectedTotal, $remaining))
    }
    $nextText = ''
    if ($props -contains 'nextCursor' -and $null -ne $Response.nextCursor) {
        $nextText = ([string]$Response.nextCursor).Trim()
    }
    if ($expectedHasMore) {
        if (-not $nextText) {
            $issues.Add("$Context 仍有后续订单但 nextCursor 为空")
        }
        elseif ($actualHasMore -eq $false) {
            $issues.Add("$Context hasMore=false 但仍有后续订单且返回了 nextCursor（状态矛盾）")
        }
        else {
            $tokenValid = $false
            try {
                $t = $nextText.Replace('-', '+').Replace('_', '/')
                while ($t.Length % 4 -ne 0) { $t += '=' }
                $raw = [System.Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($t))
                $m = [regex]::Match($raw, '^v1\|(\d*)\|([^|]+)$')
                if (-not $m.Success) {
                    $issues.Add("$Context nextCursor 格式非法（应为 v1|epochMs|id）")
                }
                else {
                    $tokenMillis = $m.Groups[1].Value
                    $tokenId = $m.Groups[2].Value.Trim()
                    $lastId = ''
                    $rows = if ($props -contains 'rows' -and $null -ne $Response.rows) { @($Response.rows) } else { @() }
                    if ($rows.Count -gt 0 -and $null -ne $rows[-1] -and ($rows[-1].PSObject.Properties.Name -contains 'id')) {
                        $lastId = ([string]$rows[-1].id).Trim()
                    }
                    $tokenMillisParsed = 0L
                    if ($tokenMillis -and (-not [long]::TryParse($tokenMillis, [ref]$tokenMillisParsed))) {
                        $issues.Add("$Context nextCursor 时间戳非法：'$tokenMillis'")
                    }
                    elseif (-not $lastId -or $tokenId -ne $lastId) {
                        $issues.Add("$Context nextCursor 未指向本页最后一条订单（tokenId=$tokenId，lastId=$lastId）")
                    }
                    else {
                        $tokenValid = $true
                    }
                }
            }
            catch {
                $issues.Add("$Context nextCursor 无法解码：" + ([string]$_.Exception.Message))
            }
            if (-not $tokenValid -and $issues.Count -eq 0) {
                $issues.Add("$Context nextCursor 校验未通过")
            }
        }
    }
    else {
        if ($actualHasMore -eq $true) {
            $issues.Add("$Context 已到末页但 hasMore=true")
        }
        if ($nextText) {
            $issues.Add("$Context 已无后续订单但 nextCursor 非空")
        }
    }
    return [pscustomobject]@{
        ok         = ($issues.Count -eq 0)
        detail     = ($issues -join '；')
        hasMore    = $actualHasMore
        nextCursor = $nextText
    }
}

function Test-OrderIdSequence {
    param([string[]]$Ids, [int]$ExpectedCount, [string]$Context = '订单 ID 序列')
    $issues = [System.Collections.Generic.List[string]]::new()
    $list = @($Ids)
    if ($list.Count -ne $ExpectedCount) {
        $issues.Add(("{0} 实际 {1} 个，期望 {2} 个" -f $Context, $list.Count, $ExpectedCount))
    }
    $seen = @{}
    $idx = 0
    foreach ($raw in $list) {
        $idx++
        $idText = ([string]$raw).Trim()
        $num = 0L
        if (-not $idText -or -not [long]::TryParse($idText, [ref]$num) -or $num -le 0) {
            $issues.Add(("{0} 第 {1} 个 ID 非法：'{2}'" -f $Context, $idx, $idText))
            continue
        }
        if ($seen.ContainsKey($idText)) {
            $issues.Add(("{0} 出现重复订单 ID：{1}" -f $Context, $idText))
            continue
        }
        $seen[$idText] = $true
    }
    return [pscustomobject]@{ ok = ($issues.Count -eq 0); ids = @($list); detail = ($issues -join '；') }
}

function Compare-OrderPageIds {
    param([string[]]$ActualIds, [string[]]$ExpectedIds, [string]$Context = '分页结果')
    $a = @($ActualIds)
    $e = @($ExpectedIds)
    if ($e.Count -eq 0) {
        return [pscustomobject]@{ ok = $false; detail = "$Context 独立 SQL 未返回期望订单 ID，无法确认分页数据" }
    }
    if ($a.Count -eq 0) {
        return [pscustomobject]@{ ok = $false; detail = "$Context 返回空订单列表，期望 $($e.Count) 个订单" }
    }
    if ($a.Count -ne $e.Count) {
        return [pscustomobject]@{ ok = $false; detail = "$Context 返回 $($a.Count) 个订单，独立 SQL 期望 $($e.Count) 个" }
    }
    for ($i = 0; $i -lt $e.Count; $i++) {
        if ([string]$a[$i] -ne [string]$e[$i]) {
            return [pscustomobject]@{ ok = $false; detail = ("$Context 第 $($i + 1) 个 ID 不一致：实际=$($a[$i]) 期望=$($e[$i])") }
        }
    }
    return [pscustomobject]@{ ok = $true; detail = "与独立 SQL 一致（$($e.Count) 条）" }
}

function Get-PaginationCoverageIssues {
    param(
        [int]$Planned,
        [int]$Verified,
        [int]$Failed = 0,
        [int]$SqlFailures = 0,
        [string]$Label = '分页采样'
    )
    $issues = [System.Collections.Generic.List[string]]::new()
    if ($Planned -le 0) {
        $issues.Add(("{0} 计划采样次数必须 >=1（当前={1}）" -f $Label, $Planned))
    }
    if ($Verified -ne $Planned) {
        $issues.Add(("{0} 实际完成校验 {1} 次，计划 {2} 次（请求失败 {3}，独立 SQL 失败 {4}）" -f $Label, $Verified, $Planned, $Failed, $SqlFailures))
    }
    if ($SqlFailures -gt 0) {
        $issues.Add(("{0} 独立 SQL 执行失败 {1} 次" -f $Label, $SqlFailures))
    }
    return @($issues)
}

# Bug 断言总体状态：任何 FAIL 都不得 PASS；全部通过才 PASS
function Resolve-BugOverallStatus {
    param([object[]]$Results)
    $rs = @($Results)
    $total = $rs.Count
    $failN = @($rs | Where-Object { $_.status -eq 'FAIL' }).Count
    $passN = @($rs | Where-Object { $_.status -eq 'PASS' }).Count
    $skipN = @($rs | Where-Object { $_.status -eq 'SKIP' }).Count
    $notRunN = @($rs | Where-Object { $_.status -eq 'NOT_RUN' }).Count
    if ($total -eq 0) { return 'NOT_RUN' }
    if ($failN -gt 0) { return 'FAIL' }
    if ($passN -eq $total) { return 'PASS' }
    if ($passN -gt 0) { return 'PARTIAL' }
    if ($skipN -gt 0 -and $notRunN -eq 0) { return 'SKIP' }
    return 'NOT_RUN'
}

# ---------------------------------------------------------------------------
# e2e / 压测 / ai-eval 脚本输出解析："[PASS] step | name | 期望=... 实际=..."
# ---------------------------------------------------------------------------
function Get-CheckLinesFromLog {
    param([string]$LogPath)

    $results = [System.Collections.Generic.List[object]]::new()
    if (-not (Test-Path -LiteralPath $LogPath)) { return $results }
    $lines = Get-Content -LiteralPath $LogPath -Encoding UTF8 -ErrorAction SilentlyContinue
    foreach ($line in $lines) {
        if ($line -match '^\[(PASS|FAIL)\]\s*([^|]*)\|(.*)$') {
            $tag = $Matches[1]
            $step = $Matches[2].Trim()
            $rest = $Matches[3]
            $name = ($rest -split '\|', 2)[0].Trim()
            $results.Add([pscustomobject]@{ status = $tag; step = $step; name = $name; line = $line })
        }
    }
    return $results
}

# 按脚本 check 名称解析：优先精确匹配，其次包含匹配；返回 PASS/FAIL/NOT_RUN
function Resolve-ScriptCheckFromLog {
    param(
        [object[]]$CheckLines,
        [string]$Name
    )
    $lines = @($CheckLines)
    $hits = @($lines | Where-Object { $_.name -eq $Name })
    if ($hits.Count -eq 0) {
        $hits = @($lines | Where-Object { $_.name -like "*$Name*" -or $Name -like "*$($_.name)*" })
    }
    if ($hits.Count -eq 0) {
        return [pscustomobject]@{ status = 'NOT_RUN'; line = ''; detail = "日志中未找到该检查：$Name" }
    }
    $failed = @($hits | Where-Object { $_.status -eq 'FAIL' })
    if ($failed.Count -gt 0) {
        return [pscustomobject]@{ status = 'FAIL'; line = $failed[0].line; detail = "检查失败：$Name" }
    }
    return [pscustomobject]@{ status = 'PASS'; line = $hits[0].line; detail = "已执行并通过：$Name" }
}