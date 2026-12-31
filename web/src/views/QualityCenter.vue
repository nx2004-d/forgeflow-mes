<script setup>
import MobileOrderArt from '../components/MobileOrderArt.vue'
import QualityArtRules from '../components/QualityArtRules.vue'
import QualityArtRecord from '../components/QualityArtRecord.vue'
import { useListDate } from '../use-mobile'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { useSession } from '../session'
import { formatMinute } from '../format-minute'
import { operationJournal } from '../operations'
import { qualityModes, requestQualityCheck } from '../quality-check'
import { taskGroups, qualityAction, qualitySettings, handoffCount, resumeLocation, qualityRecordId } from '../quality-center'
import '../styles/production-routes.css'
import '../styles/quality-center.css'

const listDate=useListDate()

const journal = operationJournal(sessionStorage, useSession().user.userId, 'quality-center')
const route = useRoute(), router = useRouter()
const reviewRoutes = useSession().can('badge:flow:rework:approve') && router.hasRoute('production-routes')
const focused = computed(() => route.query.checkId !== undefined)
const pending = ref(journal.read()), life = new AbortController()
const result = ref(null), tab = ref('OPEN'), page = ref(1), search = ref(''), term = ref('')
const loading = ref(false), saving = ref(false), notice = ref(''), error = ref(''), feedback = ref(null)
const selected = ref(null), remark = ref(''), target = ref(null)
const details = ref({}), candidates = ref([]), finding = ref(false)
let latestLoad = 0
const photo = ref(''), photoTitle = ref(''), photoLoading = ref(false)
const settings = ref(null), orderNo = ref(''), confirmNo = ref('')
const manager = computed(() => result.value?.manager === true)
const busy = computed(() => loading.value || saving.value || finding.value)
const busyReason = computed(() => loading.value ? '正在读取质量记录，请稍候。'
  : saving.value ? '正在保存，请稍候。' : finding.value ? '正在核对人员权限，请稍候。' : '')
const actionLockReason = computed(() => busyReason.value || (pending.value ? '上一笔结果未确认，请先在页首重试原操作。' : ''))
const tabs = computed(() => [
  ['OPEN','异常待办'], ['HISTORY','质检记录'],
  ...(manager.value ? [['STATS','质量统计'],['SETTINGS','质检设置']] : [])
])
function qualityGalleryRow(row) {
  return {...row,galleryKey:`quality:${row.id}`,galleryLabel:[row.serialNo||row.orderNo,row.stageName,row.batchKey,`质检 #${row.id}`].filter(Boolean).join(' · ')}
}
const groups = computed(() => taskGroups(result.value?.rows || [], tab.value === 'HISTORY').map(group=>({...group,rows:group.rows.map(qualityGalleryRow)})))
const platingGalleryLots=computed(()=>(result.value?.platingLots||[]).map(row=>({...row,galleryKey:`return:${row.returnLineId}`,galleryLabel:[row.serialNo||row.orderNo,row.stageName,row.batchKey,`回货 R-${row.returnLineId}`].filter(Boolean).join(' · ')})))
const pages = computed(() => Math.max(1, Math.ceil((result.value?.total || 0) / (result.value?.pageSize || 30))))
const actionText = { REPAIR:'完成返工', ASSIGN:'转为返工', RECHECK:'原岗复检', HANDOFF:'指定同岗接手人',
  RESUME:'续交原表', CANCEL:'撤销重办', SCRAP:'登记报废单据' }
const decisionText = { REWORK:'返工', SCRAP:'报废申请', HOLD:'待确认' }
const submitText = { REPAIR:'提交原岗复检', ASSIGN:'确认转为返工', HANDOFF:'确认授权', CANCEL:'确认撤销', SCRAP:'确认报废结案' }
const successText = {
  REPAIR:'返工已登记，请交回原岗位复检。', ASSIGN:'已转为返工，请责任工序处理。',
  HANDOFF:'已授权同岗人员接手，原质检人仍可按原记录办理。', CANCEL:'已撤销本次确认，请回原工作台重新核实办理。',
  SCRAP:'报废单据已登记，质量待办已结案。未扣库存，未放行。'
}

watch([error,notice], () => feedback.value?.scrollIntoView({block:'nearest'}), {flush:'post'})

function edit(id,action) {
  selected.value = id
  target.value = null
  details.value = {action,assigneeId:null,quantity:'',externalNo:'',approvedBy:''}
  candidates.value = []
  remark.value = notice.value = error.value = ''
}
async function start(row,action) {
  if (busy.value || pending.value) return
  if (action === 'RECHECK') return recheck(row)
  if (action === 'RESUME') return router.push(resumeLocation(row))
  edit(row.id,action)
  if (action !== 'HANDOFF') return
  finding.value = true
  try {
    candidates.value = (await api('/mes/quality/checks/' + row.id + '/candidates', {signal:life.signal})).data
  } catch(e) { await actionFailure(e) }
  finally { finding.value = false }
}
async function actionFailure(e) {
  if (![403,409].includes(e.code)) { error.value = e.message; return }
  await load()
  if (error.value !== e.message) error.value = [e.message, error.value].filter(Boolean).join(' ')
}
function blockedReason(row) {
  if (details.value.action === 'HANDOFF' && !candidates.value.length)
    return finding.value ? '正在核对人员权限…' : error.value || '暂无其他同岗人员，请主管核对本工序岗位和部门授权。'
  if (details.value.action === 'ASSIGN' && !target.value)
    return row.targets?.length ? '请先选择责任工序。' : '没有可选的责任工序，请主管核对工单路线。'
  try { qualityAction(row,remark.value,target.value,details.value) }
  catch(e) { return e.message }
  return ''
}
async function load(requested = page.value) {
  if (life.signal.aborted) return
  const request = ++latestLoad
  loading.value = true
  edit(null)
  try {
    const scope = tab.value === 'HISTORY' ? 'HISTORY' : 'OPEN'
    const search = term.value
    const checkId = focused.value ? qualityRecordId(route.query.checkId) : undefined
    const get = async n => (await api('/mes/quality/center', {
      query:{search, page:n, scope, checkId}, signal:life.signal
    })).data
    let data = await get(requested)
    if (request !== latestLoad) return
    const last = Math.max(1, Math.ceil(data.total / (data.pageSize || 30)))
    if (requested > last) {
      requested = last
      data = await get(last)
      if (request !== latestLoad) return
    }
    result.value = data
    page.value = requested
    if (manager.value) {
      settings.value = {enabled:data.enabled, strict:data.strict, policies:data.policies.map(p => ({...p, mode:p.mandatory?'SPECIAL':p.mode}))}
    } else {
      settings.value = null
      if (!tabs.value.some(([key]) => tab.value === key)) tab.value = 'OPEN'
    }
  } catch (e) {
    if (request !== latestLoad) return
    result.value = settings.value = null
    if (e.code === 403) tab.value = 'OPEN'
    error.value = e.message
  } finally { if (request === latestLoad) loading.value = false }
}
function changeTab(key) {
  if (busy.value || key === tab.value) return
  tab.value = key
  orderNo.value = confirmNo.value = ''
  if (!route.query.search) search.value = term.value = ''
  load(1)
}
function searchOrders() {
  term.value = search.value.trim()
  if (focused.value) {
    return router.replace({query:{...route.query, checkId:undefined, search:term.value || undefined, scope:tab.value}})
  }
  load(1)
}

async function save(row) {
  if (busy.value) return
  saving.value = true
  error.value = notice.value = ''
  try {
    const record = pending.value || journal.prepare('/mes/quality/checks/' + row.id + '/action', qualityAction(row,remark.value,target.value,details.value))
    await journal.send(api)
    pending.value = null
    await load()
    notice.value = successText[record.body.action]
  } catch(e) {
    pending.value = journal.read()
    await actionFailure(e)
  } finally { saving.value = false }
}
async function recheck(row) {
  if (busy.value || pending.value || !row.canRecheck) return
  saving.value = true
  edit(null)
  try {
    const {data} = await api('/mes/quality/checks/' + row.id + '/recheck', {signal:life.signal})
    const checked = await requestQualityCheck({...data, recheck:true}, {signal:life.signal})
    if (checked) {
      await load()
      notice.value = checked.passed ? '复检已通过。' : '复检仍有异常，请查看后续待办。'
    }
  } catch(e) { await actionFailure(e) }
  finally { saving.value = false }
}

function closePhoto() {
  if (photo.value) URL.revokeObjectURL(photo.value)
  photo.value = ''
}
async function preview(row) {
  if (photoLoading.value) return
  photoLoading.value = true
  error.value = ''
  closePhoto()
  try {
    const blob = await api('/mes/quality/checks/' + row.id + '/photo', {responseType:'blob',signal:life.signal})
    if (life.signal.aborted) return
    if (!(blob instanceof Blob) || !blob.size) throw Error('未读取到质检照片，请刷新后重试。')
    photoTitle.value = (row.serialNo || row.orderNo) + ' · ' + row.stageName + '质检照片'
    photo.value = URL.createObjectURL(blob)
  } catch(e) { error.value = e.message }
  finally { photoLoading.value = false }
}

async function configure(strictOrder = false) {
  if (!manager.value || busy.value || (strictOrder && !confirmNo.value)) return
  saving.value = true
  notice.value = error.value = ''
  const number = confirmNo.value
  confirmNo.value = ''
  try {
    const body = strictOrder ? {orderNo:number} : qualitySettings(settings.value)
    await api(strictOrder ? '/mes/quality/strict' : '/mes/quality/settings', {method:'POST',body})
    if (strictOrder) orderNo.value = ''
    else await load()
    notice.value = strictOrder ? '工单 ' + number + ' 已加严。' : '已保存设置，今后新建的路线按此执行。'
  } catch (e) {
    error.value = e.uncertain ? '提交结果未确认，请刷新并核实设置后再操作。' : e.message
  } finally { saving.value = false }
}

function openQuery() {
  tab.value = route.query.scope === 'HISTORY' ? 'HISTORY' : 'OPEN'
  search.value = term.value = typeof route.query.search === 'string' ? route.query.search.trim().slice(0,100) : ''
  load(1)
}
onMounted(openQuery)
watch(() => [route.query.search, route.query.scope, route.query.checkId], openQuery)
onBeforeUnmount(() => {life.abort(); closePhoto()})
</script>

<template>
<section class="route-ui rt-board quality-center">
  <div class="rt-line">
    <h1>质量中心</h1>
    <router-link v-if="router.hasRoute('lots')" :to="{name:'lots',query:term?{search:term}:{}}">批次专检与异常</router-link>
    <button type="button" :disabled="busy" @click="load()">刷新</button>
  </div>
  <nav aria-label="质量中心分类" class="rt-tabs">
    <button v-for="[key,title] in tabs" :key="key" type="button" :aria-pressed="tab===key"
            :disabled="busy" @click="changeTab(key)">{{ title }}</button>
  </nav>
  <div v-if="pending" class="rt-note" role="alert">
    上一笔{{ actionText[pending.body.action] }}结果未确认。重试会保留原操作编号和处理说明。
    <button type="button" :disabled="busy" @click="save()">重试原操作</button>
  </div>
  <div v-if="notice || error" ref="feedback">
    <p v-if="notice" role="status">{{ notice }}</p>
    <p v-if="error" role="alert" class="rt-note">{{ error }}</p>
  </div>
  <small v-if="busyReason" class="action-reason" role="status">{{ busyReason }}</small>

  <template v-if="tab==='OPEN' || tab==='HISTORY'">
    <div class="quality-search">
      <form class="rt-search" @submit.prevent="searchOrders">
        <input type="search" v-model="search" aria-label="查找质检工单" maxlength="100" placeholder="输入流水号或工单号" :disabled="busy">
        <button class="primary" :disabled="busy">{{ focused ? '取消定位并查询' : '查询' }}</button>
      </form>
      <p v-if="result && !loading && groups.length" class="quality-total">{{ term?'搜索结果':'共' }} {{ result.total }} 条{{ pages>1?'，以下按本页记录分组':'' }}</p>
    </div>
    <template v-if="result && !loading">
      <p v-if="!groups.length && focused" class="rt-note">未找到指定的质检记录，工序或权限可能已变化。{{ tab==='OPEN' ? '已办结的记录可切换到质检记录核对。' : '请核对流水号和记录编号。' }}</p>
      <p v-else-if="!groups.length && !(tab==='OPEN' && result.platingTotal)" class="rt-panel">{{ term?'未找到匹配的质检记录。':tab==='OPEN'?'暂无待处理异常。':'暂无质检记录。' }}</p>
      <section v-if="tab==='OPEN' && !focused && result.platingTotal" class="quality-group" aria-label="电镀未结批次">
        <div class="rt-line">
          <h2>电镀未结批次 <span>{{result.platingTotal}}</span></h2>
          <router-link :to="{name:'workshop',query:{lane:'ISSUE',search:term}}">查看车间异常清单</router-link>
        </div>
        <p class="quality-id">由电镀主管在原工作台处理，无需重复登记返工。{{result.platingTotal>5?'这里只列出最早的 5 批。':''}}</p>
        <div class="quality-grid">
          <article v-for="item in platingGalleryLots" :key="item.returnLineId" class="quality-row quality-overview">
            <MobileOrderArt :order-id="item.orderId" :serial-no="item.serialNo || item.orderNo" :gallery-key="item.galleryKey" :gallery-label="item.galleryLabel" :orders="selected || actionLockReason ? [] : platingGalleryLots" />
            <div class="quality-data">
              <h3>{{ item.serialNo || item.orderNo }} <small>{{item.stageName}}</small></h3>
              <p class="quality-id">{{item.batchKey}} · {{listDate(formatMinute(item.createdAt))}}</p>
              <p class="quality-warn">{{item.lotStatus}}</p>
            </div>
            <router-link :to="{name:'workshop',query:{lane:'ISSUE',search:item.serialNo||item.orderNo}}">核对此单</router-link>
          </article>
        </div>
      </section>
      <section v-for="group in groups" :key="group.title" :aria-label="group.title" class="quality-group">
        <h2>{{ group.title }} <span>{{ group.rows.length }}</span></h2>
        <div class="quality-grid">
          <article v-for="row in group.rows" :key="row.id" class="quality-row" :aria-label="'质检 '+(row.serialNo || row.orderNo)">
            <QualityArtRecord v-if="row.artCheck" :record="row.artCheck"/>
            <div class="quality-overview">
              <MobileOrderArt :order-id="row.orderId" :serial-no="row.serialNo || row.orderNo" :gallery-key="row.galleryKey" :gallery-label="row.galleryLabel" :orders="selected || actionLockReason ? [] : group.rows" />
              <div class="quality-data">
                <h3>{{ row.serialNo || row.orderNo }}
                  <span class="quality-status" :data-status="row.archived || row.origin==='CANCELED' ? 'ARCHIVED' : row.paused || row.origin==='PENDING' || row.remaining>0 || row.legacyUnverified ? 'PENDING' : row.status">{{ row.task.label }}</span>
                </h3>
                <p class="quality-id">{{ row.stageName }} <span>{{ listDate(formatMinute(row.createdAt)) }}</span></p>
                <dl class="quality-quantities">
                  <div><dt>检查</dt><dd>{{ row.quantity }}</dd></div>
                  <div><dt>合格</dt><dd>{{ row.passed }}</dd></div>
                  <div :class="{defect:row.rejected>0}"><dt>不合格</dt><dd>{{ row.rejected }}</dd></div>
                </dl>
                <small v-if="row.choices.length && selected!==row.id && actionLockReason" class="action-reason action-reason--row" role="status">{{ actionLockReason }}</small>
                <small v-if="row.hasPhoto && photoLoading" class="action-reason action-reason--row" role="status">正在读取质检照片，请稍候。</small>
              </div>
              <div v-if="row.hasPhoto || (row.choices.length && selected!==row.id)" class="quality-buttons">
                <template v-if="selected!==row.id">
                  <button v-for="(choice,index) in row.choices" :key="choice" type="button" :class="{primary:index===0}"
                          :disabled="busy || !!pending" @click="start(row,choice)">{{ actionText[choice] }}</button>
                </template>
                <button type="button" v-if="row.hasPhoto" :disabled="photoLoading" @click="preview(row)">查看照片</button>
              </div>
            </div>
            <div class="quality-byline">
              <span v-if="row.serialNo">{{ row.orderNo }}</span>
              <span v-if="row.batchKey">{{ row.batchKey }}</span>
              <span>{{ qualityModes[row.mode] }} · {{ row.actor }}</span>
            </div>
            <p v-if="row.replateRecheck && row.originalReturnLineId" class="quality-id">关联原回厂明细 {{ row.originalReturnLineId }}</p>
            <div v-if="row.reason || row.remark || row.targetName || row.originalDisposition" class="quality-detail quality-issue">
              <strong v-if="row.reason">{{ row.reason }}</strong>
              <p v-if="row.originalDisposition">原申请 {{ decisionText[row.originalDisposition] }}</p>
              <p v-if="row.targetName">责任工序 {{ row.targetName }}</p>
              <p v-if="row.remark">{{ row.remark }}</p>
            </div>
            <div v-if="row.source" class="quality-detail">
              <p v-if="!Object.keys(row.source).length" class="quality-warn">原表明细未留存，请主管核对原批次和实物。</p>
              <p v-if="row.source.expected != null">原表应检 {{ row.source.expected }} 件 · 数量{{ row.source.quantityPass?'相符':'不符' }}</p>
              <p v-if="row.source.replateQuantity != null">返镀 {{ row.source.replateQuantity }} 件 · 其他异常 {{ row.source.defectQuantity }} 件</p>
              <p v-if="row.source.reworkQty != null">原表返工 {{ row.source.reworkQty }} 件</p>
              <p v-if="row.source.remark || row.source.reason">原表说明　{{ row.source.remark || row.source.reason }}</p>
            </div>
            <p v-if="row.legacyUnverified" class="quality-warn">原表明细未留存，请主管核对原批次和实物。</p>
            <div v-for="(entry,index) in row.actions" :key="index" class="quality-detail rt-record">
              <p>{{ actionText[entry.action] || '处理' }} · {{ entry.actor }}　{{ formatMinute(entry.createdAt) }}</p>
              <p v-if="entry.action==='ASSIGN'">{{ decisionText[entry.originalDisposition] || '原申请类型未留存' }} → {{ entry.targetName }}返工</p>
              <p v-if="entry.action==='HANDOFF'">授权 {{ entry.assignee }} 接手 {{ entry.quantity }} 件</p>
              <p v-if="entry.action==='SCRAP'">报废 {{ entry.quantity }} 件 · 单号 {{ entry.externalNo }} · 批准人 {{ entry.approvedBy }}</p>
              <p>{{ entry.remark }}</p>
            </div>
            <p v-if="row.unsubmittedPhoto" class="quality-warn">原表照片尚未提交，请办理时附上本批原照片。</p>
            <p v-else-if="row.sourcePhoto && !row.hasPhoto">已关联原工序照片，请到原工序查看。</p>
            <p v-if="row.task.hint" class="quality-hint">{{ row.task.hint }}</p>
            <router-link v-if="row.paused && reviewRoutes && row.orderId" :to="{name:'production-routes',query:{id:String(row.orderId)}}">核对路线申请</router-link>
            <form v-if="selected===row.id" class="rt-record" @submit.prevent="save(row)">
              <template v-if="details.action==='ASSIGN'">
                <label>责任工序
                  <select v-model="target" required :disabled="busy || !!pending">
                    <option :value="null" disabled>请选择返工工序</option>
                    <option v-for="(s,i) in row.targets" :key="s.stageId" :value="s.stageId">{{ i+1 }} · {{ s.name }}</option>
                  </select>
                </label>
              </template>
              <template v-if="details.action==='HANDOFF'">
                <label>同岗接手人
                  <select v-model="details.assigneeId" required :disabled="busy || !!pending">
                    <option :value="null" disabled>请选择同岗人员</option>
                    <option v-for="person in candidates" :key="person.userId" :value="person.userId">{{ person.name }} · {{ person.userId }}</option>
                  </select>
                </label>
                <p>请先核对原经办人、实物件数和照片。{{ row.assignee ? '重新指定后，上一名接手人的授权将失效。' : '' }}</p>
              </template>
              <p v-if="details.action==='CANCEL'" class="quality-warn">撤销后将保留本次记录和照片，原授权失效。请核对实物再重新提交原表。</p>
              <template v-if="details.action==='SCRAP'">
                <p>仅限已在原流程完成审批和实物处置的报废单。登记不会扣减库存或放行。</p>
                <label>外部单号<input v-model="details.externalNo" maxlength="80" required :disabled="busy || !!pending"></label>
                <label>批准人<input v-model="details.approvedBy" maxlength="80" required :disabled="busy || !!pending"></label>
              </template>
              <label v-if="['HANDOFF','SCRAP'].includes(details.action)">
                {{ details.action==='HANDOFF' ? '核实件数' : '报废数量' }}（{{ handoffCount(row) }} 件）
                <input v-model="details.quantity" inputmode="numeric" pattern="[0-9]+" maxlength="10" required :disabled="busy || !!pending">
              </label>
              <label>处理说明（必填，最多 300 字）
                <textarea v-model="remark" maxlength="300" required rows="2" :disabled="busy || !!pending"
                          :placeholder="details.action==='ASSIGN'?'填写返工要求':'填写核实结果、原因和实际处置情况'"></textarea>
              </label>
              <small v-if="actionLockReason || blockedReason(row)" class="quality-warn action-reason" role="status">{{ actionLockReason || blockedReason(row) }}</small>
              <div class="rt-buttons">
                <button class="primary" :disabled="busy || !!pending || !!blockedReason(row)">
                  {{ submitText[details.action] }} · {{ handoffCount(row) }} 件
                </button>
                <button type="button" :disabled="busy" @click="edit(null)">取消</button>
              </div>
            </form>
          </article>
        </div>
      </section>
      <nav aria-label="记录翻页" class="rt-buttons" v-if="pages>1">
        <button type="button" :disabled="page<=1 || busy" @click="load(page-1)">上一页</button>
        <span>第 {{ page }} / {{ pages }} 页</span>
        <button type="button" :disabled="page>=pages || busy" @click="load(page+1)">下一页</button>
        <small v-if="busy || page<=1 || page>=pages" class="action-reason action-reason--row" role="status">
          {{ busyReason || (page<=1 ? '已是第一页，可点下一页。' : '已是最后一页，可点上一页。') }}
        </small>
      </nav>
    </template>
  </template>

  <template v-if="manager && tab==='STATS'">
    <section class="rt-panel">
      <h2>各工序质检情况</h2>
      <p v-if="term">仅统计匹配「{{ term }}」的流水号或工单号。</p>
      <p>初检和复检分开统计。最终合格为初检与复检的合格件数之和，异常和返工次数包含复检。</p>
      <p v-if="result.stats?.some(item => item.unverifiedQuantity>0)" class="quality-warn">
        旧包装或上色混批来源待核对，初检保留原登记数。请核对涉疑件数后再确认最终合格数。
      </p>
      <p v-if="!result.stats?.length">暂无统计记录。</p>
      <div v-else class="quality-table" role="region" aria-label="工序质检统计" tabindex="0">
        <table>
          <thead><tr><th>工序</th><th>初检件数</th><th>初检合格</th><th>初检不合格</th><th>复检件数</th><th>最终合格</th><th>待核件数</th><th>异常次数</th><th>返工次数</th></tr></thead>
          <tbody><tr v-for="item in result.stats" :key="item.stageName">
            <th scope="row">{{ item.stageName }}</th><td>{{ item.quantity }}</td><td>{{ item.passed }}</td>
            <td :class="{defect:item.rejected>0}">{{ item.rejected }}</td><td>{{ item.rechecked ?? '—' }}</td>
            <td>{{ item.unverifiedQuantity>0 ? '待核对' : item.finalPassed ?? '—' }}</td>
            <td :class="{defect:item.unverifiedQuantity>0}">{{ item.unverifiedQuantity ?? '—' }}</td>
            <td>{{ item.abnormal }}</td><td>{{ item.rework }}</td>
          </tr></tbody>
        </table>
      </div>
    </section>
    <section class="rt-panel">
      <h2>异常原因</h2>
      <p v-if="!result.reasons?.length">暂无异常记录。</p>
      <div v-for="item in result.reasons" :key="item.reason" class="rt-line rt-record">
        <span>{{ item.reason }}</span><strong>{{ item.count }} 次</strong>
      </div>
    </section>
  </template>

  <template v-if="manager && settings && tab==='SETTINGS'">
    <QualityArtRules/>
    <form class="rt-panel" @submit.prevent="configure()">
      <h2>新路线质检规则</h2>
      <p>保存后仅影响新建路线。已开工订单保留原规则，需要时可单独加严。</p>
      <div class="rt-buttons">
        <label><input type="checkbox" v-model="settings.enabled" :disabled="busy">启用质检</label>
        <label><input type="checkbox" v-model="settings.strict" :disabled="busy">严格模式，所有质检都要拍照</label>
      </div>
      <p>常规模式下，专检、异常和复检必须拍照。关键工序固定为专检。</p>
      <div class="quality-policies">
        <label v-for="item in settings.policies" :key="item.code">
          <span>{{ item.name }} <small v-if="item.mandatory" class="action-reason">关键工序固定为专检，不能更改。</small></span>
          <select v-model="item.mode" :aria-label="item.name+'质检方式'" :disabled="item.mandatory || busy">
            <option v-for="(name,mode) in qualityModes" :key="mode" :value="mode">{{ name }}</option>
          </select>
        </label>
      </div>
      <button class="primary" :disabled="busy">保存质检设置</button>
      <small v-if="busyReason" class="action-reason" role="status">{{ busyReason }}</small>
    </form>
    <form class="rt-panel" @submit.prevent="confirmNo=orderNo.trim()">
      <h2>指定工单加严</h2>
      <p>可对已开工的新路线工单单独加严。开启后每次质检必须拍照，无法撤销。</p>
      <div class="rt-search">
        <input v-model="orderNo" aria-label="完整工单号" required pattern=".*\S.*" maxlength="100" placeholder="请输入完整工单号" :disabled="busy">
        <button type="submit" :disabled="busy">加严此单</button>
      </div>
      <small v-if="busyReason" class="action-reason" role="status">{{ busyReason }}</small>
    </form>
  </template>
</section>

<el-dialog :model-value="!!photo" :title="photoTitle" width="min(96vw,960px)" append-to-body @close="closePhoto">
  <img v-if="photo" :src="photo" :alt="photoTitle" class="quality-image" @error="closePhoto();error='照片无法显示，请重新加载。'">
</el-dialog>
<el-dialog :model-value="!!confirmNo" title="确认加严" width="min(94vw,430px)" append-to-body @close="confirmNo=''">
  <p>工单 <strong>{{ confirmNo }}</strong> 将要求所有质检拍照。确认后无法撤销。</p>
  <template #footer>
    <el-button @click="confirmNo=''">取消</el-button>
    <el-button type="primary" :disabled="busy" @click="configure(true)">确认加严</el-button>
    <small v-if="busyReason" class="action-reason" role="status">{{ busyReason }}</small>
  </template>
</el-dialog>
</template>
