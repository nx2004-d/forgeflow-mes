<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { alertRequest,alertActions } from '../workshop-alerts'
import { formatMinute } from '../format-minute'

const props=defineProps({action:String,row:Object,policies:Array,saving:Boolean,pending:Object,error:String})
const emit=defineEmits(['close','save','retry'])
const code=ref('')
const target=computed(()=>props.action==='policy'?props.policies.find(p=>p.code===code.value):props.row)
const limits={operatorMinutes:'操作员分钟',departmentMinutes:'部门主管分钟',chiefMinutes:'总主管分钟'}
const draft=reactive({reason:'',reset:false,dueAt:props.row?.dueAt?formatMinute(props.row.dueAt).replace(' ','T'):''})
watch(code,()=>{
  for(const key in limits)draft[key]=target.value?.[key]??''
  draft.reason=''
})
const problem=computed(()=>{
  if(props.saving)return '正在保存，请勿重复提交。'
  if(props.pending)return '上次提交结果尚未确认，请重试原操作。'
  if(!target.value)return '请选择要设置时限的工序。'
  try{alertRequest(props.action,target.value,draft);return ''}catch(e){return e.message}
})
function submit(){
  if(!problem.value)emit('save',alertRequest(props.action,target.value,draft))
}
</script>
<template>
  <el-dialog :model-value="true" :title="alertActions[action]" width="min(94vw, 480px)" align-center append-to-body
    :close-on-click-modal="false" :show-close="!saving" :close-on-press-escape="!saving" @close="emit('close')">
    <form class="alert-editor" novalidate @submit.prevent="submit">
      <fieldset :disabled="saving||!!pending">
        <template v-if="action==='policy'">
          <label>工序<select v-model="code" aria-label="工序">
            <option value="">请选择</option>
            <option v-for="p in policies" :key="p.code" :value="p.code">{{p.name}}</option>
          </select></label>
          <p>从工序开始计时，请依次填写提醒操作员、部门主管和生产总主管的累计分钟数。</p>
          <div class="limits"><label v-for="(text,key) in limits" :key="key">{{text}}
            <input v-model.trim="draft[key]" :aria-label="text" inputmode="numeric" maxlength="10">
          </label></div>
        </template>
        <template v-else>
          <strong>#{{row.serialNo}} · {{row.name}} <span v-if="row.attemptNo">· 第 {{row.attemptNo}} 轮</span></strong>
          <template v-if="action==='deadline'">
            <label v-if="!draft.reset">预计完成时间（北京时间）
              <input type="datetime-local" v-model="draft.dueAt" aria-label="预计完成时间">
            </label>
            <label class="reset"><input type="checkbox" v-model="draft.reset">恢复默认时限</label>
          </template>
          <p v-else-if="action==='pause'">将暂停本单所有生产批次。异常等待和交期继续计算。</p>
          <p v-else>仅恢复本次整单暂停，个人暂停和待审批事项仍需分别处理。</p>
        </template>
        <label>原因<textarea v-model="draft.reason" rows="2" maxlength="300" aria-label="原因" placeholder="请说明本次调整原因"></textarea></label>
      </fieldset>
      <p v-if="error" role="alert" class="action-reason">{{error}}</p>
      <p v-if="problem" class="action-reason" role="status">{{problem}}</p>
      <div class="actions">
        <button type="button" :disabled="saving" @click="emit('close')">返回</button>
        <button v-if="pending&&!saving" class="primary" type="button" @click="emit('retry')">重试原操作</button>
        <button v-else class="primary" type="submit" :disabled="!!problem">确认保存</button>
      </div>
    </form>
  </el-dialog>
</template>
<style scoped>
.alert-editor { max-height:calc(92dvh - 78px); overflow:auto; padding:0 3px; font-size:15px; color:#1e4239; scroll-padding-block:8px 62px }
fieldset,label { display:grid; gap:10px; min-width:0; margin:0; padding:0; border:none }
label { gap:5px }
.limits,.actions { display:grid; gap:8px; grid-template-columns:repeat(3,minmax(0,1fr)) }
.limits label { font-size:13px }
p { margin:4px 0; line-height:1.5; font-size:14px }
input,select,textarea,button { min-width:0; box-sizing:border-box; width:100%; border:1px solid #bcd0c8; background:#fff; padding:8px; border-radius:7px; color:inherit; font:inherit; min-height:42px }
.reset { display:flex; align-items:center; min-height:38px }
.reset input { width:20px; min-height:20px; accent-color:#155d48 }
.actions { position:sticky; bottom:0; padding:8px 0 2px; background:white; grid-template-columns:1fr 2fr }
button { cursor:pointer }
.primary { background:#135d47; color:#fff }
button:disabled { opacity:.55; cursor:default }
.action-reason { color:#a23123; font-size:13px; margin:8px 0 }
</style>
