import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

test('registered pages with disabled actions include visible reasons', () => {
  const { pages } = JSON.parse(readFileSync(new URL('../src/pages.json', import.meta.url), 'utf8'))
  for (const { path } of pages) {
    const template = readFileSync(new URL('../src/' + path + '.vue', import.meta.url), 'utf8').split('<script')[0]
    if (/:(?:disabled|loading|aria-disabled)=/.test(template)) assert.match(template, /action-reason/, path)
  }
})

// Exercise the same computed properties that drive the buttons and their hints.
function page(name, state) {
  const source = readFileSync(new URL('../src/pages/' + name + '/index.vue', import.meta.url), 'utf8')
  const script = source.split('<script>')[1].split('</script>')[0]
    .replace(/^import [\s\S]*? from '[^']+'$/gm, '').replace('export default', 'return')
  const options = new Function('getAccess', 'getUser', 'formatDate', 'formatQuantity', script)(() => ({}), () => ({userId:7}))
  const vm = { ...options.data(), ...state }
  for (const [name, get] of Object.entries(options.computed)) {
    Object.defineProperty(vm, name, { get })
  }
  return vm
}

test('binding counts eight code characters without the separator and clears when complete', () => {
  const vm = page('login', { sessionTicket: 'test', bindCode: '2345-678' })
  assert.match(vm.bindReason, /还差 1 位/)
  vm.bindCode += '9'
  assert.equal(vm.bindReason, '')
  vm.sessionTicket = ''
  assert.match(vm.bindReason, /重新获取微信登录状态/)
})

test('report explains order, department and quantity blocks and clears on recovery', () => {
  const vm = page('report', { loadingOrder: false, order: { status: 'PREPARE' } })
  assert.match(vm.submitReason, /草稿.*确认/)
  vm.order.status = 'FINISHED'
  assert.match(vm.submitReason, /已完成.*核对/)
  vm.order.status = 'CANCELED'
  assert.match(vm.submitReason, /已取消.*核对/)
  vm.order.status = 'CONFIRMED'
  assert.match(vm.submitReason, /管理员.*分配/)
  vm.departments = [{ departmentId: 1 }]
  assert.match(vm.submitReason, /选择.*部门/)
  vm.departmentIndex = 0
  for (const value of ['', '0', '-1', 'NaN']) {
    vm.form.quantity = value
    assert.match(vm.submitReason, /大于 0/)
  }
  vm.form.quantity = '1.5'
  assert.equal(vm.submitReason, '')
  vm.submitting = true
  assert.match(vm.submitReason, /正在提交/)
})

test('coloring uses shared inspection balance once and clears report blocks on release', () => {
  const detail = {
    status: 'WAIT_REPORT', inspectionPendingQuantity: 3,
    inspectionProgress: [{ remaining: 3 }, { remaining: 3 }],
    stepFlags: { canReport: false },
  }
  const vm = page('coloring', { access: { coloringOperate: true }, detail })
  assert.match(vm.reportReason, /3 件.*质检/)
  detail.inspectionPendingQuantity = 0
  detail.reportBlockedReason = '电镀尚未签收，请先完成交接'
  assert.match(vm.reportReason, /电镀尚未签收/)
  detail.reportBlockedReason = ''
  detail.stepFlags.canReport = true
  assert.equal(vm.reportReason, '')
  vm.access.coloringOperate = false
  assert.match(vm.reportReason, /查看.*上色/)
  assert.equal(vm.inspectionReason, '')
})

test('legacy whole-job inspections settle received pieces even when assignment rows remain', () => {
  const detail = {
    status: 'WAIT_REPORT', quantity: 14, received_qty: 10,
    inspectionProgress: [{ remaining: 6 }, { remaining: 4 }],
    inspections: [{ assignment_id: null, passed_qty: '10', rejected_qty: 0, rework_qty: 0 }],
  }
  const vm = page('coloring', { access: { coloringOperate: true }, detail })
  assert.equal(vm.pendingInspect, 0)
  detail.inspections[0] = { assignment_id: null, passed_qty: '6', rejected_qty: '4', rework_qty: '2' }
  detail.inspections.push({ assignment_id: 12, passed_qty: '1', rejected_qty: 0 })
  assert.equal(vm.pendingInspect, 1)
  detail.inspectionPendingQuantity = 3
  assert.equal(vm.pendingInspect, 3)
  detail.inspectionPendingQuantity = null
  delete detail.inspections[0].assignment_id
  assert.equal(vm.pendingInspect, 10)
})

test('coloring distinguishes unassigned pieces from units waiting for inspection', () => {
  const detail = { status: 'WAIT_ASSIGN', assignmentSummary: { total: 20, assigned: 12, remain: 8 } }
  const vm = page('coloring', { access: { coloringOperate: true }, detail })
  assert.match(vm.inspectionReason, /8 件.*分工/)
  detail.assignmentSummary.remain = 0
  assert.match(vm.inspectionReason, /进度/)
  detail.status = 'WAIT_INSPECT'
  detail.inspectionProgress = [{ remaining: 2 }, { remaining: 4 }]
  assert.equal(vm.pendingInspect, 6)
  assert.match(vm.inspectionReason, /6 件.*按人质检.*网页版/)
  detail.inspectionBlockedReason = '请先确认上游交接'
  assert.match(vm.inspectionReason, /请先确认上游交接/)
})

test('coloring respects the job permission and validates totals against actual inspections', () => {
  const detail = { status: 'REWORK', quantity: 10, canOperate: false,
    inspections: [{ passed_qty:'3', rejected_qty:'2', rework_qty:'1' }, { passed_qty:'2', rejected_qty:'0' }] }
  const vm = page('coloring', { access: { coloringOperate: true }, detail })
  assert.equal(vm.canInspect, false)
  for (const reason of [vm.receiveReason, vm.assignReason, vm.inspectionReason, vm.reportReason]) {
    assert.match(reason, /仅可查看/)
  }
  detail.canOperate = true
  assert.equal(vm.canInspect, true)
  assert.equal(vm.passedTotal, 5)
  assert.equal(vm.pendingInspect, 4)
  assert.match(vm.inspectionReason, /至少 1 件/)
  vm.inspectForm.passedQty = '5'
  assert.match(vm.inspectionReason, /最多 4 件/)
  vm.inspectForm.passedQty = '3'
  vm.inspectForm.reworkQty = '1'
  assert.match(vm.inspectionReason, /返工件数超过/)
  vm.inspectForm.rejectedQty = '1'
  assert.equal(vm.inspectionReason, '')
})

test('coloring assignment tracks missing inputs, saving and service restrictions', () => {
  const detail = { status: 'WAIT_ASSIGN', stepFlags: { canAssign: true } }
  const vm = page('coloring', { access: { coloringOperate: true }, detail })
  assert.match(vm.assignReason, /姓名/)
  vm.assignForm.workerName = '测试员工'
  assert.match(vm.assignReason, /数量/)
  vm.assignForm.quantity = '2'
  assert.equal(vm.assignReason, '')
  vm.saving = true
  assert.match(vm.assignReason, /正在保存/)
  vm.saving = false
  detail.stepFlags = { canAssign: false, canEditAssign: true }
  assert.match(vm.assignReason, /已全部分配.*修改/)
})

test('plating explains recorded blockers without guessing from the order total', () => {
  const detail = { status: 'WAIT_ASSIGN', platingPending: true, platingOrderQuantity: 100,
    assignmentSummary: { total: 60, remain: 0 } }
  const vm = page('coloring', { access: { coloringOperate: true }, detail })
  assert.match(vm.inspectionReason, /电镀员核对交接/)
  assert.doesNotMatch(vm.inspectionReason, /40/)
  detail.platingBlockers = [{ kind: 'CONFIRM', quantity: 3 }, { kind: 'RETURN', quantity: 7 }]
  assert.match(vm.inspectionReason, /3 件待签收.*上色收料员.*7 件未回货.*电镀员/)
  detail.platingPending = false
  assert.doesNotMatch(vm.inspectionReason, /电镀/)
})
