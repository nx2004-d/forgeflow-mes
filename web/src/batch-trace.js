// Link actual records by primary keys. A repeated batch label or matching quantity is not a link.
function sum(rows,field='quantity') {
  if(!rows.length)return null
  let total=0
  for(const row of rows){
    const n=row[field]
    if(!Number.isSafeInteger(n)||n<0||!Number.isSafeInteger(total+n))return null
    total+=n
  }
  return total
}
const yes=value=>value===true||value===1
const no=value=>value===false||value===0
function grouped(rows,key) {
  const result=new Map()
  for(const row of rows||[]){
    if(!row[key])continue
    if(!result.has(row[key]))result.set(row[key],[])
    result.get(row[key]).push(row)
  }
  return result
}

export function batchTrace(data) {
  if(!data||!Array.isArray(data.dispatches))return null
  const stages=new Map(data.stages.map(s=>[s.stageId,s]))
  const active=row=>row.attemptNo!=null&&stages.get(row.stageId)?.attemptNo===row.attemptNo&&stages.get(row.stageId).step>0
  const returns=grouped(data.returns,'dispatchLineId')
  const inspections=grouped(data.platingInspections,'returnLineId')
  const receipts=grouped(data.receipts,'inspectionId')
  const batches=data.dispatches.filter(d=>active(d)&&d.dispatchLineId).map(d=>{
    const rows=returns.get(d.dispatchLineId)||[]
    const lines=rows.map(r=>({
      ...r,
      checks:(inspections.get(r.returnLineId)||[]).map(c=>({
        ...c,receipts:(receipts.get(c.inspectionId)||[]).filter(h=>h.returnLineId===r.returnLineId)
      }))
    }))
    const handoffs=lines.flatMap(r=>r.checks.flatMap(c=>c.receipts))
    const signed=handoffs.filter(h=>h.receivedAt)
    return {...d,lines,received:sum(signed,'received'),pending:handoffs.filter(h=>!h.receivedAt).length,
      first:rows.every(r=>yes(r.replate)||no(r.replate))?sum(rows.filter(r=>no(r.replate))):null,
      reworked:sum(rows.filter(r=>yes(r.replate))),
      mismatch:signed.some(h=>h.received==null||h.quantity!==h.received)}
  })
  const packs=(data.packaging||[]).filter(active)
  const shipments=(data.shipped||[]).filter(active)
  if(!batches.length&&!packs.length&&!shipments.length)return null
  const passed=packs.filter(p=>yes(p.approved))
  const packed=packs.every(p=>yes(p.approved)||no(p.approved))?sum(passed):null
  const shipped=sum(shipments)
  const spare=shipped!=null && sum(shipments,'recordedQuantity')===shipped ? sum(shipments,'spareQuantity') : null
  return {batches,packed,shipped,spare,passed,hasPackaging:packs.length>0,hasShipping:shipments.length>0,
    difference:packed!=null&&shipped!=null?shipped+(spare??0)-packed:null}
}
