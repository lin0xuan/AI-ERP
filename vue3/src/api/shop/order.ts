import request from '@/utils/request'

export function listShopOrder(query?: Record<string, any>) {
  return request({ url: '/api/oms-api/shop/order/list', method: 'get', params: query })
}
export function listShopOrderItem(query?: Record<string, any>) {
  return request({ url: '/api/oms-api/shop/order/item_list', method: 'get', params: query })
}
export function pullOrder(data: Record<string, any>) {
  return request({ url: '/api/oms-api/shop/order/pull_list', method: 'post', data })
}
export function createShopOrder(data: Record<string, any>) {
  return request({ url: '/api/oms-api/shop/order/create', method: 'post', data })
}

export function pullOrderDetail(data: Record<string, any>) {
  return request({ url: '/api/oms-api/shop/order/pull_detail', method: 'post', data })
}

export function orderPushOms(data: Record<string, any>) {
  return request({ url: '/api/oms-api/shop/order/push_oms', method: 'post', data })
}
