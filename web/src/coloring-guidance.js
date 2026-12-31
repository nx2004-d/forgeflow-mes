// Only actual pending records identify the step. An order shortfall alone cannot.
const steps = {
  CONFIRM: ['上色还有', '待签收', '请上色收料员清点后签收。'],
  HANDOFF_REVIEW: ['电镀交接相差', '', '请电镀员和上色收料员一起核对。'],
  HANDOFF: ['电镀还有', '待交接', '请电镀员把合格件交给上色。'],
  INSPECTION: ['电镀还有', '待质检', '请电镀质检员检查合格后交货。'],
  REINSPECTION: ['返镀还有', '待复检', '请电镀质检员复检合格后交货。'],
  RETURN: ['电镀还有', '未回货', '请电镀员跟进回货，收到后登记。'],
  REPLATE_RETURN: ['返镀还有', '未回货', '请电镀员跟进返镀回货，收到后登记。'],
  REPLATE: ['电镀还有', '待返镀', '请电镀员安排返镀外发。'],
  DISPATCH: ['电镀还有', '未外发', '请电镀员核对收料和暂扣情况。'],
  DEFECT: ['电镀有', '不合格', '请主管核对不合格品的处理办法。']
}

// Mobile plating searches open tasks only. Reviews and discrepancies have no task there.
export function hasPlatingTask(hints, canInspect) {
  return hints.some(({ kind }) => ['DISPATCH', 'RETURN', 'REPLATE_RETURN'].includes(kind)
    || (canInspect && ['INSPECTION', 'REINSPECTION', 'REPLATE'].includes(kind)))
}

export function platingGuidance(job) {
  if (!job?.platingPending) return []
  const rows = Array.isArray(job.platingBlockers) ? job.platingBlockers : []
  const hints = []
  for (const [kind, [stage, status, next]] of Object.entries(steps)) {
    const quantity = rows.find(row => row?.kind === kind)?.quantity
    if (Number.isSafeInteger(quantity) && quantity > 0) {
      hints.push({ kind, quantity, title: `${stage} ${quantity} 件${status}`, next })
    }
  }
  return hints
}

// The order total is a reference, while the server's pending flag determines
// whether the whole job is ready to finish (including approved shortages).
export function coloringReceiptSummary(job) {
  if (!job?.platingPending) return null
  const total = job.platingOrderQuantity ?? job.orderQuantity
  const received = job.assignmentSummary?.total ?? job.receivedQty
  const hasCounts = Number.isSafeInteger(total) && total > 0 && Number.isSafeInteger(received) && received >= 0
  const hints = platingGuidance(job)
  const receipt = hints.find(row => row.kind === 'CONFIRM')
  const review = hints.some(row => ['HANDOFF_REVIEW', 'DEFECT'].includes(row.kind)) || (hasCounts && received >= total)
  // A numerical shortfall is only an order reference. The actual source
  // release quantity may differ, so avoid claiming a particular upstream step.
  return {
    title: hasCounts ? `已收 ${received}/${total} 件` : '等待交接完成',
    status: review ? '工序状态待主管核对' : hasCounts ? `与订单相差 ${total - received} 件` : '请核对收料数量',
    hints,
    receiptQuantity: receipt?.quantity ?? 0,
    note: received > 0 ? '可先安排已收材料作业，交接齐套后再确认整单完工。' : '收到材料后即可安排分工与作业。'
  }
}
