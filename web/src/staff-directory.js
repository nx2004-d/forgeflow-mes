import { ref } from 'vue'
import { api } from './api'

export const UNCLASSIFIED = 'UNCLASSIFIED'
export const ids = values => (values || []).map(String)
export const sameIds = (left, right) => {
  const a = new Set(ids(left)), b = new Set(ids(right))
  return a.size === b.size && [...a].every(value => b.has(value))
}
export const modeLabel = mode => ({ DEFAULT:'默认权限', CUSTOM:'自定义', LEGACY:'原有授权', KEEP:'保留当前授权' }[mode] || '原有授权')

const permissionNames = {
  'mes:pro:workorder:add':'创建订单', 'mes:pro:workorder:list':'生产订单列表',
  'mes:pro:workorder:query':'查看订单详情', 'mes:pro:workorder:edit':'修改订单',
  'mes:order:edit:production':'完善生产资料', 'mes:order:artwork:read':'查看授权图稿',
  'mes:order:artwork:upload':'上传图稿', 'mes:order:artwork:download':'下载图稿',
  'mes:order:artwork:remove':'删除图稿', 'mes:order:print':'打印生产单',
  'mes:order:approve':'生产单变更审批', 'mes:order:finance:read':'查看财务资料',
  'mes:order:finance:edit':'编辑财务资料', 'mes:sales:work':'客户确认与业务售后',
  'mes:service:judge':'售后判责', 'mes:mould:intake':'刻模登记、照片及报工',
  'mes:stamping:work':'冲压品检（按材料组）', 'mes:stamping:produce:iron':'铁料冲压生产',
  'mes:stamping:produce:other':'其他材料冲压生产', 'mes:plating:work':'电镀外发、回货等基础作业',
  'mes:plating:manage':'电镀管理、质检及返镀', 'mes:coating:reconcile':'电镀补报审批',
  'mes:coating:review':'电镀照片核对', 'mes:coloring:work':'上色作业',
  'mes:coloring:assign':'上色分工', 'mes:printing:work':'印刷作业',
  'mes:printing:manage':'印刷派送管理', 'mes:packaging-qc:work':'包装品检及交接',
  'mes:shipping:work':'实际发货', 'mes:shipping:manage':'出货管理与提醒',
  'mes:route:inspect':'生产路线品检', 'mes:route:manage':'生产路线管理',
  'badge:flow:receive':'工序签收', 'badge:flow:complete':'工序完工',
  'badge:flow:rework:request':'申请返工', 'badge:flow:rework:approve':'返工审批',
  'badge:progress:board':'进度看板', 'badge:progress:report':'本岗进度报工',
  'badge:progress:report:any':'跨部门报工',
  '*:*:*':'全部系统权限'
}
export const permissionLabel = key => permissionNames[key] || key

export function namedMembers(members, selected, fallbackName) {
  return ids(selected).map(value => members.find(item => String(item.id) === value)
    || { id:value, name:`不可用${fallbackName}（${value}）`, enabled:false, selectable:false })
}
export function useStaffCatalog() {
  const catalog = ref({ departments:[], templates:[], roles:[], workshops:[], roleCategories:[] })
  const catalogError = ref('')
  const catalogReady = ref(false)
  const catalogBusy = ref(false)
  let sequence = 0
  async function loadCatalog() {
    const current = ++sequence
    catalogBusy.value = true
    catalogError.value = ''
    try {
      const { data } = await api('/mes/staff/catalog')
      if (current !== sequence) return false
      catalog.value = {
        departments:(data.departments || []).sort((a,b) => (a.sort || 0) - (b.sort || 0)),
        templates:data.templates || [], roles:data.roles || [], workshops:data.workshops || [], roleCategories:data.roleCategories || []
      }
      catalogReady.value = true
      return true
    } catch (error) {
      if (current === sequence) {
        catalogReady.value = false
        catalogError.value = error.message
      }
      return false
    } finally {
      if (current === sequence) catalogBusy.value = false
    }
  }
  return { catalog, catalogError, catalogReady, catalogBusy, loadCatalog }
}

export function grantChanges(catalog, currentRoleIds, currentWorkshopIds, nextRoleIds, nextWorkshopIds) {
  const changes = (members, current, next, fallbackName) => {
    const before = ids(current), after = ids(next)
    return {
      added:namedMembers(members, after.filter(value => !before.includes(value)), fallbackName),
      removed:namedMembers(members, before.filter(value => !after.includes(value)), fallbackName)
    }
  }
  return {
    roles:changes(catalog.roles,currentRoleIds,nextRoleIds,'角色'),
    workshops:changes(catalog.workshops,currentWorkshopIds,nextWorkshopIds,'工序')
  }
}
