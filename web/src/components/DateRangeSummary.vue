<script setup>
import { computed, useId } from 'vue'
import { factoryDay } from '../production-operations'
import { dateRange, rangeCaption } from '../filter-dates'

const props = defineProps({
  modelValue: Object,
  label: { type: String, required: true },
  disabled: Boolean
})
defineEmits(['clear'])
const active = computed(() => !!dateRange(props.modelValue).dateFrom)
const reasonId = useId()
</script>

<template>
  <div v-if="active" class="date-range-summary">
    <span>{{ label }} {{ rangeCaption(modelValue, factoryDay()) }}</span>
    <button type="button" aria-label="清除日期" :title="disabled?'当前正在处理，请稍候':'清除日期'"
      :aria-describedby="disabled?reasonId:undefined" :disabled="disabled" @click="$emit('clear')">×</button>
    <small v-if="disabled" :id="reasonId" class="action-reason date-range-sr">当前正在处理，请稍候。</small>
  </div>
</template>

<style scoped>
.date-range-summary {display:inline-flex;align-items:center;max-width:100%;color:#064c3a;background:#e0f2e9;border-radius:8px;padding-left:9px;font-size:13px;font-weight:650;font-variant-numeric:tabular-nums}
.date-range-summary button {font:inherit;font-size:18px;cursor:pointer;color:inherit;border:0;background:transparent;min-width:42px;min-height:40px;padding:0 8px}
.date-range-summary button:focus-visible {outline:2px solid #12694e;outline-offset:2px}
.date-range-sr {position:absolute;width:1px;height:1px;overflow:hidden;clip-path:inset(50%);white-space:nowrap}
</style>
