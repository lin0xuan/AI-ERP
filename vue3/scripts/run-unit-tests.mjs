// 跨 Node 版本（20/22/24）统一的前端单测入口。
// 背景：Node 20 下 `tsx --test tests/*.test.ts` 不会由 tsx 展开通配符，导致找不到测试文件；
// 这里用 Node 自身遍历 tests/ 目录，显式把每个 *.test.ts 传给 Node 测试运行器。
// 同时输出结构化 JUnit XML 报告，供回归运行器逐用例校验 PASS / SKIP / FAIL，避免“日志里出现过测试名就算通过”。
import { readdirSync, existsSync, mkdirSync, rmSync } from 'node:fs'
import { spawnSync } from 'node:child_process'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const projectDir = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const testsDir = join(projectDir, 'tests')
const files = readdirSync(testsDir)
  .filter((name) => name.endsWith('.test.ts'))
  .sort()
  .map((name) => join(testsDir, name))

if (files.length === 0) {
  console.error('未找到任何 tests/*.test.ts 测试文件')
  process.exit(1)
}

const tsxEntry = join(projectDir, 'node_modules', 'tsx')
if (!existsSync(tsxEntry)) {
  console.error(`未找到 tsx 依赖：${tsxEntry}，请先在 vue3 目录执行 npm install`)
  process.exit(1)
}

const reportPath = resolve(process.env.AI_ERP_FRONTEND_JUNIT_REPORT || join(projectDir, 'test-results', 'unit-junit.xml'))
mkdirSync(dirname(reportPath), { recursive: true })
rmSync(reportPath, { force: true })

const result = spawnSync(process.execPath, [
  '--test',
  '--test-reporter=spec',
  '--test-reporter-destination=stdout',
  '--test-reporter=junit',
  `--test-reporter-destination=${reportPath}`,
  '--import',
  'tsx',
  ...files
], {
  cwd: projectDir,
  stdio: 'inherit',
  env: process.env
})

if (result.error) {
  console.error(result.error)
  process.exit(1)
}
if (!existsSync(reportPath)) {
  console.error(`前端测试未生成 JUnit 报告：${reportPath}`)
  process.exit(1)
}
console.log(`JUnit 报告：${reportPath}`)
process.exit(result.status === null ? 1 : result.status)