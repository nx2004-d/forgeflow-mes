<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '../api'
import { useSession } from '../session'
import { uuidV4 } from '../uuid'

const endpoint = '/mes/coloring'
const route = useRoute()
const session = useSession()
const filters = reactive({ search: String(route.query.orderNo || ''), source: '', status: '', dateFrom: '', dateTo: '' })
let appliedFilters = { ...filters }
const rows = ref([]), sources = ref([]), selected = ref(null), loading = ref(false), saving = ref(false)
const page = ref(1), pageSize = ref(10), total = ref(0)
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / pageSize.value)))
const error = ref(''), notice = ref('')
const detailDialog = ref(null), detailContent = ref(null), tableWrap = ref(null), batchPanel = ref(null)
const detailError = ref(''), activeBatch = ref(null)
const receipt = reactive({ receivedQty: '', exceptionReason: '' })
const inspection = reactive({ target: 'first', passedQty: '', defects: [] })
const report = reactive({ inspectionId: '' })
const photos = ref([])
const viewMode = computed(() => Number(session.user?.userId) !== 1 && !session.roles.includes('coloring_operator'))
let previewUrls = []
let detailRequest = 0
let listRequest = 0
let defectKey = 0
let listPosition = null

const inspectionChoices = computed(() => {
  const batch = selected.value
  if (!batch) return []
  return [
    ...(batch.pendingQty > 0 ? [{ key: 'first', label: '首次质检', quantity: batch.pendingQty }] : []),
    ...(batch.reworkSources || []).map(source => ({
      key: source.defectId ? 'defect:' + source.defectId : 'rework:' + source.inspectionId,
      label: '返工复检 · ' + (source.reason || '待返工'), quantity: Number(source.remainingQty)
    }))
  ]
})
const currentChoice = computed(() => inspectionChoices.value.find(choice => choice.key === inspection.target))
const pendingInspections = computed(() => selected.value?.pendingInspections || [])
const canInspect = computed(() => selected.value?.canOperate && ['WAIT_INSPECT', 'REWORK'].includes(selected.value.status)
  && inspectionChoices.value.length > 0)
const canReport = computed(() => selected.value?.canOperate && selected.value.status === 'WAIT_REPORT'
  && pendingInspections.value.length > 0)
const discrepancy = computed(() => receipt.receivedQty !== '' && Number(receipt.receivedQty) !== Number(selected.value?.handoffQty))
const rejectedTotal = computed(() => inspection.defects.reduce((sum, row) => sum + (Number(row.rejectedQty) || 0), 0))
const reworkTotal = computed(() => inspection.defects.reduce((sum, row) => sum + (Number(row.reworkQty) || 0), 0))

async function load(requestedPage = page.value, requestedSize = pageSize.value, scrollToList = false) {
  const request = ++listRequest
  loading.value = true
  error.value = ''
  try {
    const result = await api(endpoint + '/batches', {
      query: { ...appliedFilters, pageNum: requestedPage, pageSize: requestedSize }
    })
    if (request !== listRequest) return
    rows.value = result.data.rows
    page.value = result.data.pageNum
    pageSize.value = result.data.pageSize
    total.value = result.data.total
    sources.value = result.data.sources
    if (scrollToList) batchPanel.value?.scrollIntoView({ block: 'start', behavior: 'instant' })
  } catch (e) {
    if (request === listRequest) error.value = e.message
  } finally {
    if (request === listRequest) loading.value = false
  }
}

function search() {
  appliedFilters = { ...filters }
  return load(1)
}

function revokePreviews() {
  previewUrls.forEach(url => URL.revokeObjectURL(url))
  previewUrls = []
}
function clearPhotos() {
  photos.value.forEach(photo => URL.revokeObjectURL(photo.url))
  photos.value = []
}
function resetInspection() {
  Object.assign(inspection, { target: inspectionChoices.value[0]?.key || 'first', passedQty: '', defects: [] })
  clearPhotos()
}
function resetReport() {
  report.inspectionId = pendingInspections.value[0]?.id || ''
}
function hasDraft() {
  if (!selected.value?.canOperate) return false
  if (selected.value.status === 'WAIT_RECEIVE') {
    return receipt.receivedQty !== selected.value.handoffQty || !!receipt.exceptionReason.trim()
  }
  if (canInspect.value) return inspection.passedQty !== '' || inspection.defects.length > 0
  return photos.value.length > 0 || report.inspectionId !== (pendingInspections.value[0]?.id || '')
}
function closeBatch() {
  if (saving.value || (hasDraft() && !window.confirm('返回列表会清除本次尚未保存的填写内容。确定返回吗？'))) return
  detailRequest++
  detailDialog.value.close()
  selected.value = null
  activeBatch.value = null
  detailError.value = ''
  notice.value = ''
  clearPhotos()
  revokePreviews()
  if (listPosition) {
    const { left, top, tableLeft, trigger } = listPosition
    listPosition = null
    window.scrollTo({ left, top, behavior: 'instant' })
    if (tableWrap.value) tableWrap.value.scrollLeft = tableLeft
    if (trigger?.isConnected) trigger.focus({ preventScroll: true })
  }
}
function openBatch(row, event) {
  if (loading.value || saving.value || detailDialog.value.open) return
  const trigger = event.currentTarget
  listPosition = {
    left: window.scrollX, top: window.scrollY, tableLeft: tableWrap.value?.scrollLeft || 0,
    trigger: trigger.matches('button') ? trigger : trigger.querySelector('.batch-link')
  }
  activeBatch.value = row
  notice.value = ''
  detailDialog.value.showModal()
  detailContent.value.scrollTop = 0
  return loadDetail(row)
}
async function loadDetail(row) {
  detailError.value = ''
  const request = ++detailRequest
  try {
    const detail = (await api(endpoint + '/batches/' + row.id)).data
    if (request !== detailRequest) return
    revokePreviews()
    const references = detail.referenceImages || []
    const inspectionImages = (detail.inspections || []).map(entry => entry.photos || [])
    const reportImages = (detail.reports || []).map(entry => entry.photos || [])
    selected.value = {
      ...detail,
      referenceImages: [],
      inspections: (detail.inspections || []).map(entry => ({ ...entry, photos: [] })),
      reports: (detail.reports || []).map(entry => ({ ...entry, photos: [] }))
    }
    Object.assign(receipt, { receivedQty: detail.handoffQty, exceptionReason: '' })
    resetInspection()
    resetReport()
    const urls = [...new Set([...references, ...inspectionImages.flat(), ...reportImages.flat()])]
    const loaded = await Promise.all(urls.map(async url => {
      try { return [url, URL.createObjectURL(await api(url, { responseType: 'blob' }))] }
      catch { return [url, null] }
    }))
    const found = new Map(loaded)
    const imageUrls = loaded.map(([, value]) => value).filter(Boolean)
    if (request !== detailRequest) { imageUrls.forEach(url => URL.revokeObjectURL(url)); return }
    previewUrls = imageUrls
    selected.value.referenceImages = references.map(url => found.get(url)).filter(Boolean)
    selected.value.inspections.forEach((entry, index) => {
      entry.photos = inspectionImages[index].map(url => found.get(url)).filter(Boolean)
      entry.unavailablePhotos = inspectionImages[index].length - entry.photos.length
    })
    selected.value.reports.forEach((entry, index) => {
      entry.photos = reportImages[index].map(url => found.get(url)).filter(Boolean)
      entry.unavailablePhotos = reportImages[index].length - entry.photos.length
    })
  } catch (e) {
    if (request === detailRequest) detailError.value = e.message
  }
}

async function act(action, payload) {
  if (!selected.value?.canOperate || saving.value) return
  const id = selected.value.id
  const key = 'coloring:' + session.user?.userId + ':' + id + ':' + action
  const operationId = sessionStorage.getItem(key) || uuidV4()
  sessionStorage.setItem(key, operationId)
  if (payload instanceof FormData) payload.set('operationId', operationId)
  else payload.operationId = operationId
  saving.value = true
  detailError.value = ''
  notice.value = ''
  try {
    const response = await api(endpoint + '/batches/' + id + '/' + action, { method: 'POST', body: payload })
    sessionStorage.removeItem(key)
    notice.value = response.data?.flowAdvanced ? '报工已完成，主工单进度已更新。'
      : action === 'receive' ? '已确认收料。线下上色完成后，进入质检。'
      : action === 'inspect' ? '质检已记录。请上传报工照片完成报工。' : '报工已保存。'
    await Promise.all([load(), loadDetail({ id })])
  } catch (e) {
    if (!e.uncertain) sessionStorage.removeItem(key)
    detailError.value = e.message
  } finally {
    saving.value = false
  }
}

function addPhotos(event) {
  const files = [...event.target.files]
  const accepted = files.filter(file => ['image/png', 'image/jpeg'].includes(file.type) && file.size <= 10 * 1024 * 1024)
  detailError.value = accepted.length === files.length ? '' : '请选择 10 MB 以内的 PNG 或 JPEG 照片。'
  if (photos.value.length + accepted.length > 10) { detailError.value = '每次最多上传 10 张照片。'; event.target.value = ''; return }
  photos.value.push(...accepted.map(file => ({ file, url: URL.createObjectURL(file) })))
  event.target.value = ''
}
function removePhoto(index) {
  const [photo] = photos.value.splice(index, 1)
  if (photo) URL.revokeObjectURL(photo.url)
}
function addDefect() {
  if (inspection.defects.length < 30) inspection.defects.push({ key: ++defectKey, reason: '', rejectedQty: '', reworkQty: 0, remark: '' })
}
function submitInspect() {
  if (!currentChoice.value) { detailError.value = '请选择质检类型。'; return }
  const [type, source] = currentChoice.value.key.split(':')
  const passed = Number(inspection.passedQty)
  const defects = inspection.defects.map(row => ({
    reason: row.reason.trim(), rejectedQty: Number(row.rejectedQty), reworkQty: Number(row.reworkQty), remark: row.remark.trim()
  }))
  if (defects.some(row => !row.reason || !Number.isSafeInteger(row.rejectedQty) || row.rejectedQty < 1
    || !Number.isSafeInteger(row.reworkQty) || row.reworkQty < 0 || row.reworkQty > row.rejectedQty)) {
    detailError.value = '请检查每行原因和数量。待返工数量不能超过本行不合格数量。'
    return
  }
  if (!photos.value.length) { detailError.value = '质检至少需要上传一张成品照片。'; return }
  if (!Number.isSafeInteger(passed) || passed < 0 || passed + rejectedTotal.value < 1 || passed + rejectedTotal.value > currentChoice.value.quantity) {
    detailError.value = '合格与不合格合计须大于零，并且不能超过本次可质检数量。'
    return
  }
  const body = new FormData()
  body.set('passedQty', String(passed))
  body.set('defectDetails', JSON.stringify(defects))
  if (type === 'rework') body.set('reworkSourceId', source)
  if (type === 'defect') body.set('reworkDefectId', source)
  photos.value.forEach(photo => body.append('photos', photo.file))
  return act('inspect', body)
}
function submitReport() {
  if (!report.inspectionId) { detailError.value = '请选择质检记录。'; return }
  return act('reports', { inspectionId: report.inspectionId })
}

onMounted(() => load())
onBeforeUnmount(() => { detailRequest++; listRequest++; clearPhotos(); revokePreviews() })
</script>

<template>
  <main class="coloring-page">
    <header class="page-header">
      <div><h1>上色作业</h1><p v-if="viewMode">进度查看</p></div>
      <button type="button" class="quiet" :disabled="loading" @click="load()">刷新</button>
    </header>
    <small v-if="loading" class="action-reason" role="status">正在读取上色批次，请稍候。</small>

    <form class="filters" aria-label="搜索和筛选" @submit.prevent="search">
      <input v-model="filters.search" aria-label="搜索工单" placeholder="工单号、图号、款式或批次">
      <select v-model="filters.source" aria-label="来料来源"><option value="">全部来料来源</option><option v-for="source in sources" :key="source">{{ source }}</option></select>
      <select v-model="filters.status" aria-label="进度"><option value="">全部进度</option><option v-for="status in ['待收料','待质检','待报工','待返工','已完成','无合格品']" :key="status">{{ status }}</option></select>
      <input v-model="filters.dateFrom" type="date" aria-label="来料日期起">
      <input v-model="filters.dateTo" type="date" aria-label="来料日期止">
      <button type="submit" :disabled="loading">查询</button>
      <small v-if="loading" class="action-reason" role="status">正在读取批次，请等读取完成再查询。</small>
    </form>
    <p v-if="error" class="feedback error" role="alert">{{ error }}</p>
    <section ref="batchPanel" class="panel" :aria-busy="loading">
      <div class="list-heading"><h2>上色批次</h2><span>共 {{ total }} 批</span></div>
      <small v-if="rows.length && (loading || saving)" id="coloring-batch-wait" class="action-reason" role="status">
        {{ saving ? '正在保存，请等保存完成再打开批次。' : '正在读取，请等列表更新后再打开批次。' }}
      </small>
      <div ref="tableWrap" class="table-wrap">
        <table aria-label="上色批次">
          <thead>
            <tr>
              <th>图号 / 款式</th><th>批次</th><th class="batch-date-compact">作业时间</th>
              <th>来料来源</th><th>来料</th><th>实收</th><th>已报合格</th>
              <th class="batch-date-column">收料日期</th><th class="batch-date-column">完成日期</th><th>当前进度</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in rows" :key="row.id" @click="openBatch(row, $event)">
              <td><button type="button" class="batch-link" aria-haspopup="dialog" :disabled="loading || saving"
                :aria-describedby="loading || saving ? 'coloring-batch-wait' : undefined" @click.stop="openBatch(row, $event)">{{ row.designNo || row.workOrderNo }}</button><small>{{ row.styleName }}</small></td>
              <td>{{ row.batchNo }}</td>
              <td class="batch-date-compact batch-date">
                <small v-if="row.receivedAt">收料 {{ row.receivedAt.slice(5) }}</small>
                <small v-if="row.completedAt">完成 {{ row.completedAt.slice(5) }}</small>
              </td>
              <td>{{ row.sourceName }}</td><td>{{ row.handoffQty }}</td>
              <td>{{ row.receivedQty }}</td><td>{{ row.qualifiedQty }}</td>
              <td class="batch-date-column batch-date">{{ row.receivedAt }}</td>
              <td class="batch-date-column batch-date">{{ row.completedAt }}</td>
              <td><span class="state">{{ row.todo }}</span></td>
            </tr>
            <tr v-if="!rows.length">
              <td colspan="9" class="empty batch-date-column">{{ loading ? '正在读取批次…' : '没有匹配的批次' }}</td>
              <td colspan="8" class="empty batch-date-compact">{{ loading ? '正在读取批次…' : '没有匹配的批次' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <nav v-if="total" class="pagination" aria-label="批次分页">
        <div class="page-controls">
          <button type="button" class="quiet" :disabled="loading || page <= 1" @click="load(page - 1, pageSize, true)">上一页</button>
          <span aria-live="polite">第 {{ page }} / {{ pageCount }} 页</span>
          <button type="button" class="quiet" :disabled="loading || page >= pageCount" @click="load(page + 1, pageSize, true)">下一页</button>
          <small v-if="loading || page<=1 || page>=pageCount" class="action-reason action-reason--row" role="status">
            {{ loading ? '正在读取批次，请稍候。' : pageCount===1 ? '仅有一页，可调整筛选条件。' : page<=1 ? '已是首页，请点下一页。' : '已是末页，请点上一页。' }}
          </small>
        </div>
      </nav>
    </section>

    <dialog ref="detailDialog" class="coloring-detail" aria-labelledby="coloring-batch-title" @cancel.prevent="closeBatch">
      <header class="detail-bar">
        <div class="detail-bar-inner">
          <button type="button" class="quiet back-button" autofocus :disabled="saving" @click="closeBatch"><span aria-hidden="true">←</span> 返回列表</button>
          <small v-if="saving" class="action-reason" role="status">正在保存，请稍后返回。</small>
          <span v-else class="detail-bar-label">上色批次详情</span>
        </div>
      </header>
      <div ref="detailContent" class="detail-content">
        <article class="detail-body">
          <header class="detail-identity">
            <h2 id="coloring-batch-title">{{ selected?.designNo || activeBatch?.designNo || '上色批次' }} {{ selected?.styleName || activeBatch?.styleName }}</h2>
            <p v-if="selected">{{ selected.workOrderNo }} · 批次 {{ selected.batchNo }}<span v-if="selected.sourceName"> · {{ selected.sourceName }}</span><span v-if="selected.destinationName"> → {{ selected.destinationName }}</span></p>
          </header>
          <small v-if="selected && !selected.canOperate" class="action-reason" role="status">当前账号仅可查看，请上色经手人操作。</small>
          <p v-if="detailError" class="feedback error" role="alert">{{ detailError }}</p>
          <p v-if="notice" class="feedback" role="status">{{ notice }}</p>
          <div v-if="!selected" class="detail-loading">
            <button v-if="detailError" type="button" @click="loadDetail(activeBatch)">重新加载</button>
            <p v-else role="status">正在读取批次详情…</p>
          </div>
          <template v-if="selected">
            <div v-if="selected.processNote || selected.remark || selected.referenceImages.length || selected.color || selected.colorCode || selected.position" class="requirements">
              <h3>上色要求</h3>
              <p v-if="selected.processNote">{{ selected.processNote }}</p>
              <p v-if="selected.color || selected.colorCode || selected.position">{{ [selected.color, selected.colorCode, selected.position].filter(Boolean).join(' · ') }}</p>
              <p v-if="selected.remark">{{ selected.remark }}</p>
              <div class="photos"><img v-for="url in selected.referenceImages" :key="url" :src="url" alt="上色参考图"></div>
            </div>

            <section class="step">
              <h3>收料</h3>
              <p>上游交来 {{ selected.handoffQty }} 件</p>
              <form v-if="selected.canOperate && selected.status === 'WAIT_RECEIVE'" class="entry" @submit.prevent="act('receive', { ...receipt })">
                <label>实收数量<input v-model.number="receipt.receivedQty" type="number" min="1" step="1" required></label>
                <label>{{ discrepancy ? '来料差异原因' : '收料备注' }}
                  <input v-model="receipt.exceptionReason" maxlength="1000" :required="discrepancy" placeholder="缺数、来料不良等">
                </label>
                <button type="submit" :disabled="saving">确认收料</button>
                <small v-if="saving" class="action-reason" role="status">正在保存收料记录，请稍候。</small>
              </form>
              <p v-if="selected.canOperate && ['WAIT_INSPECT','WAIT_REPORT','REWORK'].includes(selected.status)" class="step-hint">收料确认后，进行线下上色操作；操作完成后进入质检。</p>
              <ul v-if="selected.receipts?.length" class="history">
                <li v-for="item in selected.receipts" :key="item.id">
                  实收 {{ item.receivedQty }} 件 · {{ item.operator }} · {{ item.time }}
                  <span v-if="item.reason"> · {{ item.reason }}</span>
                </li>
              </ul>
            </section>

            <section class="step">
              <h3>质检</h3>
              <small v-if="selected.status === 'WAIT_RECEIVE'" class="action-reason" role="status">确认收料后，进行线下上色操作，完成后即可质检。</small>
              <p v-else>未质检 {{ selected.pendingQty }} 件 · 累计合格 {{ selected.qualifiedQty }} 件 · 待返工 {{ selected.reworkQty }} 件</p>
              <form v-if="canInspect" @submit.prevent="submitInspect">
                <div class="entry">
                  <label>质检类型<select v-model="inspection.target">
                    <option v-for="choice in inspectionChoices" :key="choice.key" :value="choice.key">{{ choice.label }}（{{ choice.quantity }} 件）</option>
                  </select></label>
                  <label>合格数量<input v-model.number="inspection.passedQty" type="number" min="0" step="1"></label>
                </div>
                <fieldset class="defects">
                  <legend>不合格明细</legend>
                  <p>同一件有多个问题时，按主要原因计一次，其他问题可填在备注。</p>
                  <div v-for="(row, index) in inspection.defects" :key="row.key" class="entry defect-entry">
                    <label>不合格原因<input v-model="row.reason" maxlength="1000" required placeholder="例如漏色、色差"></label>
                    <label>不合格数量<input v-model.number="row.rejectedQty" type="number" min="1" step="1" required></label>
                    <label>其中待返工数量<input v-model.number="row.reworkQty" type="number" min="0" step="1" :max="row.rejectedQty || undefined"></label>
                    <label>备注（选填）<input v-model="row.remark" maxlength="1000"></label>
                    <button type="button" class="quiet" :aria-label="'删除第 '+(index+1)+' 行原因'" :disabled="saving" @click="inspection.defects.splice(index,1)">删除</button>
                  </div>
                  <div class="defect-summary">
                    <button type="button" class="quiet" :disabled="saving || inspection.defects.length >= 30" @click="addDefect">添加不合格原因</button>
                    <small v-if="saving || inspection.defects.length >= 30" class="action-reason" role="status">
                      {{ saving ? '正在保存，请稍后再修改原因。' : '最多填写 30 行，请合并相同原因或删除多余行。' }}
                    </small>
                    <output aria-live="polite">合计不合格 {{ rejectedTotal }} 件，待返工 {{ reworkTotal }} 件</output>
                  </div>
                </fieldset>
                <label class="upload">质检成品照片（至少 1 张）<input type="file" accept="image/png,image/jpeg" multiple @change="addPhotos"></label>
                <small v-if="photos.length >= 10" class="action-reason" role="status">已选满 10 张，请先移除多余照片。</small>
                <div class="photos">
                  <figure v-for="(photo,index) in photos" :key="photo.url">
                    <img :src="photo.url" :alt="photo.file.name"><button type="button" class="quiet" :disabled="saving" :aria-label="'移除 '+photo.file.name" @click="removePhoto(index)">移除</button>
                  </figure>
                </div>
                <button type="submit" :disabled="saving">确认质检</button>
                <small v-if="saving" class="action-reason" role="status">正在保存质检记录和照片，请稍候。</small>
              </form>
              <ul v-if="selected.inspections?.length" class="history">
                <li v-for="item in selected.inspections" :key="item.id">
                  <div>{{ item.reinspection ? '返工复检' : '首次质检' }} · 合格 {{ item.passedQty }} 件 · 不合格 {{ item.rejectedQty ?? 0 }} 件<span v-if="item.reworkQty">（{{ item.reworkQty }} 件待返工）</span><span v-if="item.reported"> · 已报工</span></div>
                  <ul v-if="item.defectDetails?.length" class="defect-history">
                    <li v-for="(defect, index) in item.defectDetails" :key="index">
                      {{ defect.reason }} · 不合格 {{ defect.rejectedQty }} 件 · 待返工 {{ defect.reworkQty }} 件<span v-if="defect.remark"> · {{ defect.remark }}</span>
                    </li>
                  </ul>
                  <p v-else-if="item.reason">{{ item.reason }}</p>
                  <p>{{ item.operator }} · {{ item.time }}</p>
                  <div v-if="item.photos?.length" class="photos"><img v-for="url in item.photos" :key="url" :src="url" alt="质检成品照片"></div>
                  <p v-if="item.unavailablePhotos">{{ item.unavailablePhotos }} 张质检照片暂时无法读取</p>
                </li>
              </ul>
            </section>

            <section class="step">
              <h3>报工</h3>
              <small v-if="['WAIT_RECEIVE','WAIT_INSPECT'].includes(selected.status)" class="action-reason" role="status">请先完成上色质检，再选择质检记录报工。</small>
              <p v-else-if="pendingInspections.length">待报工 {{ pendingInspections.length }} 条质检记录 · 累计合格 {{ selected.qualifiedQty }} 件 · 待返工 {{ selected.reworkQty }} 件</p>
              <p v-else>累计合格 {{ selected.qualifiedQty }} 件 · 待返工 {{ selected.reworkQty }} 件</p>
              <form v-if="canReport" @submit.prevent="submitReport">
                <div class="entry">
                  <label>质检记录<select v-model="report.inspectionId">
                    <option v-for="item in pendingInspections" :key="item.id" :value="item.id">
                      {{ item.reinspection ? '返工复检' : '首次质检' }} #{{ item.id }} · 合格 {{ item.passedQty }} 件<span v-if="item.rejectedQty"> · 不合格 {{ item.rejectedQty }} 件</span>
                    </option>
                  </select></label>
                </div>
                <button type="submit" :disabled="saving">确认报工</button>
                <small v-if="saving" class="action-reason" role="status">正在提交报工，请稍候。</small>
              </form>
              <ul v-if="selected.reports?.length" class="history">
                <li v-for="item in selected.reports" :key="item.id">
                  <div>{{ item.reinspection ? '返工复检' : '图片报工' }} · 合格 {{ item.passedQty }} 件 · 不合格 {{ item.rejectedQty ?? 0 }} 件<span v-if="item.reworkQty">（{{ item.reworkQty }} 件待返工）</span></div>
                  <ul v-if="item.defectDetails?.length" class="defect-history">
                    <li v-for="(defect, index) in item.defectDetails" :key="index">
                      {{ defect.reason }} · 不合格 {{ defect.rejectedQty }} 件 · 待返工 {{ defect.reworkQty }} 件<span v-if="defect.remark"> · {{ defect.remark }}</span>
                    </li>
                  </ul>
                  <p v-else-if="item.reason">{{ item.reason }}</p>
                  <p>{{ item.operator }} · {{ item.time }}</p>
                  <div v-if="item.photos?.length" class="photos"><img v-for="url in item.photos" :key="url" :src="url" alt="历史报工照片"></div>
                  <p v-if="item.unavailablePhotos">{{ item.unavailablePhotos }} 张照片暂时无法读取</p>
                </li>
              </ul>
            </section>
          </template>
        </article>
      </div>
    </dialog>
  </main>
</template>

<style scoped>
.coloring-page{max-width:1440px;margin:auto;padding:22px clamp(12px,3vw,36px) 48px;color:#182f29}
.page-header,.list-heading{display:flex;align-items:center;justify-content:space-between;gap:12px}
.page-header h1,.page-header h2,.list-heading h2{margin:0}.page-header p,.step p,.step-hint{color:#52675e;margin:5px 0}
.panel,.filters{margin-top:16px;padding:16px;background:#fff;border:1px solid #dfe9e3;border-radius:10px}
.filters,.entry{display:flex;flex-wrap:wrap;align-items:end;gap:10px}.filters input:first-child{flex:1;min-width:180px}
input,select{min-height:36px;padding:0 9px;border:1px solid #bfcec6;border-radius:6px;font:inherit;color:inherit}
button{border:0;border-radius:6px;padding:8px 13px;background:#17634f;color:white;font:inherit;cursor:pointer}
button:disabled{opacity:.55;cursor:not-allowed}.quiet{background:#edf4f0;color:#285747}
.table-wrap{overflow:auto;margin-top:10px}table{border-collapse:collapse;width:100%;min-width:900px;font-size:14px}
th,td{text-align:left;padding:10px 8px;border-top:1px solid #e8efeb;white-space:nowrap}th,.list-heading span{color:#52675e}
.batch-date{font-variant-numeric:tabular-nums}.batch-date-compact{display:none}
td small{display:block;color:#61736b}.batch-link{background:transparent;color:#145745;padding:0;text-decoration:underline}
tbody tr:not(:has(.empty)){cursor:pointer}tbody tr:not(:has(.empty)):hover{background:#f0f7f3}
.state{display:inline-block;padding:4px 8px;border-radius:6px;background:#e6f1eb;color:#255342}.empty{text-align:center;color:#52675e;padding:22px}
.pagination,.page-controls{display:flex;align-items:center;flex-wrap:wrap;gap:10px}
.pagination{justify-content:space-between;margin-top:14px;padding-top:12px;border-top:1px solid #e0eae4;color:#52675e}
.pagination label{display:flex;align-items:center;gap:6px}.page-controls span{font-variant-numeric:tabular-nums}
.step,.requirements{margin-top:16px;padding-top:14px;border-top:1px solid #e0eae4}.step h3,.requirements h3{margin:0 0 5px}
.requirements p{white-space:pre-wrap}.entry,.upload{margin:10px 0}.entry label,.upload{display:flex;flex-direction:column;gap:5px;font-size:14px}
.entry input[type=number]{width:110px}.entry input:not([type=number]){width:min(250px,65vw)}.upload input{padding:7px 0;border:0}
.defects{margin:14px 0;padding:10px 14px 14px;border:1px solid #dfe9e3;border-radius:8px;min-width:0}
.defects legend{padding:0 5px;font-weight:600}.defect-entry+.defect-entry{padding-top:10px;border-top:1px solid #e8efeb}
.defect-summary{display:flex;flex-wrap:wrap;align-items:center;gap:12px;margin-top:10px}.defect-history{padding-left:18px}
.photos{display:flex;flex-wrap:wrap;gap:10px;margin:6px 0 10px}.photos img{width:92px;height:92px;object-fit:cover;border-radius:6px}
.photos figure{margin:0;display:grid;gap:5px}.history{padding-left:18px}.history li{margin-top:8px}
.feedback{padding:9px 12px;background:#eaf5ee;border-radius:6px}.feedback.error{background:#faece8;color:#912e22}
:global(body:has(dialog.coloring-detail[open])){overflow:hidden}
.coloring-page:has(.coloring-detail[open]) > :not(.coloring-detail){visibility:hidden}
.coloring-detail{position:fixed;inset:0;width:100%;height:100%;max-width:none;max-height:none;margin:0;padding:0;border:0;background:#f4f8f6;color:#182f29;overflow:hidden}
.coloring-detail[open]{display:grid;grid-template-rows:auto minmax(0,1fr)}
.coloring-detail::backdrop{background:#f4f8f6}
.detail-bar{background:#fff;border-bottom:1px solid #dfe9e3}
.detail-bar-inner,.detail-body{width:min(100%,1120px);margin:0 auto;padding-inline:clamp(16px,4vw,36px)}
.detail-bar-inner{display:flex;align-items:center;gap:16px;padding-block:10px}
.detail-bar-label{color:#52675e;font-size:14px}
.back-button{min-height:44px;flex:none}
.detail-content{overflow:auto;overscroll-behavior:contain}
.detail-body{padding-block:22px 48px;overflow-wrap:anywhere}
.detail-identity h2{font-size:clamp(22px,4vw,28px);margin:0 0 7px}
.detail-identity p,.detail-loading{margin:0;color:#52675e}
.detail-loading{margin-top:18px}
.detail-body .step,.detail-body .requirements{margin-top:16px;padding:clamp(14px,2vw,22px);border:1px solid #dfe9e3;border-radius:10px;background:#fff}
@media(max-width:640px){table{min-width:680px}.batch-date-column{display:none}.batch-date-compact{display:table-cell}}
@media(max-width:520px){.detail-bar-inner{gap:10px}.detail-body{padding-block:16px 32px}}
</style>
