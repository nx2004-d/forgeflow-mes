import { clearSession, getToken, goToLogin } from './auth'

function defaultApiBaseUrl() {
  if (typeof window !== 'undefined' && window.location && window.location.hostname) {
    return `${window.location.protocol}//${window.location.hostname}:48080`
  }
  return 'http://127.0.0.1:48080'
}

const configuredBase = typeof __FORGEFLOW_API_BASE_URL__ === 'undefined' ? '' : __FORGEFLOW_API_BASE_URL__
export const API_BASE_URL = (configuredBase || defaultApiBaseUrl()).replace(/\/+$/, '')

function redirectToLogin() {
  clearSession()
  goToLogin()
}

export function request(options) {
  const auth = options.auth !== false
  const token = getToken()
  const header = {
    'content-type': 'application/json',
    ...(options.header || {}),
  }

  if (auth && token) {
    header.Authorization = `Bearer ${token}`
  }

  return new Promise((resolve, reject) => {
    uni.request({
      url: `${API_BASE_URL}${options.url}`,
      method: options.method || 'GET',
      data: options.data,
      header,
      timeout: options.timeout || 15000,
      success(response) {
        const body = response.data || {}
        const code = Number(body.code)

        if (response.statusCode === 401 || code === 401) {
          redirectToLogin()
          const error = new Error(body.msg || '登录状态已失效')
          error.code = 401
          error.data = body.data
          reject(error)
          return
        }

        if (response.statusCode < 200 || response.statusCode >= 300 || code !== 200) {
          const error = new Error(body.msg || `请求失败（${response.statusCode}）`)
          error.code = code || response.statusCode
          error.uncertain = (options.method || 'GET') !== 'GET' && (response.statusCode >= 500 || code >= 500 || !Number.isFinite(code))
          error.data = body.data
          reject(error)
          return
        }

        resolve(body)
      },
      fail(error) {
        const message = error && error.errMsg
          ? error.errMsg.replace(/^request:fail\s*/, '')
          : '无法连接 FORGEFLOW MES 服务'
        const failure = new Error(message)
        failure.code = 0
        failure.uncertain = (options.method || 'GET') !== 'GET'
        reject(failure)
      },
    })
  })
}

export function get(url, data, options = {}) {
  return request({ ...options, url, data, method: 'GET' })
}

export function post(url, data, options = {}) {
  return request({ ...options, url, data, method: 'POST' })
}

export function del(url, data, options = {}) {
  return request({ ...options, url, data, method: 'DELETE' })
}

// Dedicated coloring workbench request helper: isolated /api/coloring namespace.
export function coloringRequest(path, options = {}) {
  return request({ ...options, url: `/api/coloring${path}` })
}

