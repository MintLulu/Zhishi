import assert from 'node:assert/strict'
import test from 'node:test'
import { runDeleteBatches } from '../src/components/delete-batches.mjs'

const items = count => Array.from({ length: count }, (_, index) => ({ id: `material-${index + 1}` }))
const successResponse = ids => ({ items: ids.map(id => ({ id, success: true, message: '删除成功' })) })

test('splits selections larger than 100 into sequential requests and retains all item results', async () => {
  const calls = []
  const results = await runDeleteBatches(items(205), async ids => {
    calls.push(ids)
    return successResponse(ids)
  }, error => String(error))

  assert.deepEqual(calls.map(batch => batch.length), [100, 100, 5])
  assert.equal(results.length, 205)
  assert.equal(new Set(results.map(result => result.id)).size, 205)
  assert.ok(results.every(result => result.success))
})

test('keeps failed-batch items and continues later batches while retaining successful per-item results', async () => {
  const calls = []
  const results = await runDeleteBatches(items(205), async ids => {
    calls.push(ids)
    if (calls.length === 2) throw new Error('temporary network error')
    return successResponse(ids)
  }, error => String(error))

  assert.deepEqual(calls.map(batch => batch.length), [100, 100, 5])
  assert.equal(results.length, 205)
  assert.equal(results.filter(result => result.success).length, 105)
  assert.equal(results.filter(result => !result.success).length, 100)
  assert.ok(results.slice(100, 200).every(result => result.message.includes('temporary network error')))
  assert.ok(results.slice(200).every(result => result.success))
})

test('marks selected items missing from an otherwise successful response as failed', async () => {
  const [first, second] = items(2)
  const results = await runDeleteBatches([first, second], async () => ({
    items: [{ id: first.id, success: true, message: '删除成功' }],
  }), error => String(error))

  assert.deepEqual(results, [
    { id: first.id, success: true, message: '删除成功' },
    { id: second.id, success: false, message: '服务器未返回此材料的删除结果' },
  ])
})
