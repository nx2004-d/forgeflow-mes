<script setup>
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import { ids, grantChanges, namedMembers } from '../staff-directory'
import StaffAuthorization from './StaffAuthorization.vue'

const props = defineProps({
  catalog:{type:Object,required:true}, employee:{type:Object,default:null},
  initialDepartment:{type:String,default:''}
})
const emit = defineEmits(['close','saved','account-changed'])
const employee = props.employee
const originalRoleIds = ids(employee?.roleIds), originalWorkshopIds = ids(employee?.workshopIds)
const visible = ref(true), saving = ref(false), error = ref('')
const employeeVersion = ref(employee?.version)
const accountAction = ref(''), accountSaving = ref(false), accountError = ref('')
const accountDraft = reactive({userName:'',password:'',confirmPassword:''})
const validAccountName = value => /^[a-zA-Z0-9_][a-zA-Z0-9_.-]{1,29}$/.test(value)
const firstDept = props.catalog.departments.find(item => item.enabled && item.code === props.initialDepartment)
const initialTemplate = props.catalog.templates.find(item => item.enabled && item.departmentCode === firstDept?.code)
const form = reactive({
  userName:employee?.userName || '', nickName:employee?.nickName || '', password:'',
  status:employee?.status ?? '0',
  departmentCode:employee?.departmentCode || firstDept?.code || '',
  templateId:employee?.templateId == null ? (employee ? '' : String(initialTemplate?.id ?? '')) : String(employee.templateId),
  mode:employee?'KEEP':'DEFAULT',
  roleIds:employee ? originalRoleIds.slice() : ids(initialTemplate?.roleIds),
  workshopIds:employee ? originalWorkshopIds.slice() : ids(initialTemplate?.workshopIds)
})
const selectedDepartment = computed(() => props.catalog.departments.find(item => item.code === form.departmentCode))
const selectedTemplate = computed(() => props.catalog.templates.find(item => String(item.id) === form.templateId && item.departmentCode === form.departmentCode))
const departmentOptions = computed(() => {
  const list=props.catalog.departments.filter(item=>item.enabled || item.code===form.departmentCode)
  if(form.departmentCode && !list.some(item=>item.code===form.departmentCode)) list.push({code:form.departmentCode,name:'不可用部门（'+form.departmentCode+'）',enabled:false})
  return list
})
const templateOptions = computed(() => {
  const list=props.catalog.templates.filter(item=>item.departmentCode===form.departmentCode && (item.enabled || String(item.id)===form.templateId))
  if(form.templateId && !list.some(item=>String(item.id)===form.templateId)) list.push({id:form.templateId,name:'不可用岗位（'+form.templateId+'）',enabled:false})
  return list
})
const effectiveRoleIds = computed(()=>form.mode==='KEEP'?originalRoleIds:form.mode==='DEFAULT'?ids(selectedTemplate.value?.roleIds):form.roleIds)
const effectiveWorkshopIds = computed(()=>form.mode==='KEEP'?originalWorkshopIds:form.mode==='DEFAULT'?ids(selectedTemplate.value?.workshopIds):form.workshopIds)
const changes = computed(()=>employee && form.mode!=='KEEP' ? grantChanges(props.catalog,originalRoleIds,originalWorkshopIds,effectiveRoleIds.value,effectiveWorkshopIds.value) : null)
const changesExist = computed(()=>changes.value && [...Object.values(changes.value.roles),...Object.values(changes.value.workshops)].some(list=>list.length))
const baselineRoleIds = computed(()=>ids(selectedTemplate.value?.roleIds))
const baselineWorkshopIds = computed(()=>ids(selectedTemplate.value?.workshopIds))

function close() {
  if (!saving.value && !accountSaving.value) { cancelAccountAction();visible.value=false }
}
function beforeClose(done) {
  if (!saving.value && !accountSaving.value) { cancelAccountAction();done() }
}
function chooseDepartment() {
  form.templateId=''
  if(form.mode!=='KEEP') {
    form.templateId=String(props.catalog.templates.find(item=>item.enabled && item.departmentCode===form.departmentCode)?.id ?? '')
    applyTemplate()
  }
  error.value=''
}
function chooseTemplate() {
  if(form.mode!=='KEEP') applyTemplate()
  error.value=''
}
function applyTemplate() {
  form.roleIds=ids(selectedTemplate.value?.roleIds)
  form.workshopIds=ids(selectedTemplate.value?.workshopIds)
}
function setMode(value) {
  if(value==='CUSTOM') {
    // For an already customized or legacy employee, explicit custom mode begins with their real grants.
    // A new employee or a different position begins with that position's template.
    if(employee && form.mode==='KEEP' && (employee.templateId==null || String(employee.templateId)===form.templateId)) {
      form.roleIds=originalRoleIds.slice();form.workshopIds=originalWorkshopIds.slice()
    } else applyTemplate()
  } else if(value==='DEFAULT') applyTemplate()
  form.mode=value
  error.value=''
}
function names(items) { return items.map(item=>item.name).join('、') }

function clearAccountDraft() {
  accountDraft.userName=''
  accountDraft.password=''
  accountDraft.confirmPassword=''
  accountError.value=''
}
function openAccountAction(action) {
  if (!employee || saving.value || accountSaving.value) return
  clearAccountDraft()
  accountAction.value=action
  if (action==='rename') accountDraft.userName=form.userName
}
function cancelAccountAction() {
  if (accountSaving.value) return
  accountAction.value=''
  clearAccountDraft()
}
async function saveAccountAction() {
  if (!employee || !accountAction.value || saving.value || accountSaving.value) return
  accountError.value=''
  const action=accountAction.value
  const body={version:employeeVersion.value}
  if (action==='rename') {
    const userName=accountDraft.userName.trim()
    if (!validAccountName(userName)) { accountError.value='登录账号须为2至30位字母、数字或常用连接符。';return }
    if (userName===form.userName) { accountError.value='请输入新的登录账号。';return }
    body.userName=userName
  } else {
    if (accountDraft.password.length<10 || accountDraft.password.length>20) {
      accountError.value='新密码须为10至20位。';return
    }
    if (accountDraft.password!==accountDraft.confirmPassword) {
      accountError.value='两次输入的新密码不一致，请重新核对。';return
    }
    body.password=accountDraft.password
  }
  accountSaving.value=true
  try {
    const {data}=await api(`/mes/staff/employees/${employee.userId}/${action}`,{method:'POST',body})
    employeeVersion.value=data.version
    form.userName=data.userName
    accountAction.value=''
    clearAccountDraft()
    error.value=''
    emit('account-changed')
    ElMessage.success(action==='rename'?'登录账号已修改，请使用新账号重新登录':'密码已重置，请使用新密码重新登录')
  } catch (e) {
    const message=body.password ? e.message.split(body.password).join('******') : e.message
    accountError.value=e.code===409?message+'。若资料已被他人更新，请重新打开员工编辑后核对。':message
  } finally {
    // A submitted password must not persist in the editable fields, even when the request fails.
    accountDraft.password=''
    accountDraft.confirmPassword=''
    accountSaving.value=false
  }
}

async function save() {
  if (saving.value || accountSaving.value || accountAction.value) return
  error.value=''
  if (!form.nickName.trim() || !form.userName.trim() || (!employee && (form.password.length<10 || form.password.length>20))) {
    error.value='请填写姓名、登录账号；初始密码须为10至20位。';return
  }
  if (!employee && !validAccountName(form.userName.trim())) {
    error.value='登录账号须为2至30位字母、数字或常用连接符。';return
  }
  if(form.mode!=='KEEP') {
    if(!selectedDepartment.value?.enabled || !selectedTemplate.value?.enabled){error.value='请选择启用的部门及岗位。';return}
    if(!effectiveRoleIds.value.length){error.value='该授权方式至少需要一个有效角色权限组。';return}
    if(namedMembers(props.catalog.roles,effectiveRoleIds.value,'角色').some(item=>!item.enabled||!item.selectable)
      || namedMembers(props.catalog.workshops,effectiveWorkshopIds.value,'工序').some(item=>!item.enabled)) {
      error.value='当前授权含不可用角色或工序。请调整自定义授权，或保留原有权限。';return
    }
  }
  const body = {
    userName:form.userName.trim(), nickName:form.nickName.trim(), status:form.status,
    departmentCode:form.departmentCode||null, templateId:form.templateId||null, mode:form.mode
  }
  if (employee) body.version=employeeVersion.value
  else body.password=form.password
  if(form.mode!=='KEEP') body.templateVersion=selectedTemplate.value.version
  if(form.mode==='CUSTOM') {
    body.roleIds=form.roleIds.slice()
    body.workshopIds=form.workshopIds.slice()
  }
  saving.value=true
  try {
    await api(employee?'/mes/staff/employees/'+employee.userId:'/mes/staff/employees',{method:employee?'PUT':'POST',body})
    form.password=''
    visible.value=false
    ElMessage.success('员工资料已保存，权限变更请让员工重新登录')
    emit('saved')
  } catch (e) { error.value=e.code===409 ? e.message+'。如需重新提交，请取消后刷新列表并重新打开，核对最新授权。' : e.message }
  finally {saving.value=false}
}
</script>
<template>
  <el-dialog v-model="visible" class="staff-dialog directory-dialog" :class="{'staff-account-active':!!accountAction}" :title="employee?'编辑员工':'新增员工'" width="700px" :close-on-click-modal="false" :before-close="beforeClose" @closed="emit('close')">
    <form class="staff-form" @submit.prevent="save">
      <div class="staff-form-grid">
        <label>姓名 <em>*</em><input v-model="form.nickName" aria-label="姓名" maxlength="30" required /></label>
        <label>登录账号 <em>*</em><input v-model="form.userName" aria-label="登录账号" maxlength="30" :readonly="!!employee" required /></label>
        <section v-if="employee" class="staff-full-field staff-account-actions">
          <div class="staff-account-bar">
            <h3>账号安全</h3>
            <div class="staff-account-buttons">
              <el-button :disabled="saving||accountSaving||!!accountAction" :aria-describedby="saving||accountAction?'staff-account-blocked':undefined" @click="openAccountAction('rename')">修改登录账号</el-button>
              <el-button :disabled="saving||accountSaving||!!accountAction" :aria-describedby="saving||accountAction?'staff-account-blocked':undefined" @click="openAccountAction('reset-password')">重置密码</el-button>
            </div>
          </div>
          <small v-if="saving||accountAction" id="staff-account-blocked" class="action-reason">{{saving?'正在保存员工，请等待。':accountSaving?'正在提交账号修改，请等待。':'请先完成或取消当前账号操作。'}}</small>
          <div v-if="accountAction" class="staff-account-editor" role="region" :aria-label="accountAction==='rename'?'修改登录账号':'重置密码'">
            <p class="staff-hint">{{accountAction==='rename'?'确认修改后，员工需使用新的账号重新登录。':'确认重置后，员工需使用新的密码重新登录。'}} 此操作单独生效。</p>
            <div class="staff-form-grid">
              <label v-if="accountAction==='rename'" class="staff-full-field">新登录账号 <em>*</em><input v-model="accountDraft.userName" aria-label="新登录账号" autocomplete="off" maxlength="30" :disabled="accountSaving" :aria-describedby="accountSaving?'staff-account-submitting':undefined" @keydown.enter.stop.prevent="saveAccountAction" /></label>
              <template v-else>
                <label>新密码 <em>*</em><input v-model="accountDraft.password" type="password" aria-label="新密码" placeholder="10 至 20 位" autocomplete="new-password" maxlength="20" :disabled="accountSaving" :aria-describedby="accountSaving?'staff-account-submitting':undefined" @keydown.enter.stop.prevent="saveAccountAction" /></label>
                <label>确认新密码 <em>*</em><input v-model="accountDraft.confirmPassword" type="password" aria-label="确认新密码" autocomplete="new-password" maxlength="20" :disabled="accountSaving" :aria-describedby="accountSaving?'staff-account-submitting':undefined" @keydown.enter.stop.prevent="saveAccountAction" /></label>
              </template>
            </div>
            <el-alert v-if="accountError" :title="accountError" type="error" :closable="false" />
            <p v-if="accountSaving" id="staff-account-submitting" class="action-reason" role="status">正在保存账号安全设置，请等待结果。</p>
            <div class="staff-account-confirm"><el-button :disabled="accountSaving" :aria-describedby="accountSaving?'staff-account-submitting':undefined" @click="cancelAccountAction">取消</el-button><el-button type="primary" :loading="accountSaving" :aria-describedby="accountSaving?'staff-account-submitting':undefined" @click="saveAccountAction">{{accountAction==='rename'?'确认修改账号':'确认重置密码'}}</el-button></div>
          </div>
        </section>
        <label v-if="!employee" class="staff-full-field">初始密码 <em>*</em><input v-model="form.password" type="password" aria-label="初始密码" placeholder="10 至 20 位" autocomplete="new-password" minlength="10" maxlength="20" required /></label>
        <label>所属部门 <em v-if="form.mode!=='KEEP'">*</em><select v-model="form.departmentCode" aria-label="所属部门" @change="chooseDepartment"><option value="">未归类 / 请选择</option><option v-for="item in departmentOptions" :key="item.code" :value="item.code" :disabled="!item.enabled&&item.code!==form.departmentCode">{{item.name}}{{item.enabled?'':'（已停用）'}}</option></select></label>
        <label>工作岗位 <em v-if="form.mode!=='KEEP'">*</em><select v-model="form.templateId" aria-label="工作岗位" @change="chooseTemplate"><option value="">未分配岗位</option><option v-for="item in templateOptions" :key="item.id" :value="String(item.id)" :disabled="!item.enabled&&String(item.id)!==form.templateId">{{item.name}}{{item.enabled?'':'（已停用）'}}</option></select></label>
      </div>
      <h3 class="staff-section-title">权限分配</h3>
      <div class="staff-radio-group" role="radiogroup" aria-label="权限分配方式">
        <label v-if="employee"><input type="radio" name="staff-mode" :checked="form.mode==='KEEP'" @change="setMode('KEEP')" />保留当前授权</label>
        <label><input type="radio" name="staff-mode" :checked="form.mode==='DEFAULT'" @change="setMode('DEFAULT')" />使用岗位默认权限</label>
        <label><input type="radio" name="staff-mode" :checked="form.mode==='CUSTOM'" @change="setMode('CUSTOM')" />自定义权限</label>
        <button v-if="form.mode==='CUSTOM'" class="staff-link reset-default" type="button" @click="setMode('DEFAULT')">恢复岗位默认</button>
      </div>
      <p v-if="form.mode==='KEEP'" class="staff-note">当前角色与工序分配完整保留。归类、调整姓名和账号状态不会自动改变业务权限。</p>
      <p v-else-if="!selectedTemplate" class="staff-note">选择部门和工作岗位后显示该岗位的权限模板。</p>
      <StaffAuthorization v-else-if="form.mode==='CUSTOM'" :catalog="catalog" :department-code="form.departmentCode" v-model:role-ids="form.roleIds" v-model:workshop-ids="form.workshopIds"
        editable :role-baseline="baselineRoleIds" :workshop-baseline="baselineWorkshopIds" show-differences />
      <StaffAuthorization v-if="form.mode==='KEEP'||(form.mode==='DEFAULT'&&selectedTemplate)" :catalog="catalog" :department-code="form.departmentCode"
        :role-ids="effectiveRoleIds" :workshop-ids="effectiveWorkshopIds" />
      <div v-if="changesExist" class="staff-note change-summary" aria-live="polite">
        <strong>本次授权变更仅应用于该员工</strong>
        <p v-if="changes.roles.added.length">新增角色：{{names(changes.roles.added)}}</p>
        <p v-if="changes.roles.removed.length">取消角色：{{names(changes.roles.removed)}}</p>
        <p v-if="changes.workshops.added.length">新增工序：{{names(changes.workshops.added)}}</p>
        <p v-if="changes.workshops.removed.length">取消工序：{{names(changes.workshops.removed)}}</p>
      </div>
      <div class="staff-status-line"><span>账号状态</span><el-switch v-model="form.status" active-value="0" inactive-value="1" active-text="启用" inactive-text="停用" aria-label="账号状态" /></div>
      <el-alert v-if="error" :title="error" type="error" :closable="false" />
    </form>
    <template #footer>
      <span v-if="saving" class="action-reason" role="status">正在保存员工，请等待结果。</span>
      <span v-else-if="accountAction" class="action-reason staff-account-footer-reason" role="status">请先确认或取消账号操作，再保存员工资料。</span>
      <small v-else class="staff-dialog-hint">权限变更后员工需重新登录。</small>
      <div class="staff-dialog-buttons"><el-button :disabled="saving||accountSaving" @click="close">取消</el-button><el-button type="primary" :loading="saving" :disabled="!!accountAction||accountSaving" @click="save">保存员工</el-button></div>
    </template>
  </el-dialog>
</template>
