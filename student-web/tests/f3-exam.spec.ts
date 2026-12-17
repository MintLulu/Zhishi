import { expect, test, type Page } from '@playwright/test'

type PointState = 'PENDING' | 'ASKED' | 'ANSWERED' | 'SKIPPED'
type Point = { seq: number; state: PointState; materialTitle: string; pointText?: string; aiResult: string | null; aiReason: string | null; aiConfidence: string | null; aiEvidence: number[]; finalResult: string | null }
type Session = { id: string; courseId: string; courseTitle: string; state: string; pointCount: number; done: number; updated: string; revision: number; currentSeq: number | null; truncated: boolean; aiSource: null; failure: string | null; points: Point[] }

function point(seq: number, state: PointState, text = '知识点' + seq): Point {
  return { seq, state, materialTitle: '材料', pointText: state === 'PENDING' || state === 'ASKED' ? undefined : text,
    aiResult: null, aiReason: null, aiConfidence: null, aiEvidence: [], finalResult: null }
}

async function setup(page: Page, initial: Session, behavior: { evaluate?: (session: Session) => Session } = {}) {
  const calls: string[] = []
  let session = JSON.parse(JSON.stringify(initial)) as Session
  await page.addInitScript(() => sessionStorage.setItem('zhishi.student.access', 'synthetic-exam-test-token'))
  await page.route('**/api/v1/**', async route => {
    const url = new URL(route.request().url())
    const name = url.pathname.slice('/api/v1'.length)
    const method = route.request().method()
    if (method !== 'GET') calls.push(method + ' ' + name)
    let data: unknown = {}
    if (name === '/users/me') data = { id: 'student-one', account: 'fixture', displayName: '测试学员', role: 'STUDENT', status: 'ACTIVE' }
    else if (name === '/classes/mine') data = []
    else if (name === `/exam-sessions/${session.id}/messages`) data = { items: [], hasMore: false }
    else if (name === `/exam-sessions/${session.id}/turns`) {
      // 最后一题作答后进入 ENDED，供自动评估测试使用
      session = { ...session, state: 'ENDED', currentSeq: null, revision: session.revision + 1,
        points: session.points.map(p => p.seq === 1 ? { ...p, state: 'ANSWERED' as PointState, pointText: '知识点1' } : p) }
      data = { messages: [], session }
    }
    else if (name === `/exam-sessions/${session.id}/end`) {
      session = { ...session, state: 'ENDED', currentSeq: null, revision: session.revision + 1 }
      data = session
    }
    else if (name === `/exam-sessions/${session.id}/evaluate`) {
      session = behavior.evaluate ? behavior.evaluate(session) : { ...session, state: 'EVALUATING', revision: session.revision + 1 }
      data = session
    }
    else if (name === `/exam-sessions/${session.id}/confirm`) {
      const body = route.request().postDataJSON()
      session = { ...session, state: 'COMPLETED', revision: session.revision + 1,
        points: session.points.map(p => ({ ...p, finalResult: body.items.find((i: any) => i.seq === p.seq)?.result ?? p.finalResult })) }
      data = session
    }
    else if (name === `/exam-sessions/${session.id}`) data = session
    await route.fulfill({ json: { code: 'OK', message: '', data } })
  })
  await page.goto('/#recite?exam=' + session.id)
  return calls
}

function session(partial: Partial<Session>): Session {
  return { id: '11111111-1111-1111-1111-111111111111', courseId: 'course-one', courseTitle: '计算机网络', state: 'ENDED', pointCount: 3,
    done: 2, updated: '2026-12-15T00:00:00Z', revision: 5, currentSeq: null, truncated: false, aiSource: null,
    failure: null, points: [point(1, 'ANSWERED'), point(2, 'SKIPPED'), point(3, 'PENDING')], ...partial }
}

test('课程备考进入 ENDED 自动评估一次，默认采用 AI 建议且只提交已问知识点', async ({page}) => {
  const calls = await setup(page, session({}), { evaluate: s => ({
    ...s, state: 'EVALUATING', revision: s.revision + 1,
    points: s.points.map(p => p.seq === 1 ? { ...p, aiResult: 'MASTERED', aiReason: '回答完整', aiConfidence: 'HIGH', aiEvidence: [] }
      : p.seq === 2 ? { ...p, aiResult: 'MISSED', aiReason: '本题选择了跳过，没有作答。', aiConfidence: 'HIGH', aiEvidence: [] } : p),
  }) })
  await expect.poll(() => calls.filter(call => call === 'POST /exam-sessions/11111111-1111-1111-1111-111111111111/evaluate')).toHaveLength(1)
  await expect(page.getByText('回答完整')).toBeVisible()
  await expect(page.getByText('本题选择了跳过，没有作答。')).toBeVisible()
  const first = page.locator('.assessment-card').nth(0)
  await expect(first.getByRole('button', { name: '已掌握', exact: true })).toHaveClass(/chosen/)
  await first.getByRole('button', { name: '存疑', exact: true }).click()
  await page.getByRole('button', { name: '确认最终结果' }).click()
  await expect.poll(() => calls.filter(call => call === 'POST /exam-sessions/11111111-1111-1111-1111-111111111111/confirm')).toHaveLength(1)
  await expect(page.getByText('已确认。最终结果已写入复习计划和薄弱点。')).toBeVisible()
  expect(calls.filter(call => call === 'POST /exam-sessions/11111111-1111-1111-1111-111111111111/evaluate')).toHaveLength(1)
})

test('课程备考点击结束备考后自动触发评估', async ({page}) => {
  const calls = await setup(page, session({ state: 'IN_PROGRESS', currentSeq: 2, done: 1,
    points: [point(1, 'ANSWERED'), point(2, 'ASKED'), point(3, 'PENDING')] }), { evaluate: s => ({
    ...s, state: 'EVALUATING', revision: s.revision + 1,
    points: s.points.map(p => p.seq === 1 ? { ...p, aiResult: 'UNSURE', aiReason: '证据不足', aiConfidence: 'LOW', aiEvidence: [] } : p),
  }) })
  await page.getByRole('button', { name: /结束备考/ }).click()
  await expect.poll(() => calls).toEqual(['POST /exam-sessions/11111111-1111-1111-1111-111111111111/end', 'POST /exam-sessions/11111111-1111-1111-1111-111111111111/evaluate'])
  await expect(page.getByText('证据不足')).toBeVisible()
  await expect(page.locator('.assessment-card')).toHaveCount(3)
  await expect(page.getByText('本次没有可评估知识点')).toHaveCount(0)
})

test('课程备考结束时可评估点为 0 不自动评估并提示', async ({page}) => {
  const calls = await setup(page, session({ done: 0, currentSeq: null,
    points: [point(1, 'PENDING'), point(2, 'PENDING'), point(3, 'PENDING')] }))
  await expect(page.getByText('本次没有可评估知识点')).toBeVisible()
  await expect(page.getByRole('button', { name: '删除' })).toBeVisible()
  await page.waitForTimeout(300)
  expect(calls).toEqual([])
})

test('课程备考 FAILED 状态不自动重跑，保留手动重试', async ({page}) => {
  const calls = await setup(page, session({ state: 'FAILED', failure: '部分知识点 AI 评估未成功',
    points: [point(1, 'ANSWERED'), point(2, 'SKIPPED'), point(3, 'PENDING')] }))
  await expect(page.getByText('部分知识点 AI 评估未成功')).toBeVisible()
  await page.waitForTimeout(300)
  expect(calls).toEqual([])
  await page.getByRole('button', { name: '重试 AI 评估' }).click()
  await expect.poll(() => calls).toEqual(['POST /exam-sessions/11111111-1111-1111-1111-111111111111/evaluate'])
})
