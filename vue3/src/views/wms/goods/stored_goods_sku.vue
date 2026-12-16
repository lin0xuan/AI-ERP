<template>
  <div class="app-container">
    <el-form v-show="showSearch" :model="queryParams" size="small" :inline="true" label-width="72px">
      <el-form-item label="商品名称" prop="goodsName">
        <el-input v-model="queryParams.goodsName" placeholder="请输入商品名称" clearable @keyup.enter="handleQuery" />
      </el-form-item>
      <el-form-item label="SKU编码" prop="skuCode">
        <el-input v-model="queryParams.skuCode" placeholder="请输入SKU编码" clearable @keyup.enter="handleQuery" />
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
      <el-table-column label="仓库" align="center" prop="warehouseName" min-width="120" show-overflow-tooltip />
      <el-table-column label="商品名称" align="left" prop="goodsName" min-width="200" show-overflow-tooltip />
      <el-table-column label="商品编码" align="center" prop="goodsNo" min-width="130" show-overflow-tooltip />
      <el-table-column label="SKU编码" align="center" prop="skuCode" min-width="140" show-overflow-tooltip />
      <el-table-column label="SKU名" align="center" prop="skuName" min-width="110" show-overflow-tooltip />
      <el-table-column label="可用库存" align="center" prop="usableNum" width="90" />
      <el-table-column label="预警阈值" align="center" width="100">
        <template #default="scope">
          <span :class="{ 'alert-text': scope.row.alerting }">{{ scope.row.alertQty ?? '未设置' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" align="center" width="100">
        <template #default="scope">
          <el-tag v-if="scope.row.alertQty === null || scope.row.alertQty === undefined" type="info" size="small">未设置</el-tag>
          <el-tag v-else-if="scope.row.alertStatus === 1 && scope.row.alerting" type="danger" size="small">预警中</el-tag>
          <el-tag v-else-if="scope.row.alertStatus === 1" type="success" size="small">启用</el-tag>
          <el-tag v-else type="warning" size="small">已禁用</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" align="center" width="110" class-name="small-padding fixed-width">
        <template #default="scope">
          <el-button size="small" link type="primary" @click="handleSet(scope.row)">设置阈值</el-button>
        </template>
      </el-table-column>
    </el-table>

    <pagination v-show="total > 0" :total="total" v-model:page="queryParams.pageNum" v-model:limit="queryParams.pageSize" @pagination="getList" />

    <el-dialog title="库存预警设置" v-model="open" width="520px" append-to-body>
      <el-form ref="formRef" :model="form" :rules="rules" label-width="100px">
        <el-form-item label="商品">
          <span>{{ form.goodsName }}<template v-if="form.skuName"> / {{ form.skuName }}</template></span>
        </el-form-item>
        <el-form-item label="SKU编码">
          <span>{{ form.skuCode || '-' }}</span>
        </el-form-item>
        <el-form-item label="当前可用库存">
          <span>{{ form.usableNum ?? 0 }}</span>
        </el-form-item>
        <el-form-item label="预警阈值" prop="alertQty">
          <el-input-number v-model="form.alertQty" :min="0" :step="1" :precision="0" controls-position="right" />
          <div class="form-tip">可用库存小于等于该值时触发预警</div>
        </el-form-item>
        <el-form-item label="状态" prop="status">
          <el-radio-group v-model="form.status">
            <el-radio :value="1">启用</el-radio>
            <el-radio :value="0">禁用</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="备注" prop="remark">
          <el-input v-model="form.remark" type="textarea" :rows="2" maxlength="200" placeholder="选填" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button type="primary" :loading="submitting" @click="submitForm">保 存</el-button>
        <el-button @click="open = false">取 消</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import type { FormInstance, FormRules } from 'element-plus'
import { ElMessage } from 'element-plus'
import { Refresh, Search } from '@element-plus/icons-vue'
import { listCloudStockInventory, saveStockAlert } from '@/api/order/order'
import Pagination from '@/components/Pagination/index.vue'
import RightToolbar from '@/components/RightToolbar/index.vue'
import ImagePreview from '@/components/ImagePreview/index.vue'

interface StockRow {
  id?: number
  warehouseId?: number
  warehouseName?: string
  goodsId?: number
  goodsName?: string
  goodsNo?: string
  goodsImg?: string
  skuId?: number
  skuCode?: string
  skuName?: string
  usableNum?: number
  alertQty?: number | null
  alertStatus?: number | null
  alertRemark?: string
  alerting?: boolean
}

const loading = ref(true)
const showSearch = ref(true)
const total = ref(0)
const stockList = ref<StockRow[]>([])
const open = ref(false)
const submitting = ref(false)
const formRef = ref<FormInstance>()

const queryParams = reactive({
  pageNum: 1,
  pageSize: 10,
  goodsName: undefined as string | undefined,
  skuCode: undefined as string | undefined,
})

const form = reactive<Record<string, any>>({
  warehouseId: undefined,
  goodsId: undefined,
  goodsName: '',
  skuId: undefined,
  skuCode: '',
  skuName: '',
  usableNum: 0,
  alertQty: 0,
  status: 1,
  remark: '',
})

const rules: FormRules = {
  alertQty: [{ required: true, message: '请输入预警阈值', trigger: 'blur' }],
}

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
  queryParams.skuCode = undefined
  handleQuery()
}

function handleSet(row: StockRow) {
  form.warehouseId = row.warehouseId
  form.goodsId = row.goodsId
  form.goodsName = row.goodsName || ''
  form.skuId = row.skuId
  form.skuCode = row.skuCode || ''
  form.skuName = row.skuName || ''
  form.usableNum = row.usableNum ?? 0
  form.alertQty = row.alertQty ?? 0
  form.status = row.alertStatus === 0 ? 0 : 1
  form.remark = row.alertRemark || ''
  open.value = true
  formRef.value?.clearValidate()
}

async function submitForm() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return
  submitting.value = true
  try {
    await saveStockAlert({
      warehouseId: form.warehouseId,
      goodsId: form.goodsId,
      skuId: form.skuId,
      skuCode: form.skuCode,
      skuName: form.skuName,
      goodsName: form.goodsName,
      alertQty: form.alertQty,
      status: form.status,
      remark: form.remark,
    })
    ElMessage.success('保存成功')
    open.value = false
    getList()
  } finally {
    submitting.value = false
  }
}

onMounted(getList)
</script>

<style scoped>
.form-tip {
  width: 100%;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  line-height: 1.6;
}
.alert-text {
  color: var(--el-color-danger);
  font-weight: 600;
}
</style>