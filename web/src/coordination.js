export const actionNames = {
  create: '发起催办', take: '接手跟进', assign: '派发双方核对', accept: '接收核对任务',
  reassign: '改派核对人员', reassignSend: '改派发货方', reassignReceive: '改派收货方',
  count: '提交核对结果', progress: '反馈进展', done: '提交核实结果', escalate: '上报协调', intervene: '介入协调'
}
export const statuses = { NEW:'待接手', ACTIVE:'跟进中', DONE:'已反馈', ESCALATED:'已上报' }
export const taskStatuses = { NEW:'待接收', ACCEPTED:'待核对', SUBMITTED:'已提交' }
export const sideNames = { SEND:'发货方', RECEIVE:'收货方' }
export const isWorker = role => role === 'SEND' || role === 'RECEIVE'
export const positiveId = value => typeof value === 'string' && /^[1-9]\d{0,18}$/.test(value)
export const countValid = n => /^\d+$/.test(String(n ?? '').trim()) && Number(n) <= 2147483647
export const ownTask = item => item.tasks?.find(task => task.side === item.role)
export const caseTitle = item => (isWorker(item.role) ? sideNames[item.role] + '核对'
  : item.type === 'CHECK' ? '交接核对' : '进度跟进')

export function caseStatus(item) {
  if (isWorker(item.role)) return taskStatuses[ownTask(item)?.status] || '待核对状态'
  return statuses[item.status] || '待确认'
}

export function compareTasks(item) {
  if (item.type !== 'CHECK' || isWorker(item.role)) return null
  const tasks = ['SEND','RECEIVE'].map(side => item.tasks?.find(task => task.side === side))
  if (!tasks.some(Boolean)) return { rows: [], message:'请先派发收发双方核对任务。', matched:false }
  const submitted = tasks.filter(task => task?.status === 'SUBMITTED' && countValid(task.qty))
  if (submitted.length < 2) {
    const waiting = tasks.map((task,i) => submitted.includes(task) ? '' : i ? '收货方' : '发货方').filter(Boolean)
    return { rows:tasks.filter(Boolean), message:`已提交 ${submitted.length}/2，等待${waiting.join('、')}核对。`, matched:false }
  }
  const delta = Math.abs(Number(tasks[0].qty) - Number(tasks[1].qty))
  return { rows:tasks, matched:delta===0, different:delta>0,
    message:delta ? `双方相差 ${delta} 件，请安排复点或上报协调。` : `双方一致，各 ${Number(tasks[0].qty)} 件。` }
}

// The server owns transitions. Keep controls scoped to the role on this case.
export function permitted(item, action) {
  const roleActions = {
    ADMIN:['intervene'], SUPERVISOR:['take','assign','reassign','progress','done','escalate'],
    SEND:['accept','count'], RECEIVE:['accept','count']
  }
  return roleActions[item.role]?.includes(action) && item.actions?.includes(action)
}

export function submissionError(action, fields, context) {
  if (action === 'take' || action === 'accept') return ''
  if (action === 'create' && !fields.stageId) return '请先选择需要跟进的工序。'
  if (action === 'create' && !fields.supervisorId) return '请指定一名主管。'
  if (action === 'assign') {
    if (!fields.senderId || !fields.receiverId) return '请选择发货人和收货人。'
    if (String(fields.senderId) === String(fields.receiverId)) return '收发双方必须是两位不同的员工。'
  }
  if (action === 'reassign') {
    if (!['SEND','RECEIVE'].includes(fields.side)) return '请选择要改派的一方。'
    if (!fields.userId) return '请选择新的核对人员。'
  }
  if (action === 'count' && !countValid(fields.qty)) return '请填写 0 到 2147483647 之间的整数件数。'
  if (action === 'done' && context && !context.matched) return context.message
  if (!fields.note?.trim()) return '请填写' + ({ create:'催办要求', assign:'核对要求', reassign:'改派原因', count:'核对说明',
    intervene:'介入原因和协调安排', escalate:'上报原因' }[action] || '反馈说明') + '。'
  if (fields.note.length > 500) return '说明最多 500 字。'
  return ''
}
