<script setup>
import { computed } from 'vue'
import { lotInstructions } from '../lot-actions'
const props=defineProps({order:Object,compact:Boolean})
const rows=computed(()=>lotInstructions(props.order))
</script>
<template>
  <details v-if="rows.length" :open="!compact" class="instructions">
    <summary>核对生产要求</summary>
    <dl aria-label="本单生产要求">
      <div v-for="row in rows" :key="row.label"><dt>{{row.label}}</dt><dd>{{row.text}}</dd></div>
    </dl>
  </details>
</template>
<style scoped>
.instructions { font-size:14px; color:#21473b; line-height:1.5; overflow-wrap:anywhere }
summary { cursor:pointer; padding:8px 0; font-weight:600 }
dl { margin:0 0 10px; padding:8px 10px; background:#f2f7f5; border-radius:6px }
dl div { display:grid; grid-template-columns:7em minmax(0,1fr); gap:6px; padding:2px 0 }
dt { color:#53675f }
dd { margin:0; white-space:pre-wrap; font-weight:500 }
</style>
