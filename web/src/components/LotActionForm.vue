<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { actionBody, actionLabels, actionProblem, correctionReviewText, dispositionCode, dispositionModes, formFields, initialLotForm, lotContext, mergeCandidates,
  modeNames, needsInspectionPhoto, restartSummary, targetStages } from '../lot-actions'
import { useSession } from '../session'
import { reviewBatch } from '../smart-review'
import { smartDraft } from '../smart-draft'
import OrderPhoto from './ShippingPhoto.vue'
import QualityArtwork from './QualityArtwork.vue'
import LotInstructions from './LotInstructions.vue'

const props=defineProps({order:Object, target:Object, action:String, busy:Boolean})
const emit=defineEmits(['close','submit'])
const {order,target,action}=props
const lot=order.lots?.find(row=>row.lotId===target.lotId) || target
const fields=formFields(action)
const review=correctionReviewText(target,action)
const label=actionLabels[action]
const draft=reactive(initialLotForm(order,target,action))
const stages=targetStages(order,action)
const others=action==='MERGE'?mergeCandidates(order,target):[]
const pilot = lot.code==='FORGEFLOW-N011' ? action==='REPORT'
  : ['FORGEFLOW-N009','FORGEFLOW-N017'].includes(lot.code) && ['RECEIVE','CHECK'].includes(action)
const changed=ref(false), restoring=ref(false), reviewing=ref(false)
const storage=pilot && smartDraft(useSession().user.userId,
  ['lot',order.workorderId,order.phase,order.sampleRound,lot.stageId,lot.attemptNo,lot.lotId,action].join(':'),
  [order.version,order.revision,lot.roundNo,lot.quantity])
const editable=()=>({quantity:draft.quantity,passed:draft.passed,rejected:draft.rejected,reason:draft.reason,final:draft.final})
if (storage) {
  const prior=storage.read()
  if(prior) {
    restoring.value=true
    changed.value=prior.changed
    for (const field of Object.keys(editable())) if(Object.hasOwn(prior.fields,field)) draft[field]=prior.fields[field]
  }
  watch(editable, values=>{ if(!changed.value)storage.save(values) },{flush:'sync'})
}
const photoScope=action==='CHECK'?lotContext(order,target).body:null
const photo=ref(null)
const modes=computed(()=>dispositionModes(lot,action,order.steps,draft.responsibleStageId))
const colorRepair=computed(()=>draft.mode==='REPAIR' && dispositionCode(lot,order.steps,draft.responsibleStageId)==='FORGEFLOW-N011')
watch(()=>draft.responsibleStageId,value=>{
  draft.handlingStageId=value
  if (!modes.value.includes(draft.mode)) draft.mode=undefined
})
const problem=computed(()=>changed.value?'本批图稿、数量或工序状态已变，请重新核对后再提交。':props.busy?'正在提交，请稍候。':photo.value?.hasDraft?'请先上传本次照片或取消选择。':actionProblem(order,target,action,draft))
async function submit() {
  if(problem.value || reviewing.value)return
  const body=actionBody(order,target,action,draft)
  if(pilot) {
    const warnings=[]
    if(body.quantity<lot.quantity) {
      const next=action==='RECEIVE' && lot.state==='HANDOVER' ? '待双方核对差异' : '留在本批继续办理'
      warnings.push('本次少 '+(lot.quantity-body.quantity)+' 件，余量'+next+'。')
    }
    if(body.rejected) warnings.push('不良 '+body.rejected+' 件转待处理。'+(body.reason || ''))
    if(lot.roundNo>1 || lot.attemptNo>1) warnings.push('返工或复检，仅更新本轮批次。')
    const info=order.instructions || {}
    const requirement=lot.code==='FORGEFLOW-N011' ? [info.colorOwner,info.colorNote]
      : lot.code==='FORGEFLOW-N009' ? [info.platingFactory,info.platingColor] : [info.printOperator,info.printMethod,info.printColorNote]
    reviewing.value=true
    const confirmed=await reviewBatch({stage:lot.name+' · '+label,warnings,
      rows:[{serialNo:order.serialNo, imageUrl:order.artworkUrl,
        batch:[order.phase==='SAMPLE'?'样品第 '+order.sampleRound+' 轮':'大货',lot.batchNo || '批号 '+lot.lotId,
          '工序第 '+lot.attemptNo+' 轮','图稿第 '+order.revision+' 版'].join(' · '),
        expected:lot.quantity,actual:body.quantity,good:body.passed,bad:body.rejected,
        detail:[...requirement,body.final?'结束本次生产':'',body.photoId?'已附本批照片':''].filter(Boolean).join(' · ')}],
      action:'确认提交本批 '+body.quantity+' 件'})
    reviewing.value=false
    if(!confirmed || problem.value || props.order!==order || props.target!==target)return
  }
  emit('submit',body,storage?.clear)
}
function allPassed() {
  Object.assign(draft,{quantity:lot.quantity,passed:lot.quantity,rejected:0})
}
</script>

<template>
  <el-dialog :model-value="true" width="min(94vw, 490px)" :title="label" append-to-body align-center
    :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy" @close="emit('close')">
    <form novalidate class="lot-form" @keydown.enter="pilot && $event.target.tagName!=='TEXTAREA' && $event.preventDefault()" @submit.prevent="submit">
      <small v-if="storage?.warning" class="action-reason" role="alert">{{storage.warning}}</small>
      <small v-if="restoring">已恢复本批人工填写内容，请重新核对，照片和检验标记需重新确认。</small>
      <button v-if="changed" type="button" @click="changed=false; storage.save(editable())">已重新核对本批</button>
      <p class="scope">#{{order.serialNo}} · 第 {{order.revision}} 版 · {{lot.name || order.material}}
        <span v-if="lot.batchNo && action!=='RESTART'"> · {{lot.batchNo}}<template v-if="!review && !(action==='CORRECT' && target.firstReceipt)"> · {{lot.quantity}} 件</template></span>
      </p>
      <template v-if="review">
        <p><strong>{{review}}</strong></p>
        <p v-if="target.reason">申请说明　{{target.reason}}</p>
      </template>
      <LotInstructions :order="order" compact/>
      <p v-if="lot.actorName">本厂登记人　{{lot.actorName}}</p>
      <p v-if="draft.lockedQuantity">本次按核定的 {{draft.quantity}} 件办理。</p>
      <p v-else-if="action==='CLAIM'">本阶段需 {{order.required}} 件，计划制件数请计入备损。</p>
      <p v-if="['RECEIVE','REPORT'].includes(action)">已带入当前批次数量，请按本次实际清点数核实或修改。</p>
      <p v-if="action==='RELEASE' || (action==='SEND' && lot.code!=='FORGEFLOW-N025')">交出后由下一道清点。外发沿用开单指定的厂家或人员。{{lot.destination || ''}}</p>
      <p v-if="draft.approvedLimit!=null">本批剩余批准交出 {{draft.approvedLimit}} 件。</p>
      <p v-if="action==='CORRECT' && target.firstReceipt">首站已收 {{target.receivedQuantity}} 件。请填更正后的实收总数（{{target.correctionMin}} 至 {{target.correctionMax}} 件），主管批准后仍按原计划补收余量。</p>
      <p v-else-if="action==='CORRECT'">请填写核对后的实际收货总数，主管审批后处理差异。</p>
      <template v-if="action==='RESTART'">
        <p class="action-reason"><strong>{{restartSummary(order)}}</strong></p>
        <p>{{order.restartReason || '请逐批核对实物，选择所有批次均已到过的工序。'}}</p>
      </template>
      <p v-if="action==='MAKEUP'">补件从所选工序开始，按原路线逐站品检。请主管核对损耗和缺件数。</p>
      <fieldset :disabled="busy">
        <label v-if="draft.receivedSets!=null">实收模具套数<input v-model.trim="draft.receivedSets" inputmode="numeric" maxlength="10"></label>
        <label v-if="action==='SEND' && lot.code==='FORGEFLOW-N025'">合金外发厂家<input v-model.trim="draft.supplier" maxlength="100"></label>
        <label v-if="fields.quantity">{{fields.quantity}}<input v-model.trim="draft.quantity" inputmode="numeric" :aria-label="fields.quantity" :readonly="draft.lockedQuantity" placeholder="请清点后填写"></label>
        <button v-if="!draft.lockedQuantity && ['CLAIM','SEND'].includes(action) && order.required>0" type="button"
          @click="draft.quantity=order.required">按本阶段需求填入 {{order.required}} 件</button>
        <label v-if="action==='REPORT'" class="check"><input v-model="draft.final" type="checkbox">本次生产已结束，剩余计划不再生产</label>
        <template v-if="action==='CHECK'">
          <div class="split">
            <label>合格数<input v-model.trim="draft.passed" inputmode="numeric"></label>
            <label>不良数<input v-model.trim="draft.rejected" inputmode="numeric"></label>
          </div>
          <button type="button" @click="allPassed">整批 {{lot.quantity}} 件合格</button>
          <QualityArtwork v-if="lot.artCheck" v-model="draft.artCheck" :rule="lot.artCheck" :order="order" :disabled="busy"/>
          <p v-if="needsInspectionPhoto(order,lot,draft)">本次专检需留照片，请核对清晰后上传。</p>
          <OrderPhoto v-if="lot.artCheck || lot.code!=='FORGEFLOW-N020' || order.phase==='SAMPLE'" ref="photo" v-model="draft.photoId" purpose="INSPECT"
            :order-id="order.workorderId" :version="order.version" :lot="photoScope" :disabled="busy" disabled-reason="正在提交专检记录。"/>
        </template>
        <template v-if="fields.disposition">
          <div class="split">
            <label>责任工序<select v-model="draft.responsibleStageId" aria-label="责任工序">
              <option :value="undefined">请选择</option><option v-for="s in stages" :key="s.stageId" :value="s.stageId">{{s.name}}</option>
            </select></label>
            <label>处理工序<select v-model="draft.handlingStageId" aria-label="处理工序">
              <option :value="undefined">请选择</option><option v-for="s in stages" :key="s.stageId" :value="s.stageId">{{s.name}}</option>
            </select></label>
          </div>
          <label>处理方式<select v-model="draft.mode" aria-label="处理方式">
            <option :value="undefined">请选择处理方式</option>
            <option v-for="mode in modes" :key="mode" :value="mode">{{modeNames[mode]}}</option>
          </select></label>
          <p v-if="colorRepair">上色修复后，返回上色品检复检。</p>
        </template>
        <label v-if="fields.target && stages.length">目标工序<select v-model="draft.targetStageId" aria-label="目标工序">
          <option :value="undefined">请选择</option><option v-for="s in stages" :key="s.stageId" :value="s.stageId">{{s.name}}</option>
        </select></label>
        <label v-if="action==='ASSIGN'">本单上色人员<select v-model="draft.ownerId" aria-label="本单上色人员">
          <option :value="undefined">请选择</option>
          <option v-for="person in order.colorUsers" :key="person.userId" :value="person.userId">{{person.name}}</option>
        </select></label>
        <template v-if="action==='MERGE'">
          <p>选择同工序、本轮已合格的其他批次</p>
          <label v-for="row in others" :key="row.lotId" class="check">
            <input v-model="draft.lotIds" :value="row.lotId" type="checkbox">{{row.batchNo}} · {{row.quantity}} 件
          </label>
        </template>
        <label v-if="fields.reason || action==='CHECK'">办理说明<textarea v-model="draft.reason" aria-label="办理说明" rows="2" maxlength="500"
          :placeholder="action==='CHECK'?'有不良时写明问题':'请说明办理原因'"></textarea></label>
      </fieldset>
      <small v-if="problem" class="action-reason" role="status">{{problem}}</small>
      <div class="buttons">
        <button type="button" :disabled="busy" @click="emit('close')">返回</button>
        <button class="primary" type="submit" :disabled="!!problem">{{busy?'提交中…':'确认'+label}}</button>
      </div>
    </form>
  </el-dialog>
</template>

<style scoped>
.lot-form,fieldset,label { display:grid; gap:10px; min-width:0; color:#1c3831 }
.lot-form { overflow:auto; max-height:calc(90dvh - 76px); font-size:15px; padding:2px }
fieldset { border:none; padding:0; margin:0 }
p { margin:0; font-size:14px; line-height:1.55 }
.scope { padding:9px; background:#eef6f2; overflow-wrap:anywhere; border-radius:6px }
label { gap:5px }
.split,.buttons { display:grid; gap:10px; grid-template-columns:repeat(2,minmax(0,1fr)) }
.buttons { position:sticky; bottom:0; background:white; padding-block:6px; grid-template-columns:1fr 2fr }
input,button,select,textarea { border:1px solid #b7cfc5; background:white; font:inherit; color:inherit; border-radius:7px; min-width:0; box-sizing:border-box; padding:8px; min-height:44px }
input,select,textarea { width:100%; scroll-margin-bottom:72px }
.check { display:flex; align-items:center; gap:8px }
.check input { width:20px; accent-color:#116849; flex-shrink:0 }
button { cursor:pointer }
button.primary { background:#146349; color:white; border-color:#146349; font-weight:600 }
button:disabled { opacity:.55; cursor:default }
.action-reason { color:#ac3721; font-size:13px }
</style>
