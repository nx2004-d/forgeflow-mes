<script setup>
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { groupProductionArrivals } from '../production-arrivals'

const props = defineProps({ arrivals:{ type:Array, required:true } })
const emit = defineEmits(['read', 'open'])
const latest = computed(() => [...props.arrivals].reverse())
const router = useRouter()
const groups = computed(() => groupProductionArrivals(latest.value,router))
const orderCount = computed(() => new Set(latest.value.map(item => item.workorderId)).size)
function open(event, items) {
  event.currentTarget.closest('details').open = false
  emit('open',items)
}
</script>

<template>
  <details v-if="latest.length" class="arrival-badge">
    <summary aria-live="polite">新增 {{ orderCount }} 单</summary>
    <div class="arrival-details">
      <div class="arrival-groups" aria-label="新增订单">
        <section v-for="group in groups" :key="group.key">
          <button type="button" class="arrival-group" :disabled="!!group.reason" @click="open($event,group.items)">
            {{ group.stageName }} · {{ group.items.length }} 单
            <span v-if="group.items[0].kind==='LOT_RECEIVE' && group.items.length>1">（逐单查看）</span>
            <span v-else-if="group.items.length>100">（先列出 100 单）</span>
          </button>
          <small v-if="group.reason" class="action-reason" role="alert">{{ group.reason }}</small>
          <ul>
            <li v-for="item in group.items" :key="item.workorderId">
              <button type="button" :disabled="!!group.reason" @click="open($event,[item])">{{ item.serialNo || item.workorderId }}</button>
            </li>
          </ul>
        </section>
      </div>
      <button class="mark-read" type="button" @click="$emit('read')">标为已读</button>
    </div>
  </details>
</template>

<style scoped>
.arrival-badge{position:relative;flex:none;color:#145d52;line-height:1.45;font-size:13px}
.arrival-badge summary{display:flex;align-items:center;gap:6px;min-height:36px;padding:5px 9px;border:1px solid #a8cbbf;border-radius:7px;background:#e8f4ee;font-weight:650;white-space:nowrap;cursor:pointer;list-style:none}
.arrival-badge summary::-webkit-details-marker{display:none}
.arrival-badge summary::after{content:'';width:5px;height:5px;border-right:1px solid currentColor;border-bottom:1px solid currentColor;transform:translateY(-1px) rotate(45deg)}
.arrival-badge[open] summary::after{transform:translateY(1px) rotate(225deg)}
.arrival-badge summary:focus-visible,.arrival-details button:focus-visible{outline:2px solid #308673;outline-offset:2px}
.arrival-details{position:absolute;z-index:45;inset-block-start:calc(100% + 5px);inset-inline-end:0;width:min(260px,calc(100vw - 24px));padding:8px;border:1px solid #cfddd5;border-radius:8px;background:#fff;box-shadow:0 4px 12px #173b3026}
.arrival-groups{max-height:min(42vh,280px);overflow:auto}
.arrival-details section+section{margin-top:7px;padding-top:7px;border-top:1px solid #ebf0ed}
.arrival-details ul{display:flex;flex-wrap:wrap;gap:4px;margin:4px 0 0;padding:0;list-style:none}
.arrival-details button{min-height:36px;padding:4px 8px;border:0;border-radius:5px;background:#eef6f1;color:inherit;font-size:13px;cursor:pointer}
.arrival-details .arrival-group{width:100%;text-align:left;font-weight:650}
.arrival-details small{display:block;padding:4px 0;color:#a52323;font-size:13px}
.arrival-details button:disabled{opacity:.55;cursor:not-allowed}
.arrival-details .mark-read{float:right;margin-top:6px}
.arrival-details::after{display:block;clear:both;content:''}
</style>
