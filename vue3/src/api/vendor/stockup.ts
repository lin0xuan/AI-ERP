import request from '@/utils/request'

export function listStockOut(query: Record<string, any>) {
  return request({
    url: '/api/erp-api/stockOut/list',
    method: 'get',
    params: query,
  })
}

export function getStockOutEntry(id: number | string) {
  return request({
    url: `/api/erp-api/stockOut/${id}`,
    method: 'get',
  })
}

export function stockOut(data: Record<string, any>) {
  return request({
    url: '/api/erp-api/stockOut/out',
    method: 'post',
    data,
  })
}

export function searchSkuInventoryBatch(query: Record<string, any>) {
  return request({
    url: '/api/erp-api/goodsInventory/searchSkuInventoryBatch',
    method: 'get',
    params: query,
  })
}
