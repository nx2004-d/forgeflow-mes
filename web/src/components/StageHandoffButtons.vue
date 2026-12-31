<script setup>
defineProps({
  stageName: String,
  canReceive: Boolean,
  canMakeup: Boolean,
  count: Number,
  disabled: Boolean,
  disabledReason: String
})
const emit = defineEmits(['receive', 'makeup'])
</script>

<template>
  <div v-if="canReceive || canMakeup" class="stage-handoff-buttons" :aria-label="stageName + '交接操作'" role="group">
    <button v-if="canReceive" type="button" :disabled="disabled" @click="emit('receive')">异常收货</button>
    <button v-if="canMakeup" type="button" :disabled="disabled" @click="emit('makeup')">补报审批
      <span v-if="count > 0" class="stage-handoff-count">{{ count }}</span>
    </button>
    <small v-if="disabled" class="action-reason action-reason--row" role="status">{{ disabledReason || '工序记录正在更新，请稍候再操作。' }}</small>
  </div>
</template>

<style scoped>
.stage-handoff-buttons { display:flex; flex-wrap:wrap; gap:5px; margin-left:auto; }
.stage-handoff-buttons button { display:inline-flex; align-items:center; justify-content:center; gap:4px; min-height:30px;
  padding:2px 7px; border:1px solid #9bc3b0; border-radius:6px; color:#205d48; background:#fff; font-size:12px; font-weight:650; cursor:pointer; }
.stage-handoff-buttons button:hover:not(:disabled) { background:#eef7f1; }
.stage-handoff-buttons button:focus-visible { outline:2px solid #205d48; outline-offset:2px; }
.stage-handoff-buttons button:disabled { opacity:.55; cursor:default; }
.stage-handoff-count { min-width:16px; border-radius:7px; padding-inline:3px; background:#e5f2e8; color:#165f4b;
  text-align:center; font-variant-numeric:tabular-nums; }
@media (max-width:600px) {
  .stage-handoff-buttons { flex-basis:100%; margin-left:0; }
  .stage-handoff-buttons button { min-height:40px; }
}
</style>
