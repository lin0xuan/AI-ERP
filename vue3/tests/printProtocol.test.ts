import test from 'node:test'
import assert from 'node:assert/strict'
import { resolvePrintMessage, isPrintFailure, readTaskId } from '../src/views/shipping/ewaybillPrint/printProtocol'

const waiter = { requestID: 'req-current', taskID: 'task-current' }

test('上一批任务的迟到打印通知不能误判为当前任务成功', () => {
  const outcome = resolvePrintMessage(
    { cmd: 'notifyPrintResult', taskID: 'task-previous', taskStatus: 'printed', status: 'success' },
    waiter,
  )
  assert.equal(outcome.action, 'ignore')
})

test('当前任务打印完成通知判定为成功', () => {
  const outcome = resolvePrintMessage(
    { cmd: 'notifyPrintResult', taskID: 'task-current', taskStatus: 'printed', printStatus: [{ status: 'success' }] },
    waiter,
  )
  assert.equal(outcome.action, 'success')
})

test('当前任务打印失败通知判定为失败', () => {
  const outcome = resolvePrintMessage(
    { cmd: 'notifyPrintResult', taskID: 'task-current', taskStatus: 'failed', msg: '打印机缺纸' },
    waiter,
  )
  assert.equal(outcome.action, 'failure')
  assert.match(outcome.message, /打印机缺纸/)
})

test('文档打印状态失败时整体判定失败', () => {
  const outcome = resolvePrintMessage(
    { cmd: 'notifyPrintResult', taskID: 'task-current', taskStatus: 'printed', printStatus: [{ status: 'failed', msg: '渲染失败' }] },
    waiter,
  )
  assert.equal(outcome.action, 'failure')
})

test('渲染完成但尚未出纸时继续等待', () => {
  const outcome = resolvePrintMessage(
    { cmd: 'notifyPrintResult', taskID: 'task-current', taskStatus: 'rendered' },
    waiter,
  )
  assert.equal(outcome.action, 'pending')
})

test('缺少任务标识的打印通知直接忽略', () => {
  const outcome = resolvePrintMessage({ cmd: 'notifyPrintResult', taskStatus: 'printed' }, waiter)
  assert.equal(outcome.action, 'ignore')
})

test('print 应答必须匹配 requestID，且提交成功不直接视为打印成功', () => {
  assert.equal(resolvePrintMessage({ cmd: 'print', requestID: 'other', status: 'success' }, waiter).action, 'ignore')
  assert.equal(resolvePrintMessage({ cmd: 'print', requestID: 'req-current', taskID: 'other', status: 'success' }, waiter).action, 'ignore')
  assert.equal(resolvePrintMessage({ cmd: 'print', requestID: 'req-current', taskID: 'task-current', status: 'success' }, waiter).action, 'pending')
  assert.equal(resolvePrintMessage({ cmd: 'print', requestID: 'req-current', status: 'failed', msg: '打印机离线' }, waiter).action, 'failure')
})

test('兼容 task.taskID 嵌套结构与大小写状态', () => {
  assert.equal(readTaskId({ task: { taskID: 'task-current' } }), 'task-current')
  const outcome = resolvePrintMessage(
    { cmd: 'notifyPrintResult', taskID: 'task-current', taskStatus: 'PRINTED' },
    waiter,
  )
  assert.equal(outcome.action, 'success')
})

test('isPrintFailure 识别常见失败字段', () => {
  assert.equal(isPrintFailure({ success: false }), true)
  assert.equal(isPrintFailure({ status: 'failed' }), true)
  assert.equal(isPrintFailure({ code: 500 }), true)
  assert.equal(isPrintFailure({ status: 'success', code: 0 }), false)
})

test('批量打印存在未完成单据时不能判定整批成功', () => {
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    status: 'success',
    printStatus: [{ status: 'printed' }, { status: 'printing' }],
  }, waiter)
  assert.equal(outcome.action, 'pending')
})

test('批量打印所有明细都成功才判定成功', () => {
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    status: 'success',
    printStatus: [{ status: 'printed' }, { status: 'success' }],
  }, waiter)
  assert.equal(outcome.action, 'success')
})

test('批量打印任一面单失败则整批失败', () => {
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    taskStatus: 'printed',
    printStatus: [{ status: 'printed' }, { status: 'failed', msg: '第2张卡纸' }],
  }, waiter)
  assert.equal(outcome.action, 'failure')
})

test('明细状态缺失或未知时继续等待，不提前判定成功', () => {
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    status: 'success',
    printStatus: [{ status: 'printed' }, {}],
  }, waiter)
  assert.equal(outcome.action, 'pending')
})

const batchWaiter = { requestID: 'req-current', taskID: 'task-current', documentIDs: ['A', 'B'] }

test('批量打印：预期单据全部打印成功才判定成功', () => {
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    status: 'success',
    printStatus: [
      { documentID: 'A', status: 'printed' },
      { documentID: 'B', status: 'success' },
    ],
  }, batchWaiter)
  assert.equal(outcome.action, 'success')
})

test('批量打印：只返回部分单据成功时继续等待', () => {
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    status: 'success',
    printStatus: [{ documentID: 'A', status: 'printed' }],
  }, batchWaiter)
  assert.equal(outcome.action, 'pending')
})

test('批量打印：同一单据重复成功不能顶替缺失单据', () => {
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    status: 'success',
    printStatus: [
      { documentID: 'A', status: 'printed' },
      { documentID: 'A', status: 'success' },
    ],
  }, batchWaiter)
  assert.equal(outcome.action, 'pending')
})

test('批量打印：预期单据中一张仍在打印时继续等待', () => {
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    status: 'success',
    printStatus: [
      { documentID: 'A', status: 'success' },
      { documentID: 'B', status: 'printing' },
    ],
  }, batchWaiter)
  assert.equal(outcome.action, 'pending')
})

test('批量打印：明细缺少 documentID 时无法识别单据，继续等待', () => {
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    status: 'success',
    printStatus: [{ status: 'printed' }, { status: 'success' }],
  }, batchWaiter)
  assert.equal(outcome.action, 'pending')
})

test('批量打印：全部预期单据完成后多余单据不影响成功判定', () => {
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    status: 'success',
    printStatus: [
      { documentID: 'A', status: 'printed' },
      { documentID: 'B', status: 'printed' },
      { documentID: 'C', status: 'printed' },
    ],
  }, batchWaiter)
  assert.equal(outcome.action, 'success')
})

test('批量打印：兼容 documentId 字段且预期单据 ID 自动去重', () => {
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    status: 'success',
    printStatus: [
      { documentId: 'A', status: 'printed' },
      { id: 'B', status: 'printed' },
    ],
  }, { requestID: 'req-current', taskID: 'task-current', documentIDs: ['A', 'A', 'B'] })
  assert.equal(outcome.action, 'success')
})

test('批量打印：请求的同批单据与当前任务不匹配时忽略', () => {
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-other',
    status: 'success',
    printStatus: [
      { documentID: 'A', status: 'printed' },
      { documentID: 'B', status: 'printed' },
    ],
  }, batchWaiter)
  assert.equal(outcome.action, 'ignore')
})

test('批量打印：明细为空时顶层 status=success 不能绕过单据校验', () => {
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    status: 'success',
    printStatus: [],
  }, batchWaiter)
  assert.equal(outcome.action, 'pending')
})

test('批量打印：明细为空时顶层 taskStatus=printed 也继续等待', () => {
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    taskStatus: 'printed',
  }, batchWaiter)
  assert.equal(outcome.action, 'pending')
})

test('批量打印：明细为空且未带状态时保持等待', () => {
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    status: 'success',
    printStatus: [{ documentID: 'A', status: 'printed' }, { documentID: 'B', status: 'printed' }],
    extra: [],
  }, batchWaiter)
  assert.equal(outcome.action, 'success')
  // 缺少 printStatus 字段（undefined）同样不能判定批量任务成功
  const noDetail = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    status: 'success',
  }, batchWaiter)
  assert.equal(noDetail.action, 'pending')
})

test('单张面单任务：未返回明细时允许按任务级成功判定（兼容）', () => {
  const singleWaiter = { requestID: 'req-current', taskID: 'task-current', documentIDs: ['A'] }
  const outcome = resolvePrintMessage({
    cmd: 'notifyPrintResult',
    taskID: 'task-current',
    taskStatus: 'printed',
    status: 'success',
  }, singleWaiter)
  assert.equal(outcome.action, 'success')
})
