import { validCount } from '../../src/plating-mobile.js'
import { platingScanFromQr } from '../../src/plating-scan.js'

export function sampleLots(serial) {
  const other = serial === '490002' ? '490003' : '490002'
  return [
    { serial, source:'DEMO-01-A', number:1, color:'金色', qty:40 },
    { serial:other, source:'DEMO-02-A', number:1, color:'银色', qty:24 },
    { serial:other, source:'DEMO-02-B', number:2, color:'银色', qty:16 }
  ]
}

export function findLots(lots, text) {
  const scan = platingScanFromQr(text, 'HANDOFF')
  return lots.filter(lot => lot.serial === scan?.batch || lot.source === scan?.batch)
}

export function snapshot(lot, log) {
  const records = log.filter(item => item.source === lot.source)
  const sent = records.reduce((sum, entry) => sum + entry.sent, 0)
  return {
    accepted:records[0]?.accepted || 0, sent, remaining:lot.qty - sent,
    hold:records[0]?.reason || '', records,
    supplier:log.find(item => item.serial === lot.serial && item.sent)?.supplier || ''
  }
}

export function problem(lot, state, form) {
  if (state.hold) return '本批已暂扣，须由电镀主管核对。'
  if (!state.remaining) return '本批已外发完。'
  if (form.mode === 'hold' || form.mode === 'receive') {
    if (state.accepted) return '本批已接收，无需重复接收。'
    if (form.mode === 'hold' && (!form.reason?.trim() || form.reason.length > 100)) return '请填写暂扣原因，最多 100 字。'
    return ''
  }
  if (!['all', 'partial'].includes(form.mode)) return '请选择本次操作。'
  if (form.mode === 'partial') {
    if (state.remaining === 1) return '只剩 1 件，请选全部外发。'
    if (!validCount(form.qty, state.remaining - 1)) return '请输入 1 至 ' + (state.remaining - 1) + ' 的整数，整批请选全部外发。'
  }
  if (!form.supplier?.trim()) return '请先选择电镀厂，再确认外发。'
  if (form.supplier.length > 32) return '电镀厂名称请控制在 32 字以内。'
  if (state.supplier && form.supplier.trim() !== state.supplier) return '本单须沿用首次外发的电镀厂。'
  return ''
}

// 先校验，再一次性追加一条本地记录。试用版没有网络提交步骤。
export function commit(lot, log, form, version, time = Date.now()) {
  if (version !== log.length) throw Error('本批记录有变化，请重新核对。')
  const state = snapshot(lot, log)
  const issue = problem(lot, state, form)
  if (issue) throw Error(issue)
  const sent = form.mode === 'all' ? state.remaining : form.mode === 'partial' ? Number(form.qty) : 0
  const accepted = state.accepted || form.mode === 'hold' ? 0 : lot.qty
  return log.concat({
    source:lot.source, serial:lot.serial, time, accepted, sent,
    supplier:sent ? form.supplier.trim() : '',
    reason:form.mode === 'hold' ? form.reason.trim() : ''
  })
}

// 重放时沿用提交校验，遇到损坏的记录先要求用户重置。
export function restore(lots, saved) {
  if (!saved) return []
  const entries = JSON.parse(saved)
  if (!Array.isArray(entries) || entries.length > lots.reduce((n, l) => n+l.qty+1, 0)) throw Error('无效试用记录')
  return entries.reduce((log, entry) => {
    const lot = lots.find(l => l.source === entry.source)
    if (!lot || !Number.isSafeInteger(entry.time)) throw Error('试用批次不匹配')
    const mode = entry.reason ? 'hold' : !entry.sent ? 'receive'
      : entry.sent === snapshot(lot, log).remaining ? 'all' : 'partial'
    const next = commit(lot, log, { ...entry, mode, qty:entry.sent }, log.length, entry.time)
    if (Object.keys(next.at(-1)).some(key => next.at(-1)[key] !== entry[key])) throw Error('试用记录不一致')
    return next
  }, [])
}
