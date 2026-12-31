import { describe, expect, it, vi } from 'vitest'
import {
  appendInstructions, applyRouteChange, applySizeDirection, filterCandidates, formatThickness,
  invalidateOrderDict, loadOrderDict, normalizeItems, parseTokens, toggleToken
} from '../../src/order-dict'

function cat(code, name, items, sortOrder = 10) {
  return {
    code, name, sortOrder,
    items: items.map(([zh, en = '', aliases = [], group = '', order = 10]) => ({ zh, en, aliases, group, sortOrder: order }))
  }
}
const categories = [
  cat('process', '工艺', [
    ['烤漆', 'soft enamel', [], '基础工艺', 10],
    ['仿珐琅', 'hard enamel', [], '基础工艺', 20],
    ['冲压', 'die struck', ['冲压成型'], '基础工艺', 25],
    ['加印刷', 'printing', ['印刷', '丝印', '移印'], '表面处理', 30],
    ['加波丽', 'epoxy', ['波丽', '滴胶'], '表面处理', 40]
  ], 40),
  cat('plating', '电镀', [
    ['金', 'gold', ['镀金'], '电镀', 10],
    ['雾金', 'matte gold', [], '电镀', 20],
    ['镍', 'nickel', ['镀镍'], '电镀', 30]
  ], 180),
  cat('accessory', '配件', [
    ['8mm针', '8mm nail', ['刺马针'], '针类', 10],
    ['蝴蝶扣', 'butterfly clutch', ['蝴蝶帽'], '帽/扣类', 20]
  ], 140),
  cat('packaging_accessory', '包装配件', [
    ['黑帽', 'black rubber clutch', ['橡胶帽'], '帽/扣类', 10],
    ['黄帽', 'yellow rubber clutch', ['橡胶帽'], '帽/扣类', 20]
  ], 210),
  cat('back', '背模', [
    ['Logo+布纹', 'logo + texture', ['布纹'], '文字图案', 10],
    ['整版背字', 'full backstamp', ['背字'], '文字图案', 20]
  ], 130),
  cat('thickness', '厚度', [
    ['1.2', '', [], '常用', 10],
    ['4-7mm', '', [], '加厚', 20],
    ['见图和说明', 'see artwork and notes', [], '通用', 30]
  ], 120)
]

describe('normalizeItems', () => {
  it('归一化并过滤停用/空分类', () => {
    const data = {
      version: 'v1', categories: [
        { code: 'process', name: '工艺', sortOrder: 40, items: [
          { zhName: '烤漆', enName: 'soft enamel', aliases: ['软烤漆'], groupName: '基础工艺', sortOrder: 20 },
          { zhName: '停用项', enabled: false }
        ] },
        { code: 'empty', name: '空', items: [] }
      ]
    }
    const normalized = normalizeItems(data)
    expect(normalized.version).toBe('v1')
    expect(normalized.categories).toHaveLength(1)
    expect(normalized.byCode.process.items).toHaveLength(1)
    expect(normalized.byCode.process.items[0]).toMatchObject({ zh: '烤漆', en: 'soft enamel', aliases: ['软烤漆'], group: '基础工艺' })
    expect(normalizeItems({ categories: [] })).toBeNull()
  })
})

describe('filterCandidates', () => {
  it('统一客户词典可按客户名称和可选编号检索', () => {
    const normalized = normalizeItems({ categories: [{ code: 'customer', items: [
      { zhName: '示例客户甲', customerNumber: '508' }, { zhName: '示例客户乙' }, { zhName: '870042', customerNumber: '870042' }
    ] }] })
    expect(filterCandidates(normalized.categories, '508')[0].item.zh).toBe('示例客户甲')
    expect(filterCandidates(normalized.categories, '示例客户乙')[0].item.customerNumber).toBe('')
    expect(filterCandidates(normalized.categories, '870042')[0].item.zh).toBe('870042')
    const many = normalizeItems({ categories: [{ code: 'customer', items: Array.from({ length: 60 }, (_, i) => ({ zhName: `客户${i}` })) }] })
    expect(filterCandidates(many.categories)).toHaveLength(60)
  })
  it('中文全等优先，支持英文/别名与大小写不敏感', () => {
    const result = filterCandidates(categories, '镀金')
    expect(result[0].item.zh).toBe('金')
    expect(filterCandidates(categories, 'GOLD')[0].item.zh).toBe('金')
    const process = filterCandidates(categories, '印刷')
    expect(process.some(entry => entry.item.zh === '加印刷')).toBe(true)
    expect(filterCandidates(categories, '')).not.toHaveLength(0)
  })
})

describe('parseTokens / toggleToken', () => {
  it('仿珐琅+印刷 解析为 仿珐琅、加印刷', () => {
    const tokens = parseTokens('仿珐琅+印刷', categories)
    expect(tokens.map(token => token.zh)).toEqual(['仿珐琅', '加印刷'])
  })
  it('Logo+布纹 不被拆开', () => {
    const tokens = parseTokens('Logo+布纹', categories)
    expect(tokens).toHaveLength(1)
    expect(tokens[0]).toMatchObject({ zh: 'Logo+布纹', custom: false })
  })
  it('gold金 去重为 金', () => {
    const tokens = parseTokens('gold金', categories)
    expect(tokens).toHaveLength(1)
    expect(tokens[0].zh).toBe('金')
  })
  it('die struck soft enamel 解析为 冲压、烤漆', () => {
    const tokens = parseTokens('die struck soft enamel', categories)
    expect(tokens.map(token => token.zh)).toEqual(['冲压', '烤漆'])
  })
  it('别名歧义（橡胶帽）不归并为主词', () => {
    const tokens = parseTokens('Rubber Clutches橡胶帽', categories)
    expect(tokens.some(token => token.zh === '黑帽' || token.zh === '黄帽')).toBe(false)
    expect(tokens.every(token => token.custom)).toBe(true)
    expect(tokens.map(token => token.text).join('')).toContain('橡胶帽')
  })
  it('特殊要求X 保留为自定义', () => {
    expect(parseTokens('特殊要求X', categories)).toEqual([{ text: '特殊要求X', zh: null, custom: true, ambiguous: false }])
  })
  it('空串与纯分隔符返回空', () => {
    expect(parseTokens('', categories)).toEqual([])
    expect(parseTokens(' 、；+ ', categories)).toEqual([])
  })
  it('toggle 追加、取消、保留自定义、上限与长度', () => {
    expect(toggleToken('仿珐琅+印刷', '加波丽', categories).value).toBe('仿珐琅、加印刷、加波丽')
    const tokens = parseTokens('仿珐琅+印刷', categories)
    expect(toggleToken('仿珐琅+印刷', '加印刷', categories).value).toBe('仿珐琅')
    expect(toggleToken('特殊要求X', '烤漆', categories).value).toBe('特殊要求X、烤漆')
    expect(toggleToken('烤漆', '仿珐琅', categories, { maxTags: 1 }).error).toContain('最多选择')
    expect(toggleToken('烤漆、仿珐琅、加印刷、加波丽', '金', categories, { maxLength: 5 }).error).toContain('字段上限')
    expect(tokens.map(token => token.zh)).toEqual(['仿珐琅', '加印刷'])
  })
})

describe('尺寸 / 厚度 / 说明常用语', () => {
  it('applySizeDirection', () => {
    expect(applySizeDirection('', '圆')).toBe('圆 ')
    expect(applySizeDirection('上下 30mm', '圆')).toBe('圆 30mm')
    expect(applySizeDirection('35mm', '圆')).toBe('圆 35mm')
    expect(applySizeDirection('纵向标注1.5英寸；横向45.6mm', '圆')).toBe('圆 纵向标注1.5英寸；横向45.6mm')
    expect(applySizeDirection('圆 25mm', '上下')).toBe('上下 25mm')
  })
  it('formatThickness', () => {
    expect(formatThickness('1.2')).toBe('1.2 mm')
    expect(formatThickness('4-7mm')).toBe('4-7mm')
    expect(formatThickness('见图和说明')).toBe('见图和说明')
  })
  it('appendInstructions 去重与末尾分号', () => {
    expect(appendInstructions('', '出UPS')).toBe('出UPS')
    expect(appendInstructions('刻编号和网址', '刻编号和网址')).toBe('刻编号和网址')
    expect(appendInstructions('刻编号和网址', '出UPS')).toBe('刻编号和网址；出UPS')
    expect(appendInstructions('已有说明；', '出UPS')).toBe('已有说明；出UPS')
  })
})

describe('applyRouteChange 路线联动', () => {
  it('1 路线工艺替换保留其他词', () => {
    expect(applyRouteChange({ processRequirements: '烤漆、加波丽' }, 'craft', '仿珐琅')).toEqual({ processRequirements: '仿珐琅、加波丽' })
  })
  it('2 勾选需要印刷追加加印刷', () => {
    expect(applyRouteChange({ processRequirements: '仿珐琅' }, 'print', true)).toEqual({ processRequirements: '仿珐琅、加印刷' })
  })
  it('3 取消需要印刷移除加印刷', () => {
    expect(applyRouteChange({ processRequirements: '仿珐琅、加印刷' }, 'print', false)).toEqual({ processRequirements: '仿珐琅' })
  })
  it('4 路线材料整值覆盖', () => {
    expect(applyRouteChange({ materialDescription: '铜' }, 'material', '锌合金')).toEqual({ materialDescription: '锌合金' })
  })
  it('5 工艺为空时写入路线工艺', () => {
    expect(applyRouteChange({ processRequirements: '' }, 'craft', '烤漆')).toEqual({ processRequirements: '烤漆' })
  })
  it('6 英文旧文本不被材料联动改写', () => {
    expect(applyRouteChange({ processRequirements: 'die struck soft enamel', materialDescription: '' }, 'material', '铁')).toEqual({ materialDescription: '铁' })
  })
  it('7 两个工艺词歧义不改写', () => {
    expect(applyRouteChange({ processRequirements: '烤漆、仿珐琅' }, 'craft', '仿珐琅')).toEqual({})
  })
  it('8 已有加印刷时勾选不重复', () => {
    expect(applyRouteChange({ processRequirements: '仿珐琅、加印刷' }, 'print', true)).toEqual({})
  })
})

describe('loadOrderDict 缓存与降级', () => {
  it('成功缓存、失败返回 null、可失效', async () => {
    invalidateOrderDict()
    const fetcher = vi.fn(async () => ({ code: 200, data: { version: 'a', categories: [
      { code: 'process', name: '工艺', items: [{ zhName: '烤漆' }] }
    ] } }))
    const first = await loadOrderDict(fetcher)
    const second = await loadOrderDict(fetcher)
    expect(first.byCode.process.items[0].zh).toBe('烤漆')
    expect(second).toBe(first)
    expect(fetcher).toHaveBeenCalledTimes(1)
    invalidateOrderDict()
    await loadOrderDict(async () => { throw new Error('offline') })
    expect(await loadOrderDict(async () => { throw new Error('offline') })).toBeNull()
  })
  it('并发请求共享同一个 promise', async () => {
    invalidateOrderDict()
    let resolve
    const fetcher = vi.fn(() => new Promise(done => { resolve = done }))
    const a = loadOrderDict(fetcher)
    const b = loadOrderDict(fetcher)
    expect(fetcher).toHaveBeenCalledTimes(1)
    resolve({ code: 200, data: { categories: [{ code: 'process', name: '工艺', items: [{ zhName: '烤漆' }] }] } })
    expect(await a).toBe(await b)
  })
})
