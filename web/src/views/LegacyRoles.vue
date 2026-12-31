<script setup>
import ManagementDirectory from '../components/ManagementDirectory.vue'
import { ref,nextTick } from 'vue'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import { useSession } from '../session'
const session=useSession(),directory=ref(null),saving=ref(false),error=ref(''),dialog=ref(false),form=ref({}),tree=ref(null),menus=ref([]),formError=ref('')
async function edit(row){
  error.value=''
  formError.value=''
  try{
    let checked=[]
    if(row){const [r,m]=await Promise.all([api('/system/role/'+row.roleId),api('/system/menu/roleMenuTreeselect/'+row.roleId)]);form.value={...r.data};menus.value=m.menus;checked=m.checkedKeys||[]}
    else{form.value={roleName:'',roleKey:'',roleSort:1,status:'0',menuCheckStrictly:true,deptCheckStrictly:true,dataScope:'5'};menus.value=(await api('/system/menu/treeselect')).data}
    dialog.value=true;await nextTick();tree.value?.setCheckedKeys([])
    // Individual checks preserve half-checked ancestors under linked selection.
    checked.forEach(id=>tree.value?.setChecked(id,true,false))
  }catch(e){error.value=e.message}
}
async function save(){
  if(saving.value)return
  if(!form.value.roleName?.trim()||!form.value.roleKey?.trim()){formError.value='请填写角色名称与标识';return}
  saving.value=true;formError.value=''
  try{
    const body={...form.value,menuIds:[...new Set([...tree.value.getCheckedKeys(),...tree.value.getHalfCheckedKeys()])]}
    await api('/system/role',{method:form.value.roleId?'PUT':'POST',body})
    dialog.value=false;ElMessage.success('角色权限已保存，请相关员工重新登录');await directory.value.load()
  }catch(e){formError.value=e.message}finally{saving.value=false}
}
</script>
<template><div class="management-page directory-page"><Teleport defer to="#management-header"><div class="management-heading"><h1>角色权限</h1><el-button v-if="session.can('system:role:add')" type="primary" @click="edit(null)">新增角色</el-button></div></Teleport><p class="management-intro">接单、完工、返工审批、发货和业务员关单分别授权。</p>
<el-alert title="看板查看权不等于跨部门操作权。生产操作还要求相应细权限及生产部门分配。" type="info" :closable="false" class="error" />
<el-alert v-if="error" :title="error" type="error" :closable="false" />
<ManagementDirectory ref="directory" path="/system/role/list" row-key="roleId"
  search-key="roleName" placeholder="按角色名称查询" :enabled="row => row.status === '0'">
  <template #default>
    <el-table-column prop="roleName" label="角色名称" />
    <el-table-column prop="roleKey" label="角色标识" />
  </template>
  <template #name="{row}">{{ row.roleName }}</template>
  <template #info="{row}">{{ row.roleKey }}</template>
  <template #action="{row, mobile}">
    <el-button v-if="row.roleId!==1&&session.can('system:role:query')&&session.can('system:role:edit')" :link="!mobile" type="primary" @click="edit(row)">编辑权限</el-button>
  </template>
</ManagementDirectory>
<el-dialog class="directory-dialog" v-model="dialog" :title="form.roleId?'编辑角色权限':'新增角色'" width="600px" :close-on-click-modal="false"><el-form label-position="top"><el-form-item label="角色名称"><el-input v-model="form.roleName" aria-label="角色名称" maxlength="30" /></el-form-item><el-form-item label="角色标识"><el-input v-model="form.roleKey" aria-label="角色标识" maxlength="100" /></el-form-item><el-form-item label="排序"><el-input-number v-model="form.roleSort" :min="0" /></el-form-item><el-form-item label="状态"><el-switch v-model="form.status" active-value="0" inactive-value="1" /></el-form-item></el-form>
<p class="muted">权限树来自后端。保留既有模块授权；勾选父节点会选择其下全部权限，请逐项核对。</p>
<el-tree ref="tree" :data="menus" node-key="id" show-checkbox :check-strictly="!form.menuCheckStrictly" :props="{label:'label',children:'children'}" style="max-height:350px;overflow:auto" />
<el-alert v-if="formError" :title="formError" type="error" :closable="false" /><template #footer><small v-if="saving" class="action-reason" role="status">正在保存角色资料，请等待结果。</small><el-button @click="dialog=false">返回</el-button><el-button type="primary" :loading="saving" @click="save">保存角色</el-button></template></el-dialog></div></template>
