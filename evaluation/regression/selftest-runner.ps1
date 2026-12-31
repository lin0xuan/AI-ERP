# 自动化回归测试框架自身的回归测试（元测试）
#
# 目的：把两轮代码审查发现的“测试框架自身不可靠”问题固化为可重复执行的自动化测试，
#       以后任何 AI 修改 evaluation/regression、前端测试入口或 related guard 时，
#       都能自动验证“没跑测试不能说通过、跑测试不能破坏业务数据、修过的 Bug 必须真能跑”。
#
# 覆盖：
#   1) 隔离护栏矩阵（3306 / 业务库名 / 8088 / 非本机主机 / 隔离标志不能绕过）
#   2) 凭据脱敏（命令行参数回显、日志文本）
#   3) 结果判定纯函数（JUnit / 前端 JUnit XML / Bug 总体状态 / 数据准备计划）
#   4) 仓库级互斥锁（同锁互斥、maven 与 integration-env 两把独立锁可并存）
#   5) 独立 fixture 运行器集成测试：
#      - 脚本退出码 1 但已登记断言都输出 PASS → 整体必须 FAIL
#      - 前端目标用例全部 SKIP + 无关用例 PASS → SKIP（exit 3），不得 PASS
#      - 前端部分通过部分跳过 → PARTIAL（exit 3）；目标用例失败 → FAIL（exit 1）
#      - Maven/npm 不在 PATH → 两步均 FAIL 127 且整体 exit 1（禁止假通过）
#      - 单条 -Bug 模式托管环境 Start→执行→Stop；启动到一半失败也执行 Stop 清理
#      - 两个并发 -Bug 进程通过 integration-env 锁串行执行，事件不交叉
#
# 用法：
#   pwsh -NoProfile -File evaluation/regression/selftest-runner.ps1
#   pwsh -NoProfile -File evaluation/regression/selftest-runner.ps1 -KeepFixtures
# 退出码：0 全部通过；1 存在失败。
param(
    [switch]$KeepFixtures,
    [string]$ReportDir = ""
)

$ErrorActionPreference = 'Continue'
. (Join-Path $PSScriptRoot 'common.ps1')

$repoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$runner = Join-Path $PSScriptRoot 'run-regression.ps1'
$pwshExe = (Get-Process -Id $PID).Path
if (-not $pwshExe) { $pwshExe = 'pwsh' }
if (-not $ReportDir) { $ReportDir = Join-Path $repoRoot 'evaluation/results' }

$startedAt = Get-Date
$stamp = "{0}-{1}-{2}" -f (Get-Date -Format 'yyyyMMdd-HHmmss-fff'), $PID, ([guid]::NewGuid().ToString('N').Substring(0, 6))
$script:tempRoot = Join-Path ([IO.Path]::GetTempPath()) ("erp-regression-selftest-{0}" -f [guid]::NewGuid().ToString('N').Substring(0, 12))
New-Item -ItemType Directory -Force -Path $script:tempRoot | Out-Null
$script:caseResults = [System.Collections.Generic.List[object]]::new()
$script:passCount = 0
$script:failCount = 0
$script:skipCount = 0

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw $Message }
}

function Assert-Equal {
    param($Actual, $Expected, [string]$Message)
    if ("$Actual" -ne "$Expected") { throw ("{0}（期望={1}，实际={2}）" -f $Message, $Expected, $Actual) }
}

function Test-Case {
    param([string]$Name, [scriptblock]$Body)
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        & $Body
        $sw.Stop()
        $script:passCount++
        $script:caseResults.Add([pscustomobject]@{ name = $Name; status = 'PASS'; seconds = [Math]::Round($sw.Elapsed.TotalSeconds, 2); detail = '' })
        Write-Host ("[PASS] {0} ({1}s)" -f $Name, [Math]::Round($sw.Elapsed.TotalSeconds, 2))
    }
    catch {
        $sw.Stop()
        $script:failCount++
        $msg = [string]$_.Exception.Message
        $script:caseResults.Add([pscustomobject]@{ name = $Name; status = 'FAIL'; seconds = [Math]::Round($sw.Elapsed.TotalSeconds, 2); detail = $msg })
        Write-Host ("[FAIL] {0}（{1}s）：{2}" -f $Name, [Math]::Round($sw.Elapsed.TotalSeconds, 2), $msg)
    }
}

function Skip-Case {
    param([string]$Name, [string]$Reason)
    $script:skipCount++
    $script:caseResults.Add([pscustomobject]@{ name = $Name; status = 'SKIP'; seconds = 0; detail = $Reason })
    Write-Host ("[SKIP] {0}：{1}" -f $Name, $Reason)
}

function Invoke-WithEnv {
    param([hashtable]$Values, [scriptblock]$Body)
    $saved = @{}
    foreach ($k in @($Values.Keys)) {
        $saved[$k] = [Environment]::GetEnvironmentVariable($k, 'Process')
        [Environment]::SetEnvironmentVariable($k, $Values[$k], 'Process')
    }
    try {
        $result = & $Body
        return $result
    }
    finally {
        foreach ($k in @($saved.Keys)) {
            [Environment]::SetEnvironmentVariable($k, $saved[$k], 'Process')
        }
    }
}

function New-FixtureRepo {
    param([string]$Name, [object[]]$Bugs)
    $fx = Join-Path $script:tempRoot $Name
    New-Item -ItemType Directory -Force -Path (Join-Path $fx 'evaluation'), (Join-Path $fx 'docs/regression'), (Join-Path $fx 'evaluation/results') | Out-Null
    Copy-Item -LiteralPath $PSScriptRoot -Destination (Join-Path $fx 'evaluation/regression') -Recurse -Force
    $registry = [ordered]@{ schemaVersion = 1; description = 'selftest fixture'; bugs = @($Bugs) }
    $registry | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath (Join-Path $fx 'docs/regression/bug-registry.json') -Encoding UTF8
    & $pwshExe -NoProfile -File (Join-Path $fx 'evaluation/regression/render-registry.ps1') -RepoRoot $fx *> $null
    Assert-Equal $LASTEXITCODE 0 "fixture 台账 render 失败：$fx"
    return $fx
}

function New-BugDef {
    param([string]$Id, [string]$Level, [object[]]$Checks, [string]$Title = 'selftest fixture bug')
    return [ordered]@{
        id        = $Id
        module    = 'selftest'
        title     = $Title
        symptom   = 'selftest fixture symptom'
        trigger   = 'selftest fixture trigger'
        fixCommit = 'working-tree'
        fixedAt   = '2026-12-20'
        level     = $Level
        checks    = @($Checks)
    }
}

function Write-FixtureRuntimeFiles {
    param([string]$Fixture)
    @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
$checkName = '数据库只生成 1 张单据'
if ($env:FAKE_EVENT_LOG) { Add-Content -LiteralPath $env:FAKE_EVENT_LOG -Value ("test-script|run|{0}" -f $PID) -Encoding UTF8 }
if ($env:FAKE_SCRIPT_SLEEP_MS) { Start-Sleep -Milliseconds ([int]$env:FAKE_SCRIPT_SLEEP_MS) }
Write-Output "[PASS] concurrent | 数据库只生成 1 张单据 | 期望=1 实际=1"
if ($env:FAKE_BUG_EXIT) { exit ([int]$env:FAKE_BUG_EXIT) }
exit 0
'@ | Set-Content -LiteralPath (Join-Path $Fixture 'evaluation/concurrency-stress.ps1') -Encoding UTF8

    @'
param([string]$Action = 'Start', [switch]$NoLock, [Parameter(ValueFromRemainingArguments = $true)]$Rest)
if ($env:FAKE_EVENT_LOG) { Add-Content -LiteralPath $env:FAKE_EVENT_LOG -Value ("test-env|{0}" -f $Action) -Encoding UTF8 }
if ($Action -eq 'Start') {
    if ($env:FAKE_START_FAIL -eq '1') { Write-Output 'fixture start failed'; exit 1 }
    if ($env:FAKE_ENV_SLEEP_MS) { Start-Sleep -Milliseconds ([int]$env:FAKE_ENV_SLEEP_MS) }
}
if ($Action -eq 'Stop' -and $env:FAKE_STOP_FAIL -eq '1') { Write-Output 'fixture stop failed'; exit 1 }
exit 0
'@ | Set-Content -LiteralPath (Join-Path $Fixture 'evaluation/regression/test-env.ps1') -Encoding UTF8

    foreach ($prep in @('import-catalog', 'e2e-closure', 'seed-demo-analysis')) {
        @"
param([Parameter(ValueFromRemainingArguments = `$true)]`$Rest)
if (`$env:FAKE_EVENT_LOG) { Add-Content -LiteralPath `$env:FAKE_EVENT_LOG -Value ('prep|$prep') -Encoding UTF8 }
exit 0
"@ | Set-Content -LiteralPath (Join-Path $Fixture "evaluation/$prep.ps1") -Encoding UTF8
    }
}

function Invoke-RunnerFixture {
    param([string]$Fixture, [string[]]$RunnerArgs)
    $log = Join-Path $Fixture ("runner-log-{0}.txt" -f [guid]::NewGuid().ToString('N'))
    $old = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        & $pwshExe -NoProfile -File $runner -RepoRoot $Fixture @RunnerArgs *> $log
        $code = $LASTEXITCODE
    }
    finally { $ErrorActionPreference = $old }
    return [pscustomobject]@{ exitCode = $code; log = $log; text = (Get-Content -LiteralPath $log -Raw -Encoding UTF8 -ErrorAction SilentlyContinue) }
}

function Get-LatestSummary {
    param([string]$Fixture, [string]$ResultsDir)
    $files = @(Get-ChildItem -LiteralPath $ResultsDir -Recurse -Filter 'summary.json' -File -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending)
    if ($files.Count -eq 0) { throw "fixture 未生成 summary.json：$ResultsDir" }
    return (Get-Content -LiteralPath $files[0].FullName -Raw -Encoding UTF8 | ConvertFrom-Json)
}

function Get-EventLog {
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path)) { return @() }
    return @(Get-Content -LiteralPath $Path -Encoding UTF8 | Where-Object { $_ -and $_.Trim() })
}

function Get-FreeTcpPort {
    $l = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, 0)
    $l.Start()
    $port = [int]$l.LocalEndpoint.Port
    $l.Stop()
    return $port
}

function New-PaginationFixture {
    param([string]$Name, [int]$Rows = 1000)
    $fx = Join-Path $script:tempRoot $Name
    New-Item -ItemType Directory -Force -Path (Join-Path $fx 'evaluation'), (Join-Path $fx 'fakebin') | Out-Null
    Copy-Item -LiteralPath $PSScriptRoot -Destination (Join-Path $fx 'evaluation/regression') -Recurse -Force
    Copy-Item -LiteralPath (Join-Path $repoRoot 'evaluation/pagination-benchmark.ps1') -Destination (Join-Path $fx 'evaluation/pagination-benchmark.ps1') -Force
    @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
$sql = [Console]::In.ReadToEnd()
if ($null -eq $sql) { $sql = '' }
$rows = if ($env:FAKE_BENCH_ROWS) { [int]$env:FAKE_BENCH_ROWS } else { 1000 }
$state = $env:FAKE_MYSQL_STATE
$cleaned = ($state -and (Test-Path -LiteralPath $state))
if ($sql -match 'information_schema\.statistics') { Write-Output '1'; exit 0 }
if ($sql -match 'SELECT\s+id\s+FROM\s+o_shop') { Write-Output '1'; exit 0 }
if ($sql -match 'DELETE\s+FROM\s+o_order') {
    if ($state) { Set-Content -LiteralPath $state -Value 'cleaned' -Encoding UTF8 }
    exit 0
}
if ($sql -match 'INSERT\s+INTO\s+o_order') { exit 0 }
if ($sql -match 'BENCH-%' -and $sql -match 'COUNT\s*\(') {
    if ($cleaned) { Write-Output '0' } else { Write-Output "$rows" }
    exit 0
}
if ($sql -match 'SELECT\s+COUNT\(\*\)\s+FROM\s+o_order') { Write-Output "$rows"; exit 0 }
if ($sql -match 'CONCAT\(DATE_FORMAT') {
    if ($env:FAKE_BOUNDARY_SQL_FAIL -eq '1') { exit 1 }
    if ($sql -match 'LIMIT\s+1\s+OFFSET\s+(\d+)') {
        $off = [int]$Matches[1]
        $id = $rows - $off
        Write-Output ("2030-01-01 00:00:00|{0}" -f $id)
        exit 0
    }
    exit 1
}
if ($sql -match 'EXPLAIN\s+ANALYZE') {
    Write-Output '-> Limit/Offset: 10/900 row(s)  (cost=1 rows=10) (actual time=0.1..0.1 rows=10 loops=1)'
    Write-Output '    -> Covering index scan on o_order using idx_order_time_id (reverse)  (cost=1 rows=900) (actual time=0.01..0.1 rows=900 loops=1)'
    exit 0
}
if ($sql -match 'SELECT\s+id\s+FROM\s+o_order' -and $sql -match 'LIMIT\s+(\d+)\s*,\s*(\d+)') {
    $off = [int]$Matches[1]; $lim = [int]$Matches[2]
    for ($i = 0; $i -lt $lim; $i++) {
        $id = $rows - ($off + $i)
        if ($id -ge 1) { Write-Output "$id" }
    }
    exit 0
}
exit 0
'@ | Set-Content -LiteralPath (Join-Path $fx 'fakebin/fake-mysql.ps1') -Encoding UTF8
    @'
@echo off
pwsh -NoProfile -ExecutionPolicy Bypass -File "%~dp0fake-mysql.ps1" %*
'@ | Set-Content -LiteralPath (Join-Path $fx 'fakebin/mysql.cmd') -Encoding ASCII

    @'
param([int]$Port = 18099, [string]$ModeFile = '', [int]$Rows = 1000, [string]$ReadyFile = '')
$ErrorActionPreference = 'Stop'
function Send-Resp($stream, [string]$json) {
    $body = [Text.Encoding]::UTF8.GetBytes($json)
    $head = "HTTP/1.1 200 OK`r`nContent-Type: application/json; charset=utf-8`r`nContent-Length: $($body.Length)`r`nConnection: close`r`n`r`n"
    $hb = [Text.Encoding]::ASCII.GetBytes($head)
    $stream.Write($hb, 0, $hb.Length); $stream.Write($body, 0, $body.Length); $stream.Flush()
}
function New-Tok([int]$Id) {
    $raw = "v1|1893456000000|$Id"
    return [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($raw)).Replace('+', '-').Replace('/', '_').TrimEnd('=')
}
function Dec-Tok([string]$Token) {
    try {
        $t = $Token.Replace('-', '+').Replace('_', '/')
        while ($t.Length % 4 -ne 0) { $t += '=' }
        $raw = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($t))
        $parts = $raw -split '\|'
        if ($parts.Count -ge 3) { return [int]$parts[2] }
    }
    catch { }
    return -1
}
$listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, $Port)
$listener.Start()
if ($ReadyFile) { Set-Content -LiteralPath $ReadyFile -Value 'ready' -Encoding UTF8 }
try {
    while ($true) {
        $client = $listener.AcceptTcpClient()
        try {
            $stream = $client.GetStream(); $stream.ReadTimeout = 5000
            $buf = New-Object System.Collections.Generic.List[byte]
            $one = New-Object byte[] 1
            while ($true) {
                $n = $stream.Read($one, 0, 1)
                if ($n -le 0) { break }
                $buf.Add($one[0])
                $c = $buf.Count
                if ($c -ge 4 -and $buf[$c - 4] -eq 13 -and $buf[$c - 3] -eq 10 -and $buf[$c - 2] -eq 13 -and $buf[$c - 1] -eq 10) { break }
            }
            if ($buf.Count -eq 0) { continue }
            $headText = [Text.Encoding]::ASCII.GetString($buf.ToArray())
            $headLines = $headText -split "`r`n"
            $requestLine = if ($headLines.Count -gt 0) { $headLines[0] } else { '' }
            if (-not $requestLine) { continue }
            $contentLength = 0
            foreach ($hl in $headLines) {
                if ($hl -match '^(?i)Content-Length:\s*(\d+)') { $contentLength = [int]$Matches[1] }
            }
            if ($contentLength -gt 0) {
                $remain = $contentLength
                $tmp = New-Object byte[] 4096
                while ($remain -gt 0) {
                    $n = $stream.Read($tmp, 0, [Math]::Min($tmp.Length, $remain))
                    if ($n -le 0) { break }
                    $remain -= $n
                }
            }
            $mode = 'normal'
            if ($ModeFile -and (Test-Path -LiteralPath $ModeFile)) {
                $m = (Get-Content -LiteralPath $ModeFile -Raw -Encoding UTF8 -ErrorAction SilentlyContinue)
                if ($m) { $mode = $m.Trim() }
            }
            $parts = $requestLine -split ' '
            $rawTarget = if ($parts.Count -ge 2) { $parts[1] } else { '/' }
            $idx = $rawTarget.IndexOf('?')
            $path = if ($idx -ge 0) { $rawTarget.Substring(0, $idx) } else { $rawTarget }
            $query = if ($idx -ge 0) { $rawTarget.Substring($idx + 1) } else { '' }
            $q = @{}
            foreach ($kv in ($query -split '&')) {
                if ($kv) {
                    $p = $kv -split '=', 2
                    $k = [uri]::UnescapeDataString($p[0])
                    $v = if ($p.Count -gt 1) { [uri]::UnescapeDataString($p[1]) } else { '' }
                    $q[$k] = $v
                }
            }
            $obj = $null
            if ($path -eq '/api/sys-api/login') {
                $obj = [ordered]@{ code = 200; msg = 'ok'; token = 'fake-token' }
            }
            elseif ($path -eq '/api/erp-api/order/list') {
                $page = if ($q.ContainsKey('pageNum')) { [int]$q['pageNum'] } else { 1 }
                if ($page -lt 1) { $page = 1 }
                $size = if ($q.ContainsKey('pageSize')) { [int]$q['pageSize'] } else { 10 }
                if ($size -lt 1) { $size = 10 }
                $off = ($page - 1) * $size
                $rowIds = @()
                if ($mode -ne 'empty') {
                    for ($i = 0; $i -lt $size; $i++) {
                        $id = $Rows - ($off + $i)
                        if ($id -ge 1) {
                            if ($mode -eq 'wrong' -and $i -eq 0) { $id = 999999 }
                            $rowIds += $id
                        }
                    }
                }
                if ($mode -eq 'dup' -and $rowIds.Count -ge 2) { $rowIds[1] = $rowIds[0] }
                $outRows = @(); foreach ($rid in $rowIds) { $outRows += [ordered]@{ id = $rid } }
                $respTotal = if ($mode -eq 'bad-total') { 0 } else { $Rows }
                $obj = [ordered]@{ code = 200; msg = 'ok'; rows = $outRows; total = $respTotal }
            }
            elseif ($path -eq '/api/erp-api/order/cursor') {
                $size = if ($q.ContainsKey('pageSize')) { [int]$q['pageSize'] } else { 10 }
                if ($size -lt 1) { $size = 10 }
                $off = 0
                if ($q.ContainsKey('cursor') -and $q['cursor']) {
                    $cid = Dec-Tok $q['cursor']
                    if ($cid -gt 0) { $off = $Rows - $cid + 1 }
                }
                $rowIds = @()
                if ($mode -ne 'empty') {
                    for ($i = 0; $i -lt $size; $i++) {
                        $id = $Rows - ($off + $i)
                        if ($id -ge 1) {
                            if ($mode -eq 'wrong' -and $i -eq 0) { $id = 999999 }
                            $rowIds += $id
                        }
                    }
                }
                if ($mode -eq 'dup' -and $rowIds.Count -ge 2) { $rowIds[1] = $rowIds[0] }
                $outRows = @(); foreach ($rid in $rowIds) { $outRows += [ordered]@{ id = $rid } }
                $realHasMore = ($rowIds.Count -gt 0 -and ($off + $rowIds.Count) -lt $Rows)
                $hasMore = $realHasMore
                $next = if ($realHasMore) { New-Tok ([int]$rowIds[-1]) } else { $null }
                # 反转真实 hasMore 而非恒写 false：避免末页恰好真实 hasMore=false 时随机抽中末页导致状态校验“蒙对”通过（约 25% 概率 flaky）
                if ($mode -eq 'bad-hasmore') { $hasMore = (-not $realHasMore) }
                elseif ($mode -eq 'bad-nextcursor') { $next = $null }
                $tot = $null
                if ($q.ContainsKey('includeTotal') -and $q['includeTotal'] -eq 'true') {
                    $tot = if ($mode -eq 'bad-total') { 0 } else { $Rows }
                }
                $obj = [ordered]@{ code = 200; msg = 'ok'; rows = $outRows; total = $tot; pageSize = $size; hasMore = $hasMore; nextCursor = $next }
            }
            else { $obj = [ordered]@{ code = 404; msg = 'not found' } }
            if ($mode -eq 'no-code' -and $path -like '/api/erp-api/order/*') { $obj.Remove('code') }
            Send-Resp $stream ($obj | ConvertTo-Json -Depth 6 -Compress)
        }
        catch { }
        finally { try { $client.Close() } catch { } }
    }
}
finally { $listener.Stop() }
'@ | Set-Content -LiteralPath (Join-Path $fx 'fake-api.ps1') -Encoding UTF8

    return [pscustomobject]@{
        fixture   = $fx
        script    = (Join-Path $fx 'evaluation/pagination-benchmark.ps1')
        mysqlCmd  = (Join-Path $fx 'fakebin/mysql.cmd')
        apiScript = (Join-Path $fx 'fake-api.ps1')
        port      = (Get-FreeTcpPort)
        modeFile  = (Join-Path $fx 'api-mode.txt')
        stateFile = (Join-Path $fx 'mysql-state.txt')
        readyFile = (Join-Path $fx 'api-ready.txt')
        results   = (Join-Path $fx 'evaluation/results')
        rows      = $Rows
    }
}

function Start-FakePaginationApi {
    param($Fx)
    Set-Content -LiteralPath $Fx.modeFile -Value 'normal' -Encoding UTF8
    Remove-Item -LiteralPath $Fx.readyFile -Force -ErrorAction SilentlyContinue
    $outLog = Join-Path $Fx.fixture 'fake-api.out.log'
    $errLog = Join-Path $Fx.fixture 'fake-api.err.log'
    $proc = Start-Process -FilePath $pwshExe -ArgumentList @('-NoProfile', '-File', $Fx.apiScript, '-Port', "$($Fx.port)", '-ModeFile', $Fx.modeFile, '-Rows', "$($Fx.rows)", '-ReadyFile', $Fx.readyFile) -PassThru -WindowStyle Hidden -RedirectStandardOutput $outLog -RedirectStandardError $errLog
    $deadline = (Get-Date).AddSeconds(10)
    while (-not (Test-Path -LiteralPath $Fx.readyFile)) {
        if ($proc.HasExited) { throw "fake-api 启动失败，exit=$($proc.ExitCode)，err=$(Get-Content -LiteralPath $errLog -Raw -ErrorAction SilentlyContinue)" }
        if ((Get-Date) -gt $deadline) { try { $proc.Kill() } catch { }; throw 'fake-api 启动超时' }
        Start-Sleep -Milliseconds 100
    }
    return $proc
}

function Invoke-PaginationFixture {
    param($Fx, [string]$Mode, [switch]$BoundarySqlFail, [int]$Samples = 4, [int]$DeepSamples = 3)
    Set-Content -LiteralPath $Fx.modeFile -Value $Mode -Encoding UTF8
    Remove-Item -LiteralPath $Fx.stateFile -Force -ErrorAction SilentlyContinue
    $log = Join-Path $Fx.fixture ("pagination-run-{0}.log" -f [guid]::NewGuid().ToString('N'))
    $old = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $exitCode = Invoke-WithEnv @{
            FAKE_BENCH_ROWS = "$($Fx.rows)"; FAKE_MYSQL_STATE = $Fx.stateFile
            FAKE_BOUNDARY_SQL_FAIL = $(if ($BoundarySqlFail) { '1' } else { $null })
            AI_ERP_ISOLATED_TEST_ENV = $null
        } {
            & $pwshExe -NoProfile -File $Fx.script -BaseUrl "http://127.0.0.1:$($Fx.port)" -MysqlPath $Fx.mysqlCmd -MysqlHost '127.0.0.1' -MysqlPort 23316 -MysqlUser 'regtest' -MysqlPassword 'regtest_pw' -Database 'qihang_erp_test' -BenchRows "$($Fx.rows)" -Samples "$Samples" -DeepSamples "$DeepSamples" -PageSize 10 -MaxOffsetRandomP95Ms 0 -MaxOffsetDeepP95Ms 0 -MaxCursorDeepP95Ms 0 *> $log
            $LASTEXITCODE
        }
    }
    finally { $ErrorActionPreference = $old }
    $text = Get-Content -LiteralPath $log -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
    $json = $null
    $jm = [regex]::Match([string]$text, '数据：(.+?\.json)')
    if ($jm.Success) {
        $jp = $jm.Groups[1].Value.Trim()
        if (Test-Path -LiteralPath $jp) { $json = Get-Content -LiteralPath $jp -Raw -Encoding UTF8 | ConvertFrom-Json }
    }
    return [pscustomobject]@{ exitCode = [int]$exitCode; text = [string]$text; json = $json; log = $log }
}

Write-Host "回归测试框架自测开始（fixture 根目录：$script:tempRoot）"
Write-Host ""

# ---------------------------------------------------------------------------
# 1) 隔离护栏矩阵
# ---------------------------------------------------------------------------
Test-Case '环境隔离：护栏矩阵拒绝日常库/端口，允许真正隔离目标' {
    $script:guardScript = Join-Path $PSScriptRoot 'test-guard.ps1'
    function Test-GuardAllow {
        param([string]$BaseUrl, [string]$HostName, [int]$Port, [string]$Db, [string]$IsolatedFlag)
        try {
            Invoke-WithEnv @{ AI_ERP_ISOLATED_TEST_ENV = $IsolatedFlag } {
                . $script:guardScript
                Assert-IsolatedTestEnvironment -ScriptName 'selftest' -BaseUrl $BaseUrl -MysqlHost $HostName -MysqlPort $Port -Database $Db
            } | Out-Null
            return $true
        }
        catch { return $false }
    }
    Assert-True (-not (Test-GuardAllow -BaseUrl 'http://127.0.0.1:8088' -HostName '127.0.0.1' -Port 3306 -Db 'qihang-erp' -IsolatedFlag '')) '3306+qihang-erp+8088(标志关闭) 应拒绝'
    Assert-True (-not (Test-GuardAllow -BaseUrl 'http://127.0.0.1:8088' -HostName '127.0.0.1' -Port 3306 -Db 'qihang-erp' -IsolatedFlag '1')) '3306+业务库+8088(标志开启) 应拒绝'
    Assert-True (-not (Test-GuardAllow -BaseUrl 'http://127.0.0.1:8088' -HostName '127.0.0.1' -Port 23316 -Db 'qihang-erp' -IsolatedFlag '')) '测试端口+业务库名 应拒绝'
    Assert-True (-not (Test-GuardAllow -BaseUrl 'http://127.0.0.1:8088' -HostName '127.0.0.1' -Port 23316 -Db 'qihang-erp' -IsolatedFlag '1')) '隔离标志不能放行业务库名'
    Assert-True (-not (Test-GuardAllow -BaseUrl 'http://127.0.0.1:8088' -HostName '127.0.0.1' -Port 23316 -Db 'qihang_erp_test' -IsolatedFlag '1')) '隔离标志不能放行 HTTP 8088 日常后端'
    Assert-True (-not (Test-GuardAllow -BaseUrl 'http://127.0.0.1:18088' -HostName '10.0.0.8' -Port 23316 -Db 'qihang_erp_test' -IsolatedFlag '')) '非本机 MySQL 未声明隔离标志应拒绝'
    Assert-True (Test-GuardAllow -BaseUrl 'http://127.0.0.1:18088' -HostName '127.0.0.1' -Port 23316 -Db 'qihang_erp_test' -IsolatedFlag '') '本地独立端口+_test 库+18088 应允许'
    Assert-True (Test-GuardAllow -BaseUrl 'http://127.0.0.1:18088' -HostName '10.0.0.8' -Port 23316 -Db 'ci_e2e' -IsolatedFlag '1') '远端隔离实例+标志应允许'
}

# ---------------------------------------------------------------------------
# 2) 凭据脱敏
# ---------------------------------------------------------------------------
Test-Case '凭据脱敏：命令行参数与日志文本均不泄露密码' {
    $shown = Format-RedactedArgList @('-BaseUrl', 'http://127.0.0.1:18088', '-MysqlPassword', 'SuperSecret_123', '--token=abc987', '--password:p@ss')
    Assert-True ($shown -notmatch 'SuperSecret_123') "命令行回显泄露密码：$shown"
    Assert-True ($shown -notmatch 'abc987') "命令行回显泄露 --token：$shown"
    Assert-True ($shown -notmatch 'p@ss') "命令行回显泄露 --password=：$shown"
    $logText = Protect-LogText 'java -Ddb.password=TopSecret99 -Durl=mysql://user:Passw0rd@127.0.0.1:23316/x -MysqlPassword AnotherSecret'
    Assert-True ($logText -notmatch 'TopSecret99') "日志脱敏遗漏 password=：$logText"
    Assert-True ($logText -notmatch 'Passw0rd') "日志脱敏遗漏 URL 中密码：$logText"
    Assert-True ($logText -notmatch 'AnotherSecret') "日志脱敏遗漏 -MysqlPassword：$logText"
}

# ---------------------------------------------------------------------------
# 3) 结构化报告与结果状态纯函数
# ---------------------------------------------------------------------------
Test-Case '前端 JUnit XML 解析与逐用例状态（SKIP/PARTIAL/FAIL/NOT_RUN）' {
    $xmlPath = Join-Path $script:tempRoot 'frontend-cases.xml'
    @'
<?xml version="1.0" encoding="utf-8"?>
<testsuites>
  <testsuite name="fake">
    <testcase name="pass case" classname="fake"/>
    <testcase name="skip case" classname="fake"><skipped type="skipped" message="true"/></testcase>
    <testcase name="failed case" classname="fake"><failure message="boom">boom</failure></testcase>
  </testsuite>
</testsuites>
'@ | Set-Content -LiteralPath $xmlPath -Encoding UTF8
    $cases = @(Get-FrontendTestCases -ReportPath $xmlPath)
    $sum = Get-FrontendSummary $cases
    Assert-Equal $sum.total 3 '前端用例总数'
    Assert-Equal $sum.passed 1 '前端通过数'
    Assert-Equal $sum.skipped 1 '前端跳过数'
    Assert-Equal $sum.failed 1 '前端失败数'
    Assert-Equal (Resolve-FrontendExpectations -TestCases $cases -ExpectedNames @('skip case')).status 'SKIP' '目标用例全跳过应判 SKIP'
    Assert-Equal (Resolve-FrontendExpectations -TestCases $cases -ExpectedNames @('pass case', 'skip case')).status 'PARTIAL' '部分通过部分跳过应判 PARTIAL'
    Assert-Equal (Resolve-FrontendExpectations -TestCases $cases -ExpectedNames @('failed case', 'pass case')).status 'FAIL' '含失败应判 FAIL'
    Assert-Equal (Resolve-FrontendExpectations -TestCases $cases -ExpectedNames @('missing case')).status 'NOT_RUN' '缺失用例应判 NOT_RUN'
    Assert-True ((Get-FrontendTestCases -ReportPath (Join-Path $script:tempRoot 'not-exists.xml')).Count -eq 0) '报告不存在应返回空'
    Assert-Equal (Get-FrontendTestCases -ReportPath $xmlPath | Where-Object { $_.name -eq 'failed case' }).status 'FAIL' '失败用例解析错误'
}

Test-Case 'JUnit 与 Bug 总体状态：零执行/全跳过/部分通过/脚本失败' {
    $jcases = @(
        [pscustomobject]@{ class = 'C'; method = 'm1'; status = 'PASS' },
        [pscustomobject]@{ class = 'C'; method = 'm2'; status = 'SKIP' },
        [pscustomobject]@{ class = 'C'; method = 'm3'; status = 'FAIL' }
    )
    Assert-Equal (Resolve-JunitExpectations -TestCases $jcases -Expectations @(@{ class = 'C'; method = 'm2' })).status 'SKIP' 'JUnit 目标全跳过应判 SKIP'
    Assert-Equal (Resolve-JunitExpectations -TestCases $jcases -Expectations @(@{ class = 'C'; method = 'm1' }, @{ class = 'C'; method = 'm2' })).status 'PARTIAL' 'JUnit 部分通过部分跳过应判 PARTIAL'
    Assert-Equal (Resolve-JunitExpectations -TestCases $jcases -Expectations @(@{ class = 'C'; method = 'm3' }, @{ class = 'C'; method = 'm1' })).status 'FAIL' 'JUnit 含失败应判 FAIL'
    Assert-Equal (Resolve-JunitExpectations -TestCases $jcases -Expectations @(@{ class = 'C'; method = 'missing' })).status 'NOT_RUN' 'JUnit 缺失应判 NOT_RUN'

    $st = { param($statuses) Resolve-BugOverallStatus -Results @($statuses | ForEach-Object { [pscustomobject]@{ status = $_ } }) }
    Assert-Equal (& $st @('PASS', 'PASS')) 'PASS' '全部 PASS 应判 PASS'
    Assert-Equal (& $st @('PASS', 'PASS', 'FAIL')) 'FAIL' '存在 FAIL 必须判 FAIL（即使断言 PASS）'
    Assert-Equal (& $st @('PASS', 'SKIP')) 'PARTIAL' '部分通过部分跳过应判 PARTIAL'
    Assert-Equal (& $st @('SKIP', 'SKIP')) 'SKIP' '全部跳过应判 SKIP'
    Assert-Equal (& $st @('NOT_RUN', 'SKIP')) 'NOT_RUN' '含未执行应判 NOT_RUN'
    Assert-Equal (& $st @()) 'NOT_RUN' '零断言应判 NOT_RUN'
}

Test-Case '分页验收纯函数：空页/短页/非法ID/重复ID/期望不一致/采样不足均拒绝' {
    $emptyResp = [pscustomobject]@{ code = 200; rows = @(); total = 1000 }
    $rEmpty = Test-OrderPageRows -Response $emptyResp -ExpectedCount 10 -Context '空页'
    Assert-True (-not $rEmpty.ok) '空订单列表即使 code=200 也必须失败'
    Assert-True ($rEmpty.detail -match '空订单列表|0 行') "空页失败原因应明确：$($rEmpty.detail)"

    $shortRows = @(1..5 | ForEach-Object { [pscustomobject]@{ id = $_ } })
    $rShort = Test-OrderPageRows -Response ([pscustomobject]@{ code = 200; rows = $shortRows }) -ExpectedCount 10
    Assert-True (-not $rShort.ok) '不足 PageSize 的短页必须失败'

    $dupRows = @(1..10 | ForEach-Object { [pscustomobject]@{ id = if ($_ -eq 2) { 1 } else { $_ } } })
    $rDup = Test-OrderPageRows -Response ([pscustomobject]@{ code = 200; rows = $dupRows }) -ExpectedCount 10
    Assert-True (-not $rDup.ok -and $rDup.detail -match '重复') "页内重复 ID 必须失败：$($rDup.detail)"

    $badRows = @(1..10 | ForEach-Object { [pscustomobject]@{ id = if ($_ -eq 3) { 'abc' } else { $_ } } })
    $rBad = Test-OrderPageRows -Response ([pscustomobject]@{ code = 200; rows = $badRows }) -ExpectedCount 10
    Assert-True (-not $rBad.ok -and $rBad.detail -match '非法') "非法 ID 必须失败：$($rBad.detail)"

    $goodRows = @(1..10 | ForEach-Object { [pscustomobject]@{ id = (11 - $_) } })
    $rGood = Test-OrderPageRows -Response ([pscustomobject]@{ code = 200; rows = $goodRows }) -ExpectedCount 10
    Assert-True ($rGood.ok -and $rGood.ids.Count -eq 10) "完整合法页应通过：$($rGood.detail)"
    $rNoCode = Test-OrderPageRows -Response ([pscustomobject]@{ rows = $goodRows; total = 1000 }) -ExpectedCount 10
    Assert-True (-not $rNoCode.ok -and $rNoCode.detail -match '缺少 code') "缺少业务 code 字段必须失败：$($rNoCode.detail)"
    $rBadCode = Test-OrderPageRows -Response ([pscustomobject]@{ code = 500; rows = $goodRows; total = 1000 }) -ExpectedCount 10 -ExpectedTotal 1000
    Assert-True (-not $rBadCode.ok -and $rBadCode.detail -match '业务状态码=500') "业务 code!=200 必须失败：$($rBadCode.detail)"
    $rBadTotal = Test-OrderPageRows -Response ([pscustomobject]@{ code = 200; rows = $goodRows; total = 0 }) -ExpectedCount 10 -ExpectedTotal 1000
    Assert-True (-not $rBadTotal.ok -and $rBadTotal.detail -match 'total=0，期望=1000') "OFFSET total 与真实总数不一致必须失败：$($rBadTotal.detail)"
    $rGoodTotal = Test-OrderPageRows -Response ([pscustomobject]@{ code = 200; rows = $goodRows; total = 1000 }) -ExpectedCount 10 -ExpectedTotal 1000
    Assert-True ($rGoodTotal.ok) "code=200、total 正确且行数/ID 合法应通过：$($rGoodTotal.detail)"

    $tok = { param([int]$Id) [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("v1|1893456000000|$Id")).Replace('+', '-').Replace('/', '_').TrimEnd('=') }
    $curRows = @(10..1 | ForEach-Object { [pscustomobject]@{ id = $_ } })
    $curOk = Test-OrderCursorState -Response ([pscustomobject]@{ code = 200; rows = $curRows; hasMore = $true; nextCursor = (& $tok 1) }) -ExpectedCount 10 -ExpectedTotal 1000 -Offset 0
    Assert-True $curOk.ok "非末页 hasMore=true 且 nextCursor 指向末行应通过：$($curOk.detail)"
    $curBadMore = Test-OrderCursorState -Response ([pscustomobject]@{ code = 200; rows = $curRows; hasMore = $false; nextCursor = (& $tok 1) }) -ExpectedCount 10 -ExpectedTotal 1000 -Offset 0
    Assert-True (-not $curBadMore.ok -and $curBadMore.detail -match 'hasMore=false，期望=true') "仍有后续订单但 hasMore=false 必须失败：$($curBadMore.detail)"
    $curNoNext = Test-OrderCursorState -Response ([pscustomobject]@{ code = 200; rows = $curRows; hasMore = $true; nextCursor = $null }) -ExpectedCount 10 -ExpectedTotal 1000 -Offset 0
    Assert-True (-not $curNoNext.ok -and $curNoNext.detail -match 'nextCursor 为空') "hasMore=true 但缺少 nextCursor 必须失败：$($curNoNext.detail)"
    $curBadToken = Test-OrderCursorState -Response ([pscustomobject]@{ code = 200; rows = $curRows; hasMore = $true; nextCursor = (& $tok 9) }) -ExpectedCount 10 -ExpectedTotal 1000 -Offset 0
    Assert-True (-not $curBadToken.ok -and $curBadToken.detail -match '未指向本页最后一条订单') "nextCursor 未指向本页末行必须失败：$($curBadToken.detail)"
    $curLastOk = Test-OrderCursorState -Response ([pscustomobject]@{ code = 200; rows = $curRows; hasMore = $false; nextCursor = $null }) -ExpectedCount 10 -ExpectedTotal 1000 -Offset 990
    Assert-True $curLastOk.ok "末页 hasMore=false 且 nextCursor=null 应通过：$($curLastOk.detail)"
    $curLastBad = Test-OrderCursorState -Response ([pscustomobject]@{ code = 200; rows = $curRows; hasMore = $false; nextCursor = (& $tok 1) }) -ExpectedCount 10 -ExpectedTotal 1000 -Offset 990
    Assert-True (-not $curLastBad.ok -and $curLastBad.detail -match 'nextCursor 非空') "末页 hasMore=false 但 nextCursor 非空必须失败：$($curLastBad.detail)"
    $curMissingMore = Test-OrderCursorState -Response ([pscustomobject]@{ code = 200; rows = $curRows; nextCursor = $null }) -ExpectedCount 10 -ExpectedTotal 1000 -Offset 0
    Assert-True (-not $curMissingMore.ok -and $curMissingMore.detail -match '缺少 hasMore') "缺少 hasMore 字段必须失败：$($curMissingMore.detail)"

    Assert-True (-not (Compare-OrderPageIds -ActualIds $rEmpty.ids -ExpectedIds $rEmpty.ids).ok) '实际与期望都为空时也不能判一致'
    Assert-True (-not (Compare-OrderPageIds -ActualIds @('10','9') -ExpectedIds @('10','8')).ok) 'ID 顺序/内容不一致必须失败'
    Assert-True ((Compare-OrderPageIds -ActualIds @('10','9') -ExpectedIds @('10','9')).ok) '完全一致的 ID 序列应通过'

    $seqDup = Test-OrderIdSequence -Ids @('10','9','9','7') -ExpectedCount 4
    Assert-True (-not $seqDup.ok -and $seqDup.detail -match '重复') '连续翻页出现重复订单必须失败'
    $seqMiss = Test-OrderIdSequence -Ids @('10','9','7') -ExpectedCount 4
    Assert-True (-not $seqMiss.ok) '连续翻页少于计划条数（漏单）必须失败'

    $covBad = @(Get-PaginationCoverageIssues -Planned 8 -Verified 5 -Failed 3 -SqlFailures 3 -Label '游标深分页')
    Assert-True ($covBad.Count -ge 2 -and (($covBad -join ' ') -match '实际完成校验 5 次，计划 8 次') -and (($covBad -join ' ') -match 'SQL 执行失败 3 次')) "采样不足/SQL失败必须生成问题：$($covBad -join '；')"
    $covOk = @(Get-PaginationCoverageIssues -Planned 8 -Verified 8 -Failed 0 -SqlFailures 0 -Label '游标深分页')
    Assert-True ($covOk.Count -eq 0) "完整采样不应报问题：$($covOk -join '；')"
    $covZero = @(Get-PaginationCoverageIssues -Planned 0 -Verified 0 -Failed 0 -SqlFailures 0 -Label 'OFFSET 随机页')
    Assert-True ($covZero.Count -gt 0 -and (($covZero -join ' ') -match '计划采样次数必须 >=1')) "Planned=0 即使 Verified=0 也必须报问题：$($covZero -join '；')"
}

Test-Case '在线 eval-case 单条评测：数据准备计划覆盖目录/账号/演示数据' {
    $evalChecks = @([pscustomobject]@{ type = 'eval-case'; id = 'W02' })
    $p1 = Get-BugDataPrepPlan -ScriptChecks @() -EvalChecks $evalChecks -Online $true
    Assert-True $p1.needImport '在线 eval-case 必须准备测评目录/订单'
    Assert-True $p1.needActors '在线 eval-case 必须准备 E2E 账号'
    Assert-True $p1.needSeed '在线 eval-case 必须准备经营分析演示数据'
    Assert-True ($p1.scripts -contains 'evaluation/ai-eval.ps1') '在线 eval-case 应纳入 ai-eval 数据准备计划'
    $p2 = Get-BugDataPrepPlan -ScriptChecks @() -EvalChecks $evalChecks -Online $false
    Assert-True (-not $p2.needImport -and -not $p2.needActors -and -not $p2.needSeed) '离线态无需为在线题准备数据'
    $p3 = Get-BugDataPrepPlan -ScriptChecks @([pscustomobject]@{ script = 'evaluation/concurrency-stress.ps1' }) -EvalChecks @() -Online $false
    Assert-True ($p3.needImport -and $p3.needActors -and -not $p3.needSeed) '并发压测准备目录+账号，不准备分析演示数据'
    $p4 = Get-BugDataPrepPlan -ScriptChecks @([pscustomobject]@{ script = 'ops/monitor/monitor.ps1' }) -EvalChecks @() -Online $false
    Assert-True (-not $p4.needImport -and -not $p4.needActors -and -not $p4.needSeed) 'monitor-only 不应触发造数'
}

# ---------------------------------------------------------------------------
# 4) 仓库级互斥锁
# ---------------------------------------------------------------------------
Test-Case '并发互斥锁：同名锁互斥，maven 与 integration-env 独立' {
    $lockRoot = Join-Path $script:tempRoot 'locktest'
    New-Item -ItemType Directory -Force -Path $lockRoot | Out-Null
    $lock1 = Enter-RepoLock -Name 'maven' -TimeoutSeconds 3 -RepoRoot $lockRoot
    Assert-True ($null -ne $lock1) '首次获取 maven 锁失败'
    $blocked = $false
    try { $null = Enter-RepoLock -Name 'maven' -TimeoutSeconds 1 -RepoRoot $lockRoot }
    catch { $blocked = $true }
    Assert-True $blocked '持锁期间第二个 maven 获取者应立即被互斥（超时）'
    $lock2 = $null
    try {
        $lock2 = Enter-RepoLock -Name 'integration-env' -TimeoutSeconds 2 -RepoRoot $lockRoot
        Assert-True ($null -ne $lock2) 'integration-env 锁应与 maven 锁相互独立'
    }
    finally {
        Exit-RepoLock $lock2
        Exit-RepoLock $lock1
    }
    $lock3 = Enter-RepoLock -Name 'maven' -TimeoutSeconds 2 -RepoRoot $lockRoot
    Assert-True ($null -ne $lock3) '释放后应可重新获取 maven 锁'
    Exit-RepoLock $lock3
}

# ---------------------------------------------------------------------------
# 5) fixture 运行器集成测试（Windows：托管隔离环境路径可执行）
# ---------------------------------------------------------------------------
if ($IsWindows) {
    $runtimeBug = New-BugDef -Id 'BUG-901' -Level 'L4' -Title 'selftest: 脚本断言全 PASS 但进程失败' -Checks @(
        [ordered]@{ type = 'script'; script = 'evaluation/concurrency-stress.ps1'; name = '数据库只生成 1 张单据' }
    )

    Test-Case 'fixture 运行器：脚本退出码 1 但断言 PASS → 整体 FAIL（exit 1）' {
        $fx = New-FixtureRepo -Name 'script-exit-fail' -Bugs @($runtimeBug)
        Write-FixtureRuntimeFiles $fx
        $events = Join-Path $fx 'events.log'
        $results = Join-Path $fx 'out-results'
        $r = Invoke-WithEnv @{ FAKE_EVENT_LOG = $events; AI_ERP_ISOLATED_TEST_ENV = $null; FAKE_BUG_EXIT = '1'; FAKE_START_FAIL = $null; FAKE_SCRIPT_SLEEP_MS = $null } {
            Invoke-RunnerFixture -Fixture $fx -RunnerArgs @('-Bug', 'BUG-901', '-ResultsDir', $results)
        }
        Assert-Equal $r.exitCode 1 '脚本退出 1 时运行器 exit 必须为 1'
        $sum = Get-LatestSummary -Fixture $fx -ResultsDir $results
        Assert-Equal $sum.result 'FAIL' '总体结果必须 FAIL'
        $scriptAssertions = @($sum.assertions | Where-Object { $_.type -eq 'script' })
        $stepAssertions = @($sum.assertions | Where-Object { $_.type -eq 'step' -and $_.status -eq 'FAIL' })
        Assert-True ($scriptAssertions.Count -eq 1 -and $scriptAssertions[0].status -eq 'PASS') 'fixture 前提：登记断言确实解析为 PASS'
        Assert-True ($stepAssertions.Count -ge 1) '脚本进程失败必须单独登记为 step FAIL'
        $ev = Get-EventLog $events
        Assert-True ($ev -contains 'test-env|Start' -and $ev -contains 'test-env|Stop') '单条 Bug 结束必须停止隔离环境（Start/Stop 均出现）'
    }

    Test-Case 'fixture 运行器：托管环境启动半途失败 → 仍执行 Stop 且整体 FAIL' {
        $fx = New-FixtureRepo -Name 'start-fail-cleanup' -Bugs @($runtimeBug)
        Write-FixtureRuntimeFiles $fx
        $events = Join-Path $fx 'events.log'
        $results = Join-Path $fx 'out-results'
        $r = Invoke-WithEnv @{ FAKE_EVENT_LOG = $events; AI_ERP_ISOLATED_TEST_ENV = $null; FAKE_START_FAIL = '1'; FAKE_BUG_EXIT = $null; FAKE_SCRIPT_SLEEP_MS = $null } {
            Invoke-RunnerFixture -Fixture $fx -RunnerArgs @('-Bug', 'BUG-901', '-ResultsDir', $results)
        }
        Assert-Equal $r.exitCode 1 '启动失败必须 exit 1'
        $ev = Get-EventLog $events
        Assert-True ($ev -contains 'test-env|Start') '应尝试过启动环境'
        Assert-True ($ev -contains 'test-env|Stop') '启动半途失败也必须在 finally 中执行 Stop 清理'
        Assert-True (-not ($ev | Where-Object { $_ -like 'test-script|*' })) '环境未就绪不得执行业务断言脚本'
        $sum = Get-LatestSummary -Fixture $fx -ResultsDir $results
        Assert-Equal $sum.result 'FAIL' '启动失败总体必须 FAIL'
    }

    Test-Case 'fixture 运行器：业务通过但停止隔离环境失败 → 控制台/JSON/退出码全部 FAIL' {
        $fx = New-FixtureRepo -Name 'stop-env-fail' -Bugs @($runtimeBug)
        Write-FixtureRuntimeFiles $fx
        $events = Join-Path $fx 'events.log'
        $results = Join-Path $fx 'out-results'
        $r = Invoke-WithEnv @{ FAKE_EVENT_LOG = $events; AI_ERP_ISOLATED_TEST_ENV = $null; FAKE_BUG_EXIT = $null; FAKE_START_FAIL = $null; FAKE_STOP_FAIL = '1'; FAKE_SCRIPT_SLEEP_MS = $null; FAKE_ENV_SLEEP_MS = $null } {
            Invoke-RunnerFixture -Fixture $fx -RunnerArgs @('-Bug', 'BUG-901', '-ResultsDir', $results)
        }
        Assert-Equal $r.exitCode 1 '停止环境失败时进程退出码必须为 1'
        $sum = Get-LatestSummary -Fixture $fx -ResultsDir $results
        Assert-Equal $sum.result 'FAIL' '停止环境失败时 JSON result 必须为 FAIL（不能沿用清理前的 PASS）'
        Assert-True ($sum.failed -ge 1) "JSON failed 计数必须 >=1，实际：$($sum.failed)"
        $stopStep = @($sum.steps | Where-Object { $_.name -eq '停止隔离测试环境' -and $_.status -eq 'FAIL' })
        Assert-True ($stopStep.Count -eq 1) '必须登记「停止隔离测试环境」FAIL 步骤'
        Assert-True ($r.text -match '结果：FAIL') "控制台结果必须显示 FAIL；日志尾部：`n$($r.text.Substring([Math]::Max(0, $r.text.Length - 800)))"
        Assert-True ($r.text -notmatch '结果：PASS') '控制台不得残留 PASS 汇总'
    }

    $junitBug = New-BugDef -Id 'BUG-903' -Level 'L3' -Title 'selftest: JUnit 部分跳过应为 PARTIAL' -Checks @(
        [ordered]@{ type = 'junit'; class = 'com.example.JunitFixtureTest'; method = 'partialPass' },
        [ordered]@{ type = 'junit'; class = 'com.example.JunitFixtureTest'; method = 'partialSkip' }
    )
    function New-JunitPartialFixture {
        param([string]$Name)
        $fx = New-FixtureRepo -Name $Name -Bugs @($junitBug)
        Write-FixtureRuntimeFiles $fx
        $javaDir = Join-Path $fx 'erp-api/src/test/java/com/example'
        New-Item -ItemType Directory -Force -Path $javaDir | Out-Null
        @'
package com.example;
class JunitFixtureTest {
    @Test
    void partialPass() { }
    @Test
    void partialSkip() { }
}
'@ | Set-Content -LiteralPath (Join-Path $javaDir 'JunitFixtureTest.java') -Encoding UTF8
        $xmlPath = Join-Path $fx 'fake-surefire.xml'
        @'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="com.example.JunitFixtureTest" tests="2" skipped="1" failures="0" errors="0">
  <testcase name="partialPass" classname="com.example.JunitFixtureTest" time="0.001"/>
  <testcase name="partialSkip" classname="com.example.JunitFixtureTest" time="0"><skipped message="requires-case-sensitive-mysql"/></testcase>
</testsuite>
'@ | Set-Content -LiteralPath $xmlPath -Encoding UTF8
        $binDir = Join-Path $fx 'fakebin'
        New-Item -ItemType Directory -Force -Path $binDir | Out-Null
        @'
@echo off
if not exist "erp-api\target\surefire-reports" mkdir "erp-api\target\surefire-reports"
copy /Y "%FAKE_SUREFIRE_XML%" "erp-api\target\surefire-reports\TEST-com.example.JunitFixtureTest.xml" >nul
exit /b 0
'@ | Set-Content -LiteralPath (Join-Path $binDir 'mvn.cmd') -Encoding ASCII
        return [pscustomobject]@{ fixture = $fx; xml = $xmlPath; bin = $binDir }
    }

    Test-Case 'fixture 运行器：JUnit 一条 PASS + 一条 SKIP（Maven exit=0）→ PARTIAL（exit 3），不得误判 FAIL' {
        $jf = New-JunitPartialFixture -Name 'junit-partial-skip'
        $results = Join-Path $jf.fixture 'out-results'
        $r = Invoke-WithEnv @{
            PATH = "$($jf.bin);$env:PATH"; FAKE_SUREFIRE_XML = $jf.xml
            AI_ERP_ISOLATED_TEST_ENV = $null; FAKE_BUG_EXIT = $null; FAKE_START_FAIL = $null; FAKE_STOP_FAIL = $null
            FAKE_SCRIPT_SLEEP_MS = $null; FAKE_ENV_SLEEP_MS = $null
        } {
            Invoke-RunnerFixture -Fixture $jf.fixture -RunnerArgs @('-Bug', 'BUG-903', '-ResultsDir', $results)
        }
        Assert-Equal $r.exitCode 3 "部分通过部分跳过应 exit 3（PARTIAL）；日志尾部：`n$($r.text.Substring([Math]::Max(0, $r.text.Length - 1500)))"
        $sum = Get-LatestSummary -Fixture $jf.fixture -ResultsDir $results
        Assert-Equal $sum.result 'PARTIAL' 'JSON 结果必须为 PARTIAL'
        $junit = @($sum.assertions | Where-Object { $_.type -eq 'junit' })
        Assert-True ($junit.Count -eq 2) "应登记 2 条 JUnit 断言，实际：$($junit.Count)"
        Assert-True (@($junit | Where-Object { $_.status -eq 'PASS' }).Count -eq 1) 'partialPass 应为 PASS'
        Assert-True (@($junit | Where-Object { $_.status -eq 'SKIP' }).Count -eq 1) 'partialSkip 应为 SKIP'
        Assert-True (@($sum.assertions | Where-Object { $_.type -eq 'step' -and $_.status -eq 'FAIL' }).Count -eq 0) 'Maven exit=0 时不得把 PARTIAL/SKIP 误登记为 step FAIL'
    }

    Test-Case 'fixture 运行器：单条 -Bug 正常执行完成必须关闭托管环境并 PASS' {
        $fx = New-FixtureRepo -Name 'bug-normal-stop' -Bugs @($runtimeBug)
        Write-FixtureRuntimeFiles $fx
        $events = Join-Path $fx 'events.log'
        $results = Join-Path $fx 'out-results'
        $r = Invoke-WithEnv @{ FAKE_EVENT_LOG = $events; AI_ERP_ISOLATED_TEST_ENV = $null; FAKE_BUG_EXIT = $null; FAKE_START_FAIL = $null; FAKE_SCRIPT_SLEEP_MS = $null } {
            Invoke-RunnerFixture -Fixture $fx -RunnerArgs @('-Bug', 'BUG-901', '-ResultsDir', $results)
        }
        Assert-Equal $r.exitCode 0 "正常 Bug 回归应 exit 0；日志尾部：`n$($r.text.Substring([Math]::Max(0, $r.text.Length - 800)))"
        $ev = Get-EventLog $events
        $idxStart = [Array]::IndexOf($ev, 'test-env|Start')
        $idxScript = -1
        for ($i = 0; $i -lt $ev.Count; $i++) { if ($ev[$i] -like 'test-script|*') { $idxScript = $i; break } }
        $idxStop = [Array]::IndexOf($ev, 'test-env|Stop')
        Assert-True ($idxStart -ge 0 -and $idxScript -gt $idxStart -and $idxStop -gt $idxScript) "事件顺序应为 Start → 执行 → Stop，实际：$($ev -join ' , ')"
        $sum = Get-LatestSummary -Fixture $fx -ResultsDir $results
        Assert-Equal $sum.result 'PASS' '单条 Bug 正常应 PASS'
    }

    $frontBugChecks = @(
        [ordered]@{ type = 'frontend'; file = 'vue3/tests/printProtocol.test.ts'; name = '目标用例A' },
        [ordered]@{ type = 'frontend'; file = 'vue3/tests/printProtocol.test.ts'; name = '目标用例B' }
    )
    $frontBug = New-BugDef -Id 'BUG-902' -Level 'L1' -Title 'selftest: 前端目标用例状态' -Checks $frontBugChecks
    function New-FrontendFixture {
        param([string]$Name)
        $fx = New-FixtureRepo -Name $Name -Bugs @($frontBug)
        New-Item -ItemType Directory -Force -Path (Join-Path $fx 'vue3/tests'), (Join-Path $fx 'vue3/scripts') | Out-Null
        "// 目标用例A`n// 目标用例B`n" | Set-Content -LiteralPath (Join-Path $fx 'vue3/tests/printProtocol.test.ts') -Encoding UTF8
        '{"name":"fixture-vue3","private":true,"scripts":{"test:unit":"node scripts/fake-test.mjs"}}' | Set-Content -LiteralPath (Join-Path $fx 'vue3/package.json') -Encoding UTF8
        @'
import { writeFileSync, mkdirSync } from 'node:fs'
import { dirname } from 'node:path'
const p = process.env.AI_ERP_FRONTEND_JUNIT_REPORT
if (!p) { console.error('missing AI_ERP_FRONTEND_JUNIT_REPORT'); process.exit(2) }
mkdirSync(dirname(p), { recursive: true })
const mode = process.env.FAKE_FRONTEND_MODE || 'skip'
const tc = (name, body = '') => `<testcase name="${name}" classname="fake">${body}</testcase>`
const skip = '<skipped type="skipped" message="true"/>'
const fail = '<failure message="expected failure">expected failure</failure>'
let cases = tc('无关用例')
if (mode === 'skip') cases += tc('目标用例A', skip) + tc('目标用例B', skip)
else if (mode === 'partial') cases += tc('目标用例A') + tc('目标用例B', skip)
else if (mode === 'fail') cases += tc('目标用例A', fail) + tc('目标用例B')
else cases += tc('目标用例A') + tc('目标用例B')
writeFileSync(p, `<?xml version="1.0" encoding="utf-8"?><testsuites><testsuite name="fake">${cases}</testsuite></testsuites>`, 'utf8')
'@ | Set-Content -LiteralPath (Join-Path $fx 'vue3/scripts/fake-test.mjs') -Encoding UTF8
        return $fx
    }

    $l1JunitMethods = @(
        'pageOrderFromPageQueryIsWrittenIntoPagedSql',
        'multipleOrdersKeepGivenColumnAndDirection',
        'existingOrderByInOriginalSqlIsNotDuplicated',
        'unsafeOrderColumnIsIgnored',
        'qualifiedColumnAliasIsAllowed',
        'pageWithoutOrdersIsUnchangedExceptLimit',
        'orderTimeTieBreakUsesIdDescForStablePaging',
        'shallowOrderPageKeepsPlainLimitButDeepPageUsesDeferredJoin',
        'deepPageWithJoinExpressionOrExplicitOrderFallsBackToPlainLimit'
    )
    $l1FrontendNames = @(
        '批量打印：明细为空时顶层 status=success 不能绕过单据校验',
        '批量打印：明细为空时顶层 taskStatus=printed 也继续等待',
        '批量打印：只返回部分单据成功时继续等待',
        '批量打印：同一单据重复成功不能顶替缺失单据',
        '上一批任务的迟到打印通知不能误判为当前任务成功',
        '批量打印：请求的同批单据与当前任务不匹配时忽略'
    )
    $l1JunitBug = New-BugDef -Id 'BUG-072' -Level 'L1' -Title 'selftest: L1 后端登记断言（9 条）' -Checks @(
        $l1JunitMethods | ForEach-Object { [ordered]@{ type = 'junit'; class = 'com.aierp.erp.config.MyBatisPaginationInterceptorTest'; method = $_ } }
    )
    $l1FrontBug = New-BugDef -Id 'BUG-040' -Level 'L1' -Title 'selftest: L1 前端登记断言（6 条）' -Checks @(
        $l1FrontendNames | ForEach-Object { [ordered]@{ type = 'frontend'; file = 'vue3/tests/printProtocol.test.ts'; name = $_ } }
    )

    function New-L1CoverageFixture {
        param([string]$Name)
        $fx = New-FixtureRepo -Name $Name -Bugs @($l1JunitBug, $l1FrontBug)
        $javaDir = Join-Path $fx 'erp-api/src/test/java/com/aierp/erp/config'
        New-Item -ItemType Directory -Force -Path $javaDir, (Join-Path $fx 'vue3/tests'), (Join-Path $fx 'vue3/scripts'), (Join-Path $fx 'fakebin') | Out-Null
        $javaLines = [System.Collections.Generic.List[string]]::new()
        $javaLines.Add('package com.aierp.erp.config;')
        $javaLines.Add('class MyBatisPaginationInterceptorTest {')
        foreach ($m in $l1JunitMethods) { $javaLines.Add("    @Test void $m() { }") }
        $javaLines.Add('}')
        $javaLines -join "`n" | Set-Content -LiteralPath (Join-Path $javaDir 'MyBatisPaginationInterceptorTest.java') -Encoding UTF8
        ($l1FrontendNames | ForEach-Object { "// $_" }) -join "`n" | Set-Content -LiteralPath (Join-Path $fx 'vue3/tests/printProtocol.test.ts') -Encoding UTF8
        '{"name":"fixture-vue3","private":true,"scripts":{"test:unit":"node scripts/fake-test.mjs"}}' | Set-Content -LiteralPath (Join-Path $fx 'vue3/package.json') -Encoding UTF8
        @'
import { writeFileSync, mkdirSync } from 'node:fs'
import { dirname } from 'node:path'
const p = process.env.AI_ERP_FRONTEND_JUNIT_REPORT
if (!p) { console.error('missing AI_ERP_FRONTEND_JUNIT_REPORT'); process.exit(2) }
mkdirSync(dirname(p), { recursive: true })
const registered = [
  '批量打印：明细为空时顶层 status=success 不能绕过单据校验',
  '批量打印：明细为空时顶层 taskStatus=printed 也继续等待',
  '批量打印：只返回部分单据成功时继续等待',
  '批量打印：同一单据重复成功不能顶替缺失单据',
  '上一批任务的迟到打印通知不能误判为当前任务成功',
  '批量打印：请求的同批单据与当前任务不匹配时忽略'
]
const mode = process.env.FAKE_L1_FRONT_MODE || 'pass'
const tc = (name, body = '') => `<testcase name="${name}" classname="fake">${body}</testcase>`
const skip = '<skipped type="skipped" message="env-conditional-skip"/>'
let cases = ''
for (let i = 0; i < registered.length; i++) {
  if (mode === 'registered-missing' && i === registered.length - 1) continue
  let body = ''
  if (mode === 'registered-skip') body = skip
  else if (mode === 'registered-partial' && i === 0) body = skip
  cases += tc(registered[i], body)
}
for (let i = 1; i <= 25; i++) cases += tc(`其他用例${String(i).padStart(2, '0')}`)
writeFileSync(p, `<?xml version="1.0" encoding="utf-8"?><testsuites><testsuite name="fake">${cases}</testsuite></testsuites>`, 'utf8')
'@ | Set-Content -LiteralPath (Join-Path $fx 'vue3/scripts/fake-test.mjs') -Encoding UTF8
        @'
$ErrorActionPreference = 'Stop'
$fx = Split-Path -Parent $PSScriptRoot
$levels = Get-Content -LiteralPath (Join-Path $fx 'evaluation/regression/levels.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$mode = if ($env:FAKE_L1_JUNIT_MODE) { $env:FAKE_L1_JUNIT_MODE } else { 'pass' }
$methods = @(
    'pageOrderFromPageQueryIsWrittenIntoPagedSql',
    'multipleOrdersKeepGivenColumnAndDirection',
    'existingOrderByInOriginalSqlIsNotDuplicated',
    'unsafeOrderColumnIsIgnored',
    'qualifiedColumnAliasIsAllowed',
    'pageWithoutOrdersIsUnchangedExceptLimit',
    'orderTimeTieBreakUsesIdDescForStablePaging',
    'shallowOrderPageKeepsPlainLimitButDeepPageUsesDeferredJoin',
    'deepPageWithJoinExpressionOrExplicitOrderFallsBackToPlainLimit'
)
$out = Join-Path $fx 'erp-api/target/surefire-reports'
New-Item -ItemType Directory -Force -Path $out | Out-Null
$skipXml = '<skipped message="env-conditional-skip"/>'
foreach ($cls in @($levels.l1JunitClasses)) {
    $fqcn = if ($cls -eq 'MyBatisPaginationInterceptorTest') { 'com.aierp.erp.config.MyBatisPaginationInterceptorTest' } else { "com.aierp.fixture.$cls" }
    $cases = [System.Collections.Generic.List[string]]::new()
    if ($cls -eq 'MyBatisPaginationInterceptorTest') {
        for ($i = 0; $i -lt $methods.Count; $i++) {
            $m = $methods[$i]
            $body = ''
            if ($mode -eq 'bug072-skip') { $body = $skipXml }
            elseif ($mode -eq 'bug072-partial' -and $i -eq $methods.Count - 1) { $body = $skipXml }
            elseif ($mode -eq 'bug072-missing' -and $i -eq $methods.Count - 1) { continue }
            $cases.Add("<testcase name=`"$m`" classname=`"$fqcn`" time=`"0.001`">$body</testcase>")
        }
    }
    else {
        $cases.Add("<testcase name=`"pass_$cls`" classname=`"$fqcn`" time=`"0.001`"></testcase>")
        if ($cls -eq 'DateHelperTest') {
            $cases.Add("<testcase name=`"envConditionA`" classname=`"$fqcn`" time=`"0`">$skipXml</testcase>")
            $cases.Add("<testcase name=`"envConditionB`" classname=`"$fqcn`" time=`"0`">$skipXml</testcase>")
        }
    }
    $xml = "<?xml version=`"1.0`" encoding=`"UTF-8`"?><testsuite name=`"$fqcn`" tests=`"$($cases.Count)`">$($cases -join '')</testsuite>"
    $xml | Set-Content -LiteralPath (Join-Path $out "TEST-$fqcn.xml") -Encoding UTF8
}
exit 0
'@ | Set-Content -LiteralPath (Join-Path $fx 'fakebin/fake-mvn.ps1') -Encoding UTF8
        @'
@echo off
pwsh -NoProfile -ExecutionPolicy Bypass -File "%~dp0fake-mvn.ps1" %*
exit /b %ERRORLEVEL%
'@ | Set-Content -LiteralPath (Join-Path $fx 'fakebin/mvn.cmd') -Encoding ASCII
        return [pscustomobject]@{ fixture = $fx; bin = (Join-Path $fx 'fakebin') }
    }

    function Invoke-L1CoverageFixture {
        param($L1, [string]$JunitMode = 'pass', [string]$FrontMode = 'pass')
        $results = Join-Path $L1.fixture ("out-results-" + [guid]::NewGuid().ToString('N').Substring(0, 6))
        $r = Invoke-WithEnv @{
            PATH = "$($L1.bin);$env:PATH"; FAKE_L1_JUNIT_MODE = $JunitMode; FAKE_L1_FRONT_MODE = $FrontMode
            AI_ERP_ISOLATED_TEST_ENV = $null
        } {
            Invoke-RunnerFixture -Fixture $L1.fixture -RunnerArgs @('-Level', 'L1', '-ResultsDir', $results)
        }
        return [pscustomobject]@{ exitCode = $r.exitCode; text = $r.text; log = $r.log; summary = (Get-LatestSummary -Fixture $L1.fixture -ResultsDir $results) }
    }

    Test-Case 'fixture 运行器：L1 逐条核对台账登记断言，非登记环境条件跳过不影响 PASS' {
        $l1f = New-L1CoverageFixture -Name 'l1-coverage-pass'
        $r = Invoke-L1CoverageFixture -L1 $l1f
        Assert-Equal $r.exitCode 0 "L1 全部登记断言通过应 exit 0；日志尾部：`n$(([string]$r.text).Substring([Math]::Max(0, ([string]$r.text).Length - 1500)))"
        Assert-Equal $r.summary.result 'PASS' 'L1 全部登记断言通过应 PASS'
        $mvnStep = @($r.summary.steps | Where-Object { $_.name -like 'L1-3*' })[0]
        $feStep = @($r.summary.steps | Where-Object { $_.name -like 'L1-4*' })[0]
        Assert-True ($null -ne $mvnStep -and $mvnStep.status -eq 'PASS') "L1-3 应 PASS：$($mvnStep | ConvertTo-Json -Compress)"
        Assert-True ($null -ne $feStep -and $feStep.status -eq 'PASS') "L1-4 应 PASS：$($feStep | ConvertTo-Json -Compress)"
        Assert-True ($mvnStep.detail -match '台账 JUnit 断言通过 9/9' -and $mvnStep.detail -match '跳过 2') "L1-3 应核对 9 条登记断言并允许 2 条非登记跳过：$($mvnStep.detail)"
        Assert-True ($feStep.detail -match '台账前端断言通过 6/6') "L1-4 应核对 6 条前端登记断言：$($feStep.detail)"
    }

    Test-Case 'fixture 运行器：L1 后端 BUG-072 九条全部 SKIP（其他测试类通过）→ FAIL' {
        $l1f = New-L1CoverageFixture -Name 'l1-backend-bug072-all-skip'
        $r = Invoke-L1CoverageFixture -L1 $l1f -JunitMode 'bug072-skip'
        Assert-Equal $r.exitCode 1 'BUG-072 全部跳过时 L1 必须 exit 1'
        Assert-Equal $r.summary.result 'FAIL' 'BUG-072 全部跳过时 L1 必须 FAIL'
        $mvnStep = @($r.summary.steps | Where-Object { $_.name -like 'L1-3*' })[0]
        Assert-True ($null -ne $mvnStep -and $mvnStep.status -eq 'FAIL') 'L1-3 必须 FAIL'
        Assert-True ($mvnStep.detail -match 'MyBatisPaginationInterceptorTest' -and $mvnStep.detail -match '没有通过用例') "全部 SKIP 的测试类不得计为覆盖：$($mvnStep.detail)"
        Assert-True ($mvnStep.detail -match 'L1 台账登记 JUnit 断言未全部通过' -and $mvnStep.detail -match 'SKIP') "L1 必须逐条核对登记断言并指出 SKIP：$($mvnStep.detail)"
    }

    Test-Case 'fixture 运行器：L1 前端 6 条登记用例全部 SKIP + 其余 25 条 PASS → FAIL' {
        $l1f = New-L1CoverageFixture -Name 'l1-frontend-registered-all-skip'
        $r = Invoke-L1CoverageFixture -L1 $l1f -FrontMode 'registered-skip'
        Assert-Equal $r.exitCode 1 '登记前端断言全跳过时 L1 必须 exit 1'
        Assert-Equal $r.summary.result 'FAIL' '登记前端断言全跳过时 L1 必须 FAIL'
        $mvnStep = @($r.summary.steps | Where-Object { $_.name -like 'L1-3*' })[0]
        $feStep = @($r.summary.steps | Where-Object { $_.name -like 'L1-4*' })[0]
        Assert-True ($mvnStep.status -eq 'PASS') '前提：后端 L1 应通过'
        Assert-True ($null -ne $feStep -and $feStep.status -eq 'FAIL') 'L1-4 必须 FAIL'
        Assert-True ($feStep.detail -match 'L1 台账登记前端断言未全部通过' -and $feStep.detail -match 'SKIP' -and $feStep.detail -match '跳过 6/6') "前端登记断言全跳过不得 PASS：$($feStep.detail)"
    }

    Test-Case 'fixture 运行器：L1 登记断言部分 SKIP 或缺失同样不得 PASS' {
        $l1f = New-L1CoverageFixture -Name 'l1-registered-partial-missing'
        $rBackendPartial = Invoke-L1CoverageFixture -L1 $l1f -JunitMode 'bug072-partial'
        Assert-Equal $rBackendPartial.exitCode 1 '后端登记断言部分跳过时 L1 必须 exit 1'
        $mvnPartial = @($rBackendPartial.summary.steps | Where-Object { $_.name -like 'L1-3*' })[0]
        Assert-True ($mvnPartial.status -eq 'FAIL' -and $mvnPartial.detail -match 'PARTIAL') "后端部分跳过应判 FAIL 并指出 PARTIAL：$($mvnPartial.detail)"
        $rBackendMissing = Invoke-L1CoverageFixture -L1 $l1f -JunitMode 'bug072-missing'
        Assert-Equal $rBackendMissing.exitCode 1 '后端登记断言缺失时 L1 必须 exit 1'
        $mvnMissing = @($rBackendMissing.summary.steps | Where-Object { $_.name -like 'L1-3*' })[0]
        Assert-True ($mvnMissing.status -eq 'FAIL' -and $mvnMissing.detail -match 'NOT_RUN|未执行') "后端登记断言缺失应判 FAIL 并指出未执行：$($mvnMissing.detail)"
        $rFrontPartial = Invoke-L1CoverageFixture -L1 $l1f -FrontMode 'registered-partial'
        Assert-Equal $rFrontPartial.exitCode 1 '前端登记断言部分跳过时 L1 必须 exit 1'
        $fePartial = @($rFrontPartial.summary.steps | Where-Object { $_.name -like 'L1-4*' })[0]
        Assert-True ($fePartial.status -eq 'FAIL' -and $fePartial.detail -match 'PARTIAL') "前端部分跳过应判 FAIL 并指出 PARTIAL：$($fePartial.detail)"
        $rFrontMissing = Invoke-L1CoverageFixture -L1 $l1f -FrontMode 'registered-missing'
        Assert-Equal $rFrontMissing.exitCode 1 '前端登记断言缺失时 L1 必须 exit 1'
        $feMissing = @($rFrontMissing.summary.steps | Where-Object { $_.name -like 'L1-4*' })[0]
        Assert-True ($feMissing.status -eq 'FAIL' -and $feMissing.detail -match 'NOT_RUN|未执行') "前端登记断言缺失应判 FAIL 并指出未执行：$($feMissing.detail)"
    }

    Test-Case 'fixture 运行器：前端目标用例全 SKIP + 无关用例 PASS → SKIP（exit 3），不得 PASS' {
        $fx = New-FrontendFixture -Name 'frontend-all-skip'
        $results = Join-Path $fx 'out-results'
        $r = Invoke-WithEnv @{ FAKE_FRONTEND_MODE = 'skip'; AI_ERP_ISOLATED_TEST_ENV = $null } {
            Invoke-RunnerFixture -Fixture $fx -RunnerArgs @('-Bug', 'BUG-902', '-ResultsDir', $results)
        }
        Assert-Equal $r.exitCode 3 '目标用例全部跳过应 exit 3（SKIP）'
        $sum = Get-LatestSummary -Fixture $fx -ResultsDir $results
        Assert-Equal $sum.result 'SKIP' '总体结果必须为 SKIP'
        $front = @($sum.assertions | Where-Object { $_.type -eq 'frontend' })
        Assert-True ($front.Count -eq 2 -and @($front | Where-Object { $_.status -ne 'SKIP' }).Count -eq 0) '两条目标断言都应为 SKIP'
        Assert-True (@($sum.assertions | Where-Object { $_.status -eq 'PASS' }).Count -eq 0) '不得出现 PASS 断言'
    }

    Test-Case 'fixture 运行器：前端目标用例部分通过部分跳过 → PARTIAL（exit 3）' {
        $fx = New-FrontendFixture -Name 'frontend-partial'
        $results = Join-Path $fx 'out-results'
        $r = Invoke-WithEnv @{ FAKE_FRONTEND_MODE = 'partial'; AI_ERP_ISOLATED_TEST_ENV = $null } {
            Invoke-RunnerFixture -Fixture $fx -RunnerArgs @('-Bug', 'BUG-902', '-ResultsDir', $results)
        }
        Assert-Equal $r.exitCode 3 '部分通过部分跳过应 exit 3（PARTIAL）'
        $sum = Get-LatestSummary -Fixture $fx -ResultsDir $results
        Assert-Equal $sum.result 'PARTIAL' '总体结果必须为 PARTIAL'
    }

    Test-Case 'fixture 运行器：前端目标用例失败 → FAIL（exit 1）并标注进程步骤失败' {
        $fx = New-FrontendFixture -Name 'frontend-fail'
        $results = Join-Path $fx 'out-results'
        $r = Invoke-WithEnv @{ FAKE_FRONTEND_MODE = 'fail'; AI_ERP_ISOLATED_TEST_ENV = $null } {
            Invoke-RunnerFixture -Fixture $fx -RunnerArgs @('-Bug', 'BUG-902', '-ResultsDir', $results)
        }
        Assert-Equal $r.exitCode 1 '存在失败用例应 exit 1'
        $sum = Get-LatestSummary -Fixture $fx -ResultsDir $results
        Assert-Equal $sum.result 'FAIL' '总体结果必须为 FAIL'
        Assert-True (@($sum.assertions | Where-Object { $_.type -eq 'step' -and $_.status -eq 'FAIL' }).Count -ge 1) '前端步骤失败必须登记 step FAIL'
    }

    Test-Case 'fixture 运行器：PATH 中缺少 mvn/npm → 两步 FAIL 127 且整体 exit 1' {
        $fx = New-FixtureRepo -Name 'missing-commands' -Bugs @($frontBug)
        New-Item -ItemType Directory -Force -Path (Join-Path $fx 'vue3/tests') | Out-Null
        "// 目标用例A`n// 目标用例B`n" | Set-Content -LiteralPath (Join-Path $fx 'vue3/tests/printProtocol.test.ts') -Encoding UTF8
        $results = Join-Path $fx 'out-results'
        $r = Invoke-WithEnv @{ PATH = "$env:SystemRoot\System32;$env:SystemRoot"; AI_ERP_ISOLATED_TEST_ENV = $null } {
            Invoke-RunnerFixture -Fixture $fx -RunnerArgs @('-Level', 'L1', '-ResultsDir', $results)
        }
        Assert-Equal $r.exitCode 1 '缺少 mvn/npm 时整体必须 exit 1'
        $sum = Get-LatestSummary -Fixture $fx -ResultsDir $results
        Assert-Equal $sum.result 'FAIL' '缺少命令时总体必须 FAIL'
        $mvnStep = @($sum.steps | Where-Object { $_.name -like 'L1-3*' })[0]
        $feStep = @($sum.steps | Where-Object { $_.name -like 'L1-4*' })[0]
        Assert-True ($null -ne $mvnStep -and $mvnStep.status -eq 'FAIL' -and $mvnStep.exitCode -eq 127) "Maven 缺失步骤应 FAIL exit=127，实际：$($mvnStep | ConvertTo-Json -Compress)"
        Assert-True ($null -ne $feStep -and $feStep.status -eq 'FAIL' -and $feStep.exitCode -eq 127) "npm 缺失步骤应 FAIL exit=127，实际：$($feStep | ConvertTo-Json -Compress)"
    }

    Test-Case 'fixture 运行器：单条在线 eval-case 自动准备数据且只跑登记题号（-OnlineCaseIds）' {
        $evalBug = New-BugDef -Id 'BUG-905' -Level 'L5' -Title 'selftest: 单条在线评测题' -Checks @(
            [ordered]@{ type = 'eval-case'; id = 'W02' }
        )
        $fx = New-FixtureRepo -Name 'online-eval-case' -Bugs @($evalBug)
        Write-FixtureRuntimeFiles $fx
        '{"cases":[{"id":"W02"},{"id":"T07"}]}' | Set-Content -LiteralPath (Join-Path $fx 'evaluation/ai-eval-set.json') -Encoding UTF8
        @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
if ($env:FAKE_EVENT_LOG) { Add-Content -LiteralPath $env:FAKE_EVENT_LOG -Value ("ai-eval|" + ($Rest -join '|')) -Encoding UTF8 }
$out = Join-Path $PSScriptRoot 'results/ai-eval-selftest.json'
New-Item -ItemType Directory -Force -Path (Split-Path $out) | Out-Null
@{ online = @{ rows = @(@{ id = 'W02'; pass = $true }) } } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $out -Encoding UTF8
Write-Output ("结果已写入：{0}" -f $out)
exit 0
'@ | Set-Content -LiteralPath (Join-Path $fx 'evaluation/ai-eval.ps1') -Encoding UTF8
        $events = Join-Path $fx 'events.log'
        $results = Join-Path $fx 'out-results'
        $r = Invoke-WithEnv @{ FAKE_EVENT_LOG = $events; AI_ERP_ISOLATED_TEST_ENV = $null; FAKE_BUG_EXIT = $null; FAKE_START_FAIL = $null; FAKE_SCRIPT_SLEEP_MS = $null } {
            Invoke-RunnerFixture -Fixture $fx -RunnerArgs @('-Bug', 'BUG-905', '-Online', '-ResultsDir', $results)
        }
        Assert-Equal $r.exitCode 0 "单条在线 eval-case 应 PASS；日志尾部：`n$($r.text.Substring([Math]::Max(0, $r.text.Length - 1200)))"
        $ev = @(Get-EventLog $events)
        Assert-True ($ev -contains 'prep|import-catalog' -and $ev -contains 'prep|e2e-closure' -and $ev -contains 'prep|seed-demo-analysis') "纯 eval-case 必须先准备目录/账号/演示数据，实际事件：$($ev -join ' , ')"
        $aiCall = @($ev | Where-Object { $_ -like 'ai-eval|*' })
        Assert-True ($aiCall.Count -eq 1) "应只调用一次 ai-eval，实际：$($aiCall -join ' , ')"
        Assert-True ($aiCall[0] -match '-OnlineCaseIds\|W02(\||$)') "在线单条评测必须只传登记题号 W02，实际参数：$($aiCall[0])"
        Assert-True ($aiCall[0] -notmatch '\|T07(\||$)') "不得把未登记题号 T07 带入单条评测"
        $sum = Get-LatestSummary -Fixture $fx -ResultsDir $results
        Assert-Equal $sum.result 'PASS' '单条在线评测断言通过后整体应为 PASS'
        $ec = @($sum.assertions | Where-Object { $_.type -eq 'eval-case' })
        Assert-True ($ec.Count -eq 1 -and $ec[0].status -eq 'PASS') 'eval-case W02 应为 PASS'
    }

    Test-Case 'fixture 运行器：两个并发 -Bug 进程由 integration-env 锁串行，事件不交叉' {
        $fx = New-FixtureRepo -Name 'concurrent-bugs' -Bugs @($runtimeBug)
        Write-FixtureRuntimeFiles $fx
        $events = Join-Path $fx 'events.log'
        $outA = Join-Path $fx 'res-a'
        $outB = Join-Path $fx 'res-b'
        $logA = Join-Path $fx 'proc-a.log'
        $logB = Join-Path $fx 'proc-b.log'
        $oldPath = $env:PATH
        $oldEvent = $env:FAKE_EVENT_LOG
        $oldIso = $env:AI_ERP_ISOLATED_TEST_ENV
        $oldSleep = $env:FAKE_ENV_SLEEP_MS
        $oldScriptSleep = $env:FAKE_SCRIPT_SLEEP_MS
        $oldBugExit = $env:FAKE_BUG_EXIT
        $oldStartFail = $env:FAKE_START_FAIL
        try {
            $env:FAKE_EVENT_LOG = $events
            [Environment]::SetEnvironmentVariable('AI_ERP_ISOLATED_TEST_ENV', $null, 'Process')
            $env:FAKE_ENV_SLEEP_MS = '700'
            $env:FAKE_SCRIPT_SLEEP_MS = '300'
            [Environment]::SetEnvironmentVariable('FAKE_BUG_EXIT', $null, 'Process')
            [Environment]::SetEnvironmentVariable('FAKE_START_FAIL', $null, 'Process')
            $pa = Start-Process -FilePath $pwshExe -ArgumentList @('-NoProfile', '-File', $runner, '-RepoRoot', $fx, '-Bug', 'BUG-901', '-ResultsDir', $outA) -PassThru -WindowStyle Hidden -RedirectStandardOutput $logA -RedirectStandardError ($logA + '.err')
            Start-Sleep -Milliseconds 300
            $pb = Start-Process -FilePath $pwshExe -ArgumentList @('-NoProfile', '-File', $runner, '-RepoRoot', $fx, '-Bug', 'BUG-901', '-ResultsDir', $outB) -PassThru -WindowStyle Hidden -RedirectStandardOutput $logB -RedirectStandardError ($logB + '.err')
            [void]$pa.WaitForExit(90000)
            [void]$pb.WaitForExit(90000)
            Assert-True ($pa.HasExited -and $pb.HasExited) '并发 fixture 进程超时未退出'
            Assert-Equal $pa.ExitCode 0 '并发进程 A 应 PASS'
            Assert-Equal $pb.ExitCode 0 '并发进程 B 应 PASS'
        }
        finally {
            $env:PATH = $oldPath
            [Environment]::SetEnvironmentVariable('FAKE_EVENT_LOG', $oldEvent, 'Process')
            [Environment]::SetEnvironmentVariable('AI_ERP_ISOLATED_TEST_ENV', $oldIso, 'Process')
            [Environment]::SetEnvironmentVariable('FAKE_ENV_SLEEP_MS', $oldSleep, 'Process')
            [Environment]::SetEnvironmentVariable('FAKE_SCRIPT_SLEEP_MS', $oldScriptSleep, 'Process')
            [Environment]::SetEnvironmentVariable('FAKE_BUG_EXIT', $oldBugExit, 'Process')
            [Environment]::SetEnvironmentVariable('FAKE_START_FAIL', $oldStartFail, 'Process')
        }
        $ev = @(Get-EventLog $events)
        $starts = @($ev | Where-Object { $_ -eq 'test-env|Start' })
        $stops = @($ev | Where-Object { $_ -eq 'test-env|Stop' })
        $runs = @($ev | Where-Object { $_ -like 'test-script|*' })
        Assert-True ($starts.Count -eq 2 -and $stops.Count -eq 2 -and $runs.Count -eq 2) "并发执行应各有 2 次 Start/脚本/Stop，实际事件：$($ev -join ' , ')"
        $firstStart = [Array]::IndexOf($ev, 'test-env|Start')
        $firstStop = [Array]::IndexOf($ev, 'test-env|Stop')
        $secondStart = -1
        for ($i = $firstStop + 1; $i -lt $ev.Count; $i++) { if ($ev[$i] -eq 'test-env|Start') { $secondStart = $i; break } }
        Assert-True ($firstStop -gt $firstStart -and $secondStart -gt $firstStop) "两个进程的环境周期发生交叉（锁失效）：$($ev -join ' , ')"
    }

    Test-Case 'fixture 运行器：两个并发 -Bug 进程共用同一 ResultsDir → 各自生成独立报告，互不覆盖' {
        $fx = New-FixtureRepo -Name 'concurrent-same-results' -Bugs @($runtimeBug)
        Write-FixtureRuntimeFiles $fx
        $events = Join-Path $fx 'events.log'
        $sharedResults = Join-Path $fx 'shared-results'
        $logA = Join-Path $fx 'same-a.log'
        $logB = Join-Path $fx 'same-b.log'
        $oldEvent = $env:FAKE_EVENT_LOG
        $oldIso = $env:AI_ERP_ISOLATED_TEST_ENV
        $oldEnvSleep = $env:FAKE_ENV_SLEEP_MS
        $oldScriptSleep = $env:FAKE_SCRIPT_SLEEP_MS
        try {
            $env:FAKE_EVENT_LOG = $events
            [Environment]::SetEnvironmentVariable('AI_ERP_ISOLATED_TEST_ENV', $null, 'Process')
            $env:FAKE_ENV_SLEEP_MS = '300'
            $env:FAKE_SCRIPT_SLEEP_MS = '100'
            $argsA = @('-NoProfile', '-File', $runner, '-RepoRoot', $fx, '-Bug', 'BUG-901', '-ResultsDir', $sharedResults)
            $pa = Start-Process -FilePath $pwshExe -ArgumentList $argsA -PassThru -WindowStyle Hidden -RedirectStandardOutput $logA -RedirectStandardError ($logA + '.err')
            $pb = Start-Process -FilePath $pwshExe -ArgumentList $argsA -PassThru -WindowStyle Hidden -RedirectStandardOutput $logB -RedirectStandardError ($logB + '.err')
            [void]$pa.WaitForExit(90000)
            [void]$pb.WaitForExit(90000)
            Assert-True ($pa.HasExited -and $pb.HasExited) '同目录并发 fixture 进程超时未退出'
            Assert-Equal $pa.ExitCode 0 "同目录并发进程 A 应 PASS（日志：$logA）"
            Assert-Equal $pb.ExitCode 0 "同目录并发进程 B 应 PASS（日志：$logB）"
        }
        finally {
            [Environment]::SetEnvironmentVariable('FAKE_EVENT_LOG', $oldEvent, 'Process')
            [Environment]::SetEnvironmentVariable('AI_ERP_ISOLATED_TEST_ENV', $oldIso, 'Process')
            [Environment]::SetEnvironmentVariable('FAKE_ENV_SLEEP_MS', $oldEnvSleep, 'Process')
            [Environment]::SetEnvironmentVariable('FAKE_SCRIPT_SLEEP_MS', $oldScriptSleep, 'Process')
        }
        $summaries = @(Get-ChildItem -LiteralPath $sharedResults -Recurse -Filter 'summary.json' -File -ErrorAction SilentlyContinue)
        Assert-True ($summaries.Count -eq 2) "共用 ResultsDir 并发运行必须各自保留 1 份 summary.json（共 2 份），实际：$($summaries.Count)"
        $dirs = @($summaries | ForEach-Object { Split-Path $_.DirectoryName -Leaf } | Select-Object -Unique)
        Assert-True ($dirs.Count -eq 2) "两份报告目录名必须不同，实际：$($dirs -join ' , ')"
        foreach ($s in $summaries) {
            $obj = Get-Content -LiteralPath $s.FullName -Raw -Encoding UTF8 | ConvertFrom-Json
            Assert-Equal $obj.result 'PASS' "并发报告 $($s.Directory.Name) 应为 PASS"
        }
        $starts = @(Get-EventLog $events | Where-Object { $_ -eq 'test-env|Start' })
        $stops = @(Get-EventLog $events | Where-Object { $_ -eq 'test-env|Stop' })
        Assert-True ($starts.Count -eq 2 -and $stops.Count -eq 2) '同目录并发仍必须由环境锁完整串行 Start/Stop'
    }

    Test-Case 'fixture 分页基准：空数据/错误数据/边界SQL失败均 exit1，正常数据 exit0' {
        $pf = New-PaginationFixture -Name 'pagination-data-validation' -Rows 1000
        $apiProc = $null
        try {
            $apiProc = Start-FakePaginationApi -Fx $pf

            $rEmpty = Invoke-PaginationFixture -Fx $pf -Mode 'empty'
            Assert-Equal $rEmpty.exitCode 1 '接口全返回空列表时，分页基准必须 exit 1（不得假通过）'
            Assert-True ($null -ne $rEmpty.json) '空数据场景应生成分页报告 JSON'
            $issuesEmpty = (@($rEmpty.json.acceptanceIssues) -join ' ')
            Assert-True ($issuesEmpty -match '空订单列表|返回行数') "空数据验收问题应明确指出空页/行数不足：$issuesEmpty"
            Assert-True ($rEmpty.json.dataValidation.randomVerified -eq 0) '空数据时随机页校验通过数必须为 0'
            Assert-True ($rEmpty.json.dataValidation.continuousOffsetOk -eq $false -and $rEmpty.json.dataValidation.continuousCursorOk -eq $false) '空数据时连续翻页校验必须失败'

            $rWrong = Invoke-PaginationFixture -Fx $pf -Mode 'wrong'
            Assert-Equal $rWrong.exitCode 1 '返回错误订单 ID 时，分页基准必须 exit 1'
            $issuesWrong = (@($rWrong.json.acceptanceIssues) -join ' ')
            Assert-True ($issuesWrong -match '不一致|独立 SQL') "错误数据验收问题应指出与独立 SQL 不一致：$issuesWrong"

            $rBadTotal = Invoke-PaginationFixture -Fx $pf -Mode 'bad-total'
            Assert-Equal $rBadTotal.exitCode 1 'OFFSET total=0 但订单数据正确时，分页基准必须 exit 1'
            $issuesBadTotal = (@($rBadTotal.json.acceptanceIssues) -join ' ')
            Assert-True ($issuesBadTotal -match 'total=0，期望=1000') "total 错误必须明确指出与真实总数不一致：$issuesBadTotal"
            Assert-True ($rBadTotal.json.dataValidation.lastPageOk -eq $false) 'total 错误时末页校验不得通过'

            $rBadHasMore = Invoke-PaginationFixture -Fx $pf -Mode 'bad-hasmore'
            Assert-Equal $rBadHasMore.exitCode 1 '游标仍有后续订单却返回 hasMore=false 时，分页基准必须 exit 1'
            $issuesBadHasMore = (@($rBadHasMore.json.acceptanceIssues) -join ' ')
            Assert-True ($issuesBadHasMore -match 'hasMore=false，期望=true') "hasMore 错误必须明确指出与剩余订单不一致：$issuesBadHasMore"
            Assert-True ($rBadHasMore.json.dataValidation.firstPageOk -eq $false) 'hasMore 错误时游标首页校验不得通过'
            Assert-True ($rBadHasMore.json.dataValidation.cursorDeepVerified -eq 0) 'hasMore 错误时游标深分页不得计为校验通过'
            Assert-True ($rBadHasMore.json.dataValidation.continuousCursorOk -eq $false) 'hasMore 错误时游标连续翻页不得通过'

            $rNoCode = Invoke-PaginationFixture -Fx $pf -Mode 'no-code'
            Assert-Equal $rNoCode.exitCode 1 '响应缺少业务 code 字段时，分页基准必须 exit 1'
            $issuesNoCode = (@($rNoCode.json.acceptanceIssues) -join ' ')
            Assert-True ($issuesNoCode -match '缺少 code 字段') "缺少 code 必须明确报错：$issuesNoCode"
            Assert-True ($rNoCode.json.dataValidation.randomVerified -eq 0) '缺少 code 时随机页校验通过数必须为 0'

            $rSamplesZero = Invoke-PaginationFixture -Fx $pf -Mode 'normal' -Samples 0
            Assert-Equal $rSamplesZero.exitCode 1 'Samples=0 时，分页基准必须拒绝执行（exit 1）'
            Assert-True (([string]$rSamplesZero.text) -match 'Samples 至少 1') "Samples=0 应明确报参数错误：$(([string]$rSamplesZero.text).Substring([Math]::Max(0, ([string]$rSamplesZero.text).Length - 400)))"

            $rBoundary = Invoke-PaginationFixture -Fx $pf -Mode 'normal' -BoundarySqlFail
            Assert-Equal $rBoundary.exitCode 1 '数据库边界查询失败时必须 exit 1'
            $issuesBoundary = (@($rBoundary.json.acceptanceIssues) -join ' ')
            Assert-True ($issuesBoundary -match '边界查询失败|实际完成校验') "边界 SQL 失败必须计入采样不足/失败：$issuesBoundary"
            Assert-True ($rBoundary.json.dataValidation.boundaryQueryFailures -eq 3) "3 次深分页边界 SQL 失败应记录 3 次，实际：$($rBoundary.json.dataValidation.boundaryQueryFailures)"
            Assert-True ($rBoundary.json.dataValidation.cursorDeepVerified -eq 0) '边界 SQL 失败时游标深分页不得计为校验通过'

            $rNormal = Invoke-PaginationFixture -Fx $pf -Mode 'normal'
            Assert-Equal $rNormal.exitCode 0 "正常数据分页基准应 exit 0；日志尾部：`n$(([string]$rNormal.text).Substring([Math]::Max(0, ([string]$rNormal.text).Length - 1200)))"
            Assert-True ($rNormal.json -and @($rNormal.json.acceptanceIssues).Count -eq 0) "正常数据不应有验收问题：$((@($rNormal.json.acceptanceIssues) -join '；'))"
            Assert-True ($rNormal.json.dataValidation.randomVerified -eq 4) '正常数据随机页应完成 4/4 校验'
            Assert-True ($rNormal.json.dataValidation.offsetDeepVerified -eq 3 -and $rNormal.json.dataValidation.cursorDeepVerified -eq 3) '正常数据深分页 OFFSET/游标应各完成 3/3 校验'
            Assert-True ($rNormal.json.dataValidation.firstPageOk -eq $true) '正常数据游标首页（含 hasMore/nextCursor 状态）应校验通过'
            Assert-True ($rNormal.json.dataValidation.continuousOffsetOk -eq $true -and $rNormal.json.dataValidation.continuousCursorOk -eq $true) '正常数据连续翻页 OFFSET/游标均应通过（无重复无漏单）'
            Assert-True ($rNormal.json.dataValidation.lastPageOk -eq $true) '正常数据末页 OFFSET/游标校验应通过'
            Assert-True ($rNormal.json.dataValidation.beyondLastPageOk -eq $true) '正常数据超出末页应返回 0 行且 total 正确'
            Assert-True ($rNormal.json.dataValidation.nonFullLastPageOk -eq $true -and $rNormal.json.dataValidation.nonFullLastPageSize -eq 11) "正常数据非完整末页（pageSize=11）应校验通过：$($rNormal.json.dataValidation.nonFullLastPageProblem)"
            Assert-True ($rNormal.json.cleanup.ok -eq $true -and $rNormal.json.cleanup.detail -match 'remaining=0') '正常数据清理后 BENCH 残留应为 0'
        }
        finally {
            if ($apiProc -and -not $apiProc.HasExited) { try { $apiProc.Kill() } catch { } }
        }
    }
}
else {
    Skip-Case 'fixture 运行器集成测试' '托管隔离环境生命周期为 Windows 专用；请在本地 Windows 运行完整自测'
}

# ---------------------------------------------------------------------------
# 汇总
# ---------------------------------------------------------------------------
$finished = Get-Date
$summary = [ordered]@{
    title           = '回归测试框架自测'
    startedAt       = $startedAt
    finishedAt      = $finished.ToString('o')
    result          = $(if ($script:failCount -eq 0) { 'PASS' } else { 'FAIL' })
    passed          = $script:passCount
    failed          = $script:failCount
    skipped         = $script:skipCount
    fixtureRoot     = $(if ($KeepFixtures) { $script:tempRoot } else { $null })
    cases           = $script:caseResults
}
$reportPath = ''
try {
    New-Item -ItemType Directory -Force -Path $ReportDir | Out-Null
    $reportPath = Join-Path $ReportDir ("selftest-runner-{0}.json" -f $stamp)
    $summary | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $reportPath -Encoding UTF8
}
catch { Write-Host ("写自测报告失败：{0}" -f $_.Exception.Message) }

Write-Host ""
Write-Host ("回归框架自测：通过 {0}，失败 {1}，跳过 {2}" -f $script:passCount, $script:failCount, $script:skipCount)
if ($reportPath) { Write-Host ("报告：{0}" -f $reportPath) }
if (-not $KeepFixtures) {
    try { Remove-Item -LiteralPath $script:tempRoot -Recurse -Force -ErrorAction SilentlyContinue } catch { }
}
else { Write-Host ("fixture 已保留：{0}" -f $script:tempRoot) }
if ($script:failCount -gt 0) { exit 1 }
exit 0