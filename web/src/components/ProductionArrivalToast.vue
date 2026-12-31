<script setup>
import { computed, watch } from 'vue'
import { useRouter } from 'vue-router'
import { groupProductionArrivals } from '../production-arrivals'

const props = defineProps({ arrivals:{ type:Array, required:true } })
const emit = defineEmits(['dismiss', 'open'])
const router = useRouter()
const groups = computed(() => groupProductionArrivals(props.arrivals,router))

watch(() => props.arrivals, (items, _, onCleanup) => {
  if (!items.length) return
  const timer = setTimeout(() => emit('dismiss'), 12000)
  onCleanup(() => clearTimeout(timer))
})
</script>

<template>
  <Teleport to="body">
    <section v-if="groups.length" class="arrival-toast" aria-label="新订单提醒">
      <div class="arrival-toast-content" aria-live="polite">
        <div v-for="group in groups" :key="group.key" class="arrival-toast-item">
          <strong>{{ group.stageName }}新增 {{ group.items.length }} 单</strong>
          <button type="button" :disabled="!!group.reason" @click="$emit('open', group.items)">查看待办</button>
          <small v-if="group.reason" class="action-reason" role="alert">{{ group.reason }}</small>
        </div>
      </div>
      <button type="button" class="arrival-toast-dismiss" aria-label="关闭提醒" @click="$emit('dismiss')">×</button>
    </section>
  </Teleport>
</template>

<style scoped>
.arrival-toast{position:fixed;z-index:60;inset-block-start:max(64px,env(safe-area-inset-top));inset-inline-end:max(12px,env(safe-area-inset-right));display:flex;align-items:flex-start;gap:6px;inline-size:min(390px,calc(100vw - 24px));padding:8px;border:1px solid #b3cdba;border-radius:12px;background:#f6fbf7;color:#173b2e;box-shadow:0 8px 24px #1b3e3029}
.arrival-toast-content{min-width:0;flex:1;max-block-size:min(240px,50vh);overflow:auto}
.arrival-toast-item{display:flex;flex-wrap:wrap;gap:8px;align-items:center;justify-content:space-between;padding:3px 4px;font-size:14px}
.arrival-toast-item small{flex-basis:100%;font-size:13px;color:#a52323}
.arrival-toast-item button:disabled{opacity:.55;cursor:not-allowed}
.arrival-toast-item+div{border-top:1px solid #dce9de}
.arrival-toast-item strong{overflow-wrap:anywhere}
.arrival-toast button{border:0;border-radius:7px;min-height:44px;cursor:pointer;font:inherit}
.arrival-toast button:focus-visible{outline:2px solid #308673;outline-offset:2px}
.arrival-toast-item button{flex:none;padding:0 11px;background:#14614f;color:#fff;font-weight:650}
.arrival-toast .arrival-toast-dismiss{min-width:40px;background:transparent;color:#345a4d;font-size:22px}
</style>
