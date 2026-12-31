<script setup>
import { ref, onBeforeUnmount, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useSession } from './session'
import QualityCheck from './components/QualityCheck.vue'
import { qualityPrompt } from './quality-check'

const router = useRouter()
const session = useSession()
watch(() => session.token, () => qualityPrompt.value?.cancel(), {flush:'sync'})
const failedPage = ref('')

router.onError((_error, to) => {
  failedPage.value = to.fullPath
})

router.afterEach((_to, _from, failure) => {
  if (!failure) {
    failedPage.value = ''
    qualityPrompt.value?.cancel()
  }
})
onBeforeUnmount(() => qualityPrompt.value?.cancel())

function reopenPage() {
  // Reload the document so the browser can get a fresh entry point and route scripts.
  window.location.assign(window.location.origin + router.resolve(failedPage.value).href)
}
</script>

<template>
  <el-alert
    v-if="failedPage"
    class="navigation-alert no-print"
    title="页面暂时无法打开"
    type="error"
    show-icon
    @close="failedPage = ''"
  >
    <el-button type="primary" size="small" @click="reopenPage">重新打开页面</el-button>
  </el-alert>
  <router-view />
  <QualityCheck v-if="qualityPrompt" :key="qualityPrompt.data.ticket" :prompt="qualityPrompt" />
</template>

<style scoped>
.navigation-alert {
  position: fixed;
  top: 16px;
  right: 16px;
  z-index: 1000;
  width: min(360px, calc(100% - 32px));
  box-shadow: var(--el-box-shadow-light);
}
</style>
