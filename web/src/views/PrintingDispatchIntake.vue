<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { api } from '../api'
import { matchesPrintingArrival, printingApi } from '../printing'

const props = defineProps({ search:{ type:String, default:'' } })
const emit = defineEmits(['created'])
const route = printingApi + '/dispatch-tasks'
const dispatchQueue = printingApi + '/dispatch-queue'
const rows = ref([]), arrived = ref([]), people = ref([])
const loading = ref(false), dispatchBusy = ref(false), saving = ref(null)
const error = ref(''), dispatchError = ref(''), notice = ref('')
const choices = reactive({}), choosing = ref(null)
const dispatchRows = computed(() => dispatchError.value ? [] : arrived.value.filter(row => matchesPrintingArrival(row, props.search)))
const allDispatchRows = computed(() => dispatchError.value ? [] : arrived.value)
const priorOrders = computed(() => new Map(rows.value.map(row => [String(row.workorderId),row])))
const previous = computed(() => priorOrders.value.get(String(choosing.value?.workorderId)))
const missingTasks = computed(() => {
  // 同一工单可能也在旧派送表里。先确认到站名单，再允许补建。
  if (dispatchError.value || (dispatchBusy.value && !arrived.value.length)) return []
  const arrivals = new Set(arrived.value.map(row => String(row.workorderId)))
  return rows.value.filter(row => !arrivals.has(String(row.workorderId)) && matchesPrintingArrival(row, props.search))
})
const blocked = computed(() => loading.value || dispatchBusy.value || saving.value !== null)
const waitReason = computed(() => saving.value !== null ? '正在保存派送任务，请稍候。'
  : dispatchBusy.value ? '正在读取派送名单，请稍候。' : '正在核对旧单，请稍候。')
const typeLabels = { SAMPLE:'样品', BULK:'大货' }
watch(() => props.search, () => {
  choosing.value = null
  notice.value = ''
})

function choose(row) {
  if (!dispatchBusy.value && saving.value === null && !dispatchError.value && dispatchRows.value.includes(row)) {
    choosing.value = row
  }
}

function orderLabel(row) {
  if (row.rootSerialNo) return '#' + row.rootSerialNo + ' · ' + row.batchCode + ' · ' + row.batchQuantity + ' 件'
  return row.serialNo ? '#' + row.serialNo : row.designNo || '订单 ' + row.workorderId
}

function canCreate(row) {
  if (!row.personId || row.dataVersion == null || !Array.isArray(row.productionTypes)) return false
  if (row.status === 'READY') return Boolean(row.productionTypes?.length)
  return row.status === 'CONFIRM' && Boolean(typeLabels[choices[row.workorderId]])
}

let sequence = 0
async function refresh() {
  const request = ++sequence
  dispatchBusy.value = true
  loading.value = true
  // 先显示到站单，选人时再核对是否有同一工单的旧派送记录。
  await Promise.all([
    api(dispatchQueue).then(({ data }) => {
      if (request !== sequence) return
      arrived.value = data.rows || []
      people.value = data.people || []
      choosing.value = null
      dispatchError.value = ''
    }).catch(failure => {
      if (request !== sequence) return
      choosing.value = null
      dispatchError.value = failure.message
    }).finally(() => {
      if (request === sequence) dispatchBusy.value = false
    }),
    api(route).then(({ data }) => {
      if (request !== sequence) return
      for (const id of Object.keys(choices)) delete choices[id]
      rows.value = data.rows || []
      error.value = ''
    }).catch(failure => {
      if (request !== sequence) return
      rows.value = []
      error.value = failure.message
    }).finally(() => {
      if (request === sequence) loading.value = false
    })
  ])
}

async function create(row) {
  if (blocked.value || !canCreate(row) || dispatchError.value) return
  if (!missingTasks.value.includes(row) && row !== previous.value) return
  saving.value = row.workorderId
  notice.value = ''
  error.value = ''
  const body = {workorderId:row.workorderId, personId:row.personId,
    dataVersion:row.dataVersion, productionTypes:row.productionTypes}
  if (row.status === 'CONFIRM') body.productionType = choices[row.workorderId]
  try {
    const result = await api(route,{method:'POST',body})
    const count = result.data?.createdCount ?? result.data?.count
    notice.value = count === 0
      ? orderLabel(row) + ' 已有报工任务'
      : orderLabel(row) + ' 已建立' + (Number.isSafeInteger(count) ? ' ' + count + ' 项' : '') + '报工任务'
    choosing.value = null
    delete choices[row.workorderId]
    emit('created')
  } catch (failure) {
    if (failure.code === 409) {
      delete choices[row.workorderId]
      await refresh()
      if (!error.value) error.value = failure.message
    } else error.value = failure.message
  } finally {
    saving.value = null
  }
}

async function dispatchArrival(row, person) {
  if (blocked.value || dispatchError.value || choosing.value !== row || !dispatchRows.value.includes(row)) return
  saving.value = row.workorderId
  notice.value = ''
  try {
    await api(dispatchQueue, { method:'POST',
      body:{ workorderId:row.workorderId, stageId:row.stageId, attemptNo:row.attemptNo, personId:person.id } })
    choosing.value = null
    arrived.value = arrived.value.filter(item => item !== row)
    rows.value = rows.value.filter(item => String(item.workorderId) !== String(row.workorderId))
    notice.value = orderLabel(row) + ' 已派给' + person.name + (row.stageStatus === 'IN_PROGRESS' ? '，可直接报工' : '')
    emit('created')
  } catch (failure) {
    choosing.value = null
    dispatchError.value = failure.message
  } finally {
    saving.value = null
  }
}

defineExpose({ refresh, dispatchRows, allDispatchRows, choose, dispatchBusy, dispatchError, saving })
onMounted(refresh)
</script>

<template>
  <section v-if="notice || error || dispatchError || missingTasks.length" class="dispatch-intake" aria-label="印刷派送">
    <p v-if="notice" class="intake-notice" role="status">{{ notice }}</p>
    <p v-if="dispatchError" class="intake-error" role="alert">
      {{ dispatchError }} <button type="button" :disabled="dispatchBusy" @click="refresh">重新读取</button>
      <small v-if="dispatchBusy" class="action-reason">正在读取派送名单，请稍候。</small>
    </p>
    <p v-if="error" class="intake-error" role="alert">
      {{ error }} <button type="button" :disabled="blocked" @click="refresh">重新读取旧单</button>
      <small v-if="blocked" class="action-reason">{{ waitReason }}</small>
    </p>
    <details v-if="missingTasks.length && !dispatchError" class="missing-tasks">
      <summary>旧单缺报工任务（{{ missingTasks.length }}）</summary>
      <ul class="intake-list" aria-label="未建报工任务的订单">
        <li v-for="row in missingTasks" :key="row.workorderId" class="intake-row">
          <div class="intake-identity">
            <strong>{{ row.designNo || '图号待确认' }}</strong>
            <span>{{ orderLabel(row) }}</span>
          </div>
          <div><span class="intake-muted">派送人员</span> {{ row.personName || '待核对' }}</div>
          <div class="intake-type">
            <template v-if="row.status==='READY'">
              <strong>{{ row.productionTypes?.map(type => typeLabels[type] || type).join('、') }}</strong>
            </template>
            <template v-else-if="row.status==='CONFIRM'">
              <strong>待确认</strong>
              <select v-model="choices[row.workorderId]" :aria-label="orderLabel(row) + ' 生产类型'"
                :disabled="blocked">
                <option :value="undefined">请选择生产类型</option>
                <option value="SAMPLE">样品</option>
                <option value="BULK">大货</option>
              </select>
            </template>
            <strong v-else class="intake-warning">派送待核对</strong>
            <small v-if="row.reason" :class="canCreate(row) ? 'intake-muted' : 'action-reason'">{{ row.reason }}</small>
          </div>
          <el-button v-if="row.status==='READY' || row.status==='CONFIRM'" type="primary"
            :aria-label="'建立任务 ' + orderLabel(row)" :loading="saving===row.workorderId"
            :aria-describedby="blocked || !canCreate(row) ? 'intake-reason-' + row.workorderId : undefined"
            :disabled="blocked || !canCreate(row)" @click="create(row)">建立任务</el-button>
          <small v-if="(row.status==='READY' || row.status==='CONFIRM') && (blocked || !canCreate(row))"
            :id="'intake-reason-' + row.workorderId" class="action-reason action-reason--row">
            {{ blocked ? waitReason : row.dataVersion == null || !row.personId || !Array.isArray(row.productionTypes)
              ? '缺少旧单预览资料，请刷新后重新核对。'
              : row.status==='CONFIRM' ? '请选择样品或大货，再建立任务。' : '缺生产类型，请印刷负责人核对旧单。' }}
          </small>
        </li>
      </ul>
    </details>
  </section>
  <el-dialog :model-value="Boolean(choosing)" :title="choosing ? '选人派送 ' + orderLabel(choosing) : ''"
    width="min(380px, calc(100vw - 24px))" :show-close="false" :close-on-click-modal="saving===null"
    :close-on-press-escape="saving===null" @update:model-value="!$event && (choosing=null)">
    <div v-if="choosing" class="dispatch-options">
      <p v-if="choosing.designNo" class="intake-muted">图号 {{ choosing.designNo }}</p>
      <small v-if="loading" class="action-reason action-reason--row" role="status">{{ waitReason }}</small>
      <template v-else>
        <div v-if="previous" class="prior-dispatch">
          <p>原派送人员 {{ previous.personName || '待核对' }} · {{ previous.productionTypes?.map(type => typeLabels[type]).join('、') || previous.reason }}</p>
          <template v-if="previous.status==='READY' && previous.productionTypes?.includes('BULK')">
            <p>仅派样品不会建立原单的大货任务。</p>
            <button type="button" :disabled="blocked || !canCreate(previous)" @click="create(previous)">按原单建立{{ previous.productionTypes.map(type => typeLabels[type]).join('和') }}任务</button>
            <small v-if="!canCreate(previous)" class="action-reason">缺少旧单预览资料，请刷新后重新核对。</small>
          </template>
          <p v-else-if="previous.status==='OWNER_CONFLICT'" class="action-reason">请核对流水号和人员，再派样品。</p>
        </div>
        <p v-if="error" role="alert" class="intake-error">{{ error }}
          <button type="button" :disabled="blocked" @click="refresh">重新读取旧单</button>
        </p>
        <small v-if="!people.length" class="action-reason action-reason--row" role="status">暂无可选人员，请管理员先启用印刷人员。</small>
        <button v-for="person in people" :key="person.id" type="button" :disabled="blocked"
          @click="dispatchArrival(choosing,person)">{{ previous ? '样品派给' : '派给' }}{{ person.name }}</button>
        <small v-if="blocked" class="action-reason action-reason--row" role="status">{{ waitReason }}</small>
      </template>
    </div>
    <template #footer>
      <el-button :disabled="saving!==null" @click="choosing=null">取消</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.dispatch-intake { display:grid; gap:8px; margin-bottom:8px; }
.dispatch-options { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:8px; }
.dispatch-options > p, .prior-dispatch { grid-column:1/-1; margin:0; overflow-wrap:anywhere; }
.intake-error button { min-height:44px; border:0; background:transparent; color:var(--green); font-weight:650; }
.dispatch-options button { min-height:46px; border:1px solid #a2c7b7; border-radius:9px; padding:6px 14px;
  color:var(--green-dark); background:var(--green-soft); font-weight:680; overflow-wrap:anywhere; }
.prior-dispatch { padding:10px; color:#71480b; background:#fff6e4; border-radius:8px; font-size:14px; }
.prior-dispatch p { margin:0; }
.prior-dispatch button { margin-top:8px; }
.dispatch-options button:active { color:white; background:var(--green); }
.missing-tasks summary { padding:12px 2px; min-height:44px; font-size:14px; color:#73501f; cursor:pointer; }
.el-button { min-height:44px; }
.intake-muted { color:var(--muted,#54665f); }
.intake-notice, .intake-error { margin:0; padding:8px 10px; border-radius:6px; }
.intake-notice { background:#e9f6ef; color:#23573b; }
.intake-error { background:#fff1ef; color:#9e3228; }
.intake-list { list-style:none; margin:0; padding:0; border:1px solid var(--line,#dbe5de); border-radius:8px; }
.intake-row { display:grid; grid-template-columns:minmax(100px,1fr) minmax(84px,.65fr) minmax(135px,1.3fr) max-content;
  gap:8px 14px; align-items:center; padding:10px; background:#fff; font-size:13px; }
.intake-row + .intake-row { border-top:1px solid var(--line,#dbe5de); }
.intake-identity, .intake-type { display:grid; gap:4px; min-width:0; overflow-wrap:anywhere; }
.intake-identity span, .intake-type small { font-size:12px; }
.intake-type select { width:min(100%,165px); min-height:44px; padding:4px; color:inherit; background:#fff;
  border:1px solid var(--line,#c4d2c9); border-radius:5px; font:inherit; }
.intake-warning { color:#875625; }
@media (max-width:600px) {
  .intake-row { grid-template-columns:minmax(0,1fr) minmax(0,1fr); gap:8px; }
  .intake-row > .el-button { justify-self:start; }
}
</style>
