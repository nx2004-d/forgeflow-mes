<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { api } from '../api'
import { useSession } from '../session'
import { budgetTypes, costDraft, costIssue, costJournal, costTypes, money } from '../production-operations'

const props=defineProps({order:{type:Object,required:true}})
const emit=defineEmits(['changed','kitting'])
const session=useSession()
const report=computed(()=>props.order.costVariance)
const totals=computed(()=>report.value?.totals)
const ready=computed(()=>totals.value && report.value.scopeVersion && Array.isArray(report.value.history) &&
  Array.isArray(props.order.costs) && report.value.rows?.length===7 &&
  Object.keys(budgetTypes).every(key=>report.value.rows.some(row=>row.kind===key)))
const admin=computed(()=>Number(session.user?.userId)===1)
const readOnly=computed(()=>['CANCELED','HISTORICAL_UNACTIVATED'].includes(props.order.status)||props.order.flowStatus==='CANCELED')
const journal=costJournal(sessionStorage,session.user?.userId,props.order.id)
const pending=ref(journal.read()),reviewed=ref(false),refreshed=ref(false),retry=ref(null)
const draft=ref(null),source=ref(null),editor=ref(null),notice=ref(null)
const error=ref(''),message=ref(''),busy=ref(false),refreshNeeded=ref(false)
const budget=computed(()=>draft.value?.action==='costBudget')
const withdrawal=computed(()=>budget.value&&Object.values(draft.value.amounts).every(n=>n===''))
const confirmWithdrawal=ref(false)
const issue=computed(()=>{
  if(!draft.value)return ''
  if(busy.value)return '正在保存，请稍候。'
  if(withdrawal.value&&!confirmWithdrawal.value)return '预估全部留空将撤回整版，请先确认。'
  return costIssue(draft.value,props.order)||(pending.value&&!journal.matches(draft.value)
    ?'与待核操作不一致，请按原内容填写，或取消后核对历史记录。':'')
})
const canEdit=computed(()=>!readOnly.value&&!draft.value&&!busy.value&&!retry.value&&!refreshNeeded.value)
const display=n=>n==null||n===''?'未登记':money(n)
const difference=n=>n==null?'待核对':(n>0?'+':'')+money(n)
const chargeName=kind=>costTypes[kind]||'待归类'
const submitLabel=computed(()=>{
  if(pending.value)return '按原内容重试'
  if(budget.value)return withdrawal.value?'撤回本单预估':'提交七项预估'
  if(draft.value.action==='voidCost')return '确认冲销'
  return source.value?'确认更正':'登记费用'
})
let active=true
onBeforeUnmount(()=>{active=false})

watch(withdrawal,()=>{confirmWithdrawal.value=false})
watch(()=>props.order,(order,previous)=>{
  refreshNeeded.value=reviewed.value=false
  if(!admin.value)return
  const matched=journal.reconcile(order)
  pending.value=journal.read()
  refreshed.value=!!pending.value&&previous?.id===order.id&&!busy.value
  if(matched){
    retry.value=draft.value=null
    error.value=''
    message.value='已按操作号核对，本次记录已保存。'
  }else if(pending.value)message.value=''
},{immediate:true})
onMounted(()=>{
  // The parent may have retained the detail while the user was checking materials.
  if(admin.value&&pending.value){
    refreshNeeded.value=true
    emit('changed')
  }
})

async function edit(action,entry){
  if(!canEdit.value||!admin.value)return
  source.value=entry
  confirmWithdrawal.value=false
  draft.value=costDraft(props.order,action,entry)
  error.value=message.value=''
  await nextTick()
  editor.value?.scrollIntoView({block:'center'})
}
function clearPending(){
  if(!admin.value||!refreshed.value||!reviewed.value||busy.value||!pending.value)return
  if(journal.read()?.body?.operationId!==pending.value.body?.operationId){
    error.value='待核操作已变化，请刷新核对本单台账。'
    return
  }
  journal.clear()
  pending.value=retry.value=draft.value=null
  reviewed.value=refreshed.value=false
  error.value=''
  message.value='已解除本地待核标记，原提交没有撤回。'
}
async function save(){
  if(!admin.value||readOnly.value||busy.value||refreshNeeded.value||(!retry.value&&(!draft.value||issue.value)))return
  const body=retry.value||draft.value
  if(pending.value&&!journal.matches(body)){
    error.value='待核操作已变化，请刷新核对本单台账。'
    return
  }
  busy.value=true
  reviewed.value=refreshed.value=false
  error.value=message.value=''
  try{
    await journal.send(api,body)
    if(!active)return
    retry.value=draft.value=null
    refreshNeeded.value=true
    message.value='已提交，正在按操作号核对台账。'
    emit('changed')
  }catch(e){
    error.value=e.message
    retry.value=journal.matches(body)?body:null
    if(e.code===409||e.code===403){
      draft.value=null
      refreshNeeded.value=true
    }
  }finally{
    pending.value=journal.read()
    busy.value=false
    await nextTick()
    if(active)notice.value?.scrollIntoView({block:'nearest'})
  }
}
</script>

<template>
<section class="ledger costs" aria-label="成本核算">
  <p v-if="!admin" class="risk">仅管理员可核对费用，请联系管理员。</p>
  <p v-else-if="!ready" class="risk">本单成本明细不完整，请刷新工单，仍无明细时联系管理员。</p>
  <template v-else>
    <div class="ops-line"><h3>成本差异（元）</h3><small>实际减预估，正数表示超支</small></div>
    <div class="figures totals" aria-label="本单成本汇总">
      <span><small>{{totals.budget==null?'已知预估小计':'预估总额'}}</small><b>{{display(totals.budget??totals.knownBudget)}}</b></span>
      <span><small>{{totals.actual==null?'已知实际小计':'实际总额'}}</small><b>{{display(totals.actual??totals.knownActual)}}</b></span>
      <span><small>总差异</small><b :class="{risk:totals.variance>0}">{{difference(totals.variance)}}</b></span>
    </div>
    <p v-if="totals.variance==null" class="risk">费用未齐，暂不算总差异。请逐项核对。</p>
    <small>{{report.scope}}</small>
    <p v-for="warning in report.warnings" :key="warning" class="risk">{{warning}}</p>
    <div ref="notice" class="messages">
      <p v-if="message" role="status">{{message}}</p>
      <p v-if="error" role="alert" class="risk">{{error}}</p>
      <small v-if="refreshNeeded" class="risk action-reason">请用页首“刷新”读取最新记录，再继续操作。</small>
      <p v-if="readOnly" class="risk">工单未启用或已取消，费用仅供查阅。</p>
      <template v-else-if="pending">
        <p class="risk">{{order.serialNo||order.orderNo}} 上次提交结果待核对，请勿重复登记。</p>
        <template v-if="retry">
          <button type="button" class="primary" :disabled="busy" @click="save">重试原操作</button>
          <small v-if="busy" class="risk action-reason">正在用原操作号重试，请稍候。</small>
        </template>
        <p v-else-if="!draft&&!refreshNeeded">未找到回执，按原内容重填可用原操作号重试。</p>
        <p>操作号只保留在本标签页，关闭标签页后须先人工查账。</p>
        <details v-if="retry||!draft"><summary>核对历史后解除待核标记</summary>
          <p>仅解除本地标记，原提交不会撤回。再次登记会使用新操作号。</p>
          <label class="check"><input type="checkbox" v-model="reviewed" :disabled="busy||!refreshed"/>已核对预估历史和费用台账，确认无需重试</label>
          <button type="button" :disabled="busy||!refreshed||!reviewed" @click="clearPending">解除待核标记</button>
          <small v-if="busy||!refreshed||!reviewed" class="risk action-reason">{{busy?'正在提交，请稍候。':!refreshed?'请先用页首“刷新”读取本单最新台账。':'核实原操作结果后勾选确认。'}}</small>
        </details>
      </template>
    </div>
    <div v-if="canEdit" class="ops-line">
      <button class="primary" @click="edit('costBudget')">{{report.budgetVersion?'调整':'填写'}}七项预估</button>
      <button @click="edit('cost')">登记实际费用</button>
    </div>
    <form v-if="draft&&!retry&&!readOnly" class="ops-form" ref="editor" @submit.prevent="save" autocomplete="off">
      <template v-if="budget">
        <h3 class="wide">整单预估（元） · {{order.serialNo||order.orderNo}}</h3>
        <p class="wide">七项一起提交，保留历史版本。留空表示未登记，确认没有费用填 0。</p>
        <p v-if="report.history[0]?.stale" class="risk wide">上版核算范围已变，请核对后重新填写。</p>
        <label v-for="(name,key) in budgetTypes" :key="key" :class="{wide:draft.amounts[key].length>10}">{{name}}预估
          <input v-model.trim="draft.amounts[key]" inputmode="decimal" placeholder="未登记" :readonly="busy"/>
        </label>
        <label class="wide">预估或调整依据<input v-model.trim="draft.note" maxlength="255" :readonly="busy"/></label>
        <label v-if="withdrawal" class="wide check"><input type="checkbox" v-model="confirmWithdrawal"/>确认撤回整版预估</label>
      </template>
      <template v-else>
        <p v-if="source" class="wide">原记录 #{{source.id}} · {{chargeName(source.kind)}} {{money(source.amount)}} 元 · {{source.note}}</p>
        <label v-if="draft.action==='voidCost'" class="wide">冲销原因<input v-model.trim="draft.note" maxlength="255" :readonly="busy"/></label>
        <template v-else>
          <p class="wide" v-if="source">提交后原记录同时冲销，新旧记录均保留。</p>
          <p class="wide">材料取自齐套实付。其他费用按实际用量乘单价，逐笔四舍五入到分。</p>
          <label>费用类别<select v-model="draft.kind" :disabled="busy" :aria-describedby="busy?'cost-type-saving':undefined">
            <option v-for="(name,key) in costTypes" :value="key" :key="key">{{name}}</option>
          </select>
            <small v-if="busy" id="cost-type-saving" class="action-reason">费用正在保存，核对回执后才能更改类别。</small>
          </label>
          <label :class="{wide:draft.units.length>10}">实际用量<input v-model.trim="draft.units" inputmode="decimal" placeholder="工时或数量" :readonly="busy"/></label>
          <label :class="{wide:draft.unitPrice.length>10}">实际单价（元）<input v-model.trim="draft.unitPrice" inputmode="decimal" :readonly="busy"/></label>
          <label class="wide">{{source?'更正原因、':''}}单位及凭证<input v-model.trim="draft.note" maxlength="255" :readonly="busy"/></label>
        </template>
      </template>
      <div class="wide">
        <small v-if="issue" class="risk action-reason">{{issue}}</small>
        <div class="ops-line">
          <button class="primary" :disabled="!!issue">{{submitLabel}}</button>
          <button type="button" :disabled="busy" @click="draft=null">取消</button>
        </div>
      </div>
    </form>

    <section class="breakdown" aria-label="逐项差异">
      <div class="line titles" aria-hidden="true"><b>费用来源</b><span>预估</span><span>实际</span><span>差异</span></div>
      <section v-for="row in report.rows" :key="row.kind" :aria-label="budgetTypes[row.kind]" class="line">
        <div><b>{{budgetTypes[row.kind]}}</b> <small>{{row.kind==='MATERIAL'?'齐套实付':'费用台账'}}</small></div>
        <span><small>预估</small>{{display(row.budget)}}</span>
        <span><small>实际</small>{{row.actual==null&&row.knownActual!=null?'待核对':display(row.actual)}}</span>
        <span :class="{risk:row.variance>0}"><small>差异</small>{{difference(row.variance)}}</span>
        <small v-if="row.actual==null&&row.knownActual!=null" class="wide">已知实际小计 {{money(row.knownActual)}} 元</small>
        <small v-if="row.missing?.length" class="risk wide">{{row.missing.join(' · ')}}</small>
      </section>
    </section>
    <div class="ops-line"><button type="button" v-if="!draft" @click="emit('kitting')">核对材料齐套</button>
      <small>材料实付在齐套清单逐项核对。</small></div>
    <details class="versions">
      <summary>预估历史 · {{report.history.length}} 版</summary>
      <p v-if="!report.history.length">尚未登记预估</p>
      <article v-for="v in report.history" :key="v.version">
        <b>第 {{v.version}} 版</b>
        <small v-if="Object.values(v.amounts).every(n=>n==null||n==='')">本版撤回预估</small>
        <small>{{v.createdAt}} · 操作人 {{v.actor}}</small>
        <small class="risk" v-if="v.stale">历史核算范围</small>
        <p class="full">{{v.note}}</p>
        <span v-for="(name,key) in budgetTypes" :key="key">{{name}} {{display(v.amounts[key])}}</span>
      </article>
    </details>
    <section aria-label="实际费用台账">
      <h3>实际费用台账</h3>
      <p v-if="!order.costs.length">尚未登记材料以外的费用。</p>
      <article v-for="c in order.costs" :key="c.id">
        <b>#{{c.id}} {{chargeName(c.kind)}} · {{money(c.amount)}} 元</b>
        <small>{{c.createdAt}} · 操作人 {{c.actor}}</small>
        <p class="full">{{c.units}} × {{c.unitPrice}} · {{c.note}}</p>
        <small v-if="c.stale&&!c.voidAt" class="risk">历史核算范围，请核对</small>
        <small v-if="c.replacesId">更正自 #{{c.replacesId}}</small>
        <small v-if="c.voidAt" class="full">已冲销{{c.replacedById?'，更正为 #'+c.replacedById:''}} · {{c.voidAt}} · 操作人 {{c.voidBy??'待核对'}} · {{c.voidReason}}</small>
        <div v-else-if="canEdit" class="ops-line">
          <button @click="edit('cost',c)">更正 #{{c.id}}</button>
          <button @click="edit('voidCost',c)">冲销 #{{c.id}}</button>
        </div>
      </article>
    </section>
  </template>
</section>
</template>

<style scoped>
.costs{display:grid;gap:10px;container-type:inline-size}
.costs .totals{background:#eff7f3;padding:10px;border-radius:6px;font-size:16px}
.figures,.line{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:4px 8px}
.figures span,.line>span{text-align:right;display:grid;align-content:start}
.line{grid-template-columns:minmax(9em,1.35fr) repeat(3,minmax(0,1fr));align-items:baseline;border-bottom:1px solid #deebe6;padding:8px 0}
.line>span small{display:none}
.wide{grid-column:1/-1}
.full{flex-basis:100%}
.messages:empty{display:none}
.messages,.costs details[open]{display:grid;gap:6px}
.messages button{justify-self:start}
.costs summary{cursor:pointer;font-weight:600;padding:10px 0}
.costs .check{display:flex;align-items:center;gap:8px}
.costs .check input{margin:0;min-height:22px}
.costs .action-reason{display:block;margin:4px 0}
.costs form,.messages{scroll-margin:75px 0}
@container (max-width:520px){
  .line{grid-template-columns:repeat(3,minmax(0,1fr))}
  .titles{display:none}
  .line>div{grid-column:1/-1}
  .line>span small{display:block}
  .costs .totals{font-size:15px}
  .costs form.ops-form{grid-template-columns:repeat(2,minmax(0,1fr))}
  .costs button,.costs input,.costs select,.costs summary{min-height:44px}
}
</style>
