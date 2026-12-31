// Platform-independent contract and durable idempotency logic, shared by uni-app tests.
export const actionSpecs={
 RECEIVE_START:{label:'接收并开始',path:'receive-start',stage:true},
 COMPLETE:{label:'完成本部门',path:'complete',stage:true},
 REQUEST_REWORK:{label:'申请返工',path:'request-rework',stage:true,reason:true},
 RESOLVE_REWORK:{label:'审批返工',path:'resolve-rework',reason:true,target:true},
 CANCEL:{label:'取消订单',path:'cancel',reason:true}
}
export const labels={PENDING_REVIEW:'生产资料待核',ACTIVE:'生产中',ON_HOLD:'返工待审批',WAIT_CLOSE:'生产完成，待核对发货',SAMPLE_HOLD:'待样品确认或开单员放行',SHIPPED:'已发货，待客户确认',CLOSED:'已关单',CANCELED:'已取消',BLOCKED:'未轮到',WAIT_RECEIVE:'待接收',IN_PROGRESS:'生产中',DONE:'已完成',REWORK_HOLD:'返工暂停',CONFIRMED:'已确认'}
export const label=value=>labels[value]||value||'—'
export const eventNames={ORDER_CREATED:'创建订单',FLOW_STARTED:'流程启动',HANDOFF_READY:'移交待接收',RECEIVED_STARTED:'接收并开始',STAGE_COMPLETED:'部门完工',ALL_STAGES_COMPLETED:'全部部门完成',REWORK_REQUESTED:'申请返工',REWORK_RESET:'进入返工新轮次',REWORK_APPROVED:'返工审批通过',EXECUTION_BIND:'核定图稿',EXECUTION_CHANGE:'变更生产资料',EXECUTION_APPROVE:'批准变更',EXECUTION_REJECT:'驳回变更',EXECUTION_CANCEL:'撤销订单',EXECUTION_ASSIGN:'指定业务员',MOULD_REUSED:'旧模可用',MOULD_REUSE_DECLINED:'旧模转新刻',MOULD_SET_CHECKED:'核对模具',MOULD_COMPLETED:'刻模齐套',SAMPLE_WAIT_CUSTOMER:'样品待客户确认',SAMPLE_CONFIRMED:'客户确认样品',SAMPLE_REJECTED:'退回改样',SAMPLE_STAGE_RELEASED:'继续后续样品',SAMPLE_BULK_RELEASED:'确认样品并放行大货',ORDER_SHIPPED:'登记发货',ORDER_CLOSED:'订单关单',COMPLAINT_CREATED:'登记售后',COMPLAINT_JUDGED:'售后判责',COMPLAINT_RESOLVED:'售后已解决',STAGE_CANCELED:'取消阶段',ORDER_CANCELED:'取消订单',FLOW_RECONFIGURED:'更新生产节点'}
// UUID is an idempotency identifier, never an authentication credential.
export function uuid(){
 let time=Date.now()
 return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g,c=>{
  const r=(time+Math.random()*16)%16|0;time=Math.floor(time/16)
  return(c==='x'?r:(r&3)|8).toString(16)
 })
}
export function printMovement(data,amount){
 if(!data?.printingMovementRequired)return null
 const code=data.order?.currentStage?.workshopCodeSnapshot
 const send=code==='FORGEFLOW-N016'
 const limit=send?data.printingMovementLimit:data.printingMovementRemaining
 const known=Number.isSafeInteger(limit)&&limit>=0
 let error=data.printingBlockReason||''
 const released=!send&&limit===0
 const label=send?'登记实际送出':released?'确认回厂放行':'登记实际回厂'
 const quantity=Number(amount)
 if(!error){
  if(!send&&code!=='FORGEFLOW-N017')error='印刷工序不符，请印刷负责人核对当前工序。'
  else if(send&&limit===0)error='订单件数未填写，请开单员补齐后刷新。'
  else if(!send&&!known)error='缺少本轮送出记录或回厂余量，请印刷负责人在网页版核对交接。'
  else if(!released){
   if(!/^\d+$/.test(String(amount))||!Number.isSafeInteger(quantity)||quantity<1||quantity>2147483647)error='请填写实际清点的大于 0 的整件数。'
   else if(known&&quantity>limit)error='本次多填了 '+(quantity-limit)+' 件，请核对实物。'
   else if(send&&data.partialBatchPrinting&&(!known||quantity!==limit))error=known?'部分返工批次须一次送出全部 '+limit+' 件。':'请印刷负责人核对本批全部件数。'
  }
 }
 return {label,error,quantity:released?null:quantity,required:!released,
  hint:released?'本轮已回齐，核对后即可放行。':(known?(send?'开单':'待回厂')+' '+limit+' 件。':'')+(send?'请填写本次实际送出件数。':'只填写本次新回厂的件数。')}
}
export function prepareAction(order,allowed,action,remark='',targetStageId,movement){
 if(order?.templateVersion==='explicit-v1')throw new Error('新版订单请在专用工作台办理。')
 const spec=actionSpecs[action]
 if(!spec||!allowed.includes(action))throw new Error('当前不允许此操作，请刷新订单')
 if(!order||!Number.isInteger(order.version))throw new Error('订单版本无效，请刷新')
 const body={expectedVersion:order.version}
 if(action==='COMPLETE'&&movement){
  if(movement.error)throw new Error(movement.error)
  if(movement.required)body.handoffQuantity=movement.quantity
 }
 if(spec.reason&&!remark.trim())throw new Error('请填写原因')
 if(remark.trim())body.remark=remark.trim().slice(0,1000)
 if(spec.target){
  const stage=(order.stages||[]).find(s=>String(s.stageId)===String(targetStageId)&&s.seqNo<=order.currentStage?.seqNo)
  if(!stage)throw new Error('请选择当前或更早的返工部门')
  body.targetStageId=stage.stageId
 }
 if(spec.stage&&!order.currentStageId)throw new Error('没有可操作的当前阶段')
 return {url:'/badge/flow/'+(spec.stage?'stages/'+order.currentStageId:'orders/'+order.workorderId)+'/'+spec.path,body}
}
export function operationJournal(storage,user,orderId,makeId=uuid){
 if(!user||!orderId)throw new Error('缺少登录用户或订单')
 const key='forgeflow-mini-flow-operation:'+user+':'+orderId
 const read=()=>{
  const value=storage.getItem(key)
  if(!value)return null
  const pending=JSON.parse(value)
  if(!pending?.url?.startsWith('/badge/flow/')||!pending.body?.operationId)throw new Error('待确认操作记录损坏，请联系管理员核实结果')
  if(pending.url==='/badge/flow/orders/'+orderId+'/close'){storage.removeItem(key);return null}
  return pending
 }
 const clear=()=>storage.removeItem(key)
 let sending=false
 return {read,clear,prepare(url,fields){
  const existing=read();if(existing)return existing
  const pending={url,body:{...fields,operationId:makeId()}}
  storage.setItem(key,JSON.stringify(pending));return pending
 },async send(post){
  if(sending)throw new Error('正在确认操作，请勿重复提交')
  const pending=read();if(!pending)throw new Error('没有待确认操作')
  sending=true
  try{const result=await post(pending.url,pending.body);clear();return result}
  catch(error){if(!error.uncertain&&error.code!==401&&error.code!==460)clear();throw error}
  finally{sending=false}
 }}
}
export function simpleCheck(challenge,order,body){
 if(challenge?.artCheck||!['SELF','PEER'].includes(challenge?.mode)||challenge.photoRequired!==false||challenge.recheck||
    challenge.existingRejected>0||challenge.reportedDefects>0||!challenge.checkKey||
    !/^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(challenge.ticket)||
    !Number.isSafeInteger(challenge.quantity)||challenge.quantity<1||
    String(challenge.orderId)!==String(order.workorderId)||String(challenge.stageId)!==String(order.currentStageId)||
    (body.handoffQuantity!=null&&body.handoffQuantity!==challenge.quantity))return null
 return {ticket:challenge.ticket,operationId:uuid(),quantity:challenge.quantity,sourceOperationId:body.operationId,
  orderId:String(order.workorderId),stageId:String(order.currentStageId),
  mode:challenge.mode==='SELF'?'自检':'互检',key:challenge.checkKey}
}
export async function submitSimpleCheck(post,check){
 const boundary='forgeflow-'+check.operationId
 const fields={ticket:check.ticket,operationId:check.operationId,rejected:0}
 const parts=Object.entries(fields).map(([key,value])=>'--'+boundary+'\r\nContent-Disposition: form-data; name="'+key+'"\r\n\r\n'+value+'\r\n')
 const response=await post('/mes/quality/checks',parts.join('')+'--'+boundary+'--\r\n',
  {header:{'content-type':'multipart/form-data; boundary='+boundary}})
 if(response.data?.passed!==true)throw new Error('质检未确认通过，请在网页版质量中心核对。')
}
export async function resolveOrder(get,orderNo,serial=false){
 let matchedId
 if(serial){
  if(!/^\d{1,18}$/.test(orderNo)||!/[1-9]/.test(orderNo))throw new Error('流水号无效，请重新扫码。')
  const serialNo=orderNo.replace(/^0+/,'')
  const {data}=await get('/mes/orders/resolve',{serialNo})
  if(!data?.orderNo||!data.workorderId||(typeof data.serialNo==='number'&&!Number.isSafeInteger(data.serialNo))||
    String(data.serialNo).replace(/^0+/,'')!==serialNo)
   throw new Error('流水号与返回的订单不符，请核对流水号。')
  orderNo=data.orderNo
  matchedId=data.workorderId
 }
 try{
  const {data}=await get('/badge/flow/resolve',{orderNo})
  if(matchedId && String(data?.order?.workorderId)!==String(matchedId))throw new Error('订单与原流水号不符，请核对。')
  return {kind:'flow',data}
 }catch(error){
  if(error.code!==404)throw error
  const {data}=await get('/badge/mini/order',{orderNo})
  if(!data?.orderNo||data.orderNo!==orderNo)throw new Error('未找到对应订单，请核对编号。')
  return {kind:'legacy',orderNo,data}
 }
}
