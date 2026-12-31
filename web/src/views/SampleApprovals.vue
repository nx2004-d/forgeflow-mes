<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '../api'
import { useSession } from '../session'
import { operationJournal } from '../operations'
import { useImagePreview } from '../image-preview'
import { formatMinute } from '../format-minute'

const session=useSession()
const sales=session.permissions.includes('mes:sales:work'), opener=session.permissions.includes('mes:pro:workorder:add')
const journal=id=>operationJournal(sessionStorage,session.user.userId,'customer:sample:'+id)
const search=ref(String(useRoute().query.search||''))
const rows=ref([]), drafts=ref({}), busy=ref(''), error=ref(''), notice=ref(''), opened=ref()
const {url:image,error:imageError,open,close,loading}=useImagePreview()
const names={PENDING:'待客户反馈',CONFIRMED:'待开单员放行',REJECTED:'已退回改样',RELEASED:'已放行',SUPERSEDED:'已由新版本替代'}
const wait=computed(()=>busy.value || (loading.value?'正在读取样品原图。':''))
const canDecide=row=>sales && row.canDecide && row.status==='PENDING'
const canRelease=row=>opener && row.canRelease && row.status==='CONFIRMED'
async function load(keep=false) {
  if(wait.value) return
  busy.value='正在读取样品记录。'
  error.value=''
  if(!keep) notice.value=''
  close()
  try {
    const {data}=await api('/mes/samples',{query:{search:search.value.trim()}})
    if(!Array.isArray(data)) throw new Error('样品记录不完整，请重新查询。')
    const next={}
    for(const row of data) {
      const prior=drafts.value[row.id]
      next[row.id]={feedback:prior?.version===row.version ? prior.feedback : '',
        target:prior?.version===row.version ? prior.target : undefined,version:row.version,pending:journal(row.id).read()}
    }
    drafts.value=next
    rows.value=data
  } catch(e){ error.value=e.message;rows.value=[] }
  finally{ busy.value='' }
}
function preview(row,photo) {
  const path='/mes/samples/'+row.id+'/photos/'+photo.photoId
  if(photo.contentUrl!==path || !Number.isSafeInteger(row.id) || !Number.isSafeInteger(photo.photoId)) {
    error.value='照片与本次样品不符，请刷新后核对。'
    return
  }
  opened.value=row.id
  open(path,{originalOnly:true})
}
function issue(row,action) {
  if(wait.value) return wait.value
  const draft=drafts.value[row.id]
  if(draft.pending) return '上次结果待确认，请重试原操作。'
  if(!Number.isSafeInteger(row.version)) return '版本不明，请重新查询订单。'
  if(action==='release') return canRelease(row)?'':'请本单开单员核实客户确认后放行。'
  if(!canDecide(row)) return '请本单业务员登记客户反馈。'
  if(!draft.feedback.trim()) return '请填写本轮客户反馈。'
  if(action==='reject' && !row.targets?.some(t=>t.stageId===draft.target)) return '退回改样需选择对应工序。'
  return ''
}
async function submit(row,action) {
  if(wait.value || row.samplePauseReason || (action && issue(row,action)))return
  const log=journal(row.id), draft=drafts.value[row.id], path='/mes/samples/'+row.id+'/'
  let reload=false
  busy.value='正在提交本次样品处理，请勿重复操作。'
  error.value=notice.value=''
  try {
    if(action)log.prepare(path+(action==='release'?'release':'decision'),{expectedVersion:row.version,
      ...(action==='release'?{}:{approved:action==='approve',feedback:draft.feedback.trim()}),
      ...(action==='reject'?{targetStageId:draft.target}:{})})
    const record=log.read()
    if(!record || record.method || !(sales && record.url===path+'decision' || opener && record.url===path+'release'))
      throw new Error('本次记录与当前账号或样品不符，请核实。')
    const {data}=await log.send(api,({data})=>{
      if(data?.workorderId!==row.workorderId || data.operationId!==record.body.operationId || !Number.isSafeInteger(data.version))
        throw new Error('样品回执不完整，请核实原操作。')
    })
    notice.value='流水号 '+row.serialNo+' · '+(record.url.endsWith('release') ?
      (data.phase==='BULK'?'已放行大货，样品单独保留。':'已放行至后续样品工序。')
      :record.body.approved?'客户意见已登记，待开单员放行。':'已登记改样要求。')
    reload=true
  } catch(e){
    if(e.code===409){notice.value=e.message+' 请核对最新记录。';reload=true}
    else error.value=e.message
  } finally{draft.pending=log.read();busy.value=''}
  if(reload)await load(true)
}
onMounted(()=>load())
</script>

<template>
  <section class="sample-list">
    <header>
      <h1>样品确认</h1>
      <form @submit.prevent="load()">
        <input type="search" v-model="search" aria-label="查找样品" maxlength="80" placeholder="流水号或图号">
        <button :disabled="!!wait">查询</button>
      </form>
      <small v-if="wait" class="action-reason">{{wait}}</small>
    </header>
    <p v-if="notice" role="status">{{notice}}</p>
    <p v-if="error" role="alert">{{error}}</p>
    <p v-if="!wait && !error && !rows.length">暂无匹配的样品记录。</p>
    <article v-for="row in rows" :key="row.id">
      <h2>流水号 {{row.serialNo}} <span>{{names[row.status] || '待核对'}}</span></h2>
      <p>图号 {{row.designNo || '待补'}} · 第 {{row.revision}} 版 · 第 {{row.sampleRound}} 轮 · {{row.sampleQuantity}} 件</p>
      <strong>{{row.stageName}} · {{row.confirmation==='STAGED'?'分阶段确认':'最终统一确认'}}</strong>
      <small v-if="row.createdAt">{{formatMinute(row.createdAt)}} 送样</small>
      <div v-if="row.photos?.length" class="row">
        <button v-for="(photo,i) in row.photos" :key="photo.photoId" :disabled="!!wait" @click="preview(row,photo)">样品原图 {{i+1}}</button>
      </div>
      <template v-if="opened===row.id">
        <p v-if="imageError" role="alert">{{imageError}}</p>
        <img v-if="image" :src="image" alt="样品原图">
      </template>
      <p v-if="row.feedback">客户意见　<span>{{row.feedback}}</span> <small v-if="row.decidedAt">{{formatMinute(row.decidedAt)}}</small></p>
      <p v-if="row.releasedAt">{{formatMinute(row.releasedAt)}} 放行{{row.finalStage?'大货':'后续样品'}}</p>
      <small v-if="wait" class="action-reason">{{wait}}</small>
      <p v-if="row.samplePauseReason" class="action-reason">{{row.samplePauseReason}}</p>
      <template v-else-if="drafts[row.id].pending">
        <small class="action-reason">上次结果待确认，请重试原操作。</small>
        <button :disabled="!!wait" @click="submit(row)">重试原操作</button>
      </template>
      <template v-else-if="canDecide(row)">
        <label>客户反馈<textarea v-model="drafts[row.id].feedback" rows="2" maxlength="1000" :disabled="!!wait"></textarea></label>
        <label>退回工序<select aria-label="退回工序" v-model="drafts[row.id].target" :disabled="!!wait">
          <option :value="undefined">仅改样时选择</option>
          <option v-for="target in row.targets" :key="target.stageId" :value="target.stageId">{{target.name}}</option>
        </select></label>
        <small v-if="issue(row,'reject')" class="action-reason">{{issue(row,'reject')}}</small>
        <div class="row">
          <button :disabled="!!issue(row,'reject')" @click="submit(row,'reject')">退回改样</button>
          <button class="main" :disabled="!!issue(row,'approve')" @click="submit(row,'approve')">客户已确认</button>
        </div>
      </template>
      <template v-else-if="canRelease(row)">
        <p>{{row.finalStage?'最后一项样品已确认。放行后启动大货，样品不计入订购量。':'本次只继续后续样品工序，仍需核对后续确认。'}}</p>
        <small v-if="issue(row,'release')" class="action-reason">{{issue(row,'release')}}</small>
        <button class="main" :disabled="!!issue(row,'release')" @click="submit(row,'release')">{{row.finalStage?'放行大货':'继续后续样品'}}</button>
      </template>
      <p v-else-if="row.status==='PENDING' || row.status==='CONFIRMED'" class="action-reason">
        {{row.status==='PENDING'?'请本单业务员登记客户反馈。':'请本单开单员核对后放行。'}}
      </p>
    </article>
  </section>
</template>

<style scoped>
.sample-list { max-width:900px; margin:0 auto; padding:14px 8px 36px; color:#153d31; overflow-wrap:anywhere }
h1,h2,p { margin:0 }
h1 { font-size:22px }
h2 { font-size:17px }
h2 span { color:#14604a; font-size:15px }
form,header,.row,h2 { display:flex; gap:8px; flex-wrap:wrap; align-items:center; justify-content:space-between }
form { min-width:0; flex-wrap:nowrap }
header { padding-bottom:10px }
article { display:grid; gap:9px; padding:14px; margin-top:10px; border:1px solid #d1dfd7; border-top:3px solid #14604a; background:#fff; border-radius:7px }
label { display:grid; gap:6px; min-width:0 }
input,textarea,select,button { min-width:0; box-sizing:border-box; min-height:42px; font:inherit; color:inherit; border:1px solid #c2d6cd; padding:7px 10px; border-radius:6px; background:white }
button { font-weight:600; cursor:pointer; flex:none }
button.main { color:white; background:#145c48 }
button:disabled { cursor:default; opacity:.55 }
img { max-width:100%; max-height:50vh; object-fit:contain }
[role=alert] { color:#a02f20 }
</style>
