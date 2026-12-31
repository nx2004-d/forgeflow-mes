import { api } from './api'

export function routeProgress(order) {
  if (order.flowStatus !== 'ON_HOLD') return null
  const targetId = order.returnStageId ?? order.pendingReworkStageId
  if (targetId == null) return order.currentStage?.stageStatus === 'ROUTE_HOLD' ? { status:'路线待处理' } : null
  const target = order.stages?.find(stage => String(stage.stageId) === String(targetId))
  const approved = order.returnStageId != null
  return {
    status:approved ? '待确认整单退回' : '返工待审批',
    note:target?.workshopNameSnapshot ? (approved ? '已批准退回至' : '申请退回至') + target.workshopNameSnapshot : '退回工序待核对'
  }
}

export async function flowDisplayRows(rows, onUpdate=()=>{}, canReadBusiness=false) {
  const result=rows.map(row=>{
    // 新版单的看板权限只覆盖进度，不能用订单详情补查流水号。
    const unavailable=row.serialNo===undefined && row.templateVersion==='explicit-v1' && !canReadBusiness
    return {...row,routeProgress:routeProgress(row),serialPending:row.serialNo===undefined && !unavailable,serialUnavailable:unavailable}
  })
  const pending=result.filter(row=>row.serialPending)
  const publish=()=>onUpdate(result.map(row=>({...row})))
  publish()
  let cursor=0, unavailable=false
  async function worker() {
    while(cursor<pending.length) {
      const row=pending[cursor++]
      try {
        if(unavailable) { row.serialUnavailable=true; continue }
        const {data}=await api('/mes/orders/'+row.workorderId)
        if(!data||String(data.workorderId)!==String(row.workorderId)||data.serialNo===undefined||
            (data.serialNo!==null&&!/^[0-9]+$/.test(String(data.serialNo)))) throw new Error('invalid order detail')
        row.serialNo=data.serialNo
      } catch(error) {
        row.serialUnavailable=true
        if(error.code===0||error.code>=500) unavailable=true
      } finally {
        row.serialPending=false
        publish()
      }
    }
  }
  await Promise.all(Array.from({length:Math.min(4,pending.length)},worker))
  return result
}
