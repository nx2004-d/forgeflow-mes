<script setup>
import { computed, nextTick, ref } from 'vue'
import { api } from '../api'
import { stageHandoffBase } from '../feature-flags'
import StageHandoffWorkbench from './StageHandoffWorkbench.vue'

const props = defineProps({
  workbench: { type:String, required:true },
  workshopCodes: { type:Array, required:true },
  initialSearch: String
})
const emit = defineEmits(['changed'])
const open = ref(false), search = ref(''), input = ref(null)
const rows = ref(null), loading = ref(false), error = ref('')
const serialPattern = /^[1-9]\d{0,18}$/
const valid = computed(() => serialPattern.test(search.value))

async function toggleSearch() {
  open.value = !open.value
  if (open.value) {
    if (!search.value && serialPattern.test(props.initialSearch || '')) search.value = props.initialSearch
    await nextTick()
    input.value?.focus()
  }
}

async function lookup() {
  if (!valid.value || loading.value) return
  const serial = search.value
  rows.value = null
  error.value = ''
  loading.value = true
  try {
    const { data } = await api(`${stageHandoffBase}/workbench-orders`, { query:{ workbench:props.workbench, search:serial } })
    if (!Array.isArray(data?.rows)) throw new Error('无法读取交接工单，请重试。')
    rows.value = data.rows.filter(row => String(row.serialNo) === serial && serialPattern.test(String(row.workorderId)))
  } catch (failure) {
    error.value = failure.message
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <section class="handoff-search" aria-label="工序交接查单">
    <button type="button" :aria-expanded="open" @click="toggleSearch">查找交接工单</button>
    <template v-if="open">
      <form class="handoff-search-form" role="search" aria-label="查找交接工单" @submit.prevent="lookup">
        <input ref="input" v-model.trim="search" type="search" maxlength="19" inputmode="numeric"
          autocomplete="off" aria-label="交接工单流水号" placeholder="输入完整流水号"
          :disabled="loading" @input="rows = null; error = ''">
        <button type="submit" :disabled="!valid || loading">查找</button>
      </form>
      <small v-if="loading || !valid" class="action-reason" role="status">
        {{ loading ? '正在查找交接工单，请等待查询完成。' : '请输入完整流水号，限 1 至 19 位数字，首位不能是 0。' }}
      </small>
      <p v-if="error" role="alert">{{ error }}</p>
      <p v-else-if="rows?.length === 0" role="status">未找到可处理的交接工单。</p>
      <article v-for="row in rows || []" :key="row.workorderId" class="handoff-search-result">
        <strong>流水号 {{ row.serialNo }}</strong>
        <span v-if="row.orderNo"> · {{ row.orderNo }}</span>
        <StageHandoffWorkbench :order-id="row.workorderId" :workshop-codes="workshopCodes"
          stage-actions :grouped="workbench === 'COLORING'" show-unavailable @changed="emit('changed')" />
        <slot name="result-actions" :row="row" />
      </article>
    </template>
  </section>
</template>

<style scoped>
.handoff-search { margin-block:8px; }
.handoff-search-form { display:flex; flex-wrap:wrap; gap:6px; margin-top:8px; }
.handoff-search input { min-width:0; max-width:100%; min-height:40px; padding:6px 8px; font:inherit; }
.handoff-search button { min-height:36px; padding:4px 9px; border:1px solid #9dc3b1; border-radius:6px; background:#fff;
  color:#205d48; font:inherit; cursor:pointer; }
.handoff-search button:disabled { cursor:default; opacity:.55; }
.handoff-search-result { margin-top:8px; padding:9px; border:1px solid #dfe8e3; border-radius:8px; background:#fff; }
</style>
