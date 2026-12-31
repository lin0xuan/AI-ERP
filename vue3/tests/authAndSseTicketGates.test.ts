import test from 'node:test'
import assert from 'node:assert/strict'
import { existsSync, readFileSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

// 运行 cwd 固定为 vue3（scripts/run-unit-tests.mjs）
const vue3Dir = process.cwd()
const repoRoot = resolve(vue3Dir, '..')
const srcDir = join(vue3Dir, 'src')

function readSrc(rel: string): string {
  return readFileSync(join(srcDir, rel), 'utf8')
}

function readRepo(rel: string): string {
  return readFileSync(join(repoRoot, rel), 'utf8')
}

async function importSrcTs(relWithoutExt: string): Promise<any> {
  const url = pathToFileURL(join(srcDir, relWithoutExt + '.ts')).href
  return import(url)
}

test('SSE Navbar 使用一次性短期票据鉴权且不再在 URL 携带长期 token', () => {
  const navbar = readSrc('layout/components/Navbar.vue')
  const messageApi = readSrc('api/sys/message.ts')

  assert.match(messageApi, /url:\s*'\/api\/erp-api\/sse\/ticket',\s*method:\s*'get'/,
    'message.ts 必须导出 GET /api/erp-api/sse/ticket 请求封装')
  assert.ok(navbar.includes('getSseTicket'), 'Navbar.vue 必须在 connectSse 中先调用 getSseTicket 获取一次性票据')
  assert.ok(navbar.includes('ticket='), 'EventSource URL 必须拼接一次性 ticket 参数')
  assert.ok(!navbar.includes('&token=') && !navbar.includes('token=' + "'"), 'EventSource URL 绝不能拼接长期 token')
  // connectSse 必须是异步（先 await 票据请求），并具备组件卸载后不再建连的守卫
  const sseFnIdx = navbar.indexOf('function connectSse')
  assert.ok(sseFnIdx > 0, 'Navbar.vue 必须保留 connectSse 函数')
  assert.ok(navbar.slice(Math.max(0, sseFnIdx - 20), sseFnIdx).includes('async'), 'connectSse 必须为 async 函数')
})

test('登录页与请求层保留验证码刷新与 401/403/503 区分语义', async () => {
  const loginVue = readSrc('views/login/index.vue')
  assert.ok(loginVue.includes('captchaEnabled') && loginVue.includes('getCode()'), '登录页必须支持验证码开关与失败刷新验证码')

  const httpError = await importSrcTs('utils/httpError')
  assert.equal(typeof httpError.resolveHttpError, 'function')

  const r401 = httpError.resolveHttpError(401, '未登录或登录状态已失效')
  assert.equal(r401.action, 'relogin', 'HTTP 401 必须走重新登录动作')

  const r403 = httpError.resolveHttpError(403, '无权限执行此操作，请联系管理员授权')
  assert.equal(r403.action, 'message', 'HTTP 403 权限拒绝只提示不清登录态')
  assert.equal(r403.message, '无权限执行此操作，请联系管理员授权')

  const r503 = httpError.resolveHttpError(503, '服务暂时繁忙，请稍后重试')
  assert.equal(r503.action, 'message', 'HTTP 503 瞬时服务繁忙绝不能触发 relogin 清 token')
  assert.equal(r503.message, '服务暂时繁忙，请稍后重试')
})

test('登录与 SSE 后端安全契约关键锚点存在', () => {
  const filterSrc = readRepo('security/src/main/java/com/aierp/security/JwtAuthenticationTokenFilter.java')
  const tokenSvcSrc = readRepo('security/src/main/java/com/aierp/security/TokenService.java')
  assert.ok(!tokenSvcSrc.includes('getParameter("token")'), 'TokenService 不得再从 URL 参数 token 提取长期凭证')
  assert.ok(filterSrc.includes('sse/notify_msg'), '过滤器只对精确 SSE 订阅路径放行一次性票据')
  assert.ok(filterSrc.includes('503'), '过滤器在账号状态查询瞬时异常时必须返回 HTTP 503')
  assert.ok(existsSync(join(repoRoot, 'security/src/main/java/com/aierp/security/service/SseTicketService.java')))
  assert.ok(existsSync(join(repoRoot, 'common/src/main/resources/messages.properties'))
    || existsSync(join(repoRoot, 'security/src/main/resources/messages.properties'))
    || existsSync(join(repoRoot, 'erp-api/src/main/resources/messages.properties')))
})
