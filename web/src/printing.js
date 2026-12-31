export const printingApi = '/mes/printing'

export function matchesPrintingArrival(row, keyword) {
  const term = keyword.toUpperCase()
  return !term || [row.serialNo || row.workorderId, row.rootSerialNo, row.rootOrderNo, row.batchCode, row.designNo, row.orderNo].some(value => String(value ?? '').toUpperCase().includes(term))
}

export const printingSteps = [
  { code:'FORGEFLOW-N015', label:'印刷样品', empty:'请上道工序确认交出，再由印刷负责人派送样品任务。' },
  { code:'FORGEFLOW-N016', label:'去印刷', empty:'先看印刷样品是否报完。缺少任务时请印刷负责人核对派送和工单路线。' },
  { code:'FORGEFLOW-N017', label:'印刷回', empty:'先核对去印刷的送出记录。货已到却没记录时，请联系送出人核对凭证并补报。' }
]

export const printingCodes = printingSteps.map(step => step.code)

export function sampleAssigned(row) {
  return row && (row.stageCode || printingCodes[0]) === printingCodes[0]
    && ![false,0,'0'].includes(row.sampleAssigned)
}

export function printingStepText(row) {
  if (!row) return ''
  if (row.stageCode === printingCodes[2]) {
    const sent = Number(row.sentQuantity), returned = Number(row.returnedQuantity)
    if (Number.isSafeInteger(sent) && sent > 0 && /^\d+$/.test(String(row.returnedQuantity))
      && Number.isSafeInteger(returned) && returned <= sent) {
      return sent === returned ? '已回齐，待放行' : '还差 ' + (sent-returned) + ' 件'
    }
    return '核对送出记录'
  }
  if (row.stageCode === printingCodes[1]) return row.stageStatus === 'WAIT_RECEIVE' ? '待接收' : '登记送出'
  if (!sampleAssigned(row)) return Number(row.needsDispatch) ? '待派送' : '核对派送'
  return row.stageStatus === 'WAIT_RECEIVE' ? '确认收料' : '样品报工'
}

export const printingTypes = {
  SAMPLE:'打样', BULK:'大货', REPRINT:'补印', REWORK:'返工'
}

export const printingStatuses = {
  CONFIRM:'待确认', READY:'待印刷', IN_PROGRESS:'印刷中', DONE:'已完成',
  PARTIAL:'部分完成', EXCEPTION:'异常暂停', SKIPPED:'无需执行'
}

export function printingStatus(value) {
  return printingStatuses[value] || { OPEN:'待完成', PENDING:'待完成', COMPLETE:'已完成', UNASSIGNED:'暂无报工任务',
    AWAITING_REPORT_SETUP:'报工待确认' }[value] || value || '—'
}

export function groupPrintingAssignments(rows, keyFor = task => task.assignmentId) {
  const orders = new Map()
  for (const task of rows) {
    const keyForOrder = keyFor(task)
    if (!orders.has(keyForOrder)) orders.set(keyForOrder, {
      ...task, tasks:[], colorGroups:new Map(), assignmentNotes:new Set()
    })
    const assignment = orders.get(keyForOrder)
    assignment.tasks.push(task)
    if (task.notes) assignment.assignmentNotes.add(task.notes)

    const key = JSON.stringify([task.color, task.productVersion, task.part, task.position, task.batch])
    if (!assignment.colorGroups.has(key)) assignment.colorGroups.set(key, {
      key, color:task.color, colorRaw:task.colorRaw, productVersion:task.productVersion,
      part:task.part, position:task.position, batch:task.batch, sample:[], bulk:[], other:[]
    })
    const color = assignment.colorGroups.get(key)
    const column = { SAMPLE:'sample', BULK:'bulk' }[task.type] || 'other'
    color[column].push(task)
  }
  return [...orders.values()]
}

export function taskColor(task) { return task.color || task.colorRaw || '色号待确认' }

export function taskLabel(task) {
  return [
    task.designNo || task.orderNo, task.serialNo && '#' + task.serialNo,
    taskColor(task), printingTypes[task.type] || task.type, task.productVersion, task.part, task.position, task.batch
  ].filter(Boolean).join(' · ')
}
