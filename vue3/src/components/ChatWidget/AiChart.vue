<template>
  <div class="ai-chart">
    <div class="ai-chart-head">
      <strong>{{ spec.title }}</strong>
      <span v-if="spec.subtitle">{{ spec.subtitle }}</span>
    </div>
    <div ref="chartEl" class="ai-chart-canvas" role="img" :aria-label="spec.title" />
    <div v-if="spec.source" class="ai-chart-source">数据来源：{{ spec.source }}</div>
  </div>
</template>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts'
import type { ECharts, EChartsOption } from 'echarts'
import type { ChatChartSpec } from '@/api/ai/chat'

const props = defineProps<{ spec: ChatChartSpec }>()
const chartEl = ref<HTMLElement>()
let chart: ECharts | null = null
let observer: ResizeObserver | null = null
const colors = ['#409eff', '#67c23a', '#f56c6c', '#e6a23c']

function buildOption(): EChartsOption {
  const unit = props.spec.unit || ''
  const isBar = props.spec.type === 'bar'
  const labels = props.spec.xAxis || []
  const series = (props.spec.series || []).map((item, index) => ({
    name: item.name,
    type: isBar ? 'bar' as const : 'line' as const,
    data: item.data || [],
    smooth: !isBar,
    symbolSize: 5,
    barMaxWidth: 28,
    connectNulls: true,
    areaStyle: !isBar && index === 0 ? { opacity: 0.08 } : undefined,
    label: isBar ? { show: labels.length <= 8, position: 'top' as const, fontSize: 10 } : undefined,
    emphasis: { focus: 'series' as const }
  }))
  return {
    color: colors,
    tooltip: {
      trigger: 'axis',
      confine: true,
      valueFormatter: (value) => `${value ?? '-'}${unit ? ` ${unit}` : ''}`
    },
    legend: { top: 0, itemWidth: 12, itemHeight: 8, textStyle: { fontSize: 11 } },
    grid: { left: 10, right: 14, top: 36, bottom: 10, containLabel: true },
    xAxis: {
      type: 'category',
      data: labels,
      boundaryGap: isBar,
      axisLabel: { fontSize: 10, rotate: labels.length > 7 ? 32 : 0, hideOverlap: true },
      axisTick: { show: false }
    },
    yAxis: {
      type: 'value',
      axisLabel: {
        fontSize: 10,
        formatter: (value: number) => `${value}${unit === '元' ? '元' : ''}`
      },
      splitLine: { lineStyle: { color: '#eef0f3' } }
    },
    series
  }
}

function render() {
  if (!chartEl.value) return
  if (!chart) chart = echarts.init(chartEl.value)
  chart.setOption(buildOption(), true)
}

onMounted(() => {
  render()
  if (typeof ResizeObserver !== 'undefined' && chartEl.value) {
    observer = new ResizeObserver(() => chart?.resize())
    observer.observe(chartEl.value)
  }
})
watch(() => props.spec, () => { void nextTick(render) }, { deep: true })
onBeforeUnmount(() => {
  observer?.disconnect()
  observer = null
  chart?.dispose()
  chart = null
})
</script>

<style scoped>
.ai-chart {
  margin-top: 6px;
  padding: 10px 10px 8px;
  border: 1px solid #e4e7ed;
  border-radius: 10px;
  background: #fff;
}
.ai-chart-head { display: flex; flex-direction: column; gap: 2px; margin-bottom: 4px; }
.ai-chart-head strong { font-size: 13px; color: #263446; }
.ai-chart-head span { font-size: 11px; color: #909399; line-height: 1.4; }
.ai-chart-canvas { width: 100%; height: 220px; }
.ai-chart-source { margin-top: 2px; font-size: 10px; color: #a8abb2; text-align: right; }
</style>