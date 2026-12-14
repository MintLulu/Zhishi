import { expect, test, type Page } from '@playwright/test'
import { expandReviewGroups, openReviewActions } from './fixtures'

const task = {
  id: 'review-f3', classId: 'class-f3', versionId: 'version-f3', materialId: 'material-f3',
  title: '互斥锁', point: '互斥', version: 1, pointIndex: 0,
  due: '2026-12-01', dueNow: true, state: 'PENDING', rating: 'UNSURE', stage: 0,
}
const first = {
  id: 'practice-a', flow: 'F3_V02', mode: 'CHALLENGE', version: 1,
  rating: 'UNSURE', created: '2026-12-01T09:00:00Z', text: '第一次独立首轮',
  supplementBody: '第一次看词后补充',
}
const previous = {...first, id:'practice-b', text:'第二次独立首轮', supplementBody:'第二次看词后补充'}
const latest = {...first, id:'practice-c', text:'第三次独立首轮', supplementBody:'第三次看词后补充'}
const eligible = {
  comparable: true,
  structure: [{kind:'EXAMPLE', initial:false, latest:true, status:'GAINED'}],
  keywords: [],
}
const ineligible = {comparable:false, structure:[], keywords:[]}

async function mockReviews(page: Page) {
  const comparisonQueries: URLSearchParams[] = []
  await page.addInitScript(() => {
    sessionStorage.setItem('zhishi.student.access', 'synthetic-review-test-token')
  })
  await page.route('**/api/v1/**', async route => {
    const url = new URL(route.request().url())
    const path = url.pathname.slice('/api/v1'.length)
    let data: unknown = {}
    if (path === '/users/me') {
      data = {id:'f3-review-user', account:'test', displayName:'学生', role:'STUDENT', status:'ACTIVE'}
    } else if (path === '/classes/mine') {
      data = [{class:{id:task.classId, name:'测试班'}}]
    } else if (path === '/reviews') {
      data = [task]
    } else if (path === '/weak-points') {
      data = {items:[], total:0, page:1, size:20}
    } else if (path === '/reviews/'+task.id+'/comparison') {
      comparisonQueries.push(url.searchParams)
      if (url.searchParams.get('firstRounds') !== 'true') {
        data = {task, initial:first, latest, diff:eligible}
      } else if (url.searchParams.get('recitationId') === previous.id) {
        data = {task, previous:first, current:previous, challengeDiff:eligible}
      } else if (url.searchParams.get('recitationId') === 'old-practice') {
        data = {task, previous, current:{...latest, id:'old-practice', flow:null, text:'旧单段复述', supplementBody:null}, challengeDiff:ineligible}
      } else {
        data = {task, previous, current:latest, challengeDiff:eligible}
      }
    }
    await route.fulfill({json:{code:'OK', message:'', data}})
  })
  return comparisonQueries
}

test('F3 复习任务卡对照紧邻两次，补充独立显示', async ({page}) => {
  const queries = await mockReviews(page)
  await page.goto('/#review')
  await expandReviewGroups(page)
  await openReviewActions(page.locator('.review-row').first())
  await page.getByRole('button',{name:'复述对照'}).click()
  const dialog=page.getByRole('dialog',{name:'薄弱点复述对照'})
  await expect(dialog.getByRole('heading',{name:'独立首轮对照'})).toBeVisible()
  await expect(dialog).toContainText(previous.text)
  await expect(dialog).toContainText(latest.text)
  await expect(dialog).toContainText(previous.supplementBody)
  await expect(dialog).toContainText(latest.supplementBody)
  await expect(dialog).not.toContainText(first.text)
  await expect(dialog).toContainText('具体举例')
  expect(queries[0].get('firstRounds')).toBe('true')
  expect(queries[0].has('recitationId')).toBe(false)
})

test('F3 历史复述链接锚定原记录，条件不同只回看', async ({page}) => {
  const queries = await mockReviews(page)
  await page.goto('/#review?compare='+task.id+'&record='+previous.id)
  const dialog=page.getByRole('dialog',{name:'薄弱点复述对照'})
  await expect(dialog).toContainText(first.text)
  await expect(dialog).toContainText(previous.text)
  await expect(dialog).not.toContainText(latest.text)
  expect(queries[0].get('recitationId')).toBe(previous.id)

  await page.goto('/#review?compare='+task.id+'&record=old-practice')
  await expect(dialog).toContainText('旧单段复述')
  await expect(dialog).toContainText('仅供回看')
  await expect(dialog.getByRole('heading',{name:'独立首轮对照'})).toHaveCount(0)
  await expect(dialog).not.toContainText('具体举例')
  expect(queries[1].get('recitationId')).toBe('old-practice')
})

test('薄弱点打开单点练习，先回忆再揭示，网络重试复用同一次练习', async ({page}) => {
  await mockReviews(page)
  const replies:object[] = []
  await page.route('**/api/v1/weak-points?**', route => route.fulfill({json:{code:'OK',data:{
    total:1,size:20,page:1,items:[{reviewId:task.id,knowledgePointId:'p',materialTitle:'队列',
      version:3,pointIndex:1,pointText:'队列先进先出',latestResult:'MISSED',lastRecitationId:'old'}]}}}))
  await page.route('**/api/v1/reviews/'+task.id+'/recall', async route => {
    if (route.request().method()==='GET') return route.fulfill({json:{code:'OK',data:{point:'队列先进先出'}}})
    replies.push(route.request().postDataJSON())
    if (replies.length===1) return route.fulfill({status:503,json:{message:'请重试'}})
    return route.fulfill({json:{code:'OK',data:{rating:'MASTERED',due:'2026-12-20'}}})
  })
  await page.goto('/#review')
  await page.getByText('我的薄弱点',{exact:false}).first().click()
  const weak = page.locator('.weak-points')
  await expect(weak).toContainText('V3')
  await weak.getByRole('button',{name:'只练这一点'}).click()
  const dialog=page.getByRole('dialog')
  await expect(dialog.getByText('队列先进先出')).toHaveCount(0)
  await dialog.getByRole('button',{name:'揭示知识点'}).click()
  await expect(dialog.getByText('队列先进先出')).toBeVisible()
  await dialog.getByRole('button',{name:'掌握',exact:true}).click()
  await expect(dialog.getByRole('alert')).toBeVisible()
  await dialog.getByRole('button',{name:'掌握',exact:true}).click()
  await expect(dialog).toHaveCount(0)
  expect(replies).toHaveLength(2)
  expect(replies[0]).toEqual(replies[1])
})
