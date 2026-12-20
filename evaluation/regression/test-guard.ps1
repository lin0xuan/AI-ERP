# 回归/造数脚本的环境隔离护栏（dot-source 使用）
# 目的：日常开发库（127.0.0.1:3306 / qihang-erp / 后端 8088）绝不允许被自动化测试或造数脚本直接连接。
#
# 规则（所有规则始终生效，AI_ERP_ISOLATED_TEST_ENV=1 不能绕过任何一项）：
#   1) 本地 MySQL 永远禁止 3306 端口（日常业务实例）。
#   2) 数据库名必须以 _test/_ci/_e2e/_regression 结尾（本地与 CI 一致）。
#   3) BaseUrl 永远禁止指向 8088 端口（本地日常后端；CI 隔离后端也必须使用非 8088 端口，如 18088）。
#   4) 非本机 MySQL 主机必须显式声明 AI_ERP_ISOLATED_TEST_ENV=1（用于远端一次性 CI/容器实例）。
#   5) 推荐统一入口：evaluation/run-all.ps1 -Level L3/L4/L5 或 evaluation/regression/test-env.ps1。
# 数据库目标与后端目标分别校验，防止“库指向隔离实例、HTTP 却打到日常 8088 后端”。

function Assert-IsolatedTestEnvironment {
    param(
        [string]$ScriptName = '',
        [string]$BaseUrl = '',
        [string]$MysqlHost = '127.0.0.1',
        [int]$MysqlPort = 3306,
        [string]$Database = 'qihang-erp'
    )

    $localHosts = @('127.0.0.1', 'localhost', '::1')
    $isLocalMysql = ($localHosts -contains $MysqlHost) -or [string]::IsNullOrWhiteSpace($MysqlHost)

    if ($isLocalMysql -and $MysqlPort -eq 3306) {
        throw ("[{0}] 已阻止执行：目标 MySQL 为本地 3306 日常业务实例（库 {1}）。请改用 evaluation/run-all.ps1 -Level L3/L4/L5（自动拉起隔离测试环境）或先运行 evaluation/regression/test-env.ps1 -Action Start 并显式传入隔离端口/数据库。" -f $ScriptName, $Database)
    }

    if ([string]::IsNullOrWhiteSpace($Database) -or $Database -notmatch '(?i)_(test|ci|e2e|regression)$') {
        throw ("[{0}] 已阻止执行：数据库名必须以 _test/_ci/_e2e/_regression 结尾（当前：{1}；隔离标志不能绕过该检查）。" -f $ScriptName, $Database)
    }

    if (-not $isLocalMysql -and $env:AI_ERP_ISOLATED_TEST_ENV -ne '1') {
        throw ("[{0}] 已阻止执行：非本机 MySQL 主机（{1}）必须显式设置 AI_ERP_ISOLATED_TEST_ENV=1 才能连接。" -f $ScriptName, $MysqlHost)
    }

    if ($BaseUrl) {
        $u = $null
        try {
            $u = [uri]$BaseUrl
            if ($u.Scheme -notin @('http', 'https') -or -not $u.Host) { throw [System.UriFormatException]::new('missing scheme/host') }
        }
        catch {
            throw ("[{0}] BaseUrl 格式非法：{1}" -f $ScriptName, $BaseUrl)
        }
        if ($u.Port -eq 8088) {
            throw ("[{0}] 已阻止执行：BaseUrl 指向 8088 端口（{1}），可能是本地日常后端。隔离测试后端必须使用独立端口（默认 18088），且隔离标志不能绕过该检查。" -f $ScriptName, $BaseUrl)
        }
    }
}