<template><view class="page-shell">
 <view v-if="error" class="surface box warning">{{error}}</view>
 <view v-if="loading && !order" class="surface box">正在读取订单</view>
 <view v-if="legacy" class="surface box"><text class="title">旧订单 {{orderNo}}</text><text class="hint">该订单使用原生产进度流程，请选择部门后填写报工信息。</text><button @tap="openLegacy">打开旧订单报工</button></view>
 <template v-if="order">
 <view class="surface box"><text class="title">{{order.orderNo}}</text><text class="hint">{{label(order.flowStatus)}} · 阶段完成 {{order.progressPercent}}% · 版本 {{order.version}}</text><button size="mini" :disabled="loading||sending" @tap="load">刷新状态</button>
 <text v-if="busyReason" class="action-reason">{{busyReason}}</text>
 <view v-if="pending && !challenge" class="warning">
  <text v-if="!busyReason" class="action-reason">上一笔操作结果尚未确认。请重试原操作，不要换设备重复提交。</text>
  <button :disabled="sending||loading" @tap="retry">{{sending?'正在确认':'重试原操作'}}</button>
 </view>
 <view v-if="challenge" class="warning">
  <text>{{order.currentStage?.workshopNameSnapshot}} · {{challenge.mode}} {{challenge.quantity}} 件。请按实物逐件核对。</text>
  <button class="primary-button" :disabled="sending||loading" @tap="passCheck">已核实 {{challenge.quantity}} 件全部合格，提交{{challenge.mode}}并继续</button>
  <button :disabled="sending||loading" @tap="webCheck">有不良或需照片，转网页处理</button>
 </view>
 <view v-if="webGuidance" class="warning">
  <text class="action-reason">{{webGuidance}}</text>
  <text class="hint">网页路径 {{progressPath}}</text>
  <button @tap="copyProgressPath">复制网页路径</button>
 </view>
 <view class="actions"><button v-for="action in allowed" :key="action" class="primary-button" :disabled="!!pending||loading||sending" @tap="choose(action)">{{action==='COMPLETE'?completeLabel:actionSpecs[action].label}}</button></view>
 <text v-if="!allowed.length && !busyReason && !pending" class="action-reason">{{noActionReason}}</text>
 <button v-if="canUseLots && order.templateVersion==='explicit-v1'" class="primary-button" @tap="openLots">核对本单批次</button>
 </view>
 <view v-if="selected && !pending" class="surface box"><text class="title">{{selected==='COMPLETE'?completeLabel:actionSpecs[selected].label}}</text><text class="hint">请核对订单 {{order.orderNo}} 与当前部门后确认。</text>
 <view v-if="selected==='COMPLETE'&&movement">
  <text class="hint">{{movement.hint}}</text>
  <input v-if="movement.required" v-model="movementQuantity" type="number" maxlength="10" class="field-control" placeholder="本次实际件数"/>
 </view>
 <picker v-if="actionSpecs[selected].target" :range="targets" range-key="workshopNameSnapshot" :value="targetIndex" @change="targetIndex=Number($event.detail.value)"><view class="picker">返工目标：{{targets[targetIndex]?.workshopNameSnapshot||'请选择'}}</view></picker>
 <textarea v-if="actionSpecs[selected].reason" v-model="remark" maxlength="1000" class="reason" placeholder="填写原因（必填）" />
 <button class="primary-button" :disabled="!!confirmReason" @tap="confirm">确认操作</button>
 <text v-if="confirmReason" class="action-reason">{{confirmReason}}</text>
 <button :disabled="sending" @tap="selected=''">返回</button>
 </view>
 <view class="surface box"><text class="title">部门流程</text><view v-for="stage in order.stages" :key="stage.stageId" class="stage"><text>{{stage.seqNo}}. {{stage.workshopNameSnapshot}}</text><text class="hint">第 {{stage.attemptNo}} 轮 · {{label(stage.stageStatus)}}</text><text class="small">接收 {{stage.receivedAt||'—'}} / 完成 {{stage.completedAt||'—'}}</text></view></view>
 <view class="surface box"><text class="title">流转历史</text><text v-if="historyError" class="action-reason">{{historyError}}</text><view v-for="event in events" :key="event.eventId" class="stage"><text>{{eventNames[event.eventType]||event.eventType}}</text><text class="hint">{{event.createdAt}} · {{stageName(event.stageId)}}<text v-if="event.attemptNo"> · 第 {{event.attemptNo}} 轮</text></text><text class="small">{{label(event.fromStatus)}} → {{label(event.toStatus)}} · 操作人 {{event.actorUserId||'系统'}}</text><text v-if="event.remark" class="hint">{{event.remark}}</text></view></view>
 </template></view></template>
<script>
import {getAccess,getToken,requireLogin} from '../../utils/auth'
import {get,post} from '../../utils/request'
import {extractOrderNo} from '../../utils/scan'
import {lookupLot,scanError} from '../../../../web/src/scan-order.js'
import {resolve,journalFor,sendPending,rememberOrder,prepareAction,actionSpecs,label,eventNames,printMovement,simpleCheck,submitSimpleCheck} from '../../utils/flow'
export default{
 data(){return{orderNo:'',serial:false,order:null,legacy:false,allowed:[],events:[],error:'',historyError:'',loading:false,sending:false,pending:null,selected:'',remark:'',targetIndex:0,actionSpecs,eventNames,
  snapshot:null,movementQuantity:'',challenge:null,verifiedKey:'',webGuidance:''}},
 computed:{
  movement(){return printMovement(this.snapshot,this.movementQuantity)},
  completeLabel(){return this.movement?.label||(this.snapshot?.qualityConfirmation?'质检并完成本部门':actionSpecs.COMPLETE.label)},
  progressPath(){return '/orders/'+this.order.workorderId+'?tab=progress'},
  canUseLots(){return this.order && getAccess().canUseLots===true},
  targets(){return(this.order?.stages||[]).filter(s=>s.seqNo<=this.order.currentStage?.seqNo)},
  busyReason(){
   if(this.sending)return '正在确认操作，请等待结果，勿重复提交。'
   return this.loading?'正在更新订单，请等状态刷新后再操作。':''
  },
  confirmReason(){
   if(this.busyReason)return this.busyReason
   if(this.pending)return '上一笔结果未确认，请先点“重试原操作”。'
   if(!this.selected)return ''
   if(this.selected==='COMPLETE'&&this.movement?.error)return this.movement.error
   const spec=actionSpecs[this.selected]
   if(spec.reason&&!this.remark.trim())return '原因未填写，请在上方填写原因后再确认。'
   if(spec.target&&!this.targets[this.targetIndex])return '缺少返工部门，请选择当前或更早的部门。'
   return ''
  },
  noActionReason(){
   const {flowStatus,currentStage}=this.order
   if(flowStatus==='CLOSED')return '订单已关单，如需更正请联系订单负责人核对。'
   if(flowStatus==='CANCELED')return '订单已取消，请核对订单号或联系订单负责人。'
   if(flowStatus==='WAIT_CLOSE')return '生产已完成，请发货人员核对包装和发货记录。'
   if(flowStatus==='SHIPPED')return '已发货，请由业务员核实客户收货及质量情况。'
   if(currentStage?.stageStatus==='SAMPLE_HOLD')return '样品待确认或放行，请由本单业务员或开单员前往网页的样品工作台处理。'
   if(this.canUseLots && this.order.templateVersion==='explicit-v1' && flowStatus==='ACTIVE')return '本单按实物批次办理，请先核对工序与件数。'
   if(this.order.templateVersion==='explicit-v1')return flowStatus==='ON_HOLD'?'当前订单暂停，请在网页核对待审批内容。':'新版订单请在专用工作台办理。请前往网页核对生产单及当前工序。'
   if(flowStatus==='ON_HOLD')return '返工申请待审批，请联系审批人处理后刷新状态。'
   const stage=currentStage?.workshopNameSnapshot
   return stage?`当前由${stage}处理（${label(currentStage.stageStatus)}），请联系该部门负责人核对进度和账号权限。`:'暂无可执行操作，请联系管理员核对工序、账号权限和部门分配。'
  },
 },
 onLoad(options){
  const code=extractOrderNo(options,true)
  this.serial=code.startsWith('serialNo=')
  this.orderNo=this.serial?code.slice(9):code
  if(code)rememberOrder(code)
 },
 onShow(){if(requireLogin())this.load()},
 onPullDownRefresh(){this.load().finally(()=>uni.stopPullDownRefresh())},
 methods:{
 openLots(){if(this.canUseLots)uni.navigateTo({url:'/pages/lots/index?id='+this.order.workorderId})},
 label,stageName(id){return this.order?.stages.find(s=>s.stageId===id)?.workshopNameSnapshot||'订单'},
 async load(){
  if(this.loading||this.sending)return
  const session=getToken()
  if(!session)return
  this.loading=true;this.error='';this.allowed=[];this.selected='';this.legacy=false
  try{
   if(!this.orderNo)throw new Error('缺少有效订单编号')
   rememberOrder(this.serial?'serialNo='+this.orderNo:this.orderNo)
   if(getAccess().canUseLots===true){
    const lot=await lookupLot(get,this.serial?{serialNo:this.orderNo}:{orderNo:this.orderNo})
    if(session!==getToken())return
    if(lot){
     uni.removeStorageSync('forgeflow-mini-return-order')
     uni.redirectTo({url:'/pages/lots/index?id='+lot.workorderId})
     return
    }
   }
   const result=await resolve(this.orderNo,this.serial)
   if(session!==getToken())return
   if(this.serial){
    this.orderNo=result.orderNo||result.data.order.orderNo
    this.serial=false
    rememberOrder(this.orderNo)
   }
   if(result.kind==='legacy'){this.order=null;this.pending=null;this.legacy=true;return}
   this.order=result.data.order
   this.snapshot=result.data
   const dedicated=this.order.templateVersion==='explicit-v1'
   this.allowed=dedicated?[]:(result.data.allowedActions||[]).filter(a=>actionSpecs[a])
   const pending=dedicated?null:journalFor(this.order.workorderId).read()
   if(this.challenge && !this.matchesCheck(pending))this.challenge=null
   this.pending=pending
   if(!this.pending){this.challenge=null;this.webGuidance=''}
   this.events=[];this.historyError=''
   try{this.events=(await get('/badge/flow/orders/'+this.order.workorderId+'/timeline')).data}
   catch(e){this.historyError=e.code===403?'缺少流转历史查看权限，请联系管理员核对。':e.message}
  }catch(e){this.error=scanError(e);this.order=null;this.allowed=[]}
  finally{
   this.loading=false
   if(session!==getToken()){
    this.order=this.snapshot=this.pending=this.challenge=null
    this.allowed=[];this.events=[];this.legacy=false
    this.error='登录已变化，请在当前账号重新扫码。'
   }
  }
 },
 choose(action){if(this.pending||this.sending||!this.allowed.includes(action))return;this.selected=action;this.remark=this.movementQuantity=this.webGuidance=this.verifiedKey='';this.targetIndex=Math.max(0,this.targets.findIndex(s=>s.stageId===this.order.currentStageId))},
 async confirm(){
  if(this.sending||this.loading||this.pending)return
  try{
   const req=prepareAction(this.order,this.allowed,this.selected,this.remark,this.targets[this.targetIndex]?.stageId,this.movement)
   this.pending=journalFor(this.order.workorderId).prepare(req.url,req.body)
   await this.retry()
  }catch(e){this.error=e.message}
 },
 async retry(){
  if(this.sending||this.loading||this.challenge||!this.order||this.order.templateVersion==='explicit-v1')return
  this.sending=true;this.error='';rememberOrder(this.orderNo)
  let message=''
  try{await sendPending(journalFor(this.order.workorderId));this.pending=null;this.selected='';uni.showToast({title:'操作已确认',icon:'success'})}
  catch(e){
   this.pending=journalFor(this.order.workorderId).read()
   if(e.code===460 && this.pending){
    this.challenge=simpleCheck(e.data,this.order,this.pending.body)
    if(!this.challenge||this.challenge.key===this.verifiedKey)this.webCheck()
    return
   }
   message=e.code===409?e.message+'。已刷新状态，请核对后重新选择。':e.message
   this.selected=''
  }
  finally{this.sending=false}
  if(!this.pending)await this.load()
  this.error=message
 },
 matchesCheck(pending){
  return !!this.challenge && !!pending && pending.body.operationId===this.challenge.sourceOperationId &&
   pending.body.expectedVersion===this.order.version && this.challenge.orderId===String(this.order.workorderId) &&
   this.challenge.stageId===String(this.order.currentStageId)
 },
 async passCheck(){
  if(!this.challenge||this.loading||this.sending||!this.pending)return
  if(!this.matchesCheck(journalFor(this.order.workorderId).read())){
   this.challenge=null
   await this.load()
   this.error='订单或待确认操作已变化，请按最新状态重新核对。'
   return
  }
  this.sending=true
  this.error=''
  try{
   await submitSimpleCheck(post,this.challenge)
   this.verifiedKey=this.challenge.key
   this.challenge=null
  }catch(e){
   this.error=e.message
   if(!e.uncertain&&e.code!==401)this.webCheck()
   return
  }finally{this.sending=false}
  await this.retry()
 },
 webCheck(){
  const quantity=this.pending?.body.handoffQuantity
  const journal=journalFor(this.order.workorderId)
  if(journal.read()?.body.operationId!==this.pending?.body.operationId){
   this.challenge=null
   this.error='待确认操作已变化，请刷新后重新核对。'
   return
  }
  journal.clear()
  this.pending=this.challenge=null
  this.selected=''
  this.webGuidance='本次尚未完工。请由'+(this.order.currentStage?.workshopNameSnapshot||'本工序')+'人员打开网页版“订单列表”，查找 '+this.order.orderNo+
   '，进入“生产进度”，重新选择本次操作'+(quantity?'并核对 '+quantity+' 件':'')+'，按实物完成质检，按要求补交照片或登记不良。处理后刷新本页。'
 },
 copyProgressPath(){uni.setClipboardData({data:this.progressPath})},
 openLegacy(){uni.redirectTo({url:'/pages/report/index?orderNo='+encodeURIComponent(this.orderNo)})}
 }}
</script>
<style scoped>.box{padding:30rpx;margin-bottom:24rpx;overflow-wrap:anywhere}.title{display:block;font-size:32rpx;font-weight:700}.hint{display:block;color:#697386;margin:16rpx 0;line-height:1.6}.small{display:block;color:#697386;font-size:22rpx;line-height:1.6}.warning{color:#9a5c00;background:#fff7df;padding:24rpx;margin-bottom:20rpx;line-height:1.7}.stage{padding:24rpx 0;border-bottom:1rpx solid #e5e9ef}.actions button{margin-top:20rpx}.picker,.reason{box-sizing:border-box;width:100%;background:#f3f6fa;padding:20rpx;margin:20rpx 0}.box button{margin-top:16rpx}</style>
