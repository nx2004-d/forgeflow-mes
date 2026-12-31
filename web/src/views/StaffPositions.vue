<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Folder } from '@element-plus/icons-vue'
import { useRoute, useRouter, onBeforeRouteLeave } from 'vue-router'
import { useMobile } from '../use-mobile'
import { api } from '../api'
import StaffAuthorization from '../components/StaffAuthorization.vue'
import { ids, sameIds, grantChanges, namedMembers, modeLabel, useStaffCatalog } from '../staff-directory'
import '../styles/staff-directory.css'

const route=useRoute(),router=useRouter(),mobile=useMobile()
const { catalog, catalogBusy, catalogError, catalogReady, loadCatalog } = useStaffCatalog()
const departmentCode=ref(''), chosen=ref(''), form=ref(null), original=ref(null), positionDetails=ref(false), positionSearch=ref('')
const saving=ref(false), error=ref(''), previewBusy=ref(false), previewError=ref('')
const previewDialog=ref(false), previewRows=ref([])
let previewSequence=0
const departments=computed(()=>catalog.value.departments)
const templates=computed(()=>catalog.value.templates.filter(item=>item.departmentCode===departmentCode.value))
const visibleTemplates=computed(()=>templates.value.filter(item=>item.name.toLowerCase().includes(positionSearch.value.trim().toLowerCase())))
const selectedDepartment=computed(()=>departments.value.find(item=>item.code===departmentCode.value))
const changed=computed(()=>{
  if(!form.value)return false
  if(!original.value)return true
  return form.value.name!==original.value.name || form.value.enabled!==original.value.enabled ||
    !sameIds(form.value.roleIds,original.value.roleIds)||!sameIds(form.value.workshopIds,original.value.workshopIds)
})
const previewChanged=computed(()=>previewRows.value.filter(row=>row.changed).length)
function abandon(){
  ++previewSequence;previewBusy.value=false;previewDialog.value=false;previewRows.value=[];previewError.value=''
}
function bodyFor(template){
  return {id:template.id,departmentCode:template.departmentCode,name:template.name,enabled:template.enabled,
    roleIds:ids(template.roleIds),workshopIds:ids(template.workshopIds),version:template.version,employeeCount:template.employeeCount}
}
function assign(template){
  abandon();error.value=''
  original.value=template?bodyFor(template):null
  form.value=template?bodyFor(template):null
  chosen.value=template?String(template.id):''
  positionDetails.value=!template
}
async function mayDiscard(){
  if(saving.value)return false
  if(!changed.value)return true
  try{await ElMessageBox.confirm('当前岗位修改尚未保存，确定放弃吗？','未保存修改',{confirmButtonText:'放弃修改',cancelButtonText:'继续编辑',type:'warning'});return true}
  catch{return false}
}
async function selectDepartment(code,force=false){
  if(!force&&departmentCode.value===code)return
  if(!force&&!await mayDiscard())return false
  departmentCode.value=code
  positionSearch.value=''
  assign(templates.value.find(item=>item.enabled)||templates.value[0])
}
async function selectTemplate(id){
  if(chosen.value===String(id))return
  if(!await mayDiscard())return false
  assign(templates.value.find(item=>String(item.id)===String(id)))
}
async function newTemplate(){
  if(!departmentCode.value||!selectedDepartment.value?.enabled){error.value='请选择一个启用的部门。';return}
  if(!await mayDiscard())return
  assign(null)
  form.value={id:null,departmentCode:departmentCode.value,name:'',enabled:true,roleIds:[],workshopIds:[],employeeCount:0}
}
function cancel(){
  if(saving.value)return
  if(original.value)assign(catalog.value.templates.find(item=>String(item.id)===String(original.value.id)))
  else assign(templates.value.find(item=>item.enabled)||templates.value[0])
}
function currentBody(){
  const value=form.value
  return {departmentCode:value.departmentCode,name:value.name.trim(),enabled:value.enabled,
    roleIds:value.roleIds.slice(),workshopIds:value.workshopIds.slice(),...(value.id==null?{}:{version:value.version})}
}
function validate(disabling=false){
  if(!form.value?.name.trim()){error.value='请输入岗位名称。';return false}
  if(disabling&&original.value&&!form.value.enabled && sameIds(original.value.roleIds,form.value.roleIds)&&sameIds(original.value.workshopIds,form.value.workshopIds))return true
  if(namedMembers(catalog.value.roles,form.value.roleIds,'角色').some(item=>!item.enabled||!item.selectable) ||
    namedMembers(catalog.value.workshops,form.value.workshopIds,'工序').some(item=>!item.enabled)){
    error.value='所选角色或生产工序包含不可用项，请核对后保存。';return false
  }
  if(!form.value.roleIds.length){error.value='请至少分配一个角色权限组。';return false}
  return true
}
async function save(){
  if(saving.value||!form.value)return
  error.value=''
  if(!validate(true))return
  const existing=form.value.id, body=currentBody()
  saving.value=true
  try{
    const result=await api(existing==null?'/mes/staff/templates':'/mes/staff/templates/'+existing,{method:existing==null?'POST':'PUT',body})
    ElMessage.success('岗位模板已保存，已有员工需单独确认应用')
    if(await loadCatalog()){
      const next=templates.value.find(item=>String(item.id)===String(result.data?.id??existing))
        ||templates.value.find(item=>item.name===body.name)
      assign(next)
    } else assign(null)
  }catch(e){error.value=e.code===409?e.message+'。请核对未保存内容后重新加载岗位模板。':e.message}finally{saving.value=false}
}
async function preview(){
  if(form.value?.id==null||previewBusy.value)return
  error.value=''
  if(!validate())return
  const current=++previewSequence
  const body={roleIds:form.value.roleIds.slice(),workshopIds:form.value.workshopIds.slice(),version:form.value.version}
  previewBusy.value=true;previewError.value='';previewRows.value=[];previewDialog.value=true
  try{
    const {data}=await api('/mes/staff/templates/'+form.value.id+'/preview',{method:'POST',body})
    if(current===previewSequence)previewRows.value=data.rows||[]
  }catch(e){if(current===previewSequence)previewError.value=e.message}
  finally{if(current===previewSequence)previewBusy.value=false}
}
function getDiff(row){
  return grantChanges(catalog.value,row.roleIds,row.workshopIds,form.value?.roleIds,form.value?.workshopIds)
}
function diffText(item){
  const names=list=>list.map(value=>value.name).join('、')
  return [
    item.roles.added.length?'增加角色 '+names(item.roles.added):'',
    item.roles.removed.length?'取消角色 '+names(item.roles.removed):'',
    item.workshops.added.length?'增加工序 '+names(item.workshops.added):'',
    item.workshops.removed.length?'取消工序 '+names(item.workshops.removed):''
  ].filter(Boolean).join('；')||'授权一致'
}
async function viewPeople(){
  if(!await mayDiscard())return
  assign(original.value?catalog.value.templates.find(item=>String(item.id)===String(original.value.id)):null)
  router.push({name:'users',query:{department:departmentCode.value,...(chosen.value?{template:chosen.value}:{})}})
}
async function refresh(){
  if(await loadCatalog()){
    const preferred=departments.value.find(item=>item.code===route.query.department)||departments.value.find(item=>item.enabled)||departments.value[0]
    if(preferred)await selectDepartment(preferred.code,true)
  }
}
async function reloadTemplate(){
  if(await mayDiscard()){
    const current=chosen.value
    if(await loadCatalog())assign(templates.value.find(item=>String(item.id)===current)||templates.value[0])
  }
}
async function chooseDepartmentFromSelect(event){
  if(await selectDepartment(event.target.value)===false)event.target.value=departmentCode.value
}
async function chooseTemplateFromSelect(event){
  if(await selectTemplate(event.target.value)===false)event.target.value=chosen.value
}
onMounted(refresh)
onBeforeRouteLeave(async()=>await mayDiscard())
watch(()=>form.value && [form.value.roleIds,form.value.workshopIds],()=>{
  if(previewDialog.value)abandon()
},{deep:true})
</script>
<template>
  <div class="management-page staff-page">
    <Teleport defer to="#management-header"><div class="management-heading"><h1>岗位默认权限</h1><el-button v-if="catalogReady&&!mobile" @click="newTemplate">＋ 新增岗位</el-button></div></Teleport>
    <div class="staff-intro-row"><p class="management-intro">设置新员工默认获得的角色权限及可操作工序。</p><router-link to="/users" class="staff-link">返回部门与员工 ›</router-link></div>
    <p v-if="catalogBusy" role="status" class="action-reason">正在读取岗位模板，请等待。</p>
    <el-alert v-if="catalogError" :title="catalogError" type="error" :closable="false"><el-button link @click="refresh">重新加载</el-button></el-alert>
    <div v-if="catalogReady" class="staff-split">
      <aside v-if="!mobile" class="staff-department-nav" aria-label="岗位模板">
        <div class="staff-dept-heading"><strong>选择岗位</strong></div>
        <select :value="departmentCode" aria-label="部门筛选" @change="chooseDepartmentFromSelect"><option v-for="item in departments" :key="item.code" :value="item.code">{{item.name}}{{item.enabled?'':'（停用）'}}</option></select>
        <label class="staff-position-search"><input v-model="positionSearch" aria-label="搜索岗位" placeholder="搜索岗位名称" /></label><div class="staff-dept-group"><small>{{selectedDepartment?.name}} · {{visibleTemplates.length}} 个岗位</small>
          <button v-for="item in visibleTemplates" :key="item.id" type="button" class="staff-dept-row" :class="{selected:chosen===String(item.id)}" :aria-pressed="chosen===String(item.id)" @click="selectTemplate(item.id)"><Folder/><span>{{item.name}}{{item.enabled?'':'（停用）'}}</span><small class="staff-dept-count">{{item.employeeCount}} 人</small></button>
        </div>
      </aside>
      <section class="staff-main staff-position-main">
        <div v-if="mobile" class="staff-mobile-selectors"><select :value="departmentCode" aria-label="部门筛选" @change="chooseDepartmentFromSelect"><option v-for="item in departments" :key="item.code" :value="item.code">{{item.name}}{{item.enabled?'':'（停用）'}}</option></select>
          <select :value="chosen" aria-label="岗位筛选" @change="chooseTemplateFromSelect"><option value="">{{form?.id==null&&form?'新增岗位':'请选择岗位'}}</option><option v-for="item in templates" :key="item.id" :value="String(item.id)">{{item.name}}{{item.enabled?'':'（停用）'}}</option></select><el-button @click="newTemplate">＋ 新增</el-button>
        </div>
        <template v-if="form">
          <div class="staff-pane-heading"><div><h2>{{form.id==null?'新增岗位':original?.name}} <span v-if="form.id!=null" class="staff-pill" :class="{inactive:!form.enabled}">{{form.enabled?'启用':'停用'}}</span></h2><p class="staff-hint">所属部门　{{selectedDepartment?.name}} <template v-if="form.id!=null">· 关联员工 {{form.employeeCount}} 人</template></p></div><div class="staff-heading-actions"><el-button v-if="form.id!=null" :aria-expanded="positionDetails" @click="positionDetails=!positionDetails">岗位资料</el-button><el-button v-if="form.id!=null" @click="viewPeople">查看员工</el-button></div></div>

          <div v-if="form.id==null||positionDetails" class="staff-form-grid staff-position-fields">
            <label>岗位名称 <em>*</em><input v-model="form.name" maxlength="50" aria-label="岗位名称" /></label>
            <div class="staff-status-line"><span>岗位状态</span><el-switch v-model="form.enabled" active-text="启用" inactive-text="停用" aria-label="岗位状态" /></div>
          </div>
          <StaffAuthorization :catalog="catalog" :department-code="departmentCode" v-model:role-ids="form.roleIds" v-model:workshop-ids="form.workshopIds" editable />
          <el-alert v-if="error" :title="error" type="error" :closable="false"><el-button link @click="reloadTemplate">重新加载模板</el-button></el-alert>
          <div class="staff-policy">
            <span>已有员工保留当前授权，新员工使用默认配置</span><el-button v-if="form.id!=null" link type="primary" :loading="previewBusy" @click="preview">预览影响的 {{form.employeeCount}} 人 ›</el-button>
          </div>
          <p v-if="previewBusy" role="status" class="action-reason">正在预览权限差异，请等待。</p>
          <div class="staff-save-bar"><small v-if="saving" class="action-reason" role="status">正在保存岗位模板，请等待结果。</small><el-button @click="cancel">取消修改</el-button><el-button type="primary" :loading="saving" @click="save">保存岗位模板</el-button></div>
        </template>
        <template v-else><h2>暂无岗位</h2><p class="staff-note">为此部门建立岗位模板后，可在新增员工时选择。</p><el-button type="primary" @click="newTemplate">新增岗位</el-button><el-alert v-if="error" :title="error" type="error" :closable="false"/></template>
      </section>
    </div>
    <el-dialog v-model="previewDialog" class="staff-dialog directory-dialog" title="已有员工授权差异预览" width="720px" @closed="abandon">
      <div class="staff-note">此预览只比较现有授权与草拟的岗位模板。保存模板不会改变这些员工的授权。如需同步，请在模板保存后进入部门与员工页面，逐人选择使用岗位默认权限并保存。</div>
      <p v-if="previewBusy" class="action-reason" role="status">正在读取员工权限差异，请等待。</p>
      <el-alert v-if="previewError" :title="previewError" type="error" :closable="false"><el-button link @click="preview">重试</el-button></el-alert>
      <div v-else-if="!previewBusy" class="staff-preview-list"><p>关联 {{previewRows.length}} 人，授权有差异 {{previewChanged}} 人</p>
        <article v-for="row in previewRows" :key="row.userId"><div><strong>{{row.nickName}}</strong> <span class="staff-pill" :class="{custom:row.mode==='CUSTOM',inactive:row.mode==='LEGACY'}">{{modeLabel(row.mode)}}</span></div><small>{{diffText(getDiff(row))}}</small></article>
        <p v-if="!previewRows.length" class="staff-empty">暂无关联员工</p>
      </div>
      <template #footer><el-button @click="previewDialog=false">返回</el-button></template>
    </el-dialog>
  </div>
</template>
