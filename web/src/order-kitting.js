export const actions = {
  create:'新增需求', revise:'调整需求', verify:'实物确认', apply:'申请替代', approve:'确认替代', reject:'驳回替代'
}
export const substitution = { PENDING:'替代待确认', APPROVED:'已确认替代', REJECTED:'替代已驳回' }

export function quantity(value) {
  return value == null ? '未知' : String(value).replace(/(\.\d*?[1-9])0+$|\.0+$/, '$1')
}

export function state(item) {
  if (item.substitutionStatus === 'PENDING') return '替代待确认'
  if (item.confirmedQty == null || item.shortage == null) return '待实测'
  return Number(item.shortage) > 0 ? '缺 ' + quantity(item.shortage) + item.unit : '数量已足'
}

export function start(action, item = {}) {
  const form = { action, evidence:'' }
  if (action === 'create') return { ...form, bomLineId:item.bomLineId || null,
    material:item.material || '', materialCode:item.materialCode || '', unit:item.unit || '',
    requiredQty:item.requiredQty || '', owner:'' }
  Object.assign(form, { id:item.id, revision:item.revision })
  if (action === 'revise') Object.assign(form,{ owner:item.owner, requiredQty:quantity(item.requiredQty) })
  if (action === 'verify') Object.assign(form,{ confirmedQty:'', actualCost:item.actualCost ?? '' })
  if (action === 'apply') Object.assign(form,{ substitute:'', substituteCode:'', oldScope:'', newScope:'' })
  return form
}

export function problem(form) {
  const blank = value => !String(value ?? '').trim()
  if ('material' in form && (blank(form.material) || blank(form.unit))) return '请填写物料名称和单位'
  if ('owner' in form && blank(form.owner)) return '请填写跟进责任人'
  const validQty = value => /^\d{1,12}(\.\d{1,4})?$/.test(value)
  if ('requiredQty' in form && (!validQty(form.requiredQty) || Number(form.requiredQty) <= 0)) return '请填写大于零的需求量，最多 4 位小数'
  if ('confirmedQty' in form && !validQty(form.confirmedQty)) return '请填写本单实测数量，缺货填 0，最多 4 位小数'
  if (form.actualCost && !/^\d{1,12}(\.\d{1,2})?$/.test(form.actualCost)) return '请填写非负实际总额，最多 2 位小数'
  if ('substitute' in form && [form.substitute,form.oldScope,form.newScope].some(blank)) return '请填写替代物料和新旧批次范围'
  return blank(form.evidence) ? '请填写依据或来源凭证' : ''
}
