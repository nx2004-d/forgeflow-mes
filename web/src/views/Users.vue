<script setup>
import ManagementDirectory from '../components/ManagementDirectory.vue'
import { ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import { useSession } from '../session'
const session=useSession(),directory=ref(null),saving=ref(false),error=ref(''),dialog=ref(false),form=ref({}),roles=ref([]),departments=ref([]),formError=ref(''),originalDepartments=ref([]),enabledIds=ref([])
const route=useRoute()
const departmentNames = row => row.productionDeptNames || (row.productionDeptIds||[]).join('、') || '未分配'
async function edit(row){
  error.value=''
  formError.value=''
  try{
    const [r,d]=await Promise.all([api('/system/user/'+(row?.userId||'')),api('/mes/md/workshop/listAll')])
    roles.value=r.roles||[];departments.value=d.data||[];enabledIds.value=departments.value.map(d=>d.workshopId)
    form.value=row?{...r.data,roleIds:r.roleIds||[],postIds:r.postIds||[],productionDeptIds:r.data.productionDeptIds||[]}:{userName:'',nickName:'',password:'',status:'0',roleIds:[],postIds:[],productionDeptIds:[]}
    if(row) delete form.value.password
    originalDepartments.value=[...form.value.productionDeptIds]
    for(const id of originalDepartments.value) if(!departments.value.some(d=>d.workshopId===id)) departments.value.push({workshopId:id,workshopName:'已停用或不可用部门（'+id+'）'})
    dialog.value=true
  }catch(e){error.value=e.message}
}
async function save(){
  if(saving.value)return
  if(!form.value.userName?.trim()||!form.value.nickName?.trim()||(!form.value.userId&&form.value.password.length<10)){formError.value='请填写账号、姓名；新账号密码至少10位';return}
  const body={...form.value}
  if(form.value.userId&&JSON.stringify(body.productionDeptIds)===JSON.stringify(originalDepartments.value))delete body.productionDeptIds
  else if(body.productionDeptIds.some(id=>!enabledIds.value.includes(id))){formError.value='部门分配变更中包含已停用部门，请移除后保存';return}
  saving.value=true;formError.value=''
  try{await api('/system/user',{method:form.value.userId?'PUT':'POST',body});dialog.value=false;form.value.password='';ElMessage.success('员工与部门授权已保存，请让员工重新登录');await directory.value.load()}catch(e){formError.value=e.message}finally{saving.value=false}
}
</script>
<template><div class="management-page directory-page"><Teleport defer to="#management-header"><div class="management-heading"><h1>{{route.name==='users-advanced'?'高级员工授权':'员工与部门'}}</h1><el-button v-if="session.can('system:user:add')&&session.can('system:user:query')" type="primary" @click="edit(null)">新增员工</el-button></div></Teleport><p class="management-intro">生产部门决定操作范围，角色决定可用功能。 <router-link v-if="route.name==='users-advanced'" to="/users">返回部门与员工</router-link></p>
<el-alert v-if="route.name==='users-advanced'" title="在此直接编辑员工实际角色或工序后，岗位管理页面将按实际授权显示差异。" type="info" :closable="false" />
<el-alert v-if="error" :title="error" type="error" :closable="false" />
<ManagementDirectory ref="directory" path="/system/user/list" row-key="userId"
  search-key="userName" placeholder="按账号查询" :enabled="row => row.status === '0'">
  <template #default>
    <el-table-column prop="userName" label="账号" />
    <el-table-column prop="nickName" label="姓名" />
    <el-table-column label="生产部门" min-width="200"><template #default="{row}">{{ departmentNames(row) }}</template></el-table-column>
  </template>
  <template #name="{row}">{{ row.nickName || row.userName }}</template>
  <template #info="{row}">{{ row.userName }} · {{ departmentNames(row) }}</template>
  <template #action="{row, mobile}">
    <el-button v-if="row.userId!==1&&session.can('system:user:edit')&&session.can('system:user:query')" :link="!mobile" type="primary" @click="edit(row)">分配 / 编辑</el-button>
  </template>
</ManagementDirectory>
<el-dialog class="directory-dialog" v-model="dialog" :title="form.userId?'编辑员工与授权':'新增员工'" width="530px" :close-on-click-modal="false"><el-form label-position="top"><el-form-item label="登录账号"><el-input v-model="form.userName" aria-label="登录账号" :disabled="!!form.userId" maxlength="30" /><small v-if="form.userId" class="action-reason">已有员工的登录账号不可修改。账号有误请联系管理员核对。</small></el-form-item><el-form-item label="姓名"><el-input v-model="form.nickName" aria-label="姓名" maxlength="30" /></el-form-item><el-form-item v-if="!form.userId" label="初始密码"><el-input v-model="form.password" type="password" show-password autocomplete="new-password" aria-label="初始密码" /></el-form-item>
<el-form-item label="角色"><el-select v-model="form.roleIds" multiple class="wide-select" aria-label="角色"><el-option v-for="role in roles" :key="role.roleId" :label="role.roleName" :value="role.roleId" :disabled="role.status==='1'" /></el-select><small v-if="roles.some(role=>role.status==='1')" class="action-reason">灰色角色已停用，请选择启用中的角色，或联系管理员核对。</small></el-form-item>
<el-form-item label="生产部门"><el-select v-model="form.productionDeptIds" multiple class="wide-select" aria-label="生产部门" data-testid="production-departments"><el-option v-for="d in departments" :key="d.workshopId" :label="d.workshopName" :value="d.workshopId" /></el-select></el-form-item>
<p class="muted">未显示的旧岗位和组织信息将保留。修改角色后，员工需要重新登录以刷新权限。</p><el-form-item label="账号状态"><el-switch v-model="form.status" active-value="0" inactive-value="1" /></el-form-item></el-form><el-alert v-if="formError" :title="formError" type="error" :closable="false" /><template #footer><small v-if="saving" class="action-reason" role="status">正在保存员工资料，请等待结果。</small><el-button @click="dialog=false">返回</el-button><el-button type="primary" :loading="saving" @click="save">保存员工</el-button></template></el-dialog></div></template>
