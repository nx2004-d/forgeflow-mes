<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { api } from '../api'
import { stageFile, stagedFiles, removeStaged } from '../artwork-store'
import { uuidV4 } from '../uuid'
import { cropImage, mediaKind, optionalMediaSha256, sampleVideo } from '../recognition-loop-media'

const props = defineProps({ modelValue: Boolean, userId: [String, Number], initialPhoto: File })
const emit = defineEmits(['update:modelValue'])
const scope = 'recognition-loop:pending-review'
const fileInput = ref(null), original = ref(null), mediaUrl = ref(''), frames = ref([]), sampleIndex = ref(0)
const scene = ref('UNKNOWN'), consent = ref(false), busy = ref(false), error = ref(''), result = ref(null), storageReady = ref(false)
const candidateId = ref(''), artworkId = ref(''), artworkUrl = ref(''), artworkError = ref(''), displayedArtworkSha256 = ref('')
const manualSerial = ref(''), manualCandidate = ref(null)
const decision = ref(''), reason = ref(''), receipt = ref(null), pending = ref(null), cropUrl = ref('')
const pendingReason = ref(''), tasks = ref([]), taskError = ref(''), loadedTask = ref(null), receiptKind = ref('')
const drag = ref(null), box = ref(null), imageElement = ref(null)
const mediaSha256 = ref(null), attempts = ref([]), activeAttempt = ref(null), batchProgress = ref('')
let artworkEpoch = 0, mediaEpoch = 0
const sample = computed(() => frames.value[sampleIndex.value] || null)
const candidates = computed(() => {
  const found = Array.isArray(result.value?.candidates) ? result.value.candidates : []
  if (!manualCandidate.value) return found
  if (found.some(c => String(c.workorderId) === String(manualCandidate.value.workorderId))) return found.map(c => String(c.workorderId) === String(manualCandidate.value.workorderId) ? { ...c, ...manualCandidate.value } : c)
  return [...found, manualCandidate.value]
})
const candidate = computed(() => candidates.value.find(row => String(row.workorderId) === String(candidateId.value)))
const artworks = computed(() => Array.isArray(candidate.value?.artworks) ? candidate.value.artworks : [])
const selectedArtwork = computed(() => artworks.value.find(row => String(row.artworkId) === String(artworkId.value)))
const visualComparison = computed(() => (Array.isArray(result.value?.api?.references) ? result.value.api.references : []).filter(row => String(row.workorderId) === String(candidateId.value) && String(row.artworkId) === String(artworkId.value)))
function sameRoi(roi, submitted) {
  if (!submitted) return roi == null
  return !!roi && roi.x === submitted.roiX && roi.y === submitted.roiY && roi.width === submitted.roiWidth && roi.height === submitted.roiHeight
}
const previewReady = computed(() => {
  const r = result.value, a = activeAttempt.value
  if (!a || r?.progressApplied !== false || r?.manualConfirmation !== true || !/^[a-f0-9]{64}$/i.test(String(r?.sourceSha256 || '')) || !/^[a-f0-9]{64}$/i.test(String(r?.analysisSha256 || ''))) return false
  if (!sameRoi(r.roi,a.roi)) return false
  const taskRoi = loadedTask.value?.roi
  return !loadedTask.value || (r.sourceSha256 === loadedTask.value.sourceSha256 && r.analysisSha256 === loadedTask.value.analysisSha256 && sameRoi(r.roi,taskRoi ? { roiX:taskRoi.x,roiY:taskRoi.y,roiWidth:taskRoi.width,roiHeight:taskRoi.height } : null))
})
const canResolveReviewed = computed(() => !!loadedTask.value && receiptKind.value === 'REVIEW' && ['MATCH','DIFFERENT'].includes(receipt.value?.decision) && receipt.value?.sourceSha256 === loadedTask.value.sourceSha256 && receipt.value?.analysisSha256 === loadedTask.value.analysisSha256 && !!receipt.value?.annotationId)
const lockedReason = computed(() => {
  if (busy.value) return batchProgress.value || '正在处理识别或审核请求，请等本次操作完成。'
  if (!pending.value) return ''
  if (pending.value.mode === 'TASK') return '待办保存结果未确认，请先点“重试原待办”。'
  if (pending.value.mode === 'RESOLVE') return '待办处理结果未确认，请先点“重试原处理”。'
  return '上次审核结果未确认，请先查询审核回执或重试原审核。'
})
const storageReason = computed(() => storageReady.value ? ''
  : error.value ? '无法读取待确认记录，请检查浏览器存储后重新打开审核。' : '正在读取本机审核记录，请稍候。')
const mediaLock = computed(() => lockedReason.value || storageReason.value)
const taskReason = computed(() => mediaLock.value || (!sample.value ? '请先恢复待办原图，再处理此待办。' : ''))
const previewReason = computed(() => {
  if (lockedReason.value) return lockedReason.value
  if (previewReady.value) return ''
  if (!result.value) return '请先识别当前原图或框选区域。'
  return '识别回执不完整或与原图、区域不符，请重新识别原图或原区域。'
})
const reviewReason = computed(() => {
  if (previewReason.value || storageReason.value) return previewReason.value || storageReason.value
  if (!sample.value) return '请重新选择图片或视频帧并识别。'
  if (!candidate.value) return candidates.value.length ? '请先选择候选订单，再核对图稿。' : '请按完整流水号查找订单和图稿。'
  if (!artworks.value.length) return '该订单缺少可核对图稿，请核对流水号或联系管理员补图。'
  if (!selectedArtwork.value) return '请选择本次核对的对照图稿。'
  if (!displayedArtworkSha256.value) {
    if (!artworkError.value) return '正在读取对照图稿，请等图片显示后再核对。'
    return artworkError.value.includes('请') ? artworkError.value : '对照图稿读取失败，请重新选择图稿。'
  }
  if (!decision.value) return '请核对两张图片，选择你的判断并填写依据。'
  return reason.value.trim() ? '' : '请填写判断依据或原因。'
})
function release(url) { if (url?.startsWith('blob:')) URL.revokeObjectURL(url) }
function clearMedia() { release(mediaUrl.value); release(cropUrl.value); mediaUrl.value = ''; cropUrl.value = ''; box.value = null }
function clearArtwork() { release(artworkUrl.value); artworkUrl.value = ''; artworkError.value = ''; displayedArtworkSha256.value = '' }
function close() { if (!busy.value) emit('update:modelValue', false) }
function statusText(value) {
  if (!value) return '未执行'
  if (typeof value === 'string') return value
  return [value.state, value.reason, value.text].filter(Boolean).join(' · ') || '无结果'
}
function resetResult() { result.value = null; activeAttempt.value = null; receipt.value = null; candidateId.value = ''; artworkId.value = ''; manualCandidate.value = null; manualSerial.value = ''; decision.value = ''; reason.value = ''; clearArtwork() }
watch(() => props.modelValue, async (open, _, onCleanup) => {
  if (!open) return
  const initialPhoto = props.initialPhoto
  let current = true
  onCleanup(() => { current = false })
  error.value = ''
  storageReady.value = false
  void loadTasks()
  try {
    const rows = await stagedFiles(props.userId, scope)
    if (!current) return
    pending.value = rows[0] || null
    storageReady.value = true
  } catch {
    if (current) error.value = '无法读取本地待确认的审核记录，请检查浏览器存储。'
    return
  }
  if (!initialPhoto || pending.value) return
  if (loadedTask.value) {
    error.value = '已保留恢复的待核对原图，待识别的模具照片仍在上传窗口。'
    return
  }
  if (busy.value) return
  consent.value = false
  scene.value = 'UNKNOWN'
  await selectMedia(initialPhoto)
})
watch(sample, row => {
  clearMedia(); resetResult()
  if (row?.file) mediaUrl.value = URL.createObjectURL(row.file)
})
watch([candidateId, artworkId], async () => {
  const epoch = ++artworkEpoch; clearArtwork()
  if (!candidate.value || !selectedArtwork.value) return
  try {
    const blob = await api(`/mes/orders/${candidate.value.workorderId}/artworks/${selectedArtwork.value.artworkId}/content`, { responseType: 'blob' })
    if (epoch !== artworkEpoch) return
    if (!(blob instanceof Blob) || !['image/jpeg','image/png'].includes(blob.type)) throw new Error('图稿图片无法显示。')
    const digest = await optionalMediaSha256(blob)
    if (epoch !== artworkEpoch) return
    if (!digest) throw new Error('浏览器无法校验图稿哈希，请使用安全连接。')
    if (selectedArtwork.value?.sha256 && digest.toLowerCase() !== String(selectedArtwork.value.sha256).toLowerCase()) throw new Error('图稿与识别结果不一致，请重新识别。')
    displayedArtworkSha256.value = digest
    artworkUrl.value = URL.createObjectURL(blob)
  } catch (e) { if (epoch === artworkEpoch) artworkError.value = e.message }
})
onBeforeUnmount(() => { ++mediaEpoch; ++artworkEpoch; clearMedia(); clearArtwork() })
function chooseFile(event) {
  const selected = event.target.files?.[0]; event.target.value = ''
  void selectMedia(selected)
}
async function selectMedia(selected) {
  if (!selected || pending.value || busy.value || !storageReady.value) return
  const kind = mediaKind(selected)
  if (!kind) { error.value = '请选择 10MB 以内的 PNG/JPEG 图片，或 150MB 以内的 MP4/WebM 视频。'; return }
  const epoch = ++mediaEpoch
  original.value = selected; loadedTask.value = null; frames.value = []; attempts.value = []; mediaSha256.value = null; sampleIndex.value = 0; clearMedia(); resetResult(); error.value = ''
  if (kind === 'image') { frames.value = [{ file: selected, timeMs: null }]; return }
  busy.value = true
  try { const [next, digest] = await Promise.all([sampleVideo(selected), optionalMediaSha256(selected)]); if (epoch === mediaEpoch) { frames.value = next; mediaSha256.value = digest } }
  catch (e) { if (epoch === mediaEpoch) error.value = e.message }
  finally { if (epoch === mediaEpoch) busy.value = false }
}
function normalisedBox() {
  if (!box.value || box.value.width < .03 || box.value.height < .03) throw new Error('请先框选足够大的区域。')
  const x = Math.max(0, Math.round(box.value.x * 1000)), y = Math.max(0, Math.round(box.value.y * 1000))
  const right = Math.min(1000, Math.round((box.value.x + box.value.width) * 1000)), bottom = Math.min(1000, Math.round((box.value.y + box.value.height) * 1000))
  return { roiX:x, roiY:y, roiWidth:right-x, roiHeight:bottom-y }
}
function appendProvenance(form, item) {
  if (item.frameTimeMs !== null && item.frameTimeMs !== undefined) form.append('frameTimeMs', String(item.frameTimeMs))
  if (item.originalMediaSha256) form.append('originalMediaSha256', item.originalMediaSha256)
  if (item.roi) for (const [key,value] of Object.entries(item.roi)) form.append(key, String(value))
}
async function performPreview(index, roi = null) {
  const frame = frames.value[index], current = { id:uuidV4(), index, file:frame.file, frameTimeMs:frame.timeMs, originalMediaSha256:mediaSha256.value, roi, scene:scene.value }
  try {
    const form = new FormData(); form.append('file', current.file, current.file.name); form.append('operationId', current.id)
    form.append('scene', current.scene); form.append('externalProcessingConsent', String(consent.value)); appendProvenance(form,current)
    const data = (await api('/mes/orders/recognition-loop/preview', { method: 'POST', body: form, timeoutMs: 420000 })).data
    if (data?.progressApplied !== false || data?.manualConfirmation !== true) throw new Error('服务未明确返回人工审核及未报工标记，结果不能用于审核。')
    current.data = data
  } catch (e) { current.error = e.code === 404 ? '当前服务尚未提供此识别回路。' : e.message }
  attempts.value.push(current)
  return current
}
async function activateAttempt(item) {
  sampleIndex.value = item.index; await nextTick(); resetResult(); activeAttempt.value = item; result.value = item.data || null
  box.value = item.roi ? { x:item.roi.roiX/1000, y:item.roi.roiY/1000, width:item.roi.roiWidth/1000, height:item.roi.roiHeight/1000 } : null
  if (item.error) error.value = item.error
}
async function preview(region = false) {
  if (!sample.value || busy.value || pending.value || !storageReady.value) return
  let roi = null
  try { if (region) roi = normalisedBox() } catch (e) { error.value = e.message; return }
  busy.value = true; error.value = ''; resetResult()
  try { const entry = await performPreview(sampleIndex.value, roi); await activateAttempt(entry) }
  finally { busy.value = false }
}
async function previewAll() {
  if (frames.value.length < 2 || busy.value || pending.value || !storageReady.value) return
  busy.value = true; error.value = ''; resetResult(); let last
  try {
    for (let i=0; i<frames.value.length; i++) {
      batchProgress.value = `正在识别第 ${i+1} / ${frames.value.length} 帧`
      last = await performPreview(i)
    }
    if (last) await activateAttempt(last)
  } finally { batchProgress.value = ''; busy.value = false }
}
async function findManualOrder() {
  const serial = manualSerial.value.trim()
  if (!/^[0-9]{1,20}$/.test(serial)) { error.value = '请输入完整的数字流水号。'; return }
  if (busy.value || pending.value || !previewReady.value) return
  busy.value = true; error.value = ''; manualCandidate.value = null
  try {
    const data = (await api('/mes/orders', { query:{ serialNo:serial, pageNum:1, pageSize:20 } })).data
    const rows = (Array.isArray(data?.rows) ? data.rows : []).filter(row => String(row.serialNo) === serial && /^[1-9]\d*$/.test(String(row.workorderId)))
    if (rows.length !== 1) throw new Error(rows.length ? '此流水号对应多个订单，请到订单列表核对。' : '未找到该流水号，请检查后重试。')
    const row = rows[0], art = (await api(`/mes/orders/${row.workorderId}/artworks`)).data
    const available = (Array.isArray(art) ? art : []).filter(a => /^[1-9]\d*$/.test(String(a.artworkId)) && (!a.status || a.status === 'READY'))
    manualCandidate.value = { workorderId:row.workorderId, serialNo:row.serialNo, designNo:row.designNo, artworks:available, manualLookup:true }
    candidateId.value = String(row.workorderId); artworkId.value = ''
  } catch (e) { error.value = e.message }
  finally { busy.value = false }
}
function startBox(event) {
  if (!imageElement.value) return
  const rect = imageElement.value.getBoundingClientRect()
  const point = { x: Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width)), y: Math.max(0, Math.min(1, (event.clientY - rect.top) / rect.height)) }
  drag.value = point; box.value = null; event.currentTarget.setPointerCapture(event.pointerId)
}
function endBox(event) {
  if (!drag.value || !imageElement.value) return
  const rect = imageElement.value.getBoundingClientRect(), end = { x: Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width)), y: Math.max(0, Math.min(1, (event.clientY - rect.top) / rect.height)) }
  box.value = { x: Math.min(drag.value.x, end.x), y: Math.min(drag.value.y, end.y), width: Math.abs(drag.value.x - end.x), height: Math.abs(drag.value.y - end.y) }
  drag.value = null
}
async function showCrop() {
  try { const cropped = await cropImage(sample.value?.file, box.value); release(cropUrl.value); cropUrl.value = URL.createObjectURL(cropped) }
  catch (e) { error.value = e.message }
}
async function createReview() {
  if (reviewReason.value) return
  busy.value = true; error.value = ''; receipt.value = null
  try {
    // The exact file, UUID and payload are durable before a request can leave the browser.
    const record = await stageFile(props.userId, scope, sample.value.file, '', {
      mode: 'REVIEW',
      workorderId: candidate.value.workorderId, artworkId: selectedArtwork.value.artworkId,
      sourceSha256: result.value.sourceSha256, scene: activeAttempt.value.scene, frameTimeMs: activeAttempt.value.frameTimeMs,
      expectedReferenceSha256: displayedArtworkSha256.value, expectedAnalysisSha256: result.value.analysisSha256,
      originalMediaSha256: activeAttempt.value.originalMediaSha256, roi: activeAttempt.value.roi ? { ...activeAttempt.value.roi } : null,
      decision: decision.value, reason: reason.value.trim()
    })
    pending.value = record
    await submitPending(record)
  } catch (e) { if (!error.value) error.value = e.message }
  finally { busy.value = false }
}
async function createTask() {
  if (!previewReady.value || !sample.value || !pendingReason.value.trim() || busy.value || pending.value || !storageReady.value || loadedTask.value) return
  busy.value = true; error.value = ''; receipt.value = null
  try {
    const record = await stageFile(props.userId, scope, sample.value.file, '', {
      mode:'TASK', sourceSha256:result.value.sourceSha256, expectedAnalysisSha256:result.value.analysisSha256, scene:activeAttempt.value.scene,
      frameTimeMs:activeAttempt.value.frameTimeMs, originalMediaSha256:activeAttempt.value.originalMediaSha256,
      roi:activeAttempt.value.roi ? { ...activeAttempt.value.roi } : null, reason:pendingReason.value.trim()
    })
    pending.value = record; await submitPending(record); await loadTasks()
  } catch (e) { if (!error.value) error.value = e.message }
  finally { busy.value = false }
}
async function submitPending(record) {
  if (record.mode === 'RESOLVE') {
    try {
      const body = { operationId:record.operationId, expectedVersion:record.expectedVersion, outcome:record.outcome, reason:record.reason }
      if (record.annotationId) body.annotationId = record.annotationId
      const response = (await api(`/mes/orders/recognition-loop/tasks/${record.taskId}/resolve`, { method:'POST', body, timeoutMs:120000 })).data
      if (!response || response.progressApplied !== false || response.status !== 'RESOLVED' || String(response.taskId) !== String(record.taskId) || String(response.operationId) !== String(record.operationId)) throw new Error('待办回执与原请求不一致，请保留请求并核对。')
      receipt.value=response; receiptKind.value='RESOLVE'; await removeStaged(record); pending.value=null; loadedTask.value=null
      return
    } catch (e) { error.value = `${e.message} 原请求编号已保留，请使用原请求重试。`; throw e }
  }
  const form = new FormData(); form.append('file', record.file, record.file.name)
  const task = record.mode === 'TASK'
  for (const name of (task ? ['operationId','sourceSha256','expectedAnalysisSha256','reason','scene'] : ['operationId','workorderId','artworkId','sourceSha256','expectedReferenceSha256','expectedAnalysisSha256','decision','reason','scene'])) form.append(name, String(record[name]))
  appendProvenance(form,record)
  try {
    const response = (await api('/mes/orders/recognition-loop/' + (task ? 'tasks' : 'review'), { method:'POST', body:form, timeoutMs: 120000 })).data
    if (!response || response.progressApplied !== false) throw new Error('审核回执未明确表明未报工，请保留原请求并核对。')
    if (task && (!response.taskId || response.status !== 'PENDING' || response.manualConfirmation !== true || String(response.operationId) !== String(record.operationId) || response.sourceSha256 !== record.sourceSha256 || response.analysisSha256 !== record.expectedAnalysisSha256 || !sameRoi(response.roi,record.roi))) throw new Error('待办回执与原请求不一致，请保留原请求并重试。')
    if (!task && (String(response.operationId) !== String(record.operationId) || String(response.workorderId) !== String(record.workorderId) || String(response.artworkId) !== String(record.artworkId) || response.sourceSha256 !== record.sourceSha256 || response.analysisSha256 !== record.expectedAnalysisSha256 || response.referenceSha256 !== record.expectedReferenceSha256 || response.decision !== record.decision || !sameRoi(response.roi,record.roi))) throw new Error('审核回执与原请求不一致，请保留请求并核对。')
    receipt.value = response; receiptKind.value = task ? 'TASK' : 'REVIEW'; await removeStaged(record); pending.value = null
  } catch (e) {
    // Never replace an uncertain request with a new UUID or changed payload.
    error.value = `${e.message} 原文件和请求编号已保留，请使用原请求重试或查询。`
    throw e
  }
}
async function retryReview() { if (!pending.value || busy.value) return; busy.value = true; error.value = ''; try { await submitPending(pending.value); await loadTasks() } catch {} finally { busy.value = false } }
async function queryReview() {
  if (!pending.value || ['TASK','RESOLVE'].includes(pending.value.mode) || busy.value) return
  busy.value = true; error.value = ''
  try {
    const data = (await api('/mes/orders/recognition-loop/review/' + encodeURIComponent(pending.value.operationId))).data
    if (!data || data.progressApplied !== false || String(data.operationId) !== String(pending.value.operationId) || String(data.workorderId) !== String(pending.value.workorderId) || String(data.artworkId) !== String(pending.value.artworkId) || data.sourceSha256 !== pending.value.sourceSha256 || data.analysisSha256 !== pending.value.expectedAnalysisSha256 || data.referenceSha256 !== pending.value.expectedReferenceSha256 || data.decision !== pending.value.decision || !sameRoi(data.roi,pending.value.roi)) throw new Error('尚无与原请求一致的审核回执，请保留原请求。')
    receipt.value = data; receiptKind.value = 'REVIEW'; await removeStaged(pending.value); pending.value = null
  } catch (e) { error.value = e.code === 404 ? '未找到可确认的回执；结果仍未知，请保留并重试原请求。' : e.message }
  finally { busy.value = false }
}
async function loadTasks() {
  try { const data = (await api('/mes/orders/recognition-loop/tasks')).data; tasks.value = Array.isArray(data) ? data : []; taskError.value = '' }
  catch (e) { taskError.value = e.code === 404 ? '当前服务尚未提供持久待核对记录。' : e.message }
}
async function restoreTask(task) {
  if (busy.value || pending.value) return
  busy.value = true; error.value = ''
  try {
    const blob = await api(`/mes/orders/recognition-loop/tasks/${task.taskId}/content`, { responseType:'blob' })
    if (!(blob instanceof Blob) || !['image/jpeg','image/png'].includes(blob.type)) throw new Error('待办原图无法读取。')
    const file = new File([blob], blob.type === 'image/png' ? '待核对原图.png' : '待核对原图.jpg', { type:blob.type })
    const digest = await optionalMediaSha256(file)
    if (!digest || digest.toLowerCase() !== String(task.sourceSha256 || '').toLowerCase()) throw new Error('待办原图哈希无法核验，请换用安全连接并重试。')
    original.value = file; loadedTask.value = task; scene.value = task.scene || 'UNKNOWN'; mediaSha256.value = task.originalMediaSha256 || null
    attempts.value = []; sampleIndex.value = 0; frames.value = [{ file, timeMs:task.frameTimeMs ?? null }]; await nextTick()
    if (task.roi) box.value = { x:task.roi.x/1000, y:task.roi.y/1000, width:task.roi.width/1000, height:task.roi.height/1000 }
  } catch (e) { error.value = e.message }
  finally { busy.value = false }
}
async function resolveTask(outcome) {
  if (!loadedTask.value || !sample.value || busy.value || pending.value || !storageReady.value) return
  if (outcome === 'REVIEWED' && !canResolveReviewed.value) return
  if (outcome === 'DISMISSED' && !pendingReason.value.trim()) { error.value='请填写结束待办的原因。'; return }
  busy.value=true; error.value=''
  try {
    const record=await stageFile(props.userId,scope,sample.value.file,'',{ mode:'RESOLVE',taskId:loadedTask.value.taskId,expectedVersion:loadedTask.value.version,outcome,annotationId:outcome==='REVIEWED' ? receipt.value.annotationId : null,reason:pendingReason.value.trim() })
    pending.value=record; await submitPending(record); await loadTasks()
  } catch (e) { if (!error.value) error.value=e.message }
  finally { busy.value=false }
}
</script>

<template>
  <el-dialog :model-value="modelValue" title="资料识别与人工审核" width="min(1100px,96%)" :close-on-click-modal="!busy" @close="close">
    <p class="intro">图片和视频帧提供订单候选，人工审核记录配对关系；此流程不接单、不报工，也不会修改生产进度。</p>
    <div v-if="pending" class="pending" role="alert"><strong>{{ pending.mode==='TASK' ? '有一条待办保存结果尚未确认' : pending.mode==='RESOLVE' ? '有一条待办处理结果尚未确认' : '有一条审核结果尚未确认' }}</strong><p>原文件和请求编号已保存在本浏览器。重试会使用相同请求，不会创建新的操作。</p><code>{{ pending.operationId }}</code><div><el-button v-if="!['TASK','RESOLVE'].includes(pending.mode)" :loading="busy" @click="queryReview">查询审核回执</el-button><el-button :loading="busy" @click="retryReview">{{ pending.mode==='TASK' ? '重试原待办' : pending.mode==='RESOLVE' ? '重试原处理' : '重试原审核' }}</el-button></div></div>
    <div class="toolbar"><input ref="fileInput" type="file" accept="image/jpeg,image/png,video/mp4,video/webm" hidden @change="chooseFile"><el-button :disabled="!!mediaLock" @click="fileInput?.click()">选择图片或视频</el-button><span>{{ original?.name || '未选择文件' }}</span><label>画面情况 <select v-model="scene" :disabled="busy||!!pending"><option value="UNKNOWN">待判断</option><option value="PARTIAL">半成品或部分缺失</option><option value="COMPOSITE">多个图稿组合</option><option value="MULTIPLE">多件成品同框</option></select></label></div>
    <small v-if="mediaLock" class="action-reason" role="status">{{ mediaLock }}</small>
    <p v-if="original && mediaKind(original)==='video'" class="caption">视频仅在浏览器截取三个时间点；可以逐帧或批量识别。视频原件不会上传，时间及视频哈希由浏览器提供，系统未验证其与帧的对应关系。<span v-if="!mediaSha256">当前浏览器无法计算视频哈希。</span></p>
    <div v-if="frames.length>1" class="toolbar"><button v-for="(f,i) in frames" :key="i" type="button" :class="{active:i===sampleIndex}" :disabled="busy||!!pending" @click="sampleIndex=i">{{ (f.timeMs/1000).toFixed(2) }} 秒</button></div>
    <div v-if="sample" class="workspace"><div><div class="source-area" @pointerdown.prevent="startBox" @pointerup.prevent="endBox"><img ref="imageElement" :src="mediaUrl" alt="当前图片或视频帧"><span v-if="box" class="selection" :style="{left:(box.x*100)+'%',top:(box.y*100)+'%',width:(box.width*100)+'%',height:(box.height*100)+'%'}"></span></div><p class="caption">拖动框选多个主体中的一个区域。识别时传送原图及区域坐标，审核绑定原图和该区域。</p><el-button size="small" :disabled="!box||busy" @click="showCrop">放大选中区域</el-button><el-button size="small" :disabled="!box||!!mediaLock" @click="preview(true)">识别选中区域</el-button>
      <small v-if="!box || mediaLock" class="action-reason">{{ mediaLock || '尚未选中区域，请在图片上拖动框选要核对的部分。' }}</small><img v-if="cropUrl" :src="cropUrl" class="crop" alt="放大的局部区域"></div><div><label class="consent"><input v-model="consent" type="checkbox" :disabled="busy||!!pending">允许在本地判断不足时，将当前图片或视频帧及候选图稿发送至识别服务。</label><el-button type="primary" :loading="busy" :disabled="!!mediaLock" @click="preview(false)">识别当前图片</el-button><el-button v-if="frames.length>1" :loading="busy" :disabled="!!mediaLock" @click="previewAll">识别全部抽帧</el-button>
      <small v-if="mediaLock && !batchProgress" class="action-reason">{{ mediaLock }}</small><p v-if="batchProgress" class="action-reason" role="status">{{ batchProgress }}</p><p class="caption">未勾选时不允许外发；结果仅供核对，无法判断时转人工。</p><div v-if="result" class="result"><strong>识别线索</strong><p v-if="activeAttempt?.roi">已选区域：{{ Object.values(activeAttempt.roi).join(' / ') }}（相对原图，千分比）</p><p v-if="activeAttempt?.roi && !previewReady">区域回执缺失或与请求不符，不能提交审核。</p><p v-if="result.analysisSha256">实际比对图片 SHA：{{ result.analysisSha256 }}</p><p>规则：{{ statusText(result.rules) }}</p><p>OCR：{{ statusText(result.ocr) }}</p><p v-if="result.ocr?.codes?.length">OCR 编号线索：{{ result.ocr.codes.join('、') }}（需核对，不代表图案确认）</p><p>本地索引：{{ statusText(result.local) }}</p><p v-if="result.local?.notExhaustive" class="caption">本地索引不是全图库，分数未校准，不作为准确率。</p><p>影子模型：{{ statusText(result.shadow) }}</p><p v-if="result.shadow?.state==='ok'" class="caption">影子模型分数未校准，不参与候选排序或自动决定。</p><p>识别服务：{{ statusText(result.api) }}</p><p v-for="(summary,index) in result.api?.summaries || []" :key="index">{{ summary }}</p><p v-for="(item,i) in result.reasons || []" :key="i">{{ item }}</p><p v-if="!candidates.length">没有可确认的候选，请人工查找。</p></div></div></div>
    <section v-if="attempts.length" class="attempts"><h3>本次识别记录</h3><p class="caption">每帧或区域分别保存结果；点击任意条目切换核对。关闭页面后本列表不会自动保存。</p><small v-if="lockedReason" class="action-reason">{{ lockedReason }}</small><button v-for="entry in attempts" :key="entry.id" type="button" :disabled="busy||!!pending" @click="activateAttempt(entry)">{{ entry.frameTimeMs == null ? '图片' : (entry.frameTimeMs/1000).toFixed(2)+' 秒' }} · {{ entry.roi ? '局部区域' : '整图' }} · {{ entry.error ? '失败：'+entry.error : '已返回候选' }}</button></section>
    <el-alert v-if="error" :title="error" type="warning" :closable="false" class="message" />
    <el-alert v-if="receipt" :title="receiptKind==='TASK' ? '待核对记录已保存；尚未完成审核，生产状态未改变。' : receiptKind==='RESOLVE' ? '审核待办已处理；生产状态未改变。' : '审核记录已保存；生产状态未改变。'" type="success" :closable="false" class="message" />
    <section v-if="result && !loadedTask" class="review"><h3>无法确认时保存待办</h3><p class="caption">可保留原图或原始视频帧、区域及原因，供后续人工核对；不会修改生产进度。</p><label>待核对原因 <input v-model="pendingReason" maxlength="400" :disabled="busy||!!pending" placeholder="例如：图稿缺失、编号冲突或主体被遮挡"></label><el-button :disabled="!!previewReason || !pendingReason.trim() || !storageReady || !sample" @click="createTask">保存待核对记录</el-button>
      <small v-if="previewReason || taskReason || !pendingReason.trim()" class="action-reason">{{ previewReason || taskReason || '请填写待核对原因，再保存待办。' }}</small>
    </section>
    <section class="review"><h3>待核对记录</h3><p v-if="taskError" class="caption">{{ taskError }}</p><p v-else-if="!tasks.length" class="caption">暂无待核对记录。</p><article v-for="task in tasks" :key="task.taskId" class="task-row"><span>待办 {{ task.taskId }} · {{ task.reason || '待核对' }} · {{ task.status==='PENDING'?'待核对':task.status }}</span><el-button size="small" :disabled="busy||!!pending||task.status!=='PENDING'" @click="restoreTask(task)">恢复原图核对</el-button>
      <small v-if="lockedReason || task.status!=='PENDING'" class="action-reason">{{ lockedReason || '此待办已处理。请选择待核对的记录恢复原图。' }}</small></article><div v-if="loadedTask"><p class="caption">已恢复待办 {{ loadedTask.taskId }}。请对原图或已保存区域重新识别；恢复本身不会完成待办。审核记录保存后，请确认该待办的所有问题均已处理，再完成审核待办；单条配对不代表多件或组合图稿已全部核对。</p><el-button :disabled="!canResolveReviewed || !!taskReason" @click="resolveTask('REVIEWED')">完成审核待办</el-button>
      <small v-if="taskReason || !canResolveReviewed" class="action-reason">{{ taskReason || '请重新识别待办原图或原区域，核实对应关系并保存明确的审核结论。无法判断时请保留待办。' }}</small>
      <label>结束原因 <input v-model="pendingReason" maxlength="400" :disabled="busy||!!pending" placeholder="如无需继续处理，请说明原因"></label><el-button :disabled="!pendingReason.trim() || !!taskReason" @click="resolveTask('DISMISSED')">关闭待办</el-button>
      <small v-if="taskReason || !pendingReason.trim()" class="action-reason">{{ taskReason || '如不再继续核对，请先填写结束原因。' }}</small></div></section>
    <section v-if="result" class="review"><h3>人工核对</h3><div class="toolbar"><label>按流水号人工查找<input v-model="manualSerial" inputmode="numeric" :disabled="busy||!!pending" placeholder="输入完整流水号"></label><el-button :disabled="!previewReady||busy||!!pending" @click="findManualOrder">查找订单及图稿</el-button>
      <small v-if="previewReason" class="action-reason action-reason--row">{{ previewReason }}</small></div><p v-if="!candidates.length" class="caption">尚无候选，可按流水号查找；找到订单和图稿前无法提交配对审核。</p><p class="caption">相同订单可能有多张图稿。请逐项选择并确认，不会自动使用候选结果更新生产进度。</p><div class="review-fields"><label>候选订单 <select v-model="candidateId" :disabled="busy||!!pending" @change="artworkId='' "><option value="">请选择</option><option v-for="c in candidates" :key="c.workorderId" :value="String(c.workorderId)">{{ c.serialNo || c.workorderId }} · {{ c.designNo || '图号待核对' }}</option></select></label><label>对照图稿 <select v-model="artworkId" :disabled="busy||!!pending||!candidate"><option value="">请选择</option><option v-for="a in artworks" :key="a.artworkId" :value="String(a.artworkId)">{{ a.originalName || ('图稿 '+a.artworkId) }}</option></select></label></div><small v-if="lockedReason || !candidate" class="action-reason">{{ lockedReason || '请先选择候选订单，再选择对照图稿。' }}</small>
      <img v-if="artworkUrl" :src="artworkUrl" class="reference" alt="选择的订单图稿"><p v-if="artworkError" role="alert">{{ artworkError }}</p><p v-if="candidate && !artworks.length" class="caption">此订单没有可用的关联图稿，无法提交此配对审核。</p><p v-if="candidate?.manualLookup" class="caption">该订单由人工流水号查找，并非模型视觉匹配结果。</p><div v-for="(comparison,i) in visualComparison" :key="i" class="result"><strong>模型建议：{{ comparison.verdict }}</strong><p>相同点：{{ comparison.similarities || '未说明' }}</p><p>差异：{{ comparison.differences || '未说明' }}</p><p>限制：{{ comparison.limitations || '未说明' }}</p><p class="caption">仅供核对，模型自评不是已校准准确率。</p></div><p v-if="selectedArtwork && !visualComparison.length" class="caption">当前图稿没有 API 视觉比较结果，不能据此认定匹配。</p><div class="review-fields"><label>你的判断 <select v-model="decision" :disabled="busy||!!pending"><option value="">请选择</option><option value="MATCH">对应</option><option value="DIFFERENT">不对应</option><option value="UNSURE">无法判断</option></select></label><label>依据或原因 <input v-model="reason" maxlength="400" :disabled="busy||!!pending" placeholder="例如：人物轮廓一致，眼睛尚未制作"></label></div><el-button type="primary" :loading="busy" :disabled="!!reviewReason" @click="createReview">保存人工审核</el-button>
      <small v-if="reviewReason" class="action-reason" role="status">{{ reviewReason }}</small>
    </section>
  </el-dialog>
</template>

<style scoped>
.intro,.caption{color:#60766b;font-size:13px;line-height:1.6}.toolbar{display:flex;align-items:center;gap:10px;flex-wrap:wrap;margin:12px 0}.toolbar label,.review-fields label{display:flex;flex-direction:column;gap:5px;font-size:13px;color:#39564a}.toolbar button.active{border-color:#22805c;color:#17613f}.toolbar select,.review-fields select,.review-fields input{padding:8px;border:1px solid #c4d5ca;border-radius:6px;max-width:100%;font:inherit}.workspace{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:18px}.source-area{position:relative;display:inline-block;max-width:100%;line-height:0;touch-action:none;cursor:crosshair}.source-area img{display:block;max-width:100%;max-height:360px;object-fit:contain}.selection{position:absolute;border:2px solid #d94030;box-sizing:border-box;pointer-events:none}.crop,.reference{display:block;max-width:100%;max-height:300px;object-fit:contain;margin:12px 0}.consent{display:flex;align-items:flex-start;gap:8px;line-height:1.5;font-size:13px;margin:8px 0}.consent input{margin-top:4px}.result,.pending,.review{margin-top:16px;padding:14px;border:1px solid #d8e6dc;border-radius:8px}.result p{font-size:13px;white-space:pre-wrap;overflow-wrap:anywhere}.pending{background:#fff9ee}.pending code{overflow-wrap:anywhere}.pending div{margin-top:8px}.review-fields{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:12px;margin:12px 0}.message{margin-top:12px}@media(max-width:720px){.workspace,.review-fields{grid-template-columns:1fr}}
</style>
