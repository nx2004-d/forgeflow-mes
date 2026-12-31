<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, ArrowLeft, ArrowRight, Search } from '@element-plus/icons-vue'
import { onBeforeRouteLeave } from 'vue-router'
import { api } from '../api'
import { useMobile } from '../use-mobile'
import { permissionLabel } from '../staff-directory'
import { menuIndex, idSet, numericIds, checkState, toggleMenu, visibleMenuRows } from '../role-menu-selection'
import '../styles/role-permissions.css'

const mobile = useMobile()
const roles = ref([]), categories = ref([]), ready = ref(false), listBusy = ref(false), listError = ref('')
const category = ref(''), roleQuery = ref(''), searchRole = ref(''), statusFilter = ref('')
const selectedRole = ref(null), context = ref(null), form = ref(null), original = ref(null)
const selected = ref(new Set()), initialSelected = ref(new Set()), expanded = ref(new Set())
const tab = ref('business'), mobilePage = ref('list'), detailsOpen = ref(false), detailBusy = ref(false)
const detailError = ref(''), saving = ref(false), previewBusy = ref(false), previewOpen = ref(false), previewData = ref(null)
const previewError = ref(''), formError = ref(''), uncertain = ref(false)
const treeSearch = ref(''), treeKeyword = ref(''), onlyAssigned = ref(false)
const detailsDraft = ref(null)
let detailSequence = 0, previewSequence = 0

const filteredRoles = computed(() => {
  const term = roleQuery.value.trim().toLocaleLowerCase()
  return roles.value.filter(role => (!category.value || role.categoryCode === category.value)
    && (!statusFilter.value || String(role.status) === statusFilter.value)
    && (!term || [role.name, role.key, role.categoryName].some(value => String(value || '').toLocaleLowerCase().includes(term))))
})
const index = computed(() => menuIndex(context.value?.menus || []))
const permissionItems = computed(() => context.value?.permissionItems || [])
const permissionById = computed(() => new Map(permissionItems.value.map(item => [String(item.id), item])))
const categoryName = computed(() => selectedRole.value?.categoryName || '新角色')
const editable = computed(() => !!form.value && (form.value.roleId == null || context.value?.editable !== false && selectedRole.value?.editable !== false && String(form.value.roleId) !== '1'))
const locked = computed(() => !!context.value?.protectedKey && form.value?.roleId != null)
const rows = computed(() => visibleMenuRows(context.value?.menus || [], index.value, selected.value, expanded.value, treeKeyword.value, onlyAssigned.value))
const assignedItems = computed(() => numericIds(selected.value).map(id => permissionById.value.get(String(id)) || { id, label:index.value.get(String(id))?.label || '历史权限 #' + id })
  .filter(item => item.permission || !index.value.get(String(item.id))?.children.length))
const historicalItems = computed(() => numericIds(selected.value).filter(id => !index.value.has(String(id)))
  .map(id => permissionById.value.get(String(id)) || { id, label:'历史权限 #' + id }))
const businessItems = computed(() => {
  const matched = permissionItems.value.filter(item => item.permission && (selectedRole.value?.categoryCode
    ? item.categoryCode === selectedRole.value.categoryCode || selected.value.has(String(item.id))
    : selected.value.has(String(item.id))))
  // Real menu IDs are separate controls even when their permission codes match.
  return matched
})
const businessGroups = computed(() => {
  const groups = new Map()
  for (const item of businessItems.value) {
    const key = item.categoryCode || 'OTHER'
    if (!groups.has(key)) groups.set(key, { key,name:item.categoryName || '其他权限',items:[] })
    groups.get(key).items.push(item)
  }
  return [...groups.values()]
})
const metadataFields = ['roleName','roleKey','roleSort','status','menuCheckStrictly']
function comparable(data) {
  return metadataFields.map(key => key === 'roleSort' ? Number(data?.[key]) : data?.[key])
}
const changed = computed(() => !!form.value && (form.value.roleId == null
  || JSON.stringify(comparable(form.value)) !== JSON.stringify(comparable(original.value))
  || JSON.stringify(numericIds(selected.value)) !== JSON.stringify(numericIds(initialSelected.value))))
const selectedRoleId = computed(() => form.value?.roleId == null ? '' : String(form.value.roleId))
const affectedCount = computed(() => (previewData.value?.employees || []).filter(row=>row.changed !== false).length)

const businessDescriptions = {
  'mes:plating:work': { name:'电镀基础作业', detail:'登记外发、回货，查看本岗任务' },
  'mes:plating:manage': { name:'电镀质检与异常管理', detail:'电镀质检、返镀与更正' },
}
function businessDetail(item) {
  return businessDescriptions[item.permission]?.detail || (item.label !== labelFor(item) ? item.label : '')
}
function labelFor(item) {
  if (businessDescriptions[item.permission]) return businessDescriptions[item.permission].name
  const readable = permissionLabel(item.permission)
  return item.permission && readable !== item.permission ? readable : item.label || item.permission || ('权限 #' + item.id)
}
function roleSummary(role) {
  const labels = (role.permissions || []).filter(key=>key && key!=='*:*:*')
    .map(key=> businessDescriptions[key]?.name || permissionLabel(key))
    .filter(label=>label && !label.includes(':'))
  const shown = [...new Set(labels)].slice(0,2)
  return shown.length ? shown.join('、') + (labels.length>shown.length?' 等':'') : role.categoryName
}
function resetPreview() {
  ++previewSequence
  previewOpen.value = false
  previewBusy.value = false
  previewError.value = ''
  previewData.value = null
}
function resetEditor() {
  ++detailSequence
  detailBusy.value = false
  detailError.value = ''
  context.value = null
  selectedRole.value = null
  form.value = null
  original.value = null
  selected.value = new Set()
  initialSelected.value = new Set()
  resetPreview()
}
function discard() {
  if (!original.value) return
  form.value = { ...original.value }
  selected.value = new Set(initialSelected.value)
  formError.value = ''
  resetPreview()
}
async function mayDiscard() {
  if (saving.value || previewBusy.value) return false
  if (!changed.value) return true
  try {
    await ElMessageBox.confirm('当前修改尚未保存，确定放弃吗？','未保存修改',{type:'warning',confirmButtonText:'放弃修改',cancelButtonText:'继续编辑'})
    return true
  } catch { return false }
}
async function loadList(initial = false) {
  listBusy.value = true
  listError.value = ''
  try {
    const { data } = await api('/mes/staff/roles')
    roles.value = data.roles || []
    categories.value = data.categories || []
    ready.value = true
    if (initial && !mobile.value) {
      const role = filteredRoles.value.find(item => item.editable !== false && String(item.id)!=='1') || filteredRoles.value[0]
      if (role) await openRole(role, true)
    }
    return true
  } catch (error) { listError.value = error.message; return false }
  finally { listBusy.value = false }
}
function search() { roleQuery.value = searchRole.value }
async function changeCategory(value) {
  if (category.value === value) return
  category.value = value
}
function assignContext(data, row, source = null) {
  resetPreview()
  context.value = data
  selectedRole.value = row || source?.row || null
  const raw = data.role || {}
  const role = {
    ...raw,
    roleId: raw.roleId ?? null, roleName: raw.roleName || '', roleKey: raw.roleKey || '',
    roleSort: Number(raw.roleSort ?? 1), status: String(raw.status ?? '0'),
    menuCheckStrictly: raw.menuCheckStrictly !== false && raw.menuCheckStrictly !== 0,
  }
  if (source) {
    role.roleId = null
    role.roleName = (source.form.roleName + '副本').slice(0,30)
    role.roleKey = ''
    role.roleSort = source.form.roleSort
    role.status = source.form.status
    role.menuCheckStrictly = source.form.menuCheckStrictly
  }
  original.value = { ...role }
  form.value = { ...role }
  const rawIds = data.checkedKeys ?? raw.menuIds ?? []
  const available = new Set((data.permissionItems || []).map(item=>String(item.id)))
  // A copy is a newly created role. Historical missing menu IDs may be
  // retained by an existing role but cannot be assigned to a fresh key.
  const copyIds = source?.ids.filter(id=>available.has(String(id)))
  initialSelected.value = idSet(copyIds || rawIds)
  if (source && copyIds.length < source.ids.length) ElMessage.warning('副本缺少已不可用的历史权限，请在全部权限中核对。')
  selected.value = new Set(initialSelected.value)
  expanded.value = new Set()
  treeSearch.value = ''; treeKeyword.value = ''; onlyAssigned.value = false
  tab.value = source || role.roleId == null ? 'all' : 'business'
  formError.value = ''
  uncertain.value = false
  if (mobile.value) mobilePage.value = 'editor'
  if (role.roleId == null) openDetails()
}
async function openRole(row, force = false) {
  if (!force && selectedRoleId.value === String(row.id) && form.value) {
    if (mobile.value) mobilePage.value = 'editor'
    return
  }
  if (!force && !await mayDiscard()) return
  if (saving.value && !force) return
  resetEditor()
  selectedRole.value = row
  if (mobile.value) mobilePage.value = 'editor'
  const current = ++detailSequence
  detailBusy.value = true
  try {
    const { data } = await api('/mes/staff/roles/' + row.id)
    if (current === detailSequence) assignContext(data, row)
  } catch (error) {
    if (current === detailSequence) detailError.value = error.message
  } finally { if (current === detailSequence) detailBusy.value = false }
}
async function startNew(copy = false) {
  if (copy && (!form.value || !editable.value)) return
  if (!await mayDiscard()) return
  const source = copy ? { row:selectedRole.value, form:{...original.value}, ids:numericIds(initialSelected.value) } : null
  resetEditor()
  if (mobile.value) mobilePage.value = 'editor'
  const current = ++detailSequence
  detailBusy.value = true
  try {
    const { data } = await api('/mes/staff/roles/new-context')
    if (current === detailSequence) assignContext(data, null, source)
  } catch (error) {
    if (current === detailSequence) detailError.value = error.message
  } finally { if (current === detailSequence) detailBusy.value = false }
}
function openDetails() {
  if (!form.value) return
  detailsDraft.value = { ...form.value }
  detailsOpen.value = true
}
function validateRole(data) {
  if (!data?.roleName?.trim() || !data?.roleKey?.trim()) return '请填写角色名称与标识。'
  if (data.roleName.trim().length > 30 || data.roleKey.trim().length > 100) return '角色名称或标识长度超限。'
  if (data.roleId == null && !/^[A-Za-z][A-Za-z0-9_-]{0,99}$/.test(data.roleKey.trim())) return '角色标识以字母开头，仅允许字母、数字、下划线和连字符。'
  if (!Number.isInteger(Number(data.roleSort)) || Number(data.roleSort) < 0 || data.roleSort === '' || data.roleSort == null || Number(data.roleSort)>2147483647) return '排序必须为非负整数。'
  return ''
}
function acceptDetails() {
  if (!editable.value) { detailsOpen.value = false; return }
  const message = validateRole(detailsDraft.value)
  if (message) { ElMessage.error(message); return }
  form.value = { ...detailsDraft.value, roleName:detailsDraft.value.roleName===original.value?.roleName?detailsDraft.value.roleName:detailsDraft.value.roleName.trim(),roleKey:locked.value?original.value.roleKey:detailsDraft.value.roleKey.trim(),roleSort:Number(detailsDraft.value.roleSort) }
  detailsOpen.value = false
  formError.value = ''
}
async function backToList() {
  if (!await mayDiscard()) return
  resetEditor()
  mobilePage.value = 'list'
}
async function cancel() {
  if (form.value?.roleId == null) { await backToList(); return }
  discard()
  if (mobile.value) mobilePage.value = 'list'
}
async function reloadRole() {
  if (!await mayDiscard()) return
  const row = selectedRole.value
  const pendingKey = uncertain.value && form.value?.roleId == null ? form.value.roleKey : ''
  if (!await loadList()) return
  const pendingRole = pendingKey ? roles.value.find(item=>item.key===pendingKey) : null
  if (pendingRole) { await openRole(pendingRole,true); return }
  if (row && form.value?.roleId != null) { await openRole(roles.value.find(item => String(item.id)===String(row.id)) || row, true) }
  else { resetEditor(); await startNew() }
}
function updateMenu(id, next) {
  if (!editable.value || saving.value) return
  selected.value = toggleMenu(index.value, selected.value, id, next, !!form.value.menuCheckStrictly)
}
function toggleExpand(id) {
  const next = new Set(expanded.value)
  if (next.has(id)) next.delete(id)
  else next.add(id)
  expanded.value = next
}
function expandAll() { expanded.value = new Set([...index.value.values()].filter(value => value.children.length).map(value=>value.id)) }
function collapseAll() { expanded.value = new Set() }
function searchTree() { treeKeyword.value = treeSearch.value }
function body() {
  return {
    roleName:form.value.roleName===original.value?.roleName?form.value.roleName:form.value.roleName.trim(),roleKey:locked.value?original.value.roleKey:form.value.roleKey.trim(),roleSort:Number(form.value.roleSort),
    status:form.value.status,menuCheckStrictly:!!form.value.menuCheckStrictly,
    menuIds:numericIds(selected.value),
    ...(form.value.roleId == null ? {} : { version:context.value.version })
  }
}
function valid() {
  const message = validateRole(form.value)
  if (message) { formError.value = message;openDetails();return false }
  return !uncertain.value
}
function messageFor(error) {
  return error.code===409 ? error.message+'。请重新加载角色后核对权限。' : error.message
}
async function preview() {
  if (!editable.value || saving.value || previewBusy.value || !valid()) return
  resetPreview()
  formError.value = ''
  previewOpen.value = true
  const current = ++previewSequence
  if (form.value.roleId == null) {
    previewData.value = { added:assignedItems.value, removed:[], employees:[], templates:[], metadataChanged:true }
    return
  }
  previewBusy.value = true
  try {
    const { data } = await api('/mes/staff/roles/'+form.value.roleId+'/preview',{method:'POST',body:body()})
    if (current === previewSequence) previewData.value = data
  } catch (error) {
    if (current === previewSequence) { previewError.value = messageFor(error); if (error.code===409) formError.value = previewError.value }
  } finally { if (current === previewSequence) previewBusy.value = false }
}
async function save() {
  if (!previewData.value || previewData.value.blocked || saving.value || !valid()) return
  const id = form.value.roleId
  if (id != null && !previewData.value.impactVersion) {
    previewError.value = '缺少影响预览凭据，请重新预览。'
    return
  }
  saving.value = true
  previewError.value = ''
  const payload = { ...body(), ...(id == null ? {} : { impactVersion:previewData.value.impactVersion }) }
  try {
    const { data } = await api(id == null?'/mes/staff/roles':'/mes/staff/roles/'+id,{method:id == null?'POST':'PUT',body:payload})
    original.value = {...form.value}
    initialSelected.value = new Set(selected.value)
    resetPreview()
    ElMessage.success('角色权限已保存')
    if (await loadList()) {
      const next = roles.value.find(item => String(item.id) === String(data?.role?.roleId ?? data?.roleId ?? data?.id ?? id))
        || (id == null ? roles.value.find(item=>item.key===payload.roleKey) : null)
      if (next) { category.value = next.categoryCode || ''; roleQuery.value='';searchRole.value='';await openRole(next,true) }
      else resetEditor()
    } else resetEditor()
  } catch (error) {
    previewError.value = messageFor(error)
    if (error.code===409) formError.value = previewError.value
    if (error.uncertain) {
      uncertain.value = true
      previewError.value = '保存结果尚未确认。请关闭预览并重新加载角色，核对是否已经保存。'
      formError.value = previewError.value
    }
  } finally { saving.value = false }
}
function closePreview() { if (!saving.value) resetPreview() }
onMounted(() => loadList(true))
onBeforeRouteLeave(async()=> await mayDiscard())
watch([selected,form],()=>{ if (previewOpen.value && !saving.value) resetPreview() },{deep:true})
watch(mobile, async value=>{ if (!value && !form.value && !detailBusy.value && filteredRoles.value.length) await openRole(filteredRoles.value.find(item=>item.editable!==false)||filteredRoles.value[0],true) })
</script>

<template>
  <div class="management-page role-page">
    <Teleport defer to="#management-header">
      <div class="management-heading"><h1>角色权限</h1></div>
    </Teleport>
    <div class="role-page-heading" v-if="!mobile || mobilePage==='list'">
      <p class="management-intro">角色控制员工可以执行的操作，保存前查看影响。</p>
      <el-button type="primary" :disabled="!ready || saving" :aria-describedby="!ready||saving?'role-list-reason':undefined" @click="startNew()">＋ 新增角色</el-button>
    </div>
    <p v-if="!ready||saving" id="role-list-reason" class="action-reason" role="status">{{saving?'正在保存角色，请等待。':listError?'角色列表读取失败，请重试。':'正在读取角色列表，请等待。'}}</p><el-alert v-if="listError" :title="listError" type="error" :closable="false"><el-button link @click="loadList(true)">重新加载</el-button></el-alert>
    <p v-if="!ready && listBusy" role="status" class="role-hint">正在读取角色列表，请等待。</p>
    <div v-if="ready" class="role-workspace" :class="{'role-mobile-editor':mobilePage==='editor'}">
      <aside v-if="!mobile || mobilePage==='list'" class="role-sidebar" aria-label="角色列表">
        <h3 v-if="!mobile">选择角色</h3>
        <div class="role-filters">
          <div class="role-filter-select"><select :value="category" aria-label="角色分类" @change="changeCategory($event.target.value)"><option value="">全部分类</option><option v-for="item in categories" :key="item.code" :value="item.code">{{item.name}}</option></select><ArrowDown aria-hidden="true" /></div>
          <div class="role-filter-select"><select v-model="statusFilter" aria-label="角色状态筛选"><option value="">全部状态</option><option value="0">启用</option><option value="1">停用</option></select><ArrowDown aria-hidden="true" /></div>
          <form class="role-search" @submit.prevent="search"><label class="role-search-input"><Search/><input v-model="searchRole" placeholder="搜索角色" aria-label="搜索角色" /></label><el-button v-if="mobile" native-type="submit" type="primary">查询</el-button></form>
        </div>
        <p class="role-hint role-list-count">{{filteredRoles.length}} 个角色</p>
        <button v-for="item in filteredRoles" :key="item.id" class="role-list-item" :class="{active:selectedRoleId===String(item.id)}" :disabled="saving" :aria-describedby="saving?'role-list-reason':undefined" type="button" @click="openRole(item)">
          <span class="role-list-main"><strong>{{item.name}}</strong><small>{{roleSummary(item)}} · {{item.employeeCount||0}} 人使用</small></span>
          <span class="role-list-end"><span class="role-pill" :class="{muted:String(item.status)!=='0'}">{{String(item.status)==='0'?'启用':'停用'}}</span><span v-if="mobile" class="role-link">{{item.editable===false?'查看':'配置'}} ›</span></span>
        </button>
        <p v-if="!filteredRoles.length" class="role-hint">暂无符合条件的角色。</p>
      </aside>
      <section v-if="!mobile || mobilePage==='editor'" class="role-editor">
        <button v-if="mobile" class="role-back" type="button" @click="backToList"><ArrowLeft/> 返回角色列表</button>
        <p v-if="detailBusy" role="status" class="role-hint">正在读取角色权限，请等待。</p>
        <el-alert v-if="detailError" :title="detailError" type="error" :closable="false"><el-button link @click="reloadRole">重试</el-button></el-alert>
        <template v-if="form && !detailBusy">
          <div class="role-pane-heading">
            <div><h2>{{form.roleName || '新增角色'}} <span v-if="form.roleId!=null" class="role-pill" :class="{muted:form.status!=='0'}">{{form.status==='0'?'启用':'停用'}}</span></h2>
              <p class="role-hint">{{categoryName}} · 关联 {{context.templateCount||0}} 个岗位 · {{context.employeeCount||0}} 人</p>
            </div>
            <div class="role-actions"><el-button @click="openDetails">角色资料</el-button><el-button v-if="form.roleId!=null && editable" @click="startNew(true)">复制角色</el-button></div>
          </div>
          <p v-if="!editable||saving" id="role-editor-reason" class="action-reason" role="status">{{!editable?'系统内置角色仅供查看，此角色不可编辑。':'正在保存角色，请等待。'}}</p>
          <nav class="role-tabs" aria-label="权限配置方式">
            <button type="button" :class="{active:tab==='business'}" :aria-pressed="tab==='business'" @click="tab='business'">业务权限</button>
            <button type="button" :class="{active:tab==='all'}" :aria-pressed="tab==='all'" @click="tab='all'">全部权限</button>
          </nav>
          <div v-if="tab==='business'" class="role-business">
            <div v-if="!businessGroups.length" class="role-notice">暂无本类业务权限。可在全部权限中选择。</div>
            <section v-for="group in businessGroups" :key="group.key" class="role-business-group">
              <h3>{{group.name}}</h3>
              <label v-for="item in group.items" :key="item.id" class="role-business-item">
                <input type="checkbox" :checked="selected.has(String(item.id))" :disabled="!editable||saving||!index.has(String(item.id))" :aria-describedby="!editable||saving?'role-editor-reason':!index.has(String(item.id))?'role-historical-item-reason'+item.id:undefined" @change="updateMenu(item.id,$event.target.checked)" />
                <span><strong>{{labelFor(item)}}</strong><small v-if="businessDetail(item)">{{businessDetail(item)}}</small><small v-if="!index.has(String(item.id))" :id="'role-historical-item-reason'+item.id" class="action-reason">历史权限不可通过业务页调整，请在全部权限核对。</small></span>
                <span v-if="selected.has(String(item.id))" class="role-pill">已授权</span>
              </label>
            </section>
            <div class="role-more"><div><strong>更多权限</strong><p class="role-hint">保留所有原始系统和高级权限。</p></div><el-button @click="tab='all'">查看全部权限 ›</el-button></div>
          </div>
          <div v-else class="role-all">
            <div class="role-tree-heading"><strong>原始权限树</strong><small>{{index.size}} 个权限节点 · 已授权 {{assignedItems.length}} 项</small></div>
            <div class="role-tree-toolbar">
              <form class="role-search" @submit.prevent="searchTree"><label class="role-search-input"><Search/><input v-model="treeSearch" aria-label="搜索权限名称" placeholder="搜索权限名称"/></label><el-button v-if="mobile" type="primary" native-type="submit">查询</el-button></form>
              <div class="role-tree-tools"><label><input v-model="onlyAssigned" type="checkbox"/>只看已授权</label><label><input v-model="form.menuCheckStrictly" :disabled="!editable||saving" :aria-describedby="!editable||saving?'role-editor-reason':undefined" type="checkbox"/>父子联动</label>
                <button class="role-link" type="button" @click="expandAll">展开全部</button><button class="role-link" type="button" @click="collapseAll">收起全部</button></div>
            </div>
            <div class="role-tree-layout">
              <section class="role-tree-box" aria-label="原始权限树">
                <div class="role-tree-title">原始权限树 <small>{{index.size}} 个节点</small></div>
                <div class="role-tree-scroll">
                  <div v-for="row in rows" :key="row.id" class="role-tree-row" :class="{selected:selected.has(row.id)}" :style="{'--role-depth': Math.min(row.depth,8)}">
                    <button v-if="row.children" type="button" class="role-expand" :aria-label="(row.open?'收起':'展开')+row.label" :aria-expanded="row.open" @click="toggleExpand(row.id)"><ArrowDown v-if="row.open"/><ArrowRight v-else /></button>
                    <span v-else class="role-expand-placeholder"></span>
                    <label class="role-tree-checkbox"><input type="checkbox" :aria-label="row.label" :checked="checkState(index,selected,row.id,form.menuCheckStrictly).checked" :indeterminate.prop="checkState(index,selected,row.id,form.menuCheckStrictly).mixed" :disabled="!editable||saving" :aria-describedby="!editable||saving?'role-editor-reason':undefined" @change="updateMenu(row.id,$event.target.checked)" /><span>{{row.label}}</span></label>
                    <small v-if="row.children && !mobile">{{row.children}} 项</small>
                  </div>
                  <p v-if="!rows.length" class="role-hint">没有符合条件的权限。</p>
                </div>
                <div class="role-tree-footer">向下滚动查看全部权限节点</div>
              </section>
              <aside v-if="!mobile" class="role-assigned"><h3>已授权 {{assignedItems.length}} 项</h3><p v-if="!assignedItems.length" class="role-hint">尚未授权</p><ul><li v-for="item in assignedItems" :key="item.id">{{item.label || labelFor(item)}} <span class="role-pill">已授权</span></li></ul></aside>
            </div>
            <div v-if="historicalItems.length" class="role-history">
              <strong>原有历史授权（未列入当前权限树）</strong>
              <p class="role-hint">默认保留。只有明确取消勾选才会移除。</p>
              <label v-for="item in historicalItems" :key="item.id" class="role-business-item"><input type="checkbox" checked :disabled="!editable||saving" :aria-describedby="!editable||saving?'role-editor-reason':undefined" @change="updateMenu(item.id,$event.target.checked)" />{{item.label}}</label>
            </div>
          </div>
          <div v-if="formError" class="role-form-error"><el-alert :title="formError" type="error" :closable="false"/><el-button link @click="reloadRole">重新加载角色</el-button></div>
          <div class="role-notice role-count-notice">已授权 {{assignedItems.length}} 项 · 共享角色的修改会影响持有该角色的员工。</div>
          <div class="role-save-bar" v-if="editable"><small v-if="saving||previewBusy||uncertain" id="role-save-reason" class="action-reason" role="status">{{uncertain?'保存结果待核对，请重新加载角色。':saving?'正在保存，请等待。':'正在读取影响范围，请等待。'}}</small><span class="role-hint" v-if="!mobile">查看权限变更与关联员工后确认</span><el-button :disabled="saving" :aria-describedby="saving?'role-save-reason':undefined" @click="cancel">取消</el-button><el-button type="primary" :loading="previewBusy" :disabled="saving||uncertain" :aria-describedby="saving||previewBusy||uncertain?'role-save-reason':undefined" @click="preview">预览并保存</el-button></div>
        </template>
        <p v-else-if="!detailBusy && !detailError" class="role-hint">请选择一个角色进行配置。</p>
      </section>
    </div>
    <el-dialog v-model="detailsOpen" title="角色资料" width="520px" class="role-dialog" :close-on-click-modal="false">
      <div v-if="detailsDraft" class="role-detail-grid"><p v-if="!editable||locked" id="role-detail-reason" class="action-reason">{{!editable?'系统内置角色仅供查看。':'角色标识锁定，兼容原有生产流程。'}}</p>
        <label>角色名称<input v-model="detailsDraft.roleName" maxlength="30" :disabled="!editable" :aria-describedby="!editable?'role-detail-reason':undefined" aria-label="角色名称"/></label>
        <label>角色标识<input v-model="detailsDraft.roleKey" maxlength="100" :disabled="!editable||locked" :aria-describedby="!editable||locked?'role-detail-reason':undefined" aria-label="角色标识"/></label>
        <label>排序<input v-model.number="detailsDraft.roleSort" min="0" step="1" type="number" :disabled="!editable" :aria-describedby="!editable?'role-detail-reason':undefined" aria-label="排序"/></label>
        <label>状态<select v-model="detailsDraft.status" :disabled="!editable" :aria-describedby="!editable?'role-detail-reason':undefined" aria-label="角色启用状态"><option value="0">启用</option><option value="1">停用</option></select></label>
        <p class="role-hint">资料修改与权限一并预览及保存。</p>
      </div>
      <template #footer><el-button @click="detailsOpen=false">取消</el-button><el-button type="primary" @click="acceptDetails">{{editable?'应用资料':'关闭'}}</el-button></template>
    </el-dialog>
    <el-dialog v-model="previewOpen" title="确认权限变更" width="680px" class="role-dialog role-preview-dialog" :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving" @closed="closePreview">
      <p v-if="previewBusy||saving||previewData?.blocked||uncertain||!previewData" id="role-preview-reason" class="action-reason" role="status">{{saving?'正在保存权限，请等待。':previewBusy?'正在读取影响范围，请等待。':uncertain?'保存结果待核对，请重新加载角色。':previewData?.blocked?'本次修改存在不兼容授权，请先处理上方问题。':'请先完成影响预览。'}}</p>
      <el-alert v-if="previewError" :title="previewError" type="error" :closable="false" />
      <template v-if="previewData"><el-alert v-for="reason in previewData.blocking||[]" :key="reason" :title="reason" type="error" :closable="false" /><el-alert v-for="warning in previewData.warnings||[]" :key="warning" :title="warning" type="warning" :closable="false" />
        <p class="role-hint">{{form?.roleName}} · 关联员工 {{(previewData.employees||[]).length}} 人 · 权限变化 {{affectedCount}} 人</p>
        <div class="role-impact"><h3>增加权限 {{(previewData.added||[]).length}} 项</h3><ul><li v-for="item in previewData.added||[]" :key="item.id">{{item.label || labelFor(item)}} <span class="role-pill">增加</span></li></ul></div>
        <div class="role-impact"><h3>移除权限 {{(previewData.removed||[]).length}} 项</h3><ul><li v-for="item in previewData.removed||[]" :key="item.id">{{item.label || labelFor(item)}} <span class="role-pill warning">移除</span></li></ul></div>
        <div v-if="previewData.metadataChanged||previewData.statusChanged" class="role-notice">角色资料{{previewData.statusChanged?'及启用状态':''}}将更新。</div>
        <div class="role-impact"><h3>关联员工 {{(previewData.employees||[]).length}} 人</h3><p v-if="!(previewData.employees||[]).length" class="role-hint">暂无关联员工</p><ul><li v-for="employee in previewData.employees||[]" :key="employee.userId"><span><strong>{{employee.nickName||employee.userName}}</strong><small>{{employee.userName}}</small><small v-if="employee.addedPermissions?.length">新增：{{employee.addedPermissions.map(permissionLabel).join('、')}}</small><small v-if="employee.removedPermissions?.length">移除：{{employee.removedPermissions.map(permissionLabel).join('、')}}</small></span><span :class="['role-pill',employee.changed===false?'muted':'warning']">{{employee.changed===false?'授权不变':'受影响'}}</span></li></ul></div>
        <div class="role-impact"><h3>关联岗位 {{(previewData.templates||[]).length}} 个</h3><p v-if="!(previewData.templates||[]).length" class="role-hint">暂无关联岗位</p><ul><li v-for="template in previewData.templates||[]" :key="template.id">{{template.name}} <span class="role-pill muted">关联模板</span></li></ul></div>
      </template>
      <template #footer><el-button :disabled="saving" :aria-describedby="saving?'role-preview-reason':undefined" @click="closePreview">返回核对</el-button><el-button v-if="previewError&&!previewData&&!uncertain" @click="preview">重新预览</el-button><el-button type="primary" :loading="saving" :disabled="!previewData||previewData.blocked||previewBusy||uncertain" :aria-describedby="!previewData||previewData.blocked||previewBusy||saving||uncertain?'role-preview-reason':undefined" @click="save">确认保存</el-button></template>
    </el-dialog>
  </div>
</template>
