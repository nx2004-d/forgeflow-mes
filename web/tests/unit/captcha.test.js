import { it, expect } from 'vitest'
import { isCaptchaEnabled } from '../../src/api'
it('honors the Java captchaOnOff contract and legacy aliases', () => {
  expect(isCaptchaEnabled({captchaOnOff:false})).toBe(false)
  expect(isCaptchaEnabled({captchaOnOff:true})).toBe(true)
  expect(isCaptchaEnabled({captchaEnabled:false})).toBe(false)
  expect(isCaptchaEnabled({captchaOnOff:true,captchaEnabled:false})).toBe(true)
  expect(isCaptchaEnabled({})).toBe(true)
})
