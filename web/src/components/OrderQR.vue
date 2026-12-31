<script setup>
import { ref, watch } from 'vue'
import QRCode from 'qrcode'
const props=defineProps({ order:{type:Object,required:true} })
const image=ref(''),error=ref('')
watch(()=>[props.order.qrPayload,props.order.qrWarning],async ([text,warning],_,onCleanup)=>{
  let active=true
  onCleanup(()=>{active=false})
  image.value='';error.value=warning||''
  if (warning) return
  try {
    if(!text) throw new Error('订单缺少固定二维码内容')
    const value=await QRCode.toDataURL(text,{width:720,margin:4,errorCorrectionLevel:'M'})
    if(active)image.value=value
  } catch(e){ if(active)error.value=e.message }
},{immediate:true})
function download(){
  const a=document.createElement('a');a.href=image.value;a.download='FORGEFLOW-'+props.order.orderNo+'.png';a.click()
}
</script>
<template><section class="qr-card"><h3>固定生产二维码</h3><el-alert v-if="error" :title="error" type="error" :closable="false" />
<img v-if="image" :src="image" alt="订单固定二维码" data-testid="order-qr"><p><strong>{{ order.orderNo }}</strong></p>
<p class="muted">扫码后需登录，并验证生产部门权限</p><div class="qr-actions no-print"><el-button :disabled="!image" @click="download">下载二维码</el-button></div>
<small v-if="!image" class="action-reason" role="status">{{ error ? '二维码生成失败，请刷新订单，仍无二维码时联系管理员核对订单。' : '二维码正在生成，请稍候再下载。' }}</small></section></template>
