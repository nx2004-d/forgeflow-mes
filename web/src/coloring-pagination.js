export async function loadColoringPage(pageNum, fetchPage, isCurrent) {
  // 任务完成后末页可能缩短，只自动纠正一次，避免接口持续返回错误页码时循环请求。
  for (let attempt = 0; attempt < 2; attempt++) {
    const { data } = await fetchPage(pageNum)
    if (!isCurrent()) return
    if (!Array.isArray(data?.rows) || !Number.isSafeInteger(data.total) || data.total < 0 ||
        !Number.isSafeInteger(data.pageSize) || data.pageSize < 1 || !Number.isSafeInteger(data.pageNum)) break
    const last = Math.max(1, Math.ceil(data.total / data.pageSize))
    pageNum = Math.min(pageNum, last)
    if (data.pageNum === pageNum) return data
  }
  throw new Error('上色任务分页异常，请重试。')
}
