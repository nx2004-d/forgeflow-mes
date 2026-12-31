// 排产接口使用工厂当地的墙上时间，不随浏览器所在时区换算。一个工时单位为 8 小时。
const SHIFT = 8 * 3600000
const DAY = SHIFT * 3

function timestamp(value) {
  return value ? Date.parse(value.replace(' ', 'T') + 'Z') : NaN
}

function format(time) {
  return Number.isFinite(time) ? new Date(time).toISOString().slice(0, 19).replace('T', ' ') : ''
}

function updateTimes(task, start, duration) {
  const end = start + duration * SHIFT
  if (task.type !== 'task' || !Number.isFinite(start) || !Number.isSafeInteger(duration) ||
      duration < 1 || end >= Date.UTC(10000, 0)) return null
  return { taskId: task.id, quantity: task.quantity, startTime: format(start), duration, endTime: format(end) }
}

function schedule(tasks, collapsed, now) {
  const rows = []
  const nodes = new Map()
  for (const task of tasks) {
    const start = timestamp(task.start_date)
    const end = task.duration > 0 ? start + task.duration * SHIFT : timestamp(task.end_date)
    nodes.set(task.id, { task, start, end, children: [], progress: Math.round((task.progress || 0) * 100) })
  }
  const roots = []
  for (const node of nodes.values()) {
    const parent = nodes.get(node.task.parent)
    if (parent) parent.children.push(node)
    else roots.push(node)
  }

  // 即使工单收起，也要用全部子任务计算其起止范围。
  let first = Infinity
  let last = -Infinity
  function visit(node, depth, visible) {
    node.depth = depth
    if (visible) rows.push(node)
    for (const child of node.children) {
      visit(child, depth + 1, visible && !collapsed.includes(node.task.id))
      if (Number.isFinite(child.start) && (!Number.isFinite(node.start) || child.start < node.start)) node.start = child.start
      if (Number.isFinite(child.end) && (!Number.isFinite(node.end) || child.end > node.end)) node.end = child.end
    }
    if (Number.isFinite(node.start) && Number.isFinite(node.end)) {
      first = Math.min(first, node.start)
      last = Math.max(last, node.end)
    }
  }
  for (const root of roots) visit(root, 0, true)

  const start = Math.floor((Number.isFinite(first) ? first : now) / DAY) * DAY - DAY
  const count = Math.max(7, Math.ceil((last - start) / DAY) + 1)
  // 长期排程按多日聚合表头，避免为跨度多年的工单创建大量节点。
  const step = Math.ceil(count / 730)
  const days = []
  for (let i = 0; i < count; i += step) {
    const time = start + i * DAY
    const weekday = new Date(time).getUTCDay()
    const monday = time - ((weekday + 6) % 7) * DAY
    days.push({
      date: format(time).slice(0, 10),
      week: format(monday).slice(5, 10) + ' 至 ' + format(monday + 6 * DAY).slice(5, 10),
      weekend: step === 1 && (weekday === 0 || weekday === 6)
    })
  }
  const scale = 54 / SHIFT / step
  for (const row of rows) {
    row.left = (row.start - start) * scale
    row.width = (row.end - row.start) * scale
  }
  return { rows, days, step, today: (now - start) * scale }
}

module.exports = { SHIFT, timestamp, format, schedule, updateTimes }
