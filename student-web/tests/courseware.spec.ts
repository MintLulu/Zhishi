import { expect, test } from '@playwright/test'
import { zipSync, strToU8 } from 'fflate'
import { adminLogin, joinClass, openLibraryMaterialImport, registerAndLogin } from './fixtures'

function docx() {
  return Buffer.from(zipSync({
    'word/document.xml': strToU8('<w:document xmlns:w="w"><w:body><w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>缓存基础</w:t></w:r></w:p><w:p><w:r><w:t>缓存是指保存可复用数据。</w:t></w:r></w:p></w:body></w:document>'),
  }))
}

function pdf(pages = 1) {
  const objects = [
    '<< /Type /Catalog /Pages 2 0 R >>',
    '<< /Type /Pages /Count ' + pages + ' /Kids [' + Array.from({length:pages},(_,i)=>(4+i*2)+' 0 R').join(' ') + '] >>',
    '<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>',
  ]
  for (let page = 0; page < pages; page++) {
    const stream = 'BT /F1 12 Tf 72 720 Td (Courseware Basics page '+(page+1)+') Tj ET'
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

test('课件导入 · 学生 DOCX 解析预览并自动切换自动提取知识点', async ({page}) => {
  await page.goto('/#home')
  await registerAndLogin(page,'courseware_'+Math.random().toString(36).slice(2,10),'Courseware-test-2026','课件验收')
  await joinClass(page)
  const modal=await openLibraryMaterialImport(page,'课件验收课程','课件导入')
  const upload=modal.locator('input[type=file]')
  await upload.setInputFiles({name:'缓存.docx',mimeType:'application/octet-stream',buffer:docx()})
  await expect(modal.getByText(/缓存基础/)).toBeVisible({timeout:30000})
  await modal.getByRole('button',{name:'应用识别文本到正文',exact:true}).click()
  await expect(modal.getByLabel('材料正文')).toHaveValue(/缓存基础/)
  await expect(modal.getByLabel('知识点提取方式')).toHaveValue('AUTO')
  await modal.getByRole('button',{name:'导入并保存',exact:true}).click()
  await expect(modal).toBeHidden()
})

test('管理端 · PDF 解析预览并展示解析模式', async ({page}) => {
  await adminLogin(page)
  await page.getByRole('button',{name:'学习材料',exact:true}).click()
  await page.getByRole('button',{name:/新增材料/}).click()
  const modal=page.getByRole('dialog',{name:'新增班级材料'})
  const upload=modal.locator('input[type=file]')
  await upload.setInputFiles({name:'课程.pdf',mimeType:'application/pdf',buffer:pdf(107)})
  await expect(modal.getByText(/Courseware Basics page 107/)).toBeVisible({timeout:30000})
  await modal.getByRole('button',{name:'应用识别文本到正文',exact:true}).click()
  await expect(modal.getByLabel('材料正文')).toHaveValue(/Courseware Basics page 107/)
  await expect(modal.getByLabel('知识点提取方式')).toHaveValue('AUTO')
  await expect(modal.getByLabel('解析模式')).toHaveValue('AUTO')
})
