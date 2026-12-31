<script setup>
import { computed, onMounted, ref } from 'vue'
import { CircleClose } from '@element-plus/icons-vue'
import { api } from '../api'
import { filterCandidates, loadOrderDict } from '../order-dict'

defineProps({ modelValue: String })
const emit = defineEmits(['update:modelValue'])
const category = ref(null)
const loading = ref(true)
const term = ref('')
const options = computed(() => {
  if (!category.value) return []
  return filterCandidates([category.value], term.value).map(({ item }) => ({
    value: String(item.id),
    label: item.customerNumber && item.customerNumber !== item.zh
      ? item.zh + ' · ' + item.customerNumber
      : item.zh
  }))
})

async function loadCustomers(force = false) {
  loading.value = true
  const dict = await loadOrderDict(() => api('/mes/order-dict/options'), force)
  category.value = dict?.byCode.customer
  loading.value = false
}

onMounted(() => loadCustomers())
</script>

<template>
  <div class="order-customer-filter">
    <span v-if="loading" class="action-reason" role="status">正在加载客户词典…</span>
    <el-select-v2 v-else-if="category" :model-value="modelValue" :options="options"
      aria-label="客户" placeholder="客户名称或编号" filterable default-first-option :item-height="42" no-match-text="没有匹配的客户"
      :filter-method="value => term = value" @change="emit('update:modelValue', $event)" />
    <el-button v-else @click="loadCustomers(true)">重试加载客户</el-button>
    <el-button v-if="modelValue" aria-label="清除客户筛选" :icon="CircleClose" text
      @click="emit('update:modelValue', '')" />
  </div>
</template>

<style scoped>
.order-customer-filter { display: flex; align-items: center; min-width: 0 }
.order-customer-filter :deep(.el-select-v2) { min-width: 0 }
.order-customer-filter :deep(.el-select__wrapper) { min-height: 40px }
.order-customer-filter button { padding-inline: 8px; margin: 0; min-width: 40px; font-size: 16px }
.order-customer-filter button :deep(svg) { margin-right: 0 }
</style>
