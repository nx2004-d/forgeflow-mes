<script setup>
import { computed, onMounted, ref } from 'vue'
import { Folder, User, Search } from '@element-plus/icons-vue'
import { api } from '../api'
import { useMobile } from '../use-mobile'
import { UNCLASSIFIED, useStaffCatalog } from '../staff-directory'
import StaffAdvancedEmployeeDialog from '../components/StaffAdvancedEmployeeDialog.vue'
import PageBoundary from '../components/PageBoundary.vue'
import '../styles/staff-directory.css'

const mobile=useMobile()
const {catalog,catalogError,catalogBusy,catalogReady,loadCatalog}=useStaffCatalog()
const category=ref(''), roleId=ref(''), departmentCode=ref(''), status=ref(''), search=ref('')
const rows=ref([]), total=ref(0), page=ref(1), pageSize=ref(10), busy=ref(false), error=ref(''), listLoaded=ref(false)
const editor=ref(null), editing=ref(false)
let listSequence=0, keyword=''
const categories=computed(()=>catalog.value.roleCategories.filter(item=>item.code!=='NONE'))
const roles=computed(()=>catalog.value.roles.filter(item=>!category.value||item.categoryCode===category.value))
const title=computed(()=>category.value==='NONE'?'无角色员工':categories.value.find(item=>item.code===category.value)?.name||'全部员工')
const resultsReady=computed(()=>listLoaded.value&&!catalogBusy.value)
function departmentName(row){return catalog.value.departments.find(item=>item.code===row.departmentCode)?.name||'未归类'}
function actualRoles(row){
  return (row.roleIds||[]).map((id,index)=>catalog.value.roles.find(item=>String(item.id)===String(id))||{id,name:row.roleNames?.[index]||`历史角色 ${id}`,enabled:false})
}
function workshopNames(row){return (Array.isArray(row.productionDeptNames)?row.productionDeptNames:[row.productionDeptNames]).filter(Boolean).join('、')||'未分配工序'}
function changeCategory(code){
  category.value=code;roleId.value='';page.value=1;load()
}
function searchList(){keyword=search.value.trim();filter()}
function filter(){page.value=1;load()}
function changePage(value){page.value=value;load()}
function changeSize(value){pageSize.value=value;filter()}
async function load(){
  if(!catalogReady.value)return
  const request=++listSequence
  busy.value=true;listLoaded.value=false;error.value=''
  try{
    const {data}=await api('/mes/staff/employees',{query:{advanced:true,roleCategory:category.value,roleId:roleId.value,departmentCode:departmentCode.value,status:status.value,keyword,pageNum:page.value,pageSize:pageSize.value}})
    if(request!==listSequence)return
    rows.value=data.rows||[];total.value=Number(data.total)||0
    const last=Math.max(1,Math.ceil(total.value/pageSize.value))
    if(page.value>last){page.value=last;return load()}
    listLoaded.value=true
  }catch(e){if(request===listSequence){error.value=e.message;rows.value=[];total.value=0}}
  finally{if(request===listSequence)busy.value=false}
}
async function refresh(){
  ++listSequence;busy.value=false;listLoaded.value=false
  if(await loadCatalog())await load()
}
async function edit(row=null){
  if(editing.value||editor.value||!catalogReady.value||row?.readOnly||Number(row?.userId)===1)return
  editing.value=true;error.value=''
  try{
    const [detail,workshops,actual]=await Promise.all([
      api('/system/user/'+(row?.userId||'')),api('/mes/md/workshop/listAll'),row?api('/mes/staff/employees/'+row.userId):null
    ])
    editor.value={detail,activeWorkshops:workshops.data||[],employee:actual?.data||null}
  }catch(e){error.value=e.message}
  finally{editing.value=false}
}
onMounted(refresh)
</script>
<template>
  <div class="management-page staff-page staff-advanced-page">
    <Teleport defer to="#management-header"><div class="management-heading"><h1>高级员工授权</h1></div></Teleport>
    <div class="staff-intro-row"><p class="management-intro">按实际角色查看员工，直接调整角色和生产工序授权。</p><div class="staff-intro-actions"><button class="staff-link" type="button" @click="refresh">刷新</button><router-link to="/users" class="staff-link">部门与员工 ›</router-link></div></div>
    <p v-if="catalogBusy" class="staff-loading" role="status">正在读取角色与部门资料，请等待。</p>
    <el-alert v-if="catalogError" :title="catalogError" type="error" :closable="false"><el-button link @click="refresh">重新加载</el-button></el-alert>
    <div v-if="catalogReady" class="staff-split">
      <aside v-if="!mobile" class="staff-department-nav" aria-label="角色分类">
        <div class="staff-dept-heading"><strong>角色分类</strong></div>
        <button type="button" class="staff-dept-row all" :class="{selected:!category}" :aria-pressed="!category" @click="changeCategory('')"><User /><span>全部员工</span></button>
        <button v-for="item in categories" :key="item.code" type="button" class="staff-dept-row" :class="{selected:category===item.code}" :aria-pressed="category===item.code" @click="changeCategory(item.code)"><Folder /><span>{{item.name}}</span></button>
        <button type="button" class="staff-dept-row" :class="{selected:category==='NONE'}" :aria-pressed="category==='NONE'" @click="changeCategory('NONE')"><User /><span>无角色</span></button>
      </aside>
      <section class="staff-main">
        <div class="staff-pane-heading"><h2>{{mobile?'员工列表':title}}</h2><el-button type="primary" @click="edit()">＋ 新增员工</el-button></div>
        <form class="staff-filters staff-advanced-filters" :class="{'staff-advanced-no-role':category==='NONE'}" role="search" @submit.prevent="searchList">
          <select v-if="mobile" :value="category" aria-label="角色分类" @change="changeCategory($event.target.value)"><option value="">全部角色分类</option><option v-for="item in categories" :key="item.code" :value="item.code">{{item.name}}</option><option value="NONE">无角色</option></select>
          <select v-if="category!=='NONE'" v-model="roleId" aria-label="具体角色" @change="filter"><option value="">全部角色</option><option v-for="item in roles" :key="item.id" :value="String(item.id)">{{item.name}}{{item.enabled?'':'（停用）'}}</option></select>
          <select v-model="departmentCode" aria-label="部门筛选" @change="filter"><option value="">全部部门</option><option :value="UNCLASSIFIED">未归类</option><option v-for="item in catalog.departments" :key="item.code" :value="item.code">{{item.name}}{{item.enabled?'':'（停用）'}}</option></select>
          <select v-model="status" aria-label="状态筛选" @change="filter"><option value="">全部状态</option><option value="0">启用</option><option value="1">停用</option></select>
          <label class="staff-search"><Search/><input v-model="search" aria-label="搜索员工" maxlength="64" placeholder="搜索姓名或登录账号" /></label>
          <el-button type="primary" native-type="submit">查询</el-button>
        </form>
        <div class="staff-subheading"><span>{{resultsReady?`共 ${total} 人`:error?'读取失败':'加载中…'}}</span><small>兼岗员工可出现在多个角色分类中</small></div>
        <small v-if="busy||editing" class="staff-loading" role="status">{{editing?'正在读取员工授权，请等待。':'正在读取员工，请等待。'}}</small>
        <el-alert v-if="error" :title="error" type="error" :closable="false" />
        <div v-if="!mobile" class="staff-table-wrap">
          <table class="staff-table staff-advanced-table">
            <thead><tr><th>员工 / 账号</th><th>实际角色</th><th>部门、岗位及工序</th><th>状态</th><th>操作</th></tr></thead>
            <tbody v-if="resultsReady">
              <tr v-for="row in rows" :key="row.userId">
                <td><strong>{{row.nickName||row.userName}}</strong><small>{{row.userName}}</small></td>
                <td><div class="staff-chip-group"><span v-for="item in actualRoles(row)" :key="item.id" class="staff-chip" :class="{inactive:!item.enabled}">{{item.name}}{{item.enabled?'':'（停用或历史）'}}</span><small v-if="!row.roleIds?.length">无角色</small></div></td>
                <td><span>{{departmentName(row)}} · {{row.templateName||'未分配岗位'}}</span><small>{{workshopNames(row)}}</small></td>
                <td><span class="staff-pill" :class="{inactive:row.status!=='0'}">{{row.status==='0'?'启用':'停用'}}</span></td>
                <td><button v-if="!row.readOnly&&Number(row.userId)!==1" class="staff-link" type="button" @click="edit(row)">分配 / 编辑</button><small v-else>内置账号 · 只读</small></td>
              </tr>
              <tr v-if="!rows.length"><td colspan="5" class="staff-empty">暂无匹配员工</td></tr>
            </tbody>
          </table>
        </div>
        <div v-else-if="resultsReady" class="staff-mobile-list">
          <article v-for="row in rows" :key="row.userId" class="staff-employee-card">
            <div><strong>{{row.nickName||row.userName}}</strong><small>{{row.userName}} · {{departmentName(row)}} · {{row.templateName||'未分配岗位'}}</small>
              <div class="staff-chip-group"><span v-for="item in actualRoles(row)" :key="item.id" class="staff-chip" :class="{inactive:!item.enabled}">{{item.name}}{{item.enabled?'':'（停用或历史）'}}</span><small v-if="!row.roleIds?.length">无角色</small></div><small>{{workshopNames(row)}}</small>
            </div><div class="staff-card-aside"><span class="staff-pill" :class="{inactive:row.status!=='0'}">{{row.status==='0'?'启用':'停用'}}</span><button v-if="!row.readOnly&&Number(row.userId)!==1" class="staff-link" type="button" @click="edit(row)">分配 / 编辑</button><small v-else>内置账号</small></div>
          </article><p v-if="!rows.length" class="staff-empty">暂无匹配员工</p>
        </div>
        <div v-if="resultsReady" class="staff-pagination"><span v-if="!mobile">共 {{total}} 人</span><el-pagination :current-page="page" :total="total" :page-size="pageSize" :page-sizes="[10,20,50]" :layout="mobile?'prev, slot, next':'sizes, prev, pager, next'" hide-on-single-page @update:current-page="changePage" @update:page-size="changeSize"><span>{{page}} / {{Math.max(1,Math.ceil(total/pageSize))}}</span></el-pagination></div>
        <PageBoundary v-if="resultsReady&&total>pageSize" :loading="busy" :failed="!!error" :page="page" :size="pageSize" :total="total" />
      </section>
    </div>
    <StaffAdvancedEmployeeDialog v-if="editor" :catalog="catalog" v-bind="editor" @close="editor=null" @saved="load" />
  </div>
</template>
