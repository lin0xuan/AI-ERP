# AI ERP 自动化回归运行器（分级 L1~L5）
#
#   L1 快速测试   每次修改代码 / pre-commit：Bug 库校验 + 仓库卫生 + 核心逻辑与参数边界（后端 L1 测试类子集 + 前端单测）
#   L2 回归测试   每次提交 / pre-push：全量后端单元/回归测试（含 H2 内存回归）+ 前端单测 + 台账与卫生校验
#   L3 集成测试   每次合并 / 需要真实 MySQL 时：隔离环境 + E2E 闭环 + 经营分析 E2E + AI 评测离线层 + 监控冒烟 + MySQL 集成测试
#   L4 压力测试   每晚 / 发布前：并发压测（100 并发）+ 订单分页基准（百万行级，可调）
#   L5 AI 评测    模型/提示词/工具更新后：AI 离线评测 + 可选 -Online 在线模型评测
#
# 环境隔离（重要）：
#   本地运行 L3/L4/L5 或需要外部环境的 -Bug 时，运行器会自动调用 evaluation/regression/test-env.ps1，
#   拉起独立的 MySQL(127.0.0.1:23316) + 后端(127.0.0.1:18088) + 数据库 qihang_erp_test，并在结束时停止。
#   绝不会连接日常开发库（3306 / qihang-erp / 8088）。CI 中由 workflow 设置 AI_ERP_ISOLATED_TEST_ENV=1 并提供隔离服务。
#
# 状态模型（步骤与 -Bug 断言）：PASS / FAIL / PARTIAL（部分验证）/ SKIP（环境条件未执行）/ NOT_RUN（未执行任何业务断言）
# 退出码：0 PASS；1 FAIL（含前置条件不满足、命令缺失、构建异常）；2 参数/台账错误；3 -Bug 结果为 SKIP/PARTIAL/NOT_RUN（未完整验证）。
#
# 用法：
#   pwsh -NoProfile -File evaluation/regression/run-regression.ps1 -Level L1
#   pwsh -NoProfile -File evaluation/regression/run-regression.ps1 -Level L2
#   pwsh -NoProfile -File evaluation/regression/run-regression.ps1 -Level L3
#   pwsh -NoProfile -File evaluation/regression/run-regression.ps1 -Level L4 -BenchRows 200000
#   pwsh -NoProfile -File evaluation/regression/run-regression.ps1 -Level L5 -Online
#   pwsh -NoProfile -File evaluation/regression/run-regression.ps1 -Bug BUG-003
#   pwsh -NoProfile -File evaluation/regression/run-regression.ps1 -List
#   pwsh -NoProfile -File evaluation/regression/run-regression.ps1 -VerifyOnly
param(
    [ValidateSet("L1", "L2", "L3", "L4", "L5")]
    [string]$Level = "L1",
    [string]$Bug = "",
    [switch]$List,
    [switch]$VerifyOnly,
    [switch]$Online,
    [switch]$SkipFrontend,
    [switch]$SkipPagination,
    [switch]$RequireMysqlTests,
    [string]$BaseUrl = "http://127.0.0.1:8088",
    [string]$MysqlPath = "C:\00x_app\environment\mysql-8.4.11\mysql-8.4.11-winx64\bin\mysql.exe",
    [string]$MysqlHost = "127.0.0.1",
    [int]$MysqlPort = 3306,
    [string]$MysqlUser = "root",
    [string]$MysqlPassword = $env:MYSQL_PASSWORD,
    [string]$Database = "qihang-erp",
    [int]$Concurrency = 100,
    [int]$PageSamples = 200,
    [int]$BenchRows = 1000000,
    [int]$BenchSamples = 200,
    [int]$BenchDeepSamples = 20,
    [int]$PageSize = 10,
    [double]$MaxOffsetRandomP95Ms = 2000,
    [double]$MaxOffsetDeepP95Ms = 2000,
    [double]$MaxCursorDeepP95Ms = 200,
    [string]$ResultsDir = "",
    [int]$TestBackendPort = 18088,
    [int]$TestMysqlPort = 23316,
    [string]$TestDatabase = "qihang_erp_test",
    [string]$RepoRoot = "",
    [switch]$KeepTestEnv
)

$ErrorActionPreference = "Continue"
. (Join-Path $PSScriptRoot 'common.ps1')
$script:RepoRoot = if ($RepoRoot) { (Resolve-Path -LiteralPath $RepoRoot).Path } else { Split-Path (Split-Path $PSScriptRoot -Parent) -Parent }

$registryPath = Join-Path $script:RepoRoot "docs/regression/bug-registry.json"
$levelsPath = Join-Path $PSScriptRoot "levels.json"
$registry = Get-Content -LiteralPath $registryPath -Raw -Encoding UTF8 | ConvertFrom-Json
$levels = Get-Content -LiteralPath $levelsPath -Raw -Encoding UTF8 | ConvertFrom-Json

$pwshExe = (Get-Process -Id $PID).Path
if (-not $pwshExe) { $pwshExe = "pwsh" }

# ---------------- 运行期配置（隔离环境就绪后可被覆盖） ----------------
$script:BaseUrl = $BaseUrl
$script:MysqlPath = $MysqlPath
$script:MysqlHost = $MysqlHost
$script:MysqlPort = $MysqlPort
$script:MysqlUser = $MysqlUser
$script:MysqlPassword = $MysqlPassword
$script:Database = $Database
$script:passwordProvided = ($PSBoundParameters.ContainsKey('MysqlPassword') -or ($null -ne $MysqlPassword -and "$MysqlPassword" -ne ""))
$script:externalIsolated = ($env:AI_ERP_ISOLATED_TEST_ENV -eq '1')
$script:integrationLock = $null
$script:managedEnvStarted = $false
$script:lastSurefireSnapshotRoot = $null
$script:frontendReportSeq = 0
$script:lastStepExitCode = 0
$script:lastStepStatus = ''
$script:lastStepDetail = ''
$script:l1ExpectedClasses = @()
$script:l1ExpectedJunit = @()
$script:l1ExpectedFrontendNames = @()

# ---------------- 仅列出 / 仅校验 ----------------
if ($List) {
    Write-Host "历史 Bug 库（$($registry.bugs.Count) 条）"
    Write-Host ""
    Write-Host "级别说明：L1 每次修改 | L2 每次提交 | L3 每次合并（集成） | L4 每晚/发布前（压力） | L5 模型或提示词更新（AI 评测）"
    Write-Host ""
    foreach ($b in $registry.bugs) {
        Write-Host ("{0}  [{1}] {2}  |  {3}  |  {4} 条断言" -f $b.id, $b.level, $b.module, $b.title, @($b.checks).Count)
    }
    exit 0
}

if ($VerifyOnly) {
    & $pwshExe -NoProfile -File (Join-Path $PSScriptRoot "verify-registry.ps1")
    exit $LASTEXITCODE
}

# ---------------- 运行目录与步骤记录 ----------------
if (-not $ResultsDir) { $ResultsDir = Join-Path $script:RepoRoot "evaluation/results" }
$stamp = Get-Date -Format "yyyyMMdd-HHmmss-fff"
$runId = [guid]::NewGuid().ToString('N').Substring(0, 8)
$runName = if ($Bug) { "regression-$($Bug.ToLower())-$stamp-$PID-$runId" } else { "regression-$($Level.ToLower())-$stamp-$PID-$runId" }
$runDir = Join-Path $ResultsDir $runName
if (Test-Path -LiteralPath $runDir) {
    $runName = "{0}-{1}" -f $runName, [guid]::NewGuid().ToString('N').Substring(0, 4)
    $runDir = Join-Path $ResultsDir $runName
}
New-Item -ItemType Directory -Force -Path $runDir | Out-Null

$script:steps = [System.Collections.Generic.List[object]]::new()
$script:bugResults = [System.Collections.Generic.List[object]]::new()
$script:stepNo = 0
$script:started = Get-Date
$script:bugOverall = $null

function Get-StatusMark([string]$Status) {
    switch ($Status) {
        'PASS' { return '✔ PASS' }
        'SKIP' { return '- SKIP' }
        'PARTIAL' { return '~ PARTIAL' }
        'NOT_RUN' { return '○ NOT_RUN' }
        default { return '✘ FAIL' }
    }
}

function Write-SummaryFile([string]$Title) {
    $script:summaryTitle = $Title
    $script:finished = Get-Date
    $duration = [Math]::Round(($script:finished - $script:started).TotalSeconds, 1)
    $failed = @($script:steps | Where-Object { $_.status -eq 'FAIL' })
    $passed = @($script:steps | Where-Object { $_.status -eq 'PASS' })
    $skipped = @($script:steps | Where-Object { $_.status -eq 'SKIP' })
    $partial = @($script:steps | Where-Object { $_.status -eq 'PARTIAL' })
    $notRun = @($script:steps | Where-Object { $_.status -eq 'NOT_RUN' })

    $result = if ($failed.Count -gt 0) {
        "FAIL"
    }
    elseif ($Bug) {
        if ($script:bugOverall) { [string]$script:bugOverall } else { "FAIL" }
    }
    elseif ($partial.Count -gt 0 -or $notRun.Count -gt 0) { "FAIL" }
    else { "PASS" }

    $summary = [ordered]@{
        title           = $Title
        level           = $(if ($Bug) { $null } else { $Level })
        bug             = $(if ($Bug) { $Bug } else { $null })
        startedAt       = $script:started.ToString("o")
        finishedAt      = $script:finished.ToString("o")
        durationSeconds = $duration
        result          = $result
        isolation       = $(if ($script:managedEnvStarted) { "managed-test-env(mysql:$($script:MysqlPort),backend:$($script:BaseUrl),db:$($script:Database))" } elseif ($script:externalIsolated) { "external-isolated(env)" } else { "none" })
        passed          = $passed.Count
        failed          = $failed.Count
        skipped         = $skipped.Count
        partial         = $partial.Count
        notRun          = $notRun.Count
        steps           = $script:steps
        assertions      = $script:bugResults
    }
    $summaryPath = Join-Path $runDir "summary.json"
    $summary | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $summaryPath -Encoding UTF8
    $script:lastSummary = [pscustomobject]@{
        path = $summaryPath; result = $result; passed = $passed.Count; failed = $failed.Count
        skipped = $skipped.Count; partial = $partial.Count; notRun = $notRun.Count; duration = $duration
        failedNames = @($failed | ForEach-Object { $_.name })
    }
    return $summaryPath
}

function Show-SummaryResult {
    if (-not $script:lastSummary) { return }
    $s = $script:lastSummary
    Write-Host ""
    Write-Host "==================== 回归结果汇总 ===================="
    foreach ($st in $script:steps) {
        Write-Host ("  {0}  {1}  ({2}s){3}" -f (Get-StatusMark $st.status).PadRight(10), $st.name, $st.durationSeconds, $(if ($st.detail) { "  " + $st.detail } else { "" }))
    }
    if ($script:bugResults.Count -gt 0) {
        Write-Host ""
        Write-Host "  -- 历史 Bug 断言逐条结果 --"
        foreach ($r in $script:bugResults) {
            Write-Host ("  {0}  [{1}] {2}  {3}" -f (Get-StatusMark $r.status).PadRight(10), $r.type, $r.target, $r.detail)
        }
    }
    Write-Host ""
    Write-Host ("  结果：{0}  通过 {1}，失败 {2}，跳过 {3}，部分 {4}，未执行 {5}，用时 {6}s" -f $s.result, $s.passed, $s.failed, $s.skipped, $s.partial, $s.notRun, $s.duration)
    Write-Host ("  报告：{0}" -f $s.path)
    if ($s.failed -gt 0) {
        Write-Host "  失败步骤：$((($s.failedNames) -join '；'))"
    }
}

function Add-StepRecord([string]$Name, [string]$Status, [int]$ExitCode, [double]$Seconds, [string]$Detail, [string]$Log) {
    $script:steps.Add([pscustomobject]@{
            name            = $Name
            status          = $Status
            exitCode        = $ExitCode
            durationSeconds = [Math]::Round($Seconds, 1)
            detail          = $Detail
            log             = $Log
        })
}

function Add-BugResult([string]$Type, [string]$Target, [string]$Status, [string]$Detail) {
    $script:bugResults.Add([pscustomobject]@{
            type   = $Type
            target = $Target
            status = $Status
            detail = $Detail
        })
}

function Show-LogTail([string]$Log, [int]$Lines = 30) {
    if (-not $Log -or -not (Test-Path -LiteralPath $Log)) { return }
    Get-Content -LiteralPath $Log -Tail $Lines -ErrorAction SilentlyContinue | ForEach-Object {
        Write-Host ("   | " + (Protect-LogText ([string]$_)))
    }
}

# ---------------- 步骤执行 ----------------
function Invoke-ScriptStep {
    param([string]$Name, [string]$ScriptRel, [string[]]$Arguments = @(), [switch]$Optional)
    $script:stepNo++
    $safe = ($Name -replace '[^\w\u4e00-\u9fa5\-]+', '_')
    $log = Join-Path $runDir ("{0:00}-{1}.log" -f $script:stepNo, $safe)
    $full = Join-Path $script:RepoRoot $ScriptRel
    Write-Host ""
    Write-Host ("== [{0}] {1} ==" -f $script:stepNo, $Name)
    Write-Host ("   pwsh -File {0} {1}" -f $ScriptRel, (Format-RedactedArgList $Arguments))
    if (-not (Test-Path -LiteralPath $full)) {
        Add-StepRecord $Name "FAIL" 1 0 "脚本不存在：$ScriptRel" ""
        $script:lastStepExitCode = 1; $script:lastStepStatus = 'FAIL'; $script:lastStepDetail = "脚本不存在：$ScriptRel"
        Write-Host "   ✘ FAIL 脚本不存在：$full"
        return $false
    }
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $code = -1
    Push-Location $script:RepoRoot
    try {
        & $pwshExe -NoProfile -File $full @Arguments *> $log
        $code = $LASTEXITCODE
        if ($null -eq $code) { $code = 0 }
    }
    catch {
        $msg = Protect-LogText ([string]$_.Exception.Message)
        Add-Content -LiteralPath $log -Value ("[runner] 脚本执行异常：" + $msg) -Encoding UTF8
        $code = 1
    }
    finally { Pop-Location }
    $sw.Stop()
    $script:lastStepExitCode = $code
    if ($code -eq 0) {
        Add-StepRecord $Name "PASS" 0 $sw.Elapsed.TotalSeconds "" $log
        $script:lastStepStatus = 'PASS'; $script:lastStepDetail = ''
        Write-Host ("   ✔ PASS ({0}s)" -f [Math]::Round($sw.Elapsed.TotalSeconds, 1))
        return $true
    }
    if ($Optional) {
        Add-StepRecord $Name "SKIP" $code $sw.Elapsed.TotalSeconds "可选步骤未通过（exit=$code）" $log
        $script:lastStepStatus = 'SKIP'; $script:lastStepDetail = "可选步骤未通过（exit=$code）"
        Write-Host ("   - SKIP (exit={0}, {1}s) 日志：{2}" -f $code, [Math]::Round($sw.Elapsed.TotalSeconds, 1), $log)
        return $true
    }
    Add-StepRecord $Name "FAIL" $code $sw.Elapsed.TotalSeconds "exit=$code" $log
    $script:lastStepStatus = 'FAIL'; $script:lastStepDetail = "exit=$code"
    Write-Host ("   ✘ FAIL (exit={0}, {1}s) 日志尾部：" -f $code, [Math]::Round($sw.Elapsed.TotalSeconds, 1))
    Show-LogTail $log 30
    return $false
}

function Resolve-CommandPath([string]$File) {
    if (-not $File) { return $null }
    if ([System.IO.Path]::IsPathRooted($File) -or $File -match '[\\/]') {
        if (Test-Path -LiteralPath $File) { return $File }
        return $null
    }
    $cmd = Get-Command $File -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($cmd -and $cmd.Source) { return $cmd.Source }
    return $null
}

function Save-SurefireSnapshot {
    param([string]$DestinationDir)
    if (Test-Path -LiteralPath $DestinationDir) { Remove-Item -LiteralPath $DestinationDir -Recurse -Force -ErrorAction SilentlyContinue }
    $copied = 0
    foreach ($m in (Get-ChildItem -LiteralPath $script:RepoRoot -Directory -ErrorAction SilentlyContinue)) {
        $sr = Join-Path $m.FullName 'target\surefire-reports'
        if (-not (Test-Path -LiteralPath $sr)) { continue }
        $xmls = @(Get-ChildItem -LiteralPath $sr -Filter 'TEST-*.xml' -File -ErrorAction SilentlyContinue)
        if ($xmls.Count -eq 0) { continue }
        $dst = Join-Path $DestinationDir ("{0}\target\surefire-reports" -f $m.Name)
        New-Item -ItemType Directory -Force -Path $dst | Out-Null
        foreach ($x in $xmls) {
            Copy-Item -LiteralPath $x.FullName -Destination (Join-Path $dst $x.Name) -Force
            $copied++
        }
    }
    if ($copied -gt 0) { return $DestinationDir }
    return $null
}

function Invoke-NativeStep {
    param(
        [string]$Name,
        [string]$File,
        [string[]]$Arguments = @(),
        [string]$WorkDir = $script:RepoRoot,
        [switch]$ClearSurefire,
        [scriptblock]$PostCheck = $null,
        [hashtable]$Environment = @{},
        [switch]$Optional
    )
    $script:stepNo++
    $safe = ($Name -replace '[^\w\u4e00-\u9fa5\-]+', '_')
    $log = Join-Path $runDir ("{0:00}-{1}.log" -f $script:stepNo, $safe)
    Write-Host ""
    Write-Host ("== [{0}] {1} ==" -f $script:stepNo, $Name)
    $shownFile = if ($File) { $File } else { '<未找到可执行命令>' }
    Write-Host ("   {0} {1}" -f $shownFile, (Format-RedactedArgList $Arguments))

    $resolved = Resolve-CommandPath $File
    if (-not $resolved) {
        $msg = "未找到可执行命令：$File（测试未执行，按 FAIL 处理）"
        Set-Content -LiteralPath $log -Value $msg -Encoding UTF8
        Add-StepRecord $Name "FAIL" 127 0 $msg $log
        $script:lastStepExitCode = 127; $script:lastStepStatus = 'FAIL'; $script:lastStepDetail = $msg
        Write-Host ("   ✘ FAIL {0}" -f $msg)
        return $false
    }

    $isMaven = ([System.IO.Path]::GetFileNameWithoutExtension($resolved) -imatch '^mvn')
    $lock = $null
    $savedEnv = @{}
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $code = -1
    $status = 'FAIL'
    $detail = ''
    try {
        foreach ($k in @($Environment.Keys)) {
            $savedEnv[$k] = [Environment]::GetEnvironmentVariable($k, 'Process')
            [Environment]::SetEnvironmentVariable($k, [string]$Environment[$k], 'Process')
        }
        if ($isMaven) {
            # Maven 锁覆盖：清理旧报告 → 构建执行 → PostCheck 解析 → 复制 Surefire 报告快照
            $lock = Enter-RepoLock -Name 'maven' -RepoRoot $script:RepoRoot
            if ($ClearSurefire) { Clear-SurefireReports -RepoRoot $script:RepoRoot }
        }
        Push-Location $WorkDir
        try {
            & $resolved @Arguments *> $log
            $code = $LASTEXITCODE
            if ($null -eq $code) { $code = 0 }
        }
        catch {
            $msg = Protect-LogText ([string]$_.Exception.Message)
            Add-Content -LiteralPath $log -Value ("[runner] 命令执行异常：" + $msg) -Encoding UTF8
            $code = 1
        }
        finally { Pop-Location }
        $sw.Stop()
        $script:lastStepExitCode = $code

        $status = if ($code -eq 0) { 'PASS' } else { 'FAIL' }
        $detail = if ($code -eq 0) { '' } else { "exit=$code" }

        if ($PostCheck) {
            try {
                $pc = & $PostCheck $log
                if ($pc -and $pc.status) {
                    if ($code -eq 0) {
                        $status = [string]$pc.status
                        $detail = [string]$pc.detail
                    }
                    else {
                        $detail = "exit=$code" + $(if ($pc.detail) { "；$($pc.detail)" } else { "" })
                    }
                }
            }
            catch {
                $pcMsg = "结果校验异常：" + (Protect-LogText ([string]$_.Exception.Message))
                if ($code -eq 0) { $status = 'FAIL'; $detail = $pcMsg } else { $detail = "exit=$code；$pcMsg" }
                Add-Content -LiteralPath $log -Value ("[runner] PostCheck 异常：" + $pcMsg) -Encoding UTF8
            }
        }

        if ($isMaven) {
            # 报告在锁内复制为本次运行专属快照，后续断言解析不再读取会被其他构建清理的 target/surefire-reports
            $snap = Join-Path $runDir ("surefire-step{0:00}" -f $script:stepNo)
            $saved = Save-SurefireSnapshot -DestinationDir $snap
            $script:lastSurefireSnapshotRoot = $saved
        }
    }
    catch {
        $sw.Stop()
        $msg = Protect-LogText ([string]$_.Exception.Message)
        Add-Content -LiteralPath $log -Value ("[runner] 步骤执行异常：" + $msg) -Encoding UTF8
        $code = 1
        $script:lastStepExitCode = 1
        Add-StepRecord $Name "FAIL" 1 $sw.Elapsed.TotalSeconds $msg $log
        $script:lastStepStatus = 'FAIL'; $script:lastStepDetail = $msg
        Write-Host ("   ✘ FAIL {0}" -f $msg)
        return $false
    }
    finally {
        foreach ($k in @($savedEnv.Keys)) {
            [Environment]::SetEnvironmentVariable($k, $savedEnv[$k], 'Process')
        }
        if ($isMaven -and $lock) { Exit-RepoLock $lock }
    }

    if ($Optional -and $status -notin @('PASS', 'PARTIAL')) {
        Add-StepRecord $Name "SKIP" $code $sw.Elapsed.TotalSeconds "可选步骤未通过（exit=$code）" $log
        $script:lastStepStatus = 'SKIP'; $script:lastStepDetail = "可选步骤未通过（exit=$code）"
        Write-Host ("   - SKIP (exit={0}, {1}s)" -f $code, [Math]::Round($sw.Elapsed.TotalSeconds, 1))
        return $true
    }

    Add-StepRecord $Name $status $code $sw.Elapsed.TotalSeconds $detail $log
    $script:lastStepStatus = $status; $script:lastStepDetail = $detail
    if ($status -eq 'PASS') {
        Write-Host ("   ✔ PASS ({0}s){1}" -f [Math]::Round($sw.Elapsed.TotalSeconds, 1), $(if ($detail) { "  $detail" } else { "" }))
        return $true
    }
    if ($status -in @('SKIP', 'PARTIAL', 'NOT_RUN')) {
        $mark = if ($status -eq 'SKIP') { '- SKIP' } else { "~ $status" }
        Write-Host ("   {0} ({1}s)  {2}" -f $mark, [Math]::Round($sw.Elapsed.TotalSeconds, 1), $detail)
        return $false
    }
    Write-Host ("   ✘ FAIL (exit={0}, {1}s) {2}" -f $code, [Math]::Round($sw.Elapsed.TotalSeconds, 1), $detail)
    Show-LogTail $log 35
    return $false
}

# ---------------- 命令解析 ----------------
function Get-NpmCommand {
    foreach ($n in @('npm.cmd', 'npm')) {
        $cmd = Get-Command $n -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($cmd -and $cmd.Source) { return $cmd.Source }
    }
    return 'npm'
}

function Get-MavenCommand {
    foreach ($n in @('mvn.cmd', 'mvn')) {
        $cmd = Get-Command $n -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($cmd -and $cmd.Source) { return $cmd.Source }
    }
    return 'mvn'
}

# ---------------- 健康检查与隔离环境 ----------------
function Test-BackendHealth {
    try {
        $r = Invoke-WebRequest -Uri "$script:BaseUrl/api/ops/health" -TimeoutSec 10 -SkipHttpErrorCheck
        $body = $null
        try { $body = $r.Content | ConvertFrom-Json } catch { }
        $status = ''
        if ($body) {
            if ($body.status) { $status = [string]$body.status }
            elseif ($body.data -and $body.data.status) { $status = [string]$body.data.status }
        }
        if (-not $status) { $status = "<非 JSON>" }
        # 新库未同步数据中台快照前整体状态可能是 DEGRADED（database/redis 均 UP）；服务可达即可继续执行后续步骤
        if ($r.StatusCode -eq 200 -and $status -in @("UP", "DEGRADED")) { return @{ ok = $true; detail = "HTTP 200 status=$status" } }
        return @{ ok = $false; detail = "HTTP $($r.StatusCode) status=$status" }
    }
    catch {
        return @{ ok = $false; detail = Protect-LogText ([string]$_.Exception.Message) }
    }
}

function Invoke-HealthPrecondition([string[]]$FollowUpSteps) {
    $script:stepNo++
    Write-Host ""
    Write-Host ("== [{0}] 前置检查：后端健康检查可达（{1}/api/ops/health）==" -f $script:stepNo, $script:BaseUrl)
    $h = Test-BackendHealth
    if ($h.ok) {
        Add-StepRecord "前置检查：后端健康检查可达" "PASS" 0 0 $h.detail ""
        Write-Host ("   ✔ PASS {0}" -f $h.detail)
        return $true
    }
    Add-StepRecord "前置检查：后端健康检查可达" "FAIL" 1 0 $h.detail ""
    Write-Host ("   ✘ FAIL {0}" -f $h.detail)
    foreach ($s in $FollowUpSteps) {
        Add-StepRecord $s "NOT_RUN" 0 0 "前置检查未通过，未执行" ""
    }
    return $false
}

function New-DbArgs {
    $a = @("-BaseUrl", $script:BaseUrl, "-MysqlPath", $script:MysqlPath, "-MysqlHost", $script:MysqlHost, "-MysqlPort", "$($script:MysqlPort)", "-MysqlUser", $script:MysqlUser, "-Database", $script:Database)
    if ($script:passwordProvided) { $a += @("-MysqlPassword", $script:MysqlPassword) }
    return $a
}

function New-ImportArgs {
    $a = @("-MysqlPath", $script:MysqlPath, "-MysqlHost", $script:MysqlHost, "-MysqlPort", "$($script:MysqlPort)", "-MysqlUser", $script:MysqlUser, "-Database", $script:Database)
    if ($script:passwordProvided) { $a += @("-MysqlPassword", $script:MysqlPassword) }
    return $a
}

function Set-LocalMysqlTestEnv {
    $pattern = "jdbc:mysql://127.0.0.1:$($script:MysqlPort)/{0}?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=GMT%2B8"
    $env:OPERATIONS_TEST_JDBC_URL = ($pattern -f 'operations_test')
    $env:DATA_CENTER_TEST_JDBC_URL = ($pattern -f 'datacenter_test')
    $env:AI_MEMORY_TEST_JDBC_URL = ($pattern -f 'memory_test')
    Remove-Item Env:DATA_CENTER_TEST_JDBC_PASSWORD -ErrorAction SilentlyContinue
}

function Start-ManagedRuntime {
    # 集成测试环境锁：覆盖 启动环境 → 初始化数据库 → 执行测试 → 清理数据 → 停止环境 的完整周期。
    # L3/L4/L5 与需要运行时的 -Bug 共用同一隔离环境，多个 AI/终端必须串行，避免后启动者重建数据库/停掉前一个后端。
    if (-not $script:integrationLock) {
        Write-Host "   [锁] 获取集成测试环境锁（integration-env.lock，覆盖启动→执行→清理→停止）..."
        try {
            $script:integrationLock = Enter-RepoLock -Name 'integration-env' -TimeoutSeconds 3600 -RepoRoot $script:RepoRoot
        }
        catch {
            $msg = Protect-LogText ([string]$_.Exception.Message)
            Add-StepRecord "准备隔离测试环境" "FAIL" 1 0 $msg ""
            Write-Host ("   ✘ FAIL {0}" -f $msg)
            return $false
        }
    }
    if ($script:externalIsolated) {
        Write-Host "隔离测试环境由外部提供（AI_ERP_ISOLATED_TEST_ENV=1）：$($script:BaseUrl) / $($script:Database)"
        return $true
    }
    if (-not $IsWindows) {
        Add-StepRecord "准备隔离测试环境" "FAIL" 1 0 "非 Windows 环境不支持自动拉起隔离环境；请设置 AI_ERP_ISOLATED_TEST_ENV=1 并指向独立测试服务" ""
        Write-Host "   ✘ FAIL 非 Windows 环境请使用外部隔离服务并设置 AI_ERP_ISOLATED_TEST_ENV=1"
        return $false
    }
    # 先标记为已启动意图：即使 test-env 启动到一半失败，finally 也会调用 Stop 清理残留的 MySQL/后端
    $script:managedEnvStarted = $true
    $ok = Invoke-ScriptStep "准备隔离测试环境（MySQL $TestMysqlPort + 后端 $TestBackendPort，库 $TestDatabase）" "evaluation/regression/test-env.ps1" @("-Action", "Start", "-MysqlPort", "$TestMysqlPort", "-BackendPort", "$TestBackendPort", "-Database", $TestDatabase, "-NoLock")
    if (-not $ok) { return $false }
    $env:AI_ERP_ISOLATED_TEST_ENV = '1'
    $script:BaseUrl = "http://127.0.0.1:$TestBackendPort"
    $script:MysqlHost = '127.0.0.1'
    $script:MysqlPort = $TestMysqlPort
    $script:MysqlUser = 'regtest'
    $script:MysqlPassword = 'regtest_pw'
    $script:Database = $TestDatabase
    $script:passwordProvided = $true
    Set-LocalMysqlTestEnv
    Write-Host "   已切换为隔离测试环境：MySQL 127.0.0.1:$TestMysqlPort / 后端 $($script:BaseUrl) / 库 $TestDatabase"
    return $true
}

function Stop-ManagedRuntime {
    if (-not $script:managedEnvStarted) { return }
    if ($KeepTestEnv) {
        Write-Host ""
        Write-Host "已指定 -KeepTestEnv：保留隔离测试环境（停止请执行 pwsh -File evaluation/regression/test-env.ps1 -Action Stop）"
        return
    }
    Write-Host ""
    Write-Host "停止隔离测试环境..."
    $stopSw = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        & $pwshExe -NoProfile -File (Join-Path $script:RepoRoot "evaluation/regression/test-env.ps1") -Action Stop -MysqlPort $TestMysqlPort -BackendPort $TestBackendPort -NoLock | Out-Host
        $stopExit = $LASTEXITCODE
        if ($null -eq $stopExit) { $stopExit = 0 }
        if ($stopExit -ne 0) {
            $msg = "停止隔离测试环境失败（exit=$stopExit），可能残留测试进程/数据库，整体不能视为干净完成"
            Add-StepRecord "停止隔离测试环境" "FAIL" $stopExit $stopSw.Elapsed.TotalSeconds $msg ""
            Write-Host ("   ✘ FAIL {0}" -f $msg)
            $script:mainExitCode = 1
            if ($Bug) { $script:bugOverall = 'FAIL' }
            if ($script:summaryTitle) { Write-SummaryFile $script:summaryTitle | Out-Null }
        }
    }
    catch {
        $msg = "停止隔离测试环境异常：" + (Protect-LogText ([string]$_.Exception.Message))
        Add-StepRecord "停止隔离测试环境" "FAIL" 1 $stopSw.Elapsed.TotalSeconds $msg ""
        Write-Host ("   ✘ FAIL {0}" -f $msg)
        $script:mainExitCode = 1
        if ($Bug) { $script:bugOverall = 'FAIL' }
        if ($script:summaryTitle) { Write-SummaryFile $script:summaryTitle | Out-Null }
    }
}

# ---------------- PostCheck 通用块 ----------------
function New-MavenFullPostCheck {
    return {
        param($log)
        $cases = Get-SurefireTestCases -RepoRoot $script:RepoRoot
        $sum = Get-SurefireSummary $cases
        if ($sum.failed -gt 0) { return @{ status = 'FAIL'; detail = "JUnit 失败 $($sum.failed)（执行 $($sum.executed)，通过 $($sum.passed)，跳过 $($sum.skipped)）" } }
        if ($sum.executed -le 0) { return @{ status = 'FAIL'; detail = "没有执行任何测试（总用例 $($sum.total)，跳过 $($sum.skipped)）" } }
        return @{ status = 'PASS'; detail = "执行 $($sum.executed)，通过 $($sum.passed)，跳过 $($sum.skipped)" }
    }
}

function New-L1MavenPostCheck {
    return {
        param($log)
        $cases = @(Get-SurefireTestCases -RepoRoot $script:RepoRoot)
        $sum = Get-SurefireSummary $cases
        $issues = [System.Collections.Generic.List[string]]::new()
        if ($sum.failed -gt 0) { $issues.Add("JUnit 失败 $($sum.failed)（执行 $($sum.executed)，通过 $($sum.passed)，跳过 $($sum.skipped)）") }
        if ($sum.executed -le 0) { $issues.Add("没有执行任何测试（总用例 $($sum.total)，跳过 $($sum.skipped)）") }
        # 只有实际执行且 PASS 的测试类才算覆盖：整个测试类全部 SKIP 不得计为已覆盖
        $passedClasses = @($cases | Where-Object { $_.status -eq 'PASS' } | ForEach-Object { $_.class } | Select-Object -Unique)
        $missing = @()
        foreach ($c in @($script:l1ExpectedClasses)) {
            $hit = @($passedClasses | Where-Object { $_ -eq $c -or $_.EndsWith(".$c") })
            if ($hit.Count -eq 0) { $missing += $c }
        }
        if ($missing.Count -gt 0) {
            $sample = ($missing | Select-Object -First 5) -join ', '
            $more = if ($missing.Count -gt 5) { " 等 $($missing.Count) 个" } else { "" }
            $issues.Add("以下 L1 测试类没有通过用例（全部跳过或未执行）：$sample$more")
        }
        # 逐条核对 L1 台账登记的 JUnit 断言：目标全部/部分跳过或缺失都不能 PASS
        $expected = @($script:l1ExpectedJunit)
        $jr = Resolve-JunitExpectations -TestCases $cases -Expectations $expected
        if ($jr.status -ne 'PASS') {
            $issues.Add("L1 台账登记 JUnit 断言未全部通过（$($jr.status)：$($jr.detail)）")
        }
        if ($issues.Count -gt 0) {
            return @{ status = 'FAIL'; detail = ($issues -join '；') }
        }
        return @{ status = 'PASS'; detail = "执行 $($sum.executed)，通过 $($sum.passed)，跳过 $($sum.skipped)；覆盖 $($script:l1ExpectedClasses.Count) 个 L1 测试类；台账 JUnit 断言通过 $($jr.passed)/$($jr.total)" }
    }
}

function New-FrontendPostCheck {
    return {
        param($log)
        $report = $script:activeFrontendReport
        if (-not $report -or -not (Test-Path -LiteralPath $report -PathType Leaf)) {
            return @{ status = 'FAIL'; detail = "前端测试未生成结构化 JUnit 报告（$report），不能判定通过" }
        }
        $cases = @(Get-FrontendTestCases -ReportPath $report)
        if ($cases.Count -eq 0) {
            return @{ status = 'FAIL'; detail = '前端 JUnit 报告为空（0 个用例），不能判定通过' }
        }
        $sum = Get-FrontendSummary $cases
        if ($sum.failed -gt 0) { return @{ status = 'FAIL'; detail = "前端用例失败 $($sum.failed)，通过 $($sum.passed)，跳过 $($sum.skipped)" } }
        if ($sum.executed -le 0) { return @{ status = 'FAIL'; detail = "前端用例全部跳过（$($sum.skipped) 个），没有任何用例实际执行" } }
        if ($sum.passed -le 0) { return @{ status = 'FAIL'; detail = "前端没有通过的用例（执行 $($sum.executed)，跳过 $($sum.skipped)）" } }
        $expected = @($script:l1ExpectedFrontendNames)
        if ($expected.Count -gt 0) {
            $fr = Resolve-FrontendExpectations -TestCases $cases -ExpectedNames $expected
            if ($fr.status -ne 'PASS') {
                return @{ status = 'FAIL'; detail = "L1 台账登记前端断言未全部通过（$($fr.status)：$($fr.detail)）" }
            }
            return @{ status = 'PASS'; detail = "通过 $($sum.passed) 个前端用例，跳过 $($sum.skipped)；台账前端断言通过 $($fr.passed)/$($fr.total)" }
        }
        return @{ status = 'PASS'; detail = "通过 $($sum.passed) 个前端用例，跳过 $($sum.skipped)" }
    }
}

function Invoke-FrontendUnitStep {
    param([string]$Name)
    $script:frontendReportSeq++
    $reportPath = Join-Path $runDir ("frontend-junit-{0:00}.xml" -f $script:frontendReportSeq)
    $script:activeFrontendReport = $reportPath
    return Invoke-NativeStep $Name (Get-NpmCommand) @("run", "test:unit") (Join-Path $script:RepoRoot "vue3") -PostCheck (New-FrontendPostCheck) -Environment @{ AI_ERP_FRONTEND_JUNIT_REPORT = $reportPath }
}

function Invoke-PrepData([string]$Profile) {
    if ($Profile -in @('L3', 'L4', 'L5')) {
        if (-not (Invoke-ScriptStep ("{0}-数据准备 导入商品与订单（import-catalog 2500 单）" -f $Profile) "evaluation/import-catalog.ps1" (New-ImportArgs + @("-OrderCount", "2500")))) { return $false }
    }
    if ($Profile -in @('L4', 'L5')) {
        if (-not (Invoke-ScriptStep ("{0}-数据准备 全链路 E2E 账号与基线（e2e-closure）" -f $Profile) "evaluation/e2e-closure.ps1" (New-DbArgs))) { return $false }
    }
    if ($Profile -in @('L5')) {
        if (-not (Invoke-ScriptStep ("{0}-数据准备 经营分析基线数据（seed-demo-analysis before）" -f $Profile) "evaluation/seed-demo-analysis.ps1" ((New-DbArgs) + @("-Stage", "before")))) { return $false }
    }
    return $true
}

function Invoke-BugDataPrep([object[]]$ScriptChecks, [object[]]$EvalChecks = @()) {
    $plan = Get-BugDataPrepPlan -ScriptChecks $ScriptChecks -EvalChecks $EvalChecks -Online ([bool]$Online)
    if ($plan.needImport) {
        if (-not (Invoke-ScriptStep "Bug 数据准备：导入商品与订单（import-catalog 2500 单）" "evaluation/import-catalog.ps1" (New-ImportArgs + @("-OrderCount", "2500")))) { return $false }
    }
    if ($plan.needActors) {
        if (-not (Invoke-ScriptStep "Bug 数据准备：E2E 账号与基线（e2e-closure）" "evaluation/e2e-closure.ps1" (New-DbArgs))) { return $false }
    }
    if ($plan.needSeed) {
        if (-not (Invoke-ScriptStep "Bug 数据准备：经营分析演示数据（seed before）" "evaluation/seed-demo-analysis.ps1" ((New-DbArgs) + @("-Stage", "before")))) { return $false }
    }
    return $true
}

function Get-JunitCaseDetail([object[]]$TestCases, [string]$Class, [string]$Method) {
    $m = @($TestCases | Where-Object { $_.class -eq $Class -and $_.method -eq $Method })
    if ($m.Count -eq 0) { return @{ status = 'NOT_RUN'; detail = "未找到执行记录（$Class#$Method）" } }
    if (@($m | Where-Object { $_.status -eq 'FAIL' }).Count -gt 0) { return @{ status = 'FAIL'; detail = "测试失败（$Class#$Method）" } }
    if (@($m | Where-Object { $_.status -eq 'PASS' }).Count -gt 0) { return @{ status = 'PASS'; detail = "已执行并通过（$Class#$Method）" } }
    return @{ status = 'SKIP'; detail = "测试被跳过（$Class#$Method，环境条件不满足）" }
}

# ============================ -Bug 单条回归验证 ============================
function Invoke-BugRegression {
    param($b)
    Write-Host ("{0} [{1}] {2}" -f $b.id, $b.level, $b.title)
    Write-Host ("  模块：{0} | 修复：{1} @ {2}" -f $b.module, $b.fixCommit, $b.fixedAt)
    Write-Host ("  症状：{0}" -f $b.symptom)
    Write-Host ("  触发：{0}" -f $b.trigger)
    Write-Host ("  登记断言：{0} 条" -f @($b.checks).Count)

    $checksAll = @($b.checks)
    $verifyOk = Invoke-ScriptStep "Bug 台账引用校验" "evaluation/regression/verify-registry.ps1" @()

    if (-not $verifyOk) {
        foreach ($c in $checksAll) {
            $t = if ($c.type -eq 'junit') { "$($c.class)#$($c.method)" } elseif ($c.type -eq 'script') { "$($c.script) :: $($c.name)" } elseif ($c.type -eq 'eval-case') { "在线评测题 $($c.id)" } else { [string]$c.type }
            Add-BugResult ([string]$c.type) $t "FAIL" "台账引用校验失败，无法验证"
        }
        $script:bugOverall = 'FAIL'
        Write-SummaryFile ("Bug 回归验证：" + $b.id) | Out-Null
        return 1
    }

    $junitChecks = @($checksAll | Where-Object { $_.type -eq 'junit' })
    $frontChecks = @($checksAll | Where-Object { $_.type -eq 'frontend' })
    $hygieneChecks = @($checksAll | Where-Object { $_.type -eq 'hygiene' })
    $fileChecks = @($checksAll | Where-Object { $_.type -eq 'file-contains' })
    $scriptChecks = @($checksAll | Where-Object { $_.type -eq 'script' })
    $evalCaseChecks = @($checksAll | Where-Object { $_.type -eq 'eval-case' })

    $needsRuntime = ($scriptChecks.Count -gt 0) -or ($evalCaseChecks.Count -gt 0 -and $Online) -or ($junitChecks.Count -gt 0 -and $b.level -ne 'L1')
    $runtimeOk = $true
    if ($needsRuntime) {
        $runtimeOk = Start-ManagedRuntime
    }

    $prepOk = $true
    if ($runtimeOk -and $needsRuntime -and (-not $script:externalIsolated)) {
        $planProbe = Get-BugDataPrepPlan -ScriptChecks $scriptChecks -EvalChecks $evalCaseChecks -Online ([bool]$Online)
        if ($planProbe.needImport -or $planProbe.needActors -or $planProbe.needSeed) {
            $prepOk = Invoke-BugDataPrep $scriptChecks $evalCaseChecks
        }
    }

    if ($runtimeOk -and $prepOk) {
        # ---------- 1) JUnit 断言：按 类#方法+方法 精确执行并解析 surefire XML ----------
        if ($junitChecks.Count -gt 0) {
            $byClass = [ordered]@{}
            foreach ($c in $junitChecks) {
                $simple = ([string]$c.class).Split('.')[-1]
                if (-not $byClass.Contains($simple)) { $byClass[$simple] = [System.Collections.Generic.List[string]]::new() }
                if (-not $byClass[$simple].Contains([string]$c.method)) { $byClass[$simple].Add([string]$c.method) }
            }
            $expr = ($byClass.Keys | ForEach-Object { "$_#$($byClass[$_] -join '+')" }) -join ','
            $script:bugJunitExpected = @($junitChecks | ForEach-Object { @{ class = [string]$_.class; method = [string]$_.method } })
            $script:bugJunitResolved = $null
            $bugJunitPost = {
                param($log)
                $cases = Get-SurefireTestCases -RepoRoot $script:RepoRoot
                $r = Resolve-JunitExpectations -TestCases $cases -Expectations $script:bugJunitExpected
                $script:bugJunitResolved = $r
                return @{ status = $r.status; detail = $r.detail }
            }
            $mvn = Get-MavenCommand
            Invoke-NativeStep ("Bug JUnit 回归（{0} 个方法）" -f $junitChecks.Count) $mvn @("-B", "-ntp", "-pl", "erp-api", "-am", "test", "-Dtest=$expr", "-Dsurefire.failIfNoSpecifiedTests=false") -ClearSurefire -PostCheck $bugJunitPost | Out-Null
            $mvnExit = $script:lastStepExitCode
            $mvnStepStatus = $script:lastStepStatus
            $snapRoot = $script:lastSurefireSnapshotRoot
            $cases = if ($snapRoot) { @(Get-SurefireTestCases -RepoRoot $snapRoot) } else { @() }
            foreach ($jc in $junitChecks) {
                $d = Get-JunitCaseDetail -TestCases $cases -Class ([string]$jc.class) -Method ([string]$jc.method)
                if ($mvnExit -ne 0 -and $d.status -eq 'NOT_RUN') {
                    $d = @{ status = 'FAIL'; detail = "Maven 构建/执行失败（exit=$mvnExit），测试未运行" }
                }
                Add-BugResult 'junit' ("{0}#{1}" -f $jc.class, $jc.method) $d.status ([string]$d.detail)
            }
            # 进程/构建失败必须单独展示并让整体 FAIL，即使登记断言恰好都已通过；
            # 但 Maven exit=0 时 PostCheck 的 PARTIAL/SKIP/NOT_RUN 是逐断言状态（如部分用例跳过），
            # 必须保留给 Resolve-BugOverallStatus 汇总为 PARTIAL/SKIP/NOT_RUN，不能误判为进程 FAIL。
            if ($mvnExit -ne 0 -or $mvnStepStatus -eq 'FAIL') {
                Add-BugResult 'step' 'JUnit/Maven 进程' 'FAIL' ("Maven 步骤失败（exit=$mvnExit，status=$mvnStepStatus）：$($script:lastStepDetail)；即使部分断言通过也整体失败")
            }
        }

        # ---------- 2) 前端断言 ----------
        if ($frontChecks.Count -gt 0) {
            if ($SkipFrontend) {
                foreach ($c in $frontChecks) { Add-BugResult 'frontend' ([string]$c.name) 'SKIP' '已指定 -SkipFrontend，未执行' }
            }
            else {
                Invoke-FrontendUnitStep "Bug 前端单测（printProtocol 等）" | Out-Null
                $frontStepStatus = $script:lastStepStatus
                $frontStepExit = $script:lastStepExitCode
                $frontReport = $script:activeFrontendReport
                $frontCases = @()
                if ($frontReport -and (Test-Path -LiteralPath $frontReport)) {
                    $frontCases = @(Get-FrontendTestCases -ReportPath $frontReport)
                }
                foreach ($c in $frontChecks) {
                    $name = [string]$c.name
                    $hits = @($frontCases | Where-Object { $_.name -eq $name })
                    if ($hits.Count -eq 0) {
                        $st = 'NOT_RUN'
                        $dt = "结构化报告中未找到该前端用例（可能已改名/被删除，或测试未运行）"
                        if ($frontStepStatus -eq 'FAIL' -and $frontCases.Count -eq 0) { $dt = "前端测试进程失败（exit=$frontStepExit），未生成该用例结果" }
                        Add-BugResult 'frontend' $name $st $dt
                    }
                    elseif (@($hits | Where-Object { $_.status -eq 'FAIL' }).Count -gt 0) {
                        Add-BugResult 'frontend' $name 'FAIL' '结构化 JUnit 报告显示该用例失败'
                    }
                    elseif (@($hits | Where-Object { $_.status -eq 'PASS' }).Count -gt 0) {
                        Add-BugResult 'frontend' $name 'PASS' '结构化 JUnit 报告显示该用例实际执行并通过'
                    }
                    else {
                        Add-BugResult 'frontend' $name 'SKIP' '结构化 JUnit 报告显示该用例被跳过（未实际执行，不等同通过）'
                    }
                }
                if ($frontStepStatus -ne 'PASS' -and $frontStepStatus -ne 'SKIP') {
                    Add-BugResult 'step' '前端测试进程' 'FAIL' ("前端测试步骤未通过（exit=$frontStepExit）：$($script:lastStepDetail)；即使部分断言通过也整体失败")
                }
                elseif ($frontStepStatus -eq 'SKIP') {
                    Add-BugResult 'step' '前端测试进程' 'SKIP' ("前端测试步骤被跳过：$($script:lastStepDetail)")
                }
            }
        }

        # ---------- 3) 卫生检查 ----------
        if ($hygieneChecks.Count -gt 0) {
            $hygOk = Invoke-ScriptStep "Bug 仓库卫生检查（H-01~H-03）" "evaluation/regression/hygiene-check.ps1" @()
            foreach ($c in $hygieneChecks) {
                if ($hygOk) { Add-BugResult 'hygiene' ([string]$c.name) 'PASS' '仓库卫生检查通过' }
                else { Add-BugResult 'hygiene' ([string]$c.name) 'FAIL' '仓库卫生检查未通过' }
            }
        }

        # ---------- 4) 静态 file-contains 断言（verify-registry 已实际检查） ----------
        foreach ($c in $fileChecks) {
            Add-BugResult 'file-contains' ("{0} :: {1}" -f $c.file, [string]$c.text) 'PASS' '静态片段断言已由台账校验实际核对'
        }

        # ---------- 5) 脚本断言 ----------
        $aiEvalResultFile = $null
        if ($scriptChecks.Count -gt 0) {
            $byScript = $scriptChecks | Group-Object script
            foreach ($g in $byScript) {
                $scriptRel = [string]$g.Name
                if ($scriptRel -eq 'ops/monitor/monitor.ps1') {
                    $monOut = Join-Path $runDir "monitor-bug"
                    Invoke-ScriptStep "Bug 监控健康检查（monitor）" $scriptRel @("-BaseUrl", $script:BaseUrl, "-Count", "1", "-MaxHeapPercent", "95", "-OutputDir", $monOut) | Out-Null
                    # 用生成 JSONL 判定实际结果（script 退出码仅作辅助）
                    $monStatus = $script:lastStepStatus
                    $monDetail = $script:lastStepDetail
                    $mfiles = @(Get-ChildItem -LiteralPath $monOut -Filter 'health-*.jsonl' -File -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending)
                    if ($mfiles.Count -gt 0) {
                        try {
                            $lastRec = (Get-Content -LiteralPath $mfiles[0].FullName -Tail 1 -Encoding UTF8) | ConvertFrom-Json
                            if ($lastRec.healthy -eq $true -and $lastRec.status -eq 'UP') { $monStatus = 'PASS'; $monDetail = '健康检查 status=UP healthy=true' }
                            else { $monStatus = 'FAIL'; $monDetail = ("健康检查异常：status={0} healthy={1}" -f $lastRec.status, $lastRec.healthy) }
                        }
                        catch { $monStatus = 'FAIL'; $monDetail = '健康检查输出解析失败' }
                    }
                    elseif ($monStatus -eq 'PASS') { $monStatus = 'NOT_RUN'; $monDetail = 'monitor 退出码为 0 但未生成健康检查结果文件' }
                    foreach ($c in @($g.Group)) {
                        Add-BugResult 'script' ("{0} :: {1}" -f $scriptRel, $c.name) $monStatus $monDetail
                    }
                    if ($script:lastStepStatus -eq 'FAIL') {
                        Add-BugResult 'step' ("脚本进程（{0}）" -f (Split-Path -Leaf $scriptRel)) 'FAIL' ("监控脚本执行失败（exit=$($script:lastStepExitCode)），整体判定不能为 PASS")
                    }
                    continue
                }

                $onlineIds = @($evalCaseChecks | ForEach-Object { [string]$_.id } | Select-Object -Unique)
                $scriptArgs = switch ($scriptRel) {
                    'evaluation/e2e-closure.ps1' { New-DbArgs }
                    'evaluation/e2e-insight.ps1' { (New-DbArgs) + @("-TestMessageWrites") }
                    'evaluation/concurrency-stress.ps1' { (New-DbArgs) + @("-Concurrency", "$Concurrency", "-PageSamples", "$PageSamples") }
                    'evaluation/ai-eval.ps1' {
                        $a = New-DbArgs
                        if ($Online) {
                            $a = $a + @("-Online")
                            if ($evalCaseChecks.Count -gt 0) { $a = $a + @("-OnlineCaseIds", ($onlineIds -join ',')) }
                        }
                        $a
                    }
                    'evaluation/pagination-benchmark.ps1' { (New-DbArgs) + @("-BenchRows", "$BenchRows", "-Samples", "$BenchSamples", "-DeepSamples", "$BenchDeepSamples", "-PageSize", "$PageSize", "-MaxOffsetRandomP95Ms", "$MaxOffsetRandomP95Ms", "-MaxOffsetDeepP95Ms", "$MaxOffsetDeepP95Ms", "-MaxCursorDeepP95Ms", "$MaxCursorDeepP95Ms") }
                    default { throw "未知的脚本断言路径：$scriptRel" }
                }
                $stepName = "Bug 脚本断言（{0}）" -f (Split-Path -Leaf $scriptRel)
                $stepOk = Invoke-ScriptStep $stepName $scriptRel $scriptArgs
                $stepExit = $script:lastStepExitCode
                $stepStatus = $script:lastStepStatus
                $stepLog = $script:steps[$script:steps.Count - 1].log
                $checkLines = Get-CheckLinesFromLog -LogPath $stepLog
                if ($scriptRel -eq 'evaluation/ai-eval.ps1' -and $stepLog -and (Test-Path -LiteralPath $stepLog)) {
                    $logText = Get-Content -LiteralPath $stepLog -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
                    $m = [regex]::Match($logText, '结果已写入：(.+?\.json)')
                    if ($m.Success) { $aiEvalResultFile = $m.Groups[1].Value.Trim() }
                }
                foreach ($c in @($g.Group)) {
                    $r = Resolve-ScriptCheckFromLog -CheckLines $checkLines -Name ([string]$c.name)
                    $st = $r.status; $dt = $r.detail
                    if ($st -eq 'NOT_RUN' -and $stepExit -ne 0 -and $checkLines.Count -eq 0) {
                        $st = 'FAIL'; $dt = "脚本异常退出（exit=$stepExit），断言未执行"
                    }
                    Add-BugResult 'script' ("{0} :: {1}" -f $scriptRel, $c.name) $st $dt
                }
                # 任何必要脚本步骤执行失败/异常退出，整体必须 FAIL（即使登记的断言都输出 PASS）
                if ($stepStatus -ne 'PASS' -or $stepExit -ne 0) {
                    Add-BugResult 'step' ("脚本进程（{0}）" -f (Split-Path -Leaf $scriptRel)) 'FAIL' ("脚本退出码 $stepExit（步骤状态 $stepStatus）：$($script:lastStepDetail)；整体判定不能为 PASS")
                }
                # 脚本输出了未登记的 [FAIL] 断言也必须让整体失败，防止“只挑登记断言”漏掉真实失败
                $registeredNames = @($g.Group | ForEach-Object { [string]$_.name })
                foreach ($fl in @($checkLines | Where-Object { $_.status -eq 'FAIL' })) {
                    $isRegistered = $false
                    foreach ($rn in $registeredNames) {
                        if ($fl.name -eq $rn -or $fl.name -like "*$rn*" -or $rn -like "*$($fl.name)*") { $isRegistered = $true; break }
                    }
                    if (-not $isRegistered) {
                        Add-BugResult 'script' ("{0} :: [未登记] {1}" -f $scriptRel, $fl.name) 'FAIL' "脚本输出了未登记的失败断言：$($fl.line)"
                    }
                }
            }
        }

        # ---------- 6) 在线评测题断言（eval-case） ----------
        if ($evalCaseChecks.Count -gt 0) {
            if (-not $Online) {
                foreach ($c in $evalCaseChecks) {
                    Add-BugResult 'eval-case' ("评测题 " + $c.id) 'SKIP' '在线评测题需要 -Online（调用真实模型），本次未执行'
                }
            }
            else {
                # 若前面没有执行过带 -Online 的 ai-eval（例如该 Bug 只登记了 eval-case），按登记题号精确补跑一次
                if (-not $aiEvalResultFile) {
                    $onlineIds = @($evalCaseChecks | ForEach-Object { [string]$_.id } | Select-Object -Unique)
                    $onlineArgs = (New-DbArgs) + @("-Online", "-OnlineCaseIds", ($onlineIds -join ','))
                    Invoke-ScriptStep ("Bug 在线评测（ai-eval -Online，仅 {0} 题）" -f $onlineIds.Count) "evaluation/ai-eval.ps1" $onlineArgs | Out-Null
                    if ($script:lastStepStatus -ne 'PASS' -or $script:lastStepExitCode -ne 0) {
                        Add-BugResult 'step' '在线评测进程' 'FAIL' ("ai-eval 在线评测步骤未通过（exit=$($script:lastStepExitCode)）：$($script:lastStepDetail)")
                    }
                    $stepLog = $script:steps[$script:steps.Count - 1].log
                    if ($stepLog -and (Test-Path -LiteralPath $stepLog)) {
                        $logText = Get-Content -LiteralPath $stepLog -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
                        $m = [regex]::Match($logText, '结果已写入：(.+?\.json)')
                        if ($m.Success) { $aiEvalResultFile = $m.Groups[1].Value.Trim() }
                    }
                }
                $evalJson = $null
                if ($aiEvalResultFile -and (Test-Path -LiteralPath $aiEvalResultFile)) {
                    try { $evalJson = Get-Content -LiteralPath $aiEvalResultFile -Raw -Encoding UTF8 | ConvertFrom-Json } catch { }
                }
                foreach ($c in $evalCaseChecks) {
                    if (-not $evalJson -or -not $evalJson.online -or -not $evalJson.online.rows) {
                        Add-BugResult 'eval-case' ("评测题 " + $c.id) 'NOT_RUN' '未找到在线评测结果 JSON'
                        continue
                    }
                    $row = @($evalJson.online.rows | Where-Object { $_.id -eq $c.id }) | Select-Object -First 1
                    if ($null -eq $row) {
                        Add-BugResult 'eval-case' ("评测题 " + $c.id) 'NOT_RUN' '在线评测结果中没有该题'
                    }
                    elseif ($row.pass -eq $true) {
                        Add-BugResult 'eval-case' ("评测题 " + $c.id) 'PASS' '在线评测题通过'
                    }
                    else {
                        Add-BugResult 'eval-case' ("评测题 " + $c.id) 'FAIL' '在线评测题未通过'
                    }
                }
            }
        }
    }
    else {
        foreach ($c in $checksAll) {
            $t = if ($c.type -eq 'junit') { "$($c.class)#$($c.method)" } elseif ($c.type -eq 'script') { "$($c.script) :: $($c.name)" } elseif ($c.type -eq 'eval-case') { "在线评测题 $($c.id)" } else { [string]$c.type }
            Add-BugResult ([string]$c.type) $t 'NOT_RUN' '隔离测试环境或数据准备失败，未执行断言'
        }
        # 必要步骤失败（而非“环境条件不满足的跳过”）必须让整体判 FAIL，不能降级成 exit 3 的 NOT_RUN
        if (-not $runtimeOk) {
            Add-BugResult 'step' '隔离测试环境' 'FAIL' "隔离测试环境准备/启动失败：$($script:lastStepDetail)"
        }
        elseif (-not $prepOk) {
            Add-BugResult 'step' 'Bug 数据准备' 'FAIL' "数据准备步骤失败：$($script:lastStepDetail)"
        }
        else {
            Add-BugResult 'step' 'Bug 回归前置阶段' 'FAIL' '前置阶段未完成，但未记录到具体错误'
        }
    }

    # ---------- 汇总 -Bug 状态 ----------
    $rs = @($script:bugResults)
    $overall = Resolve-BugOverallStatus -Results $rs
    $script:bugOverall = $overall

    Write-SummaryFile ("Bug 回归验证：" + $b.id) | Out-Null
    if ($overall -eq 'PASS') { return 0 }
    if ($overall -eq 'FAIL') { return 1 }
    return 3
}

# ============================ 分级执行 ============================
$allPassed = $true
$script:mainExitCode = 1

try {
    if ($Bug) {
        $target = @($registry.bugs | Where-Object { $_.id -eq $Bug })
        if ($target.Count -eq 0) {
            Write-Host "找不到 Bug 编号：$Bug（可用 -List 查看全部）"
            $script:mainExitCode = 2
        }
        else {
            $script:mainExitCode = Invoke-BugRegression $target[0]
        }
    }
    else {
    switch ($Level) {
        "L1" {
            if (-not (Invoke-ScriptStep "L1-1 历史 Bug 库引用校验" "evaluation/regression/verify-registry.ps1" @())) { $allPassed = $false }
            if (-not (Invoke-ScriptStep "L1-2 仓库卫生检查" "evaluation/regression/hygiene-check.ps1" @())) { $allPassed = $false }
            $classes = @($levels.l1JunitClasses)
            $script:l1ExpectedClasses = $classes
            $l1JunitList = [System.Collections.Generic.List[object]]::new()
            $l1FrontList = [System.Collections.Generic.List[string]]::new()
            foreach ($rb in @($registry.bugs)) {
                if ([string]$rb.level -ne 'L1') { continue }
                foreach ($chk in @($rb.checks)) {
                    if ([string]$chk.type -eq 'junit') {
                        $l1JunitList.Add(@{ class = [string]$chk.class; method = [string]$chk.method })
                    }
                    elseif ([string]$chk.type -eq 'frontend') {
                        $fname = [string]$chk.name
                        if ($fname -and -not $l1FrontList.Contains($fname)) { $l1FrontList.Add($fname) }
                    }
                }
            }
            $script:l1ExpectedJunit = @($l1JunitList)
            $script:l1ExpectedFrontendNames = @($l1FrontList)
            Write-Host ("L1 台账断言准入：JUnit {0} 条，前端 {1} 条（均须实际执行并通过；非登记环境跳过不影响判定）" -f @($script:l1ExpectedJunit).Count, @($script:l1ExpectedFrontendNames).Count)
            if (-not (Invoke-NativeStep ("L1-3 后端快速回归（{0} 个测试类）" -f $classes.Count) (Get-MavenCommand) @("-B", "-ntp", "-pl", "erp-api", "-am", "test", "-Dtest=$($classes -join ',')", "-Dsurefire.failIfNoSpecifiedTests=false") -ClearSurefire -PostCheck (New-L1MavenPostCheck))) { $allPassed = $false }
            if (-not $SkipFrontend) {
                if (-not (Invoke-FrontendUnitStep "L1-4 前端单测")) { $allPassed = $false }
            }
        }
        "L2" {
            if (-not (Invoke-ScriptStep "L2-1 历史 Bug 库引用校验" "evaluation/regression/verify-registry.ps1" @())) { $allPassed = $false }
            if (-not (Invoke-ScriptStep "L2-2 仓库卫生检查" "evaluation/regression/hygiene-check.ps1" @())) { $allPassed = $false }
            if (-not (Invoke-NativeStep "L2-3 后端全量单元/回归测试" (Get-MavenCommand) @("-B", "-ntp", "test") -ClearSurefire -PostCheck (New-MavenFullPostCheck))) { $allPassed = $false }
            if (-not $SkipFrontend) {
                if (-not (Invoke-FrontendUnitStep "L2-4 前端单测")) { $allPassed = $false }
            }
        }
        "L3" {
            if (-not (Invoke-ScriptStep "L3-0 历史 Bug 库引用校验" "evaluation/regression/verify-registry.ps1" @())) { $allPassed = $false }
            if (-not (Invoke-ScriptStep "L3-0 仓库卫生检查" "evaluation/regression/hygiene-check.ps1" @())) { $allPassed = $false }
            $followUp = @("L3-2 MySQL 集成测试（mvn test + 真实测试库）", "L3-3 全链路 E2E 闭环（e2e-closure）", "L3-4 经营分析基线数据（seed-demo-analysis before）", "L3-5 经营分析 E2E（e2e-insight）", "L3-6 AI 评测离线层（ai-eval）", "L3-7 监控冒烟（monitor）")
            if (Start-ManagedRuntime) {
                $prepOk = $true
                if (-not $script:externalIsolated) {
                    $prepOk = Invoke-PrepData 'L3'
                }
                if (-not $prepOk) {
                    $allPassed = $false
                    foreach ($s in $followUp) { Add-StepRecord $s "NOT_RUN" 0 0 "隔离测试数据准备失败，未执行" "" }
                }
                elseif (Invoke-HealthPrecondition $followUp) {
                    if (-not $script:externalIsolated) { Set-LocalMysqlTestEnv }
                    $envs = @("OPERATIONS_TEST_JDBC_URL", "DATA_CENTER_TEST_JDBC_URL", "AI_MEMORY_TEST_JDBC_URL")
                    $missing = @($envs | Where-Object { -not [Environment]::GetEnvironmentVariable($_) })
                    if ($missing.Count -eq 0) {
                        if (-not (Invoke-NativeStep "L3-2 MySQL 集成测试（mvn test + 真实测试库）" (Get-MavenCommand) @("-B", "-ntp", "test") -ClearSurefire -PostCheck (New-MavenFullPostCheck))) { $allPassed = $false }
                    }
                    elseif ($RequireMysqlTests) {
                        Add-StepRecord "L3-2 MySQL 集成测试（mvn test + 真实测试库）" "FAIL" 1 0 ("缺少环境变量：" + ($missing -join ',')) ""
                        Write-Host ("   ✘ FAIL 缺少 MySQL 测试库环境变量：{0}" -f ($missing -join ','))
                        $allPassed = $false
                    }
                    else {
                        Add-StepRecord "L3-2 MySQL 集成测试（mvn test + 真实测试库）" "SKIP" 0 0 ("未设置 " + ($missing -join ',')) ""
                        Write-Host ("   - SKIP 未设置 MySQL 集成测试环境变量（{0}）；CI 的 backend job 会执行这部分，本地可加 -RequireMysqlTests 强制要求。" -f ($missing -join ','))
                    }
                    $dbArgs = New-DbArgs
                    if (-not (Invoke-ScriptStep "L3-3 全链路 E2E 闭环（e2e-closure）" "evaluation/e2e-closure.ps1" $dbArgs)) { $allPassed = $false }
                    if (-not (Invoke-ScriptStep "L3-4 经营分析基线数据（seed-demo-analysis before）" "evaluation/seed-demo-analysis.ps1" ($dbArgs + @("-Stage", "before")))) { $allPassed = $false }
                    if (-not (Invoke-ScriptStep "L3-5 经营分析 E2E（e2e-insight）" "evaluation/e2e-insight.ps1" ($dbArgs + @("-TestMessageWrites")))) { $allPassed = $false }
                    if (-not (Invoke-ScriptStep "L3-6 AI 评测离线层（ai-eval）" "evaluation/ai-eval.ps1" $dbArgs)) { $allPassed = $false }
                    if (-not (Invoke-ScriptStep "L3-7 监控冒烟（monitor）" "ops/monitor/monitor.ps1" @("-BaseUrl", $script:BaseUrl, "-Count", "1", "-MaxHeapPercent", "95", "-OutputDir", (Join-Path $runDir "monitor")))) { $allPassed = $false }
                }
                else { $allPassed = $false }
            }
            else { $allPassed = $false }
        }
        "L4" {
            $followUp = @("L4-2 并发压测（concurrency-stress）", "L4-3 订单分页基准（pagination-benchmark）")
            if (Start-ManagedRuntime) {
                $prepOk = $true
                if (-not $script:externalIsolated) {
                    $prepOk = Invoke-PrepData 'L4'
                }
                if (-not $prepOk) {
                    $allPassed = $false
                    foreach ($s in $followUp) { Add-StepRecord $s "NOT_RUN" 0 0 "隔离测试数据准备失败，未执行" "" }
                }
                elseif (Invoke-HealthPrecondition $followUp) {
                    $dbArgs = New-DbArgs
                    if (-not (Invoke-ScriptStep "L4-2 并发压测（concurrency-stress）" "evaluation/concurrency-stress.ps1" ($dbArgs + @("-Concurrency", "$Concurrency", "-PageSamples", "$PageSamples")))) { $allPassed = $false }
                    if ($SkipPagination) {
                        Add-StepRecord "L4-3 订单分页基准（pagination-benchmark）" "SKIP" 0 0 "-SkipPagination" ""
                        Write-Host "   - SKIP 已指定 -SkipPagination"
                    }
                    else {
                        $benchArgs = $dbArgs + @("-BenchRows", "$BenchRows", "-Samples", "$BenchSamples", "-DeepSamples", "$BenchDeepSamples", "-PageSize", "$PageSize", "-MaxOffsetRandomP95Ms", "$MaxOffsetRandomP95Ms", "-MaxOffsetDeepP95Ms", "$MaxOffsetDeepP95Ms", "-MaxCursorDeepP95Ms", "$MaxCursorDeepP95Ms")
                        if (-not (Invoke-ScriptStep "L4-3 订单分页基准（pagination-benchmark）" "evaluation/pagination-benchmark.ps1" $benchArgs)) { $allPassed = $false }
                    }
                }
                else { $allPassed = $false }
            }
            else { $allPassed = $false }
        }
        "L5" {
            $followUp = @("L5-2 AI 评测离线层（ai-eval）", "L5-3 AI 在线评测（ai-eval -Online）")
            if (Start-ManagedRuntime) {
                $prepOk = $true
                if (-not $script:externalIsolated) {
                    $prepOk = Invoke-PrepData 'L5'
                }
                if (-not $prepOk) {
                    $allPassed = $false
                    foreach ($s in $followUp) { Add-StepRecord $s "NOT_RUN" 0 0 "隔离测试数据准备失败，未执行" "" }
                }
                elseif (Invoke-HealthPrecondition $followUp) {
                    $dbArgs = New-DbArgs
                    if (-not (Invoke-ScriptStep "L5-2 AI 评测离线层（ai-eval）" "evaluation/ai-eval.ps1" $dbArgs)) { $allPassed = $false }
                    if ($Online) {
                        if (-not (Invoke-ScriptStep "L5-3 AI 在线评测（ai-eval -Online）" "evaluation/ai-eval.ps1" ($dbArgs + @("-Online")))) { $allPassed = $false }
                    }
                    else {
                        Add-StepRecord "L5-3 AI 在线评测（ai-eval -Online）" "SKIP" 0 0 "未加 -Online" ""
                        Write-Host "   - SKIP 未加 -Online（在线评测会调用真实模型，耗时较长）"
                    }
                }
                else { $allPassed = $false }
            }
            else { $allPassed = $false }
        }
    }
        Write-SummaryFile ("回归测试 " + $Level) | Out-Null
        $script:mainExitCode = if ($allPassed) { 0 } else { 1 }
    }
}
finally {
    try { Stop-ManagedRuntime }
    finally {
        if ($script:integrationLock) {
            Exit-RepoLock $script:integrationLock
            $script:integrationLock = $null
        }
    }
}
# 所有必要步骤（含 finally 中的环境清理）完成后，才生成并打印最终汇总，保证控制台/JSON/退出码一致。
if ($script:summaryTitle) {
    $finalResult = Write-SummaryFile $script:summaryTitle
    if ($script:mainExitCode -eq 0 -and $script:lastSummary -and $script:lastSummary.result -ne 'PASS') {
        $script:mainExitCode = 1
    }
    Show-SummaryResult
}
exit $script:mainExitCode