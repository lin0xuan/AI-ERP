# 回归护栏：仓库卫生静态检查（不依赖数据库、后端，毫秒级完成）
#
# 对应历史 Bug：
#   H-01 明文凭据残留（BUG：京东云打印调试 URL、拼多多/抖店 Token 示例注释）
#   H-02 docker-compose 漏挂数据库迁移（BUG：系统配置菜单迁移 20261215 漏挂载）
#   H-03 数仓脚本硬编码旧项目绝对路径（BUG：_patch.py 写死旧仓库路径，仓库移动后失效）
#
# 用法：
#   pwsh -NoProfile -File evaluation/regression/hygiene-check.ps1
# 退出码：0 全部通过；1 存在失败项。
param(
    [string]$RepoRoot = ""
)

$ErrorActionPreference = "Stop"
if (-not $RepoRoot) { $RepoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent }
$script:failed = 0

function Check {
    param([string]$Id, [string]$Name, [bool]$Pass, [string]$Detail = "")
    if ($Pass) { Write-Host ("[PASS] {0} {1} {2}" -f $Id, $Name, $Detail) }
    else {
        $script:failed++
        Write-Host ("[FAIL] {0} {1} {2}" -f $Id, $Name, $Detail)
    }
}

# ---------- H-01 明文凭据扫描 ----------
$textExt = @(".java", ".kt", ".xml", ".yml", ".yaml", ".properties", ".json", ".ts", ".js", ".vue",
    ".ps1", ".py", ".sh", ".sql", ".md", ".txt", ".ini", ".example", ".html", ".css", ".env")
$secretPatterns = @(
    @{ name = "SiliconFlow/私有 API Key"; regex = 'pk-[A-Za-z0-9]{24,}' },
    @{ name = "OpenAI 风格 API Key"; regex = 'sk-[A-Za-z0-9]{24,}' },
    @{ name = "UUID 形式 access_token/refresh_token 字面量"; regex = '(?i)(access_token|refresh_token)\s*[:=]\s*["'']?[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}' },
    @{ name = "疑似长 token 字面量"; regex = '(?i)(access_token|refresh_token|app_secret)\s*[:=]\s*["'']?[A-Za-z0-9_\-]{24,}' }
)
$hits = [System.Collections.Generic.List[string]]::new()
$scanned = 0
Push-Location $RepoRoot
try {
    $tracked = @(git -c core.quotepath=false ls-files)
} finally { Pop-Location }
foreach ($rel in $tracked) {
    $ext = [IO.Path]::GetExtension($rel).ToLowerInvariant()
    if ($textExt -notcontains $ext -and -not ($rel -like ".env.example")) { continue }
    if ($rel -match '^(evaluation/results|docs/migrations|docs/init-data)/') { continue }
    $full = Join-Path $RepoRoot $rel
    if (-not (Test-Path -LiteralPath $full -PathType Leaf)) { continue }
    $info = Get-Item -LiteralPath $full
    if ($info.Length -gt 2MB) { continue }
    $scanned++
    $text = Get-Content -LiteralPath $full -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
    if (-not $text) { continue }
    $lineNo = 0
    foreach ($line in ($text -split "`r?`n")) {
        $lineNo++
        foreach ($p in $secretPatterns) {
            if ($line -match $p.regex) {
                # 只输出位置与命中规则名，绝不输出匹配行内容（避免检查凭据时再次把凭据打印到日志）
                $hits.Add(("{0}:{1} [{2}]" -f $rel, $lineNo, $p.name))
                break
            }
        }
    }
}
Check "H-01" "明文凭据扫描（已扫描 $scanned 个跟踪文本文件）" ($hits.Count -eq 0) $(if ($hits.Count -eq 0) { "" } else { "发现 $($hits.Count) 处（已脱敏，仅显示位置）：" + (($hits | Select-Object -First 8) -join " || ") })

# ---------- H-02 docker-compose 迁移挂载完整性 ----------
$composePath = Join-Path $RepoRoot "docker-compose.yml"
$migrationsDir = Join-Path $RepoRoot "docs/migrations"
$exemptMigrations = @{
    # 已并入 docs/qihang-erp.sql 的迁移：fresh init 时重复执行会列重复/报错，因此不再挂载
    "20261217_ewaybill_lock_fields.sql" = "waybill_lock_token"
}
$compose = if (Test-Path -LiteralPath $composePath) { Get-Content -LiteralPath $composePath -Raw -Encoding UTF8 } else { "" }
$migrationProblems = [System.Collections.Generic.List[string]]::new()
$migrationFiles = @(Get-ChildItem -LiteralPath $migrationsDir -Filter *.sql -File -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Name | Sort-Object)
$dumpPath = Join-Path $RepoRoot "docs/qihang-erp.sql"
$dumpText = if (Test-Path -LiteralPath $dumpPath) { Get-Content -LiteralPath $dumpPath -Raw -Encoding UTF8 } else { "" }
foreach ($name in $migrationFiles) {
    if ($exemptMigrations.ContainsKey($name)) {
        $marker = $exemptMigrations[$name]
        if ($dumpText -notmatch [regex]::Escape($marker)) { $migrationProblems.Add("$name 标记为已并入 dump，但 docs/qihang-erp.sql 未找到列 $marker") }
        continue
    }
    if ($compose -notmatch [regex]::Escape("./docs/migrations/$name")) { $migrationProblems.Add("docker-compose.yml 未挂载 docs/migrations/$name") }
}
foreach ($m in [regex]::Matches($compose, '\./docs/migrations/([A-Za-z0-9_.\-]+\.sql)')) {
    $name = $m.Groups[1].Value
    if (-not (Test-Path -LiteralPath (Join-Path $migrationsDir $name))) { $migrationProblems.Add("docker-compose.yml 挂载了不存在的迁移文件 $name") }
}
Check "H-02" "docker-compose 迁移挂载完整（$($migrationFiles.Count) 个迁移，豁免 $($exemptMigrations.Count) 个已并入 dump）" ($migrationProblems.Count -eq 0) $(if ($migrationProblems.Count -eq 0) { "" } else { $migrationProblems -join " || " })

# ---------- H-03 数仓脚本不得硬编码用户目录 / 必须按仓库位置解析数据目录 ----------
$warehouseProblems = [System.Collections.Generic.List[string]]::new()
Push-Location $RepoRoot
try {
    $warehouseFiles = @(git -c core.quotepath=false ls-files -- warehouse)
} finally { Pop-Location }
foreach ($rel in $warehouseFiles) {
    if ($rel -match '(_runtime|_libs|rt/_dl|rt/_libs|rt/lib|rt/jars|rt/kafka)/') { continue }
    if ([IO.Path]::GetExtension($rel).ToLowerInvariant() -notin @(".py", ".ps1", ".ini", ".sh")) { continue }
    $full = Join-Path $RepoRoot $rel
    if (-not (Test-Path -LiteralPath $full -PathType Leaf)) { continue }
    $text = Get-Content -LiteralPath $full -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
    if (-not $text) { continue }
    if ([IO.Path]::GetExtension($rel).ToLowerInvariant() -eq ".py" -and $text -match 'C:[/\\]+Users') {
        $warehouseProblems.Add("$rel 仍硬编码 C:/Users 绝对路径（应基于 __file__ 相对定位）")
    }
}
$startRt = Join-Path $RepoRoot "warehouse/rt/start_rt.ps1"
if (Test-Path -LiteralPath $startRt) {
    $startText = Get-Content -LiteralPath $startRt -Raw -Encoding UTF8
    if ($startText -notmatch '--datadir=\$dataDir' -or $startText -notmatch "Join-Path \`$Repo '_runtime\\mysql-data'") {
        $warehouseProblems.Add("warehouse/rt/start_rt.ps1 未按脚本所在仓库位置覆盖 MySQL datadir（需含 Join-Path `$Repo '_runtime\mysql-data' 与 --datadir=`$dataDir）")
    }
}
Check "H-03" "数仓脚本路径与仓库位置解耦" ($warehouseProblems.Count -eq 0) $(if ($warehouseProblems.Count -eq 0) { "" } else { $warehouseProblems -join " || " })

Write-Host ""
if ($script:failed -gt 0) {
    Write-Host ("仓库卫生检查失败：{0} 项未通过" -f $script:failed)
    exit 1
}
Write-Host "仓库卫生检查全部通过"
exit 0