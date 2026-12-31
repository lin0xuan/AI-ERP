import { defineStore } from 'pinia'
import router, { constantRoutes, dynamicRoutes } from '@/router'
import { getRouters } from '@/api/menu'
import type { MenuRecord } from '@/api/menu'
import { useUserStore } from './user'
import {
  collectRouteNames,
  ensureUniqueRouteNames,
  filterDynamicRoutesByPermission,
  normalizeMenuRoutes,
} from '@/router/routeHelpers'

const viewModules = import.meta.glob('../../views/**/*.vue')

const viewAliases: Record<string, string> = {
  supplier_product_list: 'vendor/product/goods_list',
}

function loadView(view: string) {
  if (view === 'Layout') return () => import('@/layout/index.vue')
  if (view === 'ParentView') return () => import('@/components/ParentView/index.vue')

  const normalized = (viewAliases[view] || view)
    .replace(/\\/g, '/')
    .replace(/\.vue$/, '')
    .replace(/\/+$/, '')
  const targets = new Set([normalized, `${normalized}/index`])

  for (const path of Object.keys(viewModules)) {
    const dir = path.split('views/')[1]?.replace(/\.vue$/, '')
    if (dir && targets.has(dir)) {
      return viewModules[path]
    }
  }

  console.error(`[permission.ts] 找不到组件: ${view}，请确认 vue3/src/views 下有对应文件`)
  return () => import('@/views/error/ComponentNotFound.vue')
}

export const usePermissionStore = defineStore('permission', {
  state: () => ({
    routes: [] as any[],
    addRoutes: [] as any[],
    registeredRouteNames: [] as string[],
  }),
  actions: {
    async GenerateRoutes() {
      const userStore = useUserStore()
      const res = await getRouters()
      const usedNames = new Set<string>()

      // 1. 后端菜单路由：按完整 URL 生成唯一命名空间化 name（不受同级注册顺序影响）
      const menuRoutes = normalizeMenuRoutes(
        (res.data || []) as MenuRecord[],
        '',
        loadView,
        usedNames,
      )

      // 2. 前端固定参数型路由：按当前用户权限过滤（含 *:*:* 超管通配）并与菜单路由去重
      const permissionRoutes = ensureUniqueRouteNames(
        filterDynamicRoutesByPermission(dynamicRoutes as any[], userStore.permissions || []),
        usedNames,
      )
      const rewriteRoutes = [...menuRoutes, ...permissionRoutes]

      // 3. 先清理上次会话注册的所有命名动态路由（含嵌套子路由名），再统一注册，避免切号残留与重名覆盖
      const toRemove = new Set<string>([...this.registeredRouteNames, 'CatchAllRoute'])
      for (const name of toRemove) {
        if (router.hasRoute(name)) router.removeRoute(name)
      }

      const catchAllRoute = {
        path: '/:pathMatch(.*)*',
        name: 'CatchAllRoute',
        redirect: '/404',
        hidden: true,
      }
      const allToRegister = [...rewriteRoutes, catchAllRoute]
      allToRegister.forEach((route) => router.addRoute(route as any))

      this.registeredRouteNames = collectRouteNames(allToRegister)
      this.addRoutes = rewriteRoutes
      this.routes = constantRoutes.concat(rewriteRoutes)
      return rewriteRoutes
    },
    setSidebarRouters(routes: any[]) {
      this.routes = routes
    },
  },
})
