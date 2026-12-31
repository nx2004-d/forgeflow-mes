<template><view class="page-shell">
 <view class="surface box"><text class="title">我的部门任务</text><text class="hint">显示分配给本人生产部门的待接收和生产中订单，不代表全厂订单。</text><button @tap="scan">扫码识别订单</button><text v-if="error" class="hint">{{error}}</text><button v-if="error" @tap="refresh">重新加载</button></view>
 <view v-for="order in rows" :key="order.workorderId" class="surface box" @tap="open(order.orderNo)"><text class="title">{{order.orderNo}}</text><text class="hint">{{label(order.flowStatus)}} · {{order.currentStage?.workshopNameSnapshot}} · {{label(order.currentStage?.stageStatus)}}</text><text>查看订单与允许操作 →</text></view>
 <view v-if="loading && rows.length<total" class="action-reason">正在加载部门任务，请等列表更新后再加载更多。</view>
 <view v-else class="hint">{{loading?'正在加载':rows.length?'已显示 '+rows.length+' / '+total+' 条':'暂无部门任务'}}</view>
 <button v-if="rows.length<total" :disabled="loading" @tap="more">加载更多</button>
</view></template>
<script>
import {requireLogin} from '../../utils/auth'
import {get} from '../../utils/request'
import {openOrder,label} from '../../utils/flow'
export default{data(){return{rows:[],page:1,total:0,loading:false,error:''}},onShow(){if(requireLogin())this.refresh()},onPullDownRefresh(){this.refresh().finally(()=>uni.stopPullDownRefresh())},onReachBottom(){this.more()},methods:{
 label,open:openOrder,scan(){uni.navigateTo({url:'/pages/scan/index'})},
 async refresh(){if(this.loading)return;this.page=1;this.rows=[];this.total=0;await this.load()},
 async more(){if(this.loading||this.rows.length>=this.total)return;this.page++;await this.load()},
 async load(){this.loading=true;this.error='';try{const r=await get('/badge/flow/my/queue',{pageNum:this.page,pageSize:20});this.rows=this.page===1?r.data.rows:[...this.rows,...r.data.rows];this.total=r.data.total}catch(e){this.error=e.message;if(this.page>1)this.page--}finally{this.loading=false}}
}}
</script>
<style scoped>.box{padding:30rpx;margin-bottom:24rpx}.title{font-size:32rpx;font-weight:700;display:block}.hint{display:block;color:#697386;margin:20rpx 0;line-height:1.6}</style>
