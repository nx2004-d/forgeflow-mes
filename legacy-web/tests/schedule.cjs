const assert = require('assert').strict
const { SHIFT, timestamp, format, schedule, updateTimes } = require('../src/views/mes/pro/schedule/timeline')

const task = {
  id: '23', type: 'task', parent: 'MO2', start_date: '2026-12-31 08:00:00',
  duration: 2, quantity: 10, progress: 0.25
}
const project = { id: 'MO1', type: 'project' }
const tasks = [task, project, { id: 'MO2', type: 'project', parent: 'MO1' }]
const now = timestamp('2026-12-31 12:00:00')
const chart = schedule(tasks, [], now)
assert.deepEqual(chart.rows.map(row => row.depth), [0, 1, 2])
assert.equal(chart.rows[2].progress, 25)
assert.equal(chart.rows[0].width, 108)
assert.equal(chart.today - chart.rows[0].left, 27)
const closed = schedule(tasks, ['MO1'], now)
assert.equal(closed.rows.length, 1)
assert.equal(format(closed.rows[0].end), '2027-01-01 00:00:00')
assert.equal(schedule([task], [], now).rows[0].depth, 0)
assert.equal(schedule([], [], now).rows.length, 0)
assert.ok(schedule([{ ...task, duration: 100000 }], [], now).days.length <= 730)

const moved = updateTimes(task, timestamp(task.start_date) + SHIFT, 3)
assert.deepEqual(moved, {
  taskId: '23', quantity: 10, startTime: '2026-12-31 16:00:00',
  duration: 3, endTime: '2027-01-01 16:00:00'
})
assert.equal(updateTimes(project, now, 1), null)
assert.equal(updateTimes(task, now, 0), null)
assert.equal(updateTimes(task, timestamp(null), 1), null)
console.log('Schedule checks passed')
