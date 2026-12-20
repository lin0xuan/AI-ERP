# 由 docs/regression/bug-registry.json 生成人类可读的历史 Bug 总台账 docs/regression/bug-registry.md
#
# 用法：
#   pwsh -NoProfile -File evaluation/regression/render-registry.ps1          # 重新生成台账
#   pwsh -NoProfile -File evaluation/regression/render-registry.ps1 -Check   # 校验台账是否与 JSON 同步（CI/verify-registry 使用）
param(
    [switch]$Check,
    [string]$RepoRoot = ""
)

$ErrorActionPreference = "Stop"
if (-not $RepoRoot) { $RepoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent }
$registryPath = Join-Path $RepoRoot "docs/regression/bug-registry.json"
$outPath = Join-Path $RepoRoot "docs/regression/bug-registry.md"
$registry = Get-Content -LiteralPath $registryPath -Raw -Encoding UTF8 | ConvertFrom-Json
$bugs = @($registry.bugs)

function Esc([string]$s) { return ($s -replace '\|', '\|' -replace "`r?`n", ' ').Trim() }

function Get-CheckSummary($bug) {
    $counts = [ordered]@{}
    foreach ($c in @($bug.checks)) {
        switch ([string]$c.type) {
            'junit' { $key = ([string]$c.class).Split('.')[-1] + ".java" }
            'script' { $key = Split-Path ([string]$c.script) -Leaf }
            'frontend' { $key = Split-Path ([string]$c.file) -Leaf }
            'eval-case' { $key = "评测题 " + [string]$c.id }
            'hygiene' { $key = "卫生检查 " + [string]$c.id }
            'file-contains' { $key = (Split-Path ([string]$c.file) -Leaf) + " 静态片段" }
            default { $key = [string]$c.type }
        }
        if (-not $counts.Contains($key)) { $counts[$key] = 0 }
        $counts[$key]++
    }
    return (@($counts.Keys | ForEach-Object { if ($counts[$_] -gt 1) { "$_（$($counts[$_])）" } else { $_ } }) -join '；')
}

$lines = [System.Collections.Generic.List[string]]::new()
$lines.Add("# AI ERP 历史 Bug 总台账")
$lines.Add("")
$lines.Add("> 本文件由 ``evaluation/regression/render-registry.ps1`` 根据 ``docs/regression/bug-registry.json`` 自动生成，请勿手工编辑。")
$lines.Add("> 新增/修改 Bug 登记后运行：``pwsh -NoProfile -File evaluation/regression/render-registry.ps1``")
$lines.Add("")

$byLevel = @($bugs | Group-Object level | Sort-Object Name | ForEach-Object { "$($_.Name)=$($_.Count)" })
$totalChecks = 0
foreach ($b in $bugs) { $totalChecks += @($b.checks).Count }
$lines.Add(("> 数据更新：{0} ｜ 共 **{1}** 条（{2}） ｜ 登记断言 **{3}** 条" -f $registry.updated, $bugs.Count, ($byLevel -join '、'), $totalChecks))
$lines.Add("")
$lines.Add("## 分级与触发")
$lines.Add("")
$lines.Add("| 级别 | 名称 | 触发时机 | 测试内容 |")
$lines.Add("|---|---|---|---|")
$lines.Add("| L1 | 快速测试 | 每次修改代码（本地 pre-commit / AI 改完即跑） | Bug 库引用校验、仓库卫生检查、核心逻辑与参数边界（L1 测试类子集 + 前端单测） |")
$lines.Add("| L2 | 回归测试 | 每次提交代码（pre-push / PR） | 全量后端单元/回归测试（含 H2 内存回归）+ 前端单测 + 台账校验 |")
$lines.Add("| L3 | 集成测试 | 每次合并代码 / 需要真实 MySQL 时 | 全链路 E2E 闭环、经营分析 E2E、AI 评测离线层、监控冒烟（+ 可选 MySQL 集成测试） |")
$lines.Add("| L4 | 压力测试 | 每晚或发布前 | 并发压测（100 并发）、订单分页基准（百万行级，可调） |")
$lines.Add("| L5 | AI 评测 | 模型、提示词或工具更新后 | AI 离线评测 + 在线模型评测（-Online） |")
$lines.Add("")
$lines.Add("统一入口：``pwsh -NoProfile -File evaluation/run-all.ps1``（默认 L2 本地全量）；分级：``evaluation/regression/run-regression.ps1 -Level L1..L5``；单条 Bug：``-Bug BUG-001``。")
$lines.Add("")
$lines.Add("## 台账")
$lines.Add("")
$lines.Add("| 编号 | 模块 | 历史踩坑记录 | 触发条件 | 修复提交 | 级别 | 对应测试 / 验证 | 状态 |")
$lines.Add("|---|---|---|---|---|---|---|---|")
foreach ($b in $bugs) {
    $lines.Add(("| {0} | {1} | {2} | {3} | ``{4}`` ({5}) | {6} | {7} | 已覆盖 |" -f `
                (Esc $b.id), (Esc $b.module), (Esc $b.title), (Esc $b.trigger), (Esc $b.fixCommit), (Esc $b.fixedAt), (Esc $b.level), (Esc (Get-CheckSummary $b))))
}
$lines.Add("")
$lines.Add("## 断言明细")
$lines.Add("")
$lines.Add("<details>")
$lines.Add("<summary>展开全部 $($bugs.Count) 条 Bug 的症状、触发条件与自动验证明细</summary>")
$lines.Add("")
foreach ($b in $bugs) {
    $lines.Add("### $($b.id) $($b.title)")
    $lines.Add("- **模块**：$($b.module) ｜ **级别**：$($b.level) ｜ **修复**：``$($b.fixCommit)``（$($b.fixedAt)）")
    $lines.Add("- **症状**：$($b.symptom)")
    $lines.Add("- **触发条件**：$($b.trigger)")
    $lines.Add("- **自动验证**：")
    foreach ($c in @($b.checks)) {
        switch ([string]$c.type) {
            'junit' { $lines.Add("  - [JUnit] ``$($c.class)#$($c.method)``") }
            'script' { $lines.Add("  - [脚本] ``$($c.script)`` → 「$($c.name)」") }
            'frontend' { $lines.Add("  - [前端] ``$($c.file)`` → 「$($c.name)」") }
            'eval-case' { $lines.Add("  - [在线评测题] ``evaluation/ai-eval-set.json`` → $($c.id)") }
            'hygiene' { $lines.Add("  - [卫生检查] ``evaluation/regression/hygiene-check.ps1`` → $($c.id)") }
            'file-contains' { $lines.Add("  - [静态片段] ``$($c.file)`` 包含「$($c.text)」") }
        }
    }
    if ($b.PSObject.Properties.Name -contains 'notes' -and $b.notes) { $lines.Add("- **备注**：$($b.notes)") }
    $lines.Add("")
}
$lines.Add("</details>")
$lines.Add("")

$generated = ($lines -join "`n")

function Normalize([string]$s) { return (($s -replace "`r`n", "`n").Trim()) }

if ($Check) {
    if (-not (Test-Path -LiteralPath $outPath)) {
        Write-Host "未找到 docs/regression/bug-registry.md，请运行 evaluation/regression/render-registry.ps1 生成"
        exit 1
    }
    $current = Get-Content -LiteralPath $outPath -Raw -Encoding UTF8
    if ((Normalize $current) -ne (Normalize $generated)) {
        Write-Host "docs/regression/bug-registry.md 与 docs/regression/bug-registry.json 不一致，请运行 evaluation/regression/render-registry.ps1 重新生成"
        exit 1
    }
    exit 0
}

Set-Content -LiteralPath $outPath -Value $generated -Encoding utf8
Write-Host ("已生成 docs/regression/bug-registry.md（{0} 条 Bug，{1} 条断言）" -f $bugs.Count, $totalChecks)