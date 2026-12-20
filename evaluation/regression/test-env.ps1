# 回归测试专用隔离环境管理器（本地 Windows）
#
# 提供一套与日常开发环境完全隔离的测试环境：
#   - MySQL：127.0.0.1:23316（独立数据目录 .runtime/regression-test/mysql-data，root 空密码 + 应用账号 regtest/regtest_pw）
#   - 数据库：qihang_erp_test（主业务测试库）+ operations_test / datacenter_test / memory_test（集成测试库），每次 Start 重建
#   - 后端：127.0.0.1:18088，独立 Redis DB 15（复用本机 Redis 6379）
#
# 用法：
#   pwsh -File evaluation/regression/test-env.ps1 -Action Start
#   pwsh -File evaluation/regression/test-env.ps1 -Action Stop
# 一般不需要手动执行：evaluation/regression/run-regression.ps1 的 L3/L4/L5 与 -Bug 模式会自动调用。
param(
    [ValidateSet('Start', 'Stop')]
    [string]$Action = 'Start',
    [string]$RepoRoot = "",
    [int]$MysqlPort = 23316,
    [int]$BackendPort = 18088,
    [string]$Database = "qihang_erp_test",
    [string]$AppUser = "regtest",
    [string]$AppPassword = "regtest_pw",
    [string]$AdminPasswordBcrypt = '$2a$10$oP2xEXNEhjEdBSOCoxCtY.z5msd5dMgQCTd42SUFu0vNTipucGoMq',
    [string]$MysqlDir = "C:\00x_app\environment\mysql-8.4.11\mysql-8.4.11-winx64",
    [string]$JavaExe = "",
    [string]$RedisHost = "127.0.0.1",
    [int]$RedisPort = 6379,
    [string]$RedisPassword = "changeme",
    [switch]$SkipDataReset,
    [switch]$NoLock,
    [int]$StartTimeoutSec = 120
)

$ErrorActionPreference = "Stop"

. (Join-Path $PSScriptRoot 'common.ps1')

if (-not $RepoRoot) { $RepoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent }
$RepoRoot = (Resolve-Path -LiteralPath $RepoRoot).Path
if ($Database -notmatch '(?i)_(test|ci|e2e|regression)$') {
    throw "隔离测试数据库名必须以 _test 结尾：$Database"
}
if ($BackendPort -eq 8088) { throw "隔离测试后端不允许使用 8088 端口" }
if ($MysqlPort -eq 3306) { throw "隔离测试 MySQL 不允许使用 3306 端口" }

$mysqlExe = Join-Path $MysqlDir 'bin\mysql.exe'
$mysqldExe = Join-Path $MysqlDir 'bin\mysqld.exe'
$mysqladminExe = Join-Path $MysqlDir 'bin\mysqladmin.exe'
if (-not (Test-Path -LiteralPath $mysqldExe)) { throw "找不到 mysqld：$mysqldExe" }

$runtimeDir = Join-Path $RepoRoot '.runtime\regression-test'
$dataDir = Join-Path $runtimeDir 'mysql-data'
$stateFile = Join-Path $runtimeDir 'state.json'
$mysqlErrLog = Join-Path $runtimeDir 'mysql.err.log'
$mysqlPidFile = Join-Path $runtimeDir 'mysql.pid'
$initErrLog = Join-Path $runtimeDir 'mysql-init.err.log'
$backendOutLog = Join-Path $runtimeDir 'backend.out.log'
$backendErrLog = Join-Path $runtimeDir 'backend.err.log'
$buildLog = Join-Path $runtimeDir 'build.log'
$runJar = Join-Path $runtimeDir 'ai-erp-api-test.jar'
$testDbs = @($Database, 'operations_test', 'datacenter_test', 'memory_test')

function Test-TcpPort {
    param([string]$HostName = '127.0.0.1', [int]$Port)
    $client = [System.Net.Sockets.TcpClient]::new()
    try {
        $task = $client.ConnectAsync($HostName, $Port)
        if (-not $task.Wait(800)) { return $false }
        return $client.Connected
    }
    catch { return $false }
    finally { $client.Dispose() }
}

function Get-ListenerPid {
    param([int]$Port)
    try {
        $conn = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction Stop | Select-Object -First 1
        if ($conn) { return [int]$conn.OwningProcess }
    }
    catch { }
    return 0
}

function Get-ProcCommandLine {
    param([int]$ProcessId)
    try {
        $p = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessId" -ErrorAction Stop
        if ($p) { return [string]$p.CommandLine }
    }
    catch { }
    return ''
}

function Stop-PidByPort {
    param([int]$Port, [string[]]$RequirePatterns, [string]$Label, [switch]$GracefulMysql)
    $procId = Get-ListenerPid -Port $Port
    if ($procId -le 0) { return }
    $cmd = Get-ProcCommandLine -ProcessId $procId
    $ok = $true
    foreach ($pat in $RequirePatterns) {
        if ($cmd -notmatch $pat) { $ok = $false }
    }
    if (-not $ok) {
        throw "端口 $Port 被非测试环境进程占用（PID=$procId），拒绝终止：$cmd"
    }
    Write-Host "   停止 $Label（PID=$procId，端口 $Port）"
    if ($GracefulMysql -and (Test-Path -LiteralPath $mysqladminExe)) {
        try {
            & $mysqladminExe --no-defaults -h 127.0.0.1 -P $Port -u root shutdown 2>$null | Out-Null
        }
        catch { }
        for ($i = 0; $i -lt 20; $i++) {
            if (-not (Test-TcpPort -Port $Port)) { return }
            Start-Sleep -Milliseconds 300
        }
    }
    try { Stop-Process -Id $procId -Force -ErrorAction Stop } catch { }
    for ($i = 0; $i -lt 30; $i++) {
        if (-not (Test-TcpPort -Port $Port)) { return }
        Start-Sleep -Milliseconds 300
    }
}

function Invoke-Mysql {
    param(
        [string]$Sql = "",
        [string]$DatabaseName = "",
        [string]$User = "root",
        [string]$Password = "",
        [string]$SourceFile = "",
        [switch]$AllowFailure
    )
    $args = @('--no-defaults', '-h', '127.0.0.1', '-P', "$MysqlPort", '-u', $User, '--default-character-set=utf8mb4', '--protocol=TCP')
    if ($Password) { $args += "--password=$Password" }
    if ($DatabaseName) { $args += @('-D', $DatabaseName) }
    $global:LASTEXITCODE = 0
    if ($SourceFile) {
        $fwd = $SourceFile -replace '\\', '/'
        $out = & $mysqlExe @args -e "SOURCE $fwd" 2>&1
        $code = $LASTEXITCODE
    }
    else {
        $out = $Sql | & $mysqlExe @args 2>&1
        $code = $LASTEXITCODE
    }
    if ($code -ne 0 -and -not $AllowFailure) {
        $msg = (($out | Out-String).Trim())
        if ($msg.Length -gt 800) { $msg = $msg.Substring(0, 800) }
        throw ("mysql 执行失败（exit={0}）：{1}" -f $code, (Protect-LogText $msg))
    }
    return $out
}

function Stop-TestEnv {
    if (Test-Path -LiteralPath $stateFile) {
        $state = Get-Content -LiteralPath $stateFile -Raw -Encoding UTF8 | ConvertFrom-Json
        if ($state.backendPid) {
            $cmd = Get-ProcCommandLine -ProcessId ([int]$state.backendPid)
            if ($cmd -match 'ai-erp-api') {
                Write-Host "   停止隔离测试后端（PID=$($state.backendPid)，端口 $BackendPort）"
                try { Stop-Process -Id ([int]$state.backendPid) -Force -ErrorAction Stop } catch { }
            }
        }
        Remove-Item -LiteralPath $stateFile -Force -ErrorAction SilentlyContinue
    }
    Stop-PidByPort -Port $BackendPort -RequirePatterns @('ai-erp-api-test\.jar') -Label '隔离测试后端'
    Stop-PidByPort -Port $MysqlPort -RequirePatterns @('mysqld', 'regression-test') -Label '隔离测试 MySQL' -GracefulMysql
    Write-Host "隔离测试环境已停止。"
}

function Get-JavaExe {
    if ($JavaExe -and (Test-Path -LiteralPath $JavaExe)) { return $JavaExe }
    if ($env:JAVA_HOME) {
        $candidate = Join-Path $env:JAVA_HOME 'bin\java.exe'
        if (Test-Path -LiteralPath $candidate) { return $candidate }
    }
    $known = 'C:\Program Files\Microsoft\jdk-21.0.13.103-hotspot\bin\java.exe'
    if (Test-Path -LiteralPath $known) { return $known }
    $cmd = Get-Command java.exe -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    throw "找不到 java.exe，请通过 -JavaExe 指定"
}

function Get-MavenExe {
    $cmd = Get-Command mvn.cmd -ErrorAction SilentlyContinue
    if (-not $cmd) { $cmd = Get-Command mvn -ErrorAction SilentlyContinue }
    if ($cmd) { return $cmd.Source }
    $fallback = 'C:\00x_app\environment\maven-3.9.16\apache-maven-3.9.16\bin\mvn.cmd'
    if (Test-Path -LiteralPath $fallback) { return $fallback }
    throw "找不到 Maven（mvn.cmd）"
}

function Get-BackendJar {
    $jars = @(Get-ChildItem -LiteralPath (Join-Path $RepoRoot 'erp-api\target') -Filter 'ai-erp-api-*.jar' -File -ErrorAction SilentlyContinue | Where-Object { $_.Name -notmatch 'original' })
    if ($jars.Count -eq 0) { return $null }
    return ($jars | Sort-Object LastWriteTime -Descending | Select-Object -First 1)
}

function Test-ExecutableJar {
    param([System.IO.FileInfo]$Jar)
    if ($null -eq $Jar -or $Jar.Length -lt 1048576) { return $false }
    try {
        Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction SilentlyContinue
        $zip = [System.IO.Compression.ZipFile]::OpenRead($Jar.FullName)
        try {
            $entry = $zip.GetEntry('META-INF/MANIFEST.MF')
            if ($null -eq $entry) { return $false }
            $reader = New-Object System.IO.StreamReader($entry.Open())
            try { $manifest = $reader.ReadToEnd() } finally { $reader.Close() }
            return ($manifest -match '(?im)^Main-Class:')
        }
        finally { $zip.Dispose() }
    }
    catch { return $false }
}

function Test-JarUpToDate {
    param([System.IO.FileInfo]$Jar)
    if ($null -eq $Jar) { return $false }
    # 必须确认是可执行的 Spring Boot fat jar（打包中断可能留下没有 Main-Class 的薄 jar）
    if (-not (Test-ExecutableJar $Jar)) { return $false }
    $jarTime = $Jar.LastWriteTimeUtc
    # 根 pom + 各模块 pom
    $poms = @(Get-ChildItem -LiteralPath $RepoRoot -Filter 'pom.xml' -File -ErrorAction SilentlyContinue)
    foreach ($dir in Get-ChildItem -LiteralPath $RepoRoot -Directory -ErrorAction SilentlyContinue) {
        $mp = Join-Path $dir.FullName 'pom.xml'
        if (Test-Path -LiteralPath $mp) {
            $poms += Get-Item -LiteralPath $mp
        }
    }
    foreach ($p in $poms) { if ($p.LastWriteTimeUtc -gt $jarTime) { return $false } }
    # 各模块 src/main 源码与资源
    $skipDirs = @('target', 'node_modules', '.git', '.runtime', 'vue3', 'evaluation', 'docs')
    foreach ($dir in Get-ChildItem -LiteralPath $RepoRoot -Directory -ErrorAction SilentlyContinue) {
        if ($skipDirs -contains $dir.Name) { continue }
        $mainDir = Join-Path $dir.FullName 'src\main'
        if (-not (Test-Path -LiteralPath $mainDir)) { continue }
        $newer = Get-ChildItem -LiteralPath $mainDir -Recurse -File -ErrorAction SilentlyContinue | Where-Object { $_.LastWriteTimeUtc -gt $jarTime } | Select-Object -First 1
        if ($newer) { return $false }
    }
    return $true
}

function Build-BackendIfNeeded {
    $jar = Get-BackendJar
    if (Test-JarUpToDate -Jar $jar) {
        Write-Host "   后端 jar 已是最新：$($jar.Name)（$($jar.LastWriteTime.ToString('yyyy-MM-dd HH:mm:ss'))）"
        if (-not (Test-Path -LiteralPath $runJar) -or (Get-Item -LiteralPath $runJar).LastWriteTimeUtc -lt $jar.LastWriteTimeUtc) {
            Copy-Item -LiteralPath $jar.FullName -Destination $runJar -Force
        }
        return (Get-Item -LiteralPath $runJar)
    }
    $mvn = Get-MavenExe
    # Windows 上若日常后端直接从 erp-api/target/ai-erp-api-*.jar 运行，会锁住 target 下的 jar，导致 repackage 无法重命名
    foreach ($existingJar in @(Get-ChildItem -LiteralPath (Join-Path $RepoRoot 'erp-api\target') -Filter 'ai-erp-api-*.jar' -File -ErrorAction SilentlyContinue)) {
        try {
            $probe = [System.IO.File]::Open($existingJar.FullName, 'Open', 'ReadWrite', 'None')
            $probe.Dispose()
        }
        catch {
            throw ("无法重新打包后端：{0} 正被另一个进程（通常是 8088 日常后端）占用。请先从副本 jar 启动日常后端（例如复制到 .runtime/ 后运行），或临时停止占用该 jar 的进程后重试。" -f $existingJar.Name)
        }
    }
    Write-Host "   检测到业务代码/pom 变更，重新打包后端 jar（持有 maven 仓库锁）..."
    $lock = Enter-RepoLock -Name 'maven' -RepoRoot $RepoRoot
    try {
        $mvnArgs = @('-B', '-ntp', '-DskipTests', 'package')
        $global:LASTEXITCODE = 0
        Push-Location -LiteralPath $RepoRoot
        try {
            & $mvn @mvnArgs *> $buildLog
            $code = $LASTEXITCODE
        }
        finally { Pop-Location }
        if ($code -ne 0) {
            $tail = (Get-Content -LiteralPath $buildLog -Tail 30 -ErrorAction SilentlyContinue) -join "`n"
            throw ("后端打包失败（exit={0}），详见 {1}`n{2}" -f $code, $buildLog, (Protect-LogText $tail))
        }
    }
    finally { Exit-RepoLock $lock }
    $jar = Get-BackendJar
    if ($null -eq $jar) { throw "打包完成但找不到 erp-api/target/ai-erp-api-*.jar" }
    Write-Host "   打包完成：$($jar.Name)"
    # 复制到隔离运行目录再启动，避免隔离后端反过来锁住 target 下的 jar
    Copy-Item -LiteralPath $jar.FullName -Destination $runJar -Force
    return (Get-Item -LiteralPath $runJar)
}

function Start-TestEnv {
    New-Item -ItemType Directory -Path $runtimeDir -Force | Out-Null

    # 1) 确保隔离 MySQL 已运行
    $mysqlPid = Get-ListenerPid -Port $MysqlPort
    if ($mysqlPid -gt 0) {
        $cmd = Get-ProcCommandLine -ProcessId $mysqlPid
        if ($cmd -notmatch 'mysqld' -or $cmd -notmatch 'regression-test') {
            throw "端口 $MysqlPort 被非隔离测试 MySQL 占用（PID=$mysqlPid）：$cmd"
        }
        Write-Host "   隔离 MySQL 已运行（PID=$mysqlPid，端口 $MysqlPort）"
    }
    else {
        if (-not (Test-Path -LiteralPath (Join-Path $dataDir 'mysql'))) {
            Write-Host "   初始化隔离 MySQL 数据目录：$dataDir"
            New-Item -ItemType Directory -Path $dataDir -Force | Out-Null
            Remove-Item -LiteralPath $initErrLog -Force -ErrorAction SilentlyContinue
            $global:LASTEXITCODE = 0
            & $mysqldExe --no-defaults --initialize-insecure "--basedir=$MysqlDir" "--datadir=$dataDir" "--log-error=$initErrLog" | Out-Null
            if ($LASTEXITCODE -ne 0) {
                $tail = ''
                if (Test-Path -LiteralPath $initErrLog) { $tail = (Get-Content -LiteralPath $initErrLog -Tail 20) -join "`n" }
                throw ("初始化隔离 MySQL 失败（exit={0}）：{1}" -f $LASTEXITCODE, $tail)
            }
        }
        Remove-Item -LiteralPath $mysqlErrLog -Force -ErrorAction SilentlyContinue
        Remove-Item -LiteralPath $mysqlPidFile -Force -ErrorAction SilentlyContinue
        Write-Host "   启动隔离 MySQL（127.0.0.1:$MysqlPort，数据目录 .runtime/regression-test/mysql-data）..."
        $mysqldArgs = @(
            '--no-defaults',
            "--basedir=$MysqlDir",
            "--datadir=$dataDir",
            "--port=$MysqlPort",
            '--bind-address=127.0.0.1',
            '--mysqlx=OFF',
            '--default-time-zone=+08:00',
            '--character-set-server=utf8mb4',
            '--collation-server=utf8mb4_0900_ai_ci',
            "--log-error=$mysqlErrLog",
            "--pid-file=$mysqlPidFile"
        )
        Start-Process -FilePath $mysqldExe -ArgumentList $mysqldArgs -WindowStyle Hidden | Out-Null
        $ready = $false
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        while ($sw.Elapsed.TotalSeconds -lt 40) {
            if (Test-TcpPort -Port $MysqlPort) {
                $probe = Invoke-Mysql -Sql "SELECT 1;" -AllowFailure
                if ($LASTEXITCODE -eq 0) { $ready = $true; break }
            }
            Start-Sleep -Milliseconds 500
        }
        if (-not $ready) {
            $tail = ''
            if (Test-Path -LiteralPath $mysqlErrLog) { $tail = (Get-Content -LiteralPath $mysqlErrLog -Tail 20) -join "`n" }
            throw "隔离 MySQL 启动超时（端口 $MysqlPort）。日志尾部：`n$tail"
        }
        $mysqlPid = Get-ListenerPid -Port $MysqlPort
    }

    # 2) 应用账号与测试库重置
    if (-not $SkipDataReset) {
        # 重建测试库前必须先停止已运行的隔离后端：Spring Boot 启动时会初始化 ef_* 等基础表，
        # 若复用旧进程，重置后的新库将缺少这些表且旧连接池状态不可靠（会导致接口 500）。
        $backendBeforeReset = Get-ListenerPid -Port $BackendPort
        if ($backendBeforeReset -gt 0) {
            $cmdBeforeReset = Get-ProcCommandLine -ProcessId $backendBeforeReset
            if ($cmdBeforeReset -notmatch 'ai-erp-api-test\.jar') {
                throw "端口 $BackendPort 被非隔离测试后端占用（PID=$backendBeforeReset）：$cmdBeforeReset"
            }
            Write-Host "   重建测试库前停止现有隔离测试后端（PID=$backendBeforeReset，端口 $BackendPort）"
            Stop-PidByPort -Port $BackendPort -RequirePatterns @('ai-erp-api-test\.jar') -Label '隔离测试后端'
        }
        Write-Host "   重建隔离测试库：$($testDbs -join ', ')（日常库 qihang-erp 不受影响）"
        Invoke-Mysql -Sql ("CREATE USER IF NOT EXISTS '{0}'@'%' IDENTIFIED BY '{1}'; CREATE USER IF NOT EXISTS '{0}'@'localhost' IDENTIFIED BY '{1}'; GRANT ALL PRIVILEGES ON *.* TO '{0}'@'%' WITH GRANT OPTION; GRANT ALL PRIVILEGES ON *.* TO '{0}'@'localhost' WITH GRANT OPTION; FLUSH PRIVILEGES;" -f $AppUser, $AppPassword) | Out-Null

        foreach ($db in $testDbs) {
            if ($db -notmatch '(?i)_(test|ci|e2e|regression)$') { throw "拒绝重建非测试库：$db" }
            Invoke-Mysql -Sql ("DROP DATABASE IF EXISTS ``{0}``; CREATE DATABASE ``{0}`` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;" -f $db) | Out-Null
        }

        $dump = Join-Path $RepoRoot 'docs\qihang-erp.sql'
        if (-not (Test-Path -LiteralPath $dump)) { throw "找不到基础库脚本：$dump" }
        Write-Host "   导入基础库脚本 docs/qihang-erp.sql -> $Database ..."
        Invoke-Mysql -DatabaseName $Database -SourceFile $dump | Out-Null

        $migDir = Join-Path $RepoRoot 'docs\migrations'
        if (Test-Path -LiteralPath $migDir) {
            $migs = Get-ChildItem -LiteralPath $migDir -Filter '*.sql' -File | Sort-Object Name
            foreach ($mig in $migs) {
                if ($mig.Name -eq '20261217_ewaybill_lock_fields.sql') { continue }  # 已并入基础 dump
                Write-Host "   应用迁移 $($mig.Name)"
                Invoke-Mysql -DatabaseName $Database -SourceFile $mig.FullName | Out-Null
            }
        }

        $sqlAdmin = "UPDATE sys_user SET password='$AdminPasswordBcrypt' WHERE user_name='admin';"
        Invoke-Mysql -DatabaseName $Database -Sql $sqlAdmin | Out-Null
        Write-Host "   隔离测试库初始化完成（admin 密码已重置为测试默认值）。"
    }

    # 3) 按需打包并启动隔离后端
    $existingBackendPid = Get-ListenerPid -Port $BackendPort
    if ($existingBackendPid -gt 0) {
        $cmd = Get-ProcCommandLine -ProcessId $existingBackendPid
        if ($cmd -notmatch 'ai-erp-api-test\.jar') {
            throw "端口 $BackendPort 被非隔离测试后端占用（PID=$existingBackendPid）：$cmd"
        }
        Write-Host "   隔离测试后端已运行（PID=$existingBackendPid，端口 $BackendPort）"
    }
    else {
        $jar = Build-BackendIfNeeded
        $java = Get-JavaExe
        $jdbcUrl = "jdbc:mysql://127.0.0.1:$MysqlPort/$Database" + "?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=GMT%2B8"
        # 用临时启动脚本承载环境变量并通过 WMI 创建进程：
        #   1) 避免 URL 中的 & / ? 在命令行被转义；
        #   2) 避免后台 Java 进程继承调用方 stdout/stderr 管道句柄，导致 `*>` 重定向的运行器一直等 EOF 卡死。
        $envOverrides = [ordered]@{
            SERVER_PORT                     = "$BackendPort"
            SPRING_DATASOURCE_URL           = $jdbcUrl
            SPRING_DATASOURCE_USERNAME      = $AppUser
            SPRING_DATASOURCE_PASSWORD      = $AppPassword
            SPRING_DATA_REDIS_HOST          = $RedisHost
            SPRING_DATA_REDIS_PORT          = "$RedisPort"
            SPRING_DATA_REDIS_DATABASE      = "15"
            SPRING_DATA_REDIS_PASSWORD      = $RedisPassword
        }
        $launcher = Join-Path $runtimeDir 'start-backend.cmd'
        $launcherLines = @('@echo off', 'setlocal')
        foreach ($k in $envOverrides.Keys) { $launcherLines += ('set "{0}={1}"' -f $k, ([string]$envOverrides[$k] -replace '%', '%%')) }
        $launcherLines += ('"{0}" -jar "{1}" >"{2}" 2>"{3}"' -f $java, $runJar, $backendOutLog, $backendErrLog)
        Set-Content -LiteralPath $launcher -Value $launcherLines -Encoding ASCII
        Write-Host "   启动隔离测试后端（127.0.0.1:$BackendPort，库 $Database，Redis DB 15）..."
        # ShowWindow=0：通过 WMI 启动时隐藏 cmd 控制台，避免每次 L4/集成测试都弹出黑色终端窗口
        $hiddenStartup = New-CimInstance -ClassName Win32_ProcessStartup -ClientOnly -Property @{ ShowWindow = [uint16]0 }
        $wmi = Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{
            CommandLine               = "cmd.exe /d /c `"$launcher`""
            CurrentDirectory          = $RepoRoot
            ProcessStartupInformation = $hiddenStartup
        }
        if ($wmi.ReturnValue -ne 0 -or -not $wmi.ProcessId) {
            throw "无法通过 WMI 启动隔离测试后端（Win32_Process.Create 返回 $($wmi.ReturnValue)）"
        }
        $launcherPid = [int]$wmi.ProcessId

        $healthy = $false
        $backendPid = 0
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        $lastDetail = '未收到响应'
        while ($sw.Elapsed.TotalSeconds -lt $StartTimeoutSec) {
            $launcherAlive = [bool](Get-Process -Id $launcherPid -ErrorAction SilentlyContinue)
            if (-not $launcherAlive -and $sw.Elapsed.TotalSeconds -gt 2) {
                $lastDetail = "启动进程已退出且服务未就绪"
                break
            }
            try {
                $r = Invoke-WebRequest -Uri "http://127.0.0.1:$BackendPort/api/ops/health" -TimeoutSec 5 -SkipHttpErrorCheck
                $body = $null
                try { $body = $r.Content | ConvertFrom-Json } catch { }
                $status = ''
                if ($body) {
                    if ($body.status) { $status = [string]$body.status }
                    elseif ($body.data -and $body.data.status) { $status = [string]$body.data.status }
                }
                $lastDetail = "HTTP $($r.StatusCode) status=$status"
                # 新库尚未生成数据中台快照时整体健康状态可能是 DEGRADED，但服务已就绪可用；
                # 真正要求 UP 的监控冒烟由后续 L3 步骤在完成数据同步后校验。
                if ($r.StatusCode -eq 200 -and $status -in @('UP', 'DEGRADED')) {
                    $lastDetail = "HTTP 200 status=$status"
                    if ($status -ne 'UP' -and $body -and $body.reason) { Write-Host ("   [提示] 隔离后端健康状态 {0}：{1}" -f $status, $body.reason) }
                    $healthy = $true; break
                }
            }
            catch { $lastDetail = $_.Exception.Message }
            Start-Sleep -Milliseconds 700
        }
        if (-not $healthy) {
            try { Stop-Process -Id $launcherPid -Force -ErrorAction SilentlyContinue } catch { }
            try { Stop-PidByPort -Port $BackendPort -RequirePatterns @('ai-erp-api-test\.jar') -Label '隔离测试后端' } catch { }
            $errTail = ''
            if (Test-Path -LiteralPath $backendErrLog) { $errTail = (Get-Content -LiteralPath $backendErrLog -Tail 25) -join "`n" }
            $outTail = ''
            if (Test-Path -LiteralPath $backendOutLog) { $outTail = (Get-Content -LiteralPath $backendOutLog -Tail 15) -join "`n" }
            throw ("隔离测试后端启动失败（$lastDetail）。`n--- stderr ---`n{0}`n--- stdout ---`n{1}" -f (Protect-LogText $errTail), (Protect-LogText $outTail))
        }
        $backendPid = Get-ListenerPid -Port $BackendPort
        Write-Host "   隔离测试后端已就绪：http://127.0.0.1:$BackendPort/api/ops/health（$lastDetail，PID=$backendPid）"
        @{
            mysqlPid      = $mysqlPid
            backendPid    = $backendPid
            mysqlPort     = $MysqlPort
            backendPort   = $BackendPort
            database      = $Database
            startedAt     = (Get-Date -Format o)
            startedByTest = $true
        } | ConvertTo-Json | Set-Content -LiteralPath $stateFile -Encoding UTF8
    }
    if (-not (Test-Path -LiteralPath $stateFile)) {
        @{ mysqlPid = $mysqlPid; mysqlPort = $MysqlPort; backendPort = $BackendPort; database = $Database; startedAt = (Get-Date -Format o) } | ConvertTo-Json | Set-Content -LiteralPath $stateFile -Encoding UTF8
    }
    else {
        # 复用已运行后端时刷新 state，保留正确 pid
        $state = Get-Content -LiteralPath $stateFile -Raw | ConvertFrom-Json
        $state.mysqlPid = $mysqlPid
        if ($existingBackendPid -gt 0) { $state.backendPid = $existingBackendPid }
        $state | ConvertTo-Json | Set-Content -LiteralPath $stateFile -Encoding UTF8
    }
    Write-Host "隔离测试环境就绪：MySQL 127.0.0.1:$MysqlPort，后端 http://127.0.0.1:$BackendPort，库 $Database"
}

# 独立手动执行时获取集成环境锁；由 run-regression.ps1 调用时传入 -NoLock（runner 已持有同一把锁覆盖完整测试周期）
$lock = $null
try {
    if (-not $NoLock) {
        $lock = Enter-RepoLock -Name 'integration-env' -TimeoutSeconds 3600 -RepoRoot $RepoRoot
    }
    if ($Action -eq 'Stop') {
        Stop-TestEnv
    }
    else {
        Start-TestEnv
    }
}
finally {
    Exit-RepoLock $lock
}
exit 0