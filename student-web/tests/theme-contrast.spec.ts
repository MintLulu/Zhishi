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
