<template>
  <main class="insight" v-loading="loading">
    <header>
      <div>
        <span class="eyebrow">AI ERP · 主动经营分析</span>
        <h1>决策建议追踪</h1>
        <p>每条建议都记录基线快照；采纳后由定时任务或“立即回看”在最新快照上计算后 3 日效果，判断改善、无变化或恶化。拒绝与过期不占用回看。</p>
      </div>
      <div class="actions">
        <el-button @click="reload">刷新</el-button>
        <el-button type="primary" :disabled="!canManage" :loading="reviewing" @click="reviewNow">立即回看（强制）</el-button>
      </div>
    </header>

    <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" />
    <el-alert v-if="!canRead" title="当前账号没有决策追踪读取权限（需要 insight:decision:read 或 data:center:read）。" type="warning" :closable="false" show-icon />

    <section class="panel">
      <div class="filters">
        <label>状态</label>
        <el-select v-model="status" clearable placeholder="全部状态" style="width: 150px" @change="search">
          <el-option v-for="(label, key) in decisionStatuses" :key="key" :value="key" :label="label" />
        </el-select>
        <label>来源</label>
        <el-select v-model="sourceType" clearable placeholder="全部来源" style="width: 170px" @change="search">
          <el-option v-for="(label, key) in sourceTypes" :key="key" :value="key" :label="label" />
        </el-select>
        <span class="muted">共 {{ total }} 条建议</span>
      </div>

      <el-table :data="rows" empty-text="暂无决策建议，请先在“每日经营简报”中生成简报">
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column label="来源" width="120">
          <template #default="{ row }"><el-tag type="warning" effect="plain">{{ sourceLabel(row.sourceType) }}</el-tag></template>
        </el-table-column>
        <el-table-column label="建议" min-width="260">
          <template #default="{ row }">
            <div class="title">{{ row.title }}</div>
            <div class="muted">{{ row.suggestedAction }}</div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="96">
          <template #default="{ row }"><el-tag :type="decisionTagType(row.status)">{{ decisionStatusLabel(row.status) }}</el-tag></template>
        </el-table-column>
        <el-table-column label="效果" width="150">
          <template #default="{ row }">
            <el-tag v-if="row.status === 'ADOPTED'" :type="effectTagType(row.effectStatus)">{{ effectLabel(row.effectStatus) }}</el-tag>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
        <el-table-column label="回看日期" width="110">
          <template #default="{ row }">{{ row.reviewDate || '—' }}</template>
        </el-table-column>
        <el-table-column label="摘要" min-width="220">
          <template #default="{ row }">{{ reviewSummary(row) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="190" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
            <template v-if="row.status === 'OPEN'">
              <el-button link type="success" :disabled="!canManage" @click="decide(row, 'adopt')">采纳</el-button>
              <el-button link type="danger" :disabled="!canManage" @click="decide(row, 'reject')">拒绝</el-button>
            </template>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination
        v-model:current-page="page"
        :page-size="size"
        :total="total"
        layout="total, prev, pager, next"
        @current-change="load"
      />
    </section>

    <el-drawer v-model="drawer" title="决策建议详情" size="52%">
      <template v-if="current">
        <h3>{{ current.title }}</h3>
        <p class="detail">{{ current.detail }}</p>
        <el-descriptions :column="2" border>
          <el-descriptions-item label="来源">{{ sourceLabel(current.sourceType) }}</el-descriptions-item>
          <el-descriptions-item label="对象">{{ current.targetType }} {{ current.targetKey || '' }}</el-descriptions-item>
          <el-descriptions-item label="状态">{{ decisionStatusLabel(current.status) }}</el-descriptions-item>
          <el-descriptions-item label="效果">{{ effectLabel(current.effectStatus) }}</el-descriptions-item>
          <el-descriptions-item label="创建日期">{{ current.createdDate }}</el-descriptions-item>
          <el-descriptions-item label="回看日期">{{ current.reviewDate || '—' }}</el-descriptions-item>
          <el-descriptions-item label="备注" :span="2">{{ current.note || '—' }}</el-descriptions-item>
          <el-descriptions-item label="效果结论" :span="2">{{ current.effectConclusion || '—' }}</el-descriptions-item>
        </el-descriptions>
        <h3>建议动作</h3>
        <p class="detail">{{ current.suggestedAction }}</p>
        <h3>基线快照</h3>
        <pre>{{ pretty(current.baseline) }}</pre>
        <h3>回看结果</h3>
        <pre>{{ pretty(current.after) }}</pre>
      </template>
    </el-drawer>
  </main>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adoptDecision, listDecisions, rejectDecision, reviewDecisions } from '@/api/insight'
import { useUserStore } from '@/store/modules/user'
import {
  decisionStatusLabel, decisionTagType, effectLabel, effectTagType, reviewSummary, sourceLabel,
} from '@/utils/insightFormat'

const user = useUserStore()
const canRead = computed(() => has('insight:decision:read') || has('data:center:read'))
const canManage = computed(() => has('insight:decision:manage') || has('data:center:manage'))

const decisionStatuses = { OPEN: '待处理', ADOPTED: '已采纳', REJECTED: '已拒绝', EXPIRED: '已过期' }
const sourceTypes = {
  NET_SALES_DROP: '净销售额下滑', REFUND_RATE_HIGH: '退款率偏高', NET_SALES_NEGATIVE: '净销售额为负',
  STOCK_SHORTAGE: '库存不足', STOCK_OVERSTOCK: '库存积压',
}
const status = ref(''), sourceType = ref('')
const page = ref(1), size = 10, total = ref(0)
const rows = ref<any[]>([])
const loading = ref(false), reviewing = ref(false), error = ref('')
const drawer = ref(false), current = ref<any>(null)

function has(permission: string) {
  const permissions = user.permissions || []
  return permissions.includes('*:*:*') || permissions.includes(permission)
}
function pretty(value: unknown) { return value == null ? '—' : JSON.stringify(value, null, 2) }
async function safe(action: () => Promise<void>) {
  try { error.value = ''; await action() } catch (e: any) { error.value = e?.message || '请求失败' }
}
async function load() {
  loading.value = true
  await safe(async () => {
    const data = await listDecisions({ status: status.value || undefined, sourceType: sourceType.value || undefined, page: page.value, size })
    rows.value = data.rows || []
    total.value = Number(data.total || 0)
  })
  loading.value = false
}
async function search() { page.value = 1; await load() }
async function reload() { await load() }

async function decide(row: any, action: 'adopt' | 'reject') {
  try {
    const { value } = await ElMessageBox.prompt(
      action === 'adopt' ? `确认采纳「${row.title}」？可填写处理备注（可选）。` : `确认拒绝「${row.title}」？可填写原因（可选）。`,
      action === 'adopt' ? '采纳决策建议' : '拒绝决策建议',
      { confirmButtonText: action === 'adopt' ? '采纳' : '拒绝', cancelButtonText: '取消', inputPlaceholder: '备注（可选，最多 500 字）', inputValidator: (v: string) => !v || v.length <= 500 || '备注最多 500 字' },
    )
    if (action === 'adopt') await adoptDecision(row.id, value || ''); else await rejectDecision(row.id, value || '')
    ElMessage.success(action === 'adopt' ? '已采纳，系统将在回看日核对最新快照效果' : '已拒绝该建议')
    if (current.value?.id === row.id) current.value = null
    await reload()
  } catch (e: any) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(e?.message || '操作失败')
  }
}

async function reviewNow() {
  reviewing.value = true
  await safe(async () => {
    const r = await reviewDecisions(true)
    ElMessage.success(`回看完成：尝试 ${r.attempted} 条，已回看 ${r.reviewed} 条（改善 ${r.improved} / 无变化 ${r.noChange} / 恶化 ${r.worsened} / 数据不足 ${r.insufficient}），顺延 ${r.deferred} 条`)
    await reload()
  })
  reviewing.value = false
}

function openDetail(row: any) { current.value = row; drawer.value = true }

onMounted(load)
</script>

<style scoped>
.insight { padding: 28px; color: #203247; background: #f5f7fa; min-height: 100vh; }
header { display: flex; align-items: center; justify-content: space-between; gap: 20px; flex-wrap: wrap; }
.eyebrow { color: #286b73; font-weight: 600; letter-spacing: 2px; }
h1 { font-size: 26px; margin: 12px 0; }
p { color: #64748b; line-height: 1.7; }
.muted { color: #64748b; font-size: 13px; }
.actions { display: flex; gap: 10px; }
.panel { background: #fff; border: 1px solid #e5eaf0; border-radius: 12px; padding: 20px; margin-top: 18px; }
.filters { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; margin-bottom: 14px; }
.title { font-weight: 600; }
.detail { color: #334155; }
.el-pagination { margin-top: 14px; }
pre { white-space: pre-wrap; overflow-wrap: anywhere; font-size: 12px; line-height: 1.7; background: #f8fafc; border-radius: 8px; padding: 12px; }
@media (max-width: 900px) { .insight { padding: 12px; } }
</style>