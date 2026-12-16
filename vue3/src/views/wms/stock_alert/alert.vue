<template>
  <div class="app-container">
    <el-form v-show="showSearch" :model="queryParams" size="small" :inline="true" label-width="72px">
      <el-form-item label="商品名称" prop="goodsName">
        <el-input v-model="queryParams.goodsName" placeholder="请输入商品名称" clearable @keyup.enter="handleQuery" />
      </el-form-item>
      <el-form-item label="商品编码" prop="goodsNo">
        <el-input v-model="queryParams.goodsNo" placeholder="请输入商品编码" clearable @keyup.enter="handleQuery" />
      </el-form-item>
      <el-form-item label="SKU编码" prop="skuCode">
        <el-input v-model="queryParams.skuCode" placeholder="请输入SKU编码" clearable @keyup.enter="handleQuery" />
      </el-form-item>
      <el-form-item label="仅看预警">
        <el-switch v-model="queryParams.onlyAlert" @change="handleQuery" />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" size="small" @click="handleQuery">
          <el-icon><Search /></el-icon>搜索
        </el-button>
        <el-button size="small" @click="resetQuery">
          <el-icon><Refresh /></el-icon>重置
        </el-button>
      </el-form-item>
    </el-form>

    <el-row :gutter="10" class="mb8">
      <RightToolbar :showSearch="showSearch" @queryTable="getList" />
    </el-row>

    <el-table v-loading="loading" :data="stockList">
      <el-table-column label="商品图片" align="center" width="90">
        <template #default="scope">
          <ImagePreview :src="scope.row.goodsImg" :width="50" :height="50" />
        </template>
      </el-table-column>
      <el-table-column label="商品名称" align="left" prop="goodsName" min-width="220" show-overflow-tooltip />
      <el-table-column label="商品编码" align="center" prop="goodsNo" min-width="130" show-overflow-tooltip />
      <el-table-column label="SKU编码" align="center" prop="skuCode" min-width="140" show-overflow-tooltip />
      <el-table-column label="SKU名" align="center" prop="skuName" min-width="120" show-overflow-tooltip />
      <el-table-column label="仓库" align="center" prop="warehouseName" min-width="120" show-overflow-tooltip />
      <el-table-column label="总库存" align="center" prop="totalNum" width="90" />
      <el-table-column label="可用库存" align="center" prop="usableNum" width="90" />
      <el-table-column label="预警阈值" align="center" width="100">
        <template #default="scope">{{ scope.row.alertQty ?? '-' }}</template>
      </el-table-column>
      <el-table-column label="预警状态" align="center" width="110">
        <template #default="scope">
          <el-tag v-if="scope.row.alerting" type="danger" size="small">库存不足</el-tag>
          <el-tag v-else-if="scope.row.alertQty !== null && scope.row.alertQty !== undefined" type="success" size="small">正常</el-tag>
          <el-tag v-else type="info" size="small">未设置</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" align="center" width="110" class-name="small-padding fixed-width">
        <template #default="scope">
          <el-button size="small" link type="primary" @click="handleDetail(scope.row)">库存详情</el-button>
        </template>
      </el-table-column>
    </el-table>

    <pagination v-show="total > 0" :total="total" v-model:page="queryParams.pageNum" v-model:limit="queryParams.pageSize" @pagination="getList" />

    <el-dialog title="库存批次详情" v-model="open" width="1050px" append-to-body>
      <el-table :data="detailList" border>
        <el-table-column label="序号" align="center" type="index" width="55" />
        <el-table-column label="批次号" prop="batchNum" min-width="150" />
        <el-table-column label="入库时间" prop="createTime" width="170">
          <template #default="scope">{{ parseTime(scope.row.createTime) }}</template>
        </el-table-column>
        <el-table-column label="入库数量" prop="originQty" align="center" width="90" />
        <el-table-column label="剩余数量" prop="currentQty" align="center" width="90" />
        <el-table-column label="仓位" prop="positionNum" min-width="100" />
        <el-table-column label="采购单价" prop="purPrice" align="center" width="100" />
        <el-table-column label="操作人" prop="createBy" width="120" />
      </el-table>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { Refresh, Search } from '@element-plus/icons-vue'
import { listCloudStockInventory } from '@/api/order/order'
import { parseTime } from '@/utils/zhijian'
import Pagination from '@/components/Pagination/index.vue'
import RightToolbar from '@/components/RightToolbar/index.vue'
import ImagePreview from '@/components/ImagePreview/index.vue'

interface StockRow {
  id?: number
  goodsName?: string
  goodsNo?: string
  goodsImg?: string
  skuCode?: string
  skuName?: string
  warehouseName?: string
  totalNum?: number
  usableNum?: number
  alertQty?: number | null
  alerting?: boolean
  detailList?: Record<string, any>[]
}

const loading = ref(true)
const showSearch = ref(true)
const total = ref(0)
const stockList = ref<StockRow[]>([])
const detailList = ref<Record<string, any>[]>([])
const open = ref(false)

const queryParams = reactive({
  pageNum: 1,
  pageSize: 10,
  goodsName: undefined as string | undefined,
  goodsNo: undefined as string | undefined,
  skuCode: undefined as string | undefined,
  onlyAlert: false,
})

async function getList() {
  loading.value = true
  try {
    const res: any = await listCloudStockInventory({ ...queryParams })
    stockList.value = res.rows || []
    total.value = Number(res.total || 0)
  } finally {
    loading.value = false
  }
}

function handleQuery() {
  queryParams.pageNum = 1
  getList()
}

function resetQuery() {
  queryParams.goodsName = undefined
  queryParams.goodsNo = undefined
  queryParams.skuCode = undefined
  queryParams.onlyAlert = false
  handleQuery()
}

function handleDetail(row: StockRow) {
  detailList.value = row.detailList || []
  open.value = true
}

onMounted(getList)
</script>