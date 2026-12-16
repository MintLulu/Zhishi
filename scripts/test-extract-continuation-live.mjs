// 材料解析续段真实联调：直接调用隔离环境的 /materials/extract。
// 运行前需已启动隔离 compose 且登录拿到 accessToken。
import assert from 'node:assert/strict'

const BASE = (process.env.TEST_URL || 'http://127.0.0.1:18088/api/v1').replace(/\/$/, '')
const TOKEN = process.env.TEST_TOKEN
if (!TOKEN) { console.error('需要 TEST_TOKEN（登录 /auth/login 得到）'); process.exit(2) }

let passed = 0, failed = 0
function check(label, cond, extra) {
  if (cond) { passed++; console.log('  ok  ' + label) }
  else { failed++; console.log('  FAIL ' + label + (extra === undefined ? '' : ' -> ' + JSON.stringify(extra).slice(0, 400))) }
}

// 登录并取班级（材料导入需要 X-Class-Id）
async function call(path, { method = 'GET', token, classId, form } = {}) {
  const headers = {
    ...(token ? { Authorization: 'Bearer ' + token } : {}),
    ...(classId ? { 'X-Class-Id': classId } : {}),
  }
  const res = await fetch(BASE + path, { method, headers, body: form })
  let payload = null
  try { payload = await res.json() } catch {}
  return { status: res.status, code: payload?.code, data: payload?.data, message: payload?.message }
}

// 续读循环：从 offset=0 依次调用，串联所有 blocks
async function extractAll(file, filename, mode, token, classId) {
  const blocks = [], warnings = []
  let offset = 0
  for (let guard = 0; guard < 50; guard++) {
    const form = new FormData()
    form.set('file', new Blob([file], { type: 'application/octet-stream' }), filename)
    form.set('mode', mode)
    form.set('offset', String(offset))
    const r = await call('/materials/extract', { method: 'POST', token, classId, form })
    if (r.status !== 200) throw new Error(filename + ' extract 失败: ' + r.status + ' ' + r.message)
    blocks.push(...r.data.blocks)
    warnings.push(...r.data.warnings)
    if (r.data.nextOffset == null) break
    if (r.data.nextOffset <= offset) throw new Error('nextOffset 不前移')
    offset = r.data.nextOffset
  }
  return { blocks, warnings }
}

// 按服务端契约拼接（与前端 joinBlocks 一致）
function joinBlocks(blocks) {
  const parts = []
  for (const b of blocks) {
    if (parts.length && b.continuation !== true) parts.push('\n')
    parts.push(b.text)
  }
  return parts.join('')
}

async function main() {
  const token = TOKEN

  // 1) 长文本跨批续段：构造 >60000 字符的 md，切分点应无多余换行
  const longText = '甲'.repeat(60000) + '乙'.repeat(10)
  const longRes = await extractAll(longText, 'long.md', 'AUTO', token)
  check('长文本跨批：首块 continuation=false', longRes.blocks[0]?.continuation === false, longRes.blocks[0]?.continuation)
  check('长文本跨批：续段块 continuation=true', longRes.blocks[1]?.continuation === true, longRes.blocks.map(b => b.continuation))
  const joined = joinBlocks(longRes.blocks)
  check('长文本跨批：拼接无多余换行且内容完整', joined === longText, { len: joined.length, expect: longText.length })

  // 2) 同 source 独立行（CSV 多行，每行较短应该是独立块，行间换行）
  const csv = '行一内容\n行二内容\n行三内容'
  const csvRes = await extractAll(csv, 'rows.csv', 'AUTO', token)
  const csvText = joinBlocks(csvRes.blocks)
  check('CSV 多行：内容完整（换行分隔独立行）', csvText.split('\n').length >= 3, csvText)

  console.log(`\n结果：${passed} 通过，${failed} 失败`)
  process.exit(failed ? 1 : 0)
}

main().catch(e => { console.error('异常:', e.message); process.exit(2) })
