<script setup>
import { computed, nextTick, ref, reactive, watch } from 'vue'
import { useSession } from '../session'
import { api } from '../api'
import { buildOperation, inspection, returning, validCount, sendOperation, handoffIssue, intakeIssue } from '../plating-mobile'
import { outboundBatchText } from '../plating-sources'
import { platingEntry, reviewPlating, saveEntry } from '../plating-review'
import PlatingArtwork from './PlatingArtwork.vue'
import PlatingPhotoField from './PlatingPhotoField.vue'

const props=defineProps({row:Object,records:Array,journal:Object,suppliers:Array,resume:Object})
const emit=defineEmits(['close','done','pending','preview'])
const row=props.row
const lane=row.lane,quantity=props.resume?.quantity ?? row.quantity
const reviewed=ref(false),resumeChanged=ref(false)
const needsPhoto=props.resume?.mobile !== false
const inspect=inspection(row), receiveBack=returning(row)
const fullOnly=lane==='SEND' && row.provisional>0
const session=useSession(), canManage=session.can('mes:plating:manage')
const dispatch=lane==='HANDOFF'
const issue=dispatch && (session.can('mes:plating:manage','mes:plating:work')?handoffIssue(row):'没有派单权限，请联系电镀主管。')
const blocked=!!issue || (inspect||lane==='REPLATE')&&!canManage || lane==='HOLD'&&!row.canRelease
const title={
  RECEIVE:'接收', SEND:'外发', RETURN:'回货', INSPECTION:'质检', HANDOFF:'派单', REPLATE:'送返镀',
  REPLATE_RETURN:'返镀回货', REINSPECTION:'复检', HOLD:blocked?'这批货先不发':'主管放行'
}[lane]
const lot=(receiveBack||inspect)&&!props.resume ? reactive(platingEntry(session.user?.userId,row,quantity,inspect,true)) : null
const form=reactive({qty:lot?.quantity ?? (inspect||dispatch||fullOnly?quantity:''),receiverId:null,
  bad:props.resume?.rejected ?? lot?.rejectedQuantity ?? '',remark:props.resume?.remark ?? lot?.remark ?? '',
  resumeCheckId:props.resume?.id,supplier:row.supplierName||'',color:row.platingColor||'',hold:false,reason:'',mode:'all'})
const intakeWarning=computed(()=>lane==='RECEIVE'?intakeIssue(row,form):'')
const sendCount=computed(()=>form.mode==='all'?quantity:validCount(form.qty,quantity-1)?Number(form.qty):0)
function chooseMode(mode){
  form.mode=mode
  error.value=''
  if(mode==='partial')focusEntry()
}
const receiverTerm=ref('')
const receiver=computed(()=>row.receivers?.find(person=>person.userId===form.receiverId))
const receivers=computed(()=>(row.receivers||[]).filter(person=>person.nickName.toLowerCase().includes(receiverTerm.value.trim().toLowerCase())))
const reasonChoice=ref(''),split=ref(receiveBack && form.qty!==quantity),reject=ref(!!lot?.reject),entry=ref()
if(lot)watch(()=>[form.qty,form.bad,form.remark,reject.value],([quantity,rejectedQuantity,remark,reject])=>{
  saveEntry(Object.assign(lot,{quantity,rejectedQuantity,remark,reject}))
})
const error=ref(''),saving=ref(false),photoBusy=ref(false),ready=ref(false),pending=ref(null)
const busy=computed(()=>saving.value||photoBusy.value)
const locked=computed(()=>busy.value||!!pending.value||lot?.changed)
const lockReason=computed(()=>saving.value?'正在保存本批记录，请稍候。':photoBusy.value?'正在上传镀层照片，请稍候。'
  :pending.value?'上次提交结果待确认，暂不能修改，请重试原提交。':'')
const existing=row.photoCount>0 ? props.records?.find(x=>x.photoId && String(x.returnId)===String(row.returnId) &&
  String(x.returnLineId)===String(row.returnLineId)) : undefined
const countValid=computed(()=>validCount(form.qty,quantity))
const badValid=computed(()=>validCount(form.bad,quantity,reject.value?1:0))
const formReason=computed(()=>{
  if(blocked)return '请联系电镀主管处理。'
  if((inspect||receiveBack)&&!row.reviewVersion)return '批次资料已变化，请刷新后重新核对。'
  if(lot?.changed)return '本批资料有变，请放弃旧草稿后重核。'
  if(resumeChanged.value)return '原质检单已变化，请返回质量中心核对原单。'
  if(lane==='RECEIVE')return intakeWarning.value
  if(lane==='HOLD')return form.reason.trim()?'':'请填写主管放行原因。'
  if(lane==='SEND'&&!form.color.trim())return '订单未填写电镀颜色，请先补全订单后再外发。'
  if(lane==='SEND'&&!form.supplier.trim())return '请选择或填写电镀厂。'
  if(fullOnly&&form.qty!==quantity)return '请选“全部 '+quantity+' 件”整批外发。'
  if(!countValid.value) {
    if(form.qty===''&&!split.value&&!inspect&&!dispatch)return '请选择全部件数或分批填写实际件数。'
    if(Number.isSafeInteger(+form.qty)&&+form.qty>quantity)return '超出本批可用数量 '+(form.qty-quantity)+' 件，请核对后修改。'
    return '请填 1 到 '+quantity+' 之间的整数。'
  }
  if(dispatch)return receiver.value?'':'请先选择下一工序的签收人。'
  if(inspect){
    if(props.resume&&!reviewed.value)return '请核实原批次、数量及返镀情况，勾选确认后再续交。'
    if(needsPhoto&&!ready.value)return props.resume?'请确认本批照片已上传后再续交。':'请先确认上传本批镀层照片。'
    if(!reject.value&&!props.resume&&form.bad==='')return '请确认本批不合格件数，无不合格请选择 0 件。'
    if(!badValid.value)return '请填写不合格件数，须为 1 到 '+quantity+' 的整数。'
    if(!props.resume&&form.bad>0&&!form.remark.trim())return '请填写本批不合格原因。'
    return ''
  }
  return receiveBack||lane==='REPLATE'||lane==='SEND'?'':'任务状态已变化，请返回列表刷新。'
})
const valid=computed(()=>!formReason.value)
const submitLabel=computed(()=>{
  if(lane==='RECEIVE'){
    if(form.hold)return '暂扣，交主管'
    if(form.mode==='receive')return '确认接收 '+quantity+' 件'
    return '确认接收并外发'+(sendCount.value?' '+sendCount.value+' 件':'')
  }
  if(lane==='HOLD')return '确认放行到待外发'
  if(props.resume)return '确认续交原质检单'
  if(inspect)return !reject.value&&form.bad===0?'全部合格，确认'+title:'确认结果'
  if(dispatch && receiver.value && countValid.value)return '确认派给'+receiver.value.nickName+' · '+form.qty+' 件'
  const action=receiveBack?'确认回货':'确认'+title
  return countValid.value?action+' '+form.qty+' 件':action
})
function focusEntry(){nextTick(()=>entry.value?.focus())}
function toggleOther(){
  error.value=''
  if(inspect){
    reject.value=!reject.value
    form.bad=''
    if(reject.value)focusEntry()
  }else{
    form.hold=!form.hold
    reasonChoice.value=form.reason=''
  }
}
function chooseReason(reason){
  if(reason===reasonChoice.value)return
  reasonChoice.value=reason
  form.reason=reason==='其他'?'':reason
  if(reason==='其他')focusEntry()
}
function chooseCount(part){
  if(part&&!split.value&&(!receiveBack||+form.qty===+quantity))form.qty=''
  if(!part)form.qty=quantity
  split.value=part
  if(part)focusEntry()
}
function close(){if(!busy.value)emit('close')}
async function submit(){
  if(busy.value||(!pending.value&&!valid.value))return
  saving.value=true;error.value=''
  try {
    if(!pending.value){
      const operation=buildOperation(row,form)
      if((receiveBack||inspect)&&!await reviewPlating([{...row,expected:row.quantity,quantity:form.qty,
        qualifiedQuantity:quantity-Number(form.bad),rejectedQuantity:form.bad,remark:form.remark}],inspect,needsPhoto))return
      pending.value=props.journal.prepare(...operation)
    }
    const response=await sendOperation(api,props.journal)
    lot?.draft.clear()
    emit('done',response.data||{},form.hold,inspect?quantity-Number(form.bad):null)
  }catch(e){
    error.value=e.message;pending.value=props.journal.read();emit('pending',pending.value)
    if(props.resume && [403,409].includes(e.code))resumeChanged.value=true
  }
  finally{saving.value=false}
}
</script>
<template>
  <el-drawer class="plate-sheet plate-action-sheet" direction="btt" size="auto" append-to-body :model-value="true"
    :title="title" :close-on-click-modal="!busy" :close-on-press-escape="!busy" :show-close="!busy" @close="close">
    <div class="plate-fields">
      <div class="identity">
        <PlatingArtwork v-if="needsPhoto" :row="row" @preview="emit('preview',row)"/>
        <div class="meta">
          <div class="serial">{{row.serialNo||row.orderNo}}</div>
          <div class="qty">{{form.color.trim()||'未填电镀颜色'}}<i></i><strong>{{quantity}} 件</strong></div>
          <small>{{[row.supplierName,outboundBatchText(row.batchNo,row.isRemake)||(!(inspect||receiveBack)&&row.sourceBatch),row.returnLineId&&'R-'+row.returnLineId,row.replateDispatchId&&'返镀单 '+row.replateDispatchId,row.dispatchNo&&'外发单 '+row.dispatchNo].filter(Boolean).join(' · ')}}</small>
          <small v-if="receiveBack||inspect">{{row.sourceBatch}} · 外发明细 #{{row.dispatchLineId}}</small>
        </div>
      </div>
      <small v-if="lot?.restored">已恢复本批手填草稿，请核对实物。</small>
      <small v-if="lot?.draft.warning" class="action-reason" role="alert">{{ lot.draft.warning }}</small>
      <button v-if="lot?.changed" type="button" class="pick" @click="lot.draft.clear();lot.changed=false">放弃旧草稿并按最新数据重核</button>
      <template v-if="lane==='RECEIVE'">
        <div v-if="!form.hold" class="quick-send">
          <div class="quick-line"><b>本次操作</b><button type="button" :disabled="locked" @click="toggleOther">实物不符</button></div>
          <div role="group" aria-label="本次操作" class="quick-modes">
            <button class="pick" :disabled="locked" :aria-pressed="form.mode==='all'" @click="chooseMode('all')">全部外发</button>
            <button v-if="quantity>1 && !(row.provisional>0)" class="pick" :disabled="locked" :aria-pressed="form.mode==='partial'" @click="chooseMode('partial')">部分外发</button>
            <button class="pick" :disabled="locked" :aria-pressed="form.mode==='receive'" @click="chooseMode('receive')">仅接收</button>
          </div>
          <small v-if="row.provisional>0">异常实收须按原凭证整批外发。</small>
          <label v-if="form.mode==='partial'">本次外发件数
            <input ref="entry" type="text" inputmode="numeric" v-model="form.qty" maxlength="10" :disabled="locked" placeholder="输入实际外发件数">
            <small v-if="sendCount">还剩 {{quantity-sendCount}} 件待外发</small>
          </label>
          <template v-if="form.mode!=='receive'">
            <b v-if="row.supplierName">沿用首次电镀厂　{{row.supplierName}}</b>
            <div v-else>
              <label for="quick-plant">电镀厂</label>
              <div v-if="suppliers?.length" class="quick-chips">
                <button v-for="name in suppliers.slice(0,3)" :key="name" class="pick" :aria-pressed="form.supplier===name"
                  :disabled="locked" @click="form.supplier=name">{{name}}</button>
              </div>
              <input id="quick-plant" :disabled="locked" list="quick-plants" maxlength="120" v-model="form.supplier" placeholder="选择或填写电镀厂">
              <small v-if="locked" class="action-reason" role="status">{{lockReason}}</small>
              <datalist id="quick-plants"><option v-for="name in suppliers" :key="name" :value="name"/></datalist>
            </div>
          </template>
          <div class="quick-review"><span>整批接收 {{quantity}} 件</span><span>{{form.mode==='receive'?'暂不外发':'本次外发 '+(sendCount||'—')+' 件'}}</span></div>
          <small>已关联来源批次，请核对图案、颜色和实物件数。</small>
        </div>
        <div v-else>
          <b>哪里不对？</b>
          <div class="picks">
            <button v-for="item in ['件数不对','颜色不对','图案不对','其他']" :key="item" class="pick"
              :aria-pressed="reasonChoice===item" :disabled="locked" @click="chooseReason(item)">{{item}}</button>
          </div>
          <textarea v-if="reasonChoice==='其他'" id="plate-reason" ref="entry" v-model="form.reason" :disabled="locked"
            maxlength="300" rows="2" aria-label="其他原因" placeholder="请写明原因"/>
          <small v-if="locked" class="action-reason">{{lockReason}}</small>
          <small v-else>这批货先不发，交给主管处理。</small>
        </div>
      </template>
      <template v-else-if="lane==='HOLD'">
        <p class="summary">暂扣原因　{{row.holdReason}}</p>
        <small v-if="blocked" class="action-reason" role="status">等主管放行后，再发给电镀厂。</small>
        <label v-else>主管放行原因<textarea v-model="form.reason" :disabled="locked" maxlength="300" rows="2" placeholder="请填写原因"/></label>
      </template>
      <p v-else-if="blocked" class="action-reason" role="alert">{{issue||'没有此操作权限，请返回列表刷新。'}}</p>
      <template v-else-if="dispatch">
        <div>
          <strong>下一工序　{{row.nextStageName}}</strong>
          <small>本批合格 {{row.qualifiedQuantity}} 件，待派 {{quantity}} 件</small>
        </div>
        <div>
          <b>选择签收人</b><small>请由选中的人员本人签收。</small>
          <input v-if="row.receivers.length>6" v-model="receiverTerm" :disabled="locked" type="search"
            aria-label="搜索签收人" placeholder="输入姓名查找" @input="form.receiverId=null">
          <div v-if="receivers.length" class="picks recipients">
            <button v-for="person in receivers" :key="person.userId" class="pick" :disabled="locked"
              :aria-pressed="person.userId===form.receiverId" @click="form.receiverId=person.userId">{{person.nickName}}
              <small v-if="row.receivers.some(other=>other.userId!==person.userId&&other.nickName===person.nickName)">编号 {{person.userId}}</small>
            </button>
          </div>
          <small v-else>未找到签收人，请核对姓名或请主管确认岗位。</small>
          <small v-if="locked" class="action-reason" role="status">{{lockReason}}</small>
        </div>
        <label>本次派单件数
          <input v-model="form.qty" inputmode="numeric" :disabled="locked" aria-label="本次派单件数">
          <small v-if="!countValid" role="alert">请填 1 到 {{quantity}} 之间的整数</small>
          <small v-else-if="form.qty<quantity" aria-live="polite">派出后还剩 {{quantity-form.qty}} 件待派</small>
        </label>
      </template>
      <template v-else-if="inspect">
        <div v-if="resume" class="resume-check">
          <strong>续交质检单 {{resume.id}}</strong>
          <p>实检 {{resume.quantity}} 件，合格 {{resume.passed}} 件，不合格 {{resume.rejected}} 件。</p>
          <p v-if="resume.remark">原备注　{{resume.remark}}</p>
          <small v-if="resume.legacy" role="alert">原记录未保存返镀明细。如有其他异常，请先联系主管核实原表。</small>
          <label><input type="checkbox" v-model="reviewed" :disabled="locked">我已核对原批次和实物，确认 {{resume.rejected}} 件返镀</label>
        </div>
        <template v-if="needsPhoto">
          <strong>核对镀层颜色，上传本批照片</strong>
          <PlatingPhotoField :row="row" :existing="existing" :disabled="saving||!!pending" :disabled-reason="lockReason" @ready="ready=$event" @busy="photoBusy=$event"/>
        </template>
        <button v-if="!resume&&!reject" class="pick" :disabled="locked" :aria-pressed="form.bad===0" @click="form.bad=0">无不合格（0 件）</button>
        <div v-if="reject">
          <label>有几件不合格？
            <input id="plate-bad" ref="entry" v-model="form.bad" type="number" min="1" :max="quantity"
              inputmode="numeric" :disabled="locked" placeholder="填不合格的件数">
          </label>
          <label v-if="badValid">不合格原因<input v-model="form.remark" maxlength="500" :disabled="locked" placeholder="请按现场情况填写"></label>
          <p v-if="badValid" class="summary" aria-live="polite">
            <span v-if="quantity>form.bad">{{quantity-form.bad}} 件合格，待派单<br></span>{{form.bad}} 件不合格，待返镀
          </p>
          <small v-else-if="form.bad!==''" class="action-reason" role="alert">请填 1 到 {{quantity}} 之间的整数</small>
        </div>
        <small v-else>合格件进入派单，请按工单路线选择签收人。</small>
      </template>
      <template v-else>
        <template v-if="lane==='SEND'">
          <p v-if="row.batchNo" class="summary">外发批次　第 {{ row.batchNo }} 批 <small>系统自动生成，不可修改</small></p>
          <label v-if="!row.supplierName">发给哪家电镀厂？
            <input id="plate-supplier" v-model="form.supplier" :disabled="locked" maxlength="80" list="plate-factories"
              :placeholder="suppliers?.length?'选择或填写电镀厂':'填写电镀厂名称'">
            <datalist id="plate-factories"><option v-for="name in suppliers" :key="name" :value="name"/></datalist>
          </label>
          <small v-if="row.sentQuantity>0">订单 {{row.orderQuantity}} 件 · 已外发 {{row.sentQuantity}} 件 · 本批可发 {{quantity}} 件</small>
        </template>
        <small v-if="receiveBack">应收 {{quantity}} 件 · 按本批未回量预填，可按实物修改</small>
        <small v-if="receiveBack&&row.returnedQuantity>0">本批送出 {{row.sentQuantity}} 件 · 已回 {{row.returnedQuantity}} 件 · 待回 {{quantity}} 件</small>
        <div>
          <b>{{receiveBack?'这次回来多少件？':lane==='SEND'?'这次发多少件？':'送回原厂几件？'}}</b>
          <div class="picks">
            <button class="pick" :aria-pressed="countValid&&Number(form.qty)===Number(quantity)" :disabled="locked" @click="chooseCount(false)">全部 {{quantity}} 件</button>
            <button class="pick" :aria-pressed="split||countValid&&Number(form.qty)<quantity" :disabled="locked||fullOnly" @click="chooseCount(true)">{{receiveBack?'只回一部分':'只发一部分'}}</button>
          </div>
          <small v-if="fullOnly" class="action-reason" role="status">异常收货须整批外发，已选全部实收 {{quantity}} 件。</small>
          <template v-if="split||receiveBack">
            <input id="plate-count" ref="entry" v-model="form.qty" type="number" min="1" :max="quantity" inputmode="numeric"
              aria-label="本次件数" :disabled="locked" placeholder="填实际件数">
            <small v-if="form.qty!==''&&!countValid" class="action-reason" role="alert">请填 1 到 {{quantity}} 之间的整数</small>
            <small v-else-if="countValid&&form.qty<quantity" aria-live="polite">还剩 {{quantity-form.qty}} 件{{receiveBack?'没回':'没发'}}</small>
          </template>
        </div>
      </template>
      <small v-if="locked&&!inspect&&!dispatch&&lane!=='RECEIVE'" class="action-reason" role="status">{{lockReason}}</small>
      <p v-if="error" role="alert">{{error}}</p>
      <router-link v-if="resumeChanged" to="/quality" replace>返回质量中心核对原单</router-link>
    </div>
    <template #footer>
      <button v-if="blocked" class="plate-submit" @click="close">知道了</button>
      <template v-else>
        <small v-if="intakeWarning && !pending" role="alert" class="quick-warning action-reason">{{intakeWarning}}</small>
        <button v-if="form.hold||(inspect&&!resume)" class="plate-other" :disabled="locked" @click="toggleOther">{{form.hold||reject?'返回':'有不合格的'}}</button>
        <button class="plate-submit" :disabled="busy||(!valid&&!pending)" @click="submit">{{saving?'正在保存…':pending?'重试原提交':submitLabel}}</button>
        <small v-if="busy || (pending && (lane==='RECEIVE'||inspect)) || (!pending&&!valid&&!intakeWarning)" class="action-reason action-reason--row" role="status">{{lockReason||formReason}}</small>
      </template>
    </template>
  </el-drawer>
</template>
<style>
.plate-action-sheet .resume-check{padding:12px;background:#edf7f3;border-left:4px solid #14614f;border-radius:8px}
.plate-action-sheet .resume-check label{display:flex;align-items:center;gap:10px;min-height:44px;font-size:16px}
.plate-action-sheet .resume-check input[type=checkbox]{flex:none;width:22px;height:22px;min-height:0;margin:0;accent-color:#14614f}
.el-drawer.plate-sheet{width:min(100%,540px);margin:auto;max-height:92dvh;border-radius:22px 22px 0 0;--el-drawer-padding-primary:20px;bottom:0;top:auto}
.plate-sheet .el-drawer__header{margin:0 0 12px;color:#103b2c;font-weight:750}
.plate-sheet .el-drawer__title{font-size:23px;line-height:1.4}
.plate-sheet .el-drawer__body{padding-block:4px;overscroll-behavior:contain}
.plate-sheet .el-drawer__footer{padding:16px 20px max(20px,env(safe-area-inset-bottom))}
.el-drawer.plate-sheet.plate-action-sheet{width:min(100%,480px);color:#122e2c;font:18px/1.48 "PingFang SC","Microsoft YaHei",sans-serif;font-variant-numeric:tabular-nums}
.plate-action-sheet .el-drawer__header{margin:0;color:inherit;padding:13px 18px 8px;border-bottom:1px solid #eef2f1;flex:none}
.plate-action-sheet .el-drawer__title{font-size:21px}
.plate-action-sheet .el-drawer__close-btn{height:40px;width:40px;align-items:center;justify-content:center;background:#f2f6f5;border-radius:50%}
.plate-action-sheet .el-drawer__body{padding:18px}
.plate-action-sheet .el-drawer__footer{display:flex;flex-wrap:wrap;flex:none;gap:10px;padding:12px 18px calc(16px + env(safe-area-inset-bottom));border-top:1px solid #e6edea}
@media(min-width:680px){.el-drawer.plate-action-sheet.btt{top:0;height:fit-content!important;border-radius:22px}}
@media(max-width:375px){.plate-action-sheet .el-drawer__footer{padding-inline:12px}}
</style>
<style scoped>
.quick-send{display:grid;grid-template-columns:minmax(0,1fr);gap:12px}
.quick-line,.quick-modes,.quick-review,.quick-chips{display:flex;align-items:center;justify-content:space-between;gap:5px}
.quick-line button{font:inherit;font-size:16px;color:#a33527;background:white;border:0;min-height:42px;cursor:pointer}
.quick-modes{background:#edf2f1;border-radius:12px;padding:4px}
.quick-modes .pick{font-size:15px;padding:0;flex:1;border:0;background:transparent;min-height:46px}
.quick-modes .pick[aria-pressed=true]{background:#006b59;color:white}
.quick-chips{flex-wrap:wrap;margin:8px 0}
.quick-chips .pick{flex:1;min-width:min(85px,100%);min-height:44px;font-size:15px;overflow-wrap:anywhere}
.quick-review{justify-content:space-around;background:#edf7f3;color:#035a4a;border-radius:10px;padding:12px 5px;font-size:15px;font-weight:650;flex-wrap:wrap}
.quick-warning{flex:0 0 100%;font-size:14px;text-align:center}

.plate-fields{display:grid;grid-template-columns:minmax(0,1fr);gap:16px;overflow-wrap:anywhere}
p{margin:0}
.identity{display:flex;align-items:center;gap:13px;padding-bottom:16px;border-bottom:1px solid #dbe6e3}
.identity .plate-art{width:100px;height:100px;flex:none;border-radius:12px}
.meta{min-width:0}
.serial{font:700 27px/1.1 Arial,sans-serif;letter-spacing:.2px}
.qty{margin-top:7px;line-height:1.35;display:flex;align-items:center;flex-wrap:wrap;gap:7px}
.qty strong{font-size:20px}
.qty i{width:3px;height:3px;border-radius:50%;background:#95a5a1}
small{display:block;font-size:16px;line-height:1.5;color:#47615b}
.meta small{font-size:14px;margin-top:4px;color:#576e6b}
.question{text-align:center;font-weight:700;font-size:20px}
label{display:grid;gap:7px;font-weight:650}
input,textarea{box-sizing:border-box;min-width:0;width:100%;padding:10px 12px;border:1px solid #b8cbc6;border-radius:10px;min-height:48px;font:inherit;color:inherit;scroll-margin:80px}
input[type=number]{font-size:21px;font-weight:700}
input+small,textarea+small,label+small,.summary{margin-top:8px}
.summary{border-radius:10px;padding:12px;background:#fff2e0;color:#943d10;font-size:17px;line-height:1.65}
[role=alert]{color:#a33527}
.picks{display:grid;grid-template-columns:1fr 1fr;gap:10px;margin:10px 0}
.picks.recipients{grid-template-columns:repeat(2,minmax(0,1fr));max-height:190px;overflow:auto;padding:3px}
.recipients .pick,.plate-submit{overflow-wrap:anywhere}
.pick,.plate-other,.plate-submit{min-width:0;min-height:52px;padding:0 8px;border:0;border-radius:10px;font:inherit;font-size:17px;font-weight:650;cursor:pointer;touch-action:manipulation}
.pick{border:1px solid #b5c9c4;background:white;color:inherit}
.pick[aria-pressed=true]{background:#e1f3eb;color:#005d4b;border:2px solid #006b59}
.plate-other{flex:none;min-width:32%;padding:0 10px;background:#f7eee4;color:#8c3d10}
.plate-submit{flex:1;background:#006b59;color:white;font-size:18px}
button:disabled{background:#bccbc6;color:#eff5f1;cursor:default}
button:focus-visible,input:focus-visible,textarea:focus-visible{outline:3px solid #de983c;outline-offset:1px}
@media(max-width:375px){
  .identity{gap:9px}
  .identity .plate-art{width:80px;height:80px}
  .serial{font-size:22px}
  .qty{font-size:17px}
  .qty strong{font-size:18px}
  .pick,.plate-other,.plate-submit{font-size:16px;padding:0 6px}
}
</style>
