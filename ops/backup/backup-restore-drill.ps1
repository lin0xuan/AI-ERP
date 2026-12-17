# 备份 + 恢复到临时库 + 清理 的自动演练脚本（可用于本机或 CI）
# 验证：备份非空、SHA256 通过、恢复成功、关键表行数与原库一致。不会修改来源库。
param(
    [string]$MysqldumpPath = "mysqldump",
    [string]$MysqlPath = "mysql",
    [string]$MysqlHost = "127.0.0.1",
    [int]$MysqlPort = 3306,
    [string]$MysqlUser = "root",
    [string]$MysqlPassword = $env:MYSQL_PASSWORD,
    [string]$Database = "qihang-erp",
    [string]$VerifyTables = "o_order,sys_user,dc_job,dc_fact",
    [switch]$KeepWorkspace
)
$ErrorActionPreference = "Stop"
$tempRoot = Join-Path ([System.IO.Path]::GetTempPath()) ("ai-erp-backup-drill-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
$suffix = [guid]::NewGuid().ToString("N").Substring(0, 6)
$restoreDb = ($Database -replace '-', '_') + "_restore_" + $suffix
$backupDir = $null; $created = $false
try {
    $backupJson = & (Join-Path $PSScriptRoot "backup-mysql.ps1") -MysqldumpPath $MysqldumpPath -MysqlHost $MysqlHost -MysqlPort $MysqlPort -MysqlUser $MysqlUser -MysqlPassword $MysqlPassword -Database $Database -OutputDir $tempRoot -RetentionDays 1
    if ($LASTEXITCODE -ne 0) { throw "backup-mysql.ps1 执行失败" }
    $backup = $backupJson | ConvertFrom-Json
    $backupDir = [string]$backup.directory
    $restoreJson = & (Join-Path $PSScriptRoot "restore-mysql.ps1") -BackupDir $backupDir -Database $restoreDb -MysqlPath $MysqlPath -MysqlHost $MysqlHost -MysqlPort $MysqlPort -MysqlUser $MysqlUser -MysqlPassword $MysqlPassword -CreateDatabase -VerifyTables $VerifyTables
    if ($LASTEXITCODE -ne 0) { throw "restore-mysql.ps1 执行失败" }
    $created = $true
    $restore = $restoreJson | ConvertFrom-Json

    $oldPwd = $env:MYSQL_PWD
    try {
        if ($MysqlPassword) { $env:MYSQL_PWD = $MysqlPassword } else { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue }
        $base = @("--host=$MysqlHost", "--port=$MysqlPort", "--user=$MysqlUser", "--protocol=TCP", "-N", "-B")
        $comparisons = @()
        foreach ($item in @($restore.verifiedTables)) {
            $table = [string]$item.table
            $src = [int64]((& $MysqlPath @base "-D" $Database "--execute=SELECT COUNT(*) FROM ``$table``" 2>$null) | Select-Object -Last 1).Trim()
            $dst = [int64]((& $MysqlPath @base "-D" $restoreDb "--execute=SELECT COUNT(*) FROM ``$table``" 2>$null) | Select-Object -Last 1).Trim()
            if ($src -ne $dst) { throw "恢复行数不一致：$table 原库=$src 恢复库=$dst" }
            $comparisons += [pscustomobject]@{ table = $table; rows = $src }
        }
    } finally {
        if ($null -ne $oldPwd) { $env:MYSQL_PWD = $oldPwd } else { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue }
    }
    [pscustomobject]@{
        ok = $true; sourceDatabase = $Database; restoreDatabase = $restoreDb; backupId = $backup.backupId
        sizeBytes = $backup.sizeBytes; sha256 = $backup.sha256; tables = $comparisons
    } | ConvertTo-Json -Depth 5 -Compress
} finally {
    try {
        if ($created) {
            $oldPwd = $env:MYSQL_PWD
            try {
                if ($MysqlPassword) { $env:MYSQL_PWD = $MysqlPassword } else { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue }
                & $MysqlPath "--host=$MysqlHost" "--port=$MysqlPort" "--user=$MysqlUser" "--protocol=TCP" "--execute=DROP DATABASE IF EXISTS ``$restoreDb``" 2>$null | Out-Null
            } finally {
                if ($null -ne $oldPwd) { $env:MYSQL_PWD = $oldPwd } else { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue }
            }
        }
    } catch { }
    if (-not $KeepWorkspace -and (Test-Path $tempRoot)) { Remove-Item -Recurse -Force $tempRoot -ErrorAction SilentlyContinue }
    elseif ($KeepWorkspace) { Write-Host "备份演练产物保留在：$tempRoot" }
}