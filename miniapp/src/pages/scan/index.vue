<template>
 <view class="page-shell"><view class="surface panel">
  <text class="title">扫码识别订单</text>
  <text class="hint">请将一张标签放在取景框中心。扫码只查单，未接单、未报工。</text>
  <!-- #ifdef H5 -->
  <view class="choices">
   <button class="primary-button" :disabled="busy" @tap="choose('camera')">拍照识码</button>
   <button :disabled="busy" @tap="choose('album')">从相册选择</button>
  </view>
  <!-- #endif -->
  <!-- #ifndef H5 -->
  <button class="primary-button" :disabled="busy" @tap="scanOrder">相机扫码或从相册选择</button>
  <!-- #endif -->
  <text v-if="busy" class="action-reason">正在核对，请等待结果或取消后重试。</text>
  <input v-model.trim="number" class="field-control input" :disabled="busy" placeholder="流水号、工单编号或二维码地址" @input="reset" @confirm="openManual" />
  <text v-if="candidate" class="action-reason">请核对上方编号。画面有多个码时，请遮住其他标签后重扫。</text>
  <button :disabled="busy" @tap="openManual">{{candidate?'核对编号并查询':'查询订单'}}</button>
  <text v-if="error" class="action-reason">{{error}}</text>
  <view v-if="order" class="summary">
   <text class="title">流水号 {{order.serialNo}} · {{order.designNo || '图号待核对'}}</text>
   <text>工序 {{order.name || '待核对'}} · 本阶段 {{order.required ?? '待核对'}} 件</text>
   <text v-for="row in summary.batches" :key="row.id">批次 {{row.label}} · {{row.stage}} · {{row.quantity}} 件 · {{row.state}}</text>
   <text v-if="!summary.batches.length">暂无可见批次，请核对派单。</text>
   <text v-if="summary.next">下一步　{{summary.next}}</text>
   <text v-if="summary.reason" class="action-reason">{{summary.reason}}</text>
   <button v-if="order.artworkUrl" :disabled="busy" @tap="artwork">查看当前核定图稿</button>
   <text v-else class="action-reason">当前无可查看的图稿，请联系开单员。</text>
   <button class="primary-button" :disabled="busy" @tap="openLots">核对批次</button>
  </view>
 </view></view>
</template>
<script>
import {requireLogin,getAccess,getToken} from '../../utils/auth'
import {get} from '../../utils/request'
import {extractOrderNo,nativeCandidate} from '../../utils/scan'
import {openOrder,rememberOrder} from '../../utils/flow'
import {readLotImage} from '../../utils/lot-media'
import {lookupLot,scanSummary,scanError} from '../../../../web/src/scan-order.js'
// #ifdef H5
import {readQrPayload} from '../../../../web/src/mould-intake.js'
// #endif
export default {
 data(){return {number:'',busy:false,order:null,candidate:false,error:'',session:'',request:0}},
 computed:{summary(){return this.order ? scanSummary(this.order) : null}},
 onLoad(options){
   const no=extractOrderNo(options,true)
   if(no){rememberOrder(no);this.number=/^\d+$/.test(no)?'orderNo='+no:no}
   this.session=getToken()
 },
 onShow(){
   if(!requireLogin())return
   if(this.session!==getToken()){
     this.reset();this.number='';this.busy=false;this.session=getToken()
   }
 },
 onUnload(){this.request++},
 methods:{
  reset(){this.request++;this.error='';this.order=null;this.candidate=false},
  async openManual(){
    if(this.busy)return
    this.reset()
    const code=extractOrderNo(this.number,true)
    if(!code){this.error='请输入单个有效的流水号或工单编号。';return}
    const request=this.request,session=this.session
    if(!session || session!==getToken())return
    this.busy=true
    try{
      if(getAccess().canUseLots===true){
        const target=code.startsWith('serialNo=') ? {serialNo:code.slice(9)} : {orderNo:code}
        const order=await lookupLot(get,target)
        if(session!==getToken() || request!==this.request)return
        this.order=order
        if(this.order)return
      }
      openOrder(code)
    }catch(e){if(session===getToken() && request===this.request)this.error=scanError(e)}
    finally{if(request===this.request)this.busy=false}
  },
  openLots(){if(!this.busy && this.order && this.session===getToken())uni.navigateTo({url:'/pages/lots/index?id='+this.order.workorderId})},
  async artwork(){
    if(this.busy || !this.order || this.session!==getToken())return
    this.busy=true
    try{await readLotImage(this.order)}catch(e){this.error=scanError(e)}finally{this.busy=false}
  },
  accept(result,request){
    if(request!==this.request || this.session!==getToken())return
    this.number=nativeCandidate(result)
    this.candidate=!!this.number
    if(!this.candidate)this.error='未识别到唯一有效的编号，请重新拍照或手动查询。'
  },
  // #ifdef H5
  choose(source){
    if(this.busy)return
    this.reset();this.busy=true;this.number=''
    const request=this.request
    uni.chooseImage({count:1,sourceType:[source],sizeType:['original'],
      success:async result=>{
        try{this.accept({result:await readQrPayload(result.tempFiles[0])},request)}
        catch(e){if(request===this.request)this.error=scanError(e)}
        finally{if(request===this.request)this.busy=false}
      },
      fail:e=>{if(request===this.request){this.busy=false;if(!String(e.errMsg).includes('cancel'))this.error='无法读取图片，请重新选择。'}}
    })
  },
  // #endif
  // #ifndef H5
  scanOrder(){
    if(this.busy)return
    this.reset();this.busy=true;this.number=''
    const request=this.request
    uni.scanCode({scanType:['qrCode'],onlyFromCamera:false,
      success:r=>this.accept(r,request),
      fail:e=>{if(request===this.request && !String(e.errMsg).includes('cancel'))this.error='扫码失败，可手动输入订单编号。'},
      complete:()=>{if(request===this.request)this.busy=false}
    })
  }
  // #endif
 }
}
</script>
<style scoped>
.panel{padding:32rpx;overflow-wrap:anywhere}
.title{display:block;font-size:36rpx;font-weight:700}
.hint{display:block;color:#53645e;line-height:1.7;margin:24rpx 0}
.choices{display:flex;gap:12rpx}
.choices button{flex:1}
.input{margin:32rpx 0 20rpx}
.summary{border-top:1px solid #d3e1dc;margin-top:28rpx;padding-top:24rpx}
.summary text{display:block;margin-bottom:14rpx}
.summary button{margin-top:16rpx}
.action-reason{display:block;color:#a03225;margin:12rpx 0;font-size:26rpx}
</style>
