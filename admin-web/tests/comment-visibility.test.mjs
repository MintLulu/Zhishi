import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'

const adminPage = await readFile(new URL('../src/pages/Admin.vue', import.meta.url), 'utf8')

test('admin labels a private comment as visible only to its author', () => {
  assert.match(adminPage, /comment\.visibility === 'PRIVATE'[^\n]*仅作者可见/)
})
