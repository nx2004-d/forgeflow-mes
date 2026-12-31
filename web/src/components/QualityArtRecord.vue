<script setup>
import { artVersion } from '../quality-artwork.js'
defineProps({record:{type:Object,required:true}})
</script>
<template>
  <details class="art-record">
    <summary>图稿核对 · {{record.designNo || '图号未登记'}} · {{artVersion(record)}} · {{record.items.length}} 项</summary>
    <p>{{record.productName}} · {{record.craft}} · 规则 #{{record.ruleId}}</p>
    <ol>
      <li v-for="(item,i) in record.items" :key="i">
        <strong>{{item.name}}</strong>　{{item.standard}}
        <span v-if="record.verdicts[i].pass"> · 合格</span>
        <span v-else class="issue"> · 不良，距左 {{record.verdicts[i].x/100}}%，距顶 {{record.verdicts[i].y/100}}%　{{record.verdicts[i].note}}</span>
      </li>
    </ol>
  </details>
</template>
<style scoped>
.art-record { grid-column:1/-1; overflow-wrap:anywhere; font-size:14px; line-height:1.6 }
summary { cursor:pointer; color:#135e50; padding:6px 0 }
ol { padding-left:22px }
.issue { color:#a43120 }
</style>
