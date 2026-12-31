import { actionLabels } from './lot-actions'
import { countText } from './workshop'
import { eventNames } from './flow-event-names'
import { label } from './api'
import { formatMinute } from './format-minute'

const decisions={ASSIGN:'转为返工',PREPARE:'保存质检',RESUME:'提交原表',CANCEL:'撤销待提交记录',HANDOFF:'授权接手',SCRAP:'确认外部报废',REPAIR:'完成返工'}
const original={SCRAP:'报废申请',HOLD:'待主管确认',REWORK:'返工'}
const types={DELIVERY:'正常交接',EXCEPTION:'异常实收',FIRST:'首道补报'}
const status={PENDING:'待审批',APPROVED:'已批准',REJECTED:'已驳回',REVOKED:'已撤销'}
const afterInspection=new Set(['ROUTE_REQUEST','ROUTE_APPROVE','ROUTE_REJECT','ROUTE_REVOKE_RETURN','ROUTE_RETURN',
  'ROUTE_PASS','PACKAGING_BATCH_APPROVED','PACKAGING_BATCH_REJECTED','STAGE_COMPLETED','ALL_STAGES_COMPLETED','ORDER_SHIPPED','ORDER_CLOSED','COMPLAINT_CREATED','COMPLAINT_JUDGED','COMPLAINT_RESOLVED'])
export function pieces(n){return n==null?'件数待核对':countText(n)+' 件'}
const join=(...values)=>values.filter(Boolean).join(' · ')
function checkState(c){
  if(c.origin==='CANCELED')return '已撤销'
  if(c.origin==='PENDING')return '待提交原表'
  if(c.lotStatus)return c.lotStatus
  if(c.status==='PASS')return '合格'
  if(c.status==='REPAIRED')return '待复检'
  if(c.status==='CLOSED')return '已关闭'
  return original[c.disposition] || '待核实'
}
export function traceModel(data){
  const stages=data.stages.map(stage=>({...stage,entries:[]}))
  const common={name:'订单记录',entries:[]}
  const map=new Map(stages.map(s=>[String(s.stageId),s]))
  function add(row,title,summary,photo=null){
    const target=map.get(String(row.stageId)) || common
    const entry={title,summary,photo,at:row.atTime,actor:row.actor,attempt:row.attemptNo}
    if(row.type==='ROUTE_REQUEST'){
      entry.routeRequest=true
      if(Array.isArray(row.reviewerNames))entry.reviewerNames=row.reviewerNames
    }
    target.entries.push(entry)
  }
  // DATETIME may have only second precision. Stable sorting keeps the actions of each check
  // after that check and before the next round, and puts completion after the batch details.
  const finalEvents=[]
  for(const e of data.events||[]){
    if(afterInspection.has(e.type))finalEvents.push(e)
    else if(e.type?.startsWith('LOT_')) add(e,actionLabels[e.type.slice(4)] || '批次操作',
      join(e.phase==='SAMPLE'?'样品第 '+e.sampleRound+' 轮':e.phase==='BULK'?'大货':'',e.remark))
    else add(e,eventNames[e.type]||label(e.type),e.remark)
  }
  const actions=new Map()
  for(const d of data.decisions||[]){
    const key=String(d.checkId)
    if(!actions.has(key))actions.set(key,[])
    actions.get(key).push(d)
  }
  function recordDecisions(group){
    for(const d of group)add(d,decisions[d.type]||d.type,
      join(original[d.originalDisposition],d.quantity!=null&&pieces(d.quantity),d.assignee&&'接手 '+d.assignee,
        d.approvedBy&&'批准 '+d.approvedBy,d.externalNo&&'外部单号 '+d.externalNo,d.remark))
  }
  for(const c of data.checks||[]){
    const recheck=c.roundNo>1||c.replateRecheck
    const stage=map.get(String(c.stageId))
    const history=stage?.attemptNo!==c.attemptNo
    if(!history&&stage?.code==='FORGEFLOW-N009'&&stage.status==='BLOCKED'&&c.currentAttempt&&c.origin!=='CANCELED'){
      stage.progressNote='已有质检记录，待整单交接'
    }
    add(c,join(recheck?'复检':'初检',history?'历史轮次':checkState(c)),
      join(c.batchKey,'检查 '+pieces(c.quantity),'合格 '+pieces(c.quantity-c.rejected),c.rejected?'不合格 '+pieces(c.rejected):'',
        c.reason,c.targetName&&'责任工序 '+c.targetName,c.handlingName&&'处理工序 '+c.handlingName,c.legacyUnverified&&'旧批次来源待核对'),
      c.hasPhoto?{checkId:c.id}:null)
    const key=String(c.id)
    recordDecisions(actions.get(key)||[])
    actions.delete(key)
  }
  for(const group of actions.values())recordDecisions(group)
  // Shifts are returned in insertion order. A reassignment changes the current recipient, not the first one.
  const originalReceivers=new Map()
  for(const s of data.shifts||[]){
    if(s.handoffId&&!originalReceivers.has(String(s.handoffId))){
      originalReceivers.set(String(s.handoffId),s.fromPerson||'待核对')
    }
    add(s,s.handoffId?'派单转交':'值班交接',join(s.handoffId&&'H-'+s.handoffId,(s.fromPerson||'待核对')+' → '+(s.toPerson||'待核对'),s.remark))
  }
  for(const d of data.dispatches||[])add(d,'电镀送出',join(d.batchKey,pieces(d.quantity)))
  for(const r of data.returns||[])add(r,r.replate?'返镀回厂':'电镀回厂',join(r.batchKey,pieces(r.quantity)))
  for(const h of data.receipts||[]) {
    const ref=h.handoffId&&'H-'+h.handoffId
    const first=originalReceivers.get(String(h.handoffId))
    const receiver=first?'原派给 '+first:h.receiver
    const pending=!h.receivedAt&&(first&&h.receiver?h.receiver+' 待签收':'待签收')
    add(h,'电镀派单',join(ref,h.nextName,receiver,pieces(h.quantity),first&&'已改派',pending))
    if(h.receivedAt)add({...h,atTime:h.receivedAt,actor:h.receiver},'签收电镀批次',join(ref,h.nextName,'实收 '+pieces(h.received)))
  }
  for(const x of data.transfers||[])add(x,join(types[x.kind]||x.kind,status[x.status]||x.status),
    join(x.kind!=='FIRST'&&pieces(x.quantity),x.remark,x.reviewer&&'审核 '+x.reviewer,x.reviewedAt&&formatMinute(x.reviewedAt)))
  for(const c of data.colors||[])add(c,c.voided?'上色派工已撤销':'上色派工',join(c.worker,pieces(c.quantity)))
  for(const task of data.printing||[])add(task,task.printType==='SAMPLE'?'印刷样品':'印刷大货',
    join(task.batchKey,task.worker,label(task.status),task.quantity!=null&&'变动 '+pieces(task.quantity)))
  for(const batch of data.packaging||[])add(batch,batch.releaseKind==='RECHECK'?'包装复检放行':batch.releaseKind==='INITIAL'?'包装初检放行':batch.approved?'包装通过':'包装异常',
    join(batch.batchKey,pieces(batch.quantity)))
  for(const sh of data.shipped||[])add(sh,'实际出货',
    join(pieces(sh.recordedQuantity ?? sh.quantity),sh.spareQuantity!=null && '备用 '+pieces(sh.spareQuantity)))
  for(const p of data.photos||[])add({...p,atTime:p.createdAt,actor:p.operator},'工序照片',p.remark,p)
  for(const e of finalEvents)add(e,eventNames[e.type]||label(e.type),e.remark)
  if(common.entries.length)stages.push(common)
  for(const s of stages)s.entries.sort((a,b)=>String(a.at||'').localeCompare(String(b.at||'')))
  return stages
}
