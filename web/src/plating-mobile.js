export const base = '/mes/plating'
export const lanes = {
  RECEIVE:['待接收','核对实物'], SEND:['待外发','登记外发'], RETURN:['待回货','登记回货'],
  INSPECTION:['待质检','开始质检'], HANDOFF:['待派单','派单'], REPLATE:['待返镀','送返镀'],
  REPLATE_RETURN:['返镀中','登记回货'], REINSPECTION:['待复检','开始复检'], HOLD:['已暂扣','主管放行']
}
export const inspection = row => ['INSPECTION','REINSPECTION'].includes(row?.lane)
export const returning = row => ['RETURN','REPLATE_RETURN'].includes(row?.lane)
export const artworkPath = row => base + '/mobile/orders/' + row.workorderId + '/artwork'
export const photoPath = row => row.photoUrl || base + '/returns/' + row.returnId + '/photos/' + row.photoId + '/content'
export const validCount = (n, max, min = 1) => /^\d+$/.test(String(n)) && Number.isSafeInteger(+n) && +n >= min && +n <= +max
const positiveId = value => /^[1-9]\d{0,18}$/.test(String(value))

async function standardInspectionDetail(api, lineId, orderId) {
  const {data} = await api(base+'/scan',{query:{stageKey:'BEFORE',lane:'INSPECTION',batch:'R-'+lineId}})
  const match = data.status === 'MATCH' && data.matches?.length === 1 && data.matches[0]
  if (!match || String(match.returnLineId) !== lineId || String(match.workorderId) !== String(orderId)
    || !positiveId(match.dispatchId) || !positiveId(match.returnId)) {
    throw Error('未找到原回货批次，请从质量中心核对原单，或在新版电镀工作台续办。')
  }
  const {data:dispatch} = await api(base+'/dispatches/'+match.dispatchId)
  const receipt = dispatch.returns?.find(item=>String(item.returnId) === String(match.returnId))
  const line = receipt?.lines?.find(item=>String(item.returnLineId) === lineId)
  if (!line || String(line.dispatchLineId) !== String(match.dispatchLineId) || !Array.isArray(line.inspections)) {
    throw Error('外发明细不足以核对原批次，请在新版电镀工作台续办。')
  }
  return {rows:[{...match,...line,lane:line.isReplate ? 'REINSPECTION':'INSPECTION',
    quantity:line.pendingInspectionQuantity,inspectedQuantity:line.inspections.reduce((sum,item)=>sum+Number(item.quantity),0)}]}
}

export async function loadPlatingResume(api, query, mobile = true) {
  if (typeof query.resumeCheck !== 'string' || !positiveId(query.resumeCheck) || typeof query.batch !== 'string' || !query.batch) {
    throw Error('续办链接不完整，请从质量中心重新打开原质检单。')
  }
  const {data:check} = await api('/mes/quality/checks/' + query.resumeCheck + '/resume')
  const lot = /^RETURN-([1-9]\d{0,18})-(0|[1-9]\d*)$/.exec(check?.batchKey)
  if (!lot || String(check.id) !== query.resumeCheck || !positiveId(check.orderId) || String(check.serialNo || check.orderNo) !== query.batch) {
    throw Error('原质检单与工单不匹配，请从质量中心重新打开。')
  }
  const detail = mobile ? (await api(base+'/mobile/orders/'+check.orderId)).data : await standardInspectionDetail(api,lot[1],check.orderId)
  // The quality record is on N009 and the dispatch task on N008. The return line and its inspected offset identify the same lot.
  const rows = detail.rows.filter(row => inspection(row) && String(row.returnLineId) === lot[1]
    && String(row.workorderId) === String(check.orderId) && String(row.serialNo || row.orderNo) === query.batch)
  const row = rows[0]
  const offset = row?.inspectedQuantity ?? (Number(row?.returnedQuantity) - Number(row?.quantity))
  if (rows.length !== 1 || !positiveId(row.returnId) || String(offset) !== lot[2] || !validCount(check.quantity,row.quantity)) {
    throw Error('原回货批次已处理或待检数量有变化，请返回质量中心核对记录。')
  }
  const {source = {}} = check
  const legacy = source.replateQuantity == null && source.defectQuantity == null
  if (!validCount(check.passed,check.quantity,0) || !validCount(check.rejected,check.quantity,0)
    || +check.passed + +check.rejected !== +check.quantity
    || (!legacy && (String(source.replateQuantity) !== String(check.rejected) || String(source.defectQuantity) !== '0'))) {
    throw Error('原表数量不一致或含其他异常，手机仅支持返镀，请联系主管核对原表。')
  }
  return {row,detail,resume:{id:check.id,quantity:+check.quantity,passed:+check.passed,rejected:+check.rejected,
    remark:source.remark || '', legacy, mobile}}
}
export function matchingReceipts(rows, search) {
  const term = search.trim().toLowerCase()
  return rows.filter(row => !term || [row.serialNo, row.orderNo, row.sourceBatch]
    .some(value => String(value ?? '').toLowerCase().includes(term)) || term === 'h-' + row.handoffLineId)
    .sort((a, b) => String(b.handoffAt || '').localeCompare(String(a.handoffAt || '')))
}
export function receiptOperation(row, qty, remark = '') {
  if (!validCount(qty, row.quantity, 0)) throw new Error('请核对实收数量')
  if (row.ownHandoff && row.adminOverride !== true) throw new Error('不能签收本人交出的批次')
  return [base + '/handoffs/' + row.handoffId + '/confirm', {
    lines: [{handoffLineId: row.handoffLineId, receivedQuantity: Number(qty),
      ...(remark.trim() && +qty<row.quantity ? {remark:remark.trim()} : {})}],
    ...(row.adminOverride === true ? {adminOverride: true} : {})
  }]
}
export function handoffIssue(row) {
  if (row.routeIssue) return row.routeIssue
  if (!row.nextStageId || !row.nextStageName) return '下一工序未确定，请电镀主管核对工单路线。'
  if (!row.receivers?.length) return row.nextStageName+'暂无可签收人员，请主管核对岗位和签收权限。'
  return ''
}
export function intakeIssue(row, form) {
  if(!row.sourceBatch || !validCount(row.quantity,2147483647))return '本批来源或数量已变化，请刷新待办后重新核对。'
  if(form.hold)return form.reason?.trim()?'':'请选择或填写实物不符的原因。'
  if(form.mode==='receive')return ''
  if(form.mode==='partial'){
    if(row.provisional>0)return '异常实收只能整批外发。'
    if(row.quantity<=1)return '本批只剩 1 件，请选全部外发。'
    if(!validCount(form.qty,row.quantity-1))return '请输入 1 至 '+(row.quantity-1)+' 的整数，整批请选全部外发。'
  }else if(form.mode!=='all')return '请选择本次操作。'
  if(!row.platingColor?.trim())return '请先核对订单电镀颜色。'
  if(!form.supplier?.trim())return '请先选择或填写电镀厂，再确认外发。'
  if(row.supplierName && form.supplier.trim()!==row.supplierName)return '本单须沿用首次外发的电镀厂。'
  return ''
}
export function buildOperation(row, form) {
  const { stageId, workorderId, stageVersion, attemptNo, stageKey, sourceBatch, dispatchLineId, batchKind, returnLineId, platingColor, supplierName } = row
  const quantity = Number(form.qty)
  const time = new Date()
  time.setMinutes(time.getMinutes() - time.getTimezoneOffset())
  const now = time.toISOString().slice(0,16)
  const post = (path, body) => [base + path,body]
  if (row.lane==='HANDOFF') {
    const issue=handoffIssue(row)
    if (issue) throw new Error(issue)
    if (!validCount(form.qty,row.quantity)) throw new Error('请填 1 到 '+row.quantity+' 之间的整数')
    const receiver=row.receivers.find(person=>person.userId===form.receiverId)
    if (!receiver) throw new Error('请选择下一工序的签收人')
    return post('/returns/'+row.returnId+'/handoffs',{handoffAt:time.toISOString().slice(0,19),
      nextReceiverId:receiver.userId, lines:[{inspectionId:row.inspectionId,quantity}]})
  }
  if (row.lane==='RECEIVE') {
    const issue=intakeIssue(row,form)
    if(issue)throw Error(issue)
    if(!form.hold && form.mode!=='receive'){
      return post('/mobile/intake-dispatch',{stageId,workorderId,stageVersion,attemptNo,sourceBatch,stageKey,
        quantity:Number(row.quantity),sentQuantity:form.mode==='all'?Number(row.quantity):quantity,
        supplierName:form.supplier.trim(),sentAt:now,platingColor,batchKind})
    }
  }
  if (['RECEIVE','HOLD'].includes(row.lane)) {
    return post('/mobile/intake',{stageId,workorderId,stageVersion,attemptNo,sourceBatch,quantity:row.quantity,
      decision:row.lane==='HOLD' ? 'RELEASE' : form.hold ? 'HOLD' : 'ACCEPT',reason:form.reason.trim()})
  }
  if (row.lane==='SEND') return post('/dispatches',{stageKey,supplierName:form.supplier.trim(),sentAt:now,
    lines:[{workorderId,stageId,stageVersion,attemptNo,quantity,sourceBatch,platingColor:form.color.trim(),batchKind}]})
  if (returning(row)) return post('/dispatches/'+row.dispatchId+'/returns',{receivedAt:now,lines:[{
    dispatchLineId,sourceBatch,platingColor,supplierName,quantity,reviewVersion:row.reviewVersion,
    ...(row.lane==='REPLATE_RETURN' ? {replateDispatchId:row.replateDispatchId,sourceReturnLineId:row.sourceReturnLineId || returnLineId} : {})
  }]})
  if (row.lane==='REPLATE') return post('/returns/'+row.returnId+'/replate-dispatches',
    {returnLineId,quantity,targetType:'ORIGINAL_SUPPLIER',sentAt:now})
  if (inspection(row)) return post('/returns/'+row.returnId+'/inspect',{inspectedAt:now,lines:[
    {returnLineId,quantity,reviewVersion:row.reviewVersion,qualifiedQuantity:quantity-Number(form.bad),replateQuantity:Number(form.bad),defectQuantity:0,
      remark:form.resumeCheckId || Number(form.bad)>0 ? form.remark || '' : '',...(form.resumeCheckId != null ? {resumeCheckId:form.resumeCheckId} : {})}
  ]})
  throw new Error('任务已变化，请刷新后重试')
}
export const sendOperation = (api,journal) => journal.send((url,options) =>
  api(url,{...options,headers:{'Idempotency-Key':options.body.operationId}}))
