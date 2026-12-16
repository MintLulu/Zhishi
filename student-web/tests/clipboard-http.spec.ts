import { test, expect } from '@playwright/test'
import { readFileSync } from 'node:fs'
import ts from 'typescript'

test('管理端 HTTP 备用复制在模态弹窗内可选择文本并恢复焦点', async ({page}) => {
  await page.route('http://clipboard.test/**', route => route.fulfill({contentType:'text/html',body:'<button id="top">顶部复制</button><dialog><button id="copy">弹窗复制</button></dialog><output></output>'}))
  await page.goto('http://clipboard.test/')
  const source=readFileSync(new URL('../../admin-web/src/clipboard.ts',import.meta.url),'utf8')
  await page.addScriptTag({content:ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.None}}).outputText.replace(/export /g,'')})
  await page.evaluate(() => {
    // Exercise the native HTTP fallback using synthetic text only. No clipboard
    // contents are read; permission failures are injected separately below.
    const host=window as unknown as {writeClipboard:(text:string)=>Promise<boolean>}
    for(const id of ['top','copy']) document.getElementById(id)!.onclick=async()=>{
      document.querySelector('output')!.textContent=String(await host.writeClipboard('HTTP-COPY-TEST'))
    }
  })
  expect(await page.evaluate(()=>isSecureContext)).toBe(false)
  await page.locator('#top').click()
  await expect(page.locator('output')).toHaveText('true')
  await page.evaluate(()=>document.querySelector('dialog')!.showModal())
  await page.locator('#copy').click()
  await expect(page.locator('output')).toHaveText('true')
  await expect(page.locator('#copy')).toBeFocused()
  await expect(page.locator('textarea')).toHaveCount(0)
  await page.evaluate(()=>Object.defineProperty(navigator,'clipboard',{configurable:true,value:{writeText:async()=>{throw new Error('Permission denied')}}}))
  await page.locator('#copy').click()
  await expect(page.locator('output')).toHaveText('true')
  await page.evaluate(()=>{document.execCommand=()=>{throw new Error('Clipboard denied')}})
  await page.locator('#copy').click()
  await expect(page.locator('output')).toHaveText('false')
  await expect(page.locator('textarea')).toHaveCount(0)
  await expect(page.locator('#copy')).toBeFocused()
})

for(const allowed of [true,false]) test(`管理端创建班级弹窗内显示复制${allowed?'成功':'失败'}，不使用底层提示`, async ({page})=>{
  const adminUrl=process.env.TEST_ADMIN_WEB_URL || 'http://127.0.0.1:5174/admin/'
  await page.addInitScript(ok=>{
    sessionStorage.setItem('zhishi.admin.access','clipboard-ui-fixture')
    Object.defineProperty(navigator,'clipboard',{configurable:true,value:undefined})
    document.execCommand=()=>ok && document.queryCommandEnabled('copy') && document.activeElement?.tagName==='TEXTAREA'
  },allowed)
  await page.route('**/api/v1/**',async route=>{
    const path=new URL(route.request().url()).pathname
    let data:unknown=[]
    if(path.endsWith('/users/me')) data={id:'fixture-admin',role:'ADMIN',account:'clipboard_fixture',displayName:'超级管理员',status:'ACTIVE',mustChangePassword:false}
    else if(path.endsWith('/admin/classes') && route.request().method()==='POST') data={id:'fixture-class',name:'HTTP复制验收',joinCode:'COPY2026'}
    await route.fulfill({json:{code:'OK',message:'',data}})
  })
  await page.goto(adminUrl)
  await page.getByRole('button',{name:/新增班级/}).click()
  const form=page.getByRole('dialog',{name:'新增班级'})
  await form.getByLabel('班级名称',{exact:true}).fill('HTTP复制验收')
  await form.getByRole('button',{name:'创建班级',exact:true}).click()
  const result=page.getByRole('dialog',{name:'班级创建成功'})
  await result.getByRole('button',{name:'一键复制',exact:true}).click()
  await expect(result.getByRole('status')).toContainText(allowed?'已复制':'复制失败')
  if(!allowed) await expect(result.getByRole('status')).toContainText('COPY2026')
  await expect(result.getByRole('button',{name:'一键复制',exact:true})).toBeEnabled()
  await expect(page.locator('textarea')).toHaveCount(0)
  await result.getByRole('button',{name:'我知道了',exact:true}).click()
  await page.getByRole('button',{name:/新增班级/}).click()
  await form.getByLabel('班级名称',{exact:true}).fill('再次创建')
  await form.getByRole('button',{name:'创建班级',exact:true}).click()
  await expect(result).toBeVisible()
  await expect(result.getByRole('status')).toHaveCount(0)
})
