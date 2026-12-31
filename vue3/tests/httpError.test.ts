import test from 'node:test'
import assert from 'node:assert/strict'
import { createReloginGuard, resolveHttpError } from '../src/utils/httpError'

test('HTTP 403 优先展示后端中文 msg，缺省时提示联系管理员授权', () => {
  const withServer = resolveHttpError(403, '无权限执行此操作，请联系管理员授权', 'Request failed with status code 403')
  assert.equal(withServer.action, 'message')
  assert.equal(withServer.message, '无权限执行此操作，请联系管理员授权')
  const fallback = resolveHttpError(403, '', 'Request failed with status code 403')
  assert.equal(fallback.action, 'message')
  assert.ok(fallback.message.includes('权限'))
  assert.ok(!fallback.message.includes('status code'))
})

test('HTTP 401 与 500 分别返回重登动作和中文服务端错误信息', () => {
  const unauth = resolveHttpError(401, undefined, 'Request failed with status code 401')
  assert.equal(unauth.action, 'relogin')
  assert.ok(unauth.message.includes('登录'))
  const err500 = resolveHttpError(500, '库存不足无法出库', 'Request failed with status code 500')
  assert.equal(err500.action, 'message')
  assert.equal(err500.message, '库存不足无法出库')
})

test('并发多个 401 只弹一次重新登录框，用户取消后不抛未处理异常且复位锁', async () => {
  const guard = createReloginGuard()
  let dialogCalls = 0
  let confirmCount = 0
  const p1 = guard.run(() => {
    dialogCalls++
    return new Promise((_resolve, reject) => setTimeout(() => reject(new Error('cancel')), 20))
  }, () => { confirmCount++ })
  const p2 = guard.run(async () => {
    dialogCalls++
  }, () => { confirmCount++ })
  const p3 = guard.run(async () => {
    dialogCalls++
  }, () => { confirmCount++ })
  assert.equal(guard.isOpen(), true)
  const results = await Promise.all([p1, p2, p3])
  assert.deepEqual(results, [false, false, false])
  assert.equal(dialogCalls, 1, '并发 401 只能触发一次弹框')
  assert.equal(confirmCount, 0)
  assert.equal(guard.isOpen(), false, '用户取消后必须释放锁，后续 401 仍能再次提醒')
})

test('重新登录确认后执行清理回调，完成后锁释放', async () => {
  const guard = createReloginGuard()
  let cleared = 0
  const ok = await guard.run(async () => true, () => { cleared++ })
  assert.equal(ok, true)
  assert.equal(cleared, 1)
  assert.equal(guard.isOpen(), false)
  const again = await guard.run(async () => true, () => { cleared++ })
  assert.equal(again, true)
  assert.equal(cleared, 2)
})
