<template>
  <div class="app-container">
    <el-form v-show="showSearch" :model="queryParams" size="small" :inline="true" label-width="72px">
      <el-form-item label="单号" prop="stockInNum">
        <el-input v-model="queryParams.stockInNum" placeholder="请输入单号" clearable @keyup.enter="handleQuery" />
      </el-form-item>
      <el-form-item label="供应商" prop="vendorId">
        <el-select v-model="queryParams.vendorId" placeholder="请选择供应商" clearable filterable @change="handleQuery">
          <el-option v-for="item in vendorList" :key="item.id" :label="item.name" :value="item.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="申请时间" prop="stockInTime">
        <el-date-picker v-model="queryParams.stockInTime" type="date" value-format="YYYY-MM-DD" placeholder="请选择申请时间" clearable @change="handleQuery" />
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
      <el-col :span="1.5">
        <el-button type="primary" plain size="small" @click="handleAdd">
          <el-icon><Plus /></el-icon>新建云仓商品入库申请
        </el-button>
      </el-col>
      <RightToolbar :showSearch="showSearch" @queryTable="getList" />
    </el-row>

    <el-table v-loading="loading" :data="stockInList">
      <el-table-column label="ID" align="center" prop="id" width="70" />
      <el-table-column label="单号" align="center" prop="stockInNum" width="200" />
      <el-table-column label="供应商" align="center" min-width="140" show-overflow-tooltip>
        <template #default="scope">{{ scope.row.vendorName || supplierName(scope.row.vendorId) }}</template>
      </el-table-column>
      <el-table-column label="申请人" align="center" prop="applyMan" width="100" />
      <el-table-column label="申请人电话" align="center" prop="applyMobile" width="130" />
      <el-table-column label="商品数" align="center" prop="goodsUnit" width="80" />
      <el-table-column label="商品规格数" align="center" prop="goodsSkuUnit" width="100" />
      <el-table-column label="总件数" align="center" prop="total" width="80" />
      <el-table-column label="备注" align="center" prop="remark" min-width="140" show-overflow-tooltip />
      <el-table-column label="操作入库人" align="center" prop="stockInOperator" width="110" />
      <el-table-column label="最后入库时间" align="center" prop="stockInTime" width="170">
        <template #default="scope">{{ parseTime(scope.row.stockInTime) }}</template>
      </el-table-column>
      <el-table-column label="状态" align="center" prop="status" width="90">
        <template #default="scope">
          <el-tag v-if="scope.row.status === 0" size="small" type="warning">待审核</el-tag>
          <el-tag v-else-if="scope.row.status === 1" size="small">待入库</el-tag>
          <el-tag v-else-if="scope.row.status === 2" size="small" type="success">已入库</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" align="center" width="110" class-name="small-padding fixed-width">
        <template #default="scope">
          <el-button size="small" link type="primary" @click="handleDetail(scope.row)">查看详情</el-button>
        </template>
      </el-table-column>
    </el-table>

    <pagination v-show="total > 0" :total="total" v-model:page="queryParams.pageNum" v-model:limit="queryParams.pageSize" @pagination="getList" />

    <!-- 入库申请详情 -->
    <el-dialog title="入库申请详情" v-model="open" width="1150px" append-to-body :close-on-click-modal="false">
      <el-descriptions :column="3" border>
        <el-descriptions-item label="申请单号">{{ form.stockInNum }}</el-descriptions-item>
        <el-descriptions-item label="申请人">{{ form.applyMan }}</el-descriptions-item>
        <el-descriptions-item label="申请人电话">{{ form.applyMobile }}</el-descriptions-item>
        <el-descriptions-item label="供应商">{{ form.vendorName || supplierName(form.vendorId) }}</el-descriptions-item>
        <el-descriptions-item label="备注" :span="2">{{ form.remark || '-' }}</el-descriptions-item>
      </el-descriptions>
      <el-divider content-position="center">商品明细</el-divider>
      <el-table :data="form.itemList || []" border>
        <el-table-column label="序号" align="center" type="index" width="50" />
        <el-table-column label="商品图片" width="80">
          <template #default="scope">
            <el-image style="width: 60px; height: 60px" :src="scope.row.goodsImage" />
          </template>
        </el-table-column>
        <el-table-column label="商品标题" prop="goodsName" min-width="180" />
        <el-table-column label="规格" prop="skuName" width="150" />
        <el-table-column label="商品编码" prop="goodsNo" width="140" />
        <el-table-column label="数量" prop="quantity" width="80" />
        <el-table-column label="已入库" prop="inQuantity" width="80" />
      </el-table>
    </el-dialog>

    <!-- 新建入库申请 -->
    <el-dialog title="新建云仓商品入库申请" v-model="applyOpen" width="1050px" append-to-body :close-on-click-modal="false">
      <el-form ref="applyFormRef" :model="applyForm" :rules="applyRules" label-width="100px">
        <el-row :gutter="16">
          <el-col :span="8">
            <el-form-item label="供应商" prop="vendorId">
              <el-select v-model="applyForm.vendorId" placeholder="请选择供应商（云仓）" filterable style="width: 100%">
                <el-option v-for="item in vendorList" :key="item.id" :label="item.name" :value="item.id" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="申请人" prop="applyMan">
              <el-input v-model="applyForm.applyMan" placeholder="请输入申请人" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="申请人电话" prop="applyMobile">
              <el-input v-model="applyForm.applyMobile" placeholder="请输入手机号" maxlength="11" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="备注" prop="remark">
          <el-input v-model="applyForm.remark" type="textarea" :rows="2" placeholder="请输入备注" maxlength="255" />
        </el-form-item>
      </el-form>

      <el-divider content-position="left">商品明细</el-divider>
      <el-table :data="applyForm.items" border>
        <el-table-column label="商品ID" width="140">
          <template #default="scope">
            <el-input v-model.number="scope.row.goodsId" type="number" placeholder="必填" />
          </template>
        </el-table-column>
        <el-table-column label="商品编码" width="150">
          <template #default="scope">
            <el-input v-model="scope.row.goodsNo" placeholder="商品编码" />
          </template>
        </el-table-column>
        <el-table-column label="商品名称" min-width="180">
          <template #default="scope">
            <el-input v-model="scope.row.goodsName" placeholder="商品名称" />
          </template>
        </el-table-column>
        <el-table-column label="规格名" width="130">
          <template #default="scope">
            <el-input v-model="scope.row.skuName" placeholder="规格名" />
          </template>
        </el-table-column>
        <el-table-column label="数量" width="120">
          <template #default="scope">
            <el-input-number v-model="scope.row.quantity" :min="1" :step="1" controls-position="right" style="width: 100%" />
          </template>
        </el-table-column>
        <el-table-column label="备注" width="140">
          <template #default="scope">
            <el-input v-model="scope.row.remark" placeholder="备注" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="70" align="center">
          <template #default="scope">
            <el-button link type="danger" :disabled="applyForm.items.length <= 1" @click="removeItem(scope.$index)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-button class="add-item-btn" plain type="primary" size="small" @click="addItem">+ 添加商品</el-button>
      <template #footer>
        <el-button type="primary" :loading="submitting" @click="submitApply">提交申请</el-button>
        <el-button @click="applyOpen = false">取消</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import type { FormInstance, FormRules } from 'element-plus'
import { ElMessage } from 'element-plus'
import { Search, Refresh, Plus } from '@element-plus/icons-vue'
import { listCloudStockIn, getCloudStockIn, applyCloudStockIn } from '@/api/order/order'
import { listSupplier } from '@/api/goods/supplier'
import { parseTime } from '@/utils/zhijian'
import Pagination from '@/components/Pagination/index.vue'
import RightToolbar from '@/components/RightToolbar/index.vue'

interface Supplier {
  id: number
  name: string
}

interface ApplyItem {
  goodsId?: number
  goodsNo?: string
  goodsName?: string
  skuName?: string
  quantity?: number
  remark?: string
}

const loading = ref(true)
const showSearch = ref(true)
const total = ref(0)
const stockInList = ref<any[]>([])
const vendorList = ref<Supplier[]>([])
const open = ref(false)
const applyOpen = ref(false)
const submitting = ref(false)
const applyFormRef = ref<FormInstance>()
const form = reactive<Record<string, any>>({})

const queryParams = reactive({
  pageNum: 1,
  pageSize: 10,
  stockInNum: undefined as string | undefined,
  vendorId: undefined as number | undefined,
  stockInTime: undefined as string | undefined,
})

const applyForm = reactive<{
  vendorId?: number
  applyMan: string
  applyMobile: string
  remark: string
  items: ApplyItem[]
}>({
  vendorId: undefined,
  applyMan: '',
  applyMobile: '',
  remark: '',
  items: [createEmptyItem()],
})

const applyRules: FormRules = {
  vendorId: [{ required: true, message: '请选择供应商（云仓）', trigger: 'change' }],
  applyMan: [{ required: true, message: '请填写申请人', trigger: 'blur' }],
  applyMobile: [
    { required: true, message: '请填写申请人电话', trigger: 'blur' },
    { pattern: /^1[3-9]\d{9}$/, message: '手机号格式不正确', trigger: 'blur' },
  ],
}

function createEmptyItem(): ApplyItem {
  return { goodsId: undefined, goodsNo: '', goodsName: '', skuName: '', quantity: 1, remark: '' }
}

function supplierName(vendorId?: number) {
  if (vendorId === undefined || vendorId === null) return '-'
  return vendorList.value.find((item) => item.id === vendorId)?.name || vendorId
}

async function getList() {
  loading.value = true
  try {
    const res: any = await listCloudStockIn({ ...queryParams })
    stockInList.value = res.rows || []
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
  queryParams.stockInNum = undefined
  queryParams.vendorId = undefined
  queryParams.stockInTime = undefined
  handleQuery()
}

function handleDetail(row: any) {
  getCloudStockIn(row.id).then((res: any) => {
    Object.keys(form).forEach((key) => delete form[key])
    Object.assign(form, res.data || {})
    open.value = true
  })
}

function handleAdd() {
  applyForm.vendorId = undefined
  applyForm.applyMan = ''
  applyForm.applyMobile = ''
  applyForm.remark = ''
  applyForm.items = [createEmptyItem()]
  applyOpen.value = true
  applyFormRef.value?.clearValidate()
}

function addItem() {
  applyForm.items.push(createEmptyItem())
}

function removeItem(index: number) {
  applyForm.items.splice(index, 1)
}

async function submitApply() {
  const valid = await applyFormRef.value?.validate().catch(() => false)
  if (!valid) return
  if (applyForm.items.length === 0) {
    ElMessage.warning('请至少添加一条商品明细')
    return
  }
  for (let i = 0; i < applyForm.items.length; i++) {
    const item = applyForm.items[i]
    if (!item.goodsId) {
      ElMessage.warning(`第 ${i + 1} 行商品ID不能为空`)
      return
    }
    if (!item.quantity || item.quantity <= 0) {
      ElMessage.warning(`第 ${i + 1} 行数量必须大于 0`)
      return
    }
  }
  submitting.value = true
  try {
    await applyCloudStockIn({ ...applyForm })
    ElMessage.success('申请提交成功')
    applyOpen.value = false
    getList()
  } finally {
    submitting.value = false
  }
}

onMounted(async () => {
  try {
    const res: any = await listSupplier({ pageNum: 1, pageSize: 1000 })
    vendorList.value = res.rows || []
  } finally {
    await getList()
  }
})
</script>

<style scoped>
.add-item-btn {
  margin-top: 10px;
}
</style>