import { expect, test } from 'vitest'
import { formatMinute } from '../../src/format-minute.js'

test('signed handoffs and UTC shipping closures show the same minute in Shanghai', () => {
  const signedAt = '2026-12-14T01:28:30Z'
  const closedAt = '2026-12-14T01:28:58Z'
  expect(formatMinute(signedAt)).toBe('2026-12-14 09:28')
  expect(formatMinute(signedAt)).toBe(formatMinute(closedAt))
})

test('handoff display rolls UTC dates forward and preserves local wall times', () => {
  expect(formatMinute('2026-12-13T16:01:00Z')).toBe('2026-12-14 00:01')
  expect(formatMinute('2026-12-14T00:01:00+08:00')).toBe('2026-12-14 00:01')
  expect(formatMinute('2026-12-14 00:01:00')).toBe('2026-12-14 00:01')
  expect(formatMinute(null)).toBe('—')
})
