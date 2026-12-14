import axios from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getToken, removeToken } from './auth'

export const baseURL = (import.meta.env.VITE_APP_BASE_API || '').replace(/\/$/, '')

export function buildApiUrl(path: string): string {
  return `${baseURL}/${path.replace(/^\//, '')}`
}

const service = axios.create({
  baseURL,
  timeout: 10000,
})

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
    if (error.response?.status === 401) {
      removeToken()
      ElMessageBox.confirm('登录已过期，请重新登录', '提示', {
        confirmButtonText: '重新登录',
        cancelButtonText: '取消',
        type: 'warning',
      }).then(() => {
        removeToken()
        window.location.href = '/login'
      })
    } else {
      ElMessage.error(error.message || '网络错误')
    }
    return Promise.reject(error)
  },
)

export default service
