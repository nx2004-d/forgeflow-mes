import { expect, it, vi } from 'vitest'
import { loadColoringPage } from '../../src/coloring-pagination'

const current = () => true
const reply = (pageNum, total = 25) => ({ data: { rows: [], pageNum, pageSize: 12, total } })

it('末页缩短只补读一次，接口已纠正时直接使用', async () => {
  const fetch = vi.fn(reply)
  expect(await loadColoringPage(9, fetch, current)).toEqual(reply(3).data)
  expect(fetch.mock.calls).toEqual([[9], [3]])
  const empty = vi.fn(() => reply(1, 0))
  expect(await loadColoringPage(9, empty, current)).toEqual(reply(1, 0).data)
  expect(empty).toHaveBeenCalledTimes(1)
})

it('接口持续返回错误页码时停止请求', async () => {
  const fetch = vi.fn(() => reply(2, 1))
  await expect(loadColoringPage(1, fetch, current)).rejects.toThrow('分页异常')
  expect(fetch.mock.calls).toEqual([[1], [1]])
})

it.each([{ total: -1 }, { pageSize: 0 }, { pageNum: 1.2 }, { rows: null }])('拒绝损坏的分页数据 %j', async fields => {
  const fetch = vi.fn(() => ({ data: { ...reply(1).data, ...fields } }))
  await expect(loadColoringPage(1, fetch, current)).rejects.toThrow('分页异常')
  expect(fetch).toHaveBeenCalledTimes(1)
})

it('切换筛选后丢弃旧请求，不再为旧筛选补读', async () => {
  const fetch = vi.fn(reply)
  expect(await loadColoringPage(9, fetch, () => false)).toBeUndefined()
  expect(fetch).toHaveBeenCalledTimes(1)
})
