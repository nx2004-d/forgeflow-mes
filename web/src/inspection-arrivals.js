export const inspectionScopes = { 'FORGEFLOW-N025':'alloy', 'FORGEFLOW-N026':'sample' }
const invalidLink = '品检定位信息有误，请从到站提醒或车间任务重新进入。'
const validId = value => typeof value === 'string' && /^[1-9]\d{0,18}$/.test(value)

export function inspectionSelection(query) {
  if (query.arrivals === undefined && query.stage === undefined && query.arrivalWorkorders === undefined) return null
  const stage = Object.keys(inspectionScopes).find(code => inspectionScopes[code] === query.scope)
  const serials = typeof query.arrivals === 'string' ? query.arrivals.split(',') : []
  const ids = typeof query.arrivalWorkorders === 'string' ? query.arrivalWorkorders.split(',') : []
  const steps = typeof query.arrivalSteps === 'string' ? query.arrivalSteps.split(',') : []
  if (!stage || (query.stage !== undefined && stage !== query.stage)
    || !serials.length || serials.length > 100 || !serials.every(validId)
    || (query.arrivalWorkorders !== undefined && (ids.length !== serials.length || !ids.every(validId)))
    || (query.arrivalSteps !== undefined && (steps.length !== serials.length || !steps.every(step => /^[1-9]\d{0,18}\.[1-9]\d{0,9}$/.test(step))))
    || (query.id !== undefined && (!validId(query.id) || serials.length !== 1 || (ids.length && query.id !== ids[0])))) {
    throw Error(invalidLink)
  }
  return { scope:query.scope, stage, targets:serials.map((serial,i) => ({serial,id:ids[i] || query.id,step:steps[i]})) }
}

function currentStage(row) {
  return row.stages?.find(stage => String(stage.stageId) === String(row.currentStageId))
}

function matches(row, stage, target) {
  const current = currentStage(row)
  const state = row.state || current?.status
  const active = row.flowStatus === 'ACTIVE' && ['WAIT_RECEIVE','IN_PROGRESS'].includes(state)
  // 申请后仍是同一品检轮次。保留审批进度和批准后的实物退回入口。
  const held = row.flowStatus === 'ON_HOLD' && state === 'ROUTE_HOLD' && (row.pending || row.returnStageId)
  return row.routed && (active || held) && (row.code || current?.code) === stage
    && String(row.serialNo ?? row.workorderId) === target.serial
    && (!target.id || String(row.workorderId) === target.id)
    && (!target.step || row.currentStageId + '.' + (row.attemptNo ?? current?.attemptNo) === target.step)
}

export function visibleInspection(item, stage, rows) {
  return item.stageCode === stage && rows.some(row => String(row.workorderId) === item.workorderId
    && (!item.stageId || item.stageId === String(row.currentStageId))
    && item.attemptNo === Number(row.attemptNo ?? currentStage(row)?.attemptNo))
}

export async function loadInspectionOrders(api, selection, signal) {
  const {scope,stage,targets} = selection
  const queue = async search => (await api('/mes/routes/orders',{query:{scope,search},signal})).data
  const single = targets.length === 1
  const list = single && targets[0].id ? [] : await queue(single ? targets[0].serial : undefined)
  const rows = [], missing = []
  for (const target of targets) {
    const eligible = row => matches(row,stage,target)
    let row = list.find(eligible)
    // The route queue is capped at 100. An older arrival may have fallen off the first page.
    if (!row && !single && list.length === 100) row = (await queue(target.serial)).find(eligible)
    if (single && (target.id || row)) {
      const id = target.id || String(row.workorderId)
      if (!validId(id)) throw Error(invalidLink)
      const detail = (await api('/mes/routes/orders/' + id,{signal})).data
      row = String(detail.workorderId) === id && eligible(detail) ? detail : null
    }
    if (!row) missing.push(target.serial)
    else if (!rows.some(other => other.workorderId === row.workorderId)) rows.push(row)
  }
  return { rows, missing, current:single ? rows[0] : null }
}
