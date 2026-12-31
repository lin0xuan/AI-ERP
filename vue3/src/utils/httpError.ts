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
 * 通用单飞确认框守卫：同一时间只打开一个确认框；支持异步 onConfirm（完成后才释放锁）。
 * 用户点取消会捕获 Promise 拒绝（不产生 unhandled rejection）并在 finally 中复位锁。
 */
export function createConfirmOnceGuard() {
  let open = false
  return {
    isOpen: () => open,
    async run(openDialog: () => Promise<unknown>, onConfirm: () => void | Promise<void>): Promise<boolean> {
      if (open) return false
      open = true
      try {
        await openDialog()
        await onConfirm()
        return true
      } catch {
        return false
      } finally {
        open = false
      }
    },
  }
}

/**
 * 并发 401 去重守卫。
 */
export function createReloginGuard() {
  return createConfirmOnceGuard()
}

/**
 * 业务码 1401（平台/店铺 Token 过期）单飞守卫：防止批量或并发拉取同时弹出多个授权确认框。
 */
export function createShopReauthGuard() {
  return createConfirmOnceGuard()
}
