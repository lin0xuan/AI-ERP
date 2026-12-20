# 校验历史 Bug 总台账（docs/regression/bug-registry.json + 自动生成的 bug-registry.md）：
#   1. 字段完整、编号唯一、级别合法
#   2. fixCommit 在 git 历史里真实存在（或显式标记 working-tree）
#   3. 每条断言的引用真实可定位：JUnit 类#方法 / 脚本 Check 名 / 前端测试名 / 评测用例编号 / 卫生检查项 / 文件片段
#   4. 级别一致性：level=L1 的 Bug 至少有一条在 L1 实际会执行的验证，且其 JUnit 测试类在 levels.json 的 L1 名单内
# 用法：
#   pwsh -NoProfile -File evaluation/regression/verify-registry.ps1
# 退出码：0 通过；1 存在错误。
param(
    [string]$RepoRoot = ""
)

$ErrorActionPreference = "Stop"
if (-not $RepoRoot) { $RepoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent }
$registryPath = Join-Path $RepoRoot "docs/regression/bug-registry.json"
$levelsPath = Join-Path $PSScriptRoot "levels.json"
$registry = Get-Content -LiteralPath $registryPath -Raw -Encoding UTF8 | ConvertFrom-Json
$levels = Get-Content -LiteralPath $levelsPath -Raw -Encoding UTF8 | ConvertFrom-Json
$l1Classes = @($levels.l1JunitClasses)

$errors = [System.Collections.Generic.List[string]]::new()
function Fail([string]$msg) { $script:errors.Add($msg) }

$idPattern = '^BUG-\d{3}$'
$levelSet = @('L1', 'L2', 'L3', 'L4', 'L5')
$seenIds = @{}
$scriptCache = @{}
$fileCache = @{}

function Get-FileText([string]$relPath) {
    if (-not $script:fileCache.ContainsKey($relPath)) {
        $full = Join-Path $RepoRoot $relPath
        $script:fileCache[$relPath] = if (Test-Path -LiteralPath $full -PathType Leaf) { Get-Content -LiteralPath $full -Raw -Encoding UTF8 } else { $null }
    }
    return $script:fileCache[$relPath]
}

function Find-TestClassPath([string]$fqcn) {
    # Maven 标准多模块布局：测试类可位于任意模块的 src/test/java/<包路径>/<类名>.java
    $javaRel = $fqcn.Replace('.', '/') + ".java"
    foreach ($mod in (Get-ChildItem -LiteralPath $RepoRoot -Directory -ErrorAction SilentlyContinue)) {
        $cand = Join-Path $mod.FullName ("src/test/java/" + $javaRel)
        if (Test-Path -LiteralPath $cand -PathType Leaf) { return $cand }
    }
    return $null
}

function Test-JunitMethod([string]$fqcn, [string]$method) {
    $full = Find-TestClassPath $fqcn
    if (-not $full) { return @{ ok = $false; reason = "找不到测试类 $fqcn（已在各模块 src/test/java 下查找）" } }
    $text = Get-Content -LiteralPath $full -Raw -Encoding UTF8
    $idx = 0
    while (($idx = $text.IndexOf("@Test", $idx)) -ge 0) {
        $len = [Math]::Min(300, $text.Length - $idx)
        $chunk = $text.Substring($idx, $len)
        if ($chunk -match ("\bvoid\s+" + [regex]::Escape($method) + "\s*\(")) { return @{ ok = $true; reason = "" } }
        $idx += 5
    }
    return @{ ok = $false; reason = "$fqcn 中未找到 @Test 方法 $method" }
}

function Test-ScriptCheck([string]$relPath, [string]$name) {
    $text = Get-FileText $relPath
    if ($null -eq $text) { return @{ ok = $false; reason = "找不到脚本 $relPath" } }
    foreach ($line in ($text -split "`r?`n")) {
        if ($line -match 'Check' -and $line.Contains($name)) { return @{ ok = $true; reason = "" } }
    }
    return @{ ok = $false; reason = "$relPath 中未找到包含「$name」的 Check 断言" }
}

$evalCaseIds = @()
$evalSetPath = Join-Path $RepoRoot "evaluation/ai-eval-set.json"
if (Test-Path -LiteralPath $evalSetPath) {
    $evalSet = Get-Content -LiteralPath $evalSetPath -Raw -Encoding UTF8 | ConvertFrom-Json
    $evalCaseIds = @($evalSet.cases | ForEach-Object { $_.id })
}

$hygieneText = Get-FileText "evaluation/regression/hygiene-check.ps1"

foreach ($bug in $registry.bugs) {
    $id = [string]$bug.id
    if ($id -notmatch $idPattern) { Fail "编号非法：$id" }
    if ($seenIds.ContainsKey($id)) { Fail "编号重复：$id" } else { $seenIds[$id] = $true }
    foreach ($f in @('module', 'title', 'symptom', 'trigger', 'fixCommit', 'fixedAt', 'level')) {
        if (-not ($bug.PSObject.Properties.Name -contains $f) -or [string]::IsNullOrWhiteSpace([string]$bug.$f)) { Fail "$id 缺少字段 $f" }
    }
    if ($levelSet -notcontains [string]$bug.level) { Fail "$id 级别非法：$($bug.level)" }
    if ([string]$bug.level -eq 'L1') { }
    $fix = [string]$bug.fixCommit
    if ($fix -ne 'working-tree') {
        Push-Location $RepoRoot
        try { git cat-file -e "$fix^{commit}" 2>$null; $ok = ($LASTEXITCODE -eq 0) } finally { Pop-Location }
        if (-not $ok) { Fail "$id 的 fixCommit「$fix」在 git 历史中不存在" }
    }
    $checks = @($bug.checks)
    if ($checks.Count -eq 0) { Fail "$id 没有登记任何自动验证（checks 为空）"; continue }
    $l1Runnable = $false
    foreach ($c in $checks) {
        $type = [string]$c.type
        switch ($type) {
            'junit' {
                $r = Test-JunitMethod ([string]$c.class) ([string]$c.method)
                if (-not $r.ok) { Fail "$id [$type] $($r.reason)" }
                $simple = ([string]$c.class).Split('.')[-1]
                if ($bug.level -eq 'L1' -and $l1Classes -contains $simple -and $r.ok) { $l1Runnable = $true }
            }
            'script' {
                $r = Test-ScriptCheck ([string]$c.script) ([string]$c.name)
                if (-not $r.ok) { Fail "$id [$type] $($r.reason)" }
            }
            'frontend' {
                $text = Get-FileText ([string]$c.file)
                if ($null -eq $text) { Fail "$id [$type] 找不到前端测试文件 $($c.file)" }
                elseif (-not $text.Contains([string]$c.name)) { Fail "$id [$type] $($c.file) 中未找到测试「$($c.name)」" }
                elseif ($bug.level -eq 'L1') { $l1Runnable = $true }
            }
            'eval-case' {
                if ($evalCaseIds -notcontains [string]$c.id) { Fail "$id [$type] ai-eval-set.json 中没有用例 $($c.id)" }
            }
            'hygiene' {
                if ($null -eq $hygieneText -or -not $hygieneText.Contains('"' + [string]$c.id + '"')) { Fail "$id [$type] hygiene-check.ps1 中没有检查项 $($c.id)" }
                elseif ($bug.level -eq 'L1') { $l1Runnable = $true }
            }
            'file-contains' {
                $text = Get-FileText ([string]$c.file)
                if ($null -eq $text) { Fail "$id [$type] 找不到文件 $($c.file)" }
                elseif (-not $text.Contains([string]$c.text)) { Fail "$id [$type] $($c.file) 中未找到片段「$($c.text)」" }
                elseif ($bug.level -eq 'L1') { $l1Runnable = $true }
            }
            default { Fail "$id 不支持的 check 类型：$type" }
        }
    }
    if ($bug.level -eq 'L1' -and -not $l1Runnable) { Fail "$id 级别为 L1，但没有任何会在 L1 执行的验证（JUnit 类不在 L1 名单 / 无前端、卫生或文件检查）" }
    if ($bug.level -eq 'L1') {
        foreach ($c in $checks) {
            if ($c.type -eq 'junit') {
                $simple = ([string]$c.class).Split('.')[-1]
                if ($l1Classes -notcontains $simple) { Fail "$id 的 JUnit 测试类 $simple 不在 levels.json 的 L1 名单中（会导致 L1 跑不到这条回归）" }
            }
        }
    }
}

# 人类可读台账必须与 JSON 同步（防止只改 JSON 不改 docs/regression/bug-registry.md）
$pwshExe = (Get-Process -Id $PID).Path
if (-not $pwshExe) { $pwshExe = "pwsh" }
& $pwshExe -NoProfile -File (Join-Path $PSScriptRoot "render-registry.ps1") -Check *> $null
if ($LASTEXITCODE -ne 0) { Fail "docs/regression/bug-registry.md 与 JSON 台账不一致（或缺失），请运行 evaluation/regression/render-registry.ps1 重新生成" }

# ---------- 汇总 ----------
$allBugs = @($registry.bugs)
$byLevel = $allBugs | Group-Object level | Sort-Object Name | ForEach-Object { "$($_.Name)=$($_.Count)" }
$checkCount = 0; $checkByType = @{}
foreach ($b in $allBugs) {
    foreach ($c in @($b.checks)) {
        $checkCount++
        $t = [string]$c.type
        if (-not $checkByType.ContainsKey($t)) { $checkByType[$t] = 0 }
        $checkByType[$t]++
    }
}

# 统计后端测试方法总数与 Bug 库引用覆盖率（信息项，不阻断）
$totalTests = 0
foreach ($mod in (Get-ChildItem -LiteralPath $RepoRoot -Directory -ErrorAction SilentlyContinue)) {
    $testRoot = Join-Path $mod.FullName "src/test/java"
    if (-not (Test-Path -LiteralPath $testRoot)) { continue }
    Get-ChildItem -LiteralPath $testRoot -Recurse -Filter *.java -ErrorAction SilentlyContinue | ForEach-Object {
        $t = Get-Content -LiteralPath $_.FullName -Raw -Encoding UTF8
        $totalTests += ([regex]::Matches($t, '@Test\b')).Count
    }
}
$referenced = @{}
foreach ($b in $allBugs) { foreach ($c in @($b.checks)) { if ($c.type -eq 'junit') { $referenced["$($c.class)#$($c.method)"] = $true } } }
$refCount = $referenced.Count

Write-Host ("历史 Bug 库：{0} 条（{1}）" -f $allBugs.Count, ($byLevel -join '  '))
Write-Host ("登记断言：{0} 条（{1}）" -f $checkCount, (($checkByType.GetEnumerator() | Sort-Object Name | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join '  '))
Write-Host ("后端 @Test 方法 {0} 个，被 Bug 库直接引用 {1} 个（{2:P0}）" -f $totalTests, $refCount, $(if ($totalTests -gt 0) { $refCount / $totalTests } else { 0 }))

if ($errors.Count -gt 0) {
    Write-Host ""
    Write-Host ("校验失败：{0} 个问题" -f $errors.Count)
    $errors | ForEach-Object { Write-Host "  - $_" }
    exit 1
}
Write-Host "Bug 库校验通过：所有引用均可定位，级别与 L1 测试名单一致。"
exit 0