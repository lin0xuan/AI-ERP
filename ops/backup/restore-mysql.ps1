# 从 backup-mysql.ps1 产物恢复 MySQL，并在恢复后校验关键表存在。
# 默认拒绝覆盖备份来源库；灾备切回原库时显式加 -Force。演练/验证推荐恢复到新库：
#   restore-mysql.ps1 -BackupDir backups/qihang-erp-... -Database qihang_erp_restore -CreateDatabase -VerifyTables "o_order,sys_user,dc_job,dc_fact"
param(
    [Parameter(Mandatory = $true)][string]$BackupDir,
    [Parameter(Mandatory = $true)][string]$Database,
    [string]$MysqlPath = "mysql",
    [string]$MysqlHost = "127.0.0.1",
    [int]$MysqlPort = 3306,
    [string]$MysqlUser = "root",
    [string]$MysqlPassword = $env:MYSQL_PASSWORD,
    [switch]$CreateDatabase,
    [switch]$Force,
    [string]$VerifyTables = "o_order,sys_user"
)
$ErrorActionPreference = "Stop"
if ($Database -notmatch '^[A-Za-z0-9_][A-Za-z0-9_$-]*$') { throw "目标数据库名不合法" }
if (-not (Test-Path -LiteralPath $BackupDir)) { throw "备份目录不存在：$BackupDir" }
$manifestPath = Join-Path $BackupDir "manifest.json"
if (-not (Test-Path $manifestPath)) { throw "缺少 manifest.json，拒绝恢复来源不明的文件" }
$manifest = Get-Content $manifestPath -Raw -Encoding UTF8 | ConvertFrom-Json
$sqlFile = Join-Path $BackupDir ([string]$manifest.file)
if (-not (Test-Path $sqlFile)) { throw "备份 SQL 不存在：$sqlFile" }
if ($manifest.database -eq $Database -and -not $Force) { throw "目标库与备份来源库相同；确认要覆盖请显式加 -Force" }

$shaFile = "$sqlFile.sha256"
if ($shaFile -and (Test-Path $shaFile)) {
    $expectedLine = (Get-Content $shaFile -Raw).Trim()
    $expected = ($expectedLine -split '\s+')[0].ToLowerInvariant()
    $actual = (Get-FileHash -Algorithm SHA256 -Path $sqlFile).Hash.ToLowerInvariant()
    if ($expected -ne $actual) { throw "备份文件 SHA256 校验失败，拒绝恢复" }
} elseif ($manifest.sha256) {
    $actual = (Get-FileHash -Algorithm SHA256 -Path $sqlFile).Hash.ToLowerInvariant()
    if ([string]$manifest.sha256 -ne $actual) { throw "备份文件 SHA256 校验失败，拒绝恢复" }
} else {
    throw "备份缺少校验信息，拒绝恢复"
}

$cmd = Get-Command $MysqlPath -ErrorAction SilentlyContinue
if (-not $cmd) { throw "找不到 mysql 客户端：$MysqlPath，可通过 -MysqlPath 指定" }
$client = if ($cmd.Source) { $cmd.Source } else { $MysqlPath }
$baseArgs = @("--host=$MysqlHost", "--port=$MysqlPort", "--user=$MysqlUser", "--protocol=TCP", "--default-character-set=utf8mb4")

$oldPwd = $env:MYSQL_PWD
try {
    if ($MysqlPassword) { $env:MYSQL_PWD = $MysqlPassword } else { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue }
    if ($CreateDatabase) {
        & $client @baseArgs "--execute=CREATE DATABASE IF NOT EXISTS ``$Database`` CHARACTER SET utf8mb4" 2>&1 | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "创建目标数据库失败（退出码 $LASTEXITCODE）" }
    } else {
        & $client @baseArgs "--execute=SELECT 1" "-D" $Database 2>&1 | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "目标数据库不存在或无法连接；可加 -CreateDatabase 或先手动建库" }
    }
    $errFile = [System.IO.Path]::GetTempFileName()
    try {
        $restoreArgs = $baseArgs + @("-D", $Database)
        $proc = Start-Process -FilePath $client -ArgumentList $restoreArgs -RedirectStandardInput $sqlFile -RedirectStandardError $errFile -NoNewWindow -PassThru -Wait
        if ($proc.ExitCode -ne 0) {
            $tail = (Get-Content $errFile -Raw -ErrorAction SilentlyContinue)
            throw "mysql 恢复失败（退出码 $($proc.ExitCode)）：$($tail -replace $MysqlPassword, '***')"
        }
    } finally { Remove-Item $errFile -Force -ErrorAction SilentlyContinue }

    $tables = @($VerifyTables -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    $verified = @()
    foreach ($table in $tables) {
        if ($table -notmatch '^[A-Za-z0-9_]+$') { throw "VerifyTables 表名不合法：$table" }
        $count = & $client @baseArgs "-D" $Database "-N" "-B" "--execute=SELECT COUNT(*) FROM ``$table``" 2>$null
        if ($LASTEXITCODE -ne 0) { throw "恢复后校验失败：表 $table 不存在或不可读" }
        $verified += [pscustomobject]@{ table = $table; rows = [int64]([string]$count | Select-Object -Last 1).Trim() }
    }
    [pscustomobject]@{
        restored = $true; database = $Database; backupId = $manifest.backupId
        sha256Verified = $true; verifiedTables = $verified
    } | ConvertTo-Json -Depth 5 -Compress
} finally {
    if ($null -ne $oldPwd) { $env:MYSQL_PWD = $oldPwd } else { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue }
}