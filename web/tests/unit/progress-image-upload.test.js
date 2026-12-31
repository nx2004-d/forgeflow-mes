import { describe, expect, it } from 'vitest'
import { isSupportedProgressImage } from '../../src/progress-image-upload'

describe('progress image upload validation', () => {
  it('accepts PNG and JPEG images up to 10 MB', () => {
    expect(isSupportedProgressImage({ type: 'image/png', size: 10 * 1024 * 1024 })).toBe(true)
    expect(isSupportedProgressImage({ type: 'image/jpeg', size: 1 })).toBe(true)
  })

  it('rejects other types and oversized files', () => {
    expect(isSupportedProgressImage({ type: 'image/gif', size: 1 })).toBe(false)
    expect(isSupportedProgressImage({ type: 'image/png', size: 10 * 1024 * 1024 + 1 })).toBe(false)
  })
})
