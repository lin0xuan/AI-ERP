# MySQL 逻辑全量备份（业务库 + 数据中台 dc_* 快照表）
# 产生：<OutputDir>/<Database>-<yyyyMMdd-HHmmss>/<Database>.sql、.sha256、manifest.json
# 默认保留 14 天；不会把密码写入 manifest、日志或命令行参数（通过 MYSQL_PWD 传递）。
param(
    [string]$MysqldumpPath = "mysqldump",
    [string]$MysqlHost = "127.0.0.1",
    [int]$MysqlPort = 3306,
    [string]$MysqlUser = "root",
    [string]$MysqlPassword = $env:MYSQL_PASSWORD,
    [string]$Database = "qihang-erp",
    [string]$OutputDir = "",
    [int]$RetentionDays = 14
)
$ErrorActionPreference = "Stop"
if ($Database -notmatch '^[A-Za-z0-9_][A-Za-z0-9_$-]*$') { throw "数据库名不合法" }
if ($RetentionDays -lt 1) { throw "RetentionDays 至少为 1，避免误删刚生成的备份" }
$repoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
if (-not $OutputDir) { $OutputDir = Join-Path $repoRoot "backups" }
$cmd = Get-Command $MysqldumpPath -ErrorAction SilentlyContinue
if (-not $cmd) { throw "找不到 mysqldump：$MysqldumpPath，可通过 -MysqldumpPath 指定" }
$dumper = if ($cmd.Source) { $cmd.Source } else { $MysqldumpPath }

New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$backupId = "$Database-$stamp"
$backupDir = Join-Path $OutputDir $backupId
New-Item -ItemType Directory -Force -Path $backupDir | Out-Null
$sqlFile = Join-Path $backupDir "$Database.sql"
$errFile = Join-Path $backupDir "mysqldump.stderr.log"

$oldPwd = $env:MYSQL_PWD
try {
    if ($MysqlPassword) { $env:MYSQL_PWD = $MysqlPassword } else { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue }
    $args = @(
        "--host=$MysqlHost", "--port=$MysqlPort", "--user=$MysqlUser", "--protocol=TCP",
        "--default-character-set=utf8mb4", "--single-transaction", "--quick",
        "--routines", "--triggers", "--events", "--hex-blob", "--set-gtid-purged=OFF",
        "--result-file=$sqlFile", $Database
    )
    & $dumper @args 2> $errFile
    if ($LASTEXITCODE -ne 0) {
        $errTail = if (Test-Path $errFile) { (Get-Content $errFile -Raw -ErrorAction SilentlyContinue) } else { "" }
        throw "mysqldump 失败（退出码 $LASTEXITCODE）：$($errTail -replace $MysqlPassword, '***')"
    }
} finally {
    if ($null -ne $oldPwd) { $env:MYSQL_PWD = $oldPwd } else { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue }
}
if (-not (Test-Path $sqlFile) -or (Get-Item $sqlFile).Length -lt 100) { throw "备份文件为空或不存在：$sqlFile" }
Remove-Item $errFile -ErrorAction SilentlyContinue

$hash = (Get-FileHash -Algorithm SHA256 -Path $sqlFile).Hash.ToLowerInvariant()
$hashLine = "$hash  $Database.sql"
Set-Content -Path "$sqlFile.sha256" -Value $hashLine -Encoding utf8
$manifest = [ordered]@{
    backupId      = $backupId
    database      = $Database
    createdAtUtc  = (Get-Date).ToUniversalTime().ToString("o")
    createdAtLocal= (Get-Date).ToString("o")
    file          = "$Database.sql"
    sizeBytes     = (Get-Item $sqlFile).Length
    sha256        = $hash
    includes      = @("business tables", "dc_* data center snapshots", "ai_trace_*", "routines/triggers/events")
    format        = "mysqldump single database (no USE statement; restore with -Database target)"
}
$manifest | ConvertTo-Json -Depth 5 | Set-Content -Path (Join-Path $backupDir "manifest.json") -Encoding utf8

# 仅清理本库命名规则且带 manifest 的旧目录，避免误删其他文件
if ($RetentionDays -gt 0) {
    $cutoff = (Get-Date).AddDays(-$RetentionDays)
    Get-ChildItem -Directory -Path $OutputDir -Filter "$Database-*" | Where-Object {
        $_.FullName -ne (Get-Item $backupDir).FullName -and (Test-Path (Join-Path $_.FullName "manifest.json"))
    } | ForEach-Object {
        $manifestPath = Join-Path $_.FullName "manifest.json"
        $meta = Get-Content $manifestPath -Raw | ConvertFrom-Json
        if ($meta.createdAtLocal -and ([datetime]$meta.createdAtLocal) -lt $cutoff) {
            Remove-Item -Recurse -Force $_.FullName
        }
    }
}
[pscustomobject]@{ backupId = $backupId; directory = $backupDir; sqlFile = $sqlFile; sha256 = $hash; sizeBytes = (Get-Item $sqlFile).Length } | ConvertTo-Json -Compress