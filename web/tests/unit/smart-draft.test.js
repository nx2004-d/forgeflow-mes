import { it, expect, vi, afterEach } from 'vitest'
import { smartDraft } from '../../src/smart-draft'

afterEach(()=>vi.unstubAllGlobals())

it('保留手改数，隔离操作人和批次，写入失败时不恢复过期数',()=>{
  const values=new Map()
  const setItem=vi.fn((key,value)=>values.set(key,value))
  vi.stubGlobal('sessionStorage',{getItem:key=>values.get(key),setItem,removeItem:key=>values.delete(key)})
  const draft=smartDraft(17,'receive:9:1','original')
  expect(draft.save({quantity:16})).toBe(true)
  expect(smartDraft(18,'receive:9:1','original').read()).toBeNull()
  expect(smartDraft(17,'receive:9:2','original').read()).toBeNull()
  expect(smartDraft(17,'receive:9:1','new').read()).toEqual({changed:true,fields:{quantity:16}})
  setItem.mockImplementationOnce(()=>{throw new Error('storage full')})
  expect(draft.save({quantity:10})).toBe(false)
  expect(draft.warning).toContain('未能保存')
  expect(draft.read()).toBeNull()
})
