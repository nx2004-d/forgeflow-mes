import { artBody, artDraft, artIssue } from './quality-artwork.js'

// Shared by the web and mini-program forms. Availability always comes from the current server snapshot.
export async function locateLot(get, value, type) {
  const code = String(value ?? '').trim()
  if (!code || code.length > 128 || /[\s?#&=]/.test(code)) return null
  const serial = type!=='orderNo' && /^\d+$/.test(code)
  if ((type==='serialNo' && !serial) || (serial && code.length > 18)) return null
  try {
    const { data } = await get('/mes/routes/lots', serial ? {search:code} : {orderNo:code})
    if (!Array.isArray(data) || data.length !== 1) return null
    const row = data[0]
    if (!Number.isSafeInteger(Number(row?.workorderId)) || !/^[1-9]\d*$/.test(row.workorderId)) return null
    if (serial && typeof row.serialNo==='number' && !Number.isSafeInteger(row.serialNo)) return null
    if (serial && String(row.serialNo).replace(/^0+/,'') !== code.replace(/^0+/,'')) return null
    if (!serial && row.orderNo && row.orderNo !== code) return null
    return Number(row.workorderId)
  } catch (error) {
    if ([403, 404].includes(error.code)) return null
    throw error
  }
}

export const actionLabels = {
  CLAIM:'领取生产', SEND:'登记外发', REPORT:'登记产出', RECEIVE:'实收清点', CHECK:'提交专检',
  DISPOSE:'处置不良', JUDGE:'主管判定', REPAIR:'登记修复', RELEASE:'交出合格品', PARTIAL:'申请分批',
  APPROVE:'批准', REJECT:'驳回', WITHDRAW:'撤回', SUPPLY:'补收', CORRECT:'申请更正',
  MERGE:'合并合格批', RESTART:'整单退回', MAKEUP:'安排补产', PROVISIONAL:'暂收实物',
  BACKFILL:'补报产出', PAUSE:'暂停本批', RESUME:'恢复本批', ASSIGN:'指定上色人员'
}
export const lotStates = {
  WORKING:'生产中', WAIT_CHECK:'待专检', PASS:'合格', HANDOVER:'待接收', OUTSIDE:'外协在途',
  DEFECT:'不良待处置', DIFFERENCE:'实收差异', PROVISIONAL:'暂收待补报', PAUSED:'已暂停',
  MAKEUP:'待补产', REPAIRING:'修复中', LOSS:'已记损耗', PACKED:'包装终检已放行'
}
export const issueNames = {
  PARTIAL:'分批申请', APPROVED:'已批准分批交出', DISPUTE:'责任争议', DIFFERENCE:'实收差异', CORRECT:'更正申请',
  PROVISIONAL:'暂收待核', SHORTAGE:'生产短缺', DEFECT:'不良处置'
}
export const modeNames = {LOSS:'记损耗', REPAIR:'本厂修复', RETURN:'退回原厂', DISPUTE:'交主管判定'}
const quantityTitles = {
  CLAIM:'计划制件数', SEND:'实际外发数', REPORT:'本次产出数', RECEIVE:'本次实收数', CHECK:'本次实检数',
  REPAIR:'本次修复数', RELEASE:'本次交出数', PARTIAL:'申请分批数', SUPPLY:'本次补收数', CORRECT:'更正后实收数',
  MAKEUP:'补产件数', PROVISIONAL:'暂收件数', BACKFILL:'补报件数'
}
const needsReason = ['DISPOSE','JUDGE','REPAIR','PARTIAL','APPROVE','REJECT','WITHDRAW','CORRECT',
  'RESTART','MAKEUP','PROVISIONAL','BACKFILL','PAUSE','RESUME','ASSIGN']
export function lotClosedNotice(order) {
  return order?.flowStatus==='CLOSED' ? '订单已关单，不能继续生产。仅可查看授权范围内的记录。' : ''
}
export function actionChoices(row,order=row) {
  if (!row || row.canRead===false || !Array.isArray(row.actions) || lotClosedNotice(order)) return []
  return [...new Set(row.actions.filter(key=>Object.prototype.hasOwnProperty.call(actionLabels,key)
    && (row.issueId!=null || (key==='CORRECT' && row.firstReceipt && row.state==='WORKING')
      || !['SUPPLY','CORRECT','APPROVE','REJECT','JUDGE'].includes(key))))]
}
export function needsInspectionPhoto(order,lot,draft) {
  return ['FORGEFLOW-N005','FORGEFLOW-N025','FORGEFLOW-N017'].includes(lot.code) || order.phase==='SAMPLE'
    || ((lot.artCheck || lot.code!=='FORGEFLOW-N020') && Number(draft.rejected)>0)
}
export function lotPhotoHint(order,row) {
  if (!actionChoices(row,order).includes('CHECK')) return ''
  if (needsInspectionPhoto(order,row,{})) return '本次需上传本批专检照片。'
  return row.code==='FORGEFLOW-N020' ? '整单终检后，请包装员在网页「包装品检」上传最终成品照片。' : ''
}
const instructionLabels={
  craft:'主工艺',colorOwner:'上色人员',colorNote:'上色颜色与色号',platingFactory:'指定电镀厂',platingColor:'电镀颜色',
  printOperator:'实际印刷人',printMethod:'印刷工艺',printColorNote:'印刷颜色与色号',accessoryRequirements:'配件要求',
  packagingRequirements:'包装要求',confirmation:'样品确认',notes:'注意事项'
}
export function lotInstructions(order) {
  const info=order?.instructions
  if(!info)return []
  const rows=[]
  for(const [key,label] of Object.entries(instructionLabels)){
    if(typeof info[key]!=='string')continue
    let text=info[key].trim()
    if(key==='confirmation')text=text==='STAGED'?'分阶段确认':text==='FINAL'?'最终统一确认':''
    if(text)rows.push({label,text})
  }
  return rows
}
export function lotReason(row,order) {
  if (lotClosedNotice(order) && row.state!=='PACKED' && !row.issueId) return ''
  if (actionChoices(row).length && row.reason==='请由对应岗位核对本批最新状态与负责人') return ''
  return row.reason
}
export function dispositionCode(lot,steps,responsibleStageId) {
  if (lot?.code!=='FORGEFLOW-N020') return lot?.code
  return steps?.find(row=>row.stageId===responsibleStageId)?.code || lot.code
}
export function dispositionModes(lot,action,steps,responsibleStageId) {
  const code=dispositionCode(lot,steps,responsibleStageId)
  const modes=code==='FORGEFLOW-N009'?['RETURN']
    :code==='FORGEFLOW-N025'?['REPAIR','RETURN']
    :code==='FORGEFLOW-N017'?['LOSS','RETURN']:['LOSS','REPAIR']
  if (action==='DISPOSE') modes.push('DISPUTE')
  return modes
}
export function mergeCandidates(order,lot) {
  return (order.lots || []).filter(row=>row.canRead!==false && row.lotId!==lot.lotId &&
    row.state==='PASS' && row.stageId===lot.stageId && row.attemptNo===lot.attemptNo)
}
export function targetStages(order,action) {
  const steps=order?.steps || []
  if (action!=='RESTART' && action!=='MAKEUP') return steps
  const ids=action==='RESTART' ? order?.restartTargetStageIds : order?.makeupTargetStageIds
  return Array.isArray(ids) ? steps.filter(s=>ids.includes(s.stageId)) : []
}
export function restartSummary(order) {
  const sources=order?.restartSources
  if (!Array.isArray(sources) || !sources.length || !Number.isSafeInteger(order.restartQuantity)) return ''
  const names=new Map((order.steps || []).map(s=>[s.stageId,s.name]))
  if (sources.some(s=>!names.get(s.stageId) || !Number.isSafeInteger(s.quantity) || s.quantity<=0)
    || sources.reduce((sum,s)=>sum+s.quantity,0)!==order.restartQuantity) return ''
  return '整单退回共 '+order.restartQuantity+' 件，涉及'+sources.map(s=>names.get(s.stageId)+' '+s.quantity+' 件').join('、')+'。'
}
// The linked lot is usually the missing balance. The supervisor is deciding on the requested total.
function validCorrection(row) {
  const { quantity, firstReceipt, receivedQuantity, correctionMax }=row
  return Number.isSafeInteger(quantity) && quantity>0 && (!firstReceipt || (
    Number.isSafeInteger(receivedQuantity) && receivedQuantity>=0 && Number.isSafeInteger(correctionMax)
    && correctionMax>=receivedQuantity && correctionMax>=quantity))
}
export function correctionReviewText(target,action) {
  if (target?.kind!=='CORRECT' || !['APPROVE','REJECT'].includes(action)) return ''
  if (!validCorrection(target)) return '实收更正数量待核实，请刷新工单后核对。'
  const { quantity, firstReceipt, receivedQuantity, correctionMax }=target
  if (!firstReceipt) return '申请更正实收总数为 '+quantity+' 件。'
  const remaining=correctionMax-quantity
  return '原计划 '+correctionMax+' 件，原实收 '+receivedQuantity+' 件。申请更正为 '+quantity+' 件，'
    +(remaining?'批准后还需补收 '+remaining+' 件。':'批准后已收齐，无需补收。')
}
export function correctionReceiptText(receipt) {
  if (!['APPROVE','REJECT'].includes(receipt?.action)) return ''
  const rejected=receipt.action==='REJECT'
  if (Number.isSafeInteger(receipt.receivedQuantity) && Number.isSafeInteger(receipt.differenceQuantity))
    return (rejected?'已驳回更正':'已批准更正')+'，实收 '+receipt.receivedQuantity+' 件，待补 '+receipt.differenceQuantity+' 件。'
  // Old rejection receipts only recorded the size of the linked batch.
  return rejected?'已驳回，实物数量未改变。':''
}
export function formFields(action) {
  return {
    quantity:quantityTitles[action],reason:needsReason.includes(action),
    disposition:action==='DISPOSE' || action==='JUDGE',
    target:action==='MAKEUP' || action==='RESTART'
  }
}
export function initialLotForm(order,target,action) {
  const lockedQuantity=['CLAIM','SEND'].includes(action) && (order.phase==='SAMPLE'
    || target.state==='MAKEUP' || (action==='SEND' && target.code!=='FORGEFLOW-N025'))
  const approved=action==='RELEASE' && order.issues?.find(i=>i.kind==='APPROVED' && i.lotId===target.lotId)
  const quantity=action==='CORRECT' && target.firstReceipt ? target.receivedQuantity
    : approved ? Math.min(approved.quantity,target.quantity)
    : lockedQuantity ? (target.lotId ? target.quantity:order.required)
    : ['RECEIVE','REPORT','RELEASE','CHECK'].includes(action) ? target.quantity : ''
  const form={quantity,lockedQuantity,approvedLimit:approved?.quantity,lotIds:[],final:false}
  if (action==='CHECK' && target.artCheck) form.artCheck=artDraft(target.artCheck)
  if (action==='CLAIM' && target.lotId==null && target.code==='FORGEFLOW-N005') form.receivedSets=order.mouldCount ?? 1
  return form
}
function count(value,label,allowZero=false) {
  const num=Number(value)
  if (!/^\d+$/.test(String(value ?? '').trim()) || !Number.isSafeInteger(num) || num<(allowZero?0:1))
    throw new Error('请填写'+label+'，仅可输入'+(allowZero?'非负整数。':'正整数。'))
  return num
}
function choose(value,list,key,label) {
  const selected=(list||[]).find(row=>String(row[key])===String(value))
  if (!selected) throw new Error('请选择'+label+'。')
  return selected[key]
}
export function lotContext(order,target) {
  const closed=lotClosedNotice(order)
  if (closed) throw new Error(closed)
  const row=target.issueId!=null ? order.issues?.find(issue=>issue.issueId===target.issueId)
    : target.lotId!=null ? order.lots?.find(lot=>lot.lotId===target.lotId)
      : order.workorderId===target.workorderId ? order : null
  if (!row || row.canRead===false || row.stageId!==target.stageId || row.attemptNo!==target.attemptNo ||
    row.lotId!==target.lotId || !row.stageId || !row.attemptNo)
    throw new Error('批次、工序或轮次已改变，请重新核对。')
  const body={expectedVersion:order.version,revision:order.revision,stageId:row.stageId,attemptNo:row.attemptNo}
  if (row.lotId!=null) body.lotId=row.lotId
  if (row.issueId!=null) body.issueId=row.issueId
  return {row,body}
}
export function actionBody(order,target,action,draft={}) {
  const {row,body}=lotContext(order,target)
  if (!actionChoices(row).includes(action)) throw new Error('当前批次已不能办理此操作，请刷新。')
  if (['APPROVE','REJECT'].includes(action) && (row.kind==='CORRECT' || target.kind==='CORRECT')) {
    if (['kind','firstReceipt','quantity','receivedQuantity','correctionMax','reason'].some(k=>target[k]!==row[k]))
      throw new Error('更正申请已变化，请重新核对。')
    if (action==='APPROVE' && !validCorrection(row)) throw new Error('实收更正数量待核实，请刷新工单后核对。')
  }
  const fields=formFields(action)
  body.action=action
  if (fields.quantity) {
    const initial=initialLotForm(order,row,action)
    if (initial.receivedSets!=null) {
      body.receivedSets=count(draft.receivedSets,'实收模具套数')
      if (body.receivedSets>2147483647) throw new Error('实收模具套数超出允许范围。')
    }
    body.quantity=count(draft.quantity,fields.quantity)
    if (action==='CORRECT' && row.firstReceipt && (body.quantity<row.correctionMin || body.quantity>row.correctionMax))
      throw new Error('首站更正后实收总数应为 '+row.correctionMin+' 至 '+row.correctionMax+' 件。')
    if (action==='CORRECT' && row.firstReceipt && body.quantity===row.receivedQuantity)
      throw new Error('本次实收总数没有变化，请核对原记录。')
    if (initial.approvedLimit!=null && body.quantity>initial.approvedLimit) throw new Error('超出本批剩余批准量 '+initial.approvedLimit+' 件。')
    if (initial.lockedQuantity && body.quantity!==Number(initial.quantity)) throw new Error('请按本单核定数量办理。')
    if (!['CLAIM','SEND','MAKEUP','CORRECT'].includes(action) && row.quantity!=null && body.quantity>row.quantity)
      throw new Error('本次数量不能超过待处理的 '+row.quantity+' 件。')
  }
  if (action==='SEND' && row.code==='FORGEFLOW-N025') {
    body.supplier=String(draft.supplier||'').trim()
    if (!body.supplier) throw new Error('请填写合金外发厂家。')
  }
  if (action==='REPORT') body.final=draft.final===true
  if (action==='CHECK') {
    body.passed=count(draft.passed,'合格数',true)
    body.rejected=count(draft.rejected,'不良数',true)
    if (body.passed+body.rejected!==body.quantity) throw new Error('合格数和不良数之和必须等于本次实检数。')
    const problem=artIssue(row.artCheck,draft.artCheck,body.rejected)
    if (problem) throw new Error(problem)
    if (row.artCheck) body.artCheck=artBody(draft.artCheck)
    if (draft.photoId) body.photoId=count(draft.photoId,'专检照片编号')
    if (!body.photoId && needsInspectionPhoto(order,row,draft)) throw new Error('请先上传本批专检照片。')
  }
  if (fields.disposition) {
    const lot=order.lots?.find(item=>item.lotId===row.lotId) || row
    if (!dispositionModes(lot,action,order.steps,draft.responsibleStageId).includes(draft.mode)) throw new Error('请选择本批不良处理方式。')
    body.mode=draft.mode
    body.responsibleStageId=choose(draft.responsibleStageId,order.steps,'stageId','责任工序')
    body.handlingStageId=choose(draft.handlingStageId,order.steps,'stageId','处理工序')
  }
  if (fields.target) {
    if (action==='RESTART' && !restartSummary(order)) throw new Error('各工序退回数量待核对，请刷新工单后重试。')
    const stages=targetStages(order,action)
    if (!stages.length) throw new Error((action==='RESTART' ? order.restartReason : order.makeupReason) || '暂无可用目标工序，请主管核对原路线。')
    body.targetStageId=choose(draft.targetStageId,stages,'stageId','目标工序')
  }
  if (action==='ASSIGN') body.ownerId=choose(draft.ownerId,order.colorUsers,'userId','本单上色人员')
  if (action==='MERGE') {
    const options=mergeCandidates(order,row)
    const ids=(draft.lotIds || []).map(id=>choose(id,options,'lotId','同工序本轮合格批'))
    if (!ids.length || new Set(ids).size!==ids.length) throw new Error('请另选同工序本轮合格批，不能重复选择。')
    body.lotIds=[row.lotId,...ids]
  }
  if (fields.reason || body.rejected>0 || (action==='CHECK' && draft.reason?.trim())) {
    body.reason=String(draft.reason||'').trim()
    if (!body.reason) throw new Error(body.rejected?'请说明本次发现的不良。':'请填写办理原因。')
  }
  return body
}
export function actionProblem(order,target,action,draft) {
  try { actionBody(order,target,action,draft); return '' } catch(error) { return error.message }
}
export function receiptMatches(order,request,result) {
  return !!request?.operationId && request.operationId===result?.operationId && result.workorderId===order.workorderId
    && result.action===request.action && result.stageId===request.stageId && Number.isSafeInteger(result.version)
    && (request.receivedSets==null || request.receivedSets===result.receivedSets)
}
