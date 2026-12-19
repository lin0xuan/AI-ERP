import test from 'node:test'
import assert from 'node:assert/strict'
import {
  buildShopOption,
  decisionStatusLabel,
  decisionTagType,
  effectLabel,
  effectTagType,
  fmtMoney,
  fmtNumber,
  fmtPct,
  fmtSignedMoney,
  fmtSignedPct,
  metricCards,
  narrativeBadge,
  reviewSummary,
  riskLabel,
  riskTagType,
  sourceLabel,
} from '../src/utils/insightFormat'

test('金额、百分比与带符号格式化对 null 返回破折号', () => {
  assert.equal(fmtNumber(null), '—')
  assert.equal(fmtNumber(undefined), '—')
  assert.equal(fmtNumber(1234.5), '1,234.50')
  assert.equal(fmtMoney(60), '60.00 元')
  assert.equal(fmtMoney(null), '—')
  assert.equal(fmtPct(0.4), '40.00%')
  assert.equal(fmtPct(null), '—')
  assert.equal(fmtSignedPct(-0.6), '-60.00%')
  assert.equal(fmtSignedPct(0.1112), '+11.12%')
  assert.equal(fmtSignedMoney(12.5), '+12.50 元')
  assert.equal(fmtSignedMoney(-12.5), '-12.50 元')
  assert.equal(fmtSignedMoney(0), '0.00 元')
})

test('状态与来源枚举文案完整且未知值不抛错', () => {
  assert.equal(decisionStatusLabel('OPEN'), '待处理')
  assert.equal(decisionStatusLabel('ADOPTED'), '已采纳')
  assert.equal(decisionStatusLabel('REJECTED'), '已拒绝')
  assert.equal(decisionStatusLabel('EXPIRED'), '已过期')
  assert.equal(decisionStatusLabel('WHATEVER'), 'WHATEVER')
  assert.equal(effectLabel('PENDING'), '待回看')
  assert.equal(effectLabel('IMPROVED'), '改善')
  assert.equal(effectLabel('NO_CHANGE'), '无变化')
  assert.equal(effectLabel('WORSENED'), '恶化')
  assert.equal(effectLabel('INSUFFICIENT_DATA'), '数据不足')
  assert.equal(sourceLabel('STOCK_SHORTAGE'), '库存不足')
  assert.equal(sourceLabel('REFUND_RATE_HIGH'), '退款率偏高')
  assert.equal(sourceLabel(null), '—')
  assert.equal(riskLabel('OVERSTOCK'), '积压')
  assert.equal(decisionTagType('OPEN'), 'warning')
  assert.equal(decisionTagType('ADOPTED'), 'success')
  assert.equal(effectTagType('WORSENED'), 'danger')
  assert.equal(effectTagType('IMPROVED'), 'success')
  assert.equal(riskTagType('HIGH'), 'danger')
  assert.equal(riskTagType('OK'), 'success')
})

test('叙事标识区分 AI 与规则模板降级', () => {
  const ai = narrativeBadge({ adviceMode: 'ai', model: 'qwen-plus', elapsedMs: 1200 })
  assert.equal(ai.text, 'AI 生成')
  assert.equal(ai.type, 'success')
  assert.equal(ai.detail, 'qwen-plus · 1200 ms')
  const fallback = narrativeBadge({ adviceMode: 'rule-template', fallbackReason: '未配置默认AI模型' })
  assert.equal(fallback.text, '规则模板降级')
  assert.equal(fallback.type, 'warning')
  assert.equal(fallback.detail, '未配置默认AI模型')
})

test('指标卡在字段缺失时显示 — 且保留顺序', () => {
  const cards = metricCards({ netSales: 60, paidAmount: 100, refundAmount: 40, refundRate: 0.4, paidOrders: 2, avgOrderValue: 50 })
  assert.equal(cards[0].key, 'netSales')
  assert.equal(cards[0].value, '60.00')
  assert.equal(cards[0].unit, '元')
  assert.equal(cards.find((c: any) => c.key === 'refundRate')?.value, '40.00%')
  assert.equal(cards.find((c: any) => c.key === 'avgOrderValue')?.value, '50.00')
  assert.equal(cards.find((c: any) => c.key === 'availableStock')?.value, '—')
  const empty = metricCards(null)
  assert.equal(empty.length, 8)
  assert.ok(empty.every((c: any) => c.value === '—'))
})

test('店铺柱状图配置取前 10 个且名称回退到编码', () => {
  const shops = Array.from({ length: 12 }, (_, i) => ({ shopCode: `S${i}`, netSales: i + 1 }))
  const option = buildShopOption(shops)
  assert.equal(option.xAxis.data.length, 10)
  assert.equal(option.series[0].data[0], 1)
  assert.equal(option.series[0].type, 'bar')
  const named = buildShopOption([{ shopCode: '1:1', shopName: '旗舰店', netSales: '88.5' }])
  assert.deepEqual(named.xAxis.data, ['旗舰店'])
  assert.deepEqual(named.series[0].data, [88.5])
  assert.equal(buildShopOption(null).xAxis.data.length, 0)
})

test('决策回看摘要按状态与效果给出可读文案', () => {
  assert.equal(reviewSummary({ status: 'OPEN' }), '等待采纳或拒绝')
  assert.equal(reviewSummary({ status: 'REJECTED' }), '已拒绝，不进入效果回看')
  assert.equal(reviewSummary({ status: 'EXPIRED' }), '超过处理期限自动过期')
  assert.equal(reviewSummary({ status: 'ADOPTED', effectStatus: 'PENDING', reviewDate: '2026-12-01' }), '已采纳，计划 2026-12-01 回看')
  assert.equal(reviewSummary({ status: 'ADOPTED', effectStatus: 'IMPROVED', effectConclusion: '日均净销售额上升 11%，判定：改善。' }), '日均净销售额上升 11%，判定：改善。')
  assert.equal(reviewSummary({ status: 'ADOPTED', effectStatus: 'NO_CHANGE' }), '无变化')
})