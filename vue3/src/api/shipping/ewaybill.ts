import request from '@/utils/request'

function platformApi(platform: string, action: string) {
  return `/api/oms-api/${platform}/ewaybill/${action}`
}

// 电子面单取号
export function getWaybillCode(platform: string, data: Record<string, any>) {
  return request({ url: platformApi(platform, 'get_waybill_code'), method: 'post', data })
}

// 电子面单发货（回传平台物流单号）
export function pushShipSend(platform: string, data: Record<string, any>) {
  return request({ url: platformApi(platform, 'push_ship_send'), method: 'post', data })
}

// 获取电子面单打印数据（密文 / 签名 / 模板 / params）
export function getWaybillPrintData(platform: string, data: Record<string, any>) {
  return request({ url: platformApi(platform, 'get_print_data'), method: 'post', data })
}

// 打印成功回写
export function pushWaybillPrintSuccess(platform: string, data: Record<string, any>) {
  return request({ url: platformApi(platform, 'push_print_success'), method: 'post', data })
}

// 回收电子面单号
export function cancelWaybillCode(platform: string, data: Record<string, any>) {
  return request({ url: platformApi(platform, 'cancel_waybill_code'), method: 'post', data })
}