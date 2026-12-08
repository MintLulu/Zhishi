const limit = 100

export async function runDeleteBatches(items, request, describeError = error => String(error)) {
  const results = []

  for (let start = 0; start < items.length; start += limit) {
    const batch = items.slice(start, start + limit)
    try {
      const response = await request(batch.map(item => item.id))
      const byId = new Map(Array.isArray(response?.items) ? response.items.map(item => [item.id, item]) : [])
      for (const item of batch) {
        results.push(byId.get(item.id) || {
          id: item.id,
          success: false,
          message: '服务器未返回此材料的删除结果',
        })
      }
    } catch (error) {
      let detail
      try { detail = describeError(error) } catch { detail = String(error) }
      for (const item of batch) {
        results.push({
          id: item.id,
          success: false,
          message: '本批次请求失败，未能确认删除结果：' + detail,
        })
      }
    }
  }

  return results
}
