import { describe, it, expect, vi } from 'vitest'
import { uuidV4 } from '../../src/uuid'

describe('uuidV4', () => {
  it('uses getRandomValues and sets UUID v4 version and variant bits', () => {
    const fill = vi.spyOn(globalThis.crypto, 'getRandomValues').mockImplementation(bytes => { bytes.fill(255); return bytes })
    expect(uuidV4()).toBe('ffffffff-ffff-4fff-bfff-ffffffffffff')
    expect(fill).toHaveBeenCalledOnce()
    fill.mockRestore()
  })
  it('fails closed if cryptographic randomness is unavailable', () => {
    const fill = vi.spyOn(globalThis.crypto, 'getRandomValues').mockImplementation(() => { throw new Error('unavailable') })
    expect(() => uuidV4()).toThrow('unavailable')
    fill.mockRestore()
  })
})
