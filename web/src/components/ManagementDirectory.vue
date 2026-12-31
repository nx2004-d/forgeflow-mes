<script setup>
import { ref, onMounted } from 'vue'
import { api } from '../api'
import { useMobile } from '../use-mobile'
import PageBoundary from './PageBoundary.vue'

const props = defineProps({
  path: String, rowKey: String, searchKey: String, placeholder: String,
  pageSize: { type: Number, default: 30 },
  enabled: Function, enabledLabel: { type: String, default: '正常' }
})
const mobile = useMobile()
const rows = ref([]), total = ref(0), page = ref(1)
const search = ref(''), busy = ref(false), error = ref('')
let keyword = '', request = 0

async function load() {
  const current = ++request
  busy.value = true
  error.value = ''
  try {
    const query = { pageNum: page.value, pageSize: props.pageSize, [props.searchKey]: keyword }
    const result = await api(props.path, { query })
    if (current !== request) return
    rows.value = result.rows
    total.value = result.total
  } catch (e) {
    if (current === request) error.value = e.message
  } finally {
    if (current === request) busy.value = false
  }
}
function filter() {
  keyword = search.value.trim()
  page.value = 1
  load()
}
function changePage(value) {
  page.value = value
  load()
}
onMounted(load)
defineExpose({ load })
</script>

<template>
  <small v-if="busy" class="action-reason" role="status">正在读取列表，请等加载完成再操作。</small>
  <section class="panel directory" v-loading="busy">
    <form role="search" @submit.prevent="filter">
      <el-input v-model="search" :placeholder="placeholder" :aria-label="placeholder" clearable @clear="filter" />
      <el-button type="primary" native-type="submit">查询</el-button>
      <span>共 {{ total }} 条</span>
    </form>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <template v-if="mobile">
      <article v-for="row in rows" :key="row[rowKey]" class="directory-row">
        <div>
          <strong><slot name="name" :row="row" /></strong>
          <span class="directory-state" :class="{ active: enabled(row) }">{{ enabled(row) ? enabledLabel : '停用' }}</span>
          <div class="directory-info"><slot name="info" :row="row" /></div>
        </div>
        <slot name="action" :row="row" :mobile="true" />
      </article>
      <p v-if="!busy && !error && !rows.length" class="muted">暂无匹配记录</p>
    </template>
    <el-table v-else :data="rows" stripe border>
      <slot />
      <el-table-column label="状态" width="100">
        <template #default="{row}"><span class="directory-state" :class="{ active: enabled(row) }">{{ enabled(row) ? enabledLabel : '停用' }}</span></template>
      </el-table-column>
      <el-table-column label="操作" width="140">
        <template #default="{row}"><slot name="action" :row="row" :mobile="false" /></template>
      </el-table-column>
    </el-table>
    <el-pagination :current-page="page" :total="total" :page-size="pageSize" hide-on-single-page
      :layout="mobile ? 'prev, slot, next' : 'prev, pager, next'" @update:current-page="changePage">
      <span>{{ page }} / {{ Math.ceil(total / pageSize) }}</span>
    </el-pagination>
    <PageBoundary v-if="total > pageSize" :loading="busy" :failed="!!error" :page="page" :size="pageSize" :total="total" />
  </section>
</template>

<style scoped>
.directory form { display:flex; align-items:center; gap:8px; margin-bottom:10px; color:#526861; white-space:nowrap; font-size:13px }
.directory form .el-input { min-width:0; max-width:360px }
.directory-state { background:#edf0f1; color:#53605f; padding:2px 6px; font-size:12px; border-radius:4px; white-space:nowrap }
.directory-state.active { color:#006853; background:#e3f5ed }
.directory-row { display:flex; justify-content:space-between; align-items:center; gap:10px; padding:11px 0; border-top:1px solid #dfebe6 }
.directory-row > div { min-width:0; overflow-wrap:anywhere }
.directory-row strong { margin-right:6px; font-size:17px; line-height:1.4; color:#102f34 }
.directory-info { margin-top:3px; font-size:13px; line-height:1.5; color:#506762 }
.directory-row :deep(.el-button) { flex:none; min-width:72px; height:44px; padding:0 10px; border-radius:6px }
@media (max-width:900px) {
  .directory form :deep(.el-input__wrapper), .directory form .el-button { min-height:42px }
  .directory .el-pagination { justify-content:center; gap:12px }
  .directory .el-pagination :deep(button) { width:50px; height:44px }
}
</style>

<style>
@media (max-width:900px) {
  .management-page.directory-page .management-intro { margin-bottom:6px; line-height:1.45 }
  .directory-page > .el-alert { margin:0 0 8px; padding:5px 8px }
  .el-dialog.directory-dialog { max-width:calc(100vw - 20px); margin:4dvh auto; max-height:92dvh; display:flex; flex-direction:column; padding:14px }
  .directory-dialog .el-dialog__body { overflow:auto; overscroll-behavior:contain; min-height:0 }
  .directory-dialog .el-form-item { margin-bottom:10px }
  .directory-dialog .el-form-item__label { margin-bottom:4px }
  .directory-dialog .el-dialog__footer .el-button { min-height:44px }
  .directory-dialog .el-tree-node__content { min-height:40px; height:auto }
  .directory-dialog .el-tree-node__label { white-space:normal; overflow-wrap:anywhere }
}
</style>
