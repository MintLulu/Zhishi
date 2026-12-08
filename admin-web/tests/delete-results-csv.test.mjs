import assert from 'node:assert/strict'
import test from 'node:test'
import { buildDeleteResultsCsv } from '../src/components/delete-results-csv.mjs'

test('exports every item with material details and safely escaped spreadsheet cells', () => {
  const csv = buildDeleteResultsCsv([
    { id: '1', title: '材料,"一"', className: '一班', classCode: 'C1', success: true, message: '已删除' },
    { id: '2', title: '=危险', className: '二班', classCode: 'C2', success: false, message: '失败\n原因' },
  ])
  assert.equal(csv, '\ufeff材料ID,材料标题,班级名称,班级编号,结果,原因\r\n"1","材料,""一""","一班","C1","成功","已删除"\r\n"2","\'=危险","二班","C2","失败","失败\n原因"')
})
