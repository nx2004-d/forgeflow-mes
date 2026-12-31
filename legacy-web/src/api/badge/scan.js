import request from '@/utils/request'

export function getScanOptions() {
  return request({
    url: '/badge/admin/scan/options',
    method: 'get'
  })
}

export function getScanOrder(orderNo) {
  return request({
    url: '/badge/admin/scan/order',
    method: 'get',
    params: { orderNo }
  })
}

export function submitScanProgress(data) {
  return request({
    url: '/badge/admin/scan/report',
    method: 'post',
    data
  })
}

export function qrImageUrl(target) {
  return process.env.VUE_APP_BASE_API + '/badge/public/qrcode?target=' + encodeURIComponent(target)
}
