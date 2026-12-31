import request from '@/utils/request'

export function getMiniBinding(userId) {
  return request({
    url: '/badge/admin/mini/binding/' + userId,
    method: 'get'
  })
}

export function generateMiniBindingCode(userId) {
  return request({
    url: '/badge/admin/mini/binding-code/' + userId,
    method: 'post'
  })
}

export function unbindMiniUser(userId) {
  return request({
    url: '/badge/admin/mini/binding/' + userId,
    method: 'delete'
  })
}
