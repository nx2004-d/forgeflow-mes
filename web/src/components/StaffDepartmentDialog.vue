<script setup>
import { reactive, ref, computed } from 'vue'
import { ElMessage } from 'element-plus'
import { api } from '../api'
const props=defineProps({department:{type:Object,default:null},catalog:{type:Object,required:true}})
const emit=defineEmits(['close','saved'])
const department=props.department
const visible=ref(true),saving=ref(false),error=ref('')
const form=reactive({code:department?.code||'',name:department?.name||'',enabled:department?.enabled??true,sort:department?.sort??120,workshopCodes:[...(department?.workshopCodes||[])]})
const workshopOptions=computed(()=>{
  const items=props.catalog.workshops.filter(item=>item.enabled||form.workshopCodes.includes(item.code))
  for(const code of form.workshopCodes) if(!items.some(item=>item.code===code))items.push({code,name:'不可用工序（'+code+'）',enabled:false})
  return items
})
function toggle(item,checked){
  if(checked&&!item.enabled)return
  form.workshopCodes=checked?[...new Set([...form.workshopCodes,item.code])]:form.workshopCodes.filter(code=>code!==item.code)
}
function beforeClose(done){if(!saving.value)done()}
async function save(){
  if(saving.value)return
  error.value=''
  if(!/^[A-Z][A-Z0-9_]{1,31}$/.test(form.code.trim())||form.code==='UNCLASSIFIED'||!form.name.trim()){
    error.value='请输入部门名称及部门标识（大写英文字母、数字和下划线，2–32 位）。';return
  }
  const body={...form,code:form.code.trim(),name:form.name.trim(),sort:Number(form.sort)}
  if(department)body.version=department.version
  saving.value=true
  try{
    await api(department?'/mes/staff/departments/'+encodeURIComponent(department.code):'/mes/staff/departments',{method:department?'PUT':'POST',body})
    visible.value=false;ElMessage.success('部门已保存');emit('saved')
  }catch(e){error.value=e.message}finally{saving.value=false}
}
</script>
<template>
  <el-dialog v-model="visible" class="staff-dialog directory-dialog" :title="department?'编辑部门':'新增部门'" width="540px" :before-close="beforeClose" :close-on-click-modal="false" @closed="emit('close')">
    <form class="staff-form" @submit.prevent="save">
      <div class="staff-form-grid">
        <label>部门名称 <em>*</em><input v-model="form.name" aria-label="部门名称" maxlength="64" /></label>
        <label>部门标识 <em>*</em><input v-model="form.code" aria-label="部门标识" placeholder="例如 PLATING" :readonly="!!department" maxlength="32" /></label>
        <label>显示顺序<input v-model.number="form.sort" aria-label="显示顺序" type="number" min="0" max="9999" /></label>
        <div class="staff-status-line"><span>部门状态</span><el-switch v-model="form.enabled" active-text="启用" inactive-text="停用" /></div>
      </div>
      <section class="staff-perm-block">
        <header class="staff-perm-heading"><h3>关联生产工序</h3><small>用于岗位模板的工序选择</small></header>
        <div class="staff-check-grid">
          <label v-for="item in workshopOptions" :key="item.code" class="staff-check"><input type="checkbox" :checked="form.workshopCodes.includes(item.code)" :disabled="!item.enabled&&!form.workshopCodes.includes(item.code)" @change="toggle(item,$event.target.checked)" />{{item.name}}<small v-if="!item.enabled" class="action-reason">（已停用，仅可取消）</small></label>
        </div>
        <p class="staff-hint">管理或业务部门可不关联生产工序。</p>
      </section>
      <div class="staff-note">部门分类不会改变订单生产路线及员工现有工序授权。</div>
      <el-alert v-if="error" :title="error" type="error" :closable="false" />
    </form>
    <template #footer><small v-if="saving" class="action-reason" role="status">正在保存部门，请等待结果。</small><div class="staff-dialog-buttons"><el-button @click="!saving&&(visible=false)">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存部门</el-button></div></template>
  </el-dialog>
</template>
