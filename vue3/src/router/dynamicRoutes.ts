import type { RouteRecordRaw } from 'vue-router'

const Layout = () => import('@/layout/index.vue').then((m) => m.default)

/**
 * 前端固定声明的隐藏参数型路由（仅在后端 sys_menu 授权 URL 之外的补充跳转页）。
 * 挂载时按当前用户 permissions 过滤（超管 *:*:* 全放行），再与菜单路由去重后统一注册。
 */
export const dynamicRoutes: RouteRecordRaw[] = [
  {
    path: '/system/user-auth',
    component: Layout,
    hidden: true,
    permissions: ['system:user:edit'],
    children: [
      {
        path: 'role/:userId(\\d+)',
        component: () => import('@/views/system/user/authRole.vue').then((m) => m.default),
        name: 'AuthRole',
        meta: { title: '分配角色', activeMenu: '/system/user' },
      },
    ],
  } as RouteRecordRaw & { hidden: boolean; permissions: string[] },
  {
    path: '/system/role-auth',
    component: Layout,
    hidden: true,
    permissions: ['system:role:edit'],
    children: [
      {
        path: 'user/:roleId(\\d+)',
        component: () => import('@/views/system/role/authUser.vue').then((m) => m.default),
        name: 'AuthUser',
        meta: { title: '分配用户', activeMenu: '/system/role' },
      },
      {
        path: 'user/:roleId(\\d+)/select',
        component: () => import('@/views/system/role/selectUser.vue').then((m) => m.default),
        name: 'AuthUserSelect',
        meta: { title: '选择用户', activeMenu: '/system/role' },
      },
    ],
  } as RouteRecordRaw & { hidden: boolean; permissions: string[] },
  {
    path: '/system/dict-data',
    component: Layout,
    hidden: true,
    permissions: ['system:dict:list'],
    children: [
      {
        path: 'index/:dictId(\\d+)',
        component: () => import('@/views/system/dict/data.vue').then((m) => m.default),
        name: 'Data',
        meta: { title: '字典数据', activeMenu: '/system/dict' },
      },
    ],
  } as RouteRecordRaw & { hidden: boolean; permissions: string[] },
]
