<script setup>
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../api'
import { grantChanges, ids, sameIds } from '../staff-directory'

const props=defineProps({catalog:{type:Object,required:true},detail:{type:Object,required:true},activeWorkshops:{type:Array,required:true},employee:{type:Object,default:null}})
const emit=defineEmits(['close','saved'])
const employee=props.employee
const originalRoles=ids(employee?.roleIds), originalWorkshops=ids(employee?.workshopIds)
const visible=ref(true), saving=ref(false), confirming=ref(false), error=ref('')
const form=reactive(employee?{...props.detail.data,userId:employee.userId,userName:employee.userName,nickName:employee.nickName,status:employee.status,roleIds:originalRoles.slice(),postIds:props.detail.postIds||[],productionDeptIds:originalWorkshops.slice()}
  :{userName:'',nickName:'',password:'',status:'0',roleIds:[],postIds:[],productionDeptIds:[]})
if(employee)delete form.password

// The advanced editor uses the system user role candidates, including eligible
// administrative roles. The ordinary employee template policy is intentionally stricter.
const roleItems=[]
for(const role of props.detail.roles||[]){
  const id=String(role.roleId), meta=props.catalog.roles.find(item=>String(item.id)===id)
  if(id==='1')continue
  const enabled=role.status==='0'&&role.delFlag!=='2'&&meta?.enabled!==false
  roleItems.push({id,name:role.roleName||meta?.name||`角色 ${id}`,key:role.roleKey||meta?.key,categoryCode:meta?.categoryCode||'OTHER',enabled,selectable:enabled})
}
for(const [index,id] of originalRoles.entries())if(!roleItems.some(item=>item.id===id)){
  const meta=props.catalog.roles.find(item=>String(item.id)===id)
  roleItems.push({id,name:meta?.name||employee?.roleNames?.[index]||`历史角色 ${id}`,key:meta?.key,categoryCode:meta?.categoryCode||'OTHER',enabled:meta?.enabled===true,selectable:false})
}
const workshopItems=props.activeWorkshops.map(item=>({id:String(item.workshopId),name:item.workshopName,enabled:true,selectable:true}))
for(const [index,id] of originalWorkshops.entries())if(!workshopItems.some(item=>item.id===id)){
  const meta=props.catalog.workshops.find(item=>String(item.id)===id)
  workshopItems.push({id,name:meta?.name||employee?.productionDeptNames?.[index]||`历史工序 ${id}`,enabled:false,selectable:false})
}
const changes=computed(()=>grantChanges({roles:roleItems,workshops:workshopItems},originalRoles,originalWorkshops,form.roleIds,form.productionDeptIds))
const changedRoles=computed(()=>!sameIds(originalRoles,form.roleIds))
const changedWorkshops=computed(()=>!sameIds(originalWorkshops,form.productionDeptIds))
const roleGroups=computed(()=>{
  const groups=new Map(props.catalog.roleCategories.filter(item=>item.code!=='NONE').map(item=>[item.code,{code:item.code,name:item.name,items:[]}]))
  for(const role of roleItems){
    if(!groups.has(role.categoryCode))groups.set(role.categoryCode,{code:role.categoryCode,name:'其他角色',items:[]})
    groups.get(role.categoryCode).items.push(role)
  }
  return [...groups.values()].filter(group=>group.items.length)
})
const openGroups=ref(new Set(roleItems.filter(item=>originalRoles.includes(item.id)).map(item=>item.categoryCode)))
const scopeOpen=ref(false)
const selectedRoles=computed(()=>roleItems.filter(item=>form.roleIds.includes(item.id)))
const selectedWorkshops=computed(()=>workshopItems.filter(item=>form.productionDeptIds.includes(item.id)))
function canSelect(item,original){return item.selectable||original.includes(item.id)}
function toggleGroup(code){const next=new Set(openGroups.value);if(next.has(code))next.delete(code);else next.add(code);openGroups.value=next}
function toggle(kind,item,checked){
  const original=kind==='role'?originalRoles:originalWorkshops
  const field=kind==='role'?'roleIds':'productionDeptIds'
  if(checked&&!canSelect(item,original))return
  form[field]=checked?[...new Set([...form[field],item.id])]:form[field].filter(id=>id!==item.id)
  error.value=''
}
const names=items=>items.map(item=>item.name).join('、')
function diffLines(){
  const {roles,workshops}=changes.value
  return [roles.added.length?'增加角色：'+names(roles.added):'',roles.removed.length?'取消角色：'+names(roles.removed):'',workshops.added.length?'增加工序：'+names(workshops.added):'',workshops.removed.length?'取消工序：'+names(workshops.removed):''].filter(Boolean)
}
function close(){if(!saving.value&&!confirming.value){form.password='';visible.value=false}}
function beforeClose(done){if(!saving.value&&!confirming.value){form.password='';done()}}
async function save(){
  if(saving.value||confirming.value)return
  error.value=''
  if(!form.userName?.trim()||!form.nickName?.trim()||(!employee&&(form.password.length<10||form.password.length>20))){error.value='请填写登录账号、姓名；初始密码须为10至20位。';return}
  if(!employee&&!/^[a-zA-Z0-9_][a-zA-Z0-9_.-]{1,29}$/.test(form.userName.trim())){error.value='登录账号须为2至30位字母、数字或常用连接符。';return}
  if(changedWorkshops.value&&selectedWorkshops.value.some(item=>!item.enabled)){
    error.value='生产工序分配发生变更，请先移除已停用或不可用的工序。仅修改角色时可保留原工序。';return
  }
  if(!employee||changedRoles.value||changedWorkshops.value){
    confirming.value=true
    const lines=diffLines()
    const explanation=lines.length?lines.join('；'):'未分配任何角色或生产工序。'
    try{await ElMessageBox.confirm(explanation+' 请核对实际授权范围，确认后立即保存。','确认保存员工授权',{type:'warning',confirmButtonText:'确认保存',cancelButtonText:'继续编辑'})}
    catch{confirming.value=false;return}
    confirming.value=false
  }
  const body={...form,userName:employee?employee.userName:form.userName.trim(),nickName:form.nickName.trim(),roleIds:form.roleIds.map(Number),postIds:[...(form.postIds||[])]}
  if(employee){
    delete body.password
    // Retaining the original set also preserves primary scope and historical assignment metadata.
    if(!changedWorkshops.value)delete body.productionDeptIds
  }
  if(body.productionDeptIds){
    const ordered=[...originalWorkshops.filter(id=>form.productionDeptIds.includes(id)),...form.productionDeptIds.filter(id=>!originalWorkshops.includes(id))]
    body.productionDeptIds=ordered.map(Number)
  }
  saving.value=true
  try{
    if(employee){
      const {data}=await api('/mes/staff/employees/'+employee.userId)
      if(data.version!==employee.version){error.value='员工资料或实际授权已变化，请取消后重新打开，核对最新数据。';return}
    }
    await api('/system/user',{method:employee?'PUT':'POST',body})
    form.password='';visible.value=false
    ElMessage.success('员工实际授权已保存，请让员工重新登录')
    emit('saved')
  }catch(e){error.value=e.message}
  finally{saving.value=false}
}
</script>
<template>
  <el-dialog v-model="visible" class="staff-dialog directory-dialog staff-advanced-dialog" :title="employee?'编辑员工与授权':'新增员工'" width="720px" :close-on-click-modal="false" :before-close="beforeClose" @closed="emit('close')">
    <form class="staff-form" @submit.prevent="save">
      <div class="staff-form-grid">
        <label>登录账号 <em>*</em><input v-model="form.userName" aria-label="登录账号" maxlength="30" :readonly="!!employee" required /></label>
        <label>姓名 <em>*</em><input v-model="form.nickName" aria-label="姓名" maxlength="30" required /></label>
        <label v-if="!employee" class="staff-full-field">初始密码 <em>*</em><input v-model="form.password" type="password" aria-label="初始密码" placeholder="10 至 20 位" autocomplete="new-password" minlength="10" maxlength="20" required /></label>
      </div>
      <p v-if="employee" class="staff-hint">修改登录账号或重置密码，请在部门与员工页面打开员工编辑。</p>
      <section class="staff-perm-block staff-advanced-role-section">
        <header class="staff-perm-heading"><h3>实际角色</h3><small>已选 {{selectedRoles.length}} 个</small></header>
        <div class="staff-chip-group staff-selected-grants" aria-label="已选角色"><span v-for="item in selectedRoles" :key="item.id" class="staff-chip" :class="{inactive:!item.selectable}">{{item.name}}{{item.selectable?'':'（历史或受限）'}}</span><small v-if="!selectedRoles.length">尚未分配角色</small></div>
        <p class="staff-hint">展开分类即可增减角色。跨分类选择会保留在上方已选角色中。</p>
        <div v-for="group in roleGroups" :key="group.code" class="staff-advanced-role-group">
          <button type="button" class="staff-role-group-toggle" :aria-expanded="openGroups.has(group.code)" @click="toggleGroup(group.code)"><span>{{group.name}}</span><small>已选 {{group.items.filter(item=>form.roleIds.includes(item.id)).length}} / {{group.items.length}}</small><span aria-hidden="true">{{openGroups.has(group.code)?'⌃':'⌄'}}</span></button>
          <div v-if="openGroups.has(group.code)" class="staff-advanced-group-items">
            <label v-for="item in group.items" :key="item.id" class="staff-check staff-role-check"><input type="checkbox" :checked="form.roleIds.includes(item.id)" :disabled="!canSelect(item,originalRoles)" @change="toggle('role',item,$event.target.checked)"/><span><strong>{{item.name}}</strong><small v-if="!item.selectable" class="action-reason">{{originalRoles.includes(item.id)?'历史授权，可保留或取消':'已停用或不可授权'}}</small></span></label>
          </div>
        </div>
      </section>
      <section class="staff-perm-block staff-advanced-scope-section">
        <header class="staff-perm-heading"><h3>生产工序</h3><button class="staff-link" type="button" :aria-expanded="scopeOpen" @click="scopeOpen=!scopeOpen">{{scopeOpen?'收起工序':'编辑工序'}}</button></header>
        <div class="staff-chip-group staff-selected-grants" aria-label="已选工序"><span v-for="item in selectedWorkshops" :key="item.id" class="staff-chip" :class="{inactive:!item.enabled}">{{item.name}}{{item.enabled?'':'（已停用或历史）'}}</span><small v-if="!selectedWorkshops.length">尚未分配工序</small></div>
        <div v-if="scopeOpen" class="staff-check-grid staff-advanced-group-items">
          <label v-for="item in workshopItems" :key="item.id" class="staff-check"><input type="checkbox" :checked="form.productionDeptIds.includes(item.id)" :disabled="!canSelect(item,originalWorkshops)" @change="toggle('workshop',item,$event.target.checked)"/><span>{{item.name}}<small v-if="!item.enabled" class="action-reason">（历史或停用）</small></span></label>
        </div>
        <p v-if="selectedWorkshops.some(item=>!item.enabled)" class="staff-hint">原有停用工序可原样保留；如果变更工序范围，需取消停用工序。</p>
      </section>
      <div v-if="changedRoles||changedWorkshops" class="staff-note change-summary" aria-live="polite"><strong>本次授权变更</strong><p v-for="line in diffLines()" :key="line">{{line}}</p></div>
      <p class="staff-hint">员工原有岗位和组织资料随现有记录保留。调整实际角色或工序后，员工需重新登录，岗位默认配置仍由部门与员工维护。</p>
      <div class="staff-status-line"><span>账号状态</span><el-switch v-model="form.status" active-value="0" inactive-value="1" active-text="启用" inactive-text="停用" aria-label="账号状态" /></div>
      <el-alert v-if="error" :title="error" type="error" :closable="false" />
    </form>
    <template #footer><small v-if="saving||confirming" class="action-reason" role="status">{{saving?'正在保存员工，请等待结果。':'请先确认本次授权变更。'}}</small><small v-else class="staff-dialog-hint">授权即时保存，员工需重新登录。</small><div class="staff-dialog-buttons"><el-button :disabled="saving||confirming" @click="close">取消</el-button><el-button type="primary" :loading="saving" :disabled="confirming" @click="save">保存员工</el-button></div></template>
  </el-dialog>
</template>
