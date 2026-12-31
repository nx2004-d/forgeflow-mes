import { receiptMatches } from '../../../web/src/lot-actions.js'

export function lotUrl(orderId) {
  if (!/^[1-9]\d*$/.test(String(orderId))) throw new Error('工单编号无效')
  return '/mes/routes/orders/'+orderId+'/lots'
}

// Only the bounded operation data is durable. The URL is derived from the signed-in user's selected order.
export function lotJournal(storage,userId,id) {
  if (!userId) throw new Error('请登录后核对本人操作。')
  const path=lotUrl(id)
  const key='forgeflow-mini-lots:'+userId+':'+id
  const read=()=>storage.getStorageSync(key)||null
  const clear=()=>storage.removeStorageSync(key)
  let sending=false
  return {read,async send({get,post,receiptOnly=false},newBody){
    if (sending) throw new Error('正在确认操作，请稍候。')
    const prior=read()
    if (receiptOnly && !prior) throw new Error('已关单，没有待核对的操作。')
    if (prior && newBody) throw new Error('请先核对上次办理结果。')
    const body=prior || newBody
    if (!body?.operationId || !/^[a-f0-9-]{36}$/i.test(body.operationId))
      throw new Error('待核操作号缺失，请联系主管核对。')
    if (!prior) storage.setStorageSync(key,body)
    sending=true
    try {
      let result
      if (prior) {
        try { result=await get(path+'/receipts/'+body.operationId) }
        catch(e){ if (e.code!==404) throw e }
      }
      if (!result) {
        if (receiptOnly) throw new Error('已关单，未查到上次回执，请联系主管核对。')
        try {result=await post(path,body)}
        catch(e){
          if (e.code>=400 && e.code<500 && e.code!==401 && !e.uncertain) clear()
          throw e
        }
      }
      if (!receiptMatches({workorderId:Number(id)},body,result.data)) throw new Error('回执不符，请重新核对原操作。')
      clear()
      return result.data
    } finally {sending=false}
  }}
}
