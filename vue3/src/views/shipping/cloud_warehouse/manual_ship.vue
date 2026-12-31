<template>
  <div class="app-container">
    <el-form :model="queryParams" ref="queryForm" size="small" :inline="true" label-width="68px">
      <el-form-item label="订单编号" prop="orderNum">
        <el-input v-model="queryParams.orderNum" placeholder="请输入订单编号" clearable style="width: 240px" @keyup.enter="handleQuery" />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" size="small" @click="handleQuery">搜索</el-button>
        <el-button type="warning" plain size="small" @click="resetQuery">重置</el-button>
      </el-form-item>
    </el-form>

    <el-table v-loading="loading" :data="orderList" border>
      <el-table-column label="订单编号" align="center" prop="orderNum" width="200" :show-overflow-tooltip="true" />
      <el-table-column label="订单状态" align="center" prop="orderStatus" width="100">
        <template #default="scope">
          <el-tag v-if="scope.row.orderStatus === 1" type="warning">待发货</el-tag>
          <el-tag v-else-if="scope.row.orderStatus === 2">已出库</el-tag>
          <el-tag v-else-if="scope.row.orderStatus === 3" type="success">已发货</el-tag>
          <span v-else>{{ scope.row.orderStatus }}</span>
        </template>
      </el-table-column>
      <el-table-column label="收件人" align="center" prop="receiverName" width="120" />
      <el-table-column label="联系电话" align="center" prop="receiverMobile" width="130" />
      <el-table-column label="收货地址" align="center" :show-overflow-tooltip="true">
        <template #default="scope">{{ (scope.row.province || '') + (scope.row.city || '') + (scope.row.town || '') + (scope.row.address || '') }}</template>
      </el-table-column>
      <el-table-column label="下单时间" align="center" prop="orderTime" width="170" />
      <el-table-column label="操作" align="center" class-name="small-padding fixed-width" width="160">
        <template #default="scope">
          <el-button type="primary" size="small" :disabled="scope.row.orderStatus !== 1" v-hasPermi="['order:order:ship']" @click="handleManualShip(scope.row)">手动确认发货</el-button>
        </template>
      </el-table-column>
    </el-table>

    <pagination v-show="total > 0" :total="total" v-model:page="queryParams.pageNum" v-model:limit="queryParams.pageSize" @pagination="getList" />

    <!-- 手动确认发货对话框：录入本地仓库、物流公司与物流单号后调用真实 /api/erp-api/order/manualShipment -->
    <el-dialog title="手动确认发货" v-model="shipOpen" width="760px" append-to-body>
      <el-form ref="shipFormRef" :model="shipForm" :rules="shipRules" label-width="100px">
        <el-form-item label="订单编号">
          <span>{{ shipForm.orderNum }}</span>
        </el-form-item>
        <el-form-item label="发货仓库" prop="warehouseId">
          <el-select v-model="shipForm.warehouseId" filterable placeholder="请选择本地仓" style="width: 320px">
            <el-option v-for="item in warehouseList" :key="item.id" :label="item.warehouseName" :value="item.id" />
          </el-select>
        </el-form-item>
        <el-divider content-position="center">商品明细</el-divider>
        <el-table :data="shipForm.itemVoList" border size="small" max-height="260" style="margin-bottom: 16px">
          <el-table-column label="商品标题" prop="goodsTitle" min-width="220" :show-overflow-tooltip="true" />
          <el-table-column label="sku编码" prop="skuNum" width="140" />
          <el-table-column label="数量" prop="quantity" width="80" />
        </el-table>
        <el-form-item label="物流公司" prop="shippingCompany">
          <el-select v-model="shipForm.shippingCompany" filterable placeholder="请选择物流公司" style="width: 320px">
            <el-option v-for="item in logisticsList" :key="item.logisticsId" :label="item.logisticsName" :value="item.logisticsId" />
          </el-select>
        </el-form-item>
        <el-form-item label="物流单号" prop="shippingNumber">
          <el-input v-model="shipForm.shippingNumber" placeholder="请输入物流单号" style="width: 320px" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button type="primary" :loading="manualShipBtn" v-hasPermi="['order:order:ship']" @click="submitManualShip">确认发货</el-button>
        <el-button :disabled="manualShipBtn" @click="shipOpen = false">取消</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import type { FormInstance } from 'element-plus'
import { waitDistOrderList, getOrder } from '@/api/order/order'
import { manualShipmentOrder } from '@/api/shipping/shipOrder'
import { getFavoriteList } from '@/api/shipping/shipLogistics'
import { myAvailableList } from '@/api/wms/warehouse'
import Pagination from '@/components/Pagination/index.vue'

const loading = ref(false)
const total = ref(0)
const orderList = ref<any[]>([])
const warehouseList = ref<any[]>([])
const logisticsList = ref<any[]>([])
const shipOpen = ref(false)
const manualShipBtn = ref(false)
const shipFormRef = ref<FormInstance>()

const queryParams = reactive({
  pageNum: 1,
  pageSize: 10,
  orderNum: null as string | null,
  refundStatus: 1,
  orderStatus: 1,
  shipStatus: 0,
})

const shipForm = reactive<Record<string, any>>({
  id: null,
  orderNum: null,
  warehouseId: null,
  shippingCompany: null,
  shippingNumber: null,
  itemVoList: [] as any[],
})

const shipRules = {
  warehouseId: [{ required: true, message: '请选择发货仓库', trigger: 'change' }],
  shippingCompany: [{ required: true, message: '请选择物流公司', trigger: 'change' }],
  shippingNumber: [{ required: true, message: '请输入物流单号', trigger: 'blur' }],
}

function getList() {
  loading.value = true
  waitDistOrderList(queryParams).then((res: any) => {
    orderList.value = res.rows || []
    total.value = res.total || 0
    loading.value = false
  }).catch(() => {
    loading.value = false
  })
}

function handleQuery() {
  queryParams.pageNum = 1
  getList()
}

function resetQuery() {
  queryParams.orderNum = null
  handleQuery()
}

function handleManualShip(row: any) {
  getOrder(row.id).then((res: any) => {
    const data = res.data || {}
    shipForm.id = data.id
    shipForm.orderNum = data.orderNum || row.orderNum
    shipForm.itemVoList = data.itemVoList || data.itemList || []
    shipForm.warehouseId = warehouseList.value.length === 1 ? warehouseList.value[0].id : null
    shipForm.shippingCompany = null
    shipForm.shippingNumber = null
    shipOpen.value = true
  }).catch(() => {})
}

function submitManualShip() {
  shipFormRef.value?.validate((valid: boolean) => {
    if (!valid) return
    manualShipBtn.value = true
    // 成功与失败完全以后端真实响应为准：拦截器对非 200 自动弹出后端错误原因并 reject
    manualShipmentOrder({
      id: shipForm.id,
      warehouseId: shipForm.warehouseId,
      shippingCompany: shipForm.shippingCompany,
      shippingNumber: shipForm.shippingNumber,
    }).then((res: any) => {
      ElMessage.success(res?.msg || '手动发货成功')
      shipOpen.value = false
      getList()
    }).catch(() => {
      // 错误提示已由 request.ts 拦截器统一展示，此处仅吞掉已处理拒绝避免未处理异常
    }).finally(() => {
      manualShipBtn.value = false
    })
  })
}

onMounted(() => {
  myAvailableList().then((res: any) => {
    warehouseList.value = (res.data || []).filter((item: any) => item.warehouseType === 'LOCAL' || item.type === 1)
  }).catch(() => {})
  getFavoriteList({}).then((res: any) => {
    logisticsList.value = res.rows || []
  }).catch(() => {})
  getList()
})
</script>
