import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { createSSRApp, h } from 'vue'
import { renderToString } from 'vue/server-renderer'
import CoatingBatch from '../../src/components/CoatingBatch.vue'
import PlatingActionSheet from '../../src/components/PlatingActionSheet.vue'
import PlatingReceipts from '../../src/components/PlatingReceipts.vue'
import StampingMaterialRouting from '../../src/components/StampingMaterialRouting.vue'
import InspectionWorkbench from '../../src/views/InspectionWorkbench.vue'
import MouldIntake from '../../src/views/MouldIntake.vue'
import Plating from '../../src/views/Plating.vue'

vi.mock('vue-router', () => ({ useRoute:() => ({ query:{ lane:'SHORTAGE' } }), useRouter:() => ({}) }))
vi.mock('../../src/router', () => ({ stampingTitle:() => '冲压品检' }))
vi.mock('../../src/session', () => ({ useSession:() => ({ user:{ userId:1 }, can:() => true }) }))
vi.mock('../../src/components/PlatingArtwork.vue', () => ({ default:() => null }))
vi.mock('../../src/components/StageHandoffWorkbench.vue', () => ({
  default:(_, { slots }) => slots.default?.({ enabled:false, visibleStages:[] })
}))
beforeEach(() => vi.stubGlobal('sessionStorage', { getItem:() => null }))
afterEach(() => vi.unstubAllGlobals())

// Render real templates with local form state, without mounting or sending requests.
function render(component, props, prepare) {
  const app = createSSRApp({ ...component, setup(props, context) {
    const state = component.setup(props, context)
    prepare(state)
    return state
  } }, props)
  const panel = { props:['modelValue'], setup:({ modelValue }, { slots }) => () =>
    modelValue && h('section', [slots.default?.(), slots.footer?.()]) }
  app.component('ElDrawer', panel)
  app.component('ElDialog', panel)
  app.component('ElButton', (_, { slots }) => h('button', slots.default?.()))
  return renderToString(app)
}

it('刻模无照片时解释报工限制，上传后消失，原报工待确认时仍可重试', async () => {
  const page = (slots, pending = false) => render(MouldIntake, {}, state => {
    state.matched.value = { orderNo:'TEST', hasArtwork:true, reviewArtworkCount:1, slots, legacyPhotos:[] }
    state.finishPending.value = pending
  })
  expect(await page([])).toMatch(/action-reason[^>]*>请先添加并上传至少一张刻模照片。<\/small>.*disabled[^>]*>确认报工/s)
  const uploaded = await page([{ slot:'upper', photoId:1 }])
  expect(uploaded).not.toContain('请先添加并上传至少一张刻模照片')
  expect(uploaded).toMatch(/<button(?![^>]*disabled)[^>]*>确认报工/)
  expect(uploaded).toContain('未绑定确认版黑白稿')
  expect(await page([], true)).toMatch(/<button(?![^>]*disabled)[^>]*>重试原报工/)
})

it('冲压品检需完成本批照片上传，包装品检和原记录重试不受此限制', async () => {
  const page = (packaging, pending = null) => render(InspectionWorkbench, { packaging, testCopy:true }, state => {
    state.orders.value = [{ workorderId:1, attemptNo:1, serialNo:12, quantity:10 }]
    state.selectedId.value = '1'
    state.drafts.set('1:1', { batchNo:'TEST', pending })
  })
  const stamp = await page(false)
  expect(stamp).toContain('当前只有这一单')
  expect(stamp).toMatch(/请先上传本批品检照片[^<]*<\/small>.*save-review[^>]*disabled/s)
  const packing = await page(true)
  expect(packing).not.toContain('请先上传本批品检照片')
  expect(packing).toMatch(/save-review(?![^>]*disabled)[^>]*>保存品检结果/)
  const retry = await page(false, { batchNo:'TEST' })
  expect(retry).toContain('上次结果待确认')
  expect(retry).toMatch(/save-review(?![^>]*disabled)[^>]*>重试保存/)
})

it('冲压未选材料组和计划件数超限分别提示，修正后解除归组限制', async () => {
  const page = (materialGroup, quantity) => render(StampingMaterialRouting, {}, state => {
    state.open.value = true
    state.rows.value = [{ workorderId:1, serialNo:23, plannedQuantity:12 }]
    state.drafts[1] = { materialGroup, quantity }
  })
  expect(await page('', 12)).toContain('请先选择材料组')
  expect(await page('IRON', 15)).toContain('超出上限 3 件')
  expect(await page('IRON', 12)).not.toContain('action-reason')
})

it('电镀交出人自签需其他人接手，服务端明确允许代签后提示消失', async () => {
  const page = (adminOverride, ready = true) => render(PlatingReceipts, { search:'' }, state => {
    state.open.value = true
    state.ready.value = ready
    state.rows.value = [{ handoffLineId:1, ownHandoff:true, adminOverride, quantity:12 }]
  })
  expect(await page(false)).toMatch(/disabled[^>]*>核对签收<\/button>.*action-reason[^>]*>本人不能签收/s)
  expect(await page(true, false)).toMatch(/disabled[^>]*>管理员代签收<\/button>.*正在核对签收列表/s)
  const authorized = await page(true)
  expect(authorized).toMatch(/<button(?![^>]*disabled)[^>]*>管理员代签收/)
  expect(authorized).not.toContain('action-reason')
})

it('异常实收上限取剩余可收数量和指定交接剩余量中的小值', async () => {
  const lot = { quantity:50, physicalQuantity:10, normalHandoffs:[{ handoffLineId:1, quantity:30, receivedQuantity:8 }] }
  const page = quantity => render(CoatingBatch, { lot, handoffLineId:1 }, state => {
    state.begin('receive')
    Object.assign(state.form, { quantity, location:'测试工位' })
  })
  expect(await page(27)).toContain('超出可登记数量 5 件')
  expect(await page(22)).not.toContain('action-reason')
})

it('电镀分批回货按本批数量提示超限，修正后可提交', async () => {
  const row = { lane:'RETURN', quantity:30, reviewVersion:'v1' }
  const page = qty => render(PlatingActionSheet, { row }, state => {
    state.split.value = true
    state.form.qty = qty
  })
  expect(await page(35)).toContain('超出本批可用数量 5 件')
  expect(await page(30)).not.toContain('action-reason')
})

it('电镀更正提交期间和断线待确认时在每笔操作旁显示原因，恢复后可以确认', async () => {
  const page = (posting, pending) => render(Plating, {}, state => {
    state.scopeReady.value = true
    state.tasksMode.value = false
    state.lane.value = 'CORRECTION'
    state.rows.value = [{ correctionId:1 }]
    state.posting.value = posting
    state.pendingAction.value = pending
  })
  expect(await page(true, {})).toMatch(/disabled[^>]*>确认并同步更正<\/button>\s*<small[^>]*action-reason[^>]*>正在提交电镀记录/)
  expect(await page(false, {})).toMatch(/disabled[^>]*>确认并同步更正<\/button>\s*<small[^>]*action-reason[^>]*>上次提交结果待确认/)
  expect(await page(false, null)).toMatch(/<button(?![^>]*disabled)[^>]*>确认并同步更正/)
})

it('核对上色批次时只锁定需核对镀层的接收入口', async () => {
  const page = nextStageName => render(Plating, {}, state => {
    state.scopeReady.value = true
    state.tasksMode.value = false
    state.lane.value = 'HANDOFF'
    state.coatingBusy.value = true
    state.rows.value = [{ canReceive:true, nextStageName, lines:[{ handoffLineId:1, quantity:8 }] }]
  })
  expect(await page('上色')).toMatch(/disabled[^>]*>确认接收实数<\/button>\s*<small[^>]*action-reason[^>]*>正在读取镀层批次/)
  expect(await page('包装')).toMatch(/<button(?![^>]*disabled)[^>]*>确认接收实数/)
})

it('旧版电镀回货指出实际超限行号和件数，保留未填写行不参与本次回货的规则', async () => {
  const page = quantity => render(Plating, {}, state => {
    state.openDialog('return', { lines:[{ pendingReturnQuantity:50, reviewVersion:'a' }, { pendingReturnQuantity:7, reviewVersion:'b' }] })
    state.form.lines[0].quantity = ''
    state.form.lines[1].quantity = quantity
  })
  expect(await page(8)).toContain('第 2 行，本次实收数量超出 1 件')
  expect(await page(7)).not.toContain('action-reason')
})

it('电镀质检按本次检验数量核对合计，未填判定和缺件时分别提示', async () => {
  const page = (qualifiedQuantity, rejectedQuantity, remark='色差') => render(Plating, {}, state => {
    state.openDialog('inspect', { lines:[{ pendingInspectionQuantity:40, returnLineId:1, reviewVersion:'v1' }] })
    Object.assign(state.form.lines[0], { quantity:25, qualifiedQuantity, rejectedQuantity, remark })
  })
  expect(await page('', '')).toContain('请填写不合格件数，无不良请填 0')
  expect(await page(18, 7, '')).toContain('请填写本批不合格原因')
  expect(await page(18, 2)).toContain('合计还差 5 件')
  expect(await page(18, 7)).not.toContain('action-reason')
})
