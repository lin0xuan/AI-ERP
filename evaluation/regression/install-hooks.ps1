# 安装/卸载本地 Git hooks（core.hooksPath=.githooks）
#   pre-commit → L1 快速回归（每次提交自动跑）
#   pre-push   → L2 全量本地回归（每次推送自动跑）
#
# 用法：
#   pwsh -NoProfile -File evaluation/regression/install-hooks.ps1
#   pwsh -NoProfile -File evaluation/regression/install-hooks.ps1 -Uninstall
param(
    [switch]$Uninstall
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
Push-Location $repoRoot
try {
    if ($Uninstall) {
        git config --unset core.hooksPath 2>$null
        $localEnv = Join-Path $repoRoot ".githooks/local-env.sh"
        if (Test-Path -LiteralPath $localEnv) { Remove-Item -LiteralPath $localEnv -Force }
        Write-Host "已卸载本地 Git hooks：core.hooksPath 已移除"
        exit 0
    }

    $hooksDir = Join-Path $repoRoot ".githooks"
    foreach ($f in @("pre-commit", "pre-push")) {
        if (-not (Test-Path -LiteralPath (Join-Path $hooksDir $f))) { throw "缺少 hook 文件：.githooks/$f" }
    }

    # 记录当前可用的 pwsh 路径，供 Git Bash 的 sh 钩子直接调用（该文件已在 .gitignore 中忽略）
    # 优先使用系统级稳定路径（不依赖豆包沙箱运行时），最后才回退到当前进程路径
    $localAppDataPwsh = [System.IO.Path]::Combine($env:LOCALAPPDATA, "Microsoft\WindowsApps\pwsh.exe")
    $candidates = @(
        "C:\Program Files\PowerShell\7\pwsh.exe",
        $localAppDataPwsh,
        (Get-Process -Id $PID).Path,
        (Get-Command pwsh -ErrorAction SilentlyContinue | Select-Object -First 1).Source
    ) | Where-Object { $_ -and (Test-Path -LiteralPath $_) } | Select-Object -Unique
    $pwshPath = $null
    foreach ($c in $candidates) {
        try {
            & $c -NoProfile -Command "exit 0" *> $null
            if ($LASTEXITCODE -eq 0) { $pwshPath = $c; break }
        } catch { }
    }
    if (-not $pwshPath) { throw "未找到可用的 PowerShell 7（pwsh），无法安装 hooks" }
    $posixPath = ($pwshPath -replace '\\', '/')
    Set-Content -LiteralPath (Join-Path $hooksDir "local-env.sh") -Value ("PWSH='{0}'" -f $posixPath) -Encoding ascii -NoNewline

    git config core.hooksPath .githooks
    if ($LASTEXITCODE -ne 0) { throw "git config core.hooksPath .githooks 失败" }
    $effective = (git config --get core.hooksPath)
    Write-Host "已安装本地 Git hooks：core.hooksPath = $effective"
    Write-Host "  pre-commit → L1 快速回归（台账校验 + 卫生检查 + 核心逻辑 + 前端单测）"
    Write-Host "  pre-push   → L2 全量本地回归（全部后端测试 + 前端单测 + 台账/卫生校验）"
    Write-Host "  记录本机 pwsh：$pwshPath（.githooks/local-env.sh，不入库）"
    Write-Host "  临时跳过（不推荐）：SKIP_REGRESSION=1 git commit / git push"
} finally {
    Pop-Location
}