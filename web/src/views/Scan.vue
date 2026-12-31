<script setup>
import { ref, onMounted, onBeforeUnmount } from 'vue'
import { useRoute,useRouter } from 'vue-router'
import { api } from '../api'
import { exactLot, lookupLot, scanError, scanTarget } from '../scan-order'
import OrderScanCard from '../components/OrderScanCard.vue'
import OrderScanInput from '../components/OrderScanInput.vue'

const route=useRoute(),router=useRouter(),busy=ref(false),error=ref('')
const number=ref(''),mode=ref('serial'),order=ref(null),scanner=ref(null)
let disposed=false
onBeforeUnmount(()=>{disposed=true})

async function resolveOrderNo(orderNo){
  const query={orderNo}
  try{
    const {data}=await api('/badge/flow/resolve',{query})
    if (data.order.orderNo && data.order.orderNo !== orderNo) throw new Error('订单编号不一致，请核对后重新查询。')
    return data.order.workorderId
  }catch(e){
    if(e.code!==404)throw e
    const {data}=await api('/mes/orders/resolve-legacy',{query})
    return data.workorderId
  }
}
function reset(clearInput){
  if(clearInput===true)number.value=''
  error.value=''
  order.value=null
}
function manual(){
  if(busy.value)return
  scanner.value.reset()
  const key=mode.value==='serial'?'serialNo':'orderNo'
  lookup(scanTarget('/scan/upload?'+key+'='+encodeURIComponent(number.value.trim())),false,true)
}
async function lookup(target,fromRoute=false,manualEntry=false){
  if(busy.value)return
  reset()
  if(!target){error.value='编号无效或不唯一，请核对流水号或原工单编号。';return}
  number.value=target.serialNo||target.orderNo
  mode.value=target.serialNo?'serial':'legacy'
  busy.value=true
  try{
    // Deep links have already passed the router's exact batch lookup.
    if(!fromRoute && router.hasRoute('lots')){
      const row=await lookupLot((path,query)=>api(path,{query}),target)
      if(disposed)return
      order.value=row
      if(order.value){
        if (manualEntry) await router.replace({name:'lots',query:{id:order.value.workorderId}})
        return
      }
    }
    let id
    if (target.serialNo) {
      const {data}=await api('/mes/orders/resolve',{query:target})
      id=exactLot([data],target).workorderId
    } else id=await resolveOrderNo(target.orderNo)
    if(!/^[1-9]\d*$/.test(String(id))||!Number.isSafeInteger(Number(id)))throw new Error('订单编号无效，请核对后重试')
    if(!disposed)await router.replace('/orders/'+id)
  }catch(e){error.value=scanError(e)}
  finally{busy.value=false}
}
onMounted(()=>{if(Object.keys(route.query).length)lookup(scanTarget(route.fullPath),true)})
</script>
<template>
  <div class="page-head"><div><h1>识别生产订单</h1><p class="muted">扫码仅查单，未接单、未报工。只拍一张标签，或手动输入编号。</p></div></div>
  <form class="panel scan-form" @submit.prevent="manual">
    <div class="toolbar">
      <el-select v-model="mode" aria-label="编号类型" :disabled="busy" @change="reset"><el-option value="serial" label="流水号"/><el-option value="legacy" label="原兼容编号"/></el-select>
      <OrderScanInput ref="scanner" :disabled="busy" @lookup="lookup" @reset="reset">
        <input v-model="number" aria-label="订单编号" placeholder="请输入订单编号" :disabled="busy" maxlength="128" @input="scanner.reset()">
      </OrderScanInput>
      <el-button type="primary" native-type="submit" :loading="busy">查询订单</el-button>
    </div>
    <small v-if="busy" class="action-reason" role="status">正在查询订单，请等结果返回。</small>
    <p v-if="error" class="action-reason" role="alert">{{error}}</p>
    <OrderScanCard v-if="order" :order="order">
      <el-button type="primary" @click="router.push({name:'lots',query:{id:order.workorderId}})">核对批次</el-button>
    </OrderScanCard>
  </form>
</template>
<style scoped>
.scan-form { max-width:720px }
.toolbar { display:flex; flex-wrap:wrap; gap:10px; align-items:center }
.toolbar .el-select { width:120px }
.toolbar input { min-height:44px; border:1px solid #b9cfc4; border-radius:7px; padding:9px 12px; font:inherit }
.toolbar .order-scan { min-width:170px }
.scan-form .el-button { min-height:44px }
@media(max-width:500px){ .toolbar .order-scan { order:-1; flex-basis:100% } }
</style>
