import request from '@/utils/request'

export function listMerchant(params: Record<string, any>) {
  return request({
    url: '/api/oms-api/merchant/list',
    method: 'get',
    params,
  })
}
