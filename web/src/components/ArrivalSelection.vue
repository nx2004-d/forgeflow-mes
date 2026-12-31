<script setup>
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { arrivalSerials } from '../production-arrivals'

defineProps({ selected:{ type:String, default:'' } })
defineEmits(['select'])
const route = useRoute()
const router = useRouter()
const serials = computed(() => arrivalSerials(route.query.arrivals))

function clear() {
  const query = { ...route.query }
  for (const key of ['arrivals', 'stage', 'arrivalKind', 'arrivalWorkorders', 'arrivalSteps']) delete query[key]
  void router.replace({ path:route.path, query })
}
</script>

<template>
  <nav v-if="serials.length" class="arrival-selection" aria-label="本次新增待办">
    <span>本次新增</span>
    <div>
      <button v-for="serial in serials" :key="serial" type="button" :aria-pressed="selected === serial"
        @click="$emit('select', serial)">{{ serial }}</button>
    </div>
    <button type="button" class="arrival-selection-clear" @click="clear">清除定位</button>
  </nav>
</template>

<style scoped>
.arrival-selection{display:flex;align-items:center;flex-wrap:wrap;gap:7px;color:#285746;padding:6px 0;font-size:13px}
.arrival-selection>span{font-weight:650}
.arrival-selection>div{display:flex;flex:1;min-width:0;gap:5px;overflow:auto}
.arrival-selection button{min-height:40px;padding:2px 8px;border:1px solid #c7d9cb;border-radius:6px;background:#f5f9f5;color:inherit;font:inherit;white-space:nowrap;cursor:pointer}
.arrival-selection button[aria-pressed="true"]{border-color:#306b55;background:#e3f2e7;font-weight:650}
.arrival-selection button:focus-visible{outline:2px solid #308673;outline-offset:1px}
.arrival-selection .arrival-selection-clear{border-color:transparent;background:transparent}
</style>
