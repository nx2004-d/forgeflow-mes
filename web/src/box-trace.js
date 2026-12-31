export function boxBalance(sources, key, previous, lines) {
  const balances = new Map(sources.map(source => [source.id, source.remaining]))
  function adjust(line, sign) {
    const id = line[key]
    if (balances.has(id)) balances.set(id, balances.get(id) + sign * Number(line.quantity || 0))
  }
  previous.forEach(line => adjust(line, 1))
  lines.forEach(line => adjust(line, -1))
  return balances
}

export function boxIssue(state, previous, boxNo, lines, reason) {
  if (state.blockedReason) return state.blockedReason
  if (!/^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$/.test(boxNo.trim())) return '箱号以字母或数字开头，可用英文、数字、点、横线和下划线'
  if (!previous && state.history.some(row => row.boxNo === boxNo.trim().toUpperCase())) return '箱号已使用，请在原箱选择更正'
  if (!lines.length) return '请添加包装来源'
  if (previous && !reason.trim()) return '请填写更正原因'
  for (const line of lines) {
    if (!Number.isInteger(line.quantity) || line.quantity <= 0 || line.quantity > 2147483647) return '请逐行填写正整数件数'
  }
  for (const [key, sources, label] of [['batchId', state.batches, '包装批次'], ['handoffLineId', state.receipts, '上游签收']]) {
    const balances = boxBalance(sources, key, previous?.lines || [], lines)
    for (const line of lines) {
      const id = line[key]
      if (key === 'handoffLineId' && id === null) continue
      if (!balances.has(id)) return '请重新选择有效的' + label
      if (balances.get(id) < 0) return label + '合计超出余量 ' + -balances.get(id) + ' 件，请核对同一来源的分配总数'
    }
  }
  return ''
}
