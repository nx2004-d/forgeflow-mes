<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Folder, Search } from '@element-plus/icons-vue'
import { api } from '../api'
import { useSession } from '../session'
import { useMobile } from '../use-mobile'
import { useStaffCatalog } from '../staff-directory'
import '../styles/staff-directory.css'

const session = useSession(), mobile = useMobile()
const admin = computed(() => Number(session.user?.userId) === 1)
const { catalog, catalogReady, loadCatalog } = useStaffCatalog()
const rows = ref([]), loading = ref(false), error = ref(''), loaded = ref(false)
const group = ref('ALL'), search = ref(''), keyword = ref(''), status = ref('')
const saving = ref(false), editing = ref(false), dialog = ref(false), form = ref({}), original = ref(null), formError = ref('')
const impactDialog = ref(false), impactBusy = ref(false), impactError = ref(''), impactRows = ref([]), impactTargets = ref([])
let sequence = 0, impactSequence = 0
const groupDefinitions = [
  { code:'ARTWORK', label:'图稿与刻模', departments:['ARTWORK','MOULD'], nodes:['FORGEFLOW-N001','FORGEFLOW-N002'] },
  { code:'STAMPING', label:'冲压', departments:['STAMPING'], nodes:['FORGEFLOW-N005'] },
  { code:'PLATING', label:'电镀', departments:['PLATING'], nodes:['FORGEFLOW-N008','FORGEFLOW-N009'] },
  { code:'COLORING', label:'上色', departments:['COLORING'], nodes:['FORGEFLOW-N011','FORGEFLOW-N013','FORGEFLOW-N014'] },
  { code:'PRINTING', label:'印刷', departments:['PRINTING'], nodes:['FORGEFLOW-N015','FORGEFLOW-N016','FORGEFLOW-N017'] },
  { code:'QUALITY', label:'品质检验', departments:['QUALITY'], nodes:['FORGEFLOW-N025','FORGEFLOW-N026'] },
  { code:'PACKAGING', label:'包装', departments:['PACKAGING'], nodes:['FORGEFLOW-N020'] },
  { code:'SHIPPING', label:'出货', departments:['SHIPPING'], nodes:['FORGEFLOW-N021'] }
]
function linkedDepartments(row) {
  return catalog.value.departments.filter(item => (item.workshopCodes || []).includes(row.workshopCode))
}
function linkedTemplates(row) {
  return catalog.value.templates.filter(item => (item.workshopIds || []).some(id => String(id) === String(row.workshopId)))
}
function groupFor(row) {
  if (row.enableFlag !== 'Y') return 'HISTORY'
  const linked = linkedDepartments(row)
  const known = groupDefinitions.find(item => item.nodes.includes(row.workshopCode))
    || groupDefinitions.find(item => linked.some(dept => item.departments.includes(dept.code)))
  if (known) return known.code
  return linked[0] ? 'DEPT:' + linked[0].code : 'OTHER'
}
const groups = computed(() => {
  const base = [{code:'ALL',label:'全部工序'}, ...groupDefinitions]
  for (const dept of catalog.value.departments) {
    if (rows.value.some(row => groupFor(row) === 'DEPT:' + dept.code)) {
      base.push({code:'DEPT:' + dept.code,label:dept.name})
    }
  }
  return [...base,{code:'OTHER',label:'其他工序'},{code:'HISTORY',label:'历史及停用'}].map(item => ({
    ...item, count:item.code === 'ALL' ? rows.value.length : rows.value.filter(row => groupFor(row) === item.code).length
  }))
})
const selectedGroup = computed(() => groups.value.find(item => item.code === group.value) || groups.value[0])
const groupRows = computed(() => rows.value.filter(row => group.value === 'ALL' || groupFor(row) === group.value))
const filtered = computed(() => groupRows.value.filter(row =>
  (!status.value || row.enableFlag === status.value) &&
  (!keyword.value || [row.workshopName,row.workshopCode].some(value => String(value || '').toLowerCase().includes(keyword.value.toLowerCase())))
))
const associatedDepartments = computed(() => [...new Map(groupRows.value.flatMap(linkedDepartments).map(item => [item.code,item])).values()])
const associatedTemplates = computed(() => [...new Map(groupRows.value.flatMap(linkedTemplates).map(item => [item.id,item])).values()])
const protectedCode = computed(() => !!original.value && /^FORGEFLOW-[ND]\d+$/i.test(original.value.workshopCode || ''))
function chooseGroup(code) {
  group.value = code
  status.value = ''
}
function findRows() {
  keyword.value = search.value.trim()
}
async function load() {
  const current = ++sequence
  loading.value = true
  loaded.value = false
  error.value = ''
  try {
    const result = []
    let pageNum = 1
    while (true) {
      const response = await api('/mes/md/workshop/list',{ query:{pageNum,pageSize:100} })
      if (sequence !== current) return
      const page = response.rows || []
      if (!page.length && result.length < Number(response.total || 0)) throw new Error('工序列表不完整，请刷新后重试。')
      if (page.some(row => result.some(old => old.workshopId === row.workshopId))) throw new Error('工序分页返回重复记录，请刷新后重试。')
      result.push(...page)
      if (result.length >= Number(response.total || 0)) break
      pageNum++
    }
    rows.value = result.sort((a,b) => Number(a.attr3 || 0) - Number(b.attr3 || 0) || Number(a.workshopId)-Number(b.workshopId))
    if (!groups.value.some(item => item.code === group.value)) group.value = 'ALL'
    loaded.value = true
  } catch (e) {
    if (sequence === current) { rows.value=[];error.value=e.message }
  } finally {
    if (sequence === current) loading.value=false
  }
}
async function edit(row) {
  if (editing.value || saving.value) return
  editing.value = true
  error.value = ''
  formError.value = ''
  try {
    form.value = row ? (await api('/mes/md/workshop/'+row.workshopId)).data
      : {workshopCode:'',workshopName:'',attr3:10,enableFlag:'Y',remark:''}
    original.value = row ? {...form.value} : null
    dialog.value = true
  } catch (e) { error.value = e.message }
  finally { editing.value = false }
}
async function save() {
  if (saving.value) return
  if (!form.value.workshopCode?.trim() || !form.value.workshopName?.trim()) {formError.value='请填写工序编码与名称';return}
  if (protectedCode.value && form.value.workshopCode !== original.value.workshopCode) { formError.value='内置工序编码需保留。';return }
  if (original.value && (String(form.value.attr3) !== String(original.value.attr3) ||
    form.value.enableFlag !== original.value.enableFlag || form.value.workshopCode !== original.value.workshopCode)) {
    try {
      await ElMessageBox.confirm('顺序、启用状态或编码变更可能影响在途订单。请核对相关工序后确认。','确认工序变更',
        {confirmButtonText:'确认保存',cancelButtonText:'返回检查',type:'warning'})
    } catch { return }
  }
  saving.value = true
  formError.value = ''
  try {
    await api('/mes/md/workshop',{method:form.value.workshopId?'PUT':'POST',body:form.value})
    dialog.value=false
    ElMessage.success('工序已保存')
    await load()
    if (admin.value) await loadCatalog()
  } catch(e) { formError.value=e.message }
  finally { saving.value=false }
}
async function showImpact(row) {
  if (!admin.value) return
  const current = ++impactSequence
  impactTargets.value = row ? [row] : groupRows.value.slice()
  impactDialog.value=true
  impactRows.value=[]
  impactError.value=''
  impactBusy.value=true
  try {
    const {data}=await api('/mes/staff/workshops/impact')
    if (current !== impactSequence) return
    const counts=new Map((data||[]).map(item=>[String(item.workshopId),item]))
    impactRows.value=impactTargets.value.map(item=>({
      workshopId:item.workshopId, name:item.workshopName,
      relatedOrders:counts.get(String(item.workshopId))?.relatedOrders||0,
      unfinishedOrders:counts.get(String(item.workshopId))?.unfinishedOrders||0
    }))
  } catch(e) { if (current===impactSequence) impactError.value=e.message }
  finally { if (current===impactSequence) impactBusy.value=false }
}
function closeImpact(){ ++impactSequence;impactDialog.value=false;impactBusy.value=false }
onMounted(async()=>{
  await Promise.all([load(),admin.value?loadCatalog():Promise.resolve()])
})
</script>

<template>
  <div class="management-page staff-page">
    <Teleport defer to="#management-header"><div class="management-heading"><h1>生产工序</h1></div></Teleport>
    <div class="staff-intro-row"><p class="management-intro">按生产环节维护工序、顺序和启停状态。</p><el-button v-if="session.can('mes:md:workshop:add')" type="primary" @click="edit(null)">＋ 新增工序</el-button></div>
    <p v-if="loading" class="staff-loading" role="status">正在读取工序，请等待。</p>
    <el-alert v-if="error" :title="error" type="error" :closable="false"><el-button type="primary" link @click="load">重新加载</el-button></el-alert>
    <div v-if="loaded" class="staff-split">
      <aside v-if="!mobile" class="staff-department-nav" aria-label="生产环节">
        <div class="staff-dept-heading"><strong>生产环节</strong></div>
        <button v-for="item in groups" :key="item.code" type="button" class="staff-dept-row" :class="{selected:group===item.code}" :aria-pressed="group===item.code" @click="chooseGroup(item.code)">
          <Folder/><span>{{item.label}}</span><span class="staff-dept-count">{{item.count}}</span>
        </button>
      </aside>
      <section class="staff-main">
        <div v-if="!mobile" class="staff-pane-heading">
          <div><h2>{{selectedGroup.label}} <small>{{groupRows.length}} 个工序</small></h2><p v-if="associatedDepartments.length" class="staff-hint">责任部门　{{associatedDepartments.map(item=>item.name).join('、')}}</p></div>
          <el-button v-if="admin" @click="showImpact(null)">检查在途影响</el-button>
        </div>
        <form class="workshop-filters" role="search" @submit.prevent="findRows">
          <select v-if="mobile" :value="group" aria-label="生产环节筛选" @change="chooseGroup($event.target.value)"><option v-for="item in groups" :key="item.code" :value="item.code">{{item.label}} · {{item.count}}</option></select>
          <label class="staff-search"><Search/><input v-model="search" aria-label="搜索工序" placeholder="搜索工序名称或编码"/></label>
          <select v-model="status" aria-label="工序状态"><option value="">全部状态</option><option value="Y">启用</option><option value="N">停用</option></select>
          <el-button type="primary" native-type="submit">查询</el-button>
        </form>
        <div v-if="mobile" class="staff-subheading"><span>共 {{filtered.length}} 个工序</span><button v-if="admin" class="staff-link" @click="showImpact(null)">检查在途影响 ›</button></div>
        <p v-if="editing" id="workshop-edit-status" class="action-reason" role="status">正在读取工序资料，请等待。</p><article v-for="row in filtered" :key="row.workshopId" class="workshop-config-row">
          <span class="workshop-sequence">{{row.attr3??'—'}}</span>
          <div class="workshop-config-data"><strong>{{row.workshopName}}</strong><small>{{row.workshopCode}}<template v-if="linkedDepartments(row).length"> · {{linkedDepartments(row).map(item=>item.name).join('、')}}</template></small></div>
          <span class="staff-pill" :class="{inactive:row.enableFlag!=='Y'}">{{row.enableFlag==='Y'?'启用':'停用'}}</span>
          <el-button v-if="session.can('mes:md:workshop:edit')&&session.can('mes:md:workshop:query')" :loading="editing" aria-describedby="workshop-edit-status" :link="mobile" type="primary" @click="edit(row)">编辑工序</el-button>
        </article>
        <p v-if="!filtered.length" class="staff-empty">暂无匹配工序</p>
        <section v-if="catalogReady&&associatedTemplates.length" class="staff-perm-block">
          <header class="staff-perm-heading"><h3>关联岗位</h3><router-link :to="{name:'staff-positions',query:associatedDepartments.length===1?{department:associatedDepartments[0].code}:{}}" class="staff-link">查看岗位 ›</router-link></header>
          <div class="staff-chip-group"><span v-for="item in associatedTemplates" :key="item.id" class="staff-chip" :class="{inactive:!item.enabled}">{{item.name}}</span></div>
        </section>
        <div v-if="admin&&catalogReady" class="staff-context-links"><span>工序归类及责任部门在部门管理中维护。</span><router-link :to="{name:'users',query:{manage:'1',...(associatedDepartments.length===1?{department:associatedDepartments[0].code}:{})}}" class="staff-link">部门管理 ›</router-link></div>
        <el-alert title="变更顺序或停用工序前先核对在途订单，历史工序记录保留。" type="warning" :closable="false" class="workshop-warning"/>
      </section>
    </div>
    <el-dialog class="directory-dialog" v-model="dialog" :title="form.workshopId?'编辑工序':'新增工序'" width="500px" :close-on-click-modal="false">
      <el-form label-position="top">
        <el-form-item label="工序编码"><el-input v-model="form.workshopCode" aria-label="工序编码" maxlength="64" :disabled="protectedCode" /><small v-if="protectedCode" class="action-reason">内置工序编码用于生产流程，保留原编码。</small></el-form-item>
        <el-form-item label="工序名称"><el-input v-model="form.workshopName" aria-label="工序名称" maxlength="255"/></el-form-item>
        <el-form-item v-if="original&&catalogReady" label="关联部门"><span>{{linkedDepartments(original).map(item=>item.name).join('、')||'未关联'}}</span></el-form-item>
        <el-form-item label="流转顺序"><el-input-number v-model="form.attr3" :min="1" :max="999999"/></el-form-item>
        <el-form-item label="启用状态"><el-switch v-model="form.enableFlag" active-value="Y" inactive-value="N" active-text="启用" inactive-text="停用"/></el-form-item>
        <el-form-item label="备注"><el-input v-model="form.remark" type="textarea" maxlength="500"/></el-form-item>
      </el-form>
      <el-button v-if="admin&&original" link type="primary" @click="showImpact(original)">检查该工序在途影响 ›</el-button>
      <el-alert v-if="formError" :title="formError" type="error" :closable="false"/>
      <template #footer><small v-if="saving" class="action-reason" role="status">正在保存工序，请等待。</small><el-button :disabled="saving" @click="dialog=false">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存工序</el-button></template>
    </el-dialog>
    <el-dialog v-model="impactDialog" title="在途订单影响检查" class="directory-dialog" width="620px" @closed="closeImpact">
      <p class="staff-hint">在途关联包含已完成及后续工序；未完成包含待接收、生产中及尚未到岗的工序。按原订单路线快照统计。</p>
      <p v-if="impactBusy" role="status" class="staff-loading">正在检查在途订单。</p>
      <el-alert v-if="impactError" :title="impactError" type="error" :closable="false"/>
      <div v-if="!impactBusy&&!impactError" class="staff-preview-list">
        <article v-for="item in impactRows" :key="item.workshopId"><strong>{{item.name}}</strong><small>在途关联 {{item.relatedOrders}} 单 · 未完成 {{item.unfinishedOrders}} 单</small></article>
        <p v-if="!impactRows.length" class="staff-empty">当前没有工序可检查。</p>
      </div>
      <template #footer><el-button @click="closeImpact">返回</el-button></template>
    </el-dialog>
  </div>
</template>

<style scoped>
.workshop-filters{display:flex;flex-wrap:wrap;gap:8px;align-items:center;margin-bottom:12px}
.workshop-filters .staff-search{flex:1;max-width:320px;min-width:180px}
.workshop-config-row{display:flex;align-items:center;gap:12px;padding:15px;margin-bottom:10px;border:1px solid #dce4dc;border-radius:8px;background:white;min-width:0}
.workshop-sequence{display:grid;place-items:center;min-width:40px;padding:7px;min-height:40px;background:#e7f1e8;color:#005f48;font-weight:650;border-radius:6px}
.workshop-config-data{flex:1;min-width:0;overflow-wrap:anywhere}
.workshop-config-data strong{display:block;color:#16483b;font-size:16px}
.workshop-config-data small{display:block;color:#65796e;font-size:12px;margin-top:3px}
.workshop-warning{margin-top:16px}
@media(max-width:900px){.workshop-filters{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:7px}.workshop-filters select{width:100%;min-width:0}.workshop-filters .staff-search{min-width:0;max-width:none;grid-row:2;grid-column:1/2}.workshop-filters .el-button{grid-row:2;grid-column:2}.workshop-config-row{padding:10px;gap:7px}.workshop-sequence{min-width:32px;min-height:34px}.workshop-config-data strong{font-size:15px}.workshop-config-row .el-button{padding:0;min-width:0;white-space:nowrap}.workshop-config-row .staff-pill{font-size:11px;padding:2px 5px}.workshop-config-row .el-button+.el-button{margin-left:0}}
</style>
