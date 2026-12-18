import { expect, test, type Locator } from '@playwright/test'
import { api, completeRecitation, createMaterial, registerStudent } from './fixtures'

async function readable(target: Locator) {
  await expect(target).toBeVisible()
  const contrast = await target.evaluate(element => {
    type Color = number[]
    const color = (value: string): Color => (value.match(/[\d.]+/g) || []).map(Number)
    const over = (top: Color, bottom: Color): Color => {
      const a = top[3] ?? 1
      return [0, 1, 2].map(i => top[i]! * a + bottom[i]! * (1 - a))
    }
    const luminance = (rgb: Color) => rgb.slice(0, 3).reduce((sum, channel, i) => {
      const s = channel / 255
      return sum + (s <= .04045 ? s / 12.92 : ((s + .055) / 1.055) ** 2.4) * [.2126, .7152, .0722][i]!
    }, 0)
    const ancestors: Element[] = []
    for (let current: Element | null = element; current; current = current.parentElement) ancestors.unshift(current)
    let backgrounds: Color[] = [[255, 255, 255]]
    for (const node of ancestors) {
      const style = getComputedStyle(node)
      backgrounds = backgrounds.map(bg => over(color(style.backgroundColor), bg))
      const stops = style.backgroundImage.match(/rgba?\([^)]+\)/g)
      if (stops) backgrounds = backgrounds.flatMap(bg => stops.map(stop => over(color(stop), bg)))
    }
    const fg = color(getComputedStyle(element).color)
    return Math.min(...backgrounds.map(bg => {
      const a = luminance(over(fg, bg)), b = luminance(bg)
      return (Math.max(a, b) + .05) / (Math.min(a, b) + .05)
    }))
  })
  expect(contrast, '文字与实际背景应达到 4.5:1 对比度').toBeGreaterThanOrEqual(4.5)
}

for (const width of [1280, 390]) for (const theme of ['light', 'dark']) {
  test(`主题可读性 · ${theme} · ${width}px 知识库、闪卡与复述反馈`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 })
    const account = 'theme_' + crypto.randomUUID().slice(0, 8), password = 'Theme-test-2026!'
    const scope = await registerStudent(page.request, account, password, '主题验收')
    await api(page.request, '/settings', 'PUT', {theme:theme.toUpperCase(), fontSize:'NORMAL', avatar:'INITIAL', focusGoal:25, reviewGoal:3, reminders:true}, scope.headers)
    const course = await api<{id:string}>(page.request, '/library/courses', 'POST', {title:'主题可读性课程', description:'课程说明与操作按钮都应保持清晰。'}, scope.headers)
    const chapter = await api<{id:string}>(page.request, `/library/courses/${course.id}/chapters`, 'POST', {title:'基础章节'}, scope.headers)
    await api(page.request, `/library/chapters/${chapter.id}/cards`, 'POST', {question:'什么是缓存？', answer:'保存已计算的结果，减少重复计算。'}, scope.headers)
    const material = await createMaterial(page.request, scope, {title:'主题复述材料', course:'主题验收'})
    const recordId = await completeRecitation(page.request, scope.headers, material.currentVersionId, '缓存是一种复用结果的方法，因为重复计算会消耗时间。例如缓存查询结果。')
    await page.goto('/#home')
    await page.getByLabel('账号', {exact:true}).fill(account)
    await page.getByLabel('密码', {exact:true}).fill(password)
    await page.getByRole('button', {name:'登录', exact:true}).click()
    await expect(page.getByRole('navigation', {name:'学习导航'})).toBeVisible()
    await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
    await page.getByRole('link', {name:'知识库', exact:true}).click()
    const head = page.locator('.course-head')
    await readable(head.locator('h2'))
    await readable(head.locator('p'))
    await readable(head.getByRole('button', {name:'编辑课程'}))
    await head.getByRole('button', {name:'编辑课程'}).hover()
    await readable(head.getByRole('button', {name:'编辑课程'}))
    await head.getByRole('button', {name:'归档课程'}).hover()
    await readable(head.getByRole('button', {name:'归档课程'}))
    if (theme === 'dark') await page.screenshot({path:test.info().outputPath('library-dark.png'), fullPage:true})
    await page.getByRole('button', {name:'知识卡片', exact:true}).click()
    await page.getByRole('button', {name:/开始闪卡刷题/}).click()
    const drill = page.getByRole('dialog', {name:'闪卡刷题'})
    await readable(drill.locator('.front-body .md-view'))
    await readable(drill.locator('.drill-counters > span').first())
    await drill.getByRole('button', {name:/显示答案/}).click()
    await readable(drill.locator('.back-question strong'))
    await readable(drill.locator('.back-body .md-view'))
    await drill.getByRole('button', {name:/秒会/}).click()
    await readable(drill.locator('.accuracy-ring strong'))
    await drill.getByRole('button', {name:'完成退出'}).click()
    await page.evaluate(id => { location.hash = '#recite?record=' + id }, recordId)
    await readable(page.locator('.insight h3'))
    await readable(page.locator('.insight > p').first())
    await readable(page.locator('.follow-up-deck h3'))
    await readable(page.locator('.prompt-question'))
    await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
    await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  })
}

// Visual regression uses API fixtures so parse states can be checked without
// changing real materials or requiring an AI provider/database.
for (const width of [1280, 390]) for (const theme of ['light', 'dark']) {
  test(`复述材料提示可读性 · ${theme} · ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 })
    const classId = '854a3840-f0e3-4868-920b-53df6a4518f1'
    const user = { id:'301f0356-f775-445f-bdcb-4009e196616c', account:'contrast_fixture', displayName:'主题验收', role:'STUDENT', status:'ACTIVE', mustChangePassword:false }
    const material = {
      id:'8e428a44-501a-441d-bd00-97ce66219663', versionId:'199da777-1c81-433d-944e-33d5c172a81b', version:1,
      title:'主题预览材料', course:'计算机基础', content:'缓存通过复用已计算的结果减少重复计算。',
      ownerId:user.id, archived:false, parseStatus:'AWAITING_CONFIRMATION',
      points:['缓存的定义与用途', '缓存命中的含义', '缓存失效的原因', '缓存一致性原则', '缓存与数据库的关系', '缓存的常见使用场景', '缓存淘汰策略'],
    }
    const unexpected: string[] = []
    await page.addInitScript(id => {
      sessionStorage.setItem('zhishi.student.access', 'contrast-fixture-token')
      sessionStorage.setItem('zhishi.student.class', id)
    }, classId)
    await page.route('**/api/v1/**', async route => {
      const path = new URL(route.request().url()).pathname.replace('/api/v1', '')
      let data: unknown
      if (path === '/users/me') data = user
      else if (path === '/classes/mine') data = [{ membershipId:'f631cd14-50df-460f-ac72-a4efdb92eeb9', class:{id:classId,name:'主题验收班级'}, memberRole:'STUDENT', state:'ACTIVE', joinedAt:'2026-12-07T00:00:00Z' }]
      else if (path === '/settings') data = {theme:theme.toUpperCase(),fontSize:'NORMAL',avatar:'INITIAL',focusGoal:25,reviewGoal:3,reminders:true}
      else if (path === '/materials') data = {items:[material],page:1,size:100,total:1}
      else if (path === '/recitations') data = []
      else if (path === '/notices') data = []
      else if (path === `/material-versions/${material.versionId}/my-keywords`) data = {terms:['缓存']}
      else {
        unexpected.push(route.request().method() + ' ' + path)
        await route.fulfill({status:500,json:{code:'UNEXPECTED_FIXTURE_REQUEST',message:path}})
        return
      }
      await route.fulfill({json:{code:'OK',message:'',data}})
    })
    for (const status of ['AWAITING_CONFIRMATION', 'PROCESSING_FAILED', 'READY']) {
      material.parseStatus = status
      await page.goto('/?contrast=' + status + '#recite')
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
      await page.getByRole('button', {name:/主题预览材料/}).click()
      const warning = page.locator('.warn-banner')
      const start = page.getByRole('button', {name:/开始复述/})
      if (status === 'READY') {
        await expect(warning).toHaveCount(0)
        await expect(start).toBeEnabled()
      } else {
        await expect(warning).toContainText(status === 'PROCESSING_FAILED' ? '自动提取知识点失败' : '尚未确认知识点')
        await expect(start).toBeDisabled()
        await page.screenshot({path:test.info().outputPath(`recite-${theme}-${width}-${status}.png`),fullPage:true})
        await readable(warning)
      }
      const points = page.locator('.points-preview')
      await expect(points.locator('li')).toHaveCount(6)
      for (const item of await points.locator('li').all()) {
        await readable(item)
        await readable(item.locator('span'))
      }
      for (const label of await points.locator('small').all()) await readable(label)
      await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
      expect(unexpected).toEqual([])
    }
  })
}
