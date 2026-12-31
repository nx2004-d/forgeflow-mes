import { requestQualityCheck, qualitySaved } from './quality-check'

export function isCaptchaEnabled(response) {
  return (response.captchaOnOff ?? response.captchaEnabled) !== false
}
export class ApiError extends Error {
  constructor(message, code, uncertain = false) { super(message); this.code = code; this.uncertain = uncertain }
}
export function safeReturn(value) {
  return typeof value === 'string' && /^\/(?!\/)/.test(value) && !/[\\\r\n]/.test(value) && !value.startsWith('/login') ? value : '/'
}
export function hasPermission(permissions, ...required) {
  return permissions.includes('*:*:*') || required.some(p => permissions.includes(p))
}
export function createClient({ base, token, expired = () => {}, transport = fetch, checkQuality = requestQualityCheck }) {
  if (!base.startsWith('/') || base.startsWith('//')) throw new Error('API 必须使用同源代理路径')
  return async (path, { method = 'GET', body, query, headers, anonymous = false, responseType = 'json', timeoutMs = 30000, signal } = {}) => {
    const params = new URLSearchParams()
    Object.entries(query || {}).forEach(([k,v]) => { if (v !== undefined && v !== null && v !== '') params.set(k, String(v)) })
    const auth = anonymous ? '' : token()
    const multipart = typeof FormData !== 'undefined' && body instanceof FormData
    const payload = multipart ? body : JSON.stringify(body)
    const entries = multipart ? [...body] : null
    const requestHeaders = { ...headers, ...(multipart ? {} : { 'Content-Type': 'application/json' }), ...(auth ? { Authorization: 'Bearer ' + auth } : {}) }
    const url = base.replace(/\/$/, '') + path + (params.size ? '?' + params : '')
    const isCurrent = () => !!auth && token() === auth
    let result = await send(payload)
    if (Number(result?.code) !== 460) return result
    const checked = new Set()
    // A 460 rolls back the whole operation. Multiple batches can each require a decision.
    while (Number(result?.code) === 460) {
      const { data, msg } = result
      const key = data?.checkKey || data?.ticket
      if (!key || !auth || path === '/mes/quality/checks') throw new ApiError(msg || '质检信息不完整', 460)
      if (checked.has(key) || checked.has(data.ticket)) throw new ApiError('同一批次仍要求质检，已停止重试。请刷新核对。', 460)
      checked.add(key)
      checked.add(data.ticket)
      if (!isCurrent() || signal?.aborted) throw new ApiError('登录或操作已变更，请重新提交。', 460)
      let decision
      try { decision = await checkQuality(data, { isCurrent, signal }) }
      catch (error) { throw new ApiError(error.message || '无法打开质检', 460) }
      if (!isCurrent() || signal?.aborted) throw new ApiError('登录或操作已变更，请重新提交。', 460)
      if (decision?.passed !== true) {
        throw new ApiError(decision?.passed === false
          ? qualitySaved
          : '已取消质检，本次操作未提交。', 460)
      }
      if (multipart) {
        const replay = new FormData()
        for (const [name,value] of entries) replay.append(name, value)
        result = await send(replay)
      } else result = await send(payload)
    }
    return result

    async function send(content) {
      const controller = new AbortController()
      const abort = () => controller.abort()
      if (signal?.aborted) abort()
      else signal?.addEventListener('abort', abort, { once:true })
      const timer = setTimeout(() => controller.abort(), timeoutMs)
      try {
        const response = await transport(url, {
          method, signal: controller.signal, headers:requestHeaders,
          ...(content === undefined ? {} : { body:content })
        })
        if (response.status === 401) { if (!anonymous && token() === auth) expired(); throw new ApiError('登录已失效，请重新登录', 401) }
        if (responseType === 'preview' && response.status === 204) return { variant:'busy' }
        if (responseType === 'preview' && response.ok && response.headers.get('content-type')?.startsWith('image/')) {
          return { variant:response.headers.get('x-forgeflow-preview-variant') || 'original', blob:await response.blob() }
        }
        if (responseType === 'blob' && response.ok && !response.headers.get('content-type')?.includes('application/json')) return await response.blob()
        let result
        try { result = await response.json() } catch { throw new ApiError('服务器响应无法识别，请核对后重试', response.status, method !== 'GET') }
        const code = Number(result.code ?? response.status)
        if (code === 401) { if (!anonymous && token() === auth) expired(); throw new ApiError('登录已失效，请重新登录', 401) }
        if (code === 460) return { ...result, code }
        if (!response.ok || code !== 200) throw new ApiError(result.msg || '请求失败', code, method !== 'GET' && (response.status >= 500 || code >= 500))
        return result
      } catch (error) {
        if (error instanceof ApiError) throw error
        throw new ApiError('连接中断或超时，结果尚未确认，请重试原操作', 0, method !== 'GET')
      } finally { clearTimeout(timer); signal?.removeEventListener('abort', abort) }
    }
  }
}
const apiBase = import.meta.env.VITE_API_BASE_URL || (import.meta.env.DEV ? '/dev-api' : '/prod-api')
const sessionAuth = {
  token: () => sessionStorage.getItem('forgeflow-v3-token'),
  expired: () => window.dispatchEvent(new Event('forgeflow-session-expired'))
}
export const api = createClient({ base: apiBase, ...sessionAuth })
export const coloringApi = createClient({
  base: apiBase.replace(/\/$/, '') + '/api/coloring',
  ...sessionAuth
})
export const labels = { PENDING_REVIEW:'生产资料待核', HISTORICAL_UNACTIVATED:'历史订单 · 未启用', ACTIVE:'生产中', ON_HOLD:'返工待审批', WAIT_CLOSE:'生产完成，待核对发货', SAMPLE_HOLD:'待样品确认或开单员放行',SHIPPED:'已发货，待客户确认', CLOSED:'已关单', CANCELED:'已取消',
  COMPLETED:'已完成',
  BLOCKED:'未轮到', WAIT_RECEIVE:'待接收', IN_PROGRESS:'生产中', DONE:'已完成', SKIPPED:'已跳过', HISTORICAL_UNKNOWN:'历史状态待核实', ROUTE_HOLD:'路线暂停', REWORK_HOLD:'返工暂停', CONFIRMED:'已确认', FINISHED:'已完成', PREPARE:'草稿' }
export const label = value => labels[value] || value || '—'
export const actionSpecs = {
  RECEIVE_START: { label:'接收并开始', path:'receive-start', stage:true },
  COMPLETE: { label:'完成本部门', path:'complete', stage:true },
  REQUEST_REWORK: { label:'申请返工', path:'request-rework', stage:true, reason:true },
  RESOLVE_REWORK: { label:'审批返工', path:'resolve-rework', reason:true, target:true },
  CANCEL: { label:'取消订单', path:'cancel', reason:true }
}
