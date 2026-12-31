<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../api'
import { useRouter } from 'vue-router'
import { useSession } from '../session'
import { invalidateOrderDict } from '../order-dict'
import PageBoundary from '../components/PageBoundary.vue'

const session = useSession(), router = useRouter()
const salesPeople = ref([]), salesBusy = ref(false), salesError = ref('')
const canReadSales = computed(()=>session.can('mes:pro:workorder:add'))
async function loadSalesPeople() {
  if (!canReadSales.value || salesBusy.value) return
  salesError.value = ''
  salesBusy.value = true
  try {
    const {data}=await api('/mes/orders/execution/options')
    if (!Array.isArray(data?.sales)) throw Error('业务员选项格式无效，请重试。')
    salesPeople.value=data.sales
  } catch(e) {
    salesPeople.value=[]
    salesError.value=e.message || '业务员名单读取失败，请重试。'
  } finally {salesBusy.value=false}
}
const categories = ref([])
const rows = ref([])
const total = ref(0)
const page = ref(1)
const pageSize = 25
const query = reactive({ categoryCode: '', keyword: '', status: 'enabled' })
const busy = ref(false)
const error = ref('')
const stats = computed(() => {
  const list = categories.value
  return {
    categories: list.length,
    total: list.reduce((sum, item) => sum + (item.totalCount || 0), 0),
    enabled: list.reduce((sum, item) => sum + (item.enabledCount || 0), 0)
  }
})
const canAdd = computed(() => session.can('mes:order-dict:add'))
const canEdit = computed(() => session.can('mes:order-dict:edit'))

async function loadCategories() {
  const response = await api('/mes/order-dict/categories')
  categories.value = response.data || []
}
async function loadItems() {
  busy.value = true
  error.value = ''
  try {
    const response = await api('/mes/order-dict/items', {
      query: { categoryCode: query.categoryCode, keyword: query.keyword, status: query.status, pageNum: page.value, pageSize }
    })
    const data = response.data || {}
    rows.value = data.rows || []
    total.value = data.total || 0
  } catch (e) {
    error.value = e.message || '无法加载词典词条'
  } finally {
    busy.value = false
  }
}
async function refresh() {
  try { await loadCategories() } catch (e) { error.value = e.message || '无法加载词典分类' }
  await loadItems()
}
function pickCategory(code) {
  query.categoryCode = code
  page.value = 1
  loadItems()
}
function search() {
  page.value = 1
  loadItems()
}
function reset() {
  query.categoryCode = ''
  query.keyword = ''
  query.status = 'enabled'
  page.value = 1
  loadItems()
}
async function changeStatus(row, value) {
  if (!canEdit.value) return
  try {
    await api(`/mes/order-dict/items/${row.id}/status`, { method: 'PATCH', body: { enabled: value } })
    row.enabled = value
    invalidateOrderDict()
    ElMessage.success(value ? '词条已启用' : '词条已停用')
    await loadCategories()
  } catch (e) {
    error.value = e.message || '状态更新失败'
  }
}

const formVisible = ref(false)
const saving = ref(false)
const formError = ref('')
const form = reactive({
  id: null, categoryCode: '', zhName: '', customerNumber: '', enName: '', aliasesText: '', groupName: '',
  sortOrder: 100, enabled: true, source: '手工', remark: ''
})
const isCustomerForm = computed(() => form.categoryCode === 'customer')
const primaryLabel = computed(() => isCustomerForm.value ? '客户名称' : '中文主词')
function openCreate() {
  if (!canAdd.value) return
  Object.assign(form, {
    id: null, categoryCode: query.categoryCode || categories.value[0]?.code || '', zhName: '', customerNumber: '', enName: '',
    aliasesText: '', groupName: '', sortOrder: 100, enabled: true, source: '手工', remark: ''
  })
  formError.value = ''
  formVisible.value = true
}
function openEdit(row) {
  if (!canEdit.value) return
  Object.assign(form, {
    id: row.id, categoryCode: row.categoryCode, zhName: row.zhName, customerNumber: row.customerNumber || '', enName: row.enName || '',
    aliasesText: (row.aliases || []).join('、'), groupName: row.groupName || '',
    sortOrder: row.sortOrder ?? 100, enabled: row.enabled !== false, source: row.source || '手工', remark: row.remark || ''
  })
  formError.value = ''
  formVisible.value = true
}
function aliasesFromText() {
  return String(form.aliasesText || '').split(/[、,，]/).map(value => value.trim()).filter(Boolean)
}
async function saveForm() {
  if (saving.value) return
  if (!form.categoryCode) { formError.value = '请选择分类'; return }
  if (!String(form.zhName || '').trim()) { formError.value = '请填写' + primaryLabel.value; return }
  const editing = !!form.id
  saving.value = true
  formError.value = ''
  const body = {
    categoryCode: form.categoryCode, zhName: form.zhName.trim(), customerNumber: isCustomerForm.value ? form.customerNumber.trim() : '', enName: form.enName.trim(),
    aliases: aliasesFromText(), groupName: form.groupName.trim(), sortOrder: Number(form.sortOrder) || 0,
    enabled: form.enabled, source: form.source, remark: form.remark.trim()
  }
  try {
    if (editing) await api('/mes/order-dict/items/' + form.id, { method: 'PUT', body })
    else await api('/mes/order-dict/items', { method: 'POST', body })
    formVisible.value = false
    invalidateOrderDict()
    ElMessage.success(editing ? '词条已保存' : '词条已新增')
    await refresh()
  } catch (e) {
    formError.value = e.message || '保存失败'
  } finally {
    saving.value = false
  }
}

const mergeVisible = ref(false)
const mergeSource = ref(null)
const mergeTargetId = ref(null)
const mergeRemark = ref('')
const mergeOptions = ref([])
const mergeBusy = ref(false)
const mergeError = ref('')
async function openMerge(row) {
  if (!canEdit.value) return
  mergeSource.value = row
  mergeTargetId.value = null
  mergeRemark.value = ''
  mergeError.value = ''
  try {
    const response = await api('/mes/order-dict/items', {
      query: { categoryCode: row.categoryCode, status: 'enabled', pageNum: 1, pageSize: 200 }
    })
    mergeOptions.value = (response.data?.rows || []).filter(item => item.id !== row.id)
  } catch (e) {
    error.value = e.message || '无法加载同分类词条'
    return
  }
  mergeVisible.value = true
}
async function confirmMerge() {
  if (mergeBusy.value) return
  const source = mergeSource.value
  const target = mergeOptions.value.find(item => item.id === mergeTargetId.value)
  if (!target) { mergeError.value = '请选择合并到的目标词条'; return }
  try {
    await ElMessageBox.confirm(
      `合并后「${source.zhName}」将停用并标记“已合并至 ${target.zhName}”，其名称与别名会加入「${target.zhName}」的别名列表。历史订单文本不会变化。`,
      '确认合并词条',
      { type: 'warning', confirmButtonText: '确认合并', cancelButtonText: '取消' }
    )
  } catch { return }
  mergeBusy.value = true
  mergeError.value = ''
  try {
    await api(`/mes/order-dict/items/${source.id}/merge`, {
      method: 'POST', body: { targetId: target.id, remark: mergeRemark.value.trim() }
    })
    mergeVisible.value = false
    invalidateOrderDict()
    ElMessage.success('词条已合并')
    await refresh()
  } catch (e) {
    mergeError.value = e.message || '合并失败'
  } finally {
    mergeBusy.value = false
  }
}
onMounted(()=>{refresh();loadSalesPeople()})
</script>

<template>
<div class="management-page">
  <Teleport defer to="#management-header">
    <div class="management-heading">
      <h1>开单词典</h1>
      <el-button v-if="canAdd" type="primary" @click="openCreate">新增词条</el-button>
    </div>
  </Teleport>
  <p class="management-intro">维护开单词条及业务员选项。停用普通词条后新开单不再出现，历史订单文本与打印不受影响。</p>
  <section class="panel sales-dictionary" aria-label="业务员开单选项">
    <div class="row"><h2>业务员</h2><router-link v-if="router.hasRoute('users')" to="/users">管理员工账号 ›</router-link><el-button v-if="canReadSales" :disabled="salesBusy" @click="loadSalesPeople">刷新业务员</el-button></div>
    <p class="core-caption">业务员选项与真实、已启用且有业务员权限的员工账号同步，不建立重复的姓名词条。新增、停用或调整员工角色后，下次开单自动读取最新名单；已有订单仍保留其人员归属。</p>
    <p v-if="!canReadSales" class="core-caption">当前账号无开单人员名单查看权限，请联系有权限的管理员。</p>
    <p v-else-if="salesBusy" role="status">正在读取业务员名单…</p>
    <p v-else-if="salesError" role="alert">{{salesError}}</p>
    <p v-else-if="!salesPeople.length" class="core-caption">暂无可选业务员，请在员工与部门中添加或维护账号。</p>
    <ul v-else class="sales-options" aria-label="可选业务员"><li v-for="person in salesPeople" :key="person.userId">{{person.name}}</li></ul>
  </section>
  <div class="dict-stats">
    <div class="stat"><span>词条总数</span><strong>{{ stats.total }}</strong></div>
    <div class="stat"><span>启用词条</span><strong>{{ stats.enabled }}</strong></div>
    <div class="stat"><span>分类数</span><strong>{{ stats.categories }}</strong></div>
  </div>
  <div class="dict-layout">
    <aside class="panel dict-cats" aria-label="词典分类">
      <button type="button" class="cat-item" :class="{ active: !query.categoryCode }" @click="pickCategory('')">
        <span>全部分类</span><em>{{ stats.total }}</em>
      </button>
      <button v-for="item in categories" :key="item.code" type="button" class="cat-item" :class="{ active: query.categoryCode === item.code }" @click="pickCategory(item.code)">
        <span>{{ item.name }}<small>{{ item.code }}</small></span><em>{{ item.enabledCount }}/{{ item.totalCount }}</em>
      </button>
    </aside>
    <section class="panel dict-main">
      <div class="toolbar">
        <el-input v-model="query.keyword" :placeholder="query.categoryCode === 'customer' ? '搜索客户名称 / 编号' : '搜索名称 / 编号 / 英文 / 别名'" clearable aria-label="搜索词条" @keyup.enter="search" @clear="search" />
        <el-select v-model="query.status" aria-label="状态筛选" style="width:130px" @change="search">
          <el-option label="启用" value="enabled" /><el-option label="停用" value="disabled" /><el-option label="全部" value="all" />
        </el-select>
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </div>
      <el-alert v-if="error" :title="error" type="error" :closable="false" class="error" />
      <small v-if="busy" class="action-reason" role="status">正在读取词条，请等列表加载完成。</small>
      <el-table v-loading="busy" :data="rows" stripe border>
        <el-table-column label="分类" width="110"><template #default="{ row }">{{ row.categoryName || row.categoryCode }}</template></el-table-column>
        <el-table-column :label="query.categoryCode === 'customer' ? '客户名称' : '中文主词'" min-width="180">
          <template #default="{ row }"><b>{{ row.zhName }}</b><div v-if="row.customerNumber" class="dict-customer-code">编号 {{ row.customerNumber }}</div><div v-if="row.aliases?.length" class="dict-alias">别名：{{ row.aliases.join('、') }}</div></template>
        </el-table-column>
        <el-table-column prop="enName" label="英文" min-width="130" />
        <el-table-column prop="groupName" label="分组" width="100" />
        <el-table-column prop="sortOrder" label="排序" width="80" />
        <el-table-column prop="source" label="来源" width="95" />
        <el-table-column label="状态" width="90">
          <template #default="{ row }"><el-switch :model-value="row.enabled" :disabled="!canEdit" @change="value => changeStatus(row, value)" /><small v-if="!canEdit" class="action-reason">无编辑权限，请联系词典管理员。</small></template>
        </el-table-column>
        <el-table-column label="操作" width="130" fixed="right">
          <template #default="{ row }">
            <el-button v-if="canEdit" link type="primary" @click="openEdit(row)">编辑</el-button>
            <el-button v-if="canEdit" link type="primary" :disabled="!row.enabled" @click="openMerge(row)">合并</el-button>
            <small v-if="canEdit && !row.enabled" class="action-reason">词条已停用，请选择启用中的词条合并。</small>
          </template>
        </el-table-column>
      </el-table>
      <div v-if="!busy && !rows.length" class="empty-note">当前筛选条件下没有词条</div>
      <el-pagination v-model:current-page="page" :total="total" :page-size="pageSize" layout="total, prev, pager, next" @current-change="loadItems" />
      <PageBoundary :loading="busy" :failed="!!error" :page="page" :size="pageSize" :total="total" />
    </section>
  </div>

  <el-dialog v-model="formVisible" :title="form.id ? '编辑词条' : '新增词条'" width="560px">
    <el-form label-position="top">
      <el-form-item label="分类">
        <el-select v-model="form.categoryCode" aria-label="分类" style="width:100%">
          <el-option v-for="item in categories" :key="item.code" :label="item.name + '（' + item.code + '）'" :value="item.code" />
        </el-select>
      </el-form-item>
      <el-form-item :label="primaryLabel"><el-input v-model="form.zhName" :aria-label="primaryLabel" maxlength="64" show-word-limit /></el-form-item>
      <el-form-item v-if="isCustomerForm" label="客户编号（选填）"><el-input v-model="form.customerNumber" aria-label="客户编号" maxlength="64" placeholder="填写已确认的客户编号" /></el-form-item>
      <el-form-item label="英文名称"><el-input v-model="form.enName" aria-label="英文名称" maxlength="255" /></el-form-item>
      <el-form-item label="别名 / 同义词"><el-input v-model="form.aliasesText" aria-label="别名" placeholder="多个别名用顿号或逗号分隔；仅用于搜索命中，不写入订单" /></el-form-item>
      <div class="form-row">
        <el-form-item label="分组"><el-input v-model="form.groupName" aria-label="分组" maxlength="64" /></el-form-item>
        <el-form-item label="排序（0–9999）"><el-input-number v-model="form.sortOrder" :min="0" :max="9999" aria-label="排序" /></el-form-item>
        <el-form-item label="来源">
          <el-select v-model="form.source" aria-label="来源" style="width:130px">
            <el-option label="手工" value="手工" /><el-option label="开单参数" value="开单参数" />
            <el-option label="培训资料" value="培训资料" /><el-option label="历史订单" value="历史订单" />
          </el-select>
        </el-form-item>
      </div>
      <el-form-item label="启用"><el-switch v-model="form.enabled" aria-label="启用" /></el-form-item>
      <el-form-item label="备注"><el-input v-model="form.remark" aria-label="备注" type="textarea" maxlength="500" /></el-form-item>
    </el-form>
    <el-alert v-if="formError" :title="formError" type="error" :closable="false" />
    <template #footer>
      <el-button @click="formVisible = false">取消</el-button>
      <small v-if="saving" class="action-reason" role="status">正在保存词条，请等待结果。</small>
      <el-button type="primary" :loading="saving" @click="saveForm">保存词条</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="mergeVisible" title="合并词条" width="520px">
    <p v-if="mergeSource" class="merge-intro">把「<b>{{ mergeSource.zhName }}</b>」合并到同分类的另一个启用词条：源词条停用并记为“已合并至目标”，其名称与别名加入目标词条别名。</p>
    <p v-if="mergeSource?.categoryCode === 'customer'" class="merge-intro">请确认是同一客户。目标未填写编号时会继承源客户编号，其他编号作为搜索别名保留。</p>
    <el-form label-position="top">
      <el-form-item label="合并到">
        <el-select v-model="mergeTargetId" aria-label="合并到" filterable placeholder="选择同分类的启用词条" style="width:100%">
          <el-option v-for="item in mergeOptions" :key="item.id" :label="item.zhName + (item.enName ? ' · ' + item.enName : '')" :value="item.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="变更说明（可选）"><el-input v-model="mergeRemark" aria-label="变更说明" maxlength="200" /></el-form-item>
    </el-form>
    <el-alert v-if="mergeError" :title="mergeError" type="error" :closable="false" />
    <template #footer>
      <el-button @click="mergeVisible = false">取消</el-button>
      <small v-if="mergeBusy" class="action-reason" role="status">正在合并词条，请等待结果。</small>
      <el-button type="warning" :loading="mergeBusy" @click="confirmMerge">合并</el-button>
    </template>
  </el-dialog>
</div>
</template>

<style scoped>
.sales-dictionary{margin-bottom:18px;padding:16px 18px}.sales-dictionary h2{font-size:18px;margin:0}.sales-dictionary .row{flex-wrap:wrap;align-items:center}.sales-options{display:flex;gap:8px;flex-wrap:wrap;padding:0;list-style:none}.sales-options li{background:#e4f2eb;color:#145d52;border-radius:6px;padding:7px 12px}.dict-stats{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:14px;margin-bottom:18px}
.dict-stats .stat{padding:16px 18px}
.dict-stats .stat strong{font-size:24px;margin:4px 0 0}
.dict-layout{display:grid;grid-template-columns:220px minmax(0,1fr);gap:18px;align-items:start}
.dict-cats{padding:10px;display:grid;gap:4px;max-height:70vh;overflow:auto}
.cat-item{display:flex;align-items:center;justify-content:space-between;gap:8px;width:100%;border:0;background:transparent;border-radius:7px;padding:9px 10px;text-align:left;cursor:pointer;color:#2a453e;font-size:13px;font-family:inherit}
.cat-item small{display:block;color:#8aa39a;font-size:11px}
.cat-item em{font-style:normal;font-size:11.5px;color:#6d8880;flex-shrink:0}
.cat-item:hover{background:#f1f8f5}
.cat-item.active{background:#e4f2eb;color:#145d52;font-weight:600}
.dict-main .toolbar .el-input{max-width:280px}
.dict-alias{font-size:11.5px;color:#7b9089;margin-top:2px}
.dict-customer-code{font-size:12px;color:#246c57;margin-top:3px}
.form-row{display:grid;grid-template-columns:1fr 160px 140px;gap:12px}
.merge-intro{margin:0 0 12px;color:#4f6b63;font-size:13px;line-height:1.7}
@media(max-width:900px){
  .dict-layout{grid-template-columns:1fr}
  .dict-cats{display:flex;overflow:auto;max-height:none}
  .cat-item{white-space:nowrap}
  .form-row{grid-template-columns:1fr}
}
</style>
