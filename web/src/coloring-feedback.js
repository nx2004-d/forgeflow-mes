export const COLORING_BLOCK = ['FORGEFLOW-N011', 'FORGEFLOW-N013', 'FORGEFLOW-N014']

// 按本单实际路线划分前后工序，上色段内的节点不能互相反馈。
export function feedbackTargets(rows, direction) {
  if (!rows.length) return []
  const indexes = COLORING_BLOCK
    .map(code => rows.findIndex(row => row.workshop_code === code))
    .filter(index => index >= 0)
  if (!indexes.length) return rows
  return direction === 'TO_NEXT'
    ? rows.slice(Math.max(...indexes) + 1)
    : rows.slice(0, Math.min(...indexes))
}

export function feedbackStageLabel(rows, code) {
  if (!code) return ''
  const row = rows.find(item => item.workshop_code === code)
  return row ? row.workshop_name : code
}
