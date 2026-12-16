<template>
  <div class="app-container">
    <el-tabs v-model="activeName">
      <el-tab-pane label="云仓库存预警" name="stock" lazy>
        <Alert />
      </el-tab-pane>
      <el-tab-pane label="云仓入库申请" name="stockIn" lazy>
        <CloudStockIn />
      </el-tab-pane>
      <el-tab-pane label="库存预警设置" name="stockGoods" lazy>
        <StoredGoodsSku />
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import Alert from './alert.vue'
import CloudStockIn from './cloud_stock_in.vue'
import StoredGoodsSku from '@/views/wms/goods/stored_goods_sku.vue'

const activeName = ref('stock')
</script>