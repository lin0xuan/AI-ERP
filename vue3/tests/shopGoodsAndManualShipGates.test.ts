import { test } from 'node:test'
import assert from 'node:assert/strict'
import { existsSync, readFileSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const testsDir = fileURLToPath(new URL('.', import.meta.url))
const repoRoot = resolve(testsDir, '..', '..')

function readRepo(rel: string): string {
  return readFileSync(join(repoRoot, rel), 'utf8')
}

test('手动发货页门禁：manual_ship.vue 调真实 manualShipmentOrder、仓库物流单号表单校验与权限指令，无假成功提示', () => {
  const src = readRepo('vue3/src/views/shipping/cloud_warehouse/manual_ship.vue')
  assert.ok(src.includes('manualShipmentOrder'), '必须引入并调用 api/shipping/shipOrder 的 manualShipmentOrder')
  assert.ok(!src.includes("ElMessage.success('手动确认发货: '"), '禁止不发请求只弹绿色成功提示')
  assert.ok(src.includes("order:order:ship"), '手动发货按钮须有 order:order:ship 权限控制')
  assert.ok(src.includes('myAvailableList') && src.includes('getFavoriteList'), '须加载本地仓库与常用物流公司下拉')
  assert.ok(src.includes('warehouseId') && src.includes('shippingCompany') && src.includes('shippingNumber'))
  assert.ok(src.includes('manualShipmentOrder('), '须在提交函数中真实请求 manualShipmentOrder')
})

test('批量推送门禁：前端按 res.data.fail 区分部分失败 warning 与全成功 success，全败由后端非200码走拦截器报错', () => {
  const view = readRepo('vue3/src/views/shop/order/index.vue')
  const fnIdx = view.indexOf('function handleConfirm')
  assert.ok(fnIdx >= 0, 'shop/order/index.vue 须保留 handleConfirm')
  const body = view.slice(fnIdx, fnIdx + 900)
  assert.ok(!body.includes("ElMessage.success('推送成功')"), '禁止忽略实际成败直接硬编码推送成功提示')
  assert.ok(body.includes('fail') && body.includes('warning'), '部分失败须用 ElMessage.warning 提示并带后端返回的成败条数')
})

test('死 API 与死桩清理门禁：不存在后端的 pull_download、offlineOrderCreate、shop cancelOrder 与孤儿 salesOrder.ts 清零', () => {
  const goodsApi = readRepo('vue3/src/api/shop/goods.ts')
  assert.ok(!goodsApi.includes('pull_download'), '后端无 /shop/goods/pull_download，前端不得保留死包装')

  const shopOrderApi = readRepo('vue3/src/api/shop/order.ts')
  assert.ok(!shopOrderApi.includes('offlineOrderCreate'), '后端无 /shop/order/offlineOrderCreate 映射')
  assert.ok(!shopOrderApi.includes('cancelOrder'), 'ShopOrderController 无 /cancelOrder 映射')
  assert.ok(!existsSync(join(repoRoot, 'vue3/src/api/order/salesOrder.ts')), '孤儿 salesOrder.ts 应已删除')

  const ctrl = readRepo('erp-api/src/main/java/com/aierp/erp/controller/oms/ShopGoodsController.java')
  assert.ok(!ctrl.includes('缺少参数：shopId")') || !ctrl.includes('public AjaxResult skuUpdate(@RequestBody ShopGoodsSkuUpdateRequest request) {\n        if(request.getId()==null||request.getId()<=0) return AjaxResult.error("缺少参数：shopId");'), 'skuUpdate 不得再报缺少 shopId')
  assert.ok(!ctrl.includes('@PutMapping("/sku/edit")'), 'SKU edit 死桩映射已移除')
  assert.ok(!ctrl.includes('benshu_stock'), '控制器不再引用 benshu_stock')
})
