import { describe, expect, it } from 'vitest'
import { coloringRetryKey } from '../../src/coloring-retry'

// 上色作业重试键的回归测试。
//
// 背景：断网重试时前端复用同一个操作编号，服务端据此去重。如果重试键没有
// 区分同一路径下的不同目标，两条长度相同但内容不同的反馈会共用一个操作
// 编号，第二条会被服务端当成重放丢弃，业务上等于"反馈提交不上去"。
//
// 该测试同时锁定键的构成：用户、任务、路径和目标摘要，缺一不可。

function key(scope) {
  return coloringRetryKey({ userId: 2, jobId: 3, path: 'feedbacks', scope })
}

describe('coloring retry key', () => {
  it('keeps the user, the job and the path in the key', () => {
    const value = key('feedback:TO_NEXT:色差偏暗')
    expect(value.startsWith('coloring-v2:2:3:feedbacks')).toBe(true)
  })

  it('separates two messages of the same length', () => {
    // 早期实现用 content.length 作为目标，等长内容会共用一个操作编号。
    expect(key('feedback:TO_NEXT:色差偏暗')).not.toBe(key('feedback:TO_NEXT:色差偏亮'))
  })

  it('separates the same message in different directions', () => {
    expect(key('feedback:TO_NEXT:色差偏暗')).not.toBe(key('feedback:TO_PREVIOUS:色差偏暗'))
  })

  it('is stable for the same target so a retry reuses the operation id', () => {
    expect(key('feedback:TO_NEXT:色差偏暗')).toBe(key('feedback:TO_NEXT:色差偏暗'))
  })

  it('keeps the target out of the key so the text is not stored', () => {
    expect(key('feedback:TO_NEXT:色差偏暗')).not.toContain('色差偏暗')
  })

  it('separates different jobs and different paths', () => {
    const base = { userId: 2, jobId: 3, path: 'feedbacks', scope: 'x' }
    expect(coloringRetryKey(base)).not.toBe(coloringRetryKey({ ...base, jobId: 4 }))
    expect(coloringRetryKey(base)).not.toBe(coloringRetryKey({ ...base, path: 'sample-decision' }))
    expect(coloringRetryKey(base)).not.toBe(coloringRetryKey({ ...base, userId: 5 }))
  })

  it('allows an empty target for the paths that write one row', () => {
    expect(coloringRetryKey({ userId: 2, jobId: 3, path: 'reports' }))
      .toBe('coloring-v2:2:3:reports')
  })
})
