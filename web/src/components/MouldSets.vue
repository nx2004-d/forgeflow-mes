<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useSession } from '../session'
import { operationJournal } from '../operations'
import { api } from '../api'
import { mouldPhotoLabel } from '../stage-photo-model'
import { reviewBatch } from '../smart-review'
import { smartDraft } from '../smart-draft'

const props=defineProps({order:{type:Object,required:true},wait:String,readonly:Boolean,thumbnail:String,instructions:String})
const emit=defineEmits(['busy','saved'])
const order=props.order
const endpoint='/mes/mould-intake/'
const session=useSession(), actor=session.user.userId
const scope='mould-report:'+order.serialNo+':'+order.stageId+':'+order.attemptNo
const journal=operationJournal(sessionStorage,actor,scope)
const pending=ref(journal.read()), selected=ref({}), checked=ref(false), reason=ref(''), busy=ref(false), error=ref('')
const reuse=order.reuseStatus==='REQUESTED'
const reported=order.reportedSets || []
let active=true
onBeforeUnmount(()=>{active=false})
const draft=smartDraft(actor,scope,[order.reviewVersion,order.flowVersion,order.artworkId,order.mouldCount,order.reuseStatus])
const saved=reuse && !pending.value && !props.readonly && draft.read()
if(saved?.changed) error.value='图稿、工序或套数已变化，未套用原草稿。请重新核对并选择本轮照片。'
else if(saved) reason.value=saved.fields.reason || ''
watch(reason,()=>draft.save({reason:reason.value}))
const completed=new Map(reported.map(row=>[row.setNo,row.photoId]))
const page=ref(1), size=12
const numbers=computed(()=>{
  const first=(page.value-1)*size+1
  return Array.from({length:Math.min(size,order.mouldCount-first+1)},(_,i)=>first+i).filter(no=>!completed.has(no))
})
const photos=computed(()=>props.order.slots.filter(p=>['upper','lower','front','back'].includes(p.slot)
  && !reported.some(row=>String(row.photoId)===String(p.photoId))))
const single=computed(()=>order.mouldCount===1 && !reported.length && photos.value.length<=1)
const sets=computed(()=>{
  if(single.value)return photos.value.length ? [{setNo:1,photoId:Number(photos.value[0].photoId)}] : []
  return Object.entries(selected.value).filter(([,id])=>id).map(([n,id])=>({setNo:Number(n),photoId:Number(id)}))
})
const wait=computed(()=>props.wait || (busy.value?'正在保存模具核对记录。':''))
const problem=computed(()=>{
  if(wait.value || pending.value)return wait.value
  if(!order.artworkId || !order.revision || !Number.isSafeInteger(Number(order.stageId)))return '本版图稿信息不全，请开单员核对。'
  if(!checked.value)return '请刻模人员先对照本版图稿核实模具。'
  if(reuse)return reason.value.trim()?'':'请填写旧模核验结果。'
  if(!sets.value.length)return photos.value.length?'请为已完成的模具选择本次照片。':'请先添加本人本轮拍摄的模具照片。'
  if(new Set(sets.value.map(row=>row.photoId)).size!==sets.value.length)return '各套模具请使用不同照片。'
  if(!sets.value.every(row=>Number.isSafeInteger(row.photoId) && photos.value.some(p=>Number(p.photoId)===row.photoId)))
    return '照片已变化，请重新选择本次模具照片。'
  return ''
})
async function save(usable) {
  if(problem.value || busy.value || (props.readonly && !pending.value))return
  busy.value=true
  emit('busy',true)
  error.value=''
  try {
    if(!pending.value) {
      const actual=sets.value.length
      const decision=usable?'确认复用原模':'确认转新刻'
      const detail=reuse ? decision+' · '+reason.value.trim()
        : sets.value.map(s=>'第 '+s.setNo+' 套 · 照片 #'+s.photoId).join('，')
      const confirmed=await reviewBatch({
        stage:reuse?'旧模核验':'刻模报工',
        rows:[{serialNo:order.serialNo,imageUrl:props.thumbnail,batch:'第 '+order.attemptNo+' 轮',
          expected:order.mouldCount-reported.length,expectedLabel:'待完成',actual:reuse?undefined:actual,unit:'套',
          detail:'图号 '+(order.designNo || '待核对')+' · 第 '+order.revision+' 版黑白稿 #'+order.artworkId+
            ' · '+props.instructions+' · '+detail}],
        warnings:[order.mouldReturnReason, !reuse && actual+reported.length<order.mouldCount
          ? '本次提交后仍有 '+(order.mouldCount-reported.length-actual)+' 套待完成。' : ''].filter(Boolean),
        action:reuse?decision:'确认提交本批 '+actual+' 套'
      })
      if(!confirmed || !active || session.user?.userId!==actor)return
      journal.prepare(endpoint+(reuse?'reuse':'sets'),{
        orderNo:order.orderNo,serialNo:order.serialNo,stageId:Number(order.stageId),attemptNo:order.attemptNo,
        flowVersion:order.flowVersion,artworkId:order.artworkId,reviewVersion:order.reviewVersion,checked:true,
        ...(reuse?{usable,reason:reason.value.trim()}:{sets:sets.value})
      })
    }
    const record=journal.read()
    if(!record || ![endpoint+'sets',endpoint+'reuse'].includes(record.url) || record.method)
      throw new Error('本机模具核验记录不符，请重新核对工单。')
    const {data}=await journal.send(api,({data})=>{
      if(data?.operationId!==record.body.operationId || String(data.workorderId)!==String(order.workorderId)
        || typeof data.completed!=='boolean') throw new Error('模具回执未确认，请重试原操作。')
    })
    draft.clear()
    emit('saved',data.completed?'模具已核实齐套，已完成刻模。':record.url.endsWith('reuse')?'原模不可用，请按本版图稿重新刻模。':'本次模具已记录，请补齐其余套数。')
  } catch(e) {
    error.value=e.message
    if(e.code===409)emit('saved',e.message)
  } finally {
    pending.value=journal.read()
    busy.value=false
    emit('busy',false)
  }
}
</script>

<template>
  <section class="mould-sets">
    <h2>第 {{order.revision}} 版 · 黑白稿 #{{order.artworkId}}</h2>
    <strong v-if="order.reuseStatus==='APPROVED'">旧模已核实可用</strong>
    <strong v-else-if="reuse">核验原单 #{{order.sourceOrderId}} 的模具 · 需要 {{order.mouldCount}} 套</strong>
    <strong v-else>已完成 {{reported.length}} / {{order.mouldCount}} 套</strong>
    <span v-if="!reuse && !readonly">待完成 {{ order.mouldCount-reported.length }} 套 · 本次选中 {{ sets.length }} 套</span>
    <p v-if="order.reuseReason">旧模核验结果　{{order.reuseReason}}</p>
    <p v-if="reported.length">{{reported.map(row=>'第 '+row.setNo+' 套 · 照片 #'+row.photoId).join('，')}}</p>
    <template v-if="!readonly || pending">
      <fieldset v-if="!pending" :disabled="!!wait">
        <label class="check"><input v-model="checked" type="checkbox">已对照本版图稿核实模具</label>
        <label v-if="reuse">旧模核验结果<textarea v-model="reason" rows="2" maxlength="500"/></label>
        <span v-else-if="single">{{photos.length ? '已选用本次上传的模具照片' : '上传 1 张模具照片即可'}}</span>
        <template v-else>
          <small>请逐套选择本轮实拍照片。返回或刷新后需重新选择。</small>
          <label v-for="no in numbers" :key="no">第 {{no}} 套模具照片
            <select :value="selected[no] || ''" @change="selected[no]=$event.target.value" :aria-label="'第 '+no+' 套模具照片'">
              <option value="">本次未完成</option>
              <option v-for="photo in photos" :key="photo.photoId" :value="photo.photoId">
                #{{photo.photoId}} · {{mouldPhotoLabel(photo.slot)}} {{photo.remark || photo.originalName}}
              </option>
            </select>
          </label>
          <div v-if="order.mouldCount>size" class="row">
            <button v-if="page>1" @click="page--">上一页</button>
            <span>{{page}} / {{Math.ceil(order.mouldCount/size)}}</span>
            <button v-if="page*size<order.mouldCount" @click="page++">下一页</button>
          </div>
        </template>
      </fieldset>
      <small class="action-reason" v-if="problem || pending">{{problem || '结果待确认，请重试上次提交。'}}</small>
      <button v-if="pending" :disabled="!!wait" @click="save()">重试原模具核验</button>
      <div v-else-if="reuse" class="row">
        <button :disabled="!!problem" @click="save(false)">原模不可用，转新刻</button>
        <button class="main" :disabled="!!problem" @click="save(true)">原模可用，确认复用</button>
      </div>
      <button v-else class="main" :disabled="!!problem" @click="save()">提交本次模具</button>
      <small class="action-reason" role="alert" v-if="draft.warning">{{draft.warning}}</small>
      <p role="alert" v-if="error">{{error}}</p>
    </template>
  </section>
</template>

<style scoped>
.mould-sets { padding:12px; border:1px solid #cbded3; border-radius:7px; background:#fff; overflow-wrap:anywhere }
.mould-sets,fieldset,label { display:grid; gap:8px; min-width:0 }
h2,p,fieldset { margin:0 }
h2 { font-size:16px }
fieldset { border:0; padding:0 }
button,select,textarea { border:1px solid #bed2c7; font:inherit; padding:8px; background:#fff; min-width:0; border-radius:6px; min-height:42px; color:#1d513e }
button.main { color:white; background:#145c48 }
:disabled { opacity:.55 }
.row,.check { display:flex; flex-wrap:wrap; align-items:center; gap:8px; min-height:42px }
.check input { width:18px; height:18px; accent-color:#145c48 }
[role=alert] { color:#a02f20 }
</style>
