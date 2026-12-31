export const stampingTitles = new Map([
  ['stamping_operator', '冲压品检'],
  ['stamping_alloy_operator', '合金品检'],
  ['stamping_other_operator', '其他品检']
])

// 与 JwtAuthenticationTokenFilter 的专岗限制一致，网页和小程序共用。
const limitedRoles = new Set([...stampingTitles.keys(),'packaging_qc_operator','shipping_operator','coloring_operator',
  'printing_operator','plating_operator','plating_manager','mould_intake'])
export function workshopPersonalOnly(session) {
  return Number(session.user?.userId) !== 1 && !!session.roles?.some(role => limitedRoles.has(role))
}
