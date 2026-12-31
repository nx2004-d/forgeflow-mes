import { shallowRef } from 'vue'
import { uuidV4 } from './uuid'
import { artBody, artIssue } from './quality-artwork.js'

export const qualityPrompt = shallowRef(null)
export const qualityModes = { SELF:'自检', PEER:'互检', SPECIAL:'专检' }
export const reasons = ['色差','划痕','漏色','变形','脱落','其他']
export const dispositions = { REWORK:'返工', SCRAP:'报废申请', HOLD:'待确认' }
export const qualitySaved = '异常已保存，本次交接暂缓。请到「质量中心」查看待办。'

export function requestQualityCheck(data, { signal, isCurrent } = {}) {
  if (!data?.ticket || !Object.hasOwn(qualityModes, data.mode) || !Number.isSafeInteger(data.quantity) || data.quantity < 1)
    throw new Error('质检信息不完整，请刷新工单后重试。')
  if (qualityPrompt.value) throw new Error('请先处理已打开的质检，再提交本次操作。')
  if (!isCurrent) {
    const token = sessionStorage.getItem('forgeflow-v3-token')
    isCurrent = () => !!token && token === sessionStorage.getItem('forgeflow-v3-token')
  }
  if (signal?.aborted || !isCurrent()) return Promise.resolve(null)
  return new Promise(resolve => {
    function cancel() { finish(null) }
    function finish(result) {
      if (qualityPrompt.value?.finish !== finish) return
      signal?.removeEventListener('abort', cancel)
      qualityPrompt.value = null
      resolve(result)
    }
    qualityPrompt.value = { data, isCurrent, finish, cancel }
    signal?.addEventListener('abort', cancel, { once:true })
  })
}

export function needsPhoto(data, abnormal) {
  if (data.samplePhotoId) return false
  if (data.artCheck && abnormal) return true
  if (data.artCheck && !data.recheck && data.photoRequired===false) return false
  if (data.recheck || data.photoRequired) return true
  if (data.existingRejected > 0 && data.sourcePhoto === true) return false
  return abnormal || data.mode === 'SPECIAL'
}

export function qualityIssue(data, form) {
  if (data.existingRejected > 0 && (!form.abnormal || form.rejected !== data.existingRejected || form.disposition !== 'REWORK'))
    return '原质检已判定，不可修改不良件数或处理方式。'
  if (form.abnormal) {
    const count = Number(form.rejected)
    if (!Number.isSafeInteger(count) || count < 1 || count > data.quantity)
      return '请填写 1 到 ' + data.quantity + ' 之间的整数件数。'
    if (!reasons.includes(form.reason)) return '请选择不良原因。'
    if (!form.targetStageId || !data.targets?.some(stage => stage.stageId === form.targetStageId))
      return '请选择本工序或本单上游的责任工序。'
    if (!Object.hasOwn(dispositions, form.disposition)) return '请选择处理方式。'
    if (form.reason === '其他' && !form.remark.trim()) return '请说明具体的不良原因。'
    if (form.remark.length > 300) return '说明不能超过 300 字。'
  }
  const problem=artIssue(data.artCheck,form.artCheck,form.abnormal ? form.rejected : 0)
  if (problem) return problem
  if (needsPhoto(data, form.abnormal) && !form.file) return '请拍照或从相册添加一张质检照片。'
  return ''
}

export function qualityBody(data, form) {
  const issue = qualityIssue(data, form)
  if (issue) throw new Error(issue)
  const body = new FormData()
  body.set('ticket', data.ticket)
  body.set('operationId', uuidV4())
  body.set('rejected', form.abnormal ? form.rejected : 0)
  if (form.abnormal) {
    for (const key of ['reason','targetStageId','disposition','remark']) body.set(key, String(form[key]).trim())
  }
  if (data.artCheck) body.set('artCheck', JSON.stringify(artBody(form.artCheck)))
  if (form.file) body.set('file', form.file)
  return body
}
