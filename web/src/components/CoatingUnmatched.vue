<script setup>
import { ref, watch } from 'vue'

const props = defineProps({
  batch: { type: String, required: true },
  submitArrival: { type: Function, required: true },
  disabled: Boolean,
  disabledReason: String
})
const quantity = ref(null), location = ref(''), actualAt = ref('')
const review = ref(null), error = ref(''), busy = ref(false), expanded = ref(false)
watch(() => props.batch, () => {
  quantity.value = null
  location.value = ''
  const now = new Date()
  actualAt.value = new Date(now.getTime() - now.getTimezoneOffset() * 60000).toISOString().slice(0,16)
  review.value = null
  error.value = ''
  expanded.value = false
}, { immediate:true })

async function record() {
  if (busy.value || props.disabled || review.value) return
  busy.value = true
  error.value = ''
  try {
    const { data } = await props.submitArrival('/mes/coating/unmatched', {
      batch:props.batch, quantity:quantity.value, location:location.value.trim(), actualAt:actualAt.value
    })
    review.value = data.reviewId
  } catch (failure) {
    error.value = failure.message
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div>
    <p v-if="review" role="status">已登记实物，待班组长核对 · #{{ review }}</p>
    <template v-else>
      <button type="button" :aria-expanded="expanded" @click="expanded = !expanded">批次不确定，登记实物</button>
      <form v-if="expanded" class="plating-form" @submit.prevent="record">
        <p>实物标识 {{ batch }} · 核对前挂起</p>
        <label>到货件数<input v-model.number="quantity" type="number" min="1" step="1" inputmode="numeric" required /></label>
        <label>所在工位<input v-model.trim="location" maxlength="120" required /></label>
        <label>实际到货时间<input v-model="actualAt" type="datetime-local" required /></label>
        <p v-if="error" role="alert">{{ error }}</p>
        <button type="submit" :disabled="disabled || busy">提交班组长核对</button>
        <small v-if="disabled || busy" class="action-reason" role="status">{{ busy ? '正在登记到货，请稍候。' : disabledReason }}</small>
      </form>
    </template>
  </div>
</template>
