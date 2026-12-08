import { expect, test } from '@playwright/test'
import { zipSync, strToU8 } from 'fflate'
import { adminLogin, joinClass, openLibraryMaterialImport, submitRegisterThenLogin } from './fixtures'

function docx() {
  return Buffer.from(zipSync({
    'word/document.xml': strToU8('<w:document xmlns:w="w"><w:body><w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>缓存基础</w:t></w:r></w:p><w:p><w:r><w:t>缓存是指保存可复用数据。</w:t></w:r></w:p></w:body></w:document>'),
  }))
}

function pdf(pages = 1, blank = false) {
  const objects = [
    '<< /Type /Catalog /Pages 2 0 R >>',
    '<< /Type /Pages /Count ' + pages + ' /Kids [' + Array.from({length:pages},(_,i)=>(4+i*2)+' 0 R').join(' ') + '] >>',
    '<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>',
  ]
  for (let page = 0; page < pages; page++) {
    const stream = blank ? '' : 'BT /F1 12 Tf 72 720 Td (Courseware Basics page '+(page+1)+') Tj ET'
    objects.push('<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 3 0 R >> >> /Contents '+(5+page*2)+' 0 R >>')
    objects.push('<< /Length '+Buffer.byteLength(stream)+' >>\nstream\n'+stream+'\nendstream')
  }
  let output = '%PDF-1.4\n'
  const offsets = [0]
  for (let index = 0; index < objects.length; index++) {
    offsets.push(Buffer.byteLength(output))
    output += (index+1)+' 0 obj\n'+objects[index]+'\nendobj\n'
  }
  const xref = Buffer.byteLength(output)
  output += 'xref\n0 '+(objects.length+1)+'\n0000000000 65535 f \n'
  output += offsets.slice(1).map(offset=>String(offset).padStart(10,'0')+' 00000 n \n').join('')
  output += 'trailer\n<< /Size '+(objects.length+1)+' /Root 1 0 R >>\nstartxref\n'+xref+'\n%%EOF\n'
  return Buffer.from(output)
}

test('课件导入 · 学生 DOCX 直通 AUTO 并确认，TXT 重选与异步隔离', async ({page}) => {
  await page.goto('/#home')
  await page.getByRole('button',{name:'创建账号'}).click()
  await page.getByLabel('昵称',{exact:true}).fill('课件验收')
  await page.getByLabel('账号',{exact:true}).fill('courseware_'+Math.random().toString(36).slice(2,10))
  await page.getByLabel('密码',{exact:true}).fill('Courseware-test-2026')
  await submitRegisterThenLogin(page, 'Courseware-test-2026')
  await joinClass(page)
  const modal=await openLibraryMaterialImport(page,'课件验收课程','课件导入')
  const upload=modal.locator('input[type=file]')
  await upload.setInputFiles({name:'缓存.docx',mimeType:'application/octet-stream',buffer:docx()})
  await expect(modal.getByLabel('材料正文')).toHaveValue(/# 缓存基础/)
  await expect(modal.getByLabel('知识点提取方式')).toHaveValue('AUTO')
  await expect(modal.getByText(/内容摘要/)).toBeVisible()
  await modal.getByRole('button',{name:'导入并保存',exact:true}).click()
  await expect(modal).toBeHidden()
  await page.getByRole('link',{name:'关键词与知识点',exact:true}).click()
  await expect(page.getByText('该版本尚未确认知识点，请先维护知识点。')).toBeVisible()
  await page.getByRole('button',{name:'维护知识点',exact:true}).click()
  await page.getByRole('button',{name:'确认并保存知识点',exact:true}).click()
  await expect(page.getByRole('button',{name:/开始复述/})).toBeEnabled()
  await page.getByRole('link',{name:'知识库',exact:true}).click()
  await page.getByRole('button',{name:'导入材料',exact:true}).click()
  await upload.setInputFiles({name:'学生.pdf',mimeType:'application/pdf',buffer:pdf()})
  await expect(modal.getByLabel('材料正文')).toHaveValue(/Courseware Basics page 1/)
  await expect(modal.getByLabel('知识点提取方式')).toHaveValue('AUTO')
  await modal.getByLabel('知识点提取方式').selectOption('MANUAL')
  await upload.setInputFiles({name:'同名.md',mimeType:'text/markdown',buffer:Buffer.from('# 第一份正文')})
  await expect(modal.getByLabel('材料正文')).toHaveValue('# 第一份正文')
  await expect(modal.getByLabel('知识点提取方式')).toHaveValue('MANUAL')
  await upload.setInputFiles({name:'同名.md',mimeType:'text/markdown',buffer:Buffer.from('# 第二份正文')})
  await expect(modal.getByLabel('材料正文')).toHaveValue('# 第二份正文')
  await page.evaluate(()=>{
    const read=File.prototype.arrayBuffer
    File.prototype.arrayBuffer=function() {
      if(this.name.startsWith('slow')) return new Promise<ArrayBuffer>((resolve,reject)=>setTimeout(()=>read.call(this).then(resolve,reject),500))
      return read.call(this)
    }
  })
  await upload.setInputFiles({name:'slow.md',mimeType:'text/markdown',buffer:Buffer.from('迟到正文')})
  await expect(modal.getByRole('button',{name:'导入并保存',exact:true})).toBeDisabled()
  await upload.setInputFiles({name:'fast.md',mimeType:'text/markdown',buffer:Buffer.from('最新正文')})
  await expect(modal.getByLabel('材料正文')).toHaveValue('最新正文')
  await page.waitForTimeout(650)
  await expect(modal.getByLabel('材料正文')).toHaveValue('最新正文')
  await upload.setInputFiles({name:'slow-close.md',mimeType:'text/markdown',buffer:Buffer.from('关闭后迟到正文')})
  await modal.getByRole('button',{name:'关闭',exact:true}).click()
  await page.getByRole('button',{name:'导入材料',exact:true}).click()
  await page.waitForTimeout(650)
  await expect(modal.getByLabel('材料正文')).toHaveValue('')
  await expect(modal.getByText(/内容摘要/)).toHaveCount(0)
})

test('管理端 · 本地 PDF Worker、80 页限制及扫描件提示', async ({page}) => {
  await adminLogin(page)
  await page.getByRole('button',{name:'材料管理',exact:true}).click()
  await page.getByRole('button',{name:/新增材料/}).click()
  const modal=page.getByRole('dialog',{name:'新增班级材料'})
  const upload=modal.locator('input[type=file]')
  const workerRequests:string[]=[]
  page.on('request',request=>{
    if(request.url().includes('pdf.worker')) workerRequests.push(request.url())
  })
  await upload.setInputFiles({name:'课程.pdf',mimeType:'application/pdf',buffer:pdf()})
  await expect(modal.getByLabel('材料正文')).toHaveValue(/Courseware Basics page 1/, {timeout:30000})
  await expect(modal.getByLabel('知识点提取方式')).toHaveValue('AUTO')
  expect(workerRequests.some(url=>url.startsWith(new URL(process.env.TEST_ADMIN_WEB_URL||'http://127.0.0.1:5174/admin/').origin))).toBeTruthy()
  expect(workerRequests.every(url=>!url.includes('cdn.'))).toBeTruthy()
  await expect.poll(()=>page.workers().length).toBe(0)
  await upload.setInputFiles({name:'多页课程.pdf',mimeType:'application/pdf',buffer:pdf(81)})
  await expect(modal.getByText(/最多 80 页/)).toBeVisible({timeout:30000})
  await expect(modal.getByLabel('材料正文')).toHaveValue(/page 80/)
  await expect(modal.getByLabel('材料正文')).not.toHaveValue(/page 81/)
  await modal.getByLabel('知识点提取方式').selectOption('MANUAL')
  await modal.getByLabel('知识点（每行一条）').fill('老师手动知识点')
  await upload.setInputFiles({name:'保留手动.pdf',mimeType:'application/pdf',buffer:pdf()})
  await expect(modal.getByLabel('材料正文')).toHaveValue(/Courseware Basics page 1/)
  await expect(modal.getByLabel('知识点提取方式')).toHaveValue('MANUAL')
  await expect(modal.getByLabel('知识点（每行一条）')).toHaveValue('老师手动知识点')
  await upload.setInputFiles({name:'扫描.pdf',mimeType:'application/pdf',buffer:pdf(1,true)})
  await expect(modal.getByText(/扫描件/)).toBeVisible({timeout:30000})
  await expect.poll(()=>page.workers().length).toBe(0)
})
