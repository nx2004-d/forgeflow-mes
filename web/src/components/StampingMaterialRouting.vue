<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '../api'
import { arrivalSerials, useArrivalRefresh, useVisibleArrivals } from '../production-arrivals'

const emit = defineEmits(['routed'])
const PATH = '/mes/stamping/material-routing'
const routeLocation = useRoute()
const rows = ref([]), saving = ref(null), search = ref('')
const open = ref(false), loading = ref(false), showAll = ref(false)
const loadError = ref(''), routeError = ref(''), summaryCount = ref(0)
const completed = new Set()
const drafts = reactive({})
const arrivedSerials = computed(() => routeLocation.query.arrivalKind==='STAMPING_ROUTING'
  ? arrivalSerials(routeLocation.query.arrivals) : [])
const arrivalFilter = computed(() => !showAll.value && arrivedSerials.value.length > 0)
const shown = computed(() => rows.value.filter(row =>
  (!arrivalFilter.value || arrivedSerials.value.includes(String(row.serialNo || row.workorderId))) &&
  [row.serialNo, row.designNo].some(value => String(value ?? '').toLowerCase().includes(search.value.trim().toLowerCase()))))
let sequence = 0

async function load() {
  const request = ++sequence
  loading.value = true
  try {
    const {data} = await api(PATH)
    if (request !== sequence) return
    loadError.value = ''
    rows.value = data || []
    for (const row of rows.value) {
      drafts[row.workorderId] ||= { materialGroup:'', quantity:Math.floor(Number(row.plannedQuantity)) || '' }
    }
  } catch (failure) {
    if (request === sequence) loadError.value = failure.message
  } finally {
    if (request === sequence) loading.value = false
  }
}

function openQueue() {
  search.value = ''
  routeError.value = ''
  showAll.value = false
  open.value = true
  void load()
}

function finishQueue() {
  summaryCount.value = completed.size
  completed.clear()
}

function routeReason(row) {
  if (saving.value !== null) return '正在分配材料组，请稍候。'
  const { materialGroup, quantity } = drafts[row.workorderId]
  const limit = Math.min(Math.floor(Number(row.plannedQuantity)), 2147483647)
  if (!(limit > 0)) return '缺少有效的开单数量，请先联系开单人员核对。'
  if (!materialGroup) return '请先选择材料组。'
  if (!Number.isSafeInteger(quantity) || quantity <= 0) return '请填写计划冲压件数，须为 1 到 ' + limit + ' 的整数。'
  if (quantity > limit) return '计划冲压件数超出上限 ' + (quantity - limit) + ' 件，请核对后修改，最多 ' + limit + ' 件。'
  return ''
}

async function route(row) {
  const {materialGroup,quantity} = drafts[row.workorderId]
  if (routeReason(row)) return
  saving.value = row.workorderId
  routeError.value = ''
  try {
    await api(PATH, {method:'POST',body:{workorderId:row.workorderId,stageId:row.stageId,attemptNo:row.attemptNo,materialGroup,quantity}})
    completed.add(row.workorderId)
    rows.value = rows.value.filter(item => item.workorderId !== row.workorderId)
    delete drafts[row.workorderId]
    emit('routed')
    await load()
    if (!loadError.value && !rows.value.length) open.value = false
  } catch (failure) {
    routeError.value = failure.message
    if (failure.code === 409) await load()
  } finally {
    saving.value = null
  }
}

watch(arrivedSerials,serials=>{ if (serials.length && !open.value) openQueue() })
onMounted(()=>arrivedSerials.value.length ? openQueue() : load())
useVisibleArrivals(routeLocation,()=>arrivalFilter.value && open.value && !loading.value && !loadError.value ? shown.value : [])
useArrivalRefresh(['FORGEFLOW-N005'], load)
</script>

<template>
  <div class="material-routing">
    <button type="button" class="queue-trigger" aria-haspopup="dialog" @click="openQueue">
      待核对材料组 <span v-if="rows.length">{{ rows.length }} 单</span>
    </button>
    <el-dialog v-model="open" append-to-body title="待核对材料组" width="min(760px, calc(100% - 24px))"
      :close-on-click-modal="false" :close-on-press-escape="saving === null" :show-close="saving === null" @closed="finishQueue">
      <div v-if="rows.length" class="queue-tools">
        <input v-model="search" type="search" aria-label="搜索待核对订单" placeholder="流水号或图号">
        <button v-if="arrivalFilter" type="button" class="queue-secondary" @click="showAll = true">查看全部待核对</button>
      </div>
      <p v-if="loadError || routeError" class="queue-error" role="alert">{{ routeError || loadError }}</p>
      <p v-if="loading && !rows.length" role="status">正在读取待核对订单…</p>
      <ul v-else-if="shown.length" class="queue-list" aria-label="待核对订单">
        <li v-for="row in shown" :key="row.workorderId" class="queue-row">
          <div class="queue-order">
            <strong>#{{ row.serialNo || row.workorderId }}</strong>
            <span v-if="row.designNo || row.material">{{ [row.designNo, row.material].filter(Boolean).join(' / ') }}</span>
          </div>
          <label>材料组
            <select v-model="drafts[row.workorderId].materialGroup" :disabled="saving !== null">
              <option value="">请选择</option>
              <option value="IRON">铁件</option><option value="ALLOY">合金</option><option value="OTHER">其他</option>
            </select>
          </label>
          <label>计划冲压件数
            <input v-model.number="drafts[row.workorderId].quantity" :disabled="saving !== null" type="number" min="1" step="1" inputmode="numeric">
          </label>
          <button type="button" class="queue-primary" :disabled="!!routeReason(row)" @click="route(row)">
            {{ saving === row.workorderId ? '分配中…' : '确认归组' }}
          </button>
          <small v-if="routeReason(row)" class="action-reason action-reason--row" role="status">{{ routeReason(row) }}</small>
        </li>
      </ul>
      <p v-else-if="!loadError" class="queue-empty" role="status">{{ rows.length ? '没有匹配的待核对订单' : '当前没有待核对订单' }}</p>
      <template #footer>
        <button type="button" class="queue-primary" :disabled="saving !== null" @click="open = false">完成核对</button>
        <small v-if="saving !== null" class="action-reason" role="status">请等材料归组完成后再关闭。</small>
      </template>
    </el-dialog>
    <el-dialog :model-value="summaryCount > 0" append-to-body title="分配完成" width="min(360px, calc(100% - 24px))"
      @update:model-value="summaryCount = 0">
      <p class="queue-total">本次新增归组 <strong>{{ summaryCount }}</strong> 单</p>
      <template #footer>
        <button type="button" class="queue-primary" @click="summaryCount = 0">知道了</button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.material-routing{margin-block:0 10px}
.queue-trigger,.queue-primary,.queue-secondary{min-height:40px;border-radius:8px;padding:7px 14px;font:inherit;font-weight:600;cursor:pointer}
.queue-trigger,.queue-secondary{border:1px solid #bed3c7;background:#f4faf6;color:#174d3b}
.queue-trigger{display:inline-flex;align-items:center;gap:12px}
.queue-trigger span{border-radius:999px;background:#dfeee4;padding:2px 8px;font-size:13px}
.queue-primary{border:1px solid transparent;background:#17614d;color:#fff;white-space:nowrap}
.queue-primary:disabled{cursor:default;background:#e8efeb;color:#5c7268}
.queue-tools{display:flex;flex-wrap:wrap;gap:8px;margin-bottom:8px}
.queue-tools input,.queue-row :is(input,select){min-width:0;min-height:40px;padding:6px 9px;border:1px solid #bed3c7;border-radius:7px;background:#fff;color:#193e30;font:inherit}
.queue-tools input{flex:1 1 200px}
.queue-list{max-height:min(55vh,500px);overflow:auto;margin:0;padding:0;list-style:none}
.queue-row{display:grid;grid-template-columns:minmax(130px,1fr) minmax(96px,.55fr) minmax(100px,.55fr) auto;align-items:end;gap:10px;padding:11px 2px;border-bottom:1px solid #e2ebe6}
.queue-row label,.queue-order{display:grid;gap:4px;min-width:0}
.queue-row label,.queue-order span{font-size:13px;color:#486459;overflow-wrap:anywhere}
.queue-order strong,.queue-total strong{color:#173c30;font-size:17px}
.queue-error{color:#8f3027}
.queue-empty,.queue-total{margin:4px 0;color:#294b3e}
@media(max-width:575px){
  .queue-row{grid-template-columns:repeat(2,minmax(0,1fr));gap:8px}
  .queue-order,.queue-row .queue-primary{grid-column:1 / -1}
  .queue-row .queue-primary{justify-self:end}
}
</style>
