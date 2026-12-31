export const crafts = ['烤漆', '仿珐琅']
export const materials = ['铁', '铜', '铝', '锌合金', '压合金']
export const methodOf = material => material?.endsWith('合金') ? '合金模' : '压模'

const stages = {
  '001':'黑白稿', '002':'刻模', '005':'冲压品检', '025':'合金胚子品检',
  '008':'电镀前', '009':'电镀后', '011':'上色过程', '013':'上色打样过程',
  '014':'上色打样样品', '026':'上色样品品检', '015':'印刷样品',
  '016':'去印刷', '017':'印刷回', '020':'包装品检', '021':'出货'
}
export const coreNames = ['印刷', '模具照片', ...Object.values(stages)]
export const codeOf = key => 'FORGEFLOW-N' + key

export function matchSheet(sheet) {
  // Keep ambiguous source wording unresolved, as in mes_route_source_v.
  const text = String(sheet.processRequirements || '')
  const found = crafts.filter(name => text.includes(name))
  const negativeCraft = /(不做|无需|不用|不需要|不要|取消|非|没有|无须|免|无)\s*(烤漆|仿珐琅)/.test(text)
  const material = String(sheet.materialDescription || '').trim()
  const source = [text,sheet.productionInstructions,sheet.remark].join(',')
  const remaining = source.replace(/(无需|不需要|不做|不用|不要|取消|没有|无须|无|免)\s*(UV印刷|UV|印刷|丝印|移印|数码印|喷印)/gi, '')
  const positive = /印刷|丝印|移印|数码印|喷印|UV/i.test(remaining)
  return {
    relevant: found.length > 0,
    craft: found.length === 1 && !negativeCraft ? found[0] : '',
    material: materials.includes(material) ? material : '',
    print: positive && remaining !== source ? null : positive
  }
}

export function groups({craft, material, method, print, reuse}) {
  const plating = ['008', '009'], coloring = ['011', '013', '014', '026']
  return [
    ['001'], ...(reuse ? [] : [['002']]), [(method || methodOf(material)) === '合金模' ? '025' : '005'],
    ...(craft === '烤漆' ? [plating, coloring] : [coloring, plating]),
    ...(print ? [['015','016','017']] : []), ['020','021']
  ].map(keys => ({code:codeOf(keys.at(-1)), names:keys.map(key => stages[key])}))
}

export function matchTemplate(templates, spec) {
  return templates.find(t => t.enabled && t.craft === spec.craft && t.method === methodOf(spec.material) && t.print === spec.print)
}

export function templateExtras(template, reuse) {
  return (template?.extras || []).map(({afterCode, name, workshopId}) => ({
    afterCode: reuse && afterCode === codeOf('002') ? codeOf('001') : afterCode, name, workshopId
  }))
}

export function quantityIssue(total, values) {
  if (!Number.isSafeInteger(Number(total)) || Number(total) <= 0) return '订单数量未核实，请联系开单员核对整单件数。'
  for (const [field, value] of Object.entries(values)) {
    if (value === '' || value == null || !Number.isSafeInteger(Number(value)) || Number(value) < 0) return '请填写' + field + '件数，使用非负整数。'
    const diff = total - Number(value)
    if (diff) return field + (diff > 0 ? '少' : '多') + Math.abs(diff) + ' 件，' +
      ('累计实收' in values ? '请合金部门核对累计收发，可先暂存。' : '请与上道工序核对，若不合格请申请返工。')
  }
  return ''
}

export function returnTargets(order) {
  const index = order.stages.findIndex(s => s.stageId === order.currentStageId)
  const excluded = ['009','013','014','016','017','021'].map(codeOf)
  return order.stages.slice(0, index + 1).filter(s => !excluded.includes(s.code) && s.status !== 'SKIPPED')
}
