import { describe, expect, it, vi } from 'vitest'
import { createSSRApp, h } from 'vue'
import { renderToString } from 'vue/server-renderer'
import ColoringArtworkCell from '../../src/components/ColoringArtworkCell.vue'
import PrintingPhotoCapture from '../../src/views/PrintingPhotoCapture.vue'

vi.mock('../../src/session', () => ({ useSession: () => ({ can: () => false }) }))

function renderCapture(props) {
  const app = createSSRApp(PrintingPhotoCapture, props)
  app.component('ElButton', { render() { return h('button', this.$slots.default()) } })
  app.component('ElDialog', () => null)
  return renderToString(app)
}

describe('印刷与上色操作提示', () => {
  it('保存印刷照片前，先选生产类型，再要求选图', async () => {
    const noType = await renderCapture({})
    expect(noType).toContain('请先选择样品或大货。')
    expect(noType).not.toContain('请先拍照')
    const noPhoto = await renderCapture({ productionType: 'SAMPLE' })
    expect(noPhoto).toMatch(/<button[^>]*disabled[^>]*>保存照片<\/button>/)
    expect(noPhoto).toMatch(/class="action-reason[^"]*"[^>]*>请先拍照或从相册选择照片。/)
    expect(noPhoto).not.toContain('请先选择样品或大货。')
  })

  it('有待确认的报工时，拍照和保存共用实际原因，解除后不再显示', async () => {
    const blockedReason = '上次报工待确认，请点「重试原报工」。'
    const blocked = await renderCapture({ productionType: 'SAMPLE', captureBlocked: true, blockedReason })
    expect(blocked).toMatch(/<button[^>]*disabled[^>]*>拍照<\/button>/)
    expect(blocked.split(blockedReason)).toHaveLength(2)
    expect(blocked).not.toContain('请先拍照')
    const ready = await renderCapture({ productionType: 'SAMPLE' })
    expect(ready).not.toContain(blockedReason)
    expect(ready).not.toMatch(/<button[^>]*disabled[^>]*>拍照<\/button>/)
  })

  it('首次保存生产类型时，提示等待而非让工人重复选择', async () => {
    const saving = await renderCapture({ typeSaving: true, blockedReason: '正在保存生产类型，请稍候。' })
    expect(saving).toContain('正在保存生产类型，请稍候。')
    expect(saving).not.toContain('请先选择样品或大货。')
  })

  it('上色图稿只有在预览等待加载时显示红字，缺图时保持无图稿', async () => {
    const loading = await renderToString(createSSRApp(ColoringArtworkCell, { count: 1, tile: true }))
    expect(loading).toMatch(/<button[^>]*disabled[^>]*>[\s\S]*?<\/button><small[^>]*action-reason[^>]*>图稿加载中，请稍候。/)
    const empty = await renderToString(createSSRApp(ColoringArtworkCell, { count: 0, tile: true }))
    expect(empty).toContain('无图稿')
    expect(empty).not.toContain('请稍候')
  })
})
