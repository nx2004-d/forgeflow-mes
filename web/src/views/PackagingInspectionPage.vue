<script setup>
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import InspectionWorkbench from './InspectionWorkbench.vue'
import { useSession } from '../session'

const route = useRoute()
const session = useSession()
const admin = computed(() => session.roles.includes('admin') && session.permissions.includes('*:*:*'))
const testCopy = computed(() => route.query.mode === 'test')
const standaloneTrial = import.meta.env.VITE_PACKAGING_COPY_TRIAL === 'true'
const shippingAvailable = computed(() => !testCopy.value && !standaloneTrial && session.can('mes:shipping:work'))
</script>

<template>
  <section v-if="testCopy && !admin" class="test-restricted">
    <h1>包装品检</h1>
    <p role="alert">测试副本需要使用正式管理员账号。</p>
    <RouterLink :to="{ name:'packaging-qc' }">返回正式工单</RouterLink>
  </section>
  <InspectionWorkbench v-else :key="testCopy ? 'test' : 'formal'" packaging :test-copy="testCopy">
    <template #before-orders>
      <nav v-if="(admin && !standaloneTrial) || shippingAvailable" class="order-source" aria-label="包装品检工单范围">
        <template v-if="admin && !standaloneTrial">
          <RouterLink :to="{ name:'packaging-qc' }" :aria-current-value="testCopy ? 'false' : 'page'">正式工单</RouterLink>
          <RouterLink :to="{ name:'packaging-qc', query:{ mode:'test' } }" :aria-current-value="testCopy ? 'page' : 'false'">测试副本</RouterLink>
        </template>
        <RouterLink v-if="shippingAvailable" :to="{ name:'shipping' }">出货</RouterLink>
      </nav>
      <p v-if="testCopy" class="copy-notice">使用原订单图稿模拟品检。保存只写入测试副本。</p>
    </template>
  </InspectionWorkbench>
</template>

<style scoped>
.order-source{display:flex;flex-wrap:wrap;gap:6px;margin:6px 0}
.order-source a{display:inline-flex;align-items:center;justify-content:center;min-height:44px;padding:4px 10px;border:1px solid #c7d9cb;border-radius:6px;background:white;color:#244d3e;text-decoration:none;font-size:14px;box-sizing:border-box}
.order-source a[aria-current=page]{border-color:#145d52;background:#145d52;color:white;font-weight:650}
.order-source a:hover{border-color:#145d52}
@media(min-width:901px){.order-source a{min-height:var(--mes-control,34px)}}
@media(max-width:900px){.order-source a{flex:auto}}
.order-source a:focus-visible,.test-restricted a:focus-visible{outline:2px solid #308673;outline-offset:2px}
.copy-notice,.test-restricted{padding:10px 12px;border-radius:8px;background:#f3f7ef;color:#314e40}
.test-restricted{margin:16px}
</style>
