import axios from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getToken, removeToken } from './auth'
import { createReloginGuard, createShopReauthGuard, resolveHttpError } from './httpError'

export const baseURL = (import.meta.env.VITE_APP_BASE_API || '').replace(/\/$/, '')

export function buildApiUrl(path: string): string {
  return `${baseURL}/${path.replace(/^\//, '')}`
}

const service = axios.create({
  baseURL,
  timeout: 10000,
})
const reloginGuard = createReloginGuard()
const shopReauthGuard = createShopReauthGuard()

service.interceptors.request.use((config) => {
  const token = getToken()
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

service.interceptors.response.use(
  async (response) => {
    const res = response.data
    if (res instanceof Blob) {
      if (res.type.includes('application/json')) {
        const body = JSON.parse(await res.text())
        ElMessage.error(body.msg || '请求失败')
        return Promise.reject(new Error(body.msg || '请求失败'))
      }
      return res
    }
    if (res.code !== 200) {
      if (res.code === 1401) {
        // 业务码 1401：店铺/平台 Token 过期。统一在拦截器去重弹窗并引导到真实店铺管理菜单，避免各页面不可达分支与 404 跳转
        void shopReauthGuard.run(
          () => ElMessageBox.confirm(res.msg || 'Token已过期，需要重新授权！是否前往店铺列表重新获取授权？', '系统提示', {
            confirmButtonText: '前往授权',
            cancelButtonText: '取消',
            type: 'warning',
          }),
          async () => {
            const { default: router } = await import('@/router')
            await router.push('/channel/shop_list')
          },
        )
        return Promise.reject(new Error(res.msg || '店铺授权已过期，请重新授权'))
      }
      ElMessage.error(res.msg || '请求失败')
      return Promise.reject(new Error(res.msg || '请求失败'))
    }
    return res
  },
  (error) => {
    const status = error?.response?.status
    const serverMsg = error?.response?.data?.msg || error?.response?.data?.message
    const decision = resolveHttpError(status, serverMsg, error?.message)
    if (decision.action === 'relogin') {
      removeToken()
      void reloginGuard.run(
        () => ElMessageBox.confirm(decision.message, '提示', {
          confirmButtonText: '重新登录',
          cancelButtonText: '取消',
          type: 'warning',
        }),
        () => {
          removeToken()
          window.location.href = '/login'
        },
      )
    } else {
      ElMessage.error(decision.message)
    }
    return Promise.reject(error)
  },
)

export default service
