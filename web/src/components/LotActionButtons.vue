<script setup>
import { computed } from 'vue'
import { actionChoices, actionLabels } from '../lot-actions'

const props=defineProps({row:Object})
const emit=defineEmits(['open'])
const options=computed(()=>actionChoices(props.row))
const common=computed(()=>options.value.filter(action=>!['WITHDRAW','PAUSE','PROVISIONAL','MERGE','PARTIAL','RESTART','CORRECT'].includes(action)))
const extra=computed(()=>common.value.length ? options.value.filter(action=>!common.value.includes(action)):[])
</script>

<template>
  <div v-if="options.length" class="lot-actions">
    <button v-for="action in common.length?common:options" :key="action" type="button"
      @click="emit('open',row,action)">{{actionLabels[action]}}</button>
    <details v-if="extra.length">
      <summary>其他处理</summary>
      <button v-for="action in extra" :key="action" type="button" @click="emit('open',row,action)">{{actionLabels[action]}}</button>
    </details>
  </div>
</template>
<style scoped>
.lot-actions { display:flex; flex-wrap:wrap; align-items:flex-start; gap:8px; margin-top:10px }
button,summary { cursor:pointer; min-height:42px; border:1px solid #b9cfc4; background:white; color:#154633; font:inherit; font-weight:600; border-radius:7px; box-sizing:border-box; padding:10px 15px }
.lot-actions>button:first-child { background:#146349; color:white; border-color:#146349 }
details[open] { flex-basis:100% }
details button { margin:7px 7px 0 0 }
</style>
