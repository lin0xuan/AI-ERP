# AI ERP 统一测试入口
#
# 一条命令运行分散在 erp-api/src/test/java、vue3/tests、evaluation/ 下的自动化测试并汇总结果。
# 内部委托给 evaluation/regression/run-regression.ps1（分级回归运行器）。
#
# 用法：
#   pwsh -NoProfile -File evaluation/run-all.ps1
#       → 默认 LOCAL：本地全量回归（L2：台账校验 + 仓库卫生 + 全部后端单元/回归测试 + 前端单测），不需要后端/MySQL。
#   pwsh -NoProfile -File evaluation/run-all.ps1 -Level L1
#       → 快速层（每次改完代码）
#   pwsh -NoProfile -File evaluation/run-all.ps1 -Level L3
#       → 集成层（本地自动拉起隔离环境：MySQL 23316 + 后端 18088 + 库 qihang_erp_test，结束后自动停止）
#   pwsh -NoProfile -File evaluation/run-all.ps1 -Level L3 -KeepTestEnv
#       → 同上，但保留隔离环境现场（手动停止：evaluation/regression/test-env.ps1 -Action Stop）
#   pwsh -NoProfile -File evaluation/run-all.ps1 -Level ALL -Online
#       → 依次 L1 → L2 → L3 → L4 → L5（任一级失败即停止；L4 百万行基准耗时较长）
#   pwsh -NoProfile -File evaluation/run-all.ps1 -Bug BUG-003
#       → 真实执行某条历史 Bug 登记在案的回归断言（必要时自动拉起隔离环境）
#   pwsh -NoProfile -File evaluation/run-all.ps1 -List
#       → 列出历史 Bug 台账
#   pwsh -NoProfile -File evaluation/run-all.ps1 -Level SELF
#       → 回归测试框架自测（隔离护栏、状态判定、锁、fixture 假通过/清理场景；修改回归框架后必跑）
#
# 退出码：0 全部通过；1 存在失败（含命令缺失/零测试执行/构建异常）；2 参数/台账错误；3 -Bug 为 SKIP/PARTIAL/NOT_RUN。
param(
    [ValidateSet("LOCAL", "L1", "L2", "L3", "L4", "L5", "SELF", "ALL")]
    [string]$Level = "LOCAL",
    [string]$Bug = "",
    [switch]$List,
    [switch]$Online,
    [switch]$SkipFrontend,
    [switch]$SkipPagination,
    [switch]$RequireMysqlTests,
    [switch]$KeepTestEnv,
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
    [double]$MaxCursorDeepP95Ms = 200
)

$ErrorActionPreference = "Continue"
$RepoRoot = Split-Path $PSScriptRoot -Parent
$runner = Join-Path $PSScriptRoot "regression/run-regression.ps1"
$pwshExe = (Get-Process -Id $PID).Path
if (-not $pwshExe) { $pwshExe = "pwsh" }

$common = @("-BaseUrl", $BaseUrl, "-MysqlPath", $MysqlPath, "-MysqlHost", $MysqlHost, "-MysqlPort", "$MysqlPort", "-MysqlUser", $MysqlUser, "-Database", $Database,
    "-Concurrency", "$Concurrency", "-PageSamples", "$PageSamples", "-BenchRows", "$BenchRows", "-BenchSamples", "$BenchSamples", "-BenchDeepSamples", "$BenchDeepSamples", "-PageSize", "$PageSize",
    "-MaxOffsetRandomP95Ms", "$MaxOffsetRandomP95Ms", "-MaxOffsetDeepP95Ms", "$MaxOffsetDeepP95Ms", "-MaxCursorDeepP95Ms", "$MaxCursorDeepP95Ms")
if ($PSBoundParameters.ContainsKey('MysqlPassword')) { $common += @("-MysqlPassword", $MysqlPassword) }
if ($Online) { $common += "-Online" }
if ($SkipFrontend) { $common += "-SkipFrontend" }
if ($SkipPagination) { $common += "-SkipPagination" }
if ($RequireMysqlTests) { $common += "-RequireMysqlTests" }
if ($KeepTestEnv) { $common += "-KeepTestEnv" }

if ($List) {
    & $pwshExe -NoProfile -File $runner @common -List
    exit $LASTEXITCODE
}
if ($Bug) {
    & $pwshExe -NoProfile -File $runner @common -Bug $Bug
    exit $LASTEXITCODE
}

if ($Level -eq 'SELF') {
    & $pwshExe -NoProfile -File (Join-Path $PSScriptRoot "regression/selftest-runner.ps1")
    exit $LASTEXITCODE
}
if ($Level -ne 'ALL') {
    $lv = if ($Level -eq 'LOCAL') { 'L2' } else { $Level }
    if ($Level -eq 'LOCAL') { Write-Host "AI ERP 统一测试入口：默认 LOCAL = L2 本地全量回归（不需要后端/MySQL；L3~L5 请显式指定 -Level）" }
    & $pwshExe -NoProfile -File $runner @common -Level $lv
    exit $LASTEXITCODE
}

# -Level ALL：依次执行 L1 → L5，任一级失败即停止
$results = [System.Collections.Generic.List[object]]::new()
$levels = @("L1", "L2", "L3", "L4", "L5")
$failedAt = ""
foreach ($lv in $levels) {
    if ($failedAt) {
        $results.Add([pscustomobject]@{ level = $lv; result = "SKIP"; note = "前置级别 $failedAt 失败，未执行" })
        continue
    }
    Write-Host ""
    Write-Host "################################################################"
    Write-Host "#  统一测试入口：开始执行 $lv"
    Write-Host "################################################################"
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    & $pwshExe -NoProfile -File $runner @common -Level $lv
    $code = $LASTEXITCODE
    $sw.Stop()
    if ($code -eq 0) {
        $results.Add([pscustomobject]@{ level = $lv; result = "PASS"; note = ("{0}s" -f [Math]::Round($sw.Elapsed.TotalSeconds, 1)) })
    } else {
        $results.Add([pscustomobject]@{ level = $lv; result = "FAIL"; note = ("exit=$code, {0}s" -f [Math]::Round($sw.Elapsed.TotalSeconds, 1)) })
        $failedAt = $lv
    }
}

Write-Host ""
Write-Host "==================== 统一测试入口汇总 ===================="
foreach ($r in $results) {
    Write-Host ("  {0}  {1}  {2}" -f $r.level.PadRight(3), $r.result.PadRight(5), $r.note)
}
$overall = if ($failedAt) { 1 } else { 0 }
Write-Host ("  总结：{0}" -f $(if ($overall -eq 0) { "全部级别通过" } else { "在 $failedAt 失败，后续级别未执行" }))
exit $overall