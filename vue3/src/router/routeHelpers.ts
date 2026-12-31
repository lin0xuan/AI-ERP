/**
 * 纯函数路由辅助工具（不依赖 import.meta.glob 或 .vue 文件，可被前端运行时与 Node 单测共同引用）。
 */
export type ViewResolver = (view: string) => unknown

export function cleanPath(path: string): string {
  if (!path) return ''
  let result = path
  while (result.includes('//')) result = result.replace('//', '/')
  while (result.length > 1 && result.endsWith('/')) result = result.slice(0, -1)
  return result
}

export function resolveRoutePath(path: string, parentPath = ''): string {
  if (!path) return parentPath || ''
  if (path.startsWith('/')) return cleanPath(path)
  if (!parentPath || parentPath === '/') return cleanPath('/' + path)
  return cleanPath(parentPath + '/' + path)
}

/**
 * 与后端 SysMenuServiceImpl.buildPascalRouteName 完全一致的命名规则：
 * 以完整路由 URL 生成命名空间化 PascalCase（如 /ai/config -> AiConfig），
 * 不依赖后端返回的短末段名或同级注册顺序；无法生成字母数字名时回退 Menu<fallbackId>。
 */
export function buildRouteNameFromPath(fullPath: string, fallbackId?: string | number | null): string {
  const tokens = String(fullPath || '').split(/[/\\_\-:.]+/).filter(Boolean)
  let result = ''
  for (const raw of tokens) {
    const clean = raw.replace(/[^A-Za-z0-9一-龥]/g, '')
    if (!clean) continue
    result += clean.charAt(0).toUpperCase() + clean.slice(1)
  }
  if (result) return result
  if (fallbackId !== undefined && fallbackId !== null && String(fallbackId) !== '') return `Menu${fallbackId}`
  return 'Route'
}

export function dedupeRouteName(baseName: string, usedNames: Set<string>): string {
  const base = baseName && baseName.trim() ? baseName : 'Route'
  if (!usedNames.has(base)) {
    usedNames.add(base)
    return base
  }
  // 统一使用带下划线的后缀（URL Pascal 名称不含下划线），与常规名称空间物理隔离
  let index = 2
  let candidate = `${base}_${index}`
  while (usedNames.has(candidate)) {
    index++
    candidate = `${base}_${index}`
  }
  usedNames.add(candidate)
  return candidate
}

/**
 * 菜单路由归一化：
 * - 解析为以 / 开头的完整路径，递归处理子菜单；
 * - 叶子路由删除冗余 children/redirect；
 * - 所有非根节点统一按完整 URL 生成唯一 name（不受后端 name 或数组顺序影响）；
 * - 根级 Layout 包装路由若 path==='/' 则赋予 _Wrapper 后缀的内部唯一 name，便于登出/切换账号时精确 removeRoute。
 */
export function normalizeMenuRoutes(
  routes: any[],
  parentPath = '',
  resolveView?: ViewResolver,
  usedNames: Set<string> = new Set<string>(),
): any[] {
  return (routes || [])
    .filter((route) => route && (route.component || route.children?.length))
    .map((route) => {
      const r: Record<string, any> = { ...route }
      r.path = resolveRoutePath(route.path || '', parentPath)
      if (typeof route.component === 'string' && resolveView) {
        r.component = resolveView(route.component)
      }
      if (r.children?.length) {
        r.children = normalizeMenuRoutes(r.children, r.path, resolveView, usedNames)
      } else {
        delete r.children
        delete r.redirect
      }
      const firstChildName = r.children?.[0]?.name
      const baseName = r.path && r.path !== '/'
        ? buildRouteNameFromPath(r.path, route.menuId ?? route.menu_id ?? null)
        : `Wrapper${firstChildName || 'Layout'}_Layout`
      r.name = dedupeRouteName(baseName, usedNames)
      return r
    })
}

export function hasPermission(permissions: string[] | undefined | null, required: string[] | undefined | null): boolean {
  if (!required || required.length === 0) return true
  const owned = permissions || []
  return owned.some((p) => p === '*:*:*' || required.includes(p))
}

/**
 * 按当前用户权限过滤前端硬编码的 dynamicRoutes（规则与 directive/hasPermi.ts 一致：支持 *:*:* 超管通配）。
 */
export function filterDynamicRoutesByPermission(routes: any[], permissions: string[] = []): any[] {
  const out: any[] = []
  for (const route of routes || []) {
    if (!route) continue
    if (route.permissions && !hasPermission(permissions, route.permissions)) continue
    const clone: Record<string, any> = { ...route }
    if (Array.isArray(route.children)) {
      clone.children = filterDynamicRoutesByPermission(route.children, permissions)
      if (route.children.length > 0 && clone.children.length === 0) continue
    }
    out.push(clone)
  }
  return out
}

/**
 * 确保一组已构建路由（含子路由）所有 name 唯一非空，并与 usedNames 去重。
 * 不改动相对 path（Vue Router 子路由需保留相对 path），仅用全路径辅助生成缺失的 name。
 */
export function ensureUniqueRouteNames(routes: any[], usedNames: Set<string> = new Set<string>(), parentPath = ''): any[] {
  return (routes || []).map((route) => {
    const r: Record<string, any> = { ...route }
    const fullPath = resolveRoutePath(route.path || '', parentPath)
    const rawName = typeof route.name === 'string' && route.name.trim() ? route.name.trim() : buildRouteNameFromPath(fullPath)
    r.name = dedupeRouteName(rawName, usedNames)
    if (Array.isArray(route.children) && route.children.length) {
      r.children = ensureUniqueRouteNames(route.children, usedNames, fullPath)
    }
    return r
  })
}

export function collectRouteNames(routes: any[], out: string[] = []): string[] {
  for (const route of routes || []) {
    if (route && typeof route.name === 'string' && route.name) out.push(route.name)
    if (route?.children?.length) collectRouteNames(route.children, out)
  }
  return out
}
