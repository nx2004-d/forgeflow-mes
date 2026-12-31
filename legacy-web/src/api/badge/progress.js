import request from '@/utils/request'

export function getOrderProgressBoard(query) {
  return request({
    url: '/badge/admin/progress/board',
    method: 'get',
    params: query
  })
}
