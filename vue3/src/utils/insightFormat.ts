/**
 * 主动经营分析页面共用的纯函数：格式化、枚举文案与图表配置。
 * 抽到独立 .ts 便于用 node:test 直接验证，不依赖 Vue / DOM。
 */

export type BriefView = Record<string, any>

const EMPTY = '—'

export function fmtNumber(value: unknown, digits = 2): string {
  if (value === null || value === undefined || value === '') return EMPTY
  const n = Number(value)
  if (!Number.isFinite(n)) return EMPTY
  return n.toLocaleString('zh-CN', { minimumFractionDigits: digits, maximumFractionDigits: digits })
}

export function fmtMoney(value: unknown): string {
  const text = fmtNumber(value)
  return text === EMPTY ? text : `${text} 元`
}

export function fmtPct(rate: unknown, digits = 2): string {
  if (rate === null || rate === undefined || rate === '') return EMPTY
  const n = Number(rate)
  if (!Number.isFinite(n)) return EMPTY
  return `${(n * 100).toFixed(digits)}%`
}

export function fmtSignedPct(rate: unknown): string {
  if (rate === null || rate === undefined || rate === '') return EMPTY
  const n = Number(rate)
  if (!Number.isFinite(n)) return EMPTY
  return `${n > 0 ? '+' : ''}${(n * 100).toFixed(2)}%`
}

export function fmtSignedMoney(value: unknown): string {
  if (value === null || value === undefined || value === '') return EMPTY
  const n = Number(value)
  if (!Number.isFinite(n)) return EMPTY
  return `${n > 0 ? '+' : ''}${fmtNumber(n)} 元`
}

export function fmtTime(value: unknown): string {
  if (!value) return EMPTY
  const d = new Date(Number(value))
  if (Number.isNaN(d.getTime())) return EMPTY
  return d.toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false })
}

const DECISION_STATUS_LABEL: Record<string, string> = {
  OPEN: '待处理',
  ADOPTED: '已采纳',
  REJECTED: '已拒绝',
  EXPIRED: '已过期',
}

const EFFECT_LABEL: Record<string, string> = {
  PENDING: '待回看',
  IMPROVED: '改善',
  NO_CHANGE: '无变化',
  WORSENED: '恶化',
  INSUFFICIENT_DATA: '数据不足',
}

const SOURCE_LABEL: Record<string, string> = {
  NET_SALES_DROP: '净销售额下滑',
  REFUND_RATE_HIGH: '退款率偏高',
  NET_SALES_NEGATIVE: '净销售额为负',
  STOCK_SHORTAGE: '库存不足',
  STOCK_OVERSTOCK: '库存积压',
  REPLENISH: '补货',
}

const RISK_LABEL: Record<string, string> = {
  HIGH: '高风险',
  WARN: '关注',
  OK: '正常',
  OVERSTOCK: '积压',
}

export function decisionStatusLabel(status: unknown): string {
  return DECISION_STATUS_LABEL[String(status || '')] || String(status || EMPTY)
}

export function effectLabel(status: unknown): string {
  return EFFECT_LABEL[String(status || '')] || String(status || EMPTY)
}

export function sourceLabel(sourceType: unknown): string {
  return SOURCE_LABEL[String(sourceType || '')] || String(sourceType || EMPTY)
}

export function riskLabel(level: unknown): string {
  return RISK_LABEL[String(level || '')] || String(level || EMPTY)
}

export function decisionTagType(status: unknown): 'warning' | 'success' | 'info' | 'danger' {
  switch (status) {
    case 'OPEN': return 'warning'
    case 'ADOPTED': return 'success'
    case 'REJECTED': return 'info'
    case 'EXPIRED': return 'danger'
    default: return 'info'
  }
}

export function effectTagType(status: unknown): 'info' | 'success' | 'warning' | 'danger' {
  switch (status) {
    case 'IMPROVED': return 'success'
    case 'NO_CHANGE': return 'warning'
    case 'WORSENED': return 'danger'
    case 'INSUFFICIENT_DATA': return 'warning'
    default: return 'info'
  }
}

export function riskTagType(level: unknown): 'danger' | 'warning' | 'success' | 'info' {
  switch (level) {
    case 'HIGH': return 'danger'
    case 'WARN': return 'warning'
    case 'OVERSTOCK': return 'info'
    case 'OK': return 'success'
    default: return 'info'
  }
}

/** 叙事来源标识：ai 为真实模型生成，其余为规则模板降级。 */
export function narrativeBadge(view: BriefView | null | undefined): { text: string; type: 'success' | 'warning'; detail: string } {
  if (view && view.adviceMode === 'ai') {
    const detail = [view.model, view.elapsedMs ? `${view.elapsedMs} ms` : ''].filter(Boolean).join(' · ')
    return { text: 'AI 生成', type: 'success', detail }
  }
  return { text: '规则模板降级', type: 'warning', detail: String(view?.fallbackReason || '') }
}

export interface MetricCard {
  key: string
  label: string
  value: string
  unit: string
  hint: string
}

/** 将简报核心指标转换为指标卡；null 值统一显示为 —。 */
export function metricCards(metrics: BriefView | null | undefined): MetricCard[] {
  const m = metrics || {}
  return [
    { key: 'netSales', label: '净销售额', value: fmtNumber(m.netSales), unit: '元', hint: '支付金额 − 成功退款（支付批次口径）' },
    { key: 'paidAmount', label: '支付金额', value: fmtNumber(m.paidAmount), unit: '元', hint: `支付订单 ${m.paidOrders ?? 0} 单` },
    { key: 'refundAmount', label: '成功退款', value: fmtNumber(m.refundAmount), unit: '元', hint: '归属原订单支付期' },
    { key: 'refundRate', label: '退款率', value: fmtPct(m.refundRate), unit: '', hint: '成功退款 ÷ 支付金额' },
    { key: 'avgOrderValue', label: '客单价', value: fmtNumber(m.avgOrderValue), unit: '元/单', hint: '支付金额 ÷ 支付订单数' },
    { key: 'paidOrders', label: '支付订单', value: fmtNumber(m.paidOrders, 0), unit: '单', hint: '当日支付的订单数' },
    { key: 'purchaseAmount', label: '采购订单金额', value: fmtNumber(m.purchaseAmount), unit: '元', hint: '采购订单口径' },
    { key: 'availableStock', label: '快照可用库存', value: fmtNumber(m.availableStock, 0), unit: '件', hint: '同步时点库存快照' },
  ]
}

/** 店铺净销售额柱状图配置（ECharts option 的纯数据部分，便于测试）。 */
export function buildShopOption(topShops: BriefView[] | null | undefined) {
  const rows = (topShops || []).slice(0, 10)
  const labels = rows.map((row) => String(row.shopName || row.shopCode || EMPTY))
  const values = rows.map((row) => Number(row.netSales ?? 0))
  return {
    tooltip: { trigger: 'axis' },
    grid: { left: 12, right: 16, top: 24, bottom: 8, containLabel: true },
    xAxis: { type: 'category', data: labels, axisLabel: { fontSize: 11, rotate: labels.length > 5 ? 28 : 0, hideOverlap: true } },
    yAxis: { type: 'value', axisLabel: { fontSize: 11, formatter: '{value} 元' }, splitLine: { lineStyle: { color: '#eef0f3' } } },
    series: [{ name: '净销售额', type: 'bar', data: values, barMaxWidth: 32, itemStyle: { color: '#2c7a7b', borderRadius: [4, 4, 0, 0] } }],
  }
}

/** 把“后 N 日回看”结论转成一条可读摘要（决策列表使用）。 */
export function reviewSummary(decision: BriefView): string {
  const status = String(decision?.status || '')
  const effect = String(decision?.effectStatus || 'PENDING')
  if (status === 'OPEN') return '等待采纳或拒绝'
  if (status === 'REJECTED') return '已拒绝，不进入效果回看'
  if (status === 'EXPIRED') return '超过处理期限自动过期'
  if (effect === 'PENDING') {
    const reviewDate = decision?.reviewDate ? `，计划 ${decision.reviewDate} 回看` : ''
    return `已采纳${reviewDate}`
  }
  return decision?.effectConclusion ? String(decision.effectConclusion) : effectLabel(effect)
}