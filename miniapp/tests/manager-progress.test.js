import test from 'node:test'
import assert from 'node:assert/strict'
import { formatQuantity, isOverdue, orderStatus, progressDepartments } from '../src/utils/format.js'

test('manager prefers the factory flag, ignores finished records and distinguishes missing dates', () => {
  assert.equal(isOverdue({ dueDate:'2001-01-01', overdue:false }), false)
  assert.equal(isOverdue({ dueDate:'2099-01-01', overdue:true }), true)
  for (const status of ['FINISHED', 'CANCELED', 'SHIPPED', 'CLOSED']) {
    assert.equal(isOverdue({ dueDate:'2001-01-01', flowStatus:status, overdue:true }), false)
  }
  assert.equal(isOverdue({ dueDate:null, overdue:true }), false)
  assert.equal(isOverdue({ dueDate:'2025-02-29' }), false)
})

test('legacy dates change only at Shanghai midnight on both UTC and Shanghai devices', () => {
  const original = Date.now
  const zone = process.env.TZ
  try {
    for (const tz of ['UTC', 'Asia/Shanghai']) {
      process.env.TZ = tz
      for (const dueDate of ['2026-12-25', '2026-12-31']) {
        const midnight = Date.parse(dueDate + 'T16:00:00Z')
        Date.now = () => midnight - 1
        assert.equal(isOverdue({ dueDate }), false)
        Date.now = () => midnight
        assert.equal(isOverdue({ dueDate }), true)
      }
    }
  } finally {
    Date.now = original
    if (zone === undefined) delete process.env.TZ
    else process.env.TZ = zone
  }
})

test('manager shows the actual production state and keeps repeated workshops in route order', () => {
  const order = { status:'CONFIRMED', flowStatus:'ACTIVE', productionStatus:'IN_PROGRESS',
    departmentProgress: {
      1: { departmentId:1, stageId:22, seqNo:2, quantityReported:0 },
      2: { departmentId:2, stageId:21, seqNo:1, quantityReported:null },
      '1:23': { departmentId:1, stageId:23, seqNo:3, quantityReported:9 },
    } }
  assert.equal(orderStatus(order).label, '生产中')
  assert.equal(orderStatus({ ...order, productionStatus:'PENDING' }).label, '待生产')
  assert.equal(orderStatus({ ...order, flowStatus:'SHIPPED' }).label, '已发货')
  assert.equal(orderStatus({ ...order, flowStatus:'CLOSED' }).label, '已关单')
  const departments = [{departmentId:1}, {departmentId:2}, {departmentId:3}]
  const rows = progressDepartments(order, departments)
  assert.deepEqual(rows.map(row => row.rowKey), [21,22,23])
  assert.deepEqual(rows.map(row => formatQuantity(row.quantityReported, '件', '未报数量')), ['未报数量','0 件','9 件'])
  const legacy = progressDepartments({departmentProgress:{1:{quantityReported:0}}}, departments)
  assert.equal(legacy[0].quantityReported, 0)
  assert.equal(legacy[1].quantityReported, undefined)
  assert.equal(legacy[1].status, 'NOT_STARTED')
})
