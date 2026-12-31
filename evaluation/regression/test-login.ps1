# 测试登录辅助：当后端开启验证码时，通过隔离测试 Redis 读取真实验证码答案完成端到端登录；
# 若响应来自 mock server（captchaEnabled 非 true），保持 code=""/uuid="" 直接登录，兼容 SELF fixture 测试。
# 绝不打印密码/Redis 密码/Token 明文。

function Invoke-RedisCaptchaGet {
    param([string]$Cli, [string]$RedisHost, [int]$RedisPort, [string]$Db, [string]$Uuid, [string]$Password)
    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $Cli
    foreach ($arg in @('--no-auth-warning', '-h', $RedisHost, '-p', [string]$RedisPort, '-n', [string]$Db, 'GET', "captcha_codes:$Uuid")) {
        [void]$psi.ArgumentList.Add($arg)
    }
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.CreateNoWindow = $true
    if ($Password) { $psi.Environment['REDISCLI_AUTH'] = $Password }
    $proc = [System.Diagnostics.Process]::Start($psi)
    try {
        $outTask = $proc.StandardOutput.ReadToEndAsync()
        $errTask = $proc.StandardError.ReadToEndAsync()
        [System.Threading.Tasks.Task]::WaitAll(@($outTask, $errTask), 10000) | Out-Null
        $proc.WaitForExit(5000) | Out-Null
        return @{ Out = $outTask.Result; Err = $errTask.Result }
    } finally {
        if (-not $proc.HasExited) { try { $proc.Kill() } catch {} }
        $proc.Dispose()
    }
}

function Read-TestCaptchaFromRedis {
    param([string]$Uuid)
    $redisHost = if ($env:REDIS_HOST) { $env:REDIS_HOST } else { '127.0.0.1' }
    $redisPort = if ($env:REDIS_PORT) { [int]$env:REDIS_PORT } else { 6379 }
    $db = if ($env:REG_REDIS_DB) { $env:REG_REDIS_DB } elseif ($env:SPRING_DATA_REDIS_DATABASE) { $env:SPRING_DATA_REDIS_DATABASE } else { '15' }
    $cmd = Get-Command redis-cli -ErrorAction SilentlyContinue
    $cli = if ($cmd) { $cmd.Source } elseif (Test-Path -LiteralPath 'C:\00x_app\environment\redis-7.4.11\Redis-7.4.11-Windows-x64-msys2\redis-cli.exe') {
        'C:\00x_app\environment\redis-7.4.11\Redis-7.4.11-Windows-x64-msys2\redis-cli.exe'
    } else { 'redis-cli' }

    $candidatePwds = @()
    if ($env:REDISCLI_AUTH) { $candidatePwds += $env:REDISCLI_AUTH }
    if ($env:REDIS_PASSWORD) { $candidatePwds += $env:REDIS_PASSWORD }
    if ($IsWindows -and $candidatePwds.Count -eq 0) { $candidatePwds += 'changeme' }
    $candidatePwds += $null  # 最后兜底尝试无密码（CI 本机无密码 Redis）

    foreach ($pwd in $candidatePwds) {
        $r = Invoke-RedisCaptchaGet -Cli $cli -RedisHost $redisHost -RedisPort $redisPort -Db $db -Uuid $Uuid -Password $pwd
        $raw = ($r.Out -replace "`r|`n", '').Trim().Trim('"').Trim()
        if ($raw -and $raw -notmatch 'NOAUTH|WRONGPASS|Error') {
            return $raw
        }
    }
    throw "无法从测试 Redis (db=$db) 读取验证码答案（uuid=$Uuid）"
}

function Invoke-TestLogin {
    param(
        [string]$BaseUrl,
        [string]$User,
        [string]$Pass,
        [scriptblock]$InvokeApi
    )
    $code = ''
    $uuid = ''
    try {
        $cap = $null
        if ($InvokeApi) {
            $cap = & $InvokeApi 'Get' '/api/sys-api/captchaImage' $null ''
        } else {
            $cap = Invoke-RestMethod -Uri "$BaseUrl/api/sys-api/captchaImage" -Method Get -TimeoutSec 20
        }
        if ($null -ne $cap -and $cap.captchaEnabled -eq $true -and $cap.uuid) {
            $uuid = [string]$cap.uuid
            $code = Read-TestCaptchaFromRedis -Uuid $uuid
        }
    } catch {
        # mock server 或未提供验证码接口时保持空 code/uuid 走原有 mock 登录分支
        $code = ''
        $uuid = ''
    }

    $body = @{ username = $User; password = $Pass; code = $code; uuid = $uuid }
    if ($InvokeApi) {
        return (& $InvokeApi 'Post' '/api/sys-api/login' $body '')
    }
    $bytes = [System.Text.Encoding]::UTF8.GetBytes(($body | ConvertTo-Json -Compress))
    try {
        return Invoke-RestMethod -Uri "$BaseUrl/api/sys-api/login" -Method Post -ContentType 'application/json; charset=utf-8' -Body $bytes -TimeoutSec 30
    } catch {
        $msg = $_.Exception.Message
        try { if ($_.ErrorDetails -and $_.ErrorDetails.Message) { $msg = $_.ErrorDetails.Message } } catch {}
        return [pscustomobject]@{ code = -1; msg = $msg; token = $null }
    }
}
