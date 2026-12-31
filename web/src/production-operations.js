import sha256 from 'js-sha256'
import { operationJournal } from './operations'

export const costTypes={LABOR:'人工',MACHINE:'设备',OUTSOURCE:'外协',SCRAP:'报废',REWORK:'返工',OTHER:'其他'}
export const budgetTypes={MATERIAL:'材料',...costTypes}
export function money(n){
  if(n==null)return '待核对'
  const [whole,decimal='']=String(n).split('.')
  return (whole.startsWith('-')?'-':'')+BigInt(whole.replace(/^-/,'')).toLocaleString('zh-CN')+'.'+decimal.padEnd(2,'0')
}
export function costDraft(order,action,entry) {
  const {scopeVersion,budgetVersion,history}=order.costVariance
  const draft={orderId:order.id,scopeVersion,action,note:''}
  if(action==='costBudget'){
    const latest=history.find(v=>v.version===budgetVersion&&!v.stale)
    const amounts=Object.fromEntries(Object.keys(budgetTypes).map(key=>[key,latest?.amounts[key]??'']))
    return {...draft,budgetVersion,amounts}
  }
  if(action==='voidCost')return {...draft,id:entry.id}
  return {...draft,kind:entry?.kind??'LABOR',units:entry?.units??'',unitPrice:entry?.unitPrice??'',
    ...(entry?{replacesId:entry.id}:{})}
}

export function costIssue(draft,order) {
  const {action,amounts,units,unitPrice,note,scopeVersion,budgetVersion,id,replacesId}=draft
  const report=order.costVariance
  if(draft.orderId!==order.id||scopeVersion!==report.scopeVersion)
    return '工单或核算范围已变，请取消编辑，核对后重新填写。'
  if(action==='costBudget'){
    if(budgetVersion!==report.budgetVersion)return '已有新版预估，请取消编辑，核对最新金额。'
    for(const [key,name] of Object.entries(budgetTypes)){
      if(amounts[key]!==''&&!/^\d{1,16}(\.\d{1,2})?$/.test(amounts[key]))
        return name+'预估须为非负金额，最多 16 位整数、2 位小数，未登记请留空。'
    }
  }else{
    if((id||replacesId)&&!order.costs.some(row=>row.id===(id||replacesId)&&!row.voidAt))
      return '原费用已变更，请取消编辑，核对实际费用台账。'
    if(action==='cost'){
      const decimal=/^\d{1,9}(\.\d{1,4})?$/
      if(!Object.hasOwn(costTypes,draft.kind))return '材料实付请在材料齐套登记，其他费用请选类别。'
      if(!decimal.test(units)||!/[1-9]/.test(units))return '实际用量须大于 0，最多 9 位整数、4 位小数。'
      if(!decimal.test(unitPrice))return '实际单价须为非负数，最多 9 位整数、4 位小数。'
    }
  }
  if(note.trim())return ''
  return action==='costBudget'?'请填写预估或调整依据。':action==='voidCost'?'请填写冲销原因。':
    replacesId?'请填写更正原因、单位及凭证。':'请填写单位及凭证。'
}

// Persist only the request digest and its operation ID. Prices and notes stay in memory.
export function costJournal(storage,userId,orderId) {
  const path='/mes/operations/record'
  const digest=value=>sha256.create().update(JSON.stringify(value)).hex()
  // An opaque, tab-local key survives logout without exposing an account or order number.
  const journal=operationJournal(storage,'costs',digest([String(userId),String(orderId)]))
  const matches=draft=>journal.read()?.body?.digest===digest(draft)
  function reconcile(order) {
    const op=journal.read()?.body?.operationId
    if(!op||order.id!==orderId)return false
    if(!order.costs?.some(c=>c.operationId===op||c.voidOperationId===op)
      &&!order.costVariance?.history?.some(b=>b.operationId===op))return false
    journal.clear()
    return true
  }
  async function send(client,draft) {
    if(draft.orderId!==orderId)throw new Error('工单已变化，请返回原单核对。')
    let request
    try{request=journal.prepare(path,{digest:digest(draft)})}
    catch{throw new Error('无法暂存操作号，尚未提交。请允许浏览器临时存储后重试。')}
    const operationId=request.body?.operationId
    if(!matches(draft)||request.url!==path||!operationId)
      throw new Error('内容与上次请求不一致，请核对本单台账。')
    // The posting component may already be gone. Keep the ID until a detail read proves the entry exists.
    try{
      return await client(path,{method:'POST',body:{...draft,operationId}})
    }catch(e){
      if(!e.uncertain&&e.code>=400&&e.code<500&&e.code!==401&&journal.read()?.body?.operationId===operationId)
        journal.clear()
      throw e
    }
  }
  return {send,reconcile,matches,clear:journal.clear,read:journal.read}
}

export const factoryDay=()=>new Date(Date.now()+8*3600000).toISOString().slice(0,10)
export function kitLabel(row){
  if(!row?.items)return '待建清单'
  if(row.shortages>0)return '缺料 '+row.shortages+' 项'
  if(row.pending>0)return '替代待审'
  if(row.unknowns>0||row.missingBom>0)return '待核实'
  return '清单已齐'
}
export function dueLabel(row){
  if(row.daysLeft==null)return '交期待核对'
  return row.daysLeft<0?'交期已过 '+(-row.daysLeft)+' 天':row.daysLeft===0?'今日交付':row.dueDate
}
export function subtotal(order) {
  const parts=[order.knownMaterial,order.extraCost].filter(n=>n!=null)
  if(!parts.length)return null
  const cents=parts.reduce((v,n)=>{
    const [whole,decimal='']=String(n).split('.')
    return v+BigInt(whole)*100n+BigInt(decimal.padEnd(2,'0'))
  },0n)
  return String(cents/100n)+'.'+String(cents%100n).padStart(2,'0')
}
export function planningIssue(order,stage,device,minutes,quantity,maintenance=false,person=null){
  if(!device)return '请先选择设备或人员，资源未登记时请管理员核实每日可用分钟数。'
  if(Number(device.capacity)===0)return '所选日期停工，请更换工作日或由管理员核对节假日日历。'
  if(!maintenance){
    if(!order||order.flowStatus!=='ACTIVE'||['FINISHED','HISTORICAL_UNACTIVATED','CANCELED'].includes(order.status))return '仅可为已启用且生产中的工单排产。'
    if(order.state && order.state!=='ACTIVE')return '本单存在待确认版本，请主管先核对生产变更。'
    if(!stage||!['BLOCKED','IN_PROGRESS','WAIT_RECEIVE'].includes(stage.status))return '请选择有效工序。'
    if(!(order.quantity>0))return '请开单员核对订单数量。'
    if(!Number.isSafeInteger(Number(quantity))||quantity<=0)return '请输入计划件数。'
    const booked=stage.scheduledFromToday??stage.planned
    const remaining=stage.scheduledFromToday==null&&stage.remaining===undefined?order.quantity:stage.remaining
    if([booked,remaining,order.quantity].some(v=>v==null||String(v).trim()===''||!Number.isSafeInteger(Number(v))||v<0))
      return '预约件数或待加工数量不完整，请刷新工单后核对本轮计划。'
    const available=Math.max(0,Math.min(Number(remaining),Number(order.quantity))-Number(booked))
    if(Number(quantity)>available)return '超过本轮可排件数。请核对待加工数量和现有预约，最多可再排 '+available+' 件。'
    if(person && (person.kind!=='PERSON' || device.kind!=='MACHINE'))return '协同排产须分别选择设备和在岗人员。'
    if(person && Number(minutes)>person.capacity-person.used)return '人员产能不足，请核对当日已排任务或调整日期。'
  }
  if(!Number.isSafeInteger(Number(minutes))||minutes<=0)return '请填写占用分钟数。'
  return Number(minutes)>device.capacity-device.used?'当日产能不足，请更换设备或日期。':''
}
export function calendarIssue(device,day,lastDay,minutes){
  if(!device)return '请选择设备或人员，再核实当天班次。'
  if(!day||day<factoryDay()||!lastDay||lastDay<day||Date.parse(lastDay)-Date.parse(day)>365*86400000)
    return '请按先后选择今天起的日期，单次最多 366 天。'
  if(minutes===''||!Number.isSafeInteger(Number(minutes))||Number(minutes)<0||Number(minutes)>device.nominal)
    return '请按实际班次填写 0 至 '+device.nominal+' 分钟，节假日停工填 0。'
  if(Number(minutes)<device.used)return '起始日已有排产或维护，请先撤销受影响的预约。'
  return ''
}
export function onTimeLabel(group,batches){
  if(group.onTimeRate!=null)return group.onTimeRate+'%'
  return batches?.length&&batches.length===Number(group.batches)&&batches.every(b=>b.notYetDue===true)
    ?'尚未到期':'待核'
}
export function batchDraft(batch,action){
  if(action==='returnPlan')return {expectedAt:batch.expectedAt?.slice(0,16).replace(' ','T')||'',note:''}
  const valid=batch.reviewStale?{}:batch
  return {reviewBase:batch.reviewBase,reviewBasis:batch.reviewBasis,supplierQty:valid.reviewedSupplier??'',
    transportQty:valid.reviewedTransport??'',internalQty:valid.reviewedInternal??'',note:''}
}
export function reviewIssue(batch){
  if(typeof batch?.reviewBasis!=='string'||!/^[0-9a-f]{64}$/.test(batch.reviewBasis))
    return '缺少有效的责任复核依据，请刷新工单后再复核。'
  if(!Number.isSafeInteger(Number(batch.reviewBase))||batch.reviewBase<=0)
    return '待复核件数无效，请刷新工单并核对签收及质检记录。'
  return ''
}
export function batchIssue(batch,action,form){
  if(action==='returnPlan'){
    if(!(batch?.pending>0))return '该批无可确认的待回数量，请核对签收记录。'
    if(!form.expectedAt||form.expectedAt<=new Date(Date.now()+8*3600000).toISOString().slice(0,16))
      return '请填写晚于现在的预计回厂时间，按北京时间记录。'
  }else if(action==='reviewBatch'){
    const issue=reviewIssue(batch)
    if(issue)return issue
    if(form.reviewBasis!==batch.reviewBasis||form.reviewBase!==batch.reviewBase)
      return '责任复核依据已变化，请刷新工单并重新核对分配件数。'
    const amounts=[form.supplierQty,form.transportQty,form.internalQty]
    if(amounts.some(v=>v==null||String(v).trim()===''||!Number.isSafeInteger(Number(v))||Number(v)<0))return '请核实各方件数，没有的填 0。'
    if(amounts.reduce((n,v)=>n+Number(v),0)>batch.reviewBase)return '责任合计超过原始未判责件数，请核实实物与签收凭据。'
  }else return '请选择预计回厂或责任复核。'
  return form.note?.trim()?'':'请主管填写核对依据，提交会保留调整记录。'
}
