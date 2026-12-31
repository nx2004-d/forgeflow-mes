<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { api } from '../api'
import { uuidV4 } from '../uuid'
import OperationsCost from './OperationsCost.vue'
import { calendarIssue,factoryDay,kitLabel,planningIssue } from '../production-operations'

const props=defineProps({order:Object,tab:String,compact:Boolean})
const emit=defineEmits(['changed','kitting'])
const day=ref(factoryDay()),calendar=ref({}),mode=ref(props.order?'plan':'resource')
const error=ref(''),message=ref(''),busy=ref(false),retry=ref(null),cancel=ref(null),reason=ref('')
const machine=reactive({code:'',name:'',owner:'',capacity:'',userId:''})
const operator=ref(false),lastDay=ref(day.value)
const plan=reactive({resourceId:'',personId:'',stageId:'',quantity:'',minutes:'',note:''})
const version=reactive({index:'',batchScope:'',note:''})
const fileKey=f=>[f.kind,f.fileId,f.sha256].join('/')
const file=computed(()=>props.order?.files.find(f=>fileKey(f)===version.index))
const previous=computed(()=>props.order?.versions.find(v=>v.kind===file.value?.kind&&v.batchScope===version.batchScope))
const stages=computed(()=>props.order?.forecast?.stages.filter(s=>!s.dispatch&&['BLOCKED','WAIT_RECEIVE','IN_PROGRESS'].includes(s.status))||[])
const stage=computed(()=>stages.value.find(s=>s.stageId===plan.stageId))
const device=computed(()=>calendar.value.resources?.find(d=>d.id===plan.resourceId))
const people=computed(()=>calendar.value.resources?.filter(d=>d.kind==='PERSON')||[])
const person=computed(()=>people.value.find(d=>d.id===plan.personId))
const modes=computed(()=>props.compact?[['plan','主管排产']]:[['plan','工序排产'],['resource','资源登记'],['calendar','班次与节假日'],['maintenance','维护占时']])
const issue=computed(()=>{
  if(!day.value||day.value<factoryDay())return '请选择今天起的生产日期。'
  if(mode.value==='plan' && plan.personId && !person.value)return '人员已不可用，请重新选择在岗人员。'
  const reason=mode.value==='calendar'?calendarIssue(device.value,day.value,lastDay.value,plan.minutes)
    :planningIssue(props.order,stage.value,device.value,plan.minutes,plan.quantity,mode.value==='maintenance',person.value)
  return reason||(!plan.note?'请填写本次调整依据、负责人或影响。':'')
})
const readOnly=computed(()=>['CANCELED','HISTORICAL_UNACTIVATED'].includes(props.order?.status))
let loadNumber=0
async function load(){
  const n=++loadNumber
  calendar.value={}
  if(!day.value)return
  try{
    const path=props.compact?'/mes/operations/orders/'+props.order.id+'/availability':'/mes/operations/calendar'
    const {data}=await api(path,{query:{day:day.value}})
    if(n===loadNumber)calendar.value=data
  }catch(e){if(n===loadNumber)error.value=e.message}
}
onMounted(()=>{if(props.tab==='设备排产')load()})
watch(day,value=>{if(lastDay.value<value)lastDay.value=value})
watch(mode,()=>{plan.minutes=plan.note=plan.personId=''})
watch(()=>plan.resourceId,()=>{plan.personId=''})
async function save(body){
  if(busy.value)return
  busy.value=true;error.value='';message.value=''
  const payload=retry.value||{operationId:uuidV4(),...body}
  if(!retry.value&&['plan','voidPlan','calendar'].includes(body.action)){
    payload.confirmed=true
    if(body.orderId)Object.assign(payload,{expectedVersion:props.order.version,revision:props.order.revision??0})
  }
  try{
    await api('/mes/operations/record',{method:'POST',body:payload})
    retry.value=null;message.value='记录已保存';cancel.value=null;reason.value=''
    plan.minutes=plan.quantity=plan.note=version.note=version.batchScope=''
    if(payload.action==='resource'){
      machine.code=machine.name=machine.owner=machine.capacity=machine.userId=''
      mode.value=props.order?'plan':'maintenance'
    }
    if(props.tab==='设备排产')await load()
    emit('changed')
  }catch(e){
    error.value=e.message
    retry.value=(e.uncertain||!e.code||e.code>=500)?payload:null
  }finally{busy.value=false}
}
function schedule(){
  if(issue.value)return
  const body={action:mode.value,day:day.value,resourceId:plan.resourceId,minutes:plan.minutes,note:plan.note}
  if(mode.value==='plan')Object.assign(body,{orderId:props.order.id,stageId:plan.stageId,attempt:stage.value.attempt,quantity:plan.quantity,personId:plan.personId||null})
  if(mode.value==='calendar')Object.assign(body,{lastDay:lastDay.value,previousId:device.value.calendarVersion})
  save(body)
}
function revoke(action,id,orderId){cancel.value={action,id,orderId};reason.value=''}
function current(v){
  if(props.order.versions.find(r=>r.kind===v.kind&&r.batchScope===v.batchScope).id!==v.id)return '历史确认'
  return props.order.files.some(f=>v.kind===f.kind&&v.fileId===f.fileId&&v.sha256===f.sha256)?'本范围最新确认':'原文件已变更，请复核'
}
</script>
<template>
<OperationsCost v-if="tab==='成本核算'" :key="order.id" :order="order" @changed="emit('changed')" @kitting="emit('kitting')"/>
<div v-else class="ledger">
  <p v-if="error" role="alert" class="risk">{{error}}</p><p v-if="message" role="status">{{message}}</p>
  <small v-if="busy || retry" class="action-reason" role="status">{{ busy ? "正在保存，请稍候。" : "上次提交结果待核对，请先重试原操作。" }}</small>
  <button v-if="retry" :disabled="busy" @click="save(retry)">提交结果待核对，重试原操作</button>
  <fieldset :disabled="busy||!!retry">
    <form v-if="cancel" class="ops-line" @submit.prevent="save({...cancel,note:reason})">
      <input aria-label="作废原因" placeholder="作废原因，原记录保留" v-model.trim="reason" maxlength="255" required/>
      <button class="primary">确认作废 #{{cancel.id}}</button><button type="button" @click="cancel=null">返回</button>
    </form>
    <template v-else-if="tab==='设备排产'">
      <div class="ops-line">
        <label>生产日期<input aria-label="生产日期" v-model="day" type="date" @change="load"/></label>
        <button v-for="[key,label] in modes" :key="key" :aria-pressed="mode===key" @click="mode=key">{{label}}</button>
      </div>
      <form v-if="mode==='resource'" class="ops-form" @submit.prevent="save({action:'resource',...machine,userId:operator?machine.userId:null})">
        <label>资源类别<select v-model="operator"><option :value="false">设备</option><option :value="true">在岗人员</option></select></label>
        <label>资源编号<input required v-model.trim="machine.code" maxlength="48" list="equipment"/></label>
        <datalist id="equipment"><option v-for="d in calendar.legacy" :key="d.code" :value="d.code">{{d.name}}</option></datalist>
        <label v-if="operator">系统员工 ID<input required v-model="machine.userId" type="number" min="1"/></label>
        <label v-else>设备名称<input required v-model.trim="machine.name" maxlength="100"/></label>
        <label>每日可用分钟<input required v-model="machine.capacity" type="number" min="1" max="1440"/></label>
        <label v-if="!operator">责任人<input required v-model.trim="machine.owner" maxlength="60"/></label>
        <button class="primary">确认登记{{operator?'人员':'设备'}}</button>
      </form>
      <form v-else class="ops-form" @submit.prevent="schedule">
        <label>设备或人员<select required v-model="plan.resourceId"><option value="">选择资源</option>
          <option v-for="d in calendar.resources" :value="d.id" :key="d.id">{{d.kind==='PERSON'?'人员':'设备'}} {{d.code}} · {{d.name}} · 余 {{d.capacity-d.used}} 分钟</option></select></label>
        <template v-if="mode==='plan'">
          <label>工序<select v-model="plan.stageId" required><option value="">选择工序</option>
            <option v-for="s in stages" :key="s.stageId" :value="s.stageId">{{s.name}} · 待加工 {{s.remaining??'待核'}} · {{s.scheduledFromToday==null?'本轮已排':'今日起已排'}} {{s.scheduledFromToday??s.planned??'待核'}} 件</option></select></label>
          <label v-if="device?.kind==='MACHINE'">同班人员<select v-model="plan.personId"><option value="">仅设备</option>
            <option v-for="p in people" :key="p.id" :value="p.id">{{p.name}} · 余 {{p.capacity-p.used}} 分钟</option></select></label>
          <label>计划件数<input required v-model="plan.quantity" type="number" min="1"/></label>
        </template>
        <label v-if="mode==='calendar'">至（含当日）<input required v-model="lastDay" type="date" :min="day"/></label>
        <label>{{mode==='calendar'?'每日可用分钟，停工填 0':'占用分钟'}}<input required v-model="plan.minutes" type="number" :min="mode==='calendar'?0:1" max="1440"/></label>
        <label class="wide">{{mode==='plan'?'排产依据与插单影响':mode==='calendar'?'班次、节假日或调整依据':'维护内容及负责人'}}<input required v-model.trim="plan.note" maxlength="255"/></label>
        <p v-if="issue" class="risk wide action-reason">{{issue}}</p>
        <p v-else-if="mode==='plan'&&order?.items!==undefined&&kitLabel(order)!=='清单已齐'" class="risk wide">{{kitLabel(order)}}，请记录缺项及影响。计划不会触发生产放行。</p>
        <button class="primary" :disabled="!!issue">{{mode==='plan'?'主管确认排产':mode==='calendar'?'确认更新日历':'确认维护'}}</button>
      </form>
      <p v-if="device">{{device.name}} · 当日已占 {{device.used}} / {{device.capacity}} 分钟 · {{device.dayId?'班次已确认':'班次待核，请管理员登记日历后再预测'}}</p>
      <h3 v-if="!compact">当日安排</h3>
      <p v-if="!compact&&!calendar.bookings?.length">暂无安排</p>
      <article v-for="b in calendar.bookings" :key="b.id">
        <b>#{{b.id}} {{b.code}} · {{b.orderId?(b.serialNo||b.orderId)+' / '+b.stageName+' / '+b.quantity+' 件':'维护'}} · {{b.minutes}} 分钟</b>
        <span>{{b.note}}</span>
        <small v-if="b.voidAt">作废 · {{b.voidReason}}</small>
        <button v-else-if="!b.orderId" @click="revoke('voidPlan',b.id,null)">撤销维护</button>
        <small v-else-if="b.orderId!==order?.id">调整前请打开对应工单核对版本。</small>
      </article>
      <h3 v-if="order">本单各日计划</h3>
      <article v-for="b in order?.plans" :key="b.id">
        <span>#{{b.id}} {{b.workDay}} · {{b.code}} {{b.personCode?' + '+b.personCode:''}} · {{order.forecast?.stages.find(s=>s.stageId===b.stageId)?.name||'历史工序'}} 第 {{b.attempt}} 轮 · {{b.quantity}} 件 · {{b.minutes}} 分钟</span>
        <small v-if="!b.applicable" class="risk">历史轮次或版本，占用待核。</small>
        <button type="button" @click="revoke('voidPlan',b.id,order.id)">撤销排产</button>
      </article>
    </template>
    <template v-else>
      <p>按工单和批次范围确认现有原件。确认记录不改变原图、在制工序或历史批次。</p>
      <p>工序范围 · {{order.stages.map(s=>s.name).join(' → ')||'待核对'}}</p>
      <p>历次原包装送检批次 · {{order.packs.map(b=>b.batch).join('、')||'无记录'}}</p>
      <p v-if="!order.files.length" class="risk">尚无有效图稿或本轮模具照片，请先在订单或刻模工序上传。</p>
      <form v-else-if="!readOnly" class="ops-form" @submit.prevent="file&&save({action:'version',orderId:order.id,kind:file.kind,fileId:file.fileId,previousId:previous?.id||0,batchScope:version.batchScope,note:version.note})">
        <label class="wide">原件版本<select v-model="version.index" required><option value="">请选择</option>
          <option v-for="f in order.files" :key="fileKey(f)" :value="fileKey(f)">{{f.kind==='ART'?'图稿':'模具'}} #{{f.fileId}} · {{f.name}} · {{f.uploaded}}</option></select></label>
        <label>适用范围<input v-model.trim="version.batchScope" maxlength="100" placeholder="批次号或全单" required/></label>
        <label>确认依据与已通知岗位<input v-model.trim="version.note" maxlength="255" required/></label>
        <p v-if="previous" class="wide risk">此范围已有确认 #{{previous.id}}，本次将保留旧记录并新增确认。</p>
        <small v-if="!file" class="risk action-reason">请先选择当前有效的原件。</small>
        <button :disabled="!file" class="primary">确认适用版本</button>
      </form>
      <article v-for="v in order.versions" :key="v.id">
        <b>{{current(v)}} · {{v.kind==='ART'?'图稿':'模具'}} #{{v.fileId}}</b>
        <span>范围 {{v.batchScope}} · {{v.note}}</span><small>确认 #{{v.id}} · {{v.createdAt}} · 操作人 {{v.actor}}</small>
      </article>
    </template>
  </fieldset>
</div>
</template>
