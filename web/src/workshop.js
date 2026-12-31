import { reworkLabel, reworkNext } from './rework-workbench'

export const workerLanes = [
  ['WAIT','待接收'], ['WORK','生产中'], ['SEND','待派单'], ['ISSUE','异常处理']
]
export const supervisorLanes = [
  ['ISSUE','异常中心'], ['LATE','停留超时'], ['DUE','交期已过'], ['SHIFT','交接班'], ['TRACK','订单追溯']
]

const qualityKinds = ['RESUME','REPAIR','RECHECK','SCRAP','DECIDE']
const labels = {
  RECEIPT:'电镀待签收', PRINT:'印刷待派单', PLATING:'合格待派单', COLOR:'上色待分配',
  RESUME:'待完成提交', RECHECK:'返工待复检', REPAIR:'待返工', SCRAP:'报废申请', DECIDE:'待主管确认',
  FIRST:'首道补报审批', EXCEPTION:'异常收货待审批', CORRECTION:'交接更正待确认', ROUTE:'路线申请待审批',
  RETURN_HOLD:'整单退回与质检冲突', PAUSED:'质检因流程暂停',
  REPLATE:'返镀处理中', DEFECT:'电镀异常挂起', SHORTAGE:'电镀回厂逾期', DIFFERENCE:'交接少收', COLOR_REWORK:'上色待返工',
  DUE:'交期已过', LATE:'工序停留超时'
}
export const issueTypes = ['ROUTE','RESUME','REPAIR','RECHECK','SCRAP','DECIDE','RETURN_HOLD','PAUSED','COLOR_REWORK',
  'FIRST','EXCEPTION','CORRECTION','REPLATE','DEFECT','SHORTAGE','DIFFERENCE'].map(kind=>
  [kind,kind==='ROUTE'?'路线申请与整单返工':labels[kind]])
const stages = {
  'FORGEFLOW-N001':'mould-intake','FORGEFLOW-N002':'mould-intake','FORGEFLOW-N005':'stamping-inspection',
  'FORGEFLOW-N008':'plating','FORGEFLOW-N009':'plating','FORGEFLOW-N011':'coloring','FORGEFLOW-N013':'coloring',
  'FORGEFLOW-N014':'coloring','FORGEFLOW-N015':'printing','FORGEFLOW-N016':'printing','FORGEFLOW-N017':'printing',
  'FORGEFLOW-N020':'packaging-qc','FORGEFLOW-N021':'shipping','FORGEFLOW-N025':'production-routes',
  'FORGEFLOW-N026':'production-routes','FORGEFLOW-EXTRA':'production-routes'
}
const next = {
  RESUME:'在质量中心核对待提交的原表。交接班时可请主管指定接手人。',
  RECHECK:'请原检验人或授权接手人复检本次返工件。', REPAIR:'请责任工序完成返工，交回原岗位复检。',
  SCRAP:'请质量主管核对实物和审批单据后处置。', DECIDE:'请质量主管核实异常并确定处置方式。',
  FIRST:'请另一名有审批权限的人员核实开工记录。', EXCEPTION:'请上道工序核实补报数量。', CORRECTION:'请交接双方核实更正内容。',
  RETURN_HOLD:'请审批主管先核实实物。尚未整单退回时，可撤回批准，恢复原工序办理未结质检。',
  PAUSED:'请主管先核对待审批事项。原工序恢复后，到质量中心处理本批次。',
  ROUTE:'请路线主管查看原申请，核实当前工序与未结异常。', SHORTAGE:'请电镀主管与供应商核实剩余到货。', REPLATE:'请在电镀工作台核对剩余件数和返镀进度。',
  DIFFERENCE:'请电镀主管与接收人核对交接差额。核对备注不代表已补齐。', COLOR_REWORK:'请在上色工作台处理返工并重新质检。',
  DEFECT:'请电镀主管核对本次质检和实物，记录处置决定。挂起件不能派单。'
}
export function taskTitle(row,lane) {
  if(row.kind==='ROUTE' && row.reworkStatus) return '整单返工 · '+reworkLabel(row.reworkStatus)
  if(row.kind==='STAGE') return lane==='WAIT'?'待接收':lane==='SHIFT'?'工序值班交接':'生产中'
  return labels[row.kind] || '订单追溯'
}
export function instruction(row) {
  if(row.kind==='ROUTE' && row.reworkStatus) return reworkNext({...row,status:row.reworkStatus,currentStageName:row.stageName})
  return next[row.kind] || ''
}
export function countText(n) {
  return n==null || n==='' || !Number.isFinite(Number(n)) ? '待核对' : Number(n).toLocaleString('zh-CN',{maximumFractionDigits:4})
}
export function elapsed(minutes) {
  if(minutes==null || !Number.isFinite(Number(minutes)))return '时间待核对'
  const n=Math.max(0,Math.floor(Number(minutes)))
  if(n<60)return n+' 分钟'
  if(n<1440)return Math.floor(n/60)+' 小时 '+(n%60)+' 分'
  return Math.floor(n/1440)+' 天 '+Math.floor(n%1440/60)+' 小时'
}
export function rate(quality) {
  if(!quality || Number(quality.unverified)>0)return '待核对'
  if(!Number(quality.inspected))return '—'
  return (100*Number(quality.rejected)/Number(quality.inspected)).toFixed(2)+'%'
}
export function threshold(n) {
  return /^\d+$/.test(String(n)) && Number(n)>=1 && Number(n)<=720 ? Number(n) : null
}
export function destination(row,hasRoute) {
  const serial=String(row.serialNo || ''), search=serial || row.orderNo || ''
  if(row.kind==='ROUTE' && row.reworkStatus && hasRoute('rework')) {
    return {name:'rework',query:{status:row.reworkStatus,search,requestId:String(row.refId)}}
  }
  if(qualityKinds.includes(row.kind)) return hasRoute('quality')?{name:'quality',query:{search,checkId:String(row.refId)}}:null
  if(['RETURN_HOLD','PAUSED','ROUTE'].includes(row.kind))return hasRoute('production-routes')?{name:'production-routes',query:{id:String(row.orderId)}}:null
  if(row.kind==='RECEIPT') {
    const query={receipt:String(row.refId),receiptOrder:String(row.orderId)}
    if(row.handoffLineId)query.receiptLine=String(row.handoffLineId)
    if(hasRoute('production-routes')) return {name:'production-routes',query}
    if(hasRoute('coloring')) return {name:'coloring',query:{...query,serialNo:serial}}
    return null
  }
  if(['EXCEPTION','CORRECTION','FIRST'].includes(row.kind)&&hasRoute('order')) {
    return {name:'order',params:{id:row.orderId},query:{tab:'progress'}}
  }
  const name=stages[row.code]
  if(name && hasRoute(name)) {
    let query={search}
    if(name==='plating') {
      query={batch:search}
      if(row.kind==='PLATING')query={lane:'HANDOFF',inspectionId:String(row.refId)}
      if(row.kind==='REPLATE')query={batch:search,replateOrder:String(row.orderId),returnLines:(row.activeReturnLines||[]).join(',')}
      if(row.kind==='DEFECT')query={lane:'EXCEPTION',inspectionId:String(row.refId),stage:row.code,serialNo:search}
      if(row.kind==='DIFFERENCE')query={lane:'HANDOFF_REVIEW',handoffLineId:String(row.refId),stage:row.code,serialNo:search}
      if(row.kind==='SHORTAGE')query={lane:'SHORTAGE',dispatchLineId:String(row.refId),stage:row.code,serialNo:search}
    }
    if(name==='production-routes'){
      query={id:String(row.orderId)}
      if(serial&&row.kind==='STAGE'&&['FORGEFLOW-N025','FORGEFLOW-N026'].includes(row.code)){
        Object.assign(query,{scope:row.code==='FORGEFLOW-N025'?'alloy':'sample',arrivals:serial})
        if(row.stageId&&row.attemptNo)query.arrivalSteps=row.stageId+'.'+row.attemptNo
      }
    }
    if(name==='mould-intake')query={serial}
    if(name==='coloring')query=row.kind==='COLOR'||row.kind==='COLOR_REWORK'?{job:row.refId,serialNo:serial}:{serialNo:serial}
    if(name==='printing')query={arrivals:serial,stage:row.code,arrivalKind:row.kind==='PRINT'?'PRINTING_DISPATCH':row.code==='FORGEFLOW-N015'?'PRINTING_ASSIGNED':'HANDOFF'}
    return {name,query}
  }
  return hasRoute('order')?{name:'order',params:{id:row.orderId},query:{tab:'progress'}}:null
}
