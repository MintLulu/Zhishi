import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'

const admin = readFileSync(new URL('../src/pages/Admin.vue', import.meta.url), 'utf8')
const component = readFileSync(new URL('../src/components/GlobalMaterials.vue', import.meta.url), 'utf8')

test('global materials is an admin-only global nav tab, available without a selected class', () => {
  assert.match(admin, /const globalNav[\s\S]*\{\s*id:\s*'global-materials'/)
  assert.match(admin, /isSuper\.value\s*\?\s*globalNav\s*:\s*\[\]/)
  assert.match(admin, /<GlobalMaterials v-else-if="tab === 'global-materials' && isSuper"/)
})

test('global materials combines all three filters and identifies each class and course', () => {
  assert.match(component, /classId/)
  assert.match(component, /courseNo/)
  assert.match(component, /name/)
  assert.match(component, /班级名称/)
  assert.match(component, /班级编号/)
  assert.match(component, /课程名称/)
  assert.match(component, /课程号/)
  assert.match(component, /材料标题/)
  assert.match(component, /当前版本/)
})

test('bulk deletion asks for confirmation with material and class details and renders item results', () => {
  assert.match(component, /batch-delete/)
  assert.match(component, /reason:\s*reason\.value\.trim\(\)/)
  assert.match(component, /删除原因<textarea[^>]*required/)
  assert.match(component, /confirmation/)
  assert.match(component, /className/)
  assert.match(component, /结果/)
  assert.match(component, /message/)
  assert.match(component, /selection-change/)
})
