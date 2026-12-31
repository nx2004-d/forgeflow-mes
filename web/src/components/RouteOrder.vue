<script setup>
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import RouteEditor from './RouteEditor.vue'
import { codeOf, coreNames, crafts, materials, quantityIssue, returnTargets } from '../route-model'
import { useSession } from '../session'
import { label } from '../api'
import { formatMinute } from '../format-minute'

const props = defineProps({ order:Object, config:Object })
const emit = defineEmits(['submit'])
const router = useRouter(), session = useSession()
const o = props.order
const index = o.stages.findIndex(s => s.stageId === o.currentStageId)
const current = o.stages[index]
const next = o.stages[index + (current?.code === codeOf('008') && o.stages[index+1]?.code === codeOf('009') ? 2 : 1)]
const alloy = current?.code === codeOf('025'), sample = current?.code === codeOf('026')
const extra = current?.code === 'FORGEFLOW-EXTRA'
const original = o.stages.find(s => s.stageId === o.returnStageId)
const coloringReturn = o.pending?.type === 'REWORK' && o.stages.find(s => s.stageId === o.pending.targetStageId)?.code === codeOf('011')
const eligible = returnTargets(o)
const editor = ref(null), spec = ref({craft:crafts.includes(o.craft)?o.craft:'',material:materials.includes(o.material)?o.material:'',print:o.print ?? null,reuse:!!o.reuse,mouldSerial:o.mouldSerial || ''})
const receipt = ref({sent:o.receipt?.sent ?? '', got:o.receipt?.got ?? '', passed:o.receipt?.passed ?? '', samples:'', defects:'', remark:o.receipt?.remark || ''})
const handoff = ref({quantity:'',note:''})
const orderQuantity = Number(o.quantity)
const returnIssue = computed(() => handoff.value.quantity === '' ? '请填写实际退回件数。' :
  handoff.value.quantity !== orderQuantity ? `${o.partialChild?'本批':'整单'}返工须退回 ${orderQuantity} 件，请核实实物数量。` : '')
const inspectionIssue = computed(() => {
  if (receipt.value.samples !== orderQuantity) return `请完成全部 ${orderQuantity} 件产品的检查并填写实际检查件数。`
  const count = receipt.value.defects
  return !Number.isSafeInteger(count) || count < 0 || count > orderQuantity ? '请填写实际不合格件数（全部合格填 0）。' : ''
})
const error = ref(''), reason = ref(''), name = ref(''), workshopId = ref(null), targetStageId = ref(null)
const type = ref(''), decision = ref('')
const reworkMode = ref('WHOLE')
const canPartial = computed(() => sample && o.partialEligible && receipt.value.defects>0 && receipt.value.defects<orderQuantity &&
  o.stages.find(s=>s.stageId===targetStageId.value)?.code===codeOf('011'))
const changes = {ADD:'增加工序',SKIP:'跳过工序',REWORK:'返工'}
const bench = [
  ['mould-intake','刻模报工','002'],['stamping-inspection','冲压品检','005'],
  ['plating','电镀工作台','008','009'],['coloring','上色作业','011','013','014'],
  ['printing','印刷订单','015','016','017'],['packaging-qc','包装品检','020'],['shipping','出货','021']
].find(([,,...codes]) => codes.map(codeOf).includes(current?.code))
const canOpen = router.hasRoute('order') && session.can('mes:pro:workorder:list','mes:pro:workorder:query')
const defects = computed(() => {
  const {sent,got,passed} = receipt.value
  return alloy && o.alloyQuality && sent === Number(o.quantity) && got === sent &&
    Number.isSafeInteger(passed) && passed >= 0 && passed < got ? got - passed : 0
})
const issue = computed(() => {
  if (defects.value) return ''
  const r = receipt.value
  if (sample) {
    return inspectionIssue.value || (r.defects > 0 ? '存在不合格产品，请申请返工。' : '')
  }
  return quantityIssue(o.quantity,alloy ? {'累计外发':r.sent,'累计实收':r.got,'合格':r.passed} : {'交接':r.passed})
})
function action(key, fields = {}) {
  error.value = ''
  emit('submit','orders/' + o.workorderId + '/action', {expectedVersion:o.version, stageId:o.currentStageId, action:key, ...fields})
}
function submitReceipt(key) {
  const {sent,got,passed,samples,remark} = receipt.value
  if (key === 'PASS' && issue.value) { error.value=issue.value; return }
  if (key === 'DRAFT' && [sent,got,passed].some(n => !Number.isSafeInteger(n) || n < 0)) {
    error.value = '请填写累计外发、累计实收和合格件数，尚未发生的填 0。'
    return
  }
  action(key,alloy ? {sent,got,passed,remark} : sample ? {samples:samples || null,remark} : {passed})
}
function startRequest(kind) {
  type.value = kind
  error.value = ''
  reworkMode.value = 'WHOLE'
  if (kind === 'REWORK' && !reason.value) reason.value = receipt.value.remark
}
function request() {
  const fields = {type:type.value,reason:reason.value.trim()}
  if (!fields.reason) {error.value = '请填写变更原因。'; return}
  if (fields.type === 'REWORK') {
    if (!targetStageId.value) {error.value='请选择返工目标。'; return}
    fields.targetStageId = targetStageId.value
    if (sample) {
      if (inspectionIssue.value || receipt.value.defects < 1) {error.value=inspectionIssue.value || '请填写不合格件数。'; return}
      fields.inspectedQuantity = receipt.value.samples
      fields.defectQuantity = receipt.value.defects
      if (canPartial.value) fields.reworkMode = reworkMode.value
    }
  }
  if (fields.type === 'ADD') {
    fields.name = name.value.trim()
    if (!fields.name || (coreNames.includes(fields.name) && !(fields.name === '印刷' && o.canAddPrint))) {
      error.value = '请填写自定义工序，不能单独增加核心工序。'
      return
    }
    if (fields.name !== '印刷') {
      if (!workshopId.value) {error.value='请选择接收部门。'; return}
      fields.workshopId = workshopId.value
    }
  }
  action('REQUEST', fields)
}
function confirmRoute() {
  try { action('CONFIRM',{routeSpec:editor.value.value()}) }
  catch(e) { error.value = e.message }
}
function decide() {
  if (!reason.value.trim()) { error.value='请填写审批意见。'; return }
  if (decision.value==='APPROVE' && coloringReturn) { error.value='请在异常处理工作台安排上色返工接收人。'; return }
  if (decision.value==='APPROVE' && o.pending.type==='REWORK' && o.reworkIssue) { error.value=o.reworkIssue; return }
  action(decision.value,{requestId:o.pending.id,reason:reason.value.trim()})
}
function revokeReturn() {
  if (!reason.value.trim()) { error.value='请填写实物核对结果和撤回原因。'; return }
  action('REVOKE_RETURN',{requestId:o.revocableReturnId,reason:reason.value.trim()})
}
function confirmReturn() {
  if (returnIssue.value) { error.value=returnIssue.value; return }
  action('RETURN',{returnQuantity:handoff.value.quantity,returnNote:handoff.value.note.trim()})
}
</script>

<template>
<article class="rt-panel">
  <div class="rt-line"><h2>{{ o.rootSerialNo || o.serialNo || o.orderNo }}　{{ o.productName }}</h2><strong>{{o.batchCode?'本批':'整单'}} {{ o.quantity }} 件</strong></div>
  <p v-if="o.batchCode">批次 {{o.batchCode}} · 操作流水号 {{o.serialNo}}</p>
  <div class="rt-line">
    <p>{{ [o.material,o.craft,o.print?'需印刷':'',o.reuse?'复用模具 '+o.mouldSerial:''].filter(Boolean).join(' · ') }}</p>
    <div v-if="canOpen" class="rt-buttons">
      <router-link v-if="session.can('mes:order:artwork:read')" :to="'/orders/'+o.workorderId+'?tab=sheet'">查看生产单与图稿</router-link>
      <router-link :to="'/orders/'+o.workorderId+'?tab=progress'">订单进度</router-link>
    </div>
  </div>
  <p v-if="o.platingMissing" class="rt-plating-alert" role="alert">电镀要求未填写，暂时不能外发。请开单员在生产单的“电镀”栏补填要求并保存，电镀人员刷新后再外发。</p>
  <div class="rt-position">
    <strong>{{ current?.name || label(o.flowStatus) }}</strong>
    <span v-if="current">{{ current.department && current.department!==current.name ? current.department+' · ' : '' }}第 {{ current.attemptNo }} 轮</span>
    <span v-if="next && !o.canConfirm && !o.pending && !o.returnStageId">下一道　{{ next.name }}{{ next.department && next.department!==next.name ? ' · '+next.department : '' }}</span>
  </div>

  <template v-if="o.canConfirm">
    <h3>核对生产路线</h3>
    <p>尚未匹配到路线。请按原单核实工艺、材料、印刷和模具。</p>
    <RouteEditor ref="editor" v-model="spec" :config="config"/>
    <button type="button" class="primary" @click="confirmRoute">确认生产路线</button>
  </template>
  <template v-else-if="o.pending">
    <h3>待主管审批 · {{ changes[o.pending.type] }}</h3>
    <p v-if="o.pending.type==='REWORK'">{{ o.pending.applicant }} 申请从 {{ current?.name }} 退回 {{ o.stages.find(s => s.stageId === o.pending.targetStageId)?.name || o.pending.name }}。</p>
    <p v-else>{{ o.pending.applicant }}　{{ o.pending.name }} {{ o.pending.department }}</p>
    <p>申请原因　{{ o.pending.reason }}</p>
    <p v-if="o.pending.type==='REWORK' && o.reworkIssue" class="rt-note rt-blocked action-reason">{{o.reworkIssue}} 请审批主管核实后驳回本次申请，恢复原工序。</p>
    <p v-else-if="o.pending.type==='REWORK'" class="rt-note">请由申请人以外的授权主管审批。批准后，{{ current?.name }} 核对实物并确认整单退回，进度才会回到返工工序。</p>
    <p v-else class="rt-note">交接已暂停。审批后，工人仍需核对实物并确认交接。</p>
    <router-link v-if="o.canReview && coloringReturn && router.hasRoute('rework')" :to="{name:'rework',query:{search:o.serialNo,status:'PENDING'}}">前往异常处理工作台安排上色返工 ›</router-link>
    <form v-else-if="o.canReview" @submit.prevent="decide">
      <p v-if="coloringReturn" class="rt-note">请由有权访问异常处理工作台的主管安排上色返工接收人。</p>
      <label>审批意见<input v-model="reason" maxlength="300" required></label>
      <div class="rt-buttons"><button class="primary" :disabled="coloringReturn || (o.pending.type==='REWORK' && !!o.reworkIssue)" @click="decision='APPROVE'">批准申请</button><button @click="decision='REJECT'">驳回申请</button></div>
    </form>
  </template>
  <template v-else-if="o.returnStageId">
    <template v-if="o.reworkIssue">
      <p class="rt-note rt-blocked">{{ o.reworkIssue }}</p>
      <form v-if="o.revocableReturnId" @submit.prevent="revokeReturn">
        <p>已批准退回 {{ original?.name }}。请先确认整单尚未实际退回。撤回批准后恢复原工序，可在处理异常后重新申请返工。</p>
        <label>实物核对结果和撤回原因<input v-model="reason" maxlength="300" required></label>
        <button type="submit">撤销批准并恢复原工序</button>
      </form>
      <p v-else class="rt-note">请联系申请人以外的审批主管，先核对实物和整单退回记录。</p>
    </template>
    <template v-else>
      <p class="rt-note">返工已批准，请 {{ current?.department }} 核对{{o.partialChild?'本批':'整单'}} {{ o.quantity }} 件，实际退回 {{ original?.name }} 后确认。</p>
      <p v-if="o.returnReceiverName">返工接收人　{{o.returnReceiverName}}</p>
      <p v-if="o.returnWorkInstruction">返工要求　{{o.returnWorkInstruction}}</p>
      <form v-if="o.canWork" class="rt-record" @submit.prevent="confirmReturn">
        <h3>实物退回确认</h3>
        <div class="rt-grid">
          <label>实际退回件数（应退 {{ o.quantity }} 件）<input type="number" v-model="handoff.quantity" min="1" :max="orderQuantity" inputmode="numeric" required></label>
          <label>交接备注（选填）<input v-model="handoff.note" maxlength="300" placeholder="例如材料包装、交接情况"></label>
        </div>
        <p v-if="returnIssue" class="rt-note action-reason">{{returnIssue}}</p>
        <button type="submit" class="primary" :disabled="!!returnIssue">确认{{o.partialChild?'本批':'整单'}}退回 {{ original?.name }}</button>
      </form>
    </template>
  </template>
  <template v-else-if="current && o.flowStatus==='ACTIVE'">
    <template v-if="o.canWork && (alloy || sample || extra)">
      <p>{{ sample?'对本轮收到的全部产品进行细检，核对颜色、填色位置和表面效果。全部合格后才可进入下一工序。':alloy?'按累计数量填写，暂存不会放行。':'完成后按整单交接。' }}</p>
      <div v-if="sample" class="rt-inspection-summary"><span>本轮应检 <b>{{o.quantity}} 件</b></span><span>检查轮次 <b>第 {{current.attemptNo}} 轮</b></span></div>
      <div class="rt-grid">
        <template v-if="alloy">
          <label>累计外发件数<input type="number" v-model="receipt.sent" min="0" inputmode="numeric"></label>
          <label>累计实收件数<input type="number" v-model="receipt.got" min="0" inputmode="numeric"></label>
        </template>
        <template v-if="sample">
          <label>实际检查件数<input type="number" v-model="receipt.samples" required min="1" :max="orderQuantity" inputmode="numeric"></label>
          <label>不合格件数<input type="number" v-model="receipt.defects" required min="0" :max="orderQuantity" inputmode="numeric"></label>
          <p v-if="!inspectionIssue">合格 {{orderQuantity-receipt.defects}} 件 · 不合格 {{receipt.defects}} 件</p>
        </template>
        <label v-else>{{ alloy?'合格件数':'交接件数' }}<input type="number" v-model="receipt.passed" min="0" inputmode="numeric"></label>
        <label v-if="!extra">品检备注<input v-model="receipt.remark" maxlength="300" placeholder="不合格请说明原因并申请返工"></label>
      </div>
      <p v-if="issue" class="rt-note rt-blocked action-reason">{{ issue }}</p>
      <div class="rt-buttons">
        <button v-if="alloy" type="button" @click="submitReceipt('DRAFT')">暂存收发</button>
        <button type="button" class="primary" :disabled="!!issue" @click="submitReceipt('PASS')">{{ defects ? '登记不良 ' + defects + ' 件' : extra?'确认交接':'通过并交接' }}</button>
        <button v-if="!extra && o.canRequest && !o.reworkIssue" type="button" :disabled="sample && (!!inspectionIssue || receipt.defects<1)" @click="startRequest('REWORK')">{{ sample && o.partialEligible ? '申请返工' : sample || o.alloyQuality || o.sampleCountRequired ? '申请整单返工' : '不合格，申请返工' }}</button>
        <small v-if="sample && o.canRequest && (inspectionIssue || receipt.defects<1)" class="action-reason">检查全部产品后，如存在不合格件可申请返工。</small>
      </div>
    </template>
    <p v-else-if="current.code===codeOf('001')">请由黑白稿经办人在订单进度中核实图稿并报工。</p>
    <p v-else-if="bench">请由 {{ current.department }} 在
      <router-link v-if="router.hasRoute(bench[0])" :to="{name:bench[0]}">{{ bench[1] }}</router-link>
      <strong v-else>{{ bench[1] }}</strong> 办理本工序。
    </p>
    <p v-else>请由 {{ current.department }} 有权限的人员核实并交接。</p>
    <section v-if="o.canRequest" class="rt-record">
      <div class="rt-buttons"><strong>其他工序</strong>
        <button v-if="o.canAdd || o.canAddPrint" type="button" @click="startRequest('ADD')">增加工序</button>
        <button v-if="o.canSkip" type="button" @click="startRequest('SKIP')">跳过下一道</button>
        <button v-if="eligible.length && !o.reworkIssue && !(o.canWork && (alloy || sample))" type="button" @click="startRequest('REWORK')">申请返工</button>
      </div>
      <p v-if="o.reworkIssue" class="rt-note rt-blocked">{{ o.reworkIssue }}</p>
      <form v-if="type" @submit.prevent="request">
        <h3>{{ changes[type] }}</h3>
        <div v-if="type==='ADD'" class="rt-grid">
          <label>增加工序名称<input v-model="name" list="change-presets" maxlength="40" required></label>
          <datalist id="change-presets"><option v-if="o.canAddPrint">印刷</option><option v-for="preset in config.presets" :key="preset">{{ preset }}</option></datalist>
          <label v-if="name.trim()!=='印刷'">接收部门<select v-model="workshopId" required><option :value="null">请选择</option><option v-for="d in config.departments" :key="d.workshopId" :value="d.workshopId">{{ d.name }}</option></select></label>
          <p v-if="o.canAddPrint">填写“印刷”可增加整组印刷工序。</p>
        </div>
        <template v-else-if="type==='REWORK'">
          <p v-if="sample">本次实检 {{receipt.samples}} 件 · 不合格 {{receipt.defects}} 件</p>
          <label>返工目标<select v-model="targetStageId" required @change="reworkMode='WHOLE'"><option :value="null">请选择工序组首道</option><option v-for="s in eligible" :key="s.stageId" :value="s.stageId">{{ o.stages.indexOf(s)+1 }} · {{ s.name }} {{ s.department }}</option></select></label>
          <fieldset v-if="canPartial" class="rt-rework-options">
            <legend>返工方式</legend>
            <label><input type="radio" v-model="reworkMode" value="WHOLE"> {{o.batchCode?'整批':'整单'}}返工 · {{orderQuantity}} 件</label>
            <label><input type="radio" v-model="reworkMode" value="PARTIAL"> 部分返工 · {{receipt.defects}} 件</label>
            <p v-if="reworkMode==='PARTIAL'">批准后，合格 {{orderQuantity-receipt.defects}} 件独立进入印刷，{{receipt.defects}} 件退回上色，最终按原订单汇总。</p>
            <p v-else>本批 {{orderQuantity}} 件全部重新作业并细检。</p>
          </fieldset>
        </template>
        <p v-else>申请跳过 {{ next?.code===codeOf('015')?'整组印刷':next?.name }}</p>
        <label>变更原因<input v-model="reason" maxlength="300" required></label>
        <p>提交后暂停交接，原路线保留至主管审批。</p>
        <div class="rt-buttons"><button class="primary">提交主管审批</button><button type="button" @click="type=''; error=''">取消</button></div>
      </form>
    </section>
  </template>
  <p v-else-if="o.flowStatus==='ON_HOLD'">交接已暂停，请联系主管或开单员核实。</p>
  <p v-else>{{ label(o.flowStatus) }}</p>
  <p v-if="error" class="rt-note" role="alert">{{ error }}</p>

  <h3>全单路线</h3>
  <div class="rt-path"><span v-for="s in o.stages" :key="s.stageId" :aria-current="s.stageId===o.currentStageId?'step':undefined" :data-status="s.status">
    {{ s.name }}{{ s.code==='FORGEFLOW-EXTRA'?' · '+s.department:'' }}
  </span></div>
  <details><summary>流转记录（{{ o.logs?.length || 0 }}）</summary>
    <p v-for="(log,i) in o.logs" :key="i"><time>{{ formatMinute(log.time) }}</time>　{{ log.text }}</p>
  </details>
</article>
</template>

<style scoped>
.rt-inspection-summary{display:flex;flex-wrap:wrap;gap:12px 24px;padding:12px;border:1px solid #d7e5df;border-radius:8px;background:#f4f8f6;color:#506960;font-size:14px}.rt-inspection-summary b{margin-left:5px;color:#155b4e;font-size:16px}.rt-rework-options{border:1px solid #d7e5df;border-radius:8px;padding:12px;display:grid;gap:8px}.rt-rework-options label{display:flex;align-items:center;gap:8px}.rt-rework-options input[type=radio]{width:18px;min-height:18px;margin:0;accent-color:#155b4e}
</style>
