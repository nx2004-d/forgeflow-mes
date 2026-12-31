function positive(value) { return /^[1-9]\d*$/.test(String(value || '')) }

export const mouldPhotoCategories = [
  { id:'upper', label:'上件' }, { id:'lower', label:'下件' },
  { id:'front', label:'正模' }, { id:'back', label:'背模' }
]
export const legacyMouldPhotoCategories = [
  { id:'top-front', label:'上件 · 正模' }, { id:'top-back', label:'上件 · 背模' },
  { id:'bottom-front', label:'下件 · 正模' }, { id:'bottom-back', label:'下件 · 背模' }
]
const allCategories = [...mouldPhotoCategories, ...legacyMouldPhotoCategories]

export function mouldPhotoLabel(slotId) {
  return allCategories.find(category => category.id === slotId)?.label || ''
}

export function stagePhotoContentPath(orderId, photo) {
  if (!positive(orderId)) throw new Error('缺少可核验订单，不能加载工序照片。')
  const path = String(photo?.contentUrl || '')
  if (/^\/mes\/batch-progress\/evidence\/[1-9]\d*\/content$/.test(path)) return path
  const own = new RegExp('^/mes/orders/' + String(orderId) + '/stage-photos/[1-9]\\d*/content$')
  if (own.test(path)) return path
  throw new Error('照片地址不属于当前订单的私有接口，请核对证据。')
}

export function stagePhotosInCurrentRound(stage, photos = []) {
  return photos.filter(photo => String(photo.stageId) === String(stage.stageId) && Number(photo.attemptNo) === Number(stage.attemptNo))
}

function newestFirst(a, b) {
  const time = value => typeof value === 'number' ? value : Date.parse(String(value || '').replace(' ', 'T')) || 0
  // Stable tie-breaking prefers a higher persisted ID; never borrow an earlier rework round.
  return time(b.createdAt) - time(a.createdAt) || Number(b.photoId || b.evidenceId || 0) - Number(a.photoId || a.evidenceId || 0)
}

export function latestStagePhoto(stage, photos = []) {
  return stagePhotosInCurrentRound(stage, photos).sort(newestFirst)[0] || null
}

export function mouldStagePhotos(stage, photos = []) {
  const matches = stagePhotosInCurrentRound(stage, photos).sort(newestFirst)
  const classified = mouldPhotoCategories.flatMap(category =>
    matches.filter(photo => photo.slot === category.id).map(photo => ({ photo, label:category.label })))
  const legacy = legacyMouldPhotoCategories.flatMap(category => {
    const photo = matches.find(item => item.slot === category.id)
    return photo ? [{ photo, label:category.label }] : []
  })
  return [...classified, ...legacy, ...matches.filter(photo => !mouldPhotoLabel(photo.slot)).map(photo => ({ photo, label:'未分类照片' }))]
}
