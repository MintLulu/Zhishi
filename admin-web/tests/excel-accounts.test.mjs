import assert from 'node:assert/strict'
import test from 'node:test'
import { zipSync, unzipSync } from 'fflate'
import { buildAccountTemplateXlsx, parseAccountSpreadsheet, splitClassCodes } from '../src/components/excel-accounts.mjs'

test('builds valid xlsx templates and round-trips through parseAccountSpreadsheet', () => {
  const bytes = buildAccountTemplateXlsx('STUDENT', zipSync)
  assert.equal(bytes[0], 0x50)
  assert.equal(bytes[1], 0x4b)

  const parsed = parseAccountSpreadsheet('学生导入模板.xlsx', bytes, unzipSync)
  assert.equal(parsed.hasHeader, true)
  assert.equal(parsed.rows.length, 1)
  assert.equal(parsed.rows[0].account, 'student_demo01')
  assert.equal(parsed.rows[0].displayName, '李同学')
  assert.deepEqual(parsed.rows[0].classCodes, ['H3FVMAXU', 'PREVIEW-20261209'])
  assert.equal(parsed.rows[0].localError, '')
})

test('parses UTF-8 CSV and flags in-file duplicates and missing required fields', () => {
  const csv = '\uFEFF用户名,昵称,所属班级编号\nstu01,张三,"CLS1, CLS2"\nstu01,重复张三,CLS1\n,缺账号,CLS1\n'
  const parsed = parseAccountSpreadsheet('students.csv', new TextEncoder().encode(csv), unzipSync)
  assert.equal(parsed.rows.length, 3)
  assert.equal(parsed.rows[0].localError, '')
  assert.deepEqual(parsed.rows[0].classCodes, ['CLS1', 'CLS2'])
  assert.match(parsed.rows[1].localError, /重复用户名/)
  assert.match(parsed.rows[2].localError, /用户名不能为空/)
})

test('rejects invalid extensions, forged xlsx magic bytes, and XXE declarations', () => {
  assert.throws(() => parseAccountSpreadsheet('accounts.xls', new Uint8Array([1, 2, 3]), unzipSync), /仅支持/)
  assert.throws(() => parseAccountSpreadsheet('fake.xlsx', new Uint8Array([1, 2, 3, 4]), unzipSync), /无效的 \.xlsx/)

  const xxeZip = zipSync({
    'xl/worksheets/sheet1.xml': new TextEncoder().encode('<!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><worksheet/>'),
  })
  assert.throws(() => parseAccountSpreadsheet('xxe.xlsx', xxeZip, unzipSync), /不安全声明/)
})

test('splitClassCodes normalizes and deduplicates mixed separators', () => {
  assert.deepEqual(splitClassCodes('cls01，cls02、CLS01; cls03'), ['CLS01', 'CLS02', 'CLS03'])
})
