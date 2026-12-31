<script setup>
import { computed, ref } from 'vue'
import { api } from '../api.js'
import OperationsSuppliers from './OperationsSuppliers.vue'

const emit = defineEmits(['select'])
const from = ref('')
const to = ref('')
const page = ref(1)
const report = ref(null)
const busy = ref(false)
const error = ref('')
const shipping = computed(() => report.value?.shipping)
const lots = computed(() => report.value?.plating || [])
const totals = computed(() => lots.value[0])
const rounds = { initial: '初检', recheck: '复检', unknown: '轮次待核' }

function rate(passed, total) {
  return Number(total) > 0 ? (100 * passed / total).toFixed(1) + '%' : '暂无样本'
}

async function load(next = 1) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  report.value = null
  try {
    const { data } = await api('/mes/operations/metrics', { query: { from: from.value, to: to.value, page: next } })
    from.value = data.from
    to.value = data.to
    page.value = next
    report.value = data
  } catch (e) {
    error.value = e.message || '指标读取失败，请重试'
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <details class="metrics" @toggle="event => event.target.open && !report && load()">
    <summary>运营指标 · 准交、质检与外协绩效</summary>
    <form @submit.prevent="load()">
      <small v-if="busy" class="action-reason" role="status">正在读取统计，请稍后调整日期。</small>
      <label>从 <input v-model="from" type="date" :disabled="busy" @input="report = null"></label>
      <label>至 <input v-model="to" type="date" :disabled="busy" @input="report = null"></label>
      <button type="submit" :disabled="busy">{{ busy ? '读取中…' : error ? '重试' : '查询' }}</button>
    </form>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else-if="!report && !busy">选择日期后点击查询，最多 366 天。</p>
    <template v-if="report">
      <p>北京时间，含首尾两天 · 更新于 {{ report.asOf }}</p>
      <div class="indicators">
        <section>
          <h4>出货准交率</h4>
          <strong>{{ rate(shipping.onTime, shipping.dated) }}</strong>
          <div>按期 {{ shipping.onTime }} / 有交期 {{ shipping.dated }} 单</div>
          <p>以末次实际出货日为准，保留历史出货记录。当天或提前发货算按期。缺交期 {{ shipping.shipped - shipping.dated }} 单不计。</p>
        </section>
        <section>
          <h4>到站至签收 · 平均等待</h4>
          <strong>{{ report.wait.avgMinutes == null ? '暂无样本' : report.wait.avgMinutes + ' 分钟' }}</strong>
          <div>有效签收 {{ report.wait.measured }} / 到站 {{ report.wait.arrivals }} 次</div>
          <p>按工序到站日统计。未签收、签收早于到站的记录不计入平均。</p>
        </section>
      </div>

      <h4>质量中心 · 按登记日</h4>
      <template v-for="(label, kind) in rounds" :key="kind">
        <div v-for="row in report.quality.filter(q => q.kind === kind)" :key="row.kind" class="quality">
          <b>{{ label }} {{ row.checks }} 次</b>
          <span>检查 {{ row.inspected }} 件</span>
          <span>合格 {{ row.inspected - row.rejected }} 件</span>
          <span>不良 {{ row.rejected }} 件</span>
          <span v-if="kind !== 'unknown'">合格率 {{ rate(row.inspected - row.rejected, row.inspected) }}</span>
        </div>
      </template>
      <p v-if="!report.quality.length">期间没有已登记的有效检查。</p>
      <p v-else>合格率按各轮合格件数除以检查件数计算。轮次待核单列，复检件不重复计入初检。</p>

      <OperationsSuppliers v-if="report.suppliers" :report="report.suppliers" @select="id=>emit('select',id)"/>
      <h4>外协电镀 · 期间发出且目前未回厂</h4>
      <template v-if="totals">
        <div class="quality">
          <b>{{ totals.total }} 条 · 待回 {{ totals.pieces }} 件</b>
          <span :class="{ late: totals.latePieces > 0 }">超期 {{ totals.latePieces }} 件</span>
          <span>无预计日期 {{ totals.undated }} 件</span>
        </div>
        <p>超期按预计回厂时间判断。补做回厂冲抵原批，已结短缺与厂内返镀不计。点击记录查看工单。</p>
        <button v-for="lot in lots" :key="lot.lineId + '-' + lot.replateId" type="button" class="lot" @click="emit('select', lot.orderId)">
          <b>{{ lot.serialNo || '工单 ' + lot.orderId }} · {{ lot.supplier || '厂商待核' }} · {{ lot.pending }} 件</b>
          <span>{{ lot.dispatchNo }} / {{ lot.sourceBatch || '批次待核' }} · 原单行 {{ lot.lineId }}{{ lot.replateId ? ' · 返镀 ' + lot.replateId : '' }}</span>
          <span>发出 {{ lot.sentAt }}</span>
          <span :class="{ late: lot.overdue }">{{ lot.overdue ? '已超期 · ' : '' }}预计回厂 {{ lot.dueAt || '未填写' }}</span>
        </button>
      </template>
      <p v-else>此页没有待回厂的外协批次。</p>
      <div v-if="page > 1 || totals?.total > 20" class="pages">
        <button type="button" :disabled="page === 1" @click="load(page - 1)">上一页</button>
        第 {{ page }} 页
        <button type="button" :disabled="!totals || page * 20 >= totals.total" @click="load(page + 1)">下一页</button>
        <small v-if="!totals || page === 1 || page * 20 >= totals.total" class="action-reason">{{ !totals ? "本页无记录，请返回上一页。" : page === 1 ? "已是第一页。" : "已是最后一页。" }}</small>
      </div>
    </template>
  </details>
</template>

<style scoped>
.metrics { min-width: 0; padding: 12px; background: white; color: #20384a; border: 1px solid #d8e2ea; border-radius: 10px; font-size: 14px; line-height: 1.55; overflow-wrap: anywhere; }
summary { font-weight: 700; cursor: pointer; }
form, .quality, .pages { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 14px; margin-top: 10px; }
button, input { padding: 6px 10px; min-height: 38px; color: #125478; border: 1px solid #baceda; border-radius: 6px; background: #fff; font: inherit; }
button { cursor: pointer; }
button:disabled { opacity: .6; cursor: default; }
button:hover:not(:disabled) { background: #edf6fa; }
.indicators { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(240px,100%), 1fr)); gap: 10px; }
section { padding: 12px; border-radius: 8px; background: #f1f7fa; }
h4 { margin: 16px 0 6px; font-size: 15px; }
section h4 { margin: 0; }
strong { color: #12675e; font-size: 23px; }
p { margin: 6px 0; color: #526779; font-size: 13px; }
.lot { display: grid; width: 100%; grid-template-columns: repeat(auto-fit,minmax(min(245px,100%),1fr)); margin-top: 6px; text-align: left; white-space: normal; }
.late, [role=alert] { color: #b22922; }
</style>
