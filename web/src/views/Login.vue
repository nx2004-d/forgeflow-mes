<script setup>
import { ref, reactive, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useSession } from '../session'
import { api, isCaptchaEnabled } from '../api'
import { installRoutes, scanOrLoginDestination } from '../router'
const route=useRoute(), router=useRouter(), session=useSession()
const form=reactive({username:'',password:'',code:'',uuid:''}), busy=ref(false), error=ref(''), captcha=ref(''), captchaEnabled=ref(false)
async function loadCaptcha() {
  try { const r=await api('/captchaImage',{anonymous:true}); captchaEnabled.value=isCaptchaEnabled(r); captcha.value=r.img ? 'data:image/png;base64,'+r.img : ''; form.uuid=r.uuid || ''; form.code='' }
  catch(e) { error.value=e.message }
}
async function submit() {
  if(busy.value) return
  if(!form.username.trim() || !form.password || (captchaEnabled.value && !form.code)) { error.value='请填写账号、密码及验证码'; return }
  busy.value=true; error.value=''
  try { await session.login({...form,username:form.username.trim()}); form.password=''; installRoutes(router,session); await router.replace(await scanOrLoginDestination(session,route.query.redirect)) }
  catch(e) { error.value=e.message; await loadCaptcha() }
  finally { busy.value=false }
}
onMounted(loadCaptcha)
</script>
<template><div class="login-page"><section class="login-art"><div class="brand">FORGEFLOW<span>MANUFACTURING EXECUTION</span></div><div><div class="caption">从创建到交付 · 每一步可追溯</div><h1>生产有序<br>交接有据</h1><p>统一订单、部门与生产进度。<br>让团队专注每一次可靠的交接。</p></div><p>FORGEFLOW MES</p></section>
<div class="login-form"><h2>登录生产管理</h2><p class="muted">使用管理员或已授权员工账号登录</p><el-alert v-if="error" :title="error" type="error" :closable="false" class="error" />
<el-form label-position="top" @submit.prevent="submit"><el-form-item label="账号"><el-input v-model="form.username" aria-label="账号" autocomplete="username" /></el-form-item>
<el-form-item label="密码"><el-input v-model="form.password" aria-label="密码" type="password" show-password autocomplete="current-password" /></el-form-item>
<el-form-item v-if="captchaEnabled" label="验证码"><div class="row"><el-input v-model="form.code" aria-label="验证码" autocomplete="off" /><button type="button" @click="loadCaptcha" aria-label="刷新验证码"><img v-if="captcha" :src="captcha" alt="验证码" width="110"><span v-else>刷新验证码</span></button></div></el-form-item>
<el-button type="primary" native-type="submit" :loading="busy" style="width:100%;margin-top:8px">登录</el-button><small v-if="busy" class="action-reason" role="status">正在核验账号，请等待登录结果。</small></el-form><p class="muted">扫码进入后，登录成功将返回对应订单。</p></div></div></template>
