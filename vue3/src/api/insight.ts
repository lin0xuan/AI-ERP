import request from '@/utils/request'

const base = '/api/erp-api/insight'

export async function insightGet(path: string, params?: Record<string, any>) {
  const response: any = await request({ url: `${base}/${path}`, params })
  return response.data
}

export async function insightPost(path: string, data?: Record<string, any>, params?: Record<string, any>, timeout = 15000) {
  const response: any = await request({ url: `${base}/${path}`, method: 'post', data, params, timeout })
  return response.data
}

export interface BriefQuery {
  date?: string
  shop?: string
  batch?: string
}

/** 生成（或返回已存在的）每日经营简报；AI 叙事有超时，前端放宽到 60 秒。 */
export function generateBrief(query: BriefQuery) {
  return insightPost('brief/generate', undefined, query, 60000)
}

export function getBrief(query: BriefQuery) {
  return insightGet('brief', query)
}

export function listBriefs(limit = 10) {
  return insightGet('brief/list', { limit })
}

export function getAttribution(query: { date?: string; from?: string; to?: string; type?: string; shop?: string; batch?: string }) {
  return insightGet('attribution', query)
}

export function getReplenishment(query: { windowDays?: number; shop?: string; batch?: string; date?: string }) {
  return insightGet('replenishment', query)
}

export function listDecisions(query: { status?: string; sourceType?: string; page?: number; size?: number }) {
  return insightGet('decisions', query)
}

export function adoptDecision(id: number, note?: string) {
  return insightPost(`decisions/${id}/adopt`, { note })
}

export function rejectDecision(id: number, note?: string) {
  return insightPost(`decisions/${id}/reject`, { note })
}

export function reviewDecisions(force = false) {
  return insightPost('decisions/review', undefined, { force }, 60000)
}