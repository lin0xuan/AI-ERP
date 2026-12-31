export interface HttpErrorDecision {
  action: 'relogin' | 'message'
  message: string
}

export function resolveHttpError(status: number | undefined, serverMsg?: unknown, fallbackMessage?: unknown): HttpErrorDecision {
  const srv = typeof serverMsg === 'string' && serverMsg.trim() ? serverMsg.trim() : ''
  const fb = typeof fallbackMessage === 'string' && fallbackMessage.trim() ? fallbackMessage.trim() : ''
  if (status === 401) {
    return { action: 'relogin', message: srv || '登录已过期，请重新登录' }
  }
  if (status === 403) {
    return { action: 'message', message: srv || '当前账号缺少该操作权限，请联系管理员授权' }
  }
  return { action: 'message', message: srv || fb || '网络错误' }
}

/**
 * 并发 401 去重守卫：同一时间只打开一个重新登录确认框；
 * 用户点取消会捕获 Promise 拒绝（不产生 unhandled rejection）并在 finally 中复位锁。
 */
export function createReloginGuard() {
  let open = false
  return {
    isOpen: () => open,
    async run(openDialog: () => Promise<unknown>, onConfirm: () => void): Promise<boolean> {
      if (open) return false
      open = true
      try {
        await openDialog()
        onConfirm()
        return true
      } catch {
        return false
      } finally {
        open = false
      }
    },
  }
}
