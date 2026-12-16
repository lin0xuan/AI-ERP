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
  /** 本次任务预期打印的单据 ID 列表（通常为运单号），用于校验明细通知是否覆盖全部单据 */
  documentIDs?: string[]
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

function readDocumentId(doc: any): string | undefined {
  const id = doc?.documentID ?? doc?.documentId ?? doc?.id
  return id == null || id === '' ? undefined : String(id)
}

function isDocPrinted(doc: any): boolean {
  return ['success', 'printed'].includes(String(doc?.status || '').toLowerCase())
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
    const expected = new Set(
      (Array.isArray(waiter.documentIDs) ? waiter.documentIDs : [])
        .map((id) => String(id ?? ''))
        .filter((id) => id !== ''),
    )
    // 批量任务（预期单据 >= 2）必须依据逐张打印明细判定完成：
    // 即使顶层 status/taskStatus 返回成功，只要明细为空就继续等待，
    // 避免任务级成功（如仅提交或部分完成）绕过单据完整性校验导致提前发货。
    if (expected.size > 1 && printStatus.length === 0) {
      return { action: 'pending' }
    }
    // 有明细打印状态时，必须确认全部预期单据都打印成功：
    // - 配置了预期单据时逐张按 documentID 匹配并去重，缺失、重复或多余的单据都不能判定完成
    // - 未配置预期单据（兼容旧调用）时退化为“返回明细全部成功”
    if (printStatus.length > 0) {
      if (expected.size > 0) {
        const printed = new Set<string>()
        for (const doc of printStatus) {
          if (!isDocPrinted(doc)) continue
          const docId = readDocumentId(doc)
          if (docId && expected.has(docId)) printed.add(docId)
        }
        return printed.size === expected.size ? { action: 'success' } : { action: 'pending' }
      }
      const allDocsSuccess = printStatus.every(isDocPrinted)
      return allDocsSuccess ? { action: 'success' } : { action: 'pending' }
    }
    if (taskStatus === 'printed' || taskStatus === 'success' || status === 'success') {
      return { action: 'success' }
    }
    return { action: 'pending' }
  }

  return { action: 'ignore' }
}