param(
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$MvnArguments = @()
)
# 带仓库级互斥锁的 Maven 包装器：同一仓库目录内多个 AI/终端同时构建时串行执行，避免 target 目录互相覆盖。
# 用法： pwsh -NoProfile -File evaluation/regression/mvn-locked.ps1 -B -ntp test
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot 'common.ps1')

$mvn = $null
foreach ($n in @('mvn.cmd', 'mvn')) {
    $cmd = Get-Command $n -CommandType Application -ErrorAction SilentlyContinue
    if ($cmd) { $mvn = $cmd.Source; break }
}
if (-not $mvn) {
    Write-Host "找不到 Maven（mvn.cmd/mvn）"
    exit 127
}
$lock = $null
try {
    $lock = Enter-RepoLock -Name 'maven'
    & $mvn @MvnArguments
    exit $LASTEXITCODE
}
finally {
    Exit-RepoLock $lock
}