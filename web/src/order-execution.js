export const isExecutionOrder = order => order?.templateVersion === 'explicit-v1' || !!order?.execution

export const crafts = ['烤漆','仿珐琅','Die-struck','3D Casting','3D Enamels','Offset Print','UV','UV 3D']
export const materials = ['铁','铜','铝','锌合金','压合金','无']
export const printMethods = ['丝网印刷','UV','移印','胶印','丝印','数码印','喷印']
export const stages = {blank:'制胚',plating:'电镀',coloring:'上色',print:'印刷',sample:'打样'}
export const showSequence = model => model.plating === true && model.coloring === true
  && !!model.craft && !['烤漆','仿珐琅'].includes(model.craft)

// Keep free-text instructions intact when selecting an exact craft or material.
export function syncExecutionField(sheet, kind, value) {
  const key = kind==='craft' ? 'processRequirements' : 'materialDescription'
  const values = kind==='craft' ? crafts : materials
  const raw = sheet[key] || ''
  if (!raw.trim() || values.includes(raw.trim())) sheet[key] = value
  else if (kind==='craft' && value) {
    const known = /烤漆|仿珐琅|Die-struck|3D Casting|3D Enamels|Offset Print|UV 3D|UV/gi
    if (raw.match(known)?.length===1) sheet[key] = raw.replace(known,value)
  }
}

export function serialError(serial, original) {
  const value = String(serial ?? '').trim()
  if (!/^\d{1,18}$/.test(value) || !/[1-9]/.test(value)) return '请填写 1 至 18 位正整数生产流水号。'
  if (value.replace(/^0+/,'') === String(original).replace(/^0+/,'')) return '续单请填写新流水号，原订单的流水号不能重复使用。'
  return ''
}

// Only the inputs the caller actually chose belong to a new revision.
export function executionValues(input, reorder = false) {
  const data = {}
  function text(key) {
    if (input[key]?.trim()) data[key] = input[key].trim()
  }
  function number(key) {
    const n = Number(input[key])
    if (Number.isSafeInteger(n) && n > 0) data[key] = n
  }
  for (const key of Object.keys(stages)) {
    if (typeof input[key] === 'boolean') data[key] = input[key]
  }
  for (const key of ['craft','material','searchId','artworkSha256']) text(key)
  if (data.craft?.includes('3D') && typeof input.artwork3d==='boolean') data.artwork3d = input.artwork3d
  number('salesUserId')
  if (data.blank) {
    number('mouldUserId')
    number('mouldCount')
    if (reorder && typeof input.reuse === 'boolean') data.reuse = input.reuse
  }
  if (showSequence(data)) text('sequence')
  if (data.plating) text('platingFactory')
  if (data.coloring) text('colorNote')
  if (data.print) for (const key of ['printOperator','printMethod','printColorNote']) text(key)
  if (data.sample) {
    number('sampleQuantity')
    text('confirmation')
  }
  return data
}

export function executionDraft({productionSheet,execution,artworkId,reorderSourceId}) {
  return {productionSheet,execution:executionValues(execution,!!reorderSourceId),...(artworkId ? {artworkId:Number(artworkId)} : {})}
}

export async function digestArtwork(file) {
  if (!file || !globalThis.crypto?.subtle) return ''
  const digest = await crypto.subtle.digest('SHA-256',await file.arrayBuffer())
  return Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2,'0')).join('')
}
