/**
 * 抖店电子面单打印组件 WebSocket 协议解析（纯函数，便于单元测试）
 *
 * 协议要点：
 * - 发送 print 后，组件先返回 cmd=print 的应答（带 requestID，仅表示任务已提交/接收）
 * - 真正打印完成后，组件推送 cmd=notifyPrintResult 通知（带 taskID、taskStatus、printStatus）
 * - 不同打印任务的标识必须严格匹配，避免上一批任务的迟到通知误判为当前任务成功
 */

export interface PrintTaskWaiter {
  requestID: string
  taskID: string
}

export interface PrintMessageOutcome {
  action: 'ignore' | 'pending' | 'success' | 'failure'
  message?: string
}

export function isPrintFailure(resp: any): boolean {
  if (!resp) return false
  if (resp.success === false || resp.result === false) return true
  if (typeof resp.code === 'number' && resp.code !== 0 && resp.code !== 200) return true
  if (resp.status && /fail|error/i.test(String(resp.status))) return true
  return false
}

export function readTaskId(resp: any): string | undefined {
  const id = resp?.taskID ?? resp?.taskId ?? resp?.task?.taskID ?? resp?.task?.taskId
  return id == null || id === '' ? undefined : String(id)
}

function failureMessage(resp: any): string {
  return '打印失败：' + (resp?.msg || resp?.message || resp?.error || resp?.detail || JSON.stringify(resp))
}

export function resolvePrintMessage(resp: any, waiter: PrintTaskWaiter): PrintMessageOutcome {
  if (!resp || typeof resp !== 'object') return { action: 'ignore' }
  const taskId = readTaskId(resp)

  if (resp.cmd === 'print') {
    // 请求应答：只认当前 requestID（有 taskID 时也需一致）
    if (!resp.requestID || resp.requestID !== waiter.requestID) return { action: 'ignore' }
    if (taskId && taskId !== waiter.taskID) return { action: 'ignore' }
    if (isPrintFailure(resp)) return { action: 'failure', message: failureMessage(resp) }
    // 提交成功不等于出纸完成，继续等待 notifyPrintResult
    return { action: 'pending' }
  }

  if (resp.cmd === 'notifyPrintResult') {
    // 打印结果通知只带 taskID，必须严格匹配当前任务
    if (!taskId || taskId !== waiter.taskID) return { action: 'ignore' }
    const taskStatus = String(resp.taskStatus || '').toLowerCase()
    const status = String(resp.status || '').toLowerCase()
    const printStatus: any[] = Array.isArray(resp.printStatus) ? resp.printStatus : []
    const failedDocs = printStatus.filter((doc: any) =>
      ['failed', 'error', 'canceled', 'cancelled'].includes(String(doc?.status || '').toLowerCase()))
    if (taskStatus === 'failed' || status === 'failed' || status === 'canceled' || failedDocs.length > 0 || isPrintFailure(resp)) {
      return { action: 'failure', message: failureMessage(resp) }
    }
    if (taskStatus === 'rendered' || taskStatus === 'pending' || taskStatus === 'printing') {
      return { action: 'pending' }
    }
    // 有明细打印状态时，必须所有预期单据都打印成功，任意一张仍在打印/状态未知都继续等待
    if (printStatus.length > 0) {
      const allDocsSuccess = printStatus.every((doc: any) =>
        ['success', 'printed'].includes(String(doc?.status || '').toLowerCase()))
      return allDocsSuccess ? { action: 'success' } : { action: 'pending' }
    }
    if (taskStatus === 'printed' || taskStatus === 'success' || status === 'success') {
      return { action: 'success' }
    }
    return { action: 'pending' }
  }

  return { action: 'ignore' }
}