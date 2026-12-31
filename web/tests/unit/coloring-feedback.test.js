import { describe, expect, it } from 'vitest'
import { feedbackStageLabel, feedbackTargets } from '../../src/coloring-feedback'

const stages = (...codes) => codes.map(code => ({ workshop_code: code, workshop_name: '工序 ' + code }))

describe('上色反馈工序', () => {
  it('按本单上色段的首尾划分前后工序，保持路线顺序', () => {
    const rows = stages('A', 'B', 'FORGEFLOW-N011', 'FORGEFLOW-N013', 'FORGEFLOW-N014', 'C', 'D')
    expect(feedbackTargets(rows, 'TO_PREVIOUS')).toEqual(stages('A', 'B'))
    expect(feedbackTargets(rows, 'TO_NEXT')).toEqual(stages('C', 'D'))
  })

  it('只经过部分上色节点时使用实际边界，无后续工序时返回空列表', () => {
    const rows = stages('A', 'FORGEFLOW-N013')
    expect(feedbackTargets(rows, 'TO_PREVIOUS')).toEqual(stages('A'))
    expect(feedbackTargets(rows, 'TO_NEXT')).toEqual([])
  })

  it('没有上色段时保留现有选项，空路线不添加选项', () => {
    expect(feedbackTargets(stages('A', 'B'), 'TO_NEXT')).toEqual(stages('A', 'B'))
    expect(feedbackTargets([], 'TO_PREVIOUS')).toEqual([])
  })

  it('历史反馈优先显示工序名，找不到时保留原代码', () => {
    const rows = stages('A')
    expect(feedbackStageLabel(rows, 'A')).toBe('工序 A')
    expect(feedbackStageLabel(rows, 'B')).toBe('B')
    expect(feedbackStageLabel(rows, null)).toBe('')
  })
})
