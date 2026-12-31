import request from '@/utils/request'

// 查询产品/材料分类列表
export function listItemType(query) {
  return request({
    url: '/mes/md/itemtype/list',
    method: 'get',
    params: query
  })
}

// 查询产品/材料分类列表（排除节点）
export function listItemTypeExcludeChild(itemTypeId) {
  return request({
    url: '/mes/md/itemtype/list/exclude/' + itemTypeId,
    method: 'get'
  })
}

// 查询产品/材料分类详细
export function getItemType(itemTypeId) {
  return request({
    url: '/mes/md/itemtype/' + itemTypeId,
    method: 'get'
  })
}

// 查询产品/材料分类下拉树结构
export function treeselect(query) {
  return request({
    url: '/mes/md/itemtype/treeselect',
    method: 'get',
    params: query
  })
}


// 新增产品/材料分类
export function addItemType(data) {
  return request({
    url: '/mes/md/itemtype',
    method: 'post',
    data: data
  })
}

// 修改产品/材料分类
export function updateItemType(data) {
  return request({
    url: '/mes/md/itemtype',
    method: 'put',
    data: data
  })
}

// 删除产品/材料分类
export function delItemType(itemTypeId) {
  return request({
    url: '/mes/md/itemtype/' + itemTypeId,
    method: 'delete'
  })
}
