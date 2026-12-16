#!/usr/bin/env node
/**
 * 显式本地演示数据填充脚本（绝不在 CI 或服务端启动时自动运行）。
 * 用法：先启动本机后端服务（如 start-local.bat 或 node scripts/dev.mjs），再执行：
 *   node scripts/seed-demo.mjs
 *
 * 严格通过真实 /api/v1 接口写入演示课程、材料、费曼复述前后对比、追问、闪卡、学习计划与圈子互动，
 * 幂等可重复执行，绝不输出任何密码或敏感环境变量。
 */
import crypto from 'node:crypto'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const rootDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')

function loadEnvFile(envPath) {
  const result = {}
  if (!fs.existsSync(envPath)) return result
  const text = fs.readFileSync(envPath, 'utf8').replace(/^\uFEFF/, '')
  for (const rawLine of text.split(/\r?\n/)) {
    const line = rawLine.trim()
    if (!line || line.startsWith('#')) continue
    const eq = line.indexOf('=')
    if (eq <= 0) continue
    const key = line.slice(0, eq).trim()
    let value = line.slice(eq + 1).trim()
    if ((value.startsWith('"') && value.endsWith('"')) || (value.startsWith("'") && value.endsWith("'"))) {
      value = value.slice(1, -1)
    }
    result[key] = value
  }
  return result
}

const fileEnv = loadEnvFile(path.join(rootDir, '.env'))
const env = (key, fallback = '') => process.env[key] ?? fileEnv[key] ?? fallback

const port = env('PORT', '8080')
const baseUrl = env('SEED_API_URL', `http://127.0.0.1:${port}/api/v1`).replace(/\/$/, '')
const joinCode = env('DEMO_JOIN_CODE').trim()
const adminAccount = env('DEMO_ADMIN_ACCOUNT').trim()
const adminPassword = env('DEMO_ADMIN_PASSWORD').trim()

const DEMO_STUDENTS = [
  { account: 'demo_student', password: 'DemoStudent2026!', displayName: '林知行' },
  { account: 'demo_peer', password: 'DemoPeer2026!', displayName: '陈思远' },
]

async function api(route, method = 'GET', body, token = '', classId = '') {
  const headers = { Accept: 'application/json' }
  if (token) headers.Authorization = `Bearer ${token}`
  if (classId) headers['X-Class-Id'] = classId
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const res = await fetch(baseUrl + route, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  if (res.status === 204) return undefined
  const json = await res.json().catch(() => ({}))
  if (!res.ok || (json && typeof json === 'object' && 'code' in json && json.code !== 'OK')) {
    const err = new Error(json?.message || `HTTP ${res.status} on ${method} ${route}`)
    err.status = res.status
    err.code = json?.code
    throw err
  }
  return json && typeof json === 'object' && 'data' in json ? json.data : json
}

async function loginOrRegisterStudent({ account, password, displayName }) {
  try {
    return await api('/auth/login', 'POST', { account, password })
  } catch {
    await api('/auth/register', 'POST', { account, password, displayName })
    return await api('/auth/login', 'POST', { account, password })
  }
}

async function ensureStudentClass(token) {
  if (joinCode) {
    return (await api('/classes/join', 'POST', { joinCode }, token)).class.id
  }
  const classes = await api('/classes/mine', 'GET', undefined, token)
  if (classes.length) return classes[0].class.id
  if (!joinCode) {
    throw new Error('请在 .env 中配置 DEMO_JOIN_CODE（如 DEMO_JOIN_CODE=ZHISHI-2026）后重启后端再执行填充脚本。')
  }
  const joined = await api('/classes/join', 'POST', { joinCode }, token)
  return joined.class.id
}

async function run() {
  console.log(`正在连接服务端 ${baseUrl} …`)
  await api('/health')

  // 1. Admin / Teacher class materials + announcement + assignment
  let adminToken = ''
  let classId = ''
  if (adminAccount && adminPassword) {
    try {
      const auth = await api('/auth/login', 'POST', { account: adminAccount, password: adminPassword })
      adminToken = auth.accessToken
      const adminClasses = await api('/admin/classes', 'GET', undefined, adminToken)
      classId = adminClasses[0]?.id || ''
      console.log(`✓ 已登录管理端账号（${adminAccount}）`)
    } catch (e) {
      console.log(`! 管理端账号登录跳过：${e.message}`)
    }
  }

  // 2. Demo students
  const studentAuth = await loginOrRegisterStudent(DEMO_STUDENTS[0])
  const peerAuth = await loginOrRegisterStudent(DEMO_STUDENTS[1])
  const studentClassId = await ensureStudentClass(studentAuth.accessToken)
  const peerClassId = await ensureStudentClass(peerAuth.accessToken)
  if (peerClassId !== studentClassId) throw new Error('演示学生未进入同一班级，请配置明确的 DEMO_JOIN_CODE。')
  classId = studentClassId
  console.log(`✓ 演示学生账号已就绪：${DEMO_STUDENTS[0].account} / ${DEMO_STUDENTS[1].account}`)

  // 3. Seed teacher class materials (idempotent by title)
  let stackMaterial
  let tcpMaterial
  const existingMaterials = await api(`/materials?archived=false&classId=${encodeURIComponent(classId)}&page=1&size=100`, 'GET', undefined, studentAuth.accessToken, classId)
  // Never publish or overwrite an existing private material, even when its title matches.
  const findMat = title => existingMaterials.items.find(m => m.title === title && m.visibility === 'CLASS' && m.parseStatus === 'READY')

  const matOwnerToken = adminToken || studentAuth.accessToken
  const matSource = adminToken ? 'TEACHER_CLASS' : 'STUDENT_PERSONAL'
  const matVisibility = 'CLASS' // The demo peer must be able to read the demonstration materials.

  stackMaterial = findMat('数据结构 · 栈与队列核心原理')
  if (!stackMaterial) {
    stackMaterial = await api('/materials', 'POST', {
      classId,
      sourceType: matSource,
      visibility: matVisibility,
      parseMode: 'MANUAL',
      title: '数据结构 · 栈与队列核心原理',
      course: '数据结构与算法',
      content: [
        '# 栈（Stack）与队列（Queue）',
        '',
        '## 核心定义',
        '- **栈** 是一种只允许在表尾（栈顶）进行插入和删除操作的线性表，遵循 **后进先出（LIFO）**。',
        '- **队列** 是一种只允许在一端插入（队尾）、另一端删除（队头）的线性表，遵循 **先进先出（FIFO）**。',
        '',
        '## 典型工程应用',
        '1. 函数调用栈与表达式求值、浏览器前进后退、编辑器撤销（Undo）。',
        '2. 广度优先搜索（BFS）、操作系统任务调度、消息队列削峰填谷。',
        '',
        '> 循环队列常通过 `(rear + 1) % capacity == front` 来区分队满与队空。',
      ].join('\n'),
      points: [
        '栈的后进先出（LIFO）定义与栈顶操作约束',
        '队列的先进先出（FIFO）与循环队列判满条件',
        '栈与队列在函数调用、撤销及任务调度中的典型应用',
      ],
    }, matOwnerToken, classId)
    console.log('✓ 已创建材料：数据结构 · 栈与队列核心原理')
  }

  tcpMaterial = findMat('计算机网络 · TCP 三次握手与拥塞控制')
  if (!tcpMaterial) {
    tcpMaterial = await api('/materials', 'POST', {
      classId,
      sourceType: matSource,
      visibility: matVisibility,
      parseMode: 'MANUAL',
      title: '计算机网络 · TCP 三次握手与拥塞控制',
      course: '计算机网络',
      content: [
        '# TCP 连接建立与拥塞控制',
        '',
        '## 为什么需要三次握手？',
        '- 确认双方的 **发送能力** 与 **接收能力** 均正常；',
        '- 防止历史滞留的旧 `SYN` 报文导致服务端误建立无效连接、浪费资源。',
        '',
        '## 拥塞控制四个阶段',
        '1. **慢启动**：拥塞窗口 `cwnd` 从 1 MSS 起步，每经过一个 RTT 翻倍增长。',
        '2. **拥塞避免**：超过门限 `ssthresh` 后改为线性增长（每 RTT +1）。',
        '3. **快重传与快恢复**：收到 3 个重复 ACK 时不必等超时，直接重传丢失报文段并减半窗口。',
      ].join('\n'),
      points: [
        'TCP 三次握手防止历史失效连接请求的原理',
        '慢启动与拥塞避免阶段 cwnd 的增长差异',
        '快重传与快恢复机制如何减少超时等待',
      ],
    }, matOwnerToken, classId)
    console.log('✓ 已创建材料：计算机网络 · TCP 三次握手与拥塞控制')
  }

  // 4. Seed Student Knowledge Library Courses + Notes + Flashcards (idempotent)
  const existingCourses = await api('/library/courses?archived=false', 'GET', undefined, studentAuth.accessToken, classId)
  if (!existingCourses.some(c => c.title === '数据结构与算法')) {
    const course = await api('/library/courses', 'POST', {
      title: '数据结构与算法',
      description: '配合费曼复述与 3D 闪卡巩固核心线性表、树与图考点。',
    }, studentAuth.accessToken, classId)
    const ch = await api(`/library/courses/${course.id}/chapters`, 'POST', { title: '第 1 章 · 栈、队列与哈希表' }, studentAuth.accessToken, classId)
    await api(`/library/chapters/${ch.id}/materials/${stackMaterial.id}`, 'PUT', undefined, studentAuth.accessToken, classId)
    await api(`/library/chapters/${ch.id}/notes`, 'POST', {
      title: '循环队列判满速记笔记',
      body: '## 两种经典判满方案\n1. **牺牲一个存储单元**：`(rear + 1) % N == front` 为队满，`rear == front` 为队空。\n2. **增加 `size` 计数变量**：`size == N` 为满，`size == 0` 为空，代码更直观不易写错。',
    }, studentAuth.accessToken, classId)

    const cards = [
      { question: '栈与队列最核心的顺序差异是什么？', answer: '- **栈（Stack）**：后进先出（`LIFO`），只在栈顶进出。\n- **队列（Queue）**：先进先出（`FIFO`），队尾入队、队头出队。' },
      { question: '循环队列牺牲一个单元时，队空与队满的判定条件分别是什么？', answer: '- 队空：`front == rear`\n- 队满：`(rear + 1) % capacity == front`' },
      { question: '为什么编辑器的「撤销（Undo）」适合用栈实现？', answer: '因为每次撤销总是先回退**最近一次**执行的操作，天然符合栈的后进先出（LIFO）特性。' },
      { question: '哈希冲突的两种常见解决方法是什么？', answer: '1. **链地址法（拉链法）**：同一哈希桶挂接链表或红黑树（如 Java `HashMap`）。\n2. **开放定址法**：按线性探测或二次探测寻找下一个空槽。' },
      { question: 'TCP 为什么不是两次握手而是三次握手？', answer: '为了防止网络中滞留的**旧 SYN 报文**突然到达服务端导致单方面建立无效连接，第三次 ACK 让客户端确认本次连接有效。' },
      { question: 'TCP 快重传的触发条件是什么？', answer: '发送方连续收到 **3 个冗余（重复）ACK** 时，立即重传对应丢失报文段，无需等待重传定时器超时。' },
    ]
    for (const card of cards) {
      await api(`/library/chapters/${ch.id}/cards`, 'POST', card, studentAuth.accessToken, classId)
    }
    console.log('✓ 已创建演示知识库课程、Markdown 笔记与 6 张闪卡')
  }

  // 5. Seed student keywords + before/after recitations + Socratic follow-up + cognitive diff
  const existingRecitations = await api(`/recitations?classId=${encodeURIComponent(classId)}`, 'GET', undefined, studentAuth.accessToken, classId)
  let completedRecitationId = existingRecitations.find(r => r.state === 'COMPLETE'
    && r.versionId === stackMaterial.versionId && !r.flow)?.id

  if (!completedRecitationId && stackMaterial) {
    const versionId = stackMaterial.versionId || stackMaterial.currentVersionId
    const kpRes = await api(`/material-versions/${versionId}/knowledge-points`, 'GET', undefined, studentAuth.accessToken, classId)
    const points = kpRes.items

    await api(`/material-versions/${versionId}/my-keywords`, 'PUT', {
      terms: ['后进先出', '循环队列', '撤销操作'],
    }, studentAuth.accessToken, classId)

    // Round 1: initial recitation (intentionally leaves point 2 MISSED and point 3 UNSURE)
    const r1Id = crypto.randomUUID()
    const r1 = await api('/recitations', 'POST', {
      id: r1Id,
      versionId,
      mode: 'HINT',
      body: '栈是后进先出的结构，数据从栈顶进出。队列是先进先出。',
    }, studentAuth.accessToken, classId)
    await api(`/recitations/${r1Id}/evaluate`, 'POST', { revision: r1.revision }, studentAuth.accessToken, classId)
    await api(`/recitations/${r1Id}/assessments`, 'PUT', {
      items: points.map((pt, idx) => ({
        knowledgePointId: pt.id,
        result: idx === 0 ? 'MASTERED' : idx === 1 ? 'MISSED' : 'UNSURE',
      })),
    }, studentAuth.accessToken, classId)
    await api(`/recitations/${r1Id}/complete`, 'POST', undefined, studentAuth.accessToken, classId)

    // Answer first Socratic follow-up on Round 1
    const followUps = await api(`/recitations/${r1Id}/follow-up`, 'GET', undefined, studentAuth.accessToken, classId)
    if (followUps[0]) {
      await api(`/recitations/${r1Id}/follow-up/${followUps[0].key}`, 'PUT', {
        answer: '例如在文本编辑器中连续输入三段内容，按下撤销操作时必须先弹出最后输入的那一段，这就是典型的后进先出。',
      }, studentAuth.accessToken, classId)
    }

    // Round 2: linked review recitation -> shows real Cognitive Evolution Diff!
    const reviews = await api('/reviews', 'GET', undefined, studentAuth.accessToken, classId)
    const targetReview = reviews.find(rv => rv.state === 'PENDING')
    if (targetReview) {
      const r2Id = crypto.randomUUID()
      const r2 = await api('/recitations', 'POST', {
        id: r2Id,
        versionId,
        mode: 'HINT',
        reviewId: targetReview.id,
        body: '栈是一种只允许在栈顶插入和删除的线性表，因此严格遵循后进先出原则。之所以在工程中使用循环队列，是因为普通顺序队列出队后会产生假溢出，用 (rear+1)%N == front 即可高效区分队满与队空。例如文本编辑器的撤销操作通过栈保存历史快照，而操作系统任务调度则用队列保证公平排队。',
      }, studentAuth.accessToken, classId)
      await api(`/recitations/${r2Id}/evaluate`, 'POST', { revision: r2.revision }, studentAuth.accessToken, classId)
      await api(`/recitations/${r2Id}/assessments`, 'PUT', {
        items: points.map((pt, idx) => ({
          knowledgePointId: pt.id,
          result: idx === 2 ? 'UNSURE' : 'MASTERED',
        })),
      }, studentAuth.accessToken, classId)
      await api(`/recitations/${r2Id}/complete`, 'POST', undefined, studentAuth.accessToken, classId)
      completedRecitationId = r2Id
    } else {
      completedRecitationId = r1Id
    }
    console.log('✓ 已生成 2 轮费曼复述（含追问答案与前后认知进化 Diff）')
  }

  // 6. Seed peer student recitation so Teacher Cockpit has multi-student aggregated data
  const peerRecitations = await api(`/recitations?classId=${encodeURIComponent(classId)}`, 'GET', undefined, peerAuth.accessToken, classId)
  if (!peerRecitations.length && stackMaterial) {
    const versionId = stackMaterial.versionId || stackMaterial.currentVersionId
    const kpRes = await api(`/material-versions/${versionId}/knowledge-points`, 'GET', undefined, peerAuth.accessToken, classId)
    const rPeerId = crypto.randomUUID()
    const rPeer = await api('/recitations', 'POST', {
      id: rPeerId,
      versionId,
      mode: 'CHALLENGE',
      body: '栈只能在栈顶增删元素，队列在队尾入队队头出队，但循环队列的边界条件我还不太熟。',
    }, peerAuth.accessToken, classId)
    await api(`/recitations/${rPeerId}/evaluate`, 'POST', { revision: rPeer.revision }, peerAuth.accessToken, classId)
    await api(`/recitations/${rPeerId}/assessments`, 'PUT', {
      items: kpRes.items.map((pt, idx) => ({
        knowledgePointId: pt.id,
        result: idx === 0 ? 'MASTERED' : 'MISSED',
      })),
    }, peerAuth.accessToken, classId)
    await api(`/recitations/${rPeerId}/complete`, 'POST', undefined, peerAuth.accessToken, classId)
    console.log('✓ 已生成同学复述样本（教师端学情驾驶舱将展示多人聚合掌握分布）')
  }

  // 7. Seed Learning Plan tasks
  const plan = await api('/learning-plan', 'GET', undefined, studentAuth.accessToken, classId)
  {
    const dueDate = new Date(Date.now() + 3 * 86400000).toISOString().slice(0, 10)
    const taskTitle = '完成《栈与队列》费曼复述并刷完 6 张闪卡'
    const mainTask = plan.tasks.find(task => task.title === taskTitle && !task.parentId) || await api('/learning-plan', 'POST', {
      id: crypto.randomUUID(),
      title: taskTitle,
      kind: 'TASK',
      priority: 'HIGH',
      due: dueDate,
    }, studentAuth.accessToken, classId)
    if (!plan.tasks.some(task => task.parentId === mainTask.id && task.title === '整理循环队列判满条件的两种写法')) await api('/learning-plan', 'POST', {
      id: crypto.randomUUID(),
      title: '整理循环队列判满条件的两种写法',
      kind: 'TASK',
      priority: 'NORMAL',
      parentId: mainTask.id,
    }, studentAuth.accessToken, classId)
    console.log('✓ 已创建演示学习计划与子任务')
  }

  // 8. Seed Learning Circle post + peer comment & like
  const posts = await api('/posts?mine=true', 'GET', undefined, studentAuth.accessToken, classId)
  if (!posts.length && completedRecitationId) {
    const postId = crypto.randomUUID()
    await api('/posts', 'POST', {
      id: postId,
      kind: 'RECITATION',
      recordId: completedRecitationId,
      course: '数据结构与算法',
      resultCard: '完成《数据结构 · 栈与队列核心原理》费曼复述与自评 · V1',
      text: '第二轮复述把循环队列防止假溢出的 `(rear+1)%N == front` 和编辑器撤销案例都讲顺了！对比第一次复述明显更有条理。',
      tags: ['数据结构', '费曼复述', '循环队列'],
      images: [],
    }, studentAuth.accessToken, classId)

    await api(`/posts/${postId}/likes`, 'PUT', { enabled: true }, peerAuth.accessToken, classId)
    await api(`/posts/${postId}/comments`, 'POST', {
      id: crypto.randomUUID(),
      text: '这个“假溢出”的例子讲得很清晰！我刚才也在循环队列判满那里卡住了，收藏参考一下。',
    }, peerAuth.accessToken, classId)
    console.log('✓ 已发布学习圈战报贴并生成同学点赞与评论通知')
  }

  // 9. Seed Teacher Announcement if admin available
  if (adminToken) {
    const announcements = await api('/admin/announcements', 'GET', undefined, adminToken, classId)
    if (Array.isArray(announcements) && !announcements.length) {
      await api('/admin/announcements', 'POST', {
        id: crypto.randomUUID(),
        title: '本周学习任务：完成《栈与队列》费曼自评与闪卡巩固',
        body: '请同学们先通读课程材料，合上资料独立复述并如实自评；遗漏或存疑的知识点建议一键转为闪卡反复刷熟。',
      }, adminToken, classId)
      console.log('✓ 已发布 1 条班级示范公告')
    }
  }

  console.log('\n🎉 本地演示数据填充完成！')
  console.log('   学生演示账号：demo_student（林知行）')
  console.log('   同学演示账号：demo_peer（陈思远）')
  if (adminAccount) console.log(`   管理端账号：  ${adminAccount}（使用 .env 中配置的密码）`)
  console.log('   打开学生端 http://localhost:5173 与管理端 http://localhost:5174/admin/ 即可体验完整成品效果。')
}

run().catch(err => {
  console.error('✗ 演示数据填充失败：', err.message)
  process.exit(1)
})
