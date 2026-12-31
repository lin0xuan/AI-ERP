import axios from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getToken, removeToken } from './auth'
import { createReloginGuard, resolveHttpError } from './httpError'

export const baseURL = (import.meta.env.VITE_APP_BASE_API || '').replace(/\/$/, '')

export function buildApiUrl(path: string): string {
  return `${baseURL}/${path.replace(/^\//, '')}`
}

const service = axios.create({
  baseURL,
  timeout: 10000,
})
const reloginGuard = createReloginGuard()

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
      ElMessage.error(res.msg || '请求失败')
      return Promise.reject(new Error(res.msg))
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
