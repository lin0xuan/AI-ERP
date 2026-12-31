import test from 'node:test'
import assert from 'node:assert/strict'
import { existsSync, readFileSync, readdirSync } from 'node:fs'
import { join, resolve, relative } from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { createRouter, createMemoryHistory } from 'vue-router'

// vue3 目录作为运行工作目录（scripts/run-unit-tests.mjs 固定 cwd = vue3）
const vue3Dir = process.cwd()
const repoRoot = resolve(vue3Dir, '..')
const srcDir = join(vue3Dir, 'src')

function readSrc(rel: string): string {
  return readFileSync(join(srcDir, rel), 'utf8')
}

function readRepo(rel: string): string {
  return readFileSync(join(repoRoot, rel), 'utf8')
}

function walkFiles(dir: string, exts: string[]): string[] {
  const out: string[] = []
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = join(dir, entry.name)
    if (entry.isDirectory()) out.push(...walkFiles(full, exts))
    else if (exts.some((ext) => entry.name.endsWith(ext))) out.push(full)
  }
  return out
}

async function importSrcTs(relWithoutExt: string): Promise<any> {
  const url = pathToFileURL(join(srcDir, relWithoutExt + '.ts')).href
  return import(url)
}

async function loadVueRouter(): Promise<typeof import('vue-router')> {
  const entry = join(vue3Dir, 'node_modules', 'vue-router', 'dist', 'vue-router.mjs')
  return import(pathToFileURL(entry).href)
}

// ---------------- 菜单 SQL 解析（用于构建与后端一致的真实 M/C 菜单路由树） ----------------

interface MenuRow {
  menuId: number
  menuName: string
  parentId: number
  orderNum: number
  path: string
  component: string
  isFrame: string
  menuType: string
  visible: string
  status: string
}

const DUMP_COLS = [
  'menu_id', 'menu_name', 'parent_id', 'order_num', 'path', 'component', 'query',
  'is_frame', 'is_cache', 'menu_type', 'visible', 'status', 'perms', 'icon',
  'create_by', 'create_time', 'update_by', 'update_time', 'remark',
]

const MENU_MIGRATIONS = [
  'docs/migrations/20261121_data_center_menu.sql',
  'docs/migrations/20261121_operations_menu.sql',
  'docs/migrations/20261215_system_config_menu.sql',
  'docs/migrations/20261221_insight_menu.sql',
]

function splitSqlValues(tuple: string): Array<string | null> {
  const s = tuple.trim()
  const body = s.slice(1, -1)
  const out: Array<string | null> = []
  let cur = ''
  let inQuote = false
  for (let i = 0; i < body.length; i++) {
    const c = body[i]
    if (inQuote) {
      if (c === '\\' && i + 1 < body.length) cur += body[++i]
      else if (c === "'") {
        if (i + 1 < body.length && body[i + 1] === "'") { cur += "'"; i++ }
        else inQuote = false
      } else cur += c
    } else {
      if (c === "'") inQuote = true
      else if (c === ',') { out.push(finishVal(cur)); cur = '' }
      else cur += c
    }
  }
  out.push(finishVal(cur))
  return out
}

function finishVal(raw: string): string | null {
  const t = raw.trim()
  if (t === '') return ''
  if (/^NULL$/i.test(t)) return null
  if (/^NOW\(\)$/i.test(t)) return '2026-12-31 00:00:00'
  return t
}

function loadRealMenuRows(): MenuRow[] {
  const rows: Array<Record<string, string | null>> = []
  const dump = readRepo('docs/qihang-erp.sql')
  const dm = /^INSERT INTO `sys_menu` VALUES\s*(\(.*\));\s*$/gm
  let match: RegExpExecArray | null
  let maxId = 0
  while ((match = dm.exec(dump)) !== null) {
    const vals = splitSqlValues(match[1])
    const row: Record<string, string | null> = {}
    DUMP_COLS.forEach((col, i) => { row[col] = vals[i] ?? null })
    maxId = Math.max(maxId, Number(row.menu_id))
    rows.push(row)
  }

  const vars: Record<string, string> = {}
  for (const rel of MENU_MIGRATIONS) {
    const rawSql = readRepo(rel)
    const cleaned = rawSql.split(/\r?\n/).filter((line) => !line.trimStart().startsWith('--')).join('\n')
    for (const rawStmt of cleaned.split(';')) {
      const stmt = rawStmt.trim()
      if (!stmt) continue
      const setMatch = /^SET\s+@(\w+)\s*=\s*([\s\S]*)$/i.exec(stmt)
      const insMatch = /^INSERT\s+INTO\s+`?sys_menu`?\s*\(([^)]*)\)\s*SELECT\s+([\s\S]*?)\s+WHERE\s+NOT\s+EXISTS\s*\(([\s\S]*)\)\s*$/i.exec(stmt)
      if (setMatch) {
        const varName = setMatch[1]
        let expr = setMatch[2].trim()
        let fallback: string | null = null
        if (expr.toUpperCase().startsWith('COALESCE(')) {
          const body = expr.slice(expr.indexOf('(') + 1, expr.lastIndexOf(')'))
          const commaIdx = body.lastIndexOf(',')
          fallback = body.slice(commaIdx + 1).trim()
          expr = body.slice(0, commaIdx)
        }
        const cond = extractCond(expr)
        const found = findMenuId(rows, cond) ?? fallback
        assert.ok(found, `SET @${varName} 应解析出父菜单 ID，条件：${cond}`)
        vars[varName] = found!
      } else if (insMatch) {
        const cols = insMatch[1].split(',').map((s) => s.trim())
        const vals = splitSqlValues('(' + insMatch[2] + ')')
        assert.equal(cols.length, vals.length, '迁移 INSERT 列数与值数一致')
        const row: Record<string, string | null> = {}
        cols.forEach((col, i) => {
          let v = vals[i]
          if (v && v.startsWith('@')) v = vars[v.slice(1)] ?? null
          row[col] = v
        })
        const cond = extractNotExistsCond(insMatch[3])
        if (findMenuId(rows, cond) !== null) continue
        row.menu_id = String(++maxId)
        rows.push(row)
      }
    }
  }

  const out: MenuRow[] = []
  for (const r of rows) {
    if (r.menu_type !== 'M' && r.menu_type !== 'C') continue
    if (r.status != null && r.status !== '0') continue
    out.push({
      menuId: Number(r.menu_id),
      menuName: r.menu_name || '',
      parentId: Number(r.parent_id),
      orderNum: Number(r.order_num || 0),
      path: r.path || '',
      component: r.component || '',
      isFrame: r.is_frame || '1',
      menuType: r.menu_type,
      visible: r.visible || '0',
      status: r.status || '0',
    })
  }
  return out.sort((a, b) => a.parentId - b.parentId || a.orderNum - b.orderNum || a.menuId - b.menuId)
}

function extractCond(selectSql: string): string {
  let s = selectSql.trim()
  if (s.endsWith(')')) s = s.slice(0, -1).trim()
  const w = s.toLowerCase().indexOf('where')
  assert.ok(w >= 0, 'SELECT 包含 WHERE')
  let after = s.slice(w + 5).trim()
  const ob = after.toLowerCase().indexOf('order by')
  if (ob >= 0) after = after.slice(0, ob).trim()
  return after
}

function extractNotExistsCond(inner: string): string {
  const m = /^\s*SELECT\s+1\s+FROM\s+sys_menu\s+WHERE\s+([\s\S]*?)\s*$/i.exec(inner)
  assert.ok(m, `WHERE NOT EXISTS 内容可解析：${inner}`)
  return m![1]
}

function findMenuId(rows: Array<Record<string, string | null>>, cond: string): string | null {
  for (const r of rows) {
    const parts = cond.split(/\s+AND\s+/i)
    const ok = parts.every((p) => {
      const m = /^\s*([a-zA-Z_]+)\s*=\s*(?:'((?:[^'\\]|\\.)*)'|(\d+))\s*$/.exec(p)
      assert.ok(m, `支持的条件片段：${p}`)
      const expected = m![2] != null ? m![2] : m![3]
      return String(r[m![1]] ?? '') === expected
    })
    if (ok) return String(r.menu_id)
  }
  return null
}

/** 与后端 SysMenuServiceImpl.getRouterPath/getComponent 对齐构造 RouterVo 原始输入 */
function buildBackendLikeRouters(flat: MenuRow[]): any[] {
  const byParent = new Map<number, MenuRow[]>()
  const idSet = new Set(flat.map((m) => m.menuId))
  for (const m of flat) {
    if (!byParent.has(m.parentId)) byParent.set(m.parentId, [])
    byParent.get(m.parentId)!.push(m)
  }
  const isMenuFrame = (m: MenuRow) => m.parentId === 0 && m.menuType === 'C' && m.isFrame === '1'
  const isInnerLink = (m: MenuRow) => m.isFrame === '1' && /^https?:\/\//.test(m.path)
  const toRouterVo = (m: MenuRow): any => {
    const cMenus = byParent.get(m.menuId) || []
    let routerPath = m.path
    if (m.parentId !== 0 && isInnerLink(m)) {
      routerPath = m.path.replace(/https?:\/\/|www\.|\./g, (t) => (t === '.' ? '/' : ''))
    }
    if (m.parentId === 0 && m.menuType === 'M' && m.isFrame === '1') routerPath = '/' + m.path
    else if (isMenuFrame(m)) routerPath = '/'

    let component = 'Layout'
    if (m.component && !isMenuFrame(m)) component = m.component
    else if (!m.component && m.parentId !== 0 && isInnerLink(m)) component = 'InnerLink'
    else if (!m.component && m.parentId !== 0 && m.menuType === 'M') component = 'ParentView'

    const vo: any = {
      hidden: m.visible === '1',
      path: routerPath,
      component,
      meta: { title: m.menuName },
    }
    if (cMenus.length && m.menuType === 'M') {
      vo.redirect = 'noRedirect'
      vo.children = cMenus.map(toRouterVo)
    } else if (isMenuFrame(m)) {
      vo.component = 'Layout'
      vo.meta = null
      vo.children = [{
        path: m.path,
        component: m.component,
        meta: { title: m.menuName },
      }]
    }
    return vo
  }
  const roots = flat.filter((m) => m.parentId === 0 || !idSet.has(m.parentId))
  return roots.map(toRouterVo)
}

function cleanPath(p: string): string {
  let s = p
  while (s.includes('//')) s = s.replace('//', '/')
  while (s.length > 1 && s.endsWith('/')) s = s.slice(0, -1)
  return s
}

function isCatchAllOnly(matched: any[]): boolean {
  return matched.length === 0 || matched.every((r) => r.path === '/:pathMatch(.*)*')
}

// 静态与动态跳转候选目标提取
function splitTopLevelPlus(expr: string): string[] {
  const parts: string[] = []
  let cur = ''
  let depth = 0
  let quote: string | null = null
  for (let i = 0; i < expr.length; i++) {
    const c = expr[i]
    if (quote) {
      cur += c
      if (c === '\\') { cur += expr[++i] ?? ''; continue }
      if (c === quote) quote = null
      continue
    }
    if (c === "'" || c === '"' || c === '`') { quote = c; cur += c; continue }
    if (c === '(' || c === '[' || c === '{') depth++
    if (c === ')' || c === ']' || c === '}') depth--
    if (c === '+' && depth === 0) { parts.push(cur.trim()); cur = '' }
    else cur += c
  }
  if (cur.trim()) parts.push(cur.trim())
  return parts
}

function evalRouteExpr(expr: string): string | null {
  const s = expr.trim()
  if (!s) return null
  if (s.startsWith('{')) {
    // 对象参数：只提取字面量 path（相对 query 合并场景无 path 时返回 null）
    const m = /(?:^|[{,\s])path\s*:\s*('([^']*)'|"([^"]*)"|`([^`]*)`)/.exec(s)
    if (!m) return null
    const raw = (m[2] ?? m[3] ?? m[4] ?? '')
    return cleanPathKeepQuery(raw.replace(/\$\{[^}]*\}/g, '1'))
  }
  const parts = splitTopLevelPlus(s)
  let result = ''
  for (const part of parts) {
    const p = part.trim()
    if ((p.startsWith("'") && p.endsWith("'")) || (p.startsWith('"') && p.endsWith('"'))) {
      result += p.slice(1, -1)
    } else if (p.startsWith('`') && p.endsWith('`')) {
      result += p.slice(1, -1).replace(/\$\{[^}]*\}/g, '1')
    } else if (/^(?:route\.)?path$/.test(p)) {
      result += '/index'
    } else if (/^[A-Za-z_$][\w$.]*!*$/.test(p) || (p.startsWith('(') && p.endsWith(')') && !p.includes(' as '))) {
      // 参数表达式：数值参数用 1 可满足 \d+，若位于 query 值中也同样安全
      result += '1'
    } else {
      return null
    }
  }
  if (!result.startsWith('/')) return null
  return cleanPathKeepQuery(result)
}

function cleanPathKeepQuery(u: string): string {
  const qIdx = u.search(/[?#]/)
  const pathname = qIdx >= 0 ? u.slice(0, qIdx) : u
  const suffix = qIdx >= 0 ? u.slice(qIdx) : ''
  return cleanPath(pathname) + suffix
}

// ---------------- 测试用例 ----------------

test('路由门禁：dynamicRoutes 包含用户角色、角色用户（含选择用户）、字典数据权限路由并由 router 导出', async () => {
  const mod = await importSrcTs('router/dynamicRoutes')
  const list = mod.dynamicRoutes
  assert.ok(Array.isArray(list) && list.length >= 3, 'dynamicRoutes 必须是包含至少 3 组的路由数组')
  const byPath = new Map(list.map((r: any) => [r.path, r]))
  assert.ok(byPath.get('/system/user-auth')?.permissions?.includes('system:user:edit'))
  assert.ok(byPath.get('/system/role-auth')?.permissions?.includes('system:role:edit'))
  assert.ok(byPath.get('/system/dict-data')?.permissions?.includes('system:dict:list'))
  const roleAuthPaths = (byPath.get('/system/role-auth')?.children || []).map((c: any) => c.path)
  assert.ok(roleAuthPaths.some((p: string) => p === 'user/:roleId(\\d+)'), '应含 user/:roleId(\\d+) 子路由')
  assert.ok(roleAuthPaths.some((p: string) => p.includes('/select')), '选择用户路由必须作为显式子路由注册，杜绝 /select 404')

  const routerIdx = readSrc('router/index.ts')
  assert.ok(/export\s+\{[^}]*dynamicRoutes/.test(routerIdx) || /dynamicRoutes/.test(routerIdx), 'router/index.ts 必须导出或引用 dynamicRoutes')
})

test('路由门禁：normalizeMenuRoutes 对同名末段菜单生成唯一名称且与注册顺序无关（H-02）', async () => {
  const helpers = await importSrcTs('router/routeHelpers')
  const norm = helpers.normalizeMenuRoutes
  assert.equal(typeof norm, 'function')

  const buildInput = () => [
    { path: '/ai', component: 'Layout', name: 'Ai', meta: { title: 'AI' }, children: [{ path: 'config', component: 'ai/config', name: 'Config' }] },
    { path: 'system', component: 'Layout', name: 'System', meta: { title: '系统' }, children: [{ path: 'config', component: 'system/config/index', name: 'Config' }] },
    { path: '/operations', component: 'Layout', name: 'Ops', meta: { title: '业务' }, children: [{ path: 'overview', component: 'operations/index', name: 'Overview' }] },
    { path: '/data-center', component: 'Layout', name: 'Dc', meta: { title: '数据' }, children: [{ path: 'overview', component: 'data-center/index', name: 'Overview' }] },
  ]

  const collectLeaf = (nodes: any[], parent = '', out: Record<string, string> = {}) => {
    for (const n of nodes) {
      const full = cleanPath(n.path.startsWith('/') ? n.path : parent + '/' + n.path)
      if (n.children?.length) collectLeaf(n.children, full, out)
      else out[full] = n.name
    }
    return out
  }

  const fwd = norm(buildInput(), '', (v: string) => ({ name: v }), new Set<string>())
  const rev = norm([...buildInput()].reverse(), '', (v: string) => ({ name: v }), new Set<string>())
  const mFwd = collectLeaf(fwd)
  const mRev = collectLeaf(rev)

  assert.deepEqual(mFwd, mRev, '正反菜单顺序生成的路由 name 必须完全一致（后端返回顺序不得影响命名）')
  assert.equal(mFwd['/ai/config'], 'AiConfig')
  assert.equal(mFwd['/system/config'], 'SystemConfig')
  assert.equal(mFwd['/operations/overview'], 'OperationsOverview')
  assert.equal(mFwd['/data-center/overview'], 'DataCenterOverview')
  assert.equal(new Set(Object.values(mFwd)).size, Object.values(mFwd).length)

  // 验证真 vue-router addRoute 不会互相顶掉
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/', component: { name: 'Root' }, children: fwd }, { path: '/:pathMatch(.*)*', redirect: '/404' }],
  })
  for (const url of ['/ai/config', '/system/config', '/operations/overview', '/data-center/overview']) {
    assert.ok(!isCatchAllOnly(router.resolve(url).matched), `${url} 不应落入 catch-all 404`)
  }
})

test('路由门禁：真实菜单树 + 权限过滤 dynamicRoutes 在 vue-router 中零重名且关键 URL 与隐藏参数路由全部可达', async () => {
  const helpers = await importSrcTs('router/routeHelpers')
  const { dynamicRoutes } = await importSrcTs('router/dynamicRoutes')
  const { createRouter, createMemoryHistory } = await loadVueRouter()

  const menuRows = loadRealMenuRows()
  assert.ok(menuRows.length >= 70, `应加载出真实 M/C 菜单，实际 ${menuRows.length}`)

  const usedNames = new Set<string>()
  const backendRouters = buildBackendLikeRouters(menuRows)
  // 模拟后端返回树（给老版可能重名的 name 也不应影响前端防御）
  const stamp = (nodes: any[]) => nodes.forEach((n) => { n.name = 'Config'; if (n.children) stamp(n.children) })
  // 不给输入污染 name，直接测试真实 RouterVo 结构 + 前端防御双保险
  const menuRoutes = helpers.normalizeMenuRoutes(backendRouters, '', (view: string) => ({ name: view }), usedNames)
  const adminDynamic = helpers.ensureUniqueRouteNames(helpers.filterDynamicRoutesByPermission(dynamicRoutes, ['*:*:*']), usedNames)

  const constantShell = [
    { path: '/login', name: 'Login', component: { name: 'Login' } },
    { path: '/401', name: 'Page401', component: { name: '401' } },
    { path: '/404', name: 'Page404', component: { name: '404' } },
    { path: '/', name: 'Index', component: { name: 'Layout' }, children: [
      { path: 'index', name: 'Dashboard', component: { name: 'Dash' } },
      { path: 'user/profile', name: 'Profile', component: { name: 'Profile' } },
    ] },
    { path: '/redirect', component: { name: 'RedirectLayout' }, children: [{ path: '/redirect/:path(.*)', name: 'RedirectItem', component: { name: 'Redirect' } }] },
  ]
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [...constantShell, ...menuRoutes, ...adminDynamic, { path: '/:pathMatch(.*)*', name: 'CatchAllRoute', redirect: '/404' }],
  })

  const allNamed = router.getRoutes().map((r) => String(r.name)).filter(Boolean)
  assert.equal(new Set(allNamed).size, allNamed.length, 'vue-router 实际注册的全部路由 name 必须唯一')

  for (const url of [
    '/ai/config', '/system/config', '/operations/overview', '/data-center/overview',
    '/sale/shop_order_create', '/channel/shop_list', '/goods/create2', '/purchase/purchase_stock_in_list',
    '/system/user-auth/role/101', '/system/role-auth/user/202', '/system/role-auth/user/202/select',
    '/system/dict-data/index/303',
  ]) {
    const resolved = router.resolve(url)
    assert.ok(!isCatchAllOnly(resolved.matched), `${url} 不应落入 catch-all（实际 matched=${resolved.matched.map((m) => m.path).join(',')}）`)
  }

  // 权限过滤：仅 system:user:edit 的用户不应注册角色分配或字典数据路由
  const limitedDynamic = helpers.filterDynamicRoutesByPermission(dynamicRoutes, ['system:user:edit'])
  const limitedPaths = limitedDynamic.map((r: any) => r.path)
  assert.ok(limitedPaths.includes('/system/user-auth'))
  assert.ok(!limitedPaths.includes('/system/role-auth'))
  assert.ok(!limitedPaths.includes('/system/dict-data'))
  assert.deepEqual(helpers.filterDynamicRoutesByPermission(dynamicRoutes, []), [])
  assert.equal(helpers.filterDynamicRoutesByPermission(dynamicRoutes, ['*:*:*']).length, dynamicRoutes.length)
  void stamp
})

test('路由门禁：全仓源码中的 router.push / router.replace / router-link 字面量目标均不落入 404（L-02 / MH-02 / MH-05）', async () => {
  const helpers = await importSrcTs('router/routeHelpers')
  const { dynamicRoutes } = await importSrcTs('router/dynamicRoutes')
  const { createRouter, createMemoryHistory } = await loadVueRouter()

  const menuRows = loadRealMenuRows()
  const usedNames = new Set<string>()
  const menuRoutes = helpers.normalizeMenuRoutes(buildBackendLikeRouters(menuRows), '', (view: string) => ({ name: view }), usedNames)
  const adminDynamic = helpers.ensureUniqueRouteNames(helpers.filterDynamicRoutesByPermission(dynamicRoutes, ['*:*:*']), usedNames)
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/login', component: { name: 'L' } },
      { path: '/401', component: { name: 'A' } },
      { path: '/404', component: { name: 'B' } },
      { path: '/', component: { name: 'L0' }, children: [{ path: 'index', name: 'Dashboard', component: { name: 'D' } }, { path: 'user/profile', name: 'Profile', component: { name: 'P' } }] },
      { path: '/redirect', component: { name: 'RL' }, children: [{ path: '/redirect/:path(.*)', component: { name: 'R' } }] },
      ...menuRoutes,
      ...adminDynamic,
      { path: '/:pathMatch(.*)*', name: 'CatchAllRoute', redirect: '/404' },
    ],
  })

  const files = walkFiles(srcDir, ['.vue', '.ts'])
  const failures: string[] = []
  let checkedCount = 0
  const checkExpr = (file: string, lineNo: number, expr: string) => {
    const url = evalRouteExpr(expr)
    if (!url) return
    // 过滤包含未闭合引号或明显非路径片段的候选
    if (url.includes('undefined')) return
    checkedCount++
    const resolved = router.resolve(url)
    if (isCatchAllOnly(resolved.matched)) {
      failures.push(`${relative(repoRoot, file)}:${lineNo} -> ${url}（expr: ${expr.trim().slice(0, 80)}）`)
    }
  }

  for (const f of files) {
    const text = readFileSync(f, 'utf8')
    const lines = text.split(/\r?\n/)
    lines.forEach((line, idx) => {
      // router.push(...) / router.replace(...) 平衡括号提取第一参数
      const re = /\brouter\.(?:push|replace)\s*\(/g
      let m: RegExpExecArray | null
      while ((m = re.exec(line)) !== null) {
        const start = m.index + m[0].length
        const rest = line.slice(start)
        let depth = 1
        let quote: string | null = null
        let end = -1
        for (let i = 0; i < rest.length; i++) {
          const ch = rest[i]
          if (quote) {
            if (ch === '\\') { i++; continue }
            if (ch === quote) quote = null
            continue
          }
          if (ch === "'" || ch === '"' || ch === '`') { quote = ch; continue }
          if (ch === '(') depth++
          if (ch === ')') { depth--; if (depth === 0) { end = i; break } }
        }
        const argRegion = end >= 0 ? rest.slice(0, end) : rest
        // 取第一个顶层逗号之前的部分
        const firstArg = splitTopLevelPlus(argRegion).join('+').split(',')[0]
        checkExpr(f, idx + 1, firstArg)
      }
    })
    // <router-link ... :to="expr"> 或 to="/path"
    const linkRe = /<router-link\b[^>]*>/g
    for (const lm of text.matchAll(linkRe)) {
      const tag = lm[0]
      const lineNo = text.slice(0, lm.index ?? 0).split('\n').length
      const dynTo = /:to\s*=\s*"([^"]*)"/.exec(tag)
      const staTo = /(?<![:\w-])to\s*=\s*"([^"]*)"/.exec(tag)
      if (dynTo) checkExpr(f, lineNo, dynTo[1])
      else if (staTo) checkExpr(f, lineNo, `'${staTo[1]}'`)
    }
  }

  assert.ok(checkedCount >= 25, `应提取并检查足够多的跳转候选（实际 ${checkedCount}）`)
  assert.deepEqual(failures, [], '发现落入 404 catch-all 的死链：\n' + failures.join('\n'))
})

test('用户分配角色入口门禁：handleAuthRole 不再保留 TODO 且跳转到 user-auth/role 路由', () => {
  const src = readSrc('views/system/user/index.vue')
  assert.ok(!src.includes('TODO: navigate to auth role page'), 'TODO 占位必须移除')
  const m = /function\s+handleAuthRole\s*\([^)]*\)\s*\{([\s\S]*?)\n\}/.exec(src)
  assert.ok(m, '必须存在 handleAuthRole 函数')
  assert.ok(/router\.push\(\s*['"]\/system\/user-auth\/role\/['"]\s*\+\s*userId\s*\)/.test(m![1]), 'handleAuthRole 应跳转 /system/user-auth/role/<userId>')
})

test('日期格式门禁：value-format 严禁小写 yyyy 或 dd（dayjs token 规范）', () => {
  const files = walkFiles(srcDir, ['.vue', '.ts'])
  const bad: string[] = []
  let totalFormats = 0
  for (const f of files) {
    const text = readFileSync(f, 'utf8')
    for (const m of text.matchAll(/value-format\s*=\s*"([^"]+)"/g)) {
      totalFormats++
      if (/yy|dd/.test(m[1])) bad.push(`${relative(repoRoot, f)}: value-format="${m[1]}"`)
    }
  }
  assert.ok(totalFormats >= 15, `应真实扫描到页面 value-format 属性（实际 ${totalFormats}）`)
  assert.deepEqual(bad, [], '以下 value-format 仍含小写 yyyy/dd：\n' + bad.join('\n'))
})

test('时间筛选门禁：参数配置传顶层 beginTime/endTime，字典与角色 SQL 去掉列上 date_format 函数', () => {
  const cfg = readSrc('views/system/config/index.vue')
  assert.ok(!/listConfig\(\s*addDateRange\(/.test(cfg), 'config/index.vue 不得再用 addDateRange 嵌套 params 传给 listConfig')
  assert.ok(/beginTime\s*:/.test(cfg) && /endTime\s*:/.test(cfg), 'config 列表查询须显式携带顶层 beginTime / endTime')

  const dictXml = readRepo('mapper/src/main/resources/mapper/sys/SysDictTypeMapper.xml')
  const roleXml = readRepo('mapper/src/main/resources/mapper/sys/SysRoleMapper.xml')
  for (const [name, xml, col] of [
    ['SysDictTypeMapper.xml', dictXml, 'create_time'],
    ['SysRoleMapper.xml', roleXml, 'r.create_time'],
  ] as const) {
    assert.ok(!xml.includes(`date_format(${col},'%y%m%d')`), `${name} 不得继续在 ${col} 上套 date_format('%y%m%d')`)
    assert.ok(xml.includes(`concat(#{params.beginTime}, ' 00:00:00')`), `${name} 开始时间应走可走索引的范围比较`)
    assert.ok(xml.includes(`concat(#{params.endTime}, ' 23:59:59')`), `${name} 结束时间应覆盖至 23:59:59`)
  }
})

test('店铺跳转与过期门禁：手动添加跳 /sale/shop_order_create，1401 在拦截器收口且去重弹窗跳 /channel/shop_list', async () => {
  const orderPage = readSrc('views/shop/order/index.vue')
  const goodsPage = readSrc('views/shop/goods/goods_list.vue')
  const refundPage = readSrc('views/shop/refund/index.vue')
  const requestSrc = readSrc('utils/request.ts')

  assert.ok(!orderPage.includes('/shop/shop_order_create'), '手动添加不得跳错误的 /shop/shop_order_create')
  assert.ok(orderPage.includes('/sale/shop_order_create'), '手动添加必须跳真实菜单路径 /sale/shop_order_create')

  assert.ok(requestSrc.includes('1401'), 'request.ts 拦截器必须识别业务码 1401 并统一引导重新授权')
  assert.ok(requestSrc.includes('/channel/shop_list'), 'request.ts 的 1401 跳转目标必须为真实菜单 URL /channel/shop_list')

  for (const [name, src] of [['order/index.vue', orderPage], ['goods/goods_list.vue', goodsPage]] as const) {
    assert.ok(!src.includes('res.code === 1401'), `${name} 中不可达的 1401 死分支必须删除（已由 request.ts 统一处理）`)
    assert.ok(!src.includes("'/shop/list'"), `${name} 中不得残留 /shop/list 死链`)
  }
  for (const [name, src] of [['order/index.vue', orderPage], ['goods/goods_list.vue', goodsPage], ['refund/index.vue', refundPage]] as const) {
    assert.ok(!src.includes('JSON.stringify(res)'), `${name} 不得把整段响应 JSON 直接弹给用户`)
  }

  // 行为级验证：并发 1401 只弹一次确认框，确认后异步跳转完成才释放锁；取消不抛异常且可再次触发
  const httpErrorMod = await importSrcTs('utils/httpError')
  assert.equal(typeof httpErrorMod.createShopReauthGuard, 'function', 'httpError.ts 必须导出 createShopReauthGuard')
  const guard = httpErrorMod.createShopReauthGuard()
  let dialogCalls = 0
  let confirmCalls = 0
  let releaseConfirm!: () => void
  const blockingDialog = () => new Promise((r) => { dialogCalls++; releaseConfirm = r as () => void })
  const p1 = guard.run(blockingDialog, async () => { confirmCalls++ })
  const p2 = guard.run(blockingDialog, async () => { confirmCalls++ })
  assert.equal(guard.isOpen(), true)
  assert.equal(await p2, false, '锁占用期间第二次调用立即返回 false，不重复弹窗')
  releaseConfirm()
  assert.equal(await p1, true)
  assert.equal(dialogCalls, 1)
  assert.equal(confirmCalls, 1)
  assert.equal(guard.isOpen(), false)

  const pCancel = guard.run(() => Promise.reject('cancel'), async () => { confirmCalls++ })
  assert.equal(await pCancel, false, '用户取消不得向外抛拒绝')
  assert.equal(guard.isOpen(), false, '取消后锁复位，后续 1401 可再次弹出')
  assert.equal(confirmCalls, 1, '取消时不执行跳转回调')
})

test('孤儿页与死链门禁：假入库页和 product_lib 孤儿目录已清理，正式页面完整且返回列表死链已修复', () => {
  assert.ok(!existsSync(join(srcDir, 'views/purchase/order/stock_in.vue')), '孤儿假入库页 purchase/order/stock_in.vue 必须删除')
  assert.ok(!existsSync(join(srcDir, 'views/goods/product_lib/goods_list.vue')), '孤儿 product_lib/goods_list.vue 必须删除')
  assert.ok(!existsSync(join(srcDir, 'views/goods/product_lib/index.vue')), '孤儿 product_lib/index.vue 必须删除')

  for (const keep of [
    'views/wms/stockIn/stock_in.vue', 'views/wms/stockIn/index.vue',
    'views/goods/goods_list.vue', 'views/goods/create_new.vue', 'views/goods/index.vue', 'views/goods/spec/index.vue',
  ]) {
    assert.ok(existsSync(join(srcDir, keep)), `正式在用页面不得误删：${keep}`)
  }

  const entryPage = readSrc('views/purchase/ship/create_stock_in_entry.vue')
  assert.ok(!entryPage.includes("'/purchase/purchase_ship_list'"), '返回列表不得再跳不存在的 /purchase/purchase_ship_list')
  assert.ok(entryPage.includes("'/purchase/purchase_stock_in_list'"), '返回列表须跳菜单 2121 的 /purchase/purchase_stock_in_list')
})

test('本地默认日期门禁：采购页面默认日期禁止用 UTC toISOString 切片造成跨日偏移', () => {
  for (const rel of ['views/purchase/ship/index.vue', 'views/purchase/order/list.vue', 'views/purchase/ship/create_stock_in_entry.vue']) {
    const src = readSrc(rel)
    assert.ok(!/new\s+Date\(\)\.toISOString\(\)\.slice\(/.test(src), `${rel} 默认日期不得使用 UTC toISOString().slice()`)
    assert.ok(src.includes("dayjs().format('YYYY-MM-DD')"), `${rel} 默认日期须用本地时区 dayjs().format('YYYY-MM-DD')`)
  }
})
