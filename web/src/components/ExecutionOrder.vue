<script setup>
import { computed, inject, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { api } from '../api'
import { useSession } from '../session'
import { useImagePreview } from '../image-preview'
import { formatMinute } from '../format-minute'
import { operationJournal } from '../operations'
import { creationFields } from '../create-sheet-fields'
import { lotStates } from '../lot-actions'
import { executionDraft, syncExecutionField, executionValues, digestArtwork, stages } from '../order-execution'
import ExecutionFields from './ExecutionFields.vue'

const props = defineProps({order:{type:Object,required:true}, wait:String})
const emit = defineEmits(['reload'])
const session = useSession()
const order = props.order, plan = order.execution, id = order.workorderId
const version = plan?.version ?? order.version
const path = '/mes/orders/'+id+'/execution/'
const closed = ['CLOSED','SHIPPED','CANCELED'].includes(order.flowStatus) || plan?.state==='CANCELED'
const canAssign = !!(plan?.canAssign ?? order.canAssign) && session.can('mes:pro:workorder:add')
  && order.flowStatus!=='CANCELED' && (!plan || plan.canEdit)
const editable = !closed && !!plan?.canEdit && session.can('mes:pro:workorder:add') && plan.state!=='CHANGE_PENDING'
  && (!plan.artworkId || session.can('mes:order:edit:production'))
const reviewer = !closed && !!plan?.canApprove && session.can('mes:order:approve')
const change = plan?.pendingChange
const affectedLots = plan?.affectedLots || []
const isolated = ref(false)
const isolationReason = computed(()=>affectedLots.length && !isolated.value ? '批准前请逐批核对并隔离旧版在制品。' : '')
const journal = operationJournal(sessionStorage,session.user.userId,'execution:'+id)
const pending = ref(journal.read()), busy = ref(false), error = ref(''), mode = ref('')
const names = {PENDING:'待核对',WAIT_ARTWORK:'待核黑白稿',ACTIVE:'已核定',CHANGE_PENDING:'变更待审批',CANCELED:'已撤销'}
const source = order.reorderSourceId ?? plan?.reorderSourceId
const reorder = !!source || !!plan?.reuse
const sheet = ref({...order.productionSheet})
const savedDesign = order.productionSheet?.designNo
const model = ref({...executionValues(plan || {},reorder)})
const note = ref(''), sales = ref([]), salesId = ref(plan?.salesUserId ?? order.salesUserId)
const artworkList = order.permissions?.includes('mes:order:artwork:read') ? order.artworks || [] : []
const initialArt = plan?.artworkId || artworkList.find(row=>plan?.artworkSha256 && row.sha256===plan.artworkSha256)?.artworkId
  || (artworkList.length===1 ? artworkList[0].artworkId : undefined)
const selected = ref(initialArt)
const inspected = ref(false), acknowledged = ref(false)
const {url:image,loading:imageBusy,open,close,error:imageError} = useImagePreview()
const matches = computed(()=>artworkList.some(row => row.artworkId === selected.value))
const draft = computed(()=>executionDraft({productionSheet:sheet.value,execution:model.value,artworkId:plan?.artworkId ? selected.value : null,reorderSourceId:reorder}))
const initialDraft = JSON.stringify(draft.value)
const review = inject('executionReview',null)
const reviewDrafts = review?.drafts
const reviewKey = session.user.userId+':'+id
const newerVersion = computed(()=>review?.saved.value?.key===reviewKey && review.saved.value.version>version)
const reviewing = editable && plan.state==='WAIT_ARTWORK' && !plan.artworkId
const previous = reviewing && reviewDrafts?.get(reviewKey)
const changedVersion = ref(!!previous && (previous.version!==version || previous.serialNo!==order.serialNo || previous.initialDraft!==initialDraft))
if (previous && !changedVersion.value) {
  sheet.value={...previous.sheet}
  model.value={...previous.model}
}
const unsaved = computed(()=>!plan?.artworkId && (changedVersion.value || JSON.stringify(draft.value)!==initialDraft))
let submitted=false
onBeforeUnmount(()=>{
  if (!reviewing || submitted || changedVersion.value || !reviewDrafts || (newerVersion.value && review.saved.value.clearDraft)) return
  if (!unsaved.value) reviewDrafts.delete(reviewKey)
  else reviewDrafts.set(reviewKey,{version,serialNo:order.serialNo,initialDraft,sheet:{...sheet.value},model:{...model.value}})
})
const previewBody = computed(()=>({productionSheet:draft.value.productionSheet,execution:draft.value.execution,serialNo:String(order.serialNo),
  ...(source?{reorderSourceId:source}:{})}))
const wait = computed(()=> props.wait || (newerVersion.value ? '变更已保存，请重新读取订单，核对最新生产资料。'
  : busy.value ? '正在保存，请等待结果。' : imageBusy.value ? '正在读取原图，请稍候。'
  : pending.value ? '上次结果待确认，请重试原操作。' : !Number.isSafeInteger(version) ? '缺少流程版本，请刷新订单。' : ''))
const needArt = computed(()=> !matches.value ? '请先上传本单黑白稿并选择原图。'
  : !inspected.value ? '请打开本单原图，核对流水号和图号。' : !acknowledged.value ? '请确认流水号、图号和黑白稿一致。' : '')
const draftConflict = computed(()=>changedVersion.value ? '本单已更新，原草稿未套用。请核对原拟变更图号 '+(previous.sheet.designNo || '待补')+'，放弃旧稿后按最新资料重新填写。' : '')
const binding = computed(()=>wait.value || draftConflict.value || (unsaved.value ? '生产资料尚未提交，请展开完善生产资料并提交变更，或放弃本次修改。'
  : (props.order.execution?.version ?? props.order.version)!==version || props.order.productionSheet?.designNo!==savedDesign
    ? '订单版本或图号已变化，请重新读取订单。'
  : !savedDesign ? '请先完善本单图号。' : needArt.value))
const changing = computed(()=>wait.value || draftConflict.value || (!note.value.trim() ? '请填写本次变更说明。'
  : plan?.artworkId && selected.value && selected.value !== plan.artworkId ? needArt.value : ''))
const judging = computed(()=>wait.value || (change?.requestedBy===session.user?.userId ? '请另一名获授权主管复核本次变更。' : !note.value.trim() ? '请主管核对申请并填写在制品处置意见。' : ''))
const assigning = computed(()=>wait.value || (!salesId.value || !note.value.trim() ? '请选择业务员并说明原因。' : ''))
const labels = Object.fromEntries([...creationFields.map(([key,title])=>[key,key==='designNo'?'图号':title]),...Object.entries(stages),
  ['craft','主工艺'],['material','制胚材料'],['mouldUserId','刻模人员编号'],['salesUserId','业务员编号'],['mouldCount','模具套数'],
  ['printMethod','印刷工艺'],['printOperator','印刷人'],['platingFactory','电镀厂'],['reuse','核旧模'],['artworkId','图稿编号'],
  ['colorNote','上色色号'],['printColorNote','印刷色号'],['sampleQuantity','打样件数'],['confirmation','确认方式'],['sequence','先后顺序'],['artwork3d','立体图核对']])
function describe(value) {
  if (value===true || value===false) return value ? '是' : '否'
  return ({STAGED:'分阶段',FINAL:'最终统一',PLATE_FIRST:'先电镀',COLOR_FIRST:'先上色'})[value] || String(value ?? '待核')
}
function summary(record) {
  const values = {...record?.productionSheet,...record?.execution}
  return Object.keys(labels).filter(key=>values[key] != null && values[key]!=='').map(key=>labels[key]+' '+describe(values[key])).join(' · ')
}
const decisions = {PENDING:'待审批',APPROVED:'已批准',REJECTED:'已驳回',CANCELED:'已撤销'}
function amendments(draft) {
  const before = {...order.productionSheet,...plan}
  const after = {...draft?.productionSheet,...draft?.execution,artworkId:draft?.artworkId}
  return Object.keys(labels).filter(key=>describe(before[key])!==describe(after[key])).map(key=>
    labels[key]+'　'+describe(before[key])+' → '+describe(after[key]))
}
function showOriginal(artworkId) {
  if (!artworkList.some(row=>row.artworkId===artworkId) || !/^[1-9]\d*$/.test(String(artworkId))) return
  selected.value=artworkId
  open('/mes/orders/'+id+'/artworks/'+artworkId+'/content',{originalOnly:true})
}
watch(selected,()=>{ inspected.value=false; acknowledged.value=false; close() },{flush:'sync'})
function toggle(next) {
  mode.value=mode.value===next?'':next
  note.value=error.value=''
  selected.value=initialArt
  acknowledged.value=inspected.value=false
  close()
}
function discardDraft() {
  reviewDrafts?.delete(reviewKey)
  changedVersion.value=false
  sheet.value={...order.productionSheet}
  model.value=executionValues(plan || {},reorder)
  acknowledged.value=inspected.value=false
  close()
}
async function save(action,problem='') {
  if (action==='bind' && binding.value) return
  if (action==='change' && draftConflict.value) return
  if (action==='approve' && isolationReason.value) return
  if (problem || busy.value || props.wait || (action && wait.value)) return
  busy.value=true
  error.value=''
  try {
    if (action) {
      const body = {expectedVersion:version}
      if (action==='bind') Object.assign(body,{serialNo:String(order.serialNo),designNo:savedDesign,artworkId:selected.value})
      else {
        body.reason=note.value.trim()
        if (action==='change') {
          body.draft=draft.value
          if (plan.artworkId && selected.value && selected.value !== plan.artworkId) {
            delete body.draft.execution.artworkSha256
            const hash=await digestArtwork(await (await fetch(image.value)).blob())
            if(hash)body.draft.execution.artworkSha256=hash
          }
        }
        if (action==='assign') body.salesUserId=salesId.value
        if (action==='approve'||action==='reject') body.changeId=change.changeId
        if (action==='approve' && affectedLots.length) body.isolateLots=true
      }
      journal.prepare(path+action,body)
    }
    const saved = journal.read()
    if (!['bind','change','approve','reject','cancel','assign'].some(name=>saved?.url===path+name) || saved.method)
      throw new Error('提交记录与本单不符，请联系负责人。')
    const {data}=await journal.send(api,({data})=>{
      if (!Number.isSafeInteger(data?.version)) throw new Error('版本回执缺失，请重试核对本单。')
    })
    if (['change','bind','cancel'].some(name=>saved.url===path+name)) {
      submitted=true
      reviewDrafts?.delete(reviewKey)
    }
    // 切换资料页签时本组件可能已卸载，仍需通知当前正在查看同一工单的详情页。
    if (review) review.saved.value={key:reviewKey,version:data.version,clearDraft:submitted}
    else emit('reload')
  } catch (err) {
    error.value=err.message
    if (err.code===409) error.value+=' 请重新读取订单并核对最新版本。'
  } finally { pending.value=journal.read(); busy.value=false }
}
onMounted(async()=>{
  if(!canAssign) return
  try { sales.value=(await api('/mes/orders/execution/options')).data.sales || [] }
  catch (err) { error.value=err.message }
})
</script>

<template>
  <section class="execution-order" aria-label="生产版本与路线">
    <header v-if="plan">
      <h2>第 {{ plan.revision }} 版 · {{ names[plan.state] || '待核对' }}</h2>
      <strong>{{ plan.phase==='SAMPLE' ? '第 '+plan.sampleRound+' 轮样品 · '+plan.sampleQuantity+' 件' : '大货' }}</strong>
      <span v-if="plan.artworkId">核定图稿 #{{plan.artworkId}}</span>
      <router-link v-if="plan.sample && $router.hasRoute('samples')" :to="{name:'samples',query:{search:order.serialNo}}">查看样品确认</router-link>
    </header>
    <p v-if="plan?.route?.length">{{plan.route.map(r=>r.name).join(' → ')}}</p>
    <ul v-if="plan?.issues?.length" class="action-reason"><li v-for="issue in plan.issues" :key="issue">{{issue}}</li></ul>
    <p v-if="wait" class="action-reason">{{wait}}</p>
    <button v-if="newerVersion && !props.wait" type="button" @click="emit('reload')">重新读取订单</button>
    <button v-if="pending" type="button" :disabled="busy || !!props.wait" @click="save()">重试原操作</button>
    <p v-if="error" role="alert">{{error}} <button type="button" @click="emit('reload')">重新读取订单</button></p>
    <details v-if="canAssign" :open="!plan"><summary>{{plan ? '指定本单业务员' : '历史订单业务归属'}}</summary>
      <label>业务员<select aria-label="业务员" v-model="salesId"><option :value="undefined">请选择</option>
        <option v-for="person in sales" :key="person.userId" :value="person.userId">{{ person.name }}</option></select></label>
      <label>分配说明<input v-model="note" maxlength="500"></label>
      <small v-if="assigning" class="action-reason">{{assigning}}</small>
      <button :disabled="!!assigning" @click="save('assign',assigning)">指定业务员</button>
    </details>
    <div v-if="plan && (editable || reviewer) && !change" class="row">
      <button v-if="editable" :disabled="!!wait || !!draftConflict" @click="toggle('edit')">{{mode==='edit'?'收起变更':plan.artworkId?'申请变更':'完善生产资料'}}</button>
      <button v-if="reviewer" :disabled="!!wait" @click="toggle('cancel')">{{mode==='cancel'?'保留订单':'撤销订单'}}</button>
    </div>
    <div v-if="editable && ((plan.state==='WAIT_ARTWORK' && !mode) || (plan.artworkId && mode==='edit'))" class="binding">
      <p>流水号 {{order.serialNo}} · 图号 {{savedDesign || '待补'}} </p>
      <p v-if="mode==='edit' && sheet.designNo!==savedDesign">拟变更图号 {{sheet.designNo || '待补'}}</p>
      <button v-if="unsaved" type="button" :disabled="!!wait" @click="discardDraft">放弃本次生产资料修改</button>
      <label v-if="artworkList.length">候选图稿<select aria-label="候选图稿" v-model="selected">
        <option :value="undefined" :disabled="!!plan.artworkId">请选择</option>
        <option v-for="a in artworkList" :key="a.artworkId" :value="a.artworkId">#{{a.artworkId}} {{a.originalName}}</option>
      </select></label>
      <button v-if="matches" :disabled="!!wait" @click="showOriginal(selected)">查看本单原图</button>
      <img v-if="image" :src="image" alt="本单黑白稿" @load="inspected=true">
      <p v-if="imageError" role="alert">{{imageError}}</p>
      <label v-if="image" class="check"><input type="checkbox" v-model="acknowledged">已核对流水号、图号和黑白稿</label>
      <template v-if="mode!=='edit'">
        <small v-if="binding" class="action-reason">{{binding}}</small>
        <button class="main" :disabled="!!binding" @click="save('bind',binding)">核定本版图稿</button>
      </template>
    </div>
    <div v-if="mode==='edit'">
      <div class="grid">
        <label v-for="[key,title,max] in creationFields" :key="key">{{key==='designNo'?'图号':title}}
          <input v-model="sheet[key]" :type="['orderDate','requestDate'].includes(key)?'date':'text'" :maxlength="max">
        </label>
      </div>
      <ExecutionFields v-model="model" @picked="(kind,value)=>syncExecutionField(sheet,kind,value)" :body="previewBody" :reorder="reorder" :locked="!!wait" :reason="wait" />
      <label>变更说明<textarea v-model="note" maxlength="500"></textarea></label>
      <small v-if="changing" class="action-reason">{{changing}}</small>
      <button class="main" :disabled="!!changing" @click="save('change',changing)">提交变更</button>
    </div>
    <div v-if="mode==='cancel'">
      <label>撤销原因<input v-model="note" maxlength="500"></label>
      <small v-if="wait || !note.trim()" class="action-reason">{{wait || '请填写撤销原因。撤销后本单无法继续报工。'}}</small>
      <button :disabled="!!wait || !note.trim()" @click="save('cancel',!note.trim())">确认撤销订单</button>
    </div>
    <div v-if="change">
      <h3>变更待审批</h3>
      <p>{{change.reason}}</p>
      <ul><li v-for="item in amendments(change.draft)" :key="item">{{item}}</li></ul>
      <template v-if="reviewer">
        <template v-if="affectedLots.length">
          <p class="action-reason">若存在在途外协、未签收批次、数量差异或未结问题，请先驳回，处理实物后再申请。</p>
          <label class="check"><input type="checkbox" v-model="isolated">已逐批核对并隔离下列旧版在制品，重新投产</label>
          <ul><li v-for="lot in affectedLots" :key="lot.lotId">
            B{{lot.lotId}} · {{lot.name}} · {{lot.quantity}} 件 · {{lotStates[lot.state] || '待核对'}}
          </li></ul>
          <small v-if="isolationReason" class="action-reason">{{isolationReason}}</small>
        </template>
        <label>在制品处置意见<textarea v-model="note" maxlength="500"></textarea></label>
        <small v-if="judging" class="action-reason">{{judging}}</small>
        <div class="row">
          <button class="main" :disabled="!!judging || !!isolationReason" @click="save('approve',judging)">批准变更</button>
          <button :disabled="!!judging" @click="save('reject',judging)">驳回变更</button>
        </div>
      </template>
    </div>
    <details v-if="plan?.history?.length || plan?.changes?.length"><summary>查看历史版本与审批记录</summary>
      <article v-for="item in plan.history" :key="item.revision">
        <strong>第 {{item.revision}} 版 · {{formatMinute(item.createdAt)}} · 登记人 #{{item.createdBy}}</strong>
        <span v-if="item.artworkId"> · 图稿 #{{item.artworkId}}</span>
        <p>{{summary(item.snapshot)}}</p>
        <p v-if="item.route?.length">{{item.route.map(r=>r.name).join(' → ')}}</p>
      </article>
      <article v-for="item in plan.changes" :key="'change'+item.changeId">
        <strong>变更 #{{item.changeId}} · {{decisions[item.status] || '待核'}} · {{item.reason}}</strong>
        <p>{{formatMinute(item.requestedAt)}} 申请人 #{{item.requestedBy}} · 第 {{item.revision}} 版</p>
        <p>{{summary(item.draft)}}</p>
        <p v-if="item.decision">处置意见　{{item.decision}} · 审批人 #{{item.decidedBy}} · {{formatMinute(item.decidedAt)}}</p>
      </article>
    </details>
  </section>
</template>

<style scoped>
.execution-order { display:grid; gap:10px; margin:8px 0 14px; padding:14px; background:#fff; color:#153d31; border:1px solid #ceded6; border-left:4px solid #145c48; border-radius:7px; font-size:14px; overflow-wrap:anywhere }
header,.row { display:flex; flex-wrap:wrap; align-items:center; gap:8px 18px }
h2,h3,p,ul { margin:0 }
h2 { font-size:18px }
h3 { font-size:16px }
.grid { display:grid; gap:8px; grid-template-columns:repeat(auto-fit,minmax(min(200px,100%),1fr)); margin-bottom:16px }
label { display:grid; gap:4px; margin:8px 0 }
div,label { min-width:0 }
input,select,textarea,button { padding:7px 10px; min-width:0; min-height:40px; border:1px solid #b8d0c4; border-radius:6px; background:white; font:inherit; color:inherit }
button,summary { cursor:pointer }
button.main { color:white; background:#145c48 }
button:disabled { cursor:default; opacity:.55 }
.check { display:flex; align-items:center; gap:8px }
.check input { width:19px; accent-color:#145c48 }
article { margin-top:8px; padding:8px; line-height:1.65; background:#f2f7f4 }
small,img { display:block; margin:6px 0 }
img { max-width:100%; max-height:55vh; object-fit:contain }
[role=alert] { color:#a02f20 }
</style>
