import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'

const base = process.env.TEST_URL
const joinCode = process.env.TEST_CLASS_JOIN_CODE
assert.ok(base && joinCode, '请配置隔离测试库 TEST_URL（含 /api/v1）与 TEST_CLASS_JOIN_CODE')
async function request(path, method = 'GET', body, scope, expected = 200) {
  const response = await fetch(base + path, { method, headers: { 'Content-Type': 'application/json',
    ...(scope ? { Authorization: 'Bearer ' + scope.token, 'X-Class-Id': scope.classId } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body) })
  assert.equal(response.status, expected, `${method} ${path}: expected ${expected}, got ${response.status}`)
  return (await response.json()).data
}
async function student() {
  const account = 'fix_' + randomUUID().slice(0, 8)
  const password = 'Review-fixture-2026!'
  await request('/auth/register', 'POST', { account, password, displayName: '修复回归' }, undefined, 201)
  const auth = await request('/auth/login', 'POST', { account, password })
  const scope = { token: auth.accessToken, classId: '' }
  scope.classId = (await request('/classes/join', 'POST', { joinCode }, scope)).class.id
  return scope
}
const owner = await student(), other = await student()
const course = { id: randomUUID(), title: '幂等课程', description: '真实 MySQL 并发回归' }
const parallel = (path, payload) => Promise.all(Array.from({ length: 10 }, () => request(path, 'POST', payload, owner)))
assert.ok((await parallel('/library/courses', course)).every(item => item.id === course.id))
await request('/library/courses', 'POST', { ...course, title: '其他内容' }, owner, 409)
await request('/library/courses', 'POST', course, other, 409)
const chapter = { id: randomUUID(), title: '幂等章节' }
assert.ok((await parallel(`/library/courses/${course.id}/chapters`, chapter)).every(item => item.id === chapter.id))
const card = { id: randomUUID(), question: '什么是幂等？', answer: '相同请求重试不重复创建。' }
assert.ok((await parallel(`/library/chapters/${chapter.id}/cards`, card)).every(item => item.id === card.id))
await request(`/library/chapters/${chapter.id}/cards`, 'POST', { ...card, answer: '改写内容' }, owner, 409)
const secondCourse = await request('/library/courses', 'POST', { title: '另一个课程' }, owner)
const secondChapter = await request(`/library/courses/${secondCourse.id}/chapters`, 'POST', { title: '另一个章节' }, owner)
await request(`/library/chapters/${secondChapter.id}/cards`, 'POST', card, owner, 409)
const otherCourse = await request('/library/courses', 'POST', { title: '其他用户课程' }, other)
const otherChapter = await request(`/library/courses/${otherCourse.id}/chapters`, 'POST', { title: '其他用户章节' }, other)
await request(`/library/chapters/${otherChapter.id}/cards`, 'POST', card, other, 409)
const detail = await request(`/library/courses/${course.id}`, 'GET', undefined, owner)
assert.equal(detail.chapters.length, 1)
assert.equal(detail.chapters[0].cards.length, 1)
console.log('PASS MySQL concurrent course/chapter/card creates (10 requests each), payload conflicts and ownership isolation')

const material = await request('/materials', 'POST', { title: '导出补充正文回归', content: '缓存通过保存已有结果减少重复计算。', points: ['缓存的作用'] }, owner, 201)
const versionId = material.versionId
const id = randomUUID(), flow = 'F3_V02'
let record = await request('/recitations', 'POST', { id, versionId, mode: 'CHALLENGE', flow }, owner, 201)
record = await request(`/recitations/${id}/seal-first`, 'POST', { revision: record.revision, body: '', skipFirst: true }, owner)
const supplementBody = '缓存通过保存已有结果减少重复计算，例如保存查询结果。'
record = await request(`/recitations/${id}`, 'PATCH', { flow, revision: record.revision, supplementBody }, owner)
record = await request(`/recitations/${id}/evaluate`, 'POST', { flow, revision: record.revision }, owner)
const points = (await request(`/material-versions/${versionId}/knowledge-points`, 'GET', undefined, owner)).items
const assessment = await request(`/recitations/${id}/assessments`, 'PUT', { revision: record.revision, items: points.map(point => ({ knowledgePointId: point.id, result: 'MASTERED' })) }, owner)
await request(`/recitations/${id}/complete`, 'POST', { revision: assessment.revision }, owner)
const exported = (await request('/settings/export', 'GET', undefined, owner)).recitations.find(item => item.id === id)
assert.equal(exported.text, '')
assert.equal(exported.supplementBody, supplementBody)
assert.equal(exported.flow, flow)
assert.equal(exported.mode, 'CHALLENGE')
assert.equal(exported.challengeSealed, true)
assert.ok(!(await request('/settings/export', 'GET', undefined, other)).recitations.some(item => item.id === id))
console.log('PASS actual F3 skip-first completion exports both rounds and preserves owner privacy')
