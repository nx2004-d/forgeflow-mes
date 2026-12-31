<script setup>
import { computed, ref, watch } from 'vue'
import { ArrowLeft, ArrowRight } from '@element-plus/icons-vue'
import '../styles/press-focus.css'

const props = defineProps({
  orders:{ type:Array, required:true },
  idField:{ type:String, required:true }
})
const selected = defineModel()
const rail = ref(null)
const index = computed(() => Math.max(0, props.orders.findIndex(row => String(row[props.idField]) === String(selected.value))))
const current = computed(() => props.orders[index.value])

// Keep the same work order selected if a new arrival is inserted ahead of it.
watch(current, row => {
  if (row) selected.value = row[props.idField]
}, { immediate:true })
watch([index,rail], () => {
  const strip = rail.value
  const tile = strip?.children[index.value]
  if (!tile || !strip.clientWidth) return
  const offset = tile.getBoundingClientRect().left - strip.getBoundingClientRect().left
  if (offset < 0 || offset + tile.offsetWidth > strip.clientWidth) strip.scrollLeft += offset
}, { flush:'post' })

function move(step) {
  const count = props.orders.length
  selected.value = props.orders[(index.value + step + count) % count][props.idField]
}
</script>

<template>
  <section v-if="current" class="press-focus" aria-label="当前订单">
    <nav class="press-switch" aria-label="切换当前订单">
      <span class="page-total">本页 {{ orders.length }} 单</span>
      <template v-if="orders.length > 1">
        <button type="button" aria-label="上一单" @click="move(-1)"><ArrowLeft /></button>
        <span>{{ index + 1 }} / {{ orders.length }}</span>
        <button type="button" aria-label="下一单" @click="move(1)"><ArrowRight /></button>
      </template>
    </nav>
    <div ref="rail" class="press-rail" aria-label="按流水号切换" role="group">
      <button v-for="(row,i) in orders" :key="row[idField]" type="button"
        :aria-label="'切换到 ' + (row.serialNo || row[idField])" :aria-current="i === index"
        @click="selected = row[idField]">
        <slot name="thumbnail" :order="row" />
        <strong>{{ row.serialNo || '待核对' }}</strong>
      </button>
    </div>
    <div aria-live="polite">
      <div :key="current[idField]" class="press-job">
        <slot :order="current" />
      </div>
    </div>
  </section>
</template>
