<template>
  <div :class="{ hidden: hidden }" class="pagination-container">
    <el-pagination
      :background="background"
      :current-page="currentPage"
      :page-size="pageSize"
      :layout="layout"
      :page-sizes="pageSizes"
      :pager-count="pagerCount"
      :total="total"
      v-bind="$attrs"
      @size-change="handleSizeChange"
      @current-change="handleCurrentChange"
    />
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'

const props = withDefaults(defineProps<{
  total: number
  page?: number
  limit?: number
  pageSizes?: number[]
  pagerCount?: number
  layout?: string
  background?: boolean
  autoScroll?: boolean
  hidden?: boolean
}>(), {
  page: 1,
  limit: 20,
  pageSizes: () => [10, 20, 30, 50],
  pagerCount: document.body.clientWidth < 992 ? 5 : 7,
  layout: 'total, sizes, prev, pager, next, jumper',
  background: true,
  autoScroll: true,
  hidden: false
})

const emit = defineEmits<{
  (e: 'pagination', value: { page: number; limit: number }): void
  (e: 'update:page', value: number): void
  (e: 'update:limit', value: number): void
}>()

const currentPage = computed({
  get: () => props.page,
  set: (val: number) => emit('update:page', val)
})
const pageSize = computed({
  get: () => props.limit,
  set: (val: number) => emit('update:limit', val)
})

function handleSizeChange(val: number) {
  const page = (props.page - 1) * val >= props.total ? 1 : props.page
  emit('update:limit', val)
  if (page !== props.page) emit('update:page', page)
  emit('pagination', { page, limit: val })
  if (props.autoScroll) document.querySelector('.app-main')?.scrollTo({ top: 0, behavior: 'smooth' })
}

function handleCurrentChange(val: number) {
  if (val === props.page) return
  emit('update:page', val)
  emit('pagination', { page: val, limit: props.limit })
  if (props.autoScroll) document.querySelector('.app-main')?.scrollTo({ top: 0, behavior: 'smooth' })
}
</script>

<style scoped>
.pagination-container {
  background: #fff;
  padding: 32px 16px;
}
.pagination-container.hidden {
  display: none;
}
</style>
