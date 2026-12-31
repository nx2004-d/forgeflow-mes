<template>
  <view class="page-shell lots">
    <view v-if="loading" class="surface card">正在核对批次…</view>
    <view v-if="error" class="surface card action-reason">{{error}}</view>
    <template v-if="allowed">
      <view v-if="!id" class="surface card">
        <view class="row">
          <input v-model="search" type="number" maxlength="18" placeholder="输入生产流水号" @confirm="load"/>
          <button class="primary-button" @tap="load">查找</button>
          <button v-if="search" @tap="resetSearch">全部待办</button>
        </view>
        <text v-if="!loading && !rows.length" class="hint">{{search?'未找到可查看的工单，请核对流水号与岗位。':'目前没有待办批次。'}}</text>
      </view>
      <view v-for="item in rows" :key="item.workorderId" class="surface card">
        <text class="heading">#{{item.serialNo}} · {{item.designNo}}</text>
        <text>{{item.phase==='SAMPLE'?'样品':'大货'}} · {{item.material}} · 本阶段 {{item.required}} 件</text>
        <text v-if="item.requestDate">交期 {{item.requestDate}}</text>
        <button class="primary-button" @tap="detail(item.workorderId)">{{item.flowStatus==='CLOSED'?'已关单 · 查看批次':'核对批次'}}</button>
      </view>
      <view v-if="pending && order" class="surface card">
        <text class="action-reason">上次办理结果待确认，{{closedNotice?'已关单，仅查询历史回执。':'先查回执，查不到时重试原内容。'}}</text>
        <button :disabled="busy" @tap="submit(true)">{{closedNotice?'查询历史回执':'核对原操作'}}</button>
      </view>
      <view v-if="receipt" class="surface card success">
        <text>#{{receipt.serialNo}} · {{receiptText}}</text>
        <text v-if="receipt.receivedSets">实收模具 {{receipt.receivedSets}} 套</text>
        <text>{{receipt.time}} <text v-if="receipt.lotId"> · B{{receipt.lotId}}</text></text>
        <button v-if="receipt.photoId && order" @tap="viewImage(receipt.photoId)">查看本次专检原图</button>
      </view>
      <template v-if="order">
        <view class="surface card">
          <text class="heading">#{{order.serialNo}} · {{order.designNo}}</text>
          <text v-if="closedNotice" class="action-reason">{{closedNotice}}</text>
          <text>第 {{order.revision}} 版 · {{order.material}} · {{order.phase==='SAMPLE'?'样品':'大货'}}</text>
          <text>订购 {{order.quantity}} 件 · 本阶段 {{order.required}} 件</text>
          <view v-if="instructions.length" class="instructions">
            <view v-for="row in instructions" :key="row.label" class="instruction">
              <text class="instruction-name">{{row.label}}</text><text class="instruction-value">{{row.text}}</text>
            </view>
          </view>
          <text v-if="order.totals" class="hint">计划 {{order.totals.planned}} · 产出 {{order.totals.produced}} · 合格 {{order.totals.qualified}} · 损耗 {{order.totals.loss}} · 备用 {{order.totals.spare}}</text>
          <button v-if="order.artworkUrl" @tap="viewImage()">查看核定原图</button>
          <template v-if="!closedNotice">
            <text v-if="order.samplePauseReason" class="action-reason">{{order.samplePauseReason}}</text>
            <text v-if="order.restartReason" class="action-reason">{{order.restartReason}}</text>
            <text v-if="order.makeupReason" class="action-reason">{{order.makeupReason}}</text>
            <text v-if="!cards.length" class="action-reason">{{order.reason || '等待上道交接或由指定岗位核对。'}}</text>
          </template>
        </view>
        <template v-if="!action">
          <view v-for="(card,i) in cards" :key="card.key" class="surface card">
            <text class="heading">{{card.title}}</text>
            <text v-if="card.note">{{card.note}}</text>
            <text v-if="card.row.destination">本次外发至 {{card.row.destination}}</text>
            <text v-if="card.row.supplier">加工方 {{card.row.supplier}}</text>
            <text v-if="card.row.actorName">本厂登记人 {{card.row.actorName}}</text>
            <text v-if="card.row.pauseReason" class="action-reason">暂停原因　{{card.row.pauseReason}}</text>
            <text v-if="card.row.correctionReason" class="action-reason">{{card.row.correctionReason}}</text>
            <text v-if="card.photoHint" class="photo-hint">{{card.photoHint}}</text>
            <text v-if="card.reason" :class="card.main.length?'hint':'action-reason'">{{card.reason}}</text>
            <button v-if="card.row.photoId" @tap="viewImage(card.row.photoId)">本批专检原图</button>
            <view v-if="!pending && !busy" class="row">
              <button v-for="key in card.main" :key="key" class="primary-button" @tap="select(i,key)">{{labels[key]}}</button>
              <button v-if="card.extra.length" @tap="expanded=expanded===i?-1:i">{{expanded===i?'收起':'其他处理'}}</button>
            </view>
            <view v-if="expanded===i && !pending && !busy" class="row">
              <button v-for="key in card.extra" :key="key" @tap="select(i,key)">{{labels[key]}}</button>
            </view>
          </view>
        </template>
        <view v-else class="surface card editor">
          <text class="heading">{{labels[action]}} · {{action==='RESTART' ? order.serialNo : subject.batchNo || subject.name}}</text>
          <view v-if="correctionText" class="correction-review">
            <text class="heading">首站实收更正申请</text>
            <text>{{correctionText}}</text>
            <text v-if="applicationReason" class="application-reason">申请原因　{{applicationReason}}</text>
          </view>
          <text v-if="action==='CORRECT' && target.firstReceipt">首站已收 {{target.receivedQuantity}} 件。请填写更正后的实收总数（{{target.correctionMin}} 至 {{target.correctionMax}} 件），主管批准后仍按原计划补收余量。</text>
          <text v-if="action==='RESTART'" class="action-reason">{{restartText}}</text>
          <text v-if="action==='MAKEUP'">请主管核对损耗和缺件数。补件从所选工序起按原路线逐站品检。</text>
          <text v-if="subject.destination">本次外发至 {{subject.destination}}</text>
          <text v-if="subject.actorName">本厂登记人 {{subject.actorName}}</text>
          <text v-if="draft.approvedLimit!=null">本批剩余批准交出 {{draft.approvedLimit}} 件。</text>
          <label v-if="draft.receivedSets!=null">实收模具套数<input v-model="draft.receivedSets" type="number" maxlength="10"/></label>
          <label v-if="action==='SEND' && target.code==='FORGEFLOW-N025'">合金外发厂家<input v-model="draft.supplier" maxlength="100" placeholder="请输入实际外发厂家"/></label>
          <label v-if="fields.quantity">{{fields.quantity}}
            <text v-if="draft.lockedQuantity"> · 本单核定 {{draft.quantity}} 件</text>
            <input v-else v-model="draft.quantity" type="number" placeholder="请按本次实际清点填写"/>
          </label>
          <button v-if="!draft.lockedQuantity && (action==='CLAIM'||action==='SEND') && order.required>0"
            @tap="draft.quantity=order.required">按本阶段需求填入 {{order.required}} 件</button>
          <label v-if="action==='REPORT'" class="row" @tap="draft.final=!draft.final"><checkbox :checked="draft.final"/>本次生产已结束</label>
          <template v-if="action==='CHECK'">
            <view class="row">
              <label>合格数<input v-model="draft.passed" type="number"/></label>
              <label>不良数<input v-model="draft.rejected" type="number"/></label>
            </view>
            <button @tap="allPassed">整批 {{subject.quantity}} 件合格</button>
            <view v-if="subject.artCheck" class="art">
              <text class="heading">图稿核对 · {{subject.artCheck.designNo || '图号未登记'}}</text>
              <text v-if="subject.artCheck.issue" class="action-reason">{{subject.artCheck.issue}}</text>
              <template v-else>
                <text>{{subject.artCheck.productName}} · {{subject.artCheck.craft}} · 第 {{subject.artCheck.revision}} 版</text>
                <text v-if="artError" class="action-reason">{{artError}}</text>
                <button v-if="artError && !busy" @tap="loadArt">重新读取图稿</button>
                <view v-if="artFile" class="art-image">
                  <image id="check-art" :src="artFile" mode="widthFix" @tap="markArt" @load="draft.artCheck.ready=true" @error="artFailed"/>
                  <text v-for="pin in pins" :key="pin.item" class="art-mark" :style="pin.style">{{pin.item+1}}</text>
                </view>
                <text v-if="marking!==null" class="hint">请在图稿上点选「{{subject.artCheck.items[marking].name}}」的不良位置，再点可调整。</text>
                <button v-if="draft.artCheck.ready" @tap="viewImage()">放大查看原稿</button>
                <view v-for="(item,i) in subject.artCheck.items" :key="i" class="art-item">
                  <text>{{i+1}}　{{item.name}} · {{item.standard}}</text>
                  <view class="row">
                    <button :class="draft.artCheck.verdicts[i].pass===true?'primary-button':''" @tap="artVerdict(i,true)">合格</button>
                    <button :class="draft.artCheck.verdicts[i].pass===false?'art-fail':''" @tap="artVerdict(i,false)">{{draft.artCheck.verdicts[i].x!=null?'不良 · 调整标记':'不良 · 标记'}}</button>
                  </view>
                  <input v-if="draft.artCheck.verdicts[i].pass===false" v-model="draft.artCheck.verdicts[i].note" maxlength="120" placeholder="标注说明（选填）"/>
                </view>
              </template>
            </view>
            <template v-if="subject.artCheck || subject.code!=='FORGEFLOW-N020' || order.phase==='SAMPLE'">
              <text v-if="photoRequired" class="hint">请上传本批专检照片。</text>
              <button v-if="draft.photoId" @tap="viewImage(draft.photoId)">查看专检照片原图</button>
              <view v-if="!busy && !photoPending" class="row">
                <button @tap="choosePhoto('camera')">拍照</button>
                <button @tap="choosePhoto('album')">从相册选择</button>
              </view>
              <image v-if="file" :src="file" mode="aspectFit" class="preview" @tap="previewFile"/>
              <view v-if="file && !busy" class="row">
                <button v-if="canCrop && !photoPending" @tap="crop">裁剪</button>
                <button class="primary-button" @tap="upload">{{photoPending?'重试原照片上传':'上传专检照片'}}</button>
                <button @tap="resetFile">取消选择</button>
              </view>
            </template>
          </template>
          <template v-if="fields.disposition">
            <picker :range="stages" range-key="name" @change="pick('responsibleStageId',stages,$event)">责任工序　{{selectedTitles.responsibleStageId || '请选择'}}</picker>
            <picker :range="stages" range-key="name" @change="pick('handlingStageId',stages,$event)">处理工序　{{selectedTitles.handlingStageId || '请选择'}}</picker>
            <picker :range="modes" range-key="name" @change="pick('mode',modes,$event)">处理方式　{{modeNames[draft.mode] || '请选择'}}</picker>
            <text v-if="colorRepair">上色修复后，返回上色品检复检。</text>
          </template>
          <picker v-if="fields.target && stages.length" :range="stages" range-key="name" @change="pick('targetStageId',stages,$event)">目标工序　{{selectedTitles.targetStageId || '请选择'}}</picker>
          <picker v-if="action==='ASSIGN'" :range="owners" range-key="name" @change="pick('ownerId',owners,$event)">本单上色人员　{{selectedTitles.ownerId || '请选择'}}</picker>
          <checkbox-group v-if="action==='MERGE'" @change="draft.lotIds=$event.detail.value">
            <label v-for="row in mergeOptions" :key="row.lotId" class="row">
              <checkbox :value="row.key"/>{{row.batchNo}} · {{row.quantity}} 件
            </label>
          </checkbox-group>
          <label v-if="fields.reason || action==='CHECK'">{{correctionText?'主管本次办理说明':'办理说明'}}<textarea v-model="draft.reason" maxlength="500" :placeholder="correctionText?'请填写本次审批理由':'说明办理原因或本批不良情况'"/></label>
          <text v-if="problem" class="action-reason">{{problem}}</text>
          <view class="row">
            <button :disabled="busy" @tap="closeForm">返回</button>
            <button class="primary-button" :disabled="!!problem" @tap="submit(false)">确认{{labels[action]}}</button>
          </view>
        </view>
      </template>
    </template>
  </view>
</template>
<script>
import { get,post } from '../../utils/request'
import { getAccess,getUser,requireLogin } from '../../utils/auth'
import { uuid } from '../../utils/flow-core'
import { lotJournal,lotUrl } from '../../utils/lot-journal'
import { loadLotImage,readLotImage,uploadLotImage } from '../../utils/lot-media'
import { artPoint } from '../../../../web/src/quality-artwork.js'
import { actionBody,actionChoices,actionLabels,actionProblem,correctionReceiptText,correctionReviewText,dispositionCode,dispositionModes,formFields,initialLotForm,
  issueNames,lotClosedNotice,lotInstructions,lotPhotoHint,lotReason,lotStates,mergeCandidates,modeNames,needsInspectionPhoto,restartSummary,targetStages } from '../../../../web/src/lot-actions.js'

// uni-app H5 rewrites direct API calls. Passing the uni object itself can lose the storage methods.
const lotStorage={
  getStorageSync:key=>uni.getStorageSync(key),
  setStorageSync:(key,value)=>uni.setStorageSync(key,value),
  removeStorageSync:key=>uni.removeStorageSync(key)
}

export default {
  data(){return {
    id:'',allowed:false,userId:null,search:'',order:null,rows:[],busy:false,loading:false,error:'',receipt:null,pending:null,
    labels:actionLabels,modeNames,expanded:-1,action:'',target:null,draft:{},selectedTitles:{},
    artFile:'',artError:'',marking:null,artRequest:0,
    file:'',photoPending:null,canCrop:typeof uni.cropImage==='function'
  }},
  computed:{
    closedNotice(){return lotClosedNotice(this.order)},
    instructions(){return lotInstructions(this.order)},
    cards(){
      if (!this.order)return []
      const cards=[]
      const add=(row,key,title,note)=>{
        const actions=actionChoices(row,this.order)
        const usual=actions.filter(a=>!['WITHDRAW','PAUSE','PROVISIONAL','MERGE','PARTIAL','RESTART','CORRECT'].includes(a))
        cards.push({row,key,title,note,reason:lotReason(row,this.order),photoHint:lotPhotoHint(this.order,row),
          main:usual.length?usual:actions,extra:usual.length?actions.filter(a=>!usual.includes(a)):[]})
      }
      if (actionChoices(this.order).length) add(this.order,'start',this.order.name || '开始生产','')
      for(const issue of this.order.issues || []) add(issue,'issue'+issue.issueId,
        (issue.kind==='CORRECT' && issue.firstReceipt ? '首站实收更正申请 · 申请实收 ' : (issueNames[issue.kind]||'待处理事项')+' · ')+issue.quantity+' 件','B'+issue.lotId)
      for(const row of this.order.lots || [])if(row.canRead!==false) add(row,'lot'+row.lotId,
        row.batchNo+' · '+row.name+' · '+row.quantity+' 件',(row.pausedAt?'已暂停':lotStates[row.state]||'待核对')+
        ' · 第 '+row.attemptNo+' 轮'+(row.ownerName?' · '+row.ownerName:'')+(row.parentId?' · 来源 B'+row.parentId:''))
      return cards
    },
    subject(){return this.order?.lots?.find(row=>row.lotId===this.target?.lotId) || this.target || {}},
    correctionText(){return this.target?.firstReceipt ? correctionReviewText(this.target,this.action) : ''},
    applicationReason(){return this.correctionText ? String(this.target.reason || '').trim() : ''},
    receiptText(){
      if (!this.receipt) return ''
      return correctionReceiptText(this.receipt) || this.labels[this.receipt.action]+'已记录 · '+this.receipt.quantity+' 件'
    },
    fields(){return formFields(this.action)},
    problem(){
      if(this.busy)return '正在提交，请稍候。'
      if(this.file)return '请先上传本次照片或取消选择。'
      return this.action?actionProblem(this.order,this.target,this.action,this.draft):''
    },
    restartText(){return restartSummary(this.order)},
    stages(){return targetStages(this.order,this.action)},
    modes(){return dispositionModes(this.subject,this.action,this.stages,this.draft.responsibleStageId).map(key=>({key,name:modeNames[key]}))},
    colorRepair(){return this.draft.mode==='REPAIR' && dispositionCode(this.subject,this.stages,this.draft.responsibleStageId)==='FORGEFLOW-N011'},
    owners(){return this.order?.colorUsers||[]},
    photoRequired(){return this.order && needsInspectionPhoto(this.order,this.subject,this.draft)},
    pins(){
      return (this.draft.artCheck?.verdicts||[]).filter(a=>a.x!=null && a.y!=null).map(a=>({
        item:a.item,style:'left:'+(a.x/100)+'%;top:'+(a.y/100)+'%'
      }))
    },
    mergeOptions(){
      return this.action==='MERGE'?mergeCandidates(this.order,this.target).map(row=>({...row,key:String(row.lotId)})):[]
    },
    mediaKey(){
      return this.order && this.target ? ['forgeflow-mini-lot-photo',this.userId,this.id,this.order.version,this.order.revision,
        this.target.stageId,this.target.attemptNo,this.target.lotId].join(':') : ''
    }
  },
  onLoad(options){this.id=options.id||'';this.search=options.search||''},
  onShow(){
    if(!requireLogin())return
    this.allowed=getAccess().canUseLots===true
    const userId=getUser()?.userId
    if(!this.allowed || (this.userId && this.userId!==userId)){
      this.order=this.receipt=this.pending=null
      this.rows=[]
      this.closeForm()
      this.error='请使用本人的批次作业权限，从工作台进入。'
      this.allowed=false
      return
    }
    this.userId=userId
    if(!this.action && !this.busy)this.load()
  },
  onPullDownRefresh(){this.load().finally(()=>uni.stopPullDownRefresh())},
  methods:{
    async load(){
      if(!this.allowed || this.loading || this.busy || this.action)return
      this.loading=true
      this.error=''
      this.expanded=-1
      try{
        if(this.id){
          this.pending=lotJournal(lotStorage,this.userId,this.id).read()
          const {data}=await get(lotUrl(this.id))
          if(String(data?.workorderId)!==this.id)throw new Error('工单编号不一致，请重新核对。')
          this.order=data
        }else{
          this.rows=[]
          if(this.search && !/^\d{1,18}$/.test(this.search))throw new Error('请填写生产流水号。')
          this.rows=(await get('/mes/routes/lots',{search:this.search})).data||[]
        }
      }catch(e){
        this.order=null
        if(e.code===401 || e.code===403)this.receipt=null
        this.error=e.message
      }
      finally{this.loading=false}
    },
    resetSearch(){this.search='';this.load()},
    rememberInterrupted(e){
      if(e.code===401 && this.id)uni.setStorageSync('forgeflow-mini-lot-return:'+this.userId+':order',this.id)
    },
    detail(id){uni.navigateTo({url:'/pages/lots/index?id='+id})},
    select(index,action){
      if(this.busy || this.pending || this.action)return
      this.error=''
      this.target=this.cards[index].row
      this.draft=initialLotForm(this.order,this.target,action)
      this.action=action
      if(action==='CHECK'){
        if(this.subject.artCheck && !this.subject.artCheck.issue)this.loadArt()
        const saved=uni.getStorageSync(this.mediaKey)
        if(saved?.photoId)this.draft.photoId=saved.photoId
        else if(saved?.file){this.file=saved.file;this.photoPending=saved}
      }
      uni.pageScrollTo({scrollTop:0,duration:0})
    },
    pick(key,options,event){
      const option=options[event.detail.value]
      this.draft[key]=option.stageId || option.userId || option.key
      this.selectedTitles[key]=option.name
      if(key==='responsibleStageId'){
        this.selectedTitles.handlingStageId=option.name
        this.draft.handlingStageId=option.stageId
        if(!this.modes.some(mode=>mode.key===this.draft.mode))this.draft.mode=''
      }
    },
    allPassed(){Object.assign(this.draft,{quantity:this.subject.quantity,passed:this.subject.quantity,rejected:0})},
    closeForm(){
      this.artRequest++
      this.artFile=this.artError=''
      this.marking=null
      this.action='';this.target=null;this.draft={};this.selectedTitles={};this.file='';this.photoPending=null
    },
    async loadArt(){
      const request=++this.artRequest
      this.artFile=this.artError=''
      this.draft.artCheck.ready=false
      try{
        const source=await loadLotImage(this.order)
        if(request===this.artRequest)this.artFile=source
      }catch(e){if(request===this.artRequest)this.artError=e.message}
    },
    artFailed(){
      if(!this.draft.artCheck)return
      this.draft.artCheck.ready=false
      this.artError='图稿无法显示，请重试或联系主管核对原件。'
    },
    artVerdict(item,pass){
      if(this.busy)return
      const answers=this.draft.artCheck.verdicts
      if(pass || answers[item].pass!==false)answers[item]={item,pass}
      this.marking=pass?null:item
      if(!pass)uni.pageScrollTo({selector:'#check-art',duration:150})
    },
    markArt(e){
      const item=this.marking, draft=this.draft.artCheck
      if(this.busy || item==null || !draft?.ready)return
      const touch=e.changedTouches?.[0]
      const query=uni.createSelectorQuery().in(this)
      query.select('#check-art').boundingClientRect()
      query.selectViewport().scrollOffset()
      query.exec(([box,scroll])=>{
        if(this.marking!==item || this.draft.artCheck!==draft || this.busy)return
        const point=artPoint(box,touch?.clientX??(e.detail.x-scroll.scrollLeft),touch?.clientY??(e.detail.y-scroll.scrollTop))
        if(point)Object.assign(draft.verdicts[item],point)
      })
    },
    async submit(retry){
      if(this.loading || this.busy || !this.id || !this.order || (!retry && (this.closedNotice || this.problem)))return
      const journal=lotJournal(lotStorage,this.userId,this.id)
      let message=''
      this.busy=true
      this.error=''
      this.receipt=null
      try{
        const body=retry?null:{...actionBody(this.order,this.target,this.action,this.draft),operationId:uuid()}
        this.receipt=await journal.send({get,post,receiptOnly:!!this.closedNotice},body)
        if(this.mediaKey)uni.removeStorageSync(this.mediaKey)
      }catch(e){this.rememberInterrupted(e);message=e.message}
      finally{
        this.pending=journal.read()
        this.closeForm()
        this.busy=false
        if(!this.pending && this.allowed && getUser()?.userId===this.userId)await this.load()
        if(message)this.error=message
        uni.pageScrollTo({scrollTop:0,duration:0})
      }
    },
    async viewImage(photoId){
      try{await readLotImage(this.order,photoId)}catch(e){this.error=e.message}
    },
    choosePhoto(source){
      uni.chooseImage({count:1,sourceType:[source],sizeType:['original'],success:result=>{
        this.resetFile()
        this.file=result.tempFilePaths[0]
      }})
    },
    previewFile(){uni.previewImage({urls:[this.file]})},
    crop(){if(this.canCrop)uni.cropImage({src:this.file,success:res=>{this.file=res.tempFilePath}})},
    resetFile(){this.file='';this.photoPending=null;this.draft.photoId=null;uni.removeStorageSync(this.mediaKey)},
    async upload(){
      if(this.busy || !this.file)return
      this.busy=true
      this.error=''
      try{
        if(!this.photoPending)this.photoPending={operationId:uuid(),file:this.file}
        uni.setStorageSync(this.mediaKey,this.photoPending)
        this.draft.photoId=await uploadLotImage(this.order,this.target,this.file,this.photoPending.operationId)
        uni.setStorageSync(this.mediaKey,{photoId:this.draft.photoId})
        this.file=''
        this.photoPending=null
      }catch(e){this.rememberInterrupted(e);this.error=e.message}
      finally{this.busy=false}
    }
  }
}
</script>
<style scoped>
.lots { color:#193d34; padding-bottom:80rpx; font-size:28rpx }
.card { display:flex; flex-direction:column; gap:18rpx; padding:26rpx; margin-bottom:18rpx; overflow-wrap:anywhere }
.heading { font-weight:700; font-size:32rpx }
.correction-review { display:flex; flex-direction:column; gap:12rpx; padding:20rpx; border-radius:12rpx; background:#fff5df; color:#734310; line-height:1.6; white-space:pre-wrap; word-break:break-all }
.application-reason { color:#493a27 }
.hint { color:#546f65; font-size:26rpx }
.instructions { background:#f2f7f5; padding:14rpx; border-radius:10rpx; font-size:26rpx }
.instruction { display:flex; padding:5rpx 0; gap:14rpx }
.instruction-name { color:#52685f; width:7em }
.instruction-value { flex:1; min-width:0; word-break:break-all; white-space:pre-wrap }
.art,.art-item { display:flex; flex-direction:column; gap:14rpx; padding:16rpx 0; border-top:1px solid #d3e2dc }
.art-image { position:relative; margin:20rpx }
.art-image image { display:block; width:100% }
.art-mark { position:absolute; transform:translate(-50%,-50%); background:#a33123; color:white; width:40rpx; height:40rpx; border-radius:50%; border:3rpx solid white; font-size:24rpx; line-height:40rpx; text-align:center; pointer-events:none }
.art-fail { color:white; background:#a33123 }
.photo-hint { color:#8d4516; font-size:26rpx }
.row { display:flex; align-items:center; gap:12rpx; flex-wrap:wrap }
.row button,.row input,.row label { flex:1; min-width:0; margin:0 }
button { margin:0; min-height:82rpx; padding:0 14rpx; font-size:28rpx; line-height:82rpx }
input,picker,textarea { border:1px solid #bfd3ca; border-radius:12rpx; background:#fff; min-height:84rpx; box-sizing:border-box; padding:10rpx 14rpx }
picker { line-height:58rpx }
textarea { width:100%; height:145rpx }
.editor input,.editor textarea { margin-top:8rpx; width:100% }
.preview { width:100%; height:285rpx }
.action-reason { color:#ae3928; font-size:26rpx }
.success { background:#e9f6ee }
</style>
