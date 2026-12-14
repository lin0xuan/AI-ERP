import request from '@/utils/request'

/** 获取点三授权URL */
export function getDiansanAuthUrl(query?: Record<string, any>) {
  return request({
    url: '/api/oms-api/oauth/diansan',
    method: 'get',
    params: query
  })
}
