<script setup>
import { computed, ref } from 'vue'
import { ids, namedMembers, permissionLabel } from '../staff-directory'

const props = defineProps({
  catalog:{type:Object,required:true}, roleIds:{type:Array,default:()=>[]},
  workshopIds:{type:Array,default:()=>[]}, departmentCode:{type:String,default:''},
  editable:Boolean, roleBaseline:{type:Array,default:()=>[]}, workshopBaseline:{type:Array,default:()=>[]},
  showDifferences:Boolean
})
const emit = defineEmits(['update:roleIds','update:workshopIds'])
const extraRole = ref(''), extraWorkshop = ref('')
const selectedRoles = computed(() => ids(props.roleIds))
const selectedWorkshops = computed(() => ids(props.workshopIds))
const department = computed(() => props.catalog.departments.find(item => item.code === props.departmentCode))
const baseRoles = computed(() => props.catalog.templates.filter(item => item.departmentCode === props.departmentCode)
  .flatMap(item => ids(item.roleIds)))
const localRoles = computed(() => {
  const shown = new Set([...selectedRoles.value, ...ids(props.roleBaseline), ...baseRoles.value])
  return namedMembers(props.catalog.roles, [...shown], '角色')
})
const localWorkshops = computed(() => {
  const defaults = props.catalog.workshops.filter(item => (department.value?.workshopCodes || []).includes(item.code)).map(item=>String(item.id))
  return namedMembers(props.catalog.workshops, [...new Set([...defaults, ...selectedWorkshops.value, ...ids(props.workshopBaseline)])], '工序')
})
const roleOptions = computed(() => props.catalog.roles.filter(item => item.enabled && item.selectable && !localRoles.value.some(role => String(role.id)===String(item.id))))
const workshopOptions = computed(() => props.catalog.workshops.filter(item => item.enabled && !localWorkshops.value.some(workshop=>String(workshop.id)===String(item.id))))
const chosenRoles = computed(() => namedMembers(props.catalog.roles, selectedRoles.value, '角色'))
const chosenWorkshops = computed(() => namedMembers(props.catalog.workshops, selectedWorkshops.value,'工序'))

function toggle(kind, item, checked) {
  const key = String(item.id)
  const values = kind === 'role' ? selectedRoles.value : selectedWorkshops.value
  if (checked && (!item.enabled || (kind === 'role' && !item.selectable))) return
  emit(kind==='role'?'update:roleIds':'update:workshopIds', checked ? [...new Set([...values,key])] : values.filter(value=>value!==key))
}
function addRole() {
  const role = roleOptions.value.find(item=>String(item.id)===extraRole.value)
  if (role) toggle('role',role,true)
  extraRole.value=''
}
function addWorkshop() {
  const workshop = workshopOptions.value.find(item=>String(item.id)===extraWorkshop.value)
  if (workshop) toggle('workshop',workshop,true)
  extraWorkshop.value=''
}
function selected(kind,id) {
  return (kind==='role'?selectedRoles.value:selectedWorkshops.value).includes(String(id))
}
function marker(kind,id) {
  if (!props.showDifferences) return ''
  const baseline = ids(kind==='role'?props.roleBaseline:props.workshopBaseline)
  const active = selected(kind,id)
  if (baseline.includes(String(id)) && !active) return '个人取消'
  if (!baseline.includes(String(id)) && active) return '个人增加'
  return active ? '岗位默认' : ''
}
const permissionDescription = role => role.permissions?.length
  ? role.permissions.map(permissionLabel).join('、')
  : role.key==='route_department_review' ? '部门返工审批（按现有角色规则）' : '无单独菜单权限，实际访问范围由现有角色规则决定'
</script>
<template>
  <div v-if="!editable" class="staff-auth-preview">
    <div class="staff-auth-row">
      <strong>角色权限组</strong>
      <div>
        <div v-for="role in chosenRoles" :key="role.id" class="staff-preview-role">
          <span class="staff-chip" :class="{inactive:!role.enabled||!role.selectable}">{{ role.name }}<span v-if="!role.enabled">（已停用）</span><span v-else-if="!role.selectable">（不可新授权）</span></span>
          <small>{{ permissionDescription(role) }}</small>
        </div>
        <small v-if="!chosenRoles.length">未分配角色</small>
      </div>
    </div>
    <div class="staff-auth-row">
      <strong>生产工序范围</strong>
      <div class="staff-chip-group">
        <span v-for="item in chosenWorkshops" :key="item.id" class="staff-chip" :class="{inactive:!item.enabled}">{{item.name}}{{!item.enabled?'（已停用）':''}}</span>
        <small v-if="!chosenWorkshops.length">未分配生产工序</small>
      </div>
    </div>
    <p class="staff-hint">权限依实际角色及对应工序校验，审批、财务和跨部门操作按授权办理。</p>
  </div>
  <div v-else class="staff-grants">
    <section class="staff-perm-block">
      <header class="staff-perm-heading"><h3>角色权限组</h3><small>按角色整组增减</small></header>
      <p class="staff-hint">勾选角色会带出对应权限。</p>
      <div class="staff-check-grid staff-role-grid">
        <label v-for="role in localRoles" :key="role.id" class="staff-check staff-role-check">
          <input type="checkbox" :checked="selected('role',role.id)" :disabled="(!role.enabled||!role.selectable)&&!selected('role',role.id)" @change="toggle('role',role,$event.target.checked)" />
          <span><strong>{{role.name}}</strong><small v-if="!role.enabled||!role.selectable" class="action-reason">（不可新授权，仅可取消）</small><small class="staff-role-permissions">{{permissionDescription(role)}}</small></span>
          <span v-if="marker('role',role.id)" class="staff-pill" :class="{custom:marker('role',role.id)==='个人增加',inactive:marker('role',role.id)==='个人取消'}">{{marker('role',role.id)}}</span>
        </label>
        <small v-if="!localRoles.length">请选择该岗位的角色权限组。</small>
      </div>
      <div v-if="roleOptions.length" class="staff-extra-picker">
        <select v-model="extraRole" aria-label="选择额外角色权限组" @change="addRole"><option value="">＋ 选择额外角色权限组</option><option v-for="role in roleOptions" :key="role.id" :value="String(role.id)">{{role.name}}</option></select>
      </div>

    </section>
    <section class="staff-perm-block">
      <header class="staff-perm-heading"><h3>可操作工序</h3><small>本岗授权范围</small></header>
      <div class="staff-check-grid">
        <label v-for="item in localWorkshops" :key="item.id" class="staff-check">
          <input type="checkbox" :checked="selected('workshop',item.id)" :disabled="!item.enabled&&!selected('workshop',item.id)" @change="toggle('workshop',item,$event.target.checked)" />
          <span>{{item.name}}<small v-if="!item.enabled" class="action-reason">（已停用，仅可取消）</small></span>
          <span v-if="marker('workshop',item.id)" class="staff-pill" :class="{custom:marker('workshop',item.id)==='个人增加',inactive:marker('workshop',item.id)==='个人取消'}">{{marker('workshop',item.id)}}</span>
        </label>
        <small v-if="!localWorkshops.length">此岗位暂未设置生产工序。</small>
      </div>
      <div v-if="workshopOptions.length" class="staff-extra-picker">
        <select v-model="extraWorkshop" aria-label="选择额外工序" @change="addWorkshop"><option value="">＋ 选择额外工序</option><option v-for="item in workshopOptions" :key="item.id" :value="String(item.id)">{{item.name}}</option></select>
      </div>
    </section>

  </div>
</template>
