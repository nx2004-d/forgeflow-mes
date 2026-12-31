<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Folder, User, Search } from '@element-plus/icons-vue'
import { api } from '../api'
import { useMobile } from '../use-mobile'
import PageBoundary from '../components/PageBoundary.vue'
import StaffEmployeeDialog from '../components/StaffEmployeeDialog.vue'
import StaffDepartmentDialog from '../components/StaffDepartmentDialog.vue'
import { modeLabel, namedMembers, UNCLASSIFIED, useStaffCatalog } from '../staff-directory'
import '../styles/staff-directory.css'

const router=useRouter(), route=useRoute(), mobile=useMobile()
const {catalog,catalogError,catalogBusy,catalogReady,loadCatalog}=useStaffCatalog()
const departmentCode=ref(''), templateId=ref(''), status=ref(''), search=ref('')
const rows=ref([]), total=ref(0), page=ref(1), pageSize=ref(10), busy=ref(false), error=ref('')
const listLoaded=ref(false)
const resultsReady=computed(()=>listLoaded.value&&!catalogBusy.value)
const resultCount=computed(()=>resultsReady.value?`共 ${total.value} 人`:error.value?'读取失败':'加载中…')
const editor=ref(null), employeeDialog=ref(false), departmentEditor=ref(null), departmentDialog=ref(false)
const editing=ref(false), management=ref(false)
let listSequence=0, keyword=''
const selectedDepartment=computed(()=>catalog.value.departments.find(item=>item.code===departmentCode.value))
const templateOptions=computed(()=>catalog.value.templates.filter(item=>!departmentCode.value||item.departmentCode===departmentCode.value))
const title=computed(()=>selectedDepartment.value?.name||(departmentCode.value===UNCLASSIFIED?'未归类员工':'全部员工'))
const linkedWorkshops=computed(()=>catalog.value.workshops.filter(item=>(selectedDepartment.value?.workshopCodes||[]).includes(item.code)))
const groups=computed(()=>{
  const list=catalog.value.departments
  return [
    {name:'订单与业务',items:list.filter(item=>item.sort<=30)},
    {name:'生产与品质',items:list.filter(item=>item.sort>30&&item.sort<=110)},
    {name:'管理与其他',items:list.filter(item=>item.sort>110)}
  ].filter(group=>group.items.length)
})
const selectedCount=computed(()=>selectedDepartment.value?.employeeCount)
function roleName(row){return row.templateName || '未分配岗位'}
function deptName(row){return catalog.value.departments.find(item=>item.code===row.departmentCode)?.name||'未归类'}
function workshops(row){return namedMembers(catalog.value.workshops,row.workshopIds,'工序')}
function changeDepartment(code){
  if(departmentCode.value!==code){departmentCode.value=code;templateId.value=''}
  page.value=1;load()
}
function searchList(){keyword=search.value.trim();page.value=1;load()}
function filter(){page.value=1;load()}
async function load(){
  if(!catalogReady.value)return
  const request=++listSequence
  busy.value=true;listLoaded.value=false;error.value=''
  try{
    const {data}=await api('/mes/staff/employees',{query:{
      departmentCode:departmentCode.value,templateId:templateId.value,keyword,status:status.value,pageNum:page.value,pageSize:pageSize.value
    }})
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
  if(editing.value||employeeDialog.value||!catalogReady.value)return
  error.value=''
  if(!row){editor.value=null;employeeDialog.value=true;return}
  if(Number(row.userId)===1)return
  editing.value=true
  try{editor.value=(await api('/mes/staff/employees/'+row.userId)).data;employeeDialog.value=true}
  catch(e){error.value=e.message}
  finally{editing.value=false}
}
function editDept(item=null){
  departmentEditor.value=item;departmentDialog.value=true;management.value=false
}
function gotoPositions(){router.push({name:'staff-positions',query:selectedDepartment.value?{department:departmentCode.value}:{}})}
function changePage(value){page.value=value;load()}
function changeSize(value){pageSize.value=value;page.value=1;load()}
onMounted(async()=>{
  if(!await loadCatalog())return
  if(typeof route.query.department==='string' && catalog.value.departments.some(item=>item.code===route.query.department)){
    departmentCode.value=route.query.department
    if(typeof route.query.template==='string' && catalog.value.templates.some(item=>String(item.id)===route.query.template && item.departmentCode===departmentCode.value))templateId.value=route.query.template
  }
  await load()
  if(route.query.manage==='1')management.value=true
})
</script>
<template>
  <div class="management-page staff-page">
    <Teleport defer to="#management-header">
      <div class="management-heading"><h1>部门与员工</h1></div>
    </Teleport>
    <div class="staff-intro-row">
      <p class="management-intro">新增员工自动带出岗位权限，特殊情况可编辑个人授权。</p>
      <div class="staff-intro-actions"><button class="staff-link" type="button" @click="refresh">刷新</button><router-link to="/users/advanced" class="staff-link">高级员工授权 ›</router-link></div>
    </div>
    <p v-if="catalogBusy" class="staff-loading" role="status">正在读取部门和权限资料，请等待。</p>
    <el-alert v-if="catalogError" :title="catalogError" type="error" :closable="false"><el-button link @click="refresh">重新加载</el-button></el-alert>
    <div v-if="catalogReady" class="staff-split">
      <aside v-if="!mobile" class="staff-department-nav" aria-label="部门分类">
        <div class="staff-dept-heading"><strong>部门分类</strong></div>
        <button class="staff-dept-row all" :class="{selected:!departmentCode}" :aria-pressed="!departmentCode" @click="changeDepartment('')"><User /><span>全部员工</span></button>
        <button class="staff-dept-row" :class="{selected:departmentCode===UNCLASSIFIED}" :aria-pressed="departmentCode===UNCLASSIFIED" @click="changeDepartment(UNCLASSIFIED)"><User /><span>未归类</span></button>
        <div v-for="group in groups" :key="group.name" class="staff-dept-group">
          <small>{{group.name}}</small>
          <button v-for="item in group.items" :key="item.code" class="staff-dept-row" :class="{selected:departmentCode===item.code}" :aria-pressed="departmentCode===item.code" @click="changeDepartment(item.code)">
            <Folder/><span>{{item.name}}<small v-if="!item.enabled">（停用）</small></span><span class="staff-dept-count">{{item.employeeCount}}</span>
          </button>
        </div>
      </aside>
      <section class="staff-main">
        <div class="staff-pane-heading">
          <div v-if="!mobile"><h2>{{title}} <small v-if="!catalogBusy&&selectedCount!=null">{{selectedCount}} 人</small></h2>
            <p v-if="selectedDepartment" class="staff-hint">关联工序　{{linkedWorkshops.map(item=>item.name).join('、') || '无需生产工序'}}</p>
          </div>
          <div v-else class="staff-mobile-heading"><h2>员工列表</h2><button class="staff-link" type="button" @click="management=true">部门管理</button></div>
          <div class="staff-heading-actions"><el-button v-if="!mobile" @click="management=true">部门管理</el-button><el-button type="primary" @click="edit()">＋ 新增员工</el-button></div>
        </div>
        <div v-if="departmentCode===UNCLASSIFIED" class="staff-note">现有未归类账号保留原有权限。编辑时可选择部门和岗位，并保留授权。</div>

        <form class="staff-filters" role="search" @submit.prevent="searchList">
          <select v-if="mobile" :value="departmentCode" aria-label="部门筛选" @change="changeDepartment($event.target.value)"><option value="">全部员工</option><option :value="UNCLASSIFIED">未归类</option><option v-for="item in catalog.departments" :key="item.code" :value="item.code">{{item.name}} · {{item.employeeCount}} 人{{item.enabled?'':'（停用）'}}</option></select>
          <label class="staff-search"><Search /><input v-model="search" aria-label="搜索员工" placeholder="搜索姓名或登录账号" /></label>
          <select v-model="templateId" aria-label="岗位筛选" @change="filter"><option value="">全部岗位</option><option v-for="item in templateOptions" :key="item.id" :value="String(item.id)">{{item.name}}{{item.enabled?'':'（停用）'}}</option></select>
          <select v-if="!mobile" v-model="status" aria-label="状态筛选" @change="filter"><option value="">全部状态</option><option value="0">启用</option><option value="1">停用</option></select>
          <el-button type="primary" native-type="submit">查询</el-button>
        </form>
        <div class="staff-subheading"><span>{{resultCount}}</span><select v-if="mobile" v-model="status" aria-label="状态筛选" @change="filter"><option value="">全部状态</option><option value="0">启用</option><option value="1">停用</option></select><button v-if="mobile" class="staff-link" type="button" @click="gotoPositions">岗位默认权限 ›</button></div>
        <small v-if="busy||editing" class="staff-loading" role="status">{{editing?'正在读取员工授权，请等待。':'正在读取员工，请等待。'}}</small>
        <el-alert v-if="error" :title="error" type="error" :closable="false" />
        <div v-if="!mobile" class="staff-table-wrap">
          <table class="staff-table">
            <thead><tr><th>员工 / 账号</th><th>岗位及工序</th><th>权限配置</th><th>状态</th><th>操作</th></tr></thead>
            <tbody v-if="resultsReady">
              <tr v-for="row in rows" :key="row.userId">
                <td><strong>{{row.nickName||row.userName}}</strong><small>{{row.userName}}</small></td>
                <td><span>{{roleName(row)}}</span><small v-if="!selectedDepartment">{{deptName(row)}}</small><div class="staff-chip-group staff-table-workshops"><span v-for="item in workshops(row)" :key="item.id" class="staff-chip" :class="{inactive:!item.enabled}">{{item.name}}{{item.enabled?'':'（停用）'}}</span><small v-if="!workshops(row).length">未分配工序</small></div></td>
                <td><span class="staff-pill" :class="{custom:row.mode==='CUSTOM',inactive:row.mode==='LEGACY'}">{{modeLabel(row.mode)}}</span></td>
                <td><span class="staff-pill" :class="{inactive:row.status!=='0'}">{{row.status==='0'?'启用':'停用'}}</span></td>
                <td><button v-if="Number(row.userId)!==1" class="staff-link" type="button" @click="edit(row)">编辑 ›</button><small v-else>内置账号</small></td>
              </tr>
              <tr v-if="!rows.length"><td colspan="5" class="staff-empty">暂无匹配员工</td></tr>
            </tbody>
          </table>
        </div>
        <div v-else-if="resultsReady" class="staff-mobile-list">
          <article v-for="row in rows" :key="row.userId" class="staff-employee-card">
            <div><strong>{{row.nickName||row.userName}}</strong><span class="staff-card-role">{{roleName(row)}}</span><small>{{row.userName}} · {{deptName(row)}}</small>
              <div class="staff-chip-group"><span v-for="item in workshops(row)" :key="item.id" class="staff-chip" :class="{inactive:!item.enabled}">{{item.name}}{{item.enabled?'':'（停用）'}}</span><small v-if="!workshops(row).length">未分配工序</small></div>
            </div>
            <div class="staff-card-aside"><span class="staff-pill" :class="{inactive:row.status!=='0'}">{{row.status==='0'?'启用':'停用'}}</span><span class="staff-pill" :class="{custom:row.mode==='CUSTOM',inactive:row.mode==='LEGACY'}">{{modeLabel(row.mode)}}</span><button v-if="Number(row.userId)!==1" class="staff-link" type="button" @click="edit(row)">编辑 ›</button></div>
          </article>
          <p v-if="!rows.length" class="staff-empty">暂无匹配员工</p>
        </div>
        <div v-if="resultsReady" class="staff-pagination">
          <span v-if="!mobile">共 {{total}} 人</span>
          <el-pagination :current-page="page" :total="total" :page-size="pageSize" :page-sizes="[10,20,50]" :layout="mobile?'prev, slot, next':'sizes, prev, pager, next'" hide-on-single-page @update:current-page="changePage" @update:page-size="changeSize">
            <span>{{page}} / {{Math.max(1,Math.ceil(total/pageSize))}}</span>
          </el-pagination>
        </div>
        <PageBoundary v-if="resultsReady&&total>pageSize" :loading="busy" :failed="!!error" :page="page" :size="pageSize" :total="total" />
        <div v-if="!mobile" class="staff-context-links"><span>旧员工归类时默认保留当前授权。</span><button type="button" class="staff-link" @click="gotoPositions">查看岗位默认权限 ›</button></div>
      </section>
    </div>
    <el-dialog v-model="management" class="staff-dialog directory-dialog" title="管理部门" width="540px">
      <div v-for="group in groups" :key="group.name" class="staff-department-group"><h3>{{group.name}}</h3><div class="staff-manage-depts">
        <div v-for="item in group.items" :key="item.code"><strong>{{item.name}}</strong><span>{{item.employeeCount}} 人</span><span class="staff-pill" :class="{inactive:!item.enabled}">{{item.enabled?'启用':'停用'}}</span><el-button link type="primary" @click="editDept(item)">编辑</el-button></div>
      </div>
      </div><template #footer><el-button @click="management=false">返回</el-button><el-button type="primary" @click="editDept()">＋ 新增部门</el-button></template>
    </el-dialog>
    <StaffEmployeeDialog v-if="employeeDialog" :catalog="catalog" :employee="editor" :initial-department="selectedDepartment?.code||''" @close="employeeDialog=false" @saved="refresh" @account-changed="load" />
    <StaffDepartmentDialog v-if="departmentDialog" :catalog="catalog" :department="departmentEditor" @close="departmentDialog=false" @saved="refresh" />
  </div>
</template>
