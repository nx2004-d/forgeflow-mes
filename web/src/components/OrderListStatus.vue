<script setup>
defineProps({ dueInDays: Number, overdueClass: String })
</script>

<template>
  <span v-if="dueInDays < 0" class="order-overdue" :class="overdueClass">逾期 <span>{{ -dueInDays }}</span> 天</span>
  <template v-else>
    <slot />
    <span v-if="dueInDays === 0" class="order-due-today">今日到期</span>
  </template>
</template>

<style scoped>
span.order-overdue { color: #ba281c }
/* Keep the day count in the same CJK typeface as the status text. */
.order-overdue > span { font-family: "PingFang SC", "Microsoft YaHei", sans-serif }
span.order-overdue:is(.order-state, .board-state) { background: #ffebe9 }
.order-due-today { display: block; color: #a45100; font-size: 13px; font-weight: 600 }
@media (max-width: 900px) {
  .order-due-today { display: inline-block; margin-inline-start: 4px }
}
</style>
