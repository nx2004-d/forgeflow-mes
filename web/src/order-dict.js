// 开单词典：接口数据归一、搜索、多值解析/切换、尺寸方向、说明常用语、路线联动纯函数。
// 本模块不直接依赖 api 实例，加载器由调用方注入，便于单元测试。

let cache = null
let expiresAt = 0
let pending = null

export function invalidateOrderDict() {
  cache = null
  expiresAt = 0
  pending = null
}

export async function loadOrderDict(fetcher, force = false, ttl = 5 * 60 * 1000) {
  if (!force && cache && Date.now() < expiresAt) return cache
  if (pending) return pending
  if (typeof fetcher !== 'function') return null
  pending = (async () => {
    try {
      const response = await fetcher()
      const normalized = normalizeItems(response?.data ?? response)
      if (!normalized) return null
      cache = normalized
      expiresAt = Date.now() + ttl
      return normalized
    } catch {
      return null
    } finally {
      pending = null
    }
  })()
  return pending
}

export function normalizeItems(data) {
  const rawCategories = Array.isArray(data?.categories) ? data.categories : (Array.isArray(data) ? data : [])
  const categories = []
  for (const raw of rawCategories) {
    if (!raw || raw.enabled === false) continue
    const code = String(raw.code ?? raw.categoryCode ?? '').trim()
    if (!code) continue
    const items = []
    for (const item of raw.items || []) {
      if (!item || item.enabled === false) continue
      const zh = String(item.zh ?? item.zhName ?? '').trim()
      if (!zh) continue
      const en = String(item.en ?? item.enName ?? '').trim()
      const aliases = Array.isArray(item.aliases)
        ? item.aliases.map(value => String(value).trim()).filter(Boolean)
        : []
      const group = String(item.group ?? item.groupName ?? '').trim()
      const sortOrder = Number.isFinite(Number(item.sortOrder)) ? Number(item.sortOrder) : 100
      const customerNumber = String(item.customerNumber ?? '').trim()
      items.push({ id: item.id, zh, en, aliases, group, sortOrder, customerNumber })
    }
    if (!items.length) continue
    items.sort((a, b) => a.sortOrder - b.sortOrder)
    categories.push({
      code,
      name: String(raw.name ?? raw.categoryName ?? code),
      targetField: raw.targetField ?? null,
      fieldLabel: raw.fieldLabel ?? null,
      sortOrder: Number.isFinite(Number(raw.sortOrder)) ? Number(raw.sortOrder) : 0,
      items
    })
  }
  if (!categories.length) return null
  categories.sort((a, b) => a.sortOrder - b.sortOrder)
  const byCode = {}
  for (const category of categories) byCode[category.code] = category
  return { version: data?.version ?? '', categories, byCode }
}

export function filterCandidates(categories, keyword = '') {
  const kw = String(keyword || '').trim().toLowerCase()
  const out = []
  for (const category of categories || []) {
    for (const item of category.items || []) {
      const zh = String(item.zh || '')
      const en = String(item.en || '')
      const aliases = item.aliases || []
      let score = 0
      if (kw) {
        const zhLower = zh.toLowerCase()
        const enLower = en.toLowerCase()
        const number = String(item.customerNumber || '').toLowerCase()
        if (zhLower === kw || number === kw) score = 1
        else if (zhLower.startsWith(kw) || number.startsWith(kw)) score = 2
        else if (zhLower.includes(kw) || number.includes(kw)) score = 3
        else if (enLower.includes(kw) || aliases.some(alias => String(alias).toLowerCase().includes(kw))) score = 4
        else continue
      }
      out.push({ category, item, score })
    }
  }
  const sorted = out
    .sort((a, b) => a.score - b.score
      || (a.item.sortOrder || 0) - (b.item.sortOrder || 0)
      || (a.category.sortOrder || 0) - (b.category.sortOrder || 0))
  const customerList = categories?.length === 1 && categories[0].code === 'customer'
  return (customerList ? sorted : sorted.slice(0, 50))
    .map(entry => ({ category: entry.category, item: entry.item }))
}

function aliasMap(categories) {
  const map = new Map()
  const add = (text, zh) => {
    const key = String(text || '').trim().toLowerCase()
    if (!key) return
    if (!map.has(key)) map.set(key, new Set())
    map.get(key).add(zh)
  }
  for (const category of categories || []) {
    for (const item of category.items || []) {
      add(item.zh, item.zh)
      if (item.en) add(item.en, item.zh)
      for (const alias of item.aliases || []) add(alias, item.zh)
    }
  }
  return map
}

export function parseTokens(raw, categories) {
  const text = String(raw ?? '')
  if (!text.trim()) return []
  const aliases = aliasMap(categories)
  const keys = [...aliases.keys()].sort((a, b) => b.length - a.length)
  const lower = text.toLowerCase()
  const hard = /[、，,；;\/｜|+]/
  const tokens = []

  const pushToken = token => {
    if (token.custom) {
      if (!tokens.some(existing => existing.custom && existing.text === token.text)) tokens.push(token)
    } else if (!tokens.some(existing => !existing.custom && existing.zh === token.zh)) {
      tokens.push(token)
    }
  }
  const matchAt = pos => {
    const rest = lower.slice(pos)
    for (const key of keys) if (rest.startsWith(key)) return key
    return null
  }

  const exactKey = text.trim().toLowerCase()
  if (aliases.has(exactKey)) {
    const zhs = [...aliases.get(exactKey)]
    if (zhs.length === 1) return [{ text: zhs[0], zh: zhs[0], custom: false, ambiguous: false }]
    return [{ text: text.trim(), zh: null, custom: true, ambiguous: true }]
  }

  let i = 0
  while (i < text.length) {
    while (i < text.length && (hard.test(text[i]) || /\s/.test(text[i]))) i++
    if (i >= text.length) break
    const key = matchAt(i)
    if (key) {
      const zhs = [...aliases.get(key)]
      if (zhs.length === 1) {
        pushToken({ text: zhs[0], zh: zhs[0], custom: false, ambiguous: false })
      } else {
        const fragment = text.slice(i, i + key.length).trim()
        if (fragment) pushToken({ text: fragment, zh: null, custom: true, ambiguous: true })
      }
      i += key.length
      continue
    }
    let j = i
    while (j < text.length && !hard.test(text[j])) {
      if (/\s/.test(text[j])) {
        let k = j
        while (k < text.length && /\s/.test(text[k])) k++
        if (k >= text.length) { j = text.length; break }
        if (!hard.test(text[k]) && matchAt(k)) break
      }
      j++
    }
    const fragment = text.slice(i, j).trim()
    if (fragment) pushToken({ text: fragment, zh: null, custom: true, ambiguous: false })
    i = Math.max(j, i + 1)
  }
  return tokens
}

export function toggleToken(raw, zh, categories, { maxLength = 500, maxTags = 30 } = {}) {
  const source = String(raw ?? '')
  const target = String(zh || '').trim()
  if (!target) return { value: source, error: '' }
  const tokens = parseTokens(source, categories)
  const exists = tokens.some(token => !token.custom && token.zh === target)
  let next
  if (exists) {
    next = tokens.filter(token => token.custom || token.zh !== target)
  } else {
    if (tokens.length >= maxTags) return { value: source, error: `最多选择 ${maxTags} 个词条` }
    next = [...tokens, { text: target, zh: target, custom: false, ambiguous: false }]
  }
  const value = next.map(token => token.text).join('、')
  if (value.length > maxLength) return { value: source, error: `已达字段上限 ${maxLength} 字，请精简` }
  return { value, error: '' }
}

const SIZE_DIRECTIONS = ['上下', '左右', '圆', '见图和说明', '最大尺寸']

export function applySizeDirection(raw, zh) {
  const text = String(raw ?? '')
  const direction = String(zh || '').trim()
  if (!direction) return text
  if (!text.trim()) return direction + ' '
  for (const existing of SIZE_DIRECTIONS) {
    if (text.includes(existing)) return text.replace(existing, direction)
  }
  return direction + ' ' + text
}

export function formatThickness(value) {
  const text = String(value ?? '').trim()
  return /^\d+(\.\d+)?$/.test(text) ? text + ' mm' : text
}

export function appendInstructions(text, phrase) {
  const current = String(text ?? '')
  const p = String(phrase ?? '').trim()
  if (!p || current.includes(p)) return current
  if (!current) return p
  return current.endsWith('；') || current.endsWith(';') ? current + p : current + '；' + p
}

const CRAFTS = ['烤漆', '仿珐琅']
const MATERIALS = ['铁', '铜', '铝', '锌合金', '压合金']
const PRINT_WORDS = ['加印刷', '印刷', '丝印', '移印']

function splitTokens(raw) {
  return String(raw ?? '')
    .split(/[\s、，,；;\/｜|+]+/)
    .map(token => token.trim())
    .filter(Boolean)
}

function tokenSpans(raw) {
  const spans = []
  const re = /[^\s、，,；;\/｜|+]+/g
  let match
  while ((match = re.exec(raw)) !== null) spans.push({ text: match[0], start: match.index, end: re.lastIndex })
  return spans
}

function removeTokens(raw, predicate) {
  const cuts = []
  for (const span of tokenSpans(raw)) {
    if (!predicate(span.text)) continue
    let start = span.start
    let end = span.end
    const after = raw.slice(end).match(/^[\s、，,；;\/｜|+]+/)
    if (after) end += after[0].length
    else {
      const before = raw.slice(0, start).match(/[\s、，,；;\/｜|+]+$/)
      if (before) start -= before[0].length
    }
    cuts.push([start, end])
  }
  if (!cuts.length) return raw
  let out = ''
  let cursor = 0
  for (const [start, end] of cuts) {
    if (start < cursor) continue
    out += raw.slice(cursor, start)
    cursor = end
  }
  return (out + raw.slice(cursor)).trim()
}

export function applyRouteChange(sheet, kind, value) {
  const source = sheet || {}
  const patch = {}
  if (kind === 'material') {
    const next = String(value ?? '').trim()
    if (MATERIALS.includes(next) && String(source.materialDescription ?? '').trim() !== next) {
      patch.materialDescription = next
    }
    return patch
  }
  if (kind === 'craft') {
    const next = String(value ?? '').trim()
    if (!CRAFTS.includes(next)) return patch
    const raw = String(source.processRequirements ?? '')
    const spans = tokenSpans(raw)
    const craftSpans = spans.filter(span => CRAFTS.includes(span.text))
    if (craftSpans.length >= 2) return patch
    let output
    if (craftSpans.length === 1) {
      const span = craftSpans[0]
      output = raw.slice(0, span.start) + next + raw.slice(span.end)
    } else {
      const body = raw.trim()
      output = body ? next + '、' + body : next
    }
    if (output !== raw) patch.processRequirements = output
    return patch
  }
  if (kind === 'print') {
    if (value !== true && value !== false) return patch
    const raw = String(source.processRequirements ?? '')
    if (value === true) {
      const hasPrint = splitTokens(raw).some(token => PRINT_WORDS.includes(token))
      if (hasPrint) return patch
      patch.processRequirements = raw.trim() ? raw.trimEnd() + '、加印刷' : '加印刷'
    } else {
      const hasPrint = splitTokens(raw).some(token => PRINT_WORDS.includes(token))
      if (!hasPrint) return patch
      patch.processRequirements = removeTokens(raw, token => PRINT_WORDS.includes(token))
    }
    return patch
  }
  return patch
}
