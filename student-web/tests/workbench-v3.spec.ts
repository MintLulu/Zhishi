import { expect, test } from '@playwright/test'
import { joinClass, openLibraryMaterialImport, submitRegisterThenLogin } from './fixtures'

test('第一期工作台 · 可视化知识点确认、双栏自评、薄弱点转闪卡与3D闪卡刷题', async ({ page }) => {
  const run = Math.random().toString(36).slice(2, 9)
  const title = '费曼工作台 ' + run
  await page.goto('/#home')
  await page.getByRole('button', { name: '创建账号' }).click()
  await page.getByLabel('昵称').fill('工作台体验者')
  await page.getByLabel('账号', { exact: true }).fill('bench_' + run)
  await page.getByLabel('密码', { exact: true }).fill('Workbench-test-2026')
  await submitRegisterThenLogin(page, 'Workbench-test-2026')
  await joinClass(page)

  const modal = await openLibraryMaterialImport(page, '工作台课程 '+run, '知识点练习')
  await page.locator('input[type=file]').setInputFiles({name:title+'.md',mimeType:'text/markdown',buffer:Buffer.from('# '+title+'\n- 通过哈希函数映射键到桶。\n- 冲突可用**链地址法**解决。')})
  await modal.getByLabel('材料正文').fill('# 哈希表核心\n- 通过哈希函数映射键到桶。\n- 冲突可用**链地址法**解决。')
  await modal.getByLabel('知识点提取方式').selectOption('AUTO')
  await modal.getByRole('button', { name: '导入并保存' }).click()
  await expect(modal).toBeHidden()
  await page.getByRole('link', {name:'关键词与知识点',exact:true}).click()

  // Visual card-based KnowledgePointEditor
  await page.getByRole('button', { name: '维护知识点', exact: true }).click()
  const kpDialog = page.getByRole('dialog', { name: '维护本版本知识点' })
  await expect(kpDialog.getByRole('button', { name: '卡片模式' })).toBeVisible()
  await kpDialog.getByLabel('新增知识点').fill('哈希冲突链地址法')
  await kpDialog.getByRole('button', { name: '添加', exact: true }).click()
  await kpDialog.getByRole('button', { name: '确认并保存知识点' }).click()
  await expect(kpDialog).toBeHidden()

  // Start recitation -> draft -> split-view self-assessment
  await page.getByRole('button', { name: /开始复述/ }).click()
  await expect(page.getByText('费曼三步法：')).toBeVisible()
  await page.getByLabel('我的复述').fill('哈希表通过哈希函数把键映射到数组下标，因为不同键可能冲突，所以常用链地址法处理。')
  await page.getByRole('button', { name: '结束复述并自评' }).click()

  // Split-view workbench & Socratic follow-up card flow
  await expect(page.getByText('双栏对照工作台')).toBeVisible()
  await expect(page.getByRole('heading', { name: '哈希表核心' })).toBeVisible()
  await expect(page.getByText('追问训练', { exact: true })).toHaveCount(0)
  await expect(page.getByLabel('我的追问答案')).toHaveCount(0)

  // Rate first point as missed, remaining as mastered -> complete
  const missedButtons = await page.getByRole('button', { name: '遗漏', exact: true }).all()
  const masteredButtons = await page.getByRole('button', { name: '已掌握', exact: true }).all()
  expect(missedButtons.length).toBeGreaterThanOrEqual(1)
  await missedButtons[0]!.click()
  for (let i = 1; i < masteredButtons.length; i++) await masteredButtons[i]!.click()
  await page.getByRole('button', { name: '确认并完成' }).click()

  // Convert weak point to flashcard -> jump to Library -> 3D Flip Flashcard Drill
  await page.getByRole('button', { name: /将 1 个薄弱点转成闪卡/ }).click()
  const weakDialog = page.getByRole('dialog', { name: '将薄弱知识点转成知识卡片' })
  await weakDialog.getByRole('button', { name: '一键存入知识库' }).click()
  await expect(weakDialog.getByText(/已将 1 张闪卡存入知识库/)).toBeVisible()
  await weakDialog.getByRole('link', { name: /前往知识库刷闪卡/ }).click()

  await expect(page.getByRole('button', { name: /开始闪卡刷题/ })).toBeVisible()
  await page.getByRole('button', { name: /开始闪卡刷题/ }).click()
  const drill = page.getByRole('dialog', { name: '闪卡刷题' })
  await expect(drill).toBeVisible()
  await drill.getByRole('button', { name: /显示答案/ }).click()
  await drill.getByRole('button', { name: /秒会/ }).click()
  await expect(drill.getByText(/本轮 1 张闪卡已全部通关/)).toBeVisible()
  await drill.getByRole('button', { name: '完成退出' }).click()
  await expect(drill).toBeHidden()

  // Phase 2 & 3 checks: Report streaks/mastery ring + Focus material linkage + Circle auto-generated result card
  await page.getByRole('link', { name: '学习报告', exact: true }).click()
  await expect(page.getByRole('heading', { name: '连续学习轨迹' })).toBeVisible()
  await expect(page.getByRole('heading', { name: '知识点掌握健康度' })).toBeVisible()
  await expect(page.getByRole('heading', { name: '材料掌握率排行' })).toBeVisible()

  await page.getByRole('link', { name: '学习圈子', exact: true }).click()
  await page.getByRole('button', { name: '发布成果' }).click()
  const postDialog = page.getByRole('dialog', { name: '发布学习成果' })
  await postDialog.getByLabel('关联有效记录').selectOption({ index: 1 })
  await expect(postDialog.getByLabel('成果卡标题')).toHaveValue(/费曼复述与自评/)
  await postDialog.getByRole('button', { name: '关闭' }).click()

  await page.getByRole('link', { name: '自习专注', exact: true }).click()
  await expect(page.getByLabel('关联学习材料（可选）')).toBeVisible()
})
