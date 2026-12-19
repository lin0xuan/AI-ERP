<template>
  <main class="insight" v-loading="loading">
    <header>
      <div>
        <span class="eyebrow">AI ERP · 主动经营分析</span>
        <h1>每日经营简报</h1>
        <p>指标来自数据中台已发布快照；归因、补货与行动建议为确定性规则计算，AI 只负责组织叙事且数字受白名单校验，失败自动降级为规则模板。</p>
      </div>
      <el-button @click="reload">刷新</el-button>
    </header>

    <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" />

    <section class="filters">
      <label>日期</label>
      <el-date-picker v-model="date" type="date" value-format="YYYY-MM-DD" :clearable="false" style="width: 160px" />
      <label>店铺</label>
      <el-input v-model="shop" placeholder="统一店铺编码，留空全域" clearable style="width: 210px" />
      <label>快照批次</label>
      <el-input v-model="batch" placeholder="留空使用最新已发布快照" clearable style="width: 210px" />
      <el-button type="primary" :disabled="!canRead" @click="loadBrief(false)">查询简报</el-button>
      <el-button type="success" :disabled="!canGenerate" :loading="generating" @click="loadBrief(true)">
        {{ generating ? '正在生成简报与 AI 叙事…' : '生成简报' }}
      </el-button>
    </section>
    <el-alert v-if="!canRead" title="当前账号没有经营分析读取权限（需要 insight:brief:read 或 data:center:read）。" type="warning" :closable="false" show-icon />

    <el-empty v-if="!view && !loading" description="该日期还没有经营简报。选择日期后点击“生成简报”，系统会计算指标、归因、补货与建议，并尝试 AI 叙事。" />

    <template v-if="view">
      <!-- 叙事 -->
      <section class="panel narrative-panel">
        <div class="section-heading">
          <div>
            <h2>经营简报叙事</h2>
            <p>
              日期 {{ view.briefDate }} · 店铺 {{ view.shopCode || '全域' }} · 快照 {{ shortBatch(view.batchId) }} · 生成时间 {{ fmtTime(view.createdTime) }}
            </p>
          </div>
          <div class="badges">
            <el-tag :type="badge.type" effect="dark">{{ badge.text }}</el-tag>
            <el-tag v-if="badge.detail" type="info" effect="plain">{{ badge.detail }}</el-tag>
            <el-tag v-if="view.status === 'FALLBACK'" type="warning" effect="plain">降级原因：{{ view.fallbackReason || '未知' }}</el-tag>
          </div>
        </div>
        <pre class="narrative">{{ view.narrative || '（无叙事文本）' }}</pre>
        <p v-if="generateNote" class="generate-note">{{ generateNote }}</p>
      </section>

      <!-- 核心指标 -->
      <section class="panel">
        <h2>核心指标</h2>
        <div class="cards">
          <el-card v-for="card in cards" :key="card.key" shadow="never">
            <span>{{ card.label }}</span>
            <strong>{{ card.value }}</strong>
            <small>{{ card.unit }} · {{ card.hint }}</small>
          </el-card>
        </div>
      </section>

      <!-- 环比对比 -->
      <section class="panel" v-if="data.dayOverDay">
        <h2>环比对比</h2>
        <p>较前一日（{{ data.dayOverDay.previousDate }}）；前 7 日日均净销售额 {{ fmtNumber(data.vsPrev7Days?.previous7AvgNetSales) }} 元，当日较其 <b>{{ fmtSignedPct(data.vsPrev7Days?.netSalesChangeRate) }}</b>。</p>
        <el-table :data="data.dayOverDay.comparison?.changes || []">
          <el-table-column prop="label" label="指标" width="150" />
          <el-table-column label="前一日"><template #default="{ row }">{{ fmtMetric(row.unit, row.previous) }}</template></el-table-column>
          <el-table-column label="当日"><template #default="{ row }">{{ fmtMetric(row.unit, row.current) }}</template></el-table-column>
          <el-table-column label="变化"><template #default="{ row }">{{ fmtMetric(row.unit, row.delta, true) }}</template></el-table-column>
          <el-table-column label="变化率"><template #default="{ row }">{{ fmtSignedPct(row.changeRate) }}</template></el-table-column>
        </el-table>
      </section>

      <!-- 店铺 -->
      <section class="panel" v-if="(data.topShops || []).length">
        <h2>店铺净销售额</h2>
        <div ref="chartEl" class="chart" role="img" aria-label="店铺净销售额柱状图" />
        <el-table :data="data.topShops">
          <el-table-column label="店铺"><template #default="{ row }">{{ row.shopName || row.shopCode }}</template></el-table-column>
          <el-table-column label="净销售额"><template #default="{ row }">{{ fmtMoney(row.netSales) }}</template></el-table-column>
          <el-table-column label="支付金额"><template #default="{ row }">{{ fmtMoney(row.paidAmount) }}</template></el-table-column>
          <el-table-column label="成功退款"><template #default="{ row }">{{ fmtMoney(row.refundAmount) }}</template></el-table-column>
        </el-table>
        <p v-if="(data.shopMovers || []).length">
          环比变动最大的店铺：
          <el-tag v-for="m in data.shopMovers" :key="m.shopCode" type="info" effect="plain" class="mover-tag">
            {{ m.shopName || m.shopCode }} {{ fmtSignedMoney(m.delta) }}
          </el-tag>
        </p>
      </section>

      <!-- 异常与归因 -->
      <section class="panel">
        <h2>异常与归因 <small>（共 {{ data.anomalyTotal ?? 0 }} 项）</small></h2>
        <el-empty v-if="!(data.anomalies || []).length" description="当日未触发异常规则（净销售额下滑、退款率偏高、净销售额为负）" :image-size="60" />
        <div v-for="(anomaly, idx) in data.anomalies || []" :key="anomaly.type + idx" class="anomaly-block">
          <div class="anomaly-head">
            <el-tag :type="severityTag(anomaly.severity)" effect="dark">{{ anomaly.severity }}</el-tag>
            <strong>{{ anomaly.title }}</strong>
            <span class="muted">{{ anomaly.message }}</span>
          </div>
          <template v-for="attr in attributionsFor(anomaly.type)" :key="attr.type + attr.from">
            <p class="conclusion">{{ attr.conclusion }}</p>
            <p class="muted">
              区间 {{ attr.from }} 至 {{ attr.to }}（基期 {{ attr.previousFrom }} 至 {{ attr.previousTo }}）：
              净销售额变化 {{ fmtSignedMoney(attr.delta?.netSales) }}（{{ fmtSignedPct(attr.delta?.netSalesChangeRate) }}），
              其中支付金额变化 {{ fmtSignedMoney(attr.delta?.paidAmount) }}，成功退款变化 {{ fmtSignedMoney(attr.delta?.refundAmount) }}。
            </p>
            <el-row :gutter="16">
              <el-col :xs="24" :md="12">
                <h3>店铺驱动</h3>
                <el-table :data="attr.byShop || []" size="small">
                  <el-table-column label="店铺"><template #default="{ row }">{{ row.name || row.key }}</template></el-table-column>
                  <el-table-column label="基期"><template #default="{ row }">{{ fmtMoney(row.previous) }}</template></el-table-column>
                  <el-table-column label="当期"><template #default="{ row }">{{ fmtMoney(row.current) }}</template></el-table-column>
                  <el-table-column label="变化"><template #default="{ row }">{{ fmtSignedMoney(row.delta) }}</template></el-table-column>
                  <el-table-column label="贡献度"><template #default="{ row }">{{ fmtSignedPct(row.contributionPct) }}</template></el-table-column>
                </el-table>
              </el-col>
              <el-col :xs="24" :md="12">
                <h3>SKU 驱动</h3>
                <el-table :data="attr.bySku || []" size="small">
                  <el-table-column label="SKU"><template #default="{ row }">{{ row.name || row.key }}</template></el-table-column>
                  <el-table-column label="基期"><template #default="{ row }">{{ fmtMoney(row.previous) }}</template></el-table-column>
                  <el-table-column label="当期"><template #default="{ row }">{{ fmtMoney(row.current) }}</template></el-table-column>
                  <el-table-column label="变化"><template #default="{ row }">{{ fmtSignedMoney(row.delta) }}</template></el-table-column>
                  <el-table-column label="销量变化"><template #default="{ row }">{{ row.qtyDelta ?? '—' }}</template></el-table-column>
                </el-table>
              </el-col>
            </el-row>
            <p v-if="attr.refundStructure" class="muted">
              退款率结构：量效应 {{ fmtSignedPct(attr.refundStructure.volumeEffect) }}，分母效应 {{ fmtSignedPct(attr.refundStructure.denominatorEffect) }}。
            </p>
          </template>
        </div>
      </section>

      <!-- 库存风险与补货 -->
      <section class="panel">
        <h2>库存预警与补货建议 <small>（近 {{ data.stockRisks?.periodDays ?? 7 }} 天销量 {{ data.stockRisks?.unitsSold ?? 0 }} 件；在途采购按 0 处理）</small></h2>
        <h3>缺货 / 低库存（预计可售 &lt; 7 天）</h3>
        <el-table :data="data.stockRisks?.shortage || []" empty-text="没有缺货风险 SKU">
          <el-table-column prop="skuCode" label="SKU" />
          <el-table-column prop="availableStock" label="可用库存" width="95" />
          <el-table-column prop="soldQty" label="窗口销量" width="95" />
          <el-table-column label="日均销量"><template #default="{ row }">{{ fmtNumber(row.avgDailySales, 4) }}</template></el-table-column>
          <el-table-column label="预计可售"><template #default="{ row }">{{ fmtNumber(row.daysOfStock, 1) }} 天</template></el-table-column>
          <el-table-column label="风险"><template #default="{ row }"><el-tag :type="riskTagType(row.riskLevel)">{{ riskLabel(row.riskLevel) }}</el-tag></template></el-table-column>
          <el-table-column prop="suggestedQty" label="建议补货" width="95" />
          <el-table-column prop="ruleSource" label="参数来源" width="110" />
        </el-table>
        <h3>积压（预计可售 &gt; 60 天）</h3>
        <el-table :data="data.stockRisks?.overstock || []" empty-text="没有积压风险 SKU">
          <el-table-column prop="skuCode" label="SKU" />
          <el-table-column prop="availableStock" label="可用库存" width="95" />
          <el-table-column prop="soldQty" label="窗口销量" width="95" />
          <el-table-column label="预计可售"><template #default="{ row }">{{ fmtNumber(row.daysOfStock, 1) }} 天</template></el-table-column>
          <el-table-column label="风险"><template #default="{ row }"><el-tag :type="riskTagType(row.riskLevel)">{{ riskLabel(row.riskLevel) }}</el-tag></template></el-table-column>
        </el-table>
      </section>

      <!-- 行动建议 / 决策追踪 -->
      <section class="panel">
        <div class="section-heading">
          <div>
            <h2>行动建议与决策追踪</h2>
            <p>采纳或拒绝会写入决策记录；采纳后按配置周期（默认 7 天）在最新快照上回看效果，不涉及任何真实业务单据写入。</p>
          </div>
          <el-button link type="primary" @click="goDecisions">查看全部决策 →</el-button>
        </div>
        <el-empty v-if="!(data.suggestions || []).length" description="当日没有需要跟进的建议" :image-size="60" />
        <el-card v-for="s in data.suggestions || []" :key="s.sourceType + (s.targetKey || '')" shadow="never" class="suggestion">
          <div class="suggestion-head">
            <el-tag type="warning" effect="plain">{{ sourceLabel(s.sourceType) }}</el-tag>
            <strong>{{ s.title }}</strong>
            <el-tag v-if="s.decisionStatus" :type="decisionTagType(s.decisionStatus)">{{ decisionStatusLabel(s.decisionStatus) }}</el-tag>
            <el-tag v-else type="info" effect="plain">未入库</el-tag>
            <el-tag v-if="s.decisionStatus === 'ADOPTED'" :type="effectTagType(s.effectStatus)">{{ effectLabel(s.effectStatus) }}</el-tag>
            <span class="spacer" />
            <template v-if="s.decisionId && s.decisionStatus === 'OPEN'">
              <el-button type="primary" size="small" :disabled="!canManage" @click="decide(s.decisionId, 'adopt', s.title)">采纳</el-button>
              <el-button size="small" :disabled="!canManage" @click="decide(s.decisionId, 'reject', s.title)">拒绝</el-button>
            </template>
          </div>
          <p>{{ s.detail }}</p>
          <p class="action">建议动作：{{ s.suggestedAction }}</p>
        </el-card>
      </section>

      <!-- 数据质量 -->
      <section class="panel" v-if="data.dataQuality">
        <h2>数据质量与口径</h2>
        <p>
          快照批次 {{ data.dataQuality.snapshotBatchId }} · 映射版本 {{ data.dataQuality.mappingVersion ?? '—' }} · 质量问题 {{ data.dataQuality.issueCount ?? 0 }} 个 · 隔离行 {{ data.dataQuality.excludedRows ?? 0 }} 条 · 币种 {{ data.currency }}（{{ data.metricVersion }}）。
        </p>
        <ul>
          <li v-for="(note, idx) in data.notes || []" :key="idx">{{ note }}</li>
        </ul>
      </section>
    </template>
  </main>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as echarts from 'echarts'
import type { ECharts } from 'echarts'
import { adoptDecision, generateBrief, getBrief, rejectDecision } from '@/api/insight'
import { useUserStore } from '@/store/modules/user'
import {
  buildShopOption, decisionStatusLabel, decisionTagType, effectLabel, effectTagType, fmtMoney, fmtNumber, fmtPct,
  fmtSignedMoney, fmtSignedPct, fmtTime, metricCards, narrativeBadge, riskLabel, riskTagType, sourceLabel,
} from '@/utils/insightFormat'

const route = useRoute()
const router = useRouter()
const user = useUserStore()
const canRead = computed(() => has('insight:brief:read') || has('data:center:read'))
const canGenerate = computed(() => has('insight:brief:generate') || has('data:center:manage'))
const canManage = computed(() => has('insight:decision:manage') || has('data:center:manage'))

const today = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date())
const date = ref<string>(typeof route.query.date === 'string' && route.query.date ? route.query.date : today)
const shop = ref<string>(typeof route.query.shop === 'string' ? route.query.shop : '')
const batch = ref('')
const loading = ref(false), generating = ref(false), error = ref('')
const view = ref<any>(null)
const generateNote = ref('')
const chartEl = ref<HTMLElement>()
let chart: ECharts | null = null
let observer: ResizeObserver | null = null

const data = computed<any>(() => view.value?.data || {})
const cards = computed(() => metricCards(data.value.metrics))
const badge = computed(() => narrativeBadge(view.value))

function has(permission: string) {
  const permissions = user.permissions || []
  return permissions.includes('*:*:*') || permissions.includes(permission)
}
function shortBatch(id: unknown) { return id ? String(id).slice(0, 8) : '—' }
function severityTag(level: unknown) { return level === 'HIGH' ? 'danger' : level === 'WARN' ? 'warning' : 'info' }
function fmtMetric(unit: string, value: unknown, signed = false) {
  if (value === null || value === undefined) return '—'
  if (unit === '小数') return signed ? fmtSignedPct(value) : fmtPct(value)
  if (unit === '单' || unit === '件') return `${fmtNumber(value, 0)} ${unit}`
  return signed ? fmtSignedMoney(value) : fmtMoney(value)
}
function attributionsFor(type: string) {
  return (data.value.attributions || []).filter((item: any) => item.type === type)
}

async function safe(action: () => Promise<void>) {
  try { error.value = ''; await action() } catch (e: any) { error.value = e?.message || '请求失败' }
}

async function loadBrief(generate: boolean) {
  if (!date.value) { ElMessage.warning('请选择日期'); return }
  const query = { date: date.value, shop: shop.value.trim(), batch: batch.value.trim() || undefined }
  if (generate) { generating.value = true; generateNote.value = '' } else { loading.value = true }
  await safe(async () => {
    const result = generate ? await generateBrief(query) : await getBrief(query)
    if (result?.status === 'EMPTY') {
      view.value = null
      ElMessage.warning(result.message || '该日期没有有效业务数据，未生成简报')
      return
    }
    view.value = result
    if (generate) {
      const created = result?.generated ? '已生成新简报' : '已存在同批次简报，直接返回'
      const decisions = result?.decisionResult ? `，新增决策建议 ${result.decisionResult.created} 条` : ''
      const alerts = result?.alertsPublished ? `，推送通知 ${result.alertsPublished} 条` : ''
      generateNote.value = `${created}${decisions}${alerts}；叙事来源：${result?.adviceMode === 'ai' ? 'AI 模型' : '规则模板'}。`
      ElMessage.success(created)
    }
    await nextTick()
    renderChart()
  })
  loading.value = false
  generating.value = false
}

function renderChart() {
  const shops = data.value.topShops || []
  if (!chartEl.value || !shops.length) return
  if (chart && chart.getDom() !== chartEl.value) { chart.dispose(); chart = null; observer?.disconnect(); observer = null }
  if (!chart) {
    chart = echarts.init(chartEl.value)
    if (typeof ResizeObserver !== 'undefined') {
      observer = new ResizeObserver(() => chart?.resize())
      observer.observe(chartEl.value)
    }
  }
  chart.setOption(buildShopOption(shops), true)
}

async function decide(id: number, action: 'adopt' | 'reject', title: string) {
  try {
    const { value } = await ElMessageBox.prompt(
      action === 'adopt' ? `确认采纳建议「${title}」？可填写处理备注（可选）。` : `确认拒绝建议「${title}」？可填写原因（可选）。`,
      action === 'adopt' ? '采纳决策建议' : '拒绝决策建议',
      { confirmButtonText: action === 'adopt' ? '采纳' : '拒绝', cancelButtonText: '取消', inputPlaceholder: '备注（可选，最多 500 字）', inputValidator: (v: string) => !v || v.length <= 500 || '备注最多 500 字' },
    )
    if (action === 'adopt') await adoptDecision(id, value || ''); else await rejectDecision(id, value || '')
    ElMessage.success(action === 'adopt' ? '已采纳，系统将在回看日核对最新快照效果' : '已拒绝该建议')
    await loadBrief(false)
  } catch (e: any) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(e?.message || '操作失败')
  }
}
function goDecisions() { router.push({ path: '/insight/decisions' }) }
async function reload() { await loadBrief(false) }

onMounted(() => { void loadBrief(false) })
watch(() => data.value.topShops, async () => { await nextTick(); renderChart() }, { deep: true })
onBeforeUnmount(() => { observer?.disconnect(); observer = null; chart?.dispose(); chart = null })
</script>

<style scoped>
.insight { padding: 28px; color: #203247; background: #f5f7fa; min-height: 100vh; }
header, .section-heading, .badges, .suggestion-head { display: flex; align-items: center; justify-content: space-between; gap: 14px; flex-wrap: wrap; }
.eyebrow { color: #286b73; font-weight: 600; letter-spacing: 2px; }
h1 { font-size: 26px; margin: 12px 0; } h2 { font-size: 18px; margin: 0 0 10px; } h2 small, .muted { color: #64748b; font-weight: 400; }
h3 { font-size: 14px; margin: 16px 0 8px; color: #334155; }
p { color: #64748b; line-height: 1.7; margin: 6px 0; }
.filters { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; margin: 20px 0; }
.panel { background: #fff; border: 1px solid #e5eaf0; border-radius: 12px; padding: 20px; margin-bottom: 18px; }
.narrative-panel { border-left: 4px solid #2c7a7b; }
.narrative { white-space: pre-wrap; overflow-wrap: anywhere; font-family: inherit; line-height: 1.85; background: #f8fafc; border-radius: 8px; padding: 14px 16px; margin: 12px 0 0; }
.generate-note { color: #2c7a7b; }
.cards { display: grid; grid-template-columns: repeat(auto-fit, minmax(170px, 1fr)); gap: 14px; }
.cards strong { display: block; font-size: 24px; margin: 10px 0 4px; color: #12666b; }
.cards small { color: #94a3b8; font-size: 12px; line-height: 1.5; }
.chart { width: 100%; height: 240px; margin-bottom: 10px; }
.mover-tag { margin: 2px 6px 2px 0; }
.anomaly-block { border: 1px solid #eef0f3; border-radius: 10px; padding: 14px; margin-bottom: 12px; }
.anomaly-head { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.conclusion { color: #1f2937; line-height: 1.75; }
.suggestion { margin-bottom: 12px; background: #fbfcfd; }
.suggestion .spacer { flex: 1; }
.suggestion .action { color: #0f766e; }
ul { margin: 8px 0 0; padding-left: 20px; color: #64748b; line-height: 1.8; }
@media (max-width: 900px) { .insight { padding: 12px; } }
</style>