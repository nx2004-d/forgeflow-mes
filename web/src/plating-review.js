import { smartDraft } from './smart-draft'
import { reviewBatch } from './smart-review'
import { outboundBatchText } from './plating-sources'

export function platingEntry(userId, row, expected, inspect, mobile = false) {
  const scope = ['plating', mobile ? 'mobile' : 'standard', row.workorderId, row.stageId, row.attemptNo,
    row.dispatchLineId, inspect ? 'inspect-' + row.returnLineId : 'return-' + (row.replateDispatchId || 'first')]
  const draft = smartDraft(userId, scope.join(':'), [row.reviewVersion, expected])
  const saved = draft.read()
  const fields = saved && !saved.changed ? saved.fields : {}
  return {
    ...row, draft, expected, changed:saved?.changed, restored:Boolean(saved && !saved.changed),
    reject:fields.reject, quantity:fields.quantity ?? expected, qualifiedQuantity:fields.qualifiedQuantity ?? '',
    rejectedQuantity:fields.rejectedQuantity ?? '', remark:fields.remark ?? ''
  }
}

export function saveEntry(line) {
  if (line.changed) return
  const { quantity, qualifiedQuantity, rejectedQuantity, remark, reject } = line
  line.restored = false
  line.draft.save({quantity,qualifiedQuantity,rejectedQuantity,remark,reject})
}

export function reviewPlating(lines, inspect, mobile = false) {
  const rows = lines.map(line => ({
    serialNo:line.serialNo,
    imageUrl:mobile ? '/mes/plating/mobile/orders/' + line.workorderId + '/artwork'
      : line.serialNo && '/mes/plating/eligible-orders/' + encodeURIComponent(line.serialNo) + '/artwork',
    batch:[line.dispatchNo, outboundBatchText(line.outboundBatchNo ?? line.batchNo, line.isRemake),
      line.sourceBatch, '外发明细 #' + line.dispatchLineId, line.replateDispatchId && '返镀单 ' + line.replateDispatchId,
      line.returnLineId && 'R-' + line.returnLineId].filter(Boolean).join(' · '),
    detail:[line.supplierName,line.platingColor,inspect && +line.rejectedQuantity > 0 && line.remark].filter(Boolean).join(' · '),
    expectedLabel:inspect ? '待检' : '应收', expected:Number(line.expected), actual:Number(line.quantity),
    ...(inspect && {good:line.qualifiedQuantity,bad:line.rejectedQuantity})
  }))
  const remaining = rows.reduce((sum,row) => sum + row.expected - row.actual, 0)
  const total = rows.reduce((sum,row) => sum + row.actual, 0)
  const warnings = []
  if (lines.some(line => line.reviewArtworkCount === 0)) warnings.push('本批缺少有效图稿，请联系开单员核对后再提交。')
  if (lines.some(line => line.reviewArtworkCount > 1)) warnings.push('本批有多张图稿，请先返回查看并核对实物。')
  if (remaining > 0) warnings.push('剩余 ' + remaining + (inspect ? ' 件继续待检。' : ' 件继续待回，未结短。'))
  if (!inspect) warnings.push('实收后进入待检，请另行登记质检结果。')
  if (rows.some(row => +row.bad > 0)) warnings.push('不合格件将进入待返镀。')
  return reviewBatch({stage:inspect ? '电镀质检' : '电镀回厂', rows, warnings, action:'确认提交本批 ' + total + ' 件'})
}
