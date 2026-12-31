export function isCalendarDate(value) {
  if (typeof value !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(value) || value < '1000-01-01') return false
  const date = new Date(value + 'T00:00:00Z')
  return Number.isFinite(+date) && date.toISOString().slice(0, 10) === value
}

export function dateRange(value) {
  const { dateFrom, dateTo } = value || {}
  return isCalendarDate(dateFrom) && isCalendarDate(dateTo) && dateFrom <= dateTo
    ? { dateFrom, dateTo }
    : { dateFrom: '', dateTo: '' }
}

export function shiftCalendarDays(iso, days) {
  const date = new Date(iso + 'T00:00:00Z')
  date.setUTCDate(date.getUTCDate() + days)
  return date.toISOString().slice(0, 10)
}

export function calendarMonth(iso, offset = 0) {
  const date = new Date(iso.slice(0, 7) + '-01T00:00:00Z')
  date.setUTCMonth(date.getUTCMonth() + offset)
  return date.toISOString().slice(0, 10)
}

export function calendarCells(month) {
  const date = new Date(month + 'T00:00:00Z')
  const first = date.getUTCDay()
  date.setUTCMonth(date.getUTCMonth() + 1, 0)
  const days = date.getUTCDate()
  return [
    ...Array.from({ length: first }, (_, index) => ({ key: 'blank-' + index })),
    ...Array.from({ length: days }, (_, index) => {
      const iso = shiftCalendarDays(month, index)
      return { key: iso, iso, day: index + 1 }
    })
  ]
}

export function rangeCaption(value, today) {
  const { dateFrom, dateTo } = dateRange(value)
  if (!dateFrom) return '不限日期'
  const year = dateFrom.slice(0, 4)
  const short = today.slice(0, 4) === year && dateTo.startsWith(year)
  const format = iso => (short ? iso.slice(5) : iso).replaceAll('-', '/')
  return dateFrom === dateTo ? format(dateFrom) : format(dateFrom) + '–' + format(dateTo)
}
