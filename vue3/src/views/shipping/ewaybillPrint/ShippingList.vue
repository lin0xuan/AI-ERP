<template>
  <div class="app-container">
    <el-row>
      <el-form v-show="showSearch" ref="queryFormRef" :model="queryParams" size="small" :inline="true" label-width="68px">
        <el-form-item label="订单号" prop="tid">
          <el-input v-model="queryParams.tid" placeholder="请输入订单号" clearable @keyup.enter="handleQuery" />
        </el-form-item>
        <el-form-item v-if="!isMerchant" label="商户" prop="merchantId">
          <el-select v-model="queryParams.merchantId" placeholder="请选择商户" @change="merchantChange">
            <el-option v-for="item in merchantList" :key="item.id" :label="item.name" :value="item.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="店铺" prop="shopId">
          <el-select v-model="queryParams.shopId" placeholder="请选择店铺" clearable @change="shopChange">
            <el-option v-for="item in shopList" :key="item.id" :label="item.name" :value="item.id" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="props.platform === 'dou'" label="打印机">
          <el-select v-model="printParams.printer" placeholder="请选择打印机" clearable style="width:180px" :loading="loadingPrinters" @change="onPrinterChange">
            <el-option v-for="item in printerList" :key="item.name" :label="item.name" :value="item.name" />
          </el-select>
          <el-button size="small" :loading="loadingPrinters" style="margin-left:6px" @click="loadPrinters(true).catch(() => {})">刷新</el-button>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" size="small" @click="handleQuery"><el-icon><Search /></el-icon>搜索</el-button>
          <el-button size="small" @click="resetQuery"><el-icon><Refresh /></el-icon>重置</el-button>
        </el-form-item>
      </el-form>
    </el-row>

    <el-row :gutter="10" class="mb8">
      <template v-if="!isShipped">
        <el-col :span="1.5">
          <el-button type="primary" plain size="small" :disabled="multiple" @click="handleGetEwaybillCode">
            <el-icon><Timer /></el-icon>电子面单取号
          </el-button>
        </el-col>
        <el-col :span="1.5">
          <el-button type="success" plain size="small" :disabled="multiple || printing" :loading="printing" @click="handlePrintEwaybill">
            <el-icon><Printer /></el-icon>电子面单打印
          </el-button>
        </el-col>
        <el-col :span="1.5">
          <el-button type="warning" plain size="small" :disabled="multiple || printing" :loading="printing" @click="handlePrintAndShip">
            <el-icon><Printer /></el-icon>打印并发货
          </el-button>
        </el-col>
        <el-col :span="1.5">
          <el-button type="danger" plain size="small" :disabled="multiple" @click="handleShipSend">
            <el-icon><Position /></el-icon>电子面单发货
          </el-button>
        </el-col>
      </template>
      <el-col v-else :span="1.5">
        <el-button type="success" plain size="small" :disabled="multiple || printing || props.platform !== 'dou'" :loading="printing" @click="handleReprint">
          <el-icon><Printer /></el-icon>电子面单补打
        </el-button>
      </el-col>
      <RightToolbar :showSearch="showSearch" @queryTable="getList" />
    </el-row>

    <el-table v-loading="loading" :data="orderList" @selection-change="handleSelectionChange">
      <el-table-column type="selection" width="55" align="center" />
      <el-table-column label="订单号" align="left" width="200">
        <template #default="scope">
          <el-button size="small" type="text" @click="handleDetail(scope.row)">{{ scope.row.orderNum }}</el-button><br />
          <el-tag type="info">{{ shopList.find((x: any) => x.id === scope.row.shopId)?.name }}</el-tag>
        </template>
      </el-table-column>

      <el-table-column label="商品明细" align="center" min-width="500">
        <template #default="scope">
          <div v-for="item in (scope.row.itemList || [])" :key="item.id" style="display:flex;align-items:center;padding:4px 0;border-bottom:1px dashed #eee">
            <ImagePreview :src="item.goodsImg" :width="40" :height="40" />
            <div style="margin-left:8px;flex:1;min-width:0">
              <div style="overflow:hidden;white-space:nowrap;text-overflow:ellipsis">{{ item.goodsTitle }}</div>
              <div>
                <el-tag size="small">{{ item.goodsSpec }}</el-tag>
                <el-tag size="small" type="info" v-if="item.skuNum">{{ item.skuNum }}</el-tag>
                <span style="margin-left:8px">
                  平台ID:{{ item.skuId }} 规格ID:{{ item.goodsSkuId }}
                </span>
                <el-tag size="small" type="danger" style="margin-left:4px">x{{ item.quantity }}</el-tag>
              </div>
              <div>
                <el-tag v-if="item.refundStatus === 2" size="small" type="warning">售后处理中</el-tag>
                <el-tag v-if="item.refundStatus === 3" size="small" type="danger">退款中</el-tag>
                <el-tag v-if="item.refundStatus === 4" size="small" type="success">退款成功</el-tag>
              </div>
            </div>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="收件人" width="200">
        <template #default="scope">
          {{ scope.row.receiverName }} {{ scope.row.receiverMobile }}<br />
          {{ scope.row.province }} {{ scope.row.city }} {{ scope.row.town }}
        </template>
      </el-table-column>

      <el-table-column label="面单号" align="center" prop="waybillCode" width="150">
        <template #default="scope">
          {{ scope.row.waybillCode }}
          <div>
            <el-tag v-if="scope.row.waybillStatus === 0" size="small">未取号</el-tag>
            <el-tag v-else-if="scope.row.waybillStatus === 1" size="small" type="success">已取号</el-tag>
            <el-tag v-else-if="scope.row.waybillStatus === 2" size="small" type="warning">已打印</el-tag>
            <el-tag v-else-if="scope.row.waybillStatus === 9" size="small" type="warning">取号中</el-tag>
            <el-tag v-else-if="scope.row.waybillStatus === 3" size="small">已发货</el-tag>
            <el-tag v-else-if="scope.row.waybillStatus === 10" size="small">手动发货</el-tag>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="发货状态" align="center" prop="shipStatus" width="120">
        <template #default="scope">
          <el-tag v-if="scope.row.shipStatus === 0">待发货</el-tag>
          <el-tag v-else-if="scope.row.shipStatus === 1">部分发货</el-tag>
          <el-tag v-else-if="scope.row.shipStatus === 2">全部发货</el-tag>
          <div>
            <el-tag v-if="scope.row.distStatus === 0" type="info" size="small">未推送三方</el-tag>
            <el-tag v-else-if="scope.row.distStatus === 1" type="info" size="small">部分推送</el-tag>
            <el-tag v-else-if="scope.row.distStatus === 2" type="info" size="small">全部推送</el-tag>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="操作" align="center" class-name="small-padding fixed-width" width="180">
        <template #default="scope">
          <template v-if="!isShipped">
            <el-button v-if="scope.row.waybillCode" size="small" type="primary" text :disabled="printing" @click="printOrders([scope.row.id], false)">打印</el-button>
            <el-button v-if="scope.row.waybillCode" size="small" type="text" @click="handleCancelWaybill(scope.row)">回收单号</el-button>
            <el-button v-if="scope.row.waybillCode && scope.row.waybillStatus !== 0" size="small" type="success" plain @click="handleShipSend(scope.row)">发货</el-button>
          </template>
          <template v-else>
            <el-button v-if="scope.row.waybillCode" size="small" type="primary" text :disabled="printing" @click="printOrders([scope.row.id], false)">补打</el-button>
            <span v-else>-</span>
          </template>
        </template>
      </el-table-column>
    </el-table>

    <pagination v-show="total>0" :total="total" v-model:page="queryParams.pageNum" v-model:limit="queryParams.pageSize" @pagination="getList" />

    <!-- 取号对话框 -->
    <el-dialog title="取号" v-model="getCodeOpen" width="500px" append-to-body>
      <el-form ref="getCodeFormRef" :model="getCodeForm" :rules="getCodeRules" label-width="120px">
        <el-form-item label="电子面单账户" prop="accountId">
          <el-select v-model="getCodeForm.accountId" placeholder="请选择电子面单账户" clearable style="width:300px">
            <el-option v-for="item in deliverList" :key="item.id" :label="item.code || item.refLogisticsCode || item.cpCode" :value="item.id">
              <span style="float:left">{{ item.code || item.refLogisticsCode || item.cpCode }}</span>
              <span style="float:right;color:#8492a6;font-size:13px">{{ item.branchName || item.name }}:{{ item.num ?? item.quantity ?? 0 }}</span>
            </el-option>
          </el-select>

        </el-form-item>
      </el-form>
      <template #footer>
        <el-button type="primary" @click="getCodeSubmit">确 定</el-button>
        <el-button @click="getCodeOpen = false">取 消</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, onMounted, onBeforeUnmount } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Search, Refresh, Timer, Printer, Position } from '@element-plus/icons-vue'
import { waitDistOrderList, getOrder } from '@/api/order/order'
import { listShop } from '@/api/shop/shop'
import { listMerchant } from '@/api/shop/merchant'
import { getWaybillAccountList } from '@/api/shop/ewaybill'
import {
  getWaybillCode,
  pushShipSend,
  cancelWaybillCode,
  getWaybillPrintData,
  pushWaybillPrintSuccess,
} from '@/api/shipping/ewaybill'
import Pagination from '@/components/Pagination/index.vue'
import RightToolbar from '@/components/RightToolbar/index.vue'
import ImagePreview from '@/components/ImagePreview/index.vue'
import { resolvePrintMessage } from './printProtocol'

const props = withDefaults(defineProps<{ platform: string; isShipped?: boolean }>(), { isShipped: false })

const PRINTER_WS_URL = 'ws://127.0.0.1:13888'
const PRINTER_STORAGE_KEY = 'ewaybill_printer_name'

const loading = ref(true)
const showSearch = ref(true)
const total = ref(0)
const orderList = ref<any[]>([])
const shopList = ref<any[]>([])
const merchantList = ref<any[]>([])
const isMerchant = ref(false)
const multiple = ref(true)
const getCodeOpen = ref(false)
const ids: any[] = []
const deliverList = ref<any[]>([])
const printerList = ref<Array<{ name: string; [key: string]: any }>>([])
const loadingPrinters = ref(false)
const printing = ref(false)

const queryParams = reactive({
  pageNum: 1, pageSize: 10, tid: null as string | null,
  merchantId: null as number | null, shopId: null as number | null,
  orderStatus: props.isShipped ? undefined : 1,
  shipStatus: props.isShipped ? undefined : 0,
})

const printParams = reactive({ printer: null as string | null })
const getCodeForm = reactive({ accountId: null as number | null })
const getCodeRules = { accountId: [{ required: true, message: '请选择电子面单账户' }] }

// ============ 抖音电子面单打印组件 WebSocket（ws://127.0.0.1:13888） ============
let socket: WebSocket | null = null
let connecting: Promise<WebSocket> | null = null
let printerResolver: ((printers: any[]) => void) | null = null
let printerTimer: ReturnType<typeof setTimeout> | null = null
let printWaiter: {
  requestID: string
  taskID: string
  documentIDs: string[]
  resolve: (value?: any) => void
  reject: (reason: Error) => void
  timer: ReturnType<typeof setTimeout>
} | null = null

function randomId(len: number): string {
  const chars = '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz'
  let result = ''
  for (let i = 0; i < len; i++) result += chars[Math.floor(Math.random() * chars.length)]
  return result
}

function handleSocketMessage(event: MessageEvent) {
  let resp: any
  try {
    resp = JSON.parse(event.data || '{}')
  } catch {
    return
  }
  if (resp.cmd === 'getPrinters') {
    if (printerResolver) {
      const resolve = printerResolver
      printerResolver = null
      if (printerTimer) {
        clearTimeout(printerTimer)
        printerTimer = null
      }
      resolve(Array.isArray(resp.printers) ? resp.printers : [])
    }
    return
  }
  if ((resp.cmd === 'print' || resp.cmd === 'notifyPrintResult') && printWaiter) {
    // 严格匹配当前打印任务：requestID 对应 print 应答，taskID 对应打印结果通知。
    // 不匹配的消息（例如上一批任务的迟到通知）直接忽略，避免误判当前任务已打印成功。
    const outcome = resolvePrintMessage(resp, printWaiter)
    if (outcome.action === 'ignore' || outcome.action === 'pending') return
    const waiter = printWaiter
    printWaiter = null
    clearTimeout(waiter.timer)
    if (outcome.action === 'failure') {
      waiter.reject(new Error(outcome.message || '打印失败'))
    } else {
      waiter.resolve(resp)
    }
  }
}

function ensureSocket(): Promise<WebSocket> {
  if (socket && socket.readyState === WebSocket.OPEN) return Promise.resolve(socket)
  if (connecting) return connecting
  connecting = new Promise<WebSocket>((resolve, reject) => {
    let settled = false
    let ws: WebSocket
    try {
      ws = new WebSocket(PRINTER_WS_URL)
    } catch {
      connecting = null
      reject(new Error('无法连接打印组件，请确认已安装并启动抖音电子面单打印组件'))
      return
    }
    socket = ws
    const timer = setTimeout(() => {
      if (settled) return
      settled = true
      connecting = null
      if (socket === ws) socket = null
      try { ws.close() } catch { /* ignore */ }
      reject(new Error('连接打印组件超时，请确认已启动抖音电子面单打印组件（端口 13888）'))
    }, 5000)
    ws.onopen = () => {
      if (settled) return
      settled = true
      clearTimeout(timer)
      connecting = null
      resolve(ws)
    }
    ws.onerror = () => {
      if (settled) return
      settled = true
      clearTimeout(timer)
      connecting = null
      if (socket === ws) socket = null
      reject(new Error('打印组件连接失败，请安装并启动字节/抖音电子面单打印组件'))
    }
    ws.onclose = () => {
      if (socket === ws) socket = null
      if (printerResolver) {
        const resolve = printerResolver
        printerResolver = null
        if (printerTimer) {
          clearTimeout(printerTimer)
          printerTimer = null
        }
        resolve([])
      }
      if (printWaiter) {
        const waiter = printWaiter
        printWaiter = null
        clearTimeout(waiter.timer)
        waiter.reject(new Error('打印组件连接已断开，请检查打印组件是否运行'))
      }
    }
    ws.onmessage = handleSocketMessage
  })
  return connecting
}

function requestPrinters(ws: WebSocket): Promise<any[]> {
  return new Promise((resolve, reject) => {
    if (printerTimer) {
      clearTimeout(printerTimer)
      printerTimer = null
    }
    if (printerResolver) {
      const previous = printerResolver
      printerResolver = null
      previous([])
    }
    printerResolver = resolve
    printerTimer = setTimeout(() => {
      if (printerResolver === resolve) {
        printerResolver = null
        printerTimer = null
        reject(new Error('获取打印机列表超时'))
      }
    }, 5000)
    try {
      ws.send(JSON.stringify({ requestID: randomId(16), version: '1.0', cmd: 'getPrinters' }))
    } catch (e: any) {
      if (printerTimer) clearTimeout(printerTimer)
      printerTimer = null
      printerResolver = null
      reject(new Error('获取打印机列表失败：' + (e?.message || '打印组件通信异常')))
    }
  })
}

async function loadPrinters(showMessage = false) {
  if (props.platform !== 'dou') return
  loadingPrinters.value = true
  try {
    const ws = await ensureSocket()
    const printers = await requestPrinters(ws)
    const normalized = printers
      .map((item: any) => (typeof item === 'string' ? { name: item } : { ...item, name: item?.name || item?.printerName || item?.printer || '' }))
      .filter((item: any) => !!item.name)
    printerList.value = normalized
    const saved = localStorage.getItem(PRINTER_STORAGE_KEY)
    if (!printParams.printer || !normalized.some((item: any) => item.name === printParams.printer)) {
      const matched = saved && normalized.some((item: any) => item.name === saved) ? saved : normalized[0]?.name
      printParams.printer = matched || null
      if (printParams.printer) localStorage.setItem(PRINTER_STORAGE_KEY, printParams.printer)
    }
    if (showMessage) {
      if (normalized.length === 0) ElMessage.warning('已连接打印组件，但未获取到可用打印机')
      else ElMessage.success(`打印组件连接成功，共 ${normalized.length} 台打印机`)
    }
  } catch (e: any) {
    printerList.value = []
    if (showMessage) ElMessage.error(e?.message || '打印组件连接失败')
    throw e
  } finally {
    loadingPrinters.value = false
  }
}

function onPrinterChange(value: string) {
  if (value) localStorage.setItem(PRINTER_STORAGE_KEY, value)
  else localStorage.removeItem(PRINTER_STORAGE_KEY)
}

async function sendPrintTask(list: any[]): Promise<void> {
  const ws = await ensureSocket()
  const requestID = randomId(16)
  const taskID = randomId(10)
  const documents = list.map((item: any) => ({
    documentID: item.waybillCode,
    copy: 1,
    contents: [{
      templateURL: item.templateUrl,
      params: item.params,
      signature: item.sign,
      encryptedData: item.printData,
    }],
  }))
  const payload = {
    cmd: 'print',
    requestID,
    version: '1.0',
    task: {
      taskID,
      printer: printParams.printer,
      preview: false,
      documents,
    },
  }
  return new Promise<void>((resolve, reject) => {
    const timer = setTimeout(() => {
      if (printWaiter && printWaiter.requestID === requestID) {
        printWaiter = null
        reject(new Error('等待打印结果超时，请检查打印机是否在线或打印组件是否正常'))
      }
    }, 60000)
    const documentIDs = Array.from(new Set(
      documents
        .map((d: any) => d.documentID)
        .filter((id: any) => id != null && id !== '')
        .map(String),
    ))
    // 预期单据 ID 集合随打印任务保存，回调通知必须逐张覆盖全部单据才允许进入发货
    printWaiter = { requestID, taskID, documentIDs, timer, resolve: () => resolve(), reject }
    try {
      ws.send(JSON.stringify(payload))
    } catch (e: any) {
      clearTimeout(timer)
      printWaiter = null
      reject(new Error('发送打印任务失败：' + (e?.message || '打印组件通信异常')))
    }
  })
}

// ============ 页面逻辑 ============
function getList() {
  loading.value = true
  waitDistOrderList(queryParams).then((res: any) => {
    orderList.value = res.rows || []
    total.value = res.total || 0
    loading.value = false
  }).catch(() => { loading.value = false })
}

function handleQuery() { queryParams.pageNum = 1; getList() }
function resetQuery() { queryParams.tid = null; queryParams.shopId = null; handleQuery() }
function merchantChange(val: number) {
  queryParams.shopId = null; shopList.value = []
  listShop({ merchantId: val }).then((res: any) => {
    shopList.value = res.rows || []
    if (shopList.value.length > 0) queryParams.shopId = shopList.value[0].id
    handleQuery()
  })
}
function shopChange() { handleQuery() }
function handleSelectionChange(selection: any[]) {
  ids.length = 0; ids.push(...selection.map((item: any) => item.id))
  multiple.value = selection.length === 0
}
function handleDetail(row: any) {
  getOrder(row.id).then((res: any) => {
    const data = res.data || {}
    const info = `ID: ${data.id}\n订单号: ${data.orderNum}\n收件人: ${data.receiverName}\n手机: ${data.receiverMobile}\n地址: ${data.province}${data.city}${data.town}${data.address}`
    ElMessageBox.alert(info, '订单详情', { confirmButtonText: '确定' })
  })
}

function unsupportedPlatformTip() {
  if (props.platform !== 'dou') {
    ElMessage.warning('当前平台暂未接入电子面单，目前仅支持抖店（dou），其它平台请使用手工发货')
    return true
  }
  return false
}
function handleGetEwaybillCode() {
  if (ids.length === 0) { ElMessage.warning('请先选择订单'); return }
  if (unsupportedPlatformTip()) return
  getWaybillAccountList({ shopType: getPlatformId() }).then((res: any) => {
    deliverList.value = res.rows || []
    if (deliverList.value.length === 0) { ElMessage.warning('没有可用的电子面单账户，请先更新账户信息'); return }
    getCodeForm.accountId = null
    getCodeOpen.value = true
  })
}
function getCodeSubmit() {
  if (!getCodeForm.accountId) { ElMessage.warning('请选择电子面单账户'); return }
  getWaybillCode(props.platform, { ids, accountId: getCodeForm.accountId }).then((res: any) => {
    if (res.code === 200) { ElMessage.success('取号成功'); getCodeOpen.value = false; getList() }
    else ElMessage.error(res.msg || '取号失败')
  }).catch(() => {})
}

async function printOrders(orderIds: string[], sendAfter: boolean) {
  if (orderIds.length === 0) { ElMessage.warning('请先选择订单'); return }
  if (unsupportedPlatformTip()) return
  if (printing.value) return
  printing.value = true
  try {
    if (!printParams.printer) {
      try {
        await loadPrinters(false)
      } catch (e: any) {
        ElMessage.error(e?.message || '打印组件连接失败，请安装并启动抖音电子面单打印组件')
        return
      }
      if (!printParams.printer) {
        ElMessage.warning('请先选择打印机')
        return
      }
    }
    let list: any[] = []
    try {
      const res: any = await getWaybillPrintData(props.platform, { ids: orderIds })
      list = Array.isArray(res.data) ? res.data : []
    } catch {
      return // 请求封装已统一提示错误
    }
    if (list.length === 0) {
      ElMessage.warning('没有可打印的面单数据')
      return
    }
    try {
      await sendPrintTask(list)
    } catch (e: any) {
      ElMessage.error(e?.message || '打印失败')
      return
    }
    try {
      await pushWaybillPrintSuccess(props.platform, { ids: list.map((item: any) => item.orderId) })
    } catch {
      return
    }
    if (sendAfter) {
      ElMessage.success('打印成功，正在发货...')
      try {
        await pushShipSend(props.platform, { ids: list.map((item: any) => item.orderId) })
        ElMessage.success('发货成功')
      } catch {
        // 请求封装已提示发货失败原因
      }
    } else {
      ElMessage.success('打印成功')
    }
    getList()
  } finally {
    printing.value = false
  }
}

function handlePrintEwaybill() {
  printOrders([...ids], false)
}
function handlePrintAndShip() {
  printOrders([...ids], true)
}
function handleReprint() {
  printOrders([...ids], false)
}

function handleShipSend(row?: any) {
  const shipIds = row ? [row.id] : [...ids]
  if (shipIds.length === 0) { ElMessage.warning('请先选择订单'); return }
  if (unsupportedPlatformTip()) return
  pushShipSend(props.platform, { ids: shipIds }).then((res: any) => {
    if (res.code === 200) { ElMessage.success('发货成功'); getList() }
    else ElMessage.error(res.msg || '发货失败')
  }).catch(() => {})
}
function handleCancelWaybill(row: any) {
  if (unsupportedPlatformTip()) return
  ElMessageBox.confirm('确认回收单号？').then(() => {
    cancelWaybillCode(props.platform, { id: row.id }).then(() => { ElMessage.success('回收成功'); getList() }).catch(() => {})
  }).catch(() => {})
}
function getPlatformId(): number {
  const map: Record<string, number> = { tao: 100, jd: 200, pdd: 300, dou: 400, wei: 500, ks: 600, xhs: 700 }
  return map[props.platform] || 100
}

onMounted(() => {
  listMerchant({ pageNum: 1, pageSize: 1000 }).then((resp: any) => {
    merchantList.value = resp.rows || []
    if (merchantList.value.length > 0) queryParams.merchantId = merchantList.value[0].id
    if (resp.rows?.length === 1 && resp.rows[0].id > 0) isMerchant.value = true
    listShop({ merchantId: queryParams.merchantId }).then((res: any) => {
      shopList.value = res.rows || []
      getList()
    })
  })
  if (props.platform === 'dou') {
    // 静默尝试连接本机打印组件并拉取打印机列表，未安装时不打扰用户
    loadPrinters(false).catch(() => {})
  }
})

onBeforeUnmount(() => {
  if (printerTimer) clearTimeout(printerTimer)
  printerTimer = null
  printerResolver = null
  if (printWaiter) {
    clearTimeout(printWaiter.timer)
    printWaiter = null
  }
  if (socket) {
    try { socket.close() } catch { /* ignore */ }
    socket = null
  }
})
</script>