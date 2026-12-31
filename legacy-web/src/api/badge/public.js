import request from '@/utils/request'

export function getPublicOrder(token) {
  return request({
    url: '/badge/public/orders/' + encodeURIComponent(token),
    method: 'get',
    headers: {
      isToken: false
    }
  })
}

export function publishProcardLink(cardId) {
  return request({
    url: '/badge/admin/procard/' + cardId + '/publish',
    method: 'post',
    headers: {
      'X-Badge-Api-Base': process.env.VUE_APP_BASE_API
    }
  })
}

export function publishWorkorderLink(workorderId) {
  return request({
    url: '/badge/admin/workorder/' + workorderId + '/publish',
    method: 'post',
    headers: {
      'X-Badge-Api-Base': process.env.VUE_APP_BASE_API
    }
  })
}
