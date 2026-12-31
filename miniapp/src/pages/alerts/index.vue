<template>
  <view class="page-shell alerts">
    <view v-if="allowed" class="surface card">
      <view class="line">
        <button :class="scope==='OPEN'?'primary-button':''" @tap="load('OPEN')">当前提醒</button>
        <button :class="scope==='HISTORY'?'primary-button':''" @tap="load('HISTORY')">历史记录</button>
      </view>
      <view class="line">
        <input type="number" maxlength="18" v-model.trim="search" placeholder="输入生产流水号" @confirm="load(scope)"/>
        <button @tap="load(scope)">查找</button>
        <button v-if="search" @tap="clearSearch">清空</button>
      </view>
      <text v-if="time" class="minor">本人站内提醒 · {{total}} 项 · {{time}}</text>
    </view>
    <view v-if="error" class="surface card action-reason">{{error}}</view>
    <view v-if="loading" class="surface card">正在读取本人提醒…</view>
    <view v-else-if="allowed&&!error&&!items.length" class="surface card">当前条件下没有提醒。</view>
    <view v-for="item in items" :key="item.key" class="surface card">
      <text class="title">{{item.heading}} · {{item.state}}</text>
      <text>{{item.kindName}}<text v-if="item.batchNo"> · {{item.batchNo}}</text><text v-if="item.quantity!=null"> · {{item.quantity}} 件</text></text>
      <text v-if="item.reason">{{item.reason}}</text>
      <text v-if="item.wait" class="minor">{{item.wait}}</text>
      <text v-if="item.owner">负责人 {{item.owner}}</text>
      <text v-if="item.levelName" class="minor">已提醒{{item.levelName}}</text>
      <text v-if="item.dueAt">预计完成 {{item.dueAt}}</text>
      <text v-if="item.requestDate" :class="item.riskName?'action-reason':''">交期 {{item.requestDate}} {{item.riskName}}</text>
      <text class="minor"><text v-if="item.startedAt">开始 {{item.startedAt}} </text><text v-if="item.endedAt">结束 {{item.endedAt}}</text></text>
      <button v-if="item.lot" class="primary-button" @tap="showLot(item)">核对批次</button>
    </view>
    <view v-if="pages>1" class="line">
      <button v-if="page>1" @tap="load(scope,page-1)">上一页</button>
      <text>第 {{page}} / {{pages}} 页</text>
      <button v-if="page<pages" @tap="load(scope,page+1)">下一页</button>
    </view>
  </view>
</template>
<script>
import {get} from '../../utils/request'
import {getAccess,getUser,requireLogin} from '../../utils/auth'
import {alertEndpoint,alertQuery,alertKinds,alertLevels,alertRisks,alertStates,formatSeconds,alertLink} from '../../../../web/src/workshop-alerts.js'

export default {
  data(){return {search:'',scope:'OPEN',items:[],time:'',page:1,total:0,pages:0,user:null,requestId:0,allowed:false,loading:false,error:''}},
  onShow(){
    if(!requireLogin())return
    const user=getUser()?.userId
    if(this.user!==user){this.scope='OPEN';this.search='';this.page=1}
    this.user=user
    return this.load(this.scope,this.page)
  },
  onHide(){
    this.requestId++
    this.items=[]
    this.loading=false
    this.time=''
    this.pages=0
  },
  onPullDownRefresh(){this.load(this.scope,this.page).finally(()=>uni.stopPullDownRefresh())},
  methods:{
    clearSearch(){this.search='';return this.load(this.scope)},
    async load(scope,page=1){
      if(this.loading)return
      const id=++this.requestId
      this.items=[]
      this.error=this.time=''
      this.pages=0
      this.allowed=getAccess().canViewAlerts===true && !!this.user && this.user===getUser()?.userId
      if(!this.allowed){this.error='当前账号无生产预警权限，请从本人工作台进入。';return}
      this.loading=true
      try{
        const {data}=await get(alertEndpoint,alertQuery({scope,page,search:this.search,notice:true}))
        if(id!==this.requestId || this.user!==getUser()?.userId || !getAccess().canViewAlerts)return
        this.items=(data.rows||[]).map(row=>{
          const wait=[['生产计时',row.elapsedSeconds],['已暂停',row.pausedSeconds],['异常等待',row.waitSeconds]]
            .filter(([,value])=>value!=null).map(([label,value])=>label+' '+formatSeconds(value)).join(' · ')
          return {...row,wait,heading:(row.serialNo?'#'+row.serialNo+' · ':'')+row.name,kindName:alertKinds[row.kind],
            state:alertStates[row.status],levelName:alertLevels[row.level],riskName:alertRisks[row.risk],
            lot:!!alertLink(row,name=>name==='lots' && getAccess().canUseLots===true)}
        })
        this.scope=scope
        this.page=page
        this.total=data.total
        this.pages=Math.ceil(data.total/data.pageSize)
        this.time=data.serverTime
      }catch(e){
        if(id===this.requestId){this.error=e.message;if(e.code===403)this.allowed=false}
      }finally{
        if(id===this.requestId)this.loading=false
      }
    },
    showLot(item){
      if(!item.lot || !getAccess().canUseLots || !getAccess().canViewAlerts || this.user!==getUser()?.userId)return
      uni.navigateTo({url:'/pages/lots/index?id='+item.workorderId})
    }
  }
}
</script>
<style scoped>
.alerts { color:#173e33; padding-bottom:70rpx }
.card { display:flex; flex-direction:column; gap:14rpx; margin-bottom:20rpx; padding:26rpx; line-height:1.5; font-size:28rpx; word-break:break-all }
.line { display:flex; align-items:center; gap:12rpx }
.line button,.line input { flex:1; min-width:0 }
.line input { flex:2.5; padding:0 14rpx; font-size:28rpx; border:1px solid #c0d6cc; border-radius:10rpx; height:82rpx }
button { margin:0; min-height:82rpx; line-height:82rpx; font-size:28rpx; padding:0 10rpx }
.title { font-size:32rpx; font-weight:600 }
.minor { color:#49685f; font-size:26rpx }
.action-reason { color:#a03320; font-size:26rpx }
</style>
