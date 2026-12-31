function decode(value) {
  try {
    return decodeURIComponent(value)
  } catch (error) {
    return value
  }
}

// 数字流水号与数字工单号可能属于不同订单。跳转及登录恢复期间保留来源类型。
export function extractOrderNo(rawValue, typed=false) {
  const serial = value => typeof value==='string' && /^\d{1,18}$/.test(value) && /[1-9]/.test(value)
    ? (typed ? 'serialNo='+value : value) : ''
  const order = value => typeof value==='string' && /^[^\s?&#=]{1,64}$/.test(value) ? value : ''
  if (!rawValue) return ''
  if (typeof rawValue === 'object') {
    const {orderNo,serialNo,q,scene}=rawValue
    if ([orderNo,serialNo,q,scene].some(value=>value!==undefined && typeof value!=='string')) return ''
    if (Object.keys(rawValue).some(key=>key!=='orderNo' && key!=='serialNo' && /^(?:orderNo|serialNo|orderCode|code)$/i.test(key))) return ''
    if ([orderNo,serialNo,q,scene].filter(value=>value!==undefined && value!=='').length>1) return ''
    if (serialNo!==undefined) return orderNo===undefined ? serial(serialNo) : ''
    if (orderNo!==undefined) return order(decode(orderNo).trim())
    return extractOrderNo(q || scene,typed)
  }
  if (typeof rawValue!=='string' || rawValue.length>1024) return ''
  const raw = decode(rawValue.trim())
  if (/^\d+$/.test(raw)) return serial(raw)
  if ((raw.match(/(?:^|[?&#])(?:orderNo|orderCode|code|serialNo)=/gi)||[]).length > 1) return ''
  const match = raw.match(/(?:^|[?&#])(orderNo|orderCode|code|serialNo)=([^&#]+)/i)
  if (match) {
    const value = decode(match[2]).trim()
    return match[1].toLowerCase()==='serialno' ? serial(value) : order(value)
  }
  if (/(?:orderNo|orderCode|serialNo)%3D/i.test(raw) && decode(raw)!==raw) return extractOrderNo(decode(raw),typed)
  if (/^[A-Za-z]{1,12}[A-Za-z0-9_-]{3,63}$/.test(raw)) return raw
  return ''
}

// Native APIs may return both a QR payload and a mini-program path. Never silently
// prefer one of two conflicting identities, including numeric legacy codes.
export function nativeCandidate({ result, path } = {}) {
  const fields=[result,path].filter(Boolean)
  const values=fields.map(value=>extractOrderNo(value,true))
  if (!values[0] || !values.every(value=>value===values[0])) return ''
  return /^\d+$/.test(values[0]) ? 'orderNo='+values[0] : values[0]
}
