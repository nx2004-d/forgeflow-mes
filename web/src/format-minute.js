const shanghai = new Intl.DateTimeFormat('en-GB', {timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hourCycle:'h23'})
export function formatMinute(value) {
  if(value == null || value === '') return '—'
  const text=String(value).trim()
  const plain=text.match(/^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2})(?::\d{2}(?:\.\d+)?)?$/)
  if(plain)return plain[1]+' '+plain[2]
  if(/^\d{4}-\d{2}-\d{2}$/.test(text))return text
  if(!/(?:Z|[+-]\d{2}:?\d{2})$/i.test(text))return '—'
  const date=new Date(text)
  if(Number.isNaN(date.getTime()))return '—'
  const parts=Object.fromEntries(shanghai.formatToParts(date).map(part=>[part.type,part.value]))
  return `${parts.year}-${parts.month}-${parts.day} ${parts.hour}:${parts.minute}`
}
