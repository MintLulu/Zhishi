import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'

const base = process.env.TEST_URL
const account = process.env.TEST_ADMIN_ACCOUNT
const password = process.env.TEST_ADMIN_PASSWORD
const joinCode = process.env.TEST_CLASS_JOIN_CODE
assert.ok(base && account && password && joinCode, '请配置隔离测试库的 TEST_URL、TEST_ADMIN_ACCOUNT、TEST_ADMIN_PASSWORD、TEST_CLASS_JOIN_CODE')

async function api(path, method = 'GET', data, token = '', classId = '') {
  const response = await fetch(base + path, { method, headers: { 'Content-Type': 'application/json',
    ...(token ? { Authorization: 'Bearer ' + token } : {}), ...(classId ? { 'X-Class-Id': classId } : {}) },
    body: data === undefined ? undefined : JSON.stringify(data) })
  assert.ok(response.ok, `${method} ${path}: ${response.status}`)
  return (await response.json()).data
}
async function seed(withAdmin = true) {
  const child = spawn(process.execPath, ['scripts/seed-demo.mjs'], { env: { ...process.env,
    SEED_API_URL: base, DEMO_ADMIN_ACCOUNT: withAdmin ? account : '', DEMO_ADMIN_PASSWORD: withAdmin ? password : '', DEMO_JOIN_CODE: joinCode },
    stdio: ['ignore', 'pipe', 'pipe'] })
  let output = ''
  child.stdout.on('data', data => { output += data })
  child.stderr.on('data', data => { output += data })
  const code = await new Promise((resolve, reject) => { child.on('error', reject); child.on('close', resolve) })
  assert.equal(code, 0, output.replaceAll(password, '[hidden]'))
  assert.ok(!output.includes(password), '日志不得输出管理员密码')
}
async function snapshot() {
  const token = (await api('/auth/login', 'POST', { account: 'demo_student', password: 'DemoStudent2026!' })).accessToken
  const classId = (await api('/classes/join', 'POST', { joinCode }, token)).class.id
  const tasks = (await api('/learning-plan', 'GET', undefined, token, classId)).tasks
  const main = tasks.find(task => task.title === '完成《栈与队列》费曼复述并刷完 6 张闪卡')
  assert.ok(main, '必须生成主任务')
  assert.ok(tasks.some(task => task.parentId === main.id), '必须生成子任务')
  const posts = await api('/posts?mine=true', 'GET', undefined, token, classId)
  assert.ok(posts.length, '必须生成成果')
  const comments = (await api('/posts/' + posts[0].id, 'GET', undefined, token, classId)).comments
  assert.ok(comments.length, '必须生成同伴评论')
  const admin = (await api('/auth/login', 'POST', { account, password })).accessToken
  const announcements = await api('/admin/announcements', 'GET', undefined, admin, classId)
  assert.ok(announcements.length, '必须实际生成公告')
  const courses = await api('/library/courses', 'GET', undefined, token, classId)
  const details = await Promise.all(courses.map(course => api('/library/courses/' + course.id, 'GET', undefined, token, classId)))
  const cardIds = details.flatMap(course => course.chapters.flatMap(chapter => chapter.cards.map(card => card.id))).sort()
  assert.ok(cardIds.length >= 6, '必须生成演示闪卡')
  const materials = await api('/materials?size=100', 'GET', undefined, token, classId)
  const recitations = await api('/recitations', 'GET', undefined, token, classId)
  return { taskIds: tasks.map(task => task.id).sort(), postIds: posts.map(post => post.id).sort(),
    commentIds: comments.map(comment => comment.id).sort(), announcementIds: announcements.map(item => item.id).sort(),
    materialIds: materials.items.map(item => item.id).sort(), recitationIds: recitations.map(item => item.id).sort(), cardIds }
}
await seed()
const studentToken = (await api('/auth/login', 'POST', { account: 'demo_student', password: 'DemoStudent2026!' })).accessToken
const studentClass = (await api('/classes/join', 'POST', { joinCode }, studentToken)).class.id
const privateMaterial = await api('/materials', 'POST', {
  title: '数据结构 · 栈与队列核心原理', content: '此处是同名私人学习材料，演示脚本不得公开或覆盖。', points: ['私人知识点'],
}, studentToken, studentClass)
const first = await snapshot()
await seed(false)
assert.deepEqual(await snapshot(), first, '重复填充不得重复创建任务、成果、评论、公告或闪卡')
assert.equal((await api('/materials/' + privateMaterial.id, 'GET', undefined, studentToken, studentClass)).visibility, 'OWNER_AND_TEACHERS')
console.log('Demo seed: real API full flow and repeat-run idempotency passed.')
