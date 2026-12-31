<script setup>
import { label } from '../api'

defineProps({
  modelValue: { type: String, required: true },
  title: { type: String, default: '生产状态' }
})
const emit = defineEmits(['update:modelValue'])
const states = [
  'ACTIVE', 'PENDING_REVIEW', 'SAMPLE_HOLD', 'ON_HOLD', 'WAIT_CLOSE', 'SHIPPED',
  'COMPLETED', 'CLOSED', 'CANCELED', 'PREPARE', 'CONFIRMED', 'HISTORICAL_UNACTIVATED'
]
const shortLabels = {
  PENDING_REVIEW: '资料待核',
  SAMPLE_HOLD: '待样品放行',
  WAIT_CLOSE: '待核对发货',
  SHIPPED: '已发货',
  HISTORICAL_UNACTIVATED: '历史未启用'
}
</script>

<template>
  <el-select class="order-status-filter" :class="{ active: modelValue, compact: !modelValue && title === '状态' }"
    aria-label="状态筛选" :title="shortLabels[modelValue] ? label(modelValue) : title"
    :model-value="modelValue || undefined" :placeholder="title" @change="emit('update:modelValue', $event)">
    <template #label="{ value, label: full }">{{ shortLabels[value] || full }}</template>
    <el-option label="全部状态" value="" />
    <el-option label="逾期" value="OVERDUE" />
    <el-option v-for="state in states" :key="state" :value="state" :label="label(state)" />
  </el-select>
</template>

<style scoped>
.order-status-filter { width: 100px; max-width: 100%; vertical-align: middle }
.order-status-filter.compact { width: 66px }
.order-status-filter :deep(.el-select__wrapper) {
  min-height: 32px; padding: 0 3px; gap: 4px; background: transparent;
  box-shadow: none; font-size: 15px; font-weight: 600;
}
.order-status-filter :deep(.el-select__placeholder),
.order-status-filter :deep(.el-select__caret) { color: var(--mes-green) }
.order-status-filter.active :deep(.el-select__wrapper),
.order-status-filter :deep(.el-select__wrapper:hover) { background: #e6f3ec }
.order-status-filter :deep(.el-select__wrapper.is-focused) { box-shadow: inset 0 0 0 1px var(--mes-green) }
@media (max-width: 900px) {
  .order-status-filter :deep(.el-select__wrapper) { min-height: 42px; font-size: 14px; padding-inline: 5px }
}
</style>
