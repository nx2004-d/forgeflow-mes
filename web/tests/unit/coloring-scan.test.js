import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest'
import { startCameraScan, stopCameraScan } from '../../src/coloring-scan'

// 摄像头扫码的回归测试。
//
// 背景：扫码面板用 v-if="scanning" 渲染 <video>，点击「扫码」时元素尚未挂载，
// 早期实现直接取模板 ref 的值，导致 videoEl 为 null 而抛
// "Cannot set properties of null (setting 'srcObject')"，真机上扫码按钮必然失败。
// 现在 startCameraScan 接受元素、模板 ref 或 getter，并在 getUserMedia 之后才解析元素。
//
// 该测试跑在 node 环境，没有 document，这里注入最小可用的 canvas stub。

function createVideoElement() {
  return {
    srcObject: null,
    videoWidth: 640,
    videoHeight: 480,
    play: vi.fn().mockResolvedValue(undefined),
  }
}

function installDocumentStub() {
  const context = {
    drawImage: vi.fn(),
    getImageData: vi.fn(() => ({ data: new Uint8ClampedArray(4) })),
  }
  globalThis.document = {
    createElement: vi.fn(() => ({
      width: 0,
      height: 0,
      getContext: vi.fn(() => context),
    })),
  }
  globalThis.requestAnimationFrame = vi.fn(() => 1)
  globalThis.cancelAnimationFrame = vi.fn()
  return context
}

describe('coloring camera scan', () => {
  let fakeStream
  let stopTrack

  beforeEach(() => {
    stopTrack = vi.fn()
    fakeStream = {
      getTracks: () => [{ stop: stopTrack }],
    }
    navigator.mediaDevices = {
      getUserMedia: vi.fn().mockResolvedValue(fakeStream),
    }
    installDocumentStub()
    // jsQR 是动态导入，这里替换为无副作用实现。
    vi.mock('jsqr', () => ({
      default: () => null,
    }))
  })

  afterEach(() => {
    stopCameraScan()
    delete navigator.mediaDevices
    delete globalThis.document
    delete globalThis.requestAnimationFrame
    delete globalThis.cancelAnimationFrame
  })

  it('resolves the video element from a getter once the stream is ready', async () => {
    const video = createVideoElement()
    const getVideo = vi.fn(() => video)

    await startCameraScan(getVideo, () => {})

    expect(video.srcObject).toBe(fakeStream)
    expect(video.play).toHaveBeenCalled()
  })

  it('resolves the video element from a template ref', async () => {
    const video = createVideoElement()

    await startCameraScan({ value: video }, () => {})

    expect(video.srcObject).toBe(fakeStream)
  })

  it('resolves the video element passed directly', async () => {
    const video = createVideoElement()

    await startCameraScan(video, () => {})

    expect(video.srcObject).toBe(fakeStream)
  })

  it('releases the camera when frame extraction fails and returns no candidate',async()=>{
    const context=installDocumentStub()
    context.getImageData.mockImplementation(()=>{ throw new Error('frame unavailable') })
    const result=vi.fn(), onError=vi.fn()
    await startCameraScan(createVideoElement(),result,{onError})
    globalThis.requestAnimationFrame.mock.calls[0][0](300)
    expect(result).not.toHaveBeenCalled()
    expect(onError.mock.calls[0][0].message).toBe('frame unavailable')
    expect(stopTrack).toHaveBeenCalledOnce()
  })

  it('reports a clear message when the video element is still missing', async () => {
    await expect(startCameraScan(() => null, () => {})).rejects.toThrow(/摄像头预览未就绪/)

    // 解析失败时必须释放已申请的摄像头，否则会一直占用设备。
    expect(stopTrack).toHaveBeenCalled()
  })
})
