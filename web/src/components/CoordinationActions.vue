<script setup>
import { computed, reactive, ref } from 'vue'
import { actionNames, permitted, submissionError, compareTasks, sideNames } from '../coordination'

const props = defineProps({
  item: { type:Object, required:true },
  create: Boolean, requestedStage:String, requestedType:String, disabledReason:String,
  error:String
})
const emit = defineEmits(['post','editing'])
const comparison = computed(() => compareTasks(props.item))
const pending = computed(() => comparison.value?.rows.filter(t => t.status!=='SUBMITTED' && t.qty==null) || [])
const unavailable = computed(() => pending.value.filter(t => t.unavailable))
const actions = computed(() => {
  if (props.create) return ['create']
  const list = ['accept','count','take','intervene','assign','done','progress','reassign','escalate']
    .filter(action => permitted(props.item, action))
  if (unavailable.value.length && list.includes('reassign')) return ['reassign',...list.filter(a=>a!=='reassign')]
  if (comparison.value?.matched && list.includes('done')) return ['done',...list.filter(a=>a!=='done')]
  return list.filter(a=>a!=='done'||!comparison.value||comparison.value.matched)
})
const chosen = ref('')
const notes = new Map()
const action = computed(() => actions.value.includes(chosen.value) ? chosen.value : actions.value[0])
const immediate = computed(() => ['take','accept'].includes(action.value))
const stages = computed(() => props.item.targets || [])
const validStage = stages.value.find(s => String(s.stageId) === props.requestedStage)
const fields = reactive({
  stageId: validStage?.stageId ?? (!props.requestedStage && stages.value.length===1 ? stages.value[0].stageId : ''),
  supervisorId:'', type:props.requestedType==='CHECK'?'CHECK':'FOLLOW',
  senderId:'',receiverId:'',qty:'',note:'',userId:'',
  side:unavailable.value.length===2 ? 'RECEIVE' : unavailable.value[0]?.side || (pending.value.length===1 ? pending.value[0].side : '')
})
const replacements = computed(() => fields.side==='SEND' ? props.item.senders : fields.side==='RECEIVE' ? props.item.receivers : [])
const stage = computed(() => stages.value.find(s => s.stageId===fields.stageId))
const supervisors = computed(() => stage.value?.supervisors || [])
const eligible = user => fields.type!=='CHECK' || user.canCheck===true
const available = computed(() => {
  if (props.create && !stages.value.length) return '此工单暂无可催办的工序，请核对生产进度。'
  if (props.create && stage.value && !supervisors.value.length) return '当前工序无可选主管，请核对岗位绑定和人员状态。'
  if (props.create && stage.value && !supervisors.value.some(eligible)) return '当前工序缺少可独立核对的收发人员，请先核对人员配置。'
  if (action.value==='assign' && !props.item.senders?.some(s => props.item.receivers?.some(r => String(s.userId)!==String(r.userId)))) {
    return '找不到两位不同的收发人员。请核对员工岗位，或上报管理员协调。'
  }
  if (action.value==='reassign' && fields.side && !replacements.value?.length) {
    return `暂无其他可办理的${sideNames[fields.side]}人员。请核对岗位和账号权限，或上报管理员协调。`
  }
  return ''
})
const warning = computed(() => available.value || submissionError(action.value,fields,comparison.value))
const noteLabels = {
  create:'催办要求', assign:'核对要求', reassign:'改派原因', count:'核对说明', progress:'当前进展和下一步安排',
  done:'核实结果和后续安排', escalate:'上报原因和需要的协助', intervene:'介入原因和协调安排'
}
function title(key) {
  if (key==='assign' && props.item.round>0) return '重新派发复点'
  return actionNames[key]
}
function changeAction(key) {
  if (action.value===key) return
  notes.set(action.value,fields.note)
  fields.note=notes.get(key)||''
  chosen.value=key
  emit('editing',true)
}
function submit() {
  if (props.disabledReason || !action.value || warning.value) return
  const {stageId,supervisorId,type,senderId,receiverId,qty,note}=fields
  const body = props.create ? { orderId:props.item.orderId,stageId,supervisorId,type } : { version:props.item.version }
  if (!immediate.value) body.note=note.trim()
  if (action.value==='assign') Object.assign(body,{senderId,receiverId})
  if (action.value==='reassign') Object.assign(body,{side:fields.side,userId:fields.userId})
  if (action.value==='count') body.qty=Number(qty)
  emit('post',action.value,body)
}
</script>

<template>
<form v-if="action" class="co-actions" @input="emit('editing',true)" @change="emit('editing',true)" @submit.prevent="submit">
  <fieldset :disabled="!!disabledReason">
    <div v-if="actions.length>1" class="co-choices" aria-label="办理方式">
      <button v-for="key in actions" :key="key" :aria-pressed="key===action" type="button"
        @click="changeAction(key)">{{ title(key) }}</button>
    </div>
    <template v-if="create">
      <label>催办类型
        <select v-model="fields.type" @change="fields.supervisorId=''">
          <option value="FOLLOW">进度跟进</option><option value="CHECK">交接核对</option>
        </select>
      </label>
      <small>{{fields.type==='CHECK' ? '主管需派给不同的收发人员。双方独立提交且数量一致后，主管才能提交核实结果。':'由主管跟进和反馈，不派发双方核对任务。'}}</small>
      <label>工序
        <select v-model="fields.stageId" @change="fields.supervisorId=''">
          <option value="" disabled>选择要跟进的工序</option>
          <option v-for="s in stages" :key="s.stageId" :value="s.stageId">{{ s.department }}</option>
        </select>
      </label>
      <label>指定主管
        <select v-model="fields.supervisorId" :disabled="!stage">
          <option value="" disabled>{{ stage?'请选择主管':'请先选择工序' }}</option>
          <option v-for="p in supervisors" :key="p.userId" :disabled="!eligible(p)" :value="p.userId">
            {{p.name}} · {{p.department}} · {{p.userId}}{{eligible(p)?'':'（收发岗位不足）'}}
          </option>
        </select>
      </label>
    </template>
    <template v-else-if="action==='assign'">
      <label>发货人
        <select v-model="fields.senderId">
          <option value="" disabled>选择发货人</option>
          <option v-for="p in item.senders" :key="p.userId" :value="p.userId">
            {{p.name}} · {{p.department}} · {{p.userId}}
          </option>
        </select>
      </label>
      <label>收货人
        <select v-model="fields.receiverId">
          <option value="" disabled>选择收货人</option>
          <option v-for="p in item.receivers" :key="p.userId" :value="p.userId" :disabled="p.userId===fields.senderId">
            {{p.name}} · {{p.department}} · {{p.userId}}{{p.userId===fields.senderId?'（已选为发货人）':''}}
          </option>
        </select>
      </label>
      <small>收发双方各收到一条待办。请勿在要求中透露另一方的实点数量。</small>
    </template>
    <template v-else-if="action==='reassign'">
      <label>改派哪一方
        <select v-model="fields.side" @change="fields.userId=''">
          <option value="" disabled>选择未提交的一方</option>
          <option v-for="task in pending" :key="task.side" :value="task.side">
            {{sideNames[task.side]}} · {{task.name}}{{task.unavailable?'（无法办理）':''}}
          </option>
        </select>
      </label>
      <label>新的核对人员
        <select v-model="fields.userId" :disabled="!fields.side || !replacements?.length">
          <option value="" disabled>{{fields.side?'选择接替人员':'请先选择改派哪一方'}}</option>
          <option v-for="p in replacements" :key="p.userId" :value="p.userId">
            {{p.name}} · {{p.department}} · {{p.userId}}
          </option>
        </select>
      </label>
      <small>每次只换一方，新人需重新接收。本轮核对要求和另一方的回执保留，改派原因记入督办记录。</small>
    </template>
    <template v-else-if="action==='count'">
      <label>实际{{ item.role==='SEND'?'发出':'收到' }}数量（件）
        <input v-model="fields.qty" inputmode="numeric" autocomplete="off" maxlength="12" placeholder="填写实点数量">
      </label>
      <small>本轮只能提交一次。如需更正，请联系主管安排复点。</small>
    </template>
    <p v-if="immediate">{{ action==='take'?'接手后请跟进此单，管理员可以查看进展。':'接收后请清点实物并提交本人的数量和说明。' }}</p>
    <label v-else :key="action">{{noteLabels[action]}}（必填）
      <textarea v-model="fields.note" maxlength="500" rows="3" :placeholder="'请填写'+noteLabels[action]"></textarea>
    </label>
    <small v-if="!create && !immediate">仅记录督办和核对，不会修改原单的签收数量、质检结果或工序。</small>
    <p v-if="disabledReason || warning" class="co-warning action-reason">{{ disabledReason || warning }}</p>
    <p v-if="error" class="co-warning" role="alert">{{ error }}</p>
    <button type="submit" class="co-primary" :disabled="!!warning">{{ title(action) }}</button>
  </fieldset>
</form>
</template>
