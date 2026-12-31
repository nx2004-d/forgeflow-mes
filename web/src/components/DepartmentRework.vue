<script setup>
import { inject, ref } from 'vue'

const inbox = inject('reworkInbox',ref(null))
const load = inject('refreshReworkInbox',() => {})
defineExpose({load})
</script>

<template>
  <section class="dept-rework" aria-label="本工序返工">
    <div><h2>异常处理</h2><p v-if="inbox?.unavailable">待办数量更新失败，请进入工作台核对。</p><p v-else-if="inbox">{{inbox.pending}} 项待处理 · 返工交接及进度</p><p v-else>返工审批、交接及进度</p></div>
    <router-link to="/rework">查看异常任务 ›</router-link>
  </section>
</template>

<style scoped>
.dept-rework{display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:10px;margin:10px 0;padding:12px 14px;border:1px solid #cddfd8;border-radius:10px;background:#edf6f2;color:#173f36;text-align:left;overflow-wrap:anywhere}
h2{font-size:17px;margin:0}p{font-size:13px;margin:5px 0 0;color:#4f7064}a{display:inline-block;background:#146954;color:white;text-decoration:none;border-radius:7px;padding:9px 12px;font-size:14px}
</style>
