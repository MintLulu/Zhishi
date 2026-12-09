const MAX_FILE_BYTES = 5 * 1024 * 1024
const MAX_XML_BYTES = 10 * 1024 * 1024
const MAX_ROWS = 200

function xmlEscape(text) {
  return String(text ?? '')
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;')
}

function xmlUnescape(text) {
  return String(text ?? '')
    .replace(/&#x([0-9a-fA-F]+);/g, (_, hex) => String.fromCodePoint(parseInt(hex, 16)))
    .replace(/&#(\d+);/g, (_, dec) => String.fromCodePoint(parseInt(dec, 10)))
    .replaceAll('&quot;', '"')
    .replaceAll('&apos;', "'")
    .replaceAll('&lt;', '<')
    .replaceAll('&gt;', '>')
    .replaceAll('&amp;', '&')
}

function colLettersToIndex(letters) {
  let index = 0
  for (let i = 0; i < letters.length; i++) {
    index = index * 26 + (letters.charCodeAt(i) - 64)
  }
  return index - 1
}

function indexToColLetters(index) {
  let n = index + 1
  let out = ''
  while (n > 0) {
    const rem = (n - 1) % 26
    out = String.fromCharCode(65 + rem) + out
    n = Math.floor((n - 1) / 26)
  }
  return out
}

export function splitClassCodes(raw) {
  if (!raw) return []
  const out = []
  for (const part of String(raw).split(/[,，、;；\s]+/)) {
    const code = part.trim().toUpperCase()
    if (code && !out.includes(code)) out.push(code)
  }
  return out
}

export function validateImportRows(rows) {
  const seen = new Set()
  return rows.map((row, idx) => {
    const rowNo = row.rowNo || idx + 2
    const account = String(row.account ?? '').trim()
    const displayName = String(row.displayName ?? '').trim()
    const classCodes = Array.isArray(row.classCodes) ? splitClassCodes(row.classCodes.join(',')) : splitClassCodes(row.classCodesText ?? row.classCodes ?? '')
    let localError = ''
    if (!account) localError = '用户名不能为空'
    else if (account.length > 254) localError = '用户名超过 254 字符'
    else if (!displayName) localError = '昵称不能为空'
    else if (displayName.length > 80) localError = '昵称超过 80 字符'
    else {
      const norm = account.toLowerCase()
      if (seen.has(norm)) localError = '文件内重复用户名'
      else seen.add(norm)
    }
    return { rowNo, account, displayName, classCodes, classCodesText: classCodes.join(', '), localError }
  })
}

export function buildAccountTemplateXlsx(kind, zipSync) {
  const isTeacher = kind === 'TEACHER'
  const rows = [
    ['用户名', '昵称', '所属班级编号'],
    isTeacher ? ['teacher_demo01', '张老师', 'H3FVMAXU'] : ['student_demo01', '李同学', 'H3FVMAXU,PREVIEW-20261209'],
  ]
  const rowXml = rows
    .map((cells, rIdx) => {
      const rNum = rIdx + 1
      const cXml = cells
        .map((val, cIdx) => {
          const ref = `${indexToColLetters(cIdx)}${rNum}`
          return `<c r="${ref}" t="inlineStr"><is><t>${xmlEscape(val)}</t></is></c>`
        })
        .join('')
      return `<row r="${rNum}">${cXml}</row>`
    })
    .join('')

  const enc = new TextEncoder()
  const files = {
    '[Content_Types].xml': enc.encode(
      '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
        '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">' +
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>' +
        '<Default Extension="xml" ContentType="application/xml"/>' +
        '<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>' +
        '<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>' +
        '</Types>',
    ),
    '_rels/.rels': enc.encode(
      '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">' +
        '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>' +
        '</Relationships>',
    ),
    'xl/workbook.xml': enc.encode(
      '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
        '<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">' +
        `<sheets><sheet name="${isTeacher ? '教师导入模板' : '学生导入模板'}" sheetId="1" r:id="rId1"/></sheets>` +
        '</workbook>',
    ),
    'xl/_rels/workbook.xml.rels': enc.encode(
      '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">' +
        '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>' +
        '</Relationships>',
    ),
    'xl/worksheets/sheet1.xml': enc.encode(
      '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
        '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">' +
        `<sheetData>${rowXml}</sheetData>` +
        '</worksheet>',
    ),
  }
  return zipSync(files, { level: 6 })
}

function parseCsv(text) {
  const clean = text.replace(/^\uFEFF/, '')
  const rows = []
  let row = []
  let cell = ''
  let inQuotes = false
  for (let i = 0; i < clean.length; i++) {
    const ch = clean[i]
    if (inQuotes) {
      if (ch === '"' && clean[i + 1] === '"') {
        cell += '"'
        i++
      } else if (ch === '"') {
        inQuotes = false
      } else {
        cell += ch
      }
    } else if (ch === '"') {
      inQuotes = true
    } else if (ch === ',') {
      row.push(cell)
      cell = ''
    } else if (ch === '\r') {
      if (clean[i + 1] === '\n') i++
      row.push(cell)
      rows.push(row)
      row = []
      cell = ''
    } else if (ch === '\n') {
      row.push(cell)
      rows.push(row)
      row = []
      cell = ''
    } else {
      cell += ch
    }
  }
  if (cell.length > 0 || row.length > 0) {
    row.push(cell)
    rows.push(row)
  }
  return rows
}

function guardXml(xml) {
  if (/<!(?:DOCTYPE|ENTITY)/i.test(xml)) {
    throw new Error('表格 XML 包含不安全声明，已拒绝解析')
  }
}

function parseSharedStrings(xml) {
  guardXml(xml)
  const list = []
  const siRegex = /<si\b[^>]*>([\s\S]*?)<\/si>/g
  let m
  while ((m = siRegex.exec(xml)) !== null) {
    const body = m[1]
    const parts = []
    const tRegex = /<t\b[^>]*>([\s\S]*?)<\/t>/g
    let tm
    while ((tm = tRegex.exec(body)) !== null) {
      parts.push(xmlUnescape(tm[1]))
    }
    list.push(parts.join(''))
  }
  return list
}

function parseSheetXml(xml, sharedStrings) {
  guardXml(xml)
  const grid = []
  const rowRegex = /<row\b[^>]*>([\s\S]*?)<\/row>/g
  let rm
  while ((rm = rowRegex.exec(xml)) !== null) {
    const rowBody = rm[1]
    const cells = []
    const cellRegex = /<c\b([^>]*?)(?:\/>|>([\s\S]*?)<\/c>)/g
    let cm
    while ((cm = cellRegex.exec(rowBody)) !== null) {
      const attrs = cm[1] || ''
      const content = cm[2] || ''
      const refMatch = /\br="([A-Z]+)\d+"/.exec(attrs)
      const colIdx = refMatch ? colLettersToIndex(refMatch[1]) : cells.length
      const typeMatch = /\bt="([^"]+)"/.exec(attrs)
      const cellType = typeMatch ? typeMatch[1] : ''
      let value = ''
      if (cellType === 'inlineStr') {
        const parts = []
        const tRegex = /<t\b[^>]*>([\s\S]*?)<\/t>/g
        let tm
        while ((tm = tRegex.exec(content)) !== null) parts.push(xmlUnescape(tm[1]))
        value = parts.join('')
      } else {
        const vMatch = /<v\b[^>]*>([\s\S]*?)<\/v>/.exec(content)
        const rawVal = vMatch ? xmlUnescape(vMatch[1]) : ''
        if (cellType === 's') {
          const idx = Number.parseInt(rawVal, 10)
          value = Number.isInteger(idx) && idx >= 0 && idx < sharedStrings.length ? sharedStrings[idx] : ''
        } else {
          value = rawVal
        }
      }
      while (cells.length <= colIdx) cells.push('')
      cells[colIdx] = value
    }
    grid.push(cells)
  }
  return grid
}

function detectColumns(headerRow) {
  const norm = headerRow.map(cell => String(cell ?? '').trim().toLowerCase())
  let accountCol = norm.findIndex(h => ['用户名', '账号', '登录账号', '学号', '工号', 'account', 'username'].includes(h))
  let nameCol = norm.findIndex(h => ['昵称', '姓名', '显示名', 'displayname', 'name'].includes(h))
  let classCol = norm.findIndex(h => ['所属班级编号', '班级编号', '入班码', '班级码', 'classcodes', 'classcode'].includes(h))
  const hasHeader = accountCol >= 0 || nameCol >= 0
  if (!hasHeader) {
    accountCol = 0
    nameCol = 1
    classCol = 2
  }
  return { hasHeader, accountCol, nameCol, classCol }
}

export function parseAccountSpreadsheet(fileName, bytes, unzipSync) {
  if (!bytes || !bytes.length) throw new Error('文件为空')
  if (bytes.length > MAX_FILE_BYTES) throw new Error('文件体积超过 5MB 上限')
  const lower = String(fileName || '').toLowerCase()
  let grid
  if (lower.endsWith('.csv')) {
    const text = new TextDecoder('utf-8', { fatal: false }).decode(bytes)
    grid = parseCsv(text)
  } else if (lower.endsWith('.xlsx')) {
    if (bytes.length < 4 || bytes[0] !== 0x50 || bytes[1] !== 0x4b) {
      throw new Error('无效的 .xlsx 文件格式（请使用标准 Excel 2007+ 文件）')
    }
    let totalXml = 0
    const files = unzipSync(bytes, {
      filter(file) {
        const keep = file.name === 'xl/sharedStrings.xml' || /^xl\/worksheets\/sheet\d+\.xml$/i.test(file.name)
        if (!keep) return false
        totalXml += file.originalSize || 0
        if (totalXml > MAX_XML_BYTES) throw new Error('表格内容过大，已拦截解压')
        return true
      },
    })
    const sheetNames = Object.keys(files)
      .filter(name => /^xl\/worksheets\/sheet\d+\.xml$/i.test(name))
      .sort((a, b) => Number(a.match(/\d+/)?.[0] || 0) - Number(b.match(/\d+/)?.[0] || 0))
    if (!sheetNames.length) throw new Error('未在 Excel 文件中找到工作表')
    const dec = new TextDecoder('utf-8', { fatal: false })
    const shared = files['xl/sharedStrings.xml'] ? parseSharedStrings(dec.decode(files['xl/sharedStrings.xml'])) : []
    grid = parseSheetXml(dec.decode(files[sheetNames[0]]), shared)
  } else {
    throw new Error('仅支持 .xlsx 或 .csv 格式的表格文件')
  }

  const nonEmpty = grid.filter(r => r.some(cell => String(cell ?? '').trim() !== ''))
  if (!nonEmpty.length) throw new Error('表格中没有可导入的数据行')

  const { hasHeader, accountCol, nameCol, classCol } = detectColumns(nonEmpty[0])
  const dataRows = hasHeader ? nonEmpty.slice(1) : nonEmpty
  if (!dataRows.length) throw new Error('表格中仅包含表头，未检测到账号数据行')
  if (dataRows.length > MAX_ROWS) {
    throw new Error(`单次最多导入 ${MAX_ROWS} 行，当前文件包含 ${dataRows.length} 行，请分批导入`)
  }

  const extracted = dataRows.map((cells, idx) => ({
    rowNo: hasHeader ? idx + 2 : idx + 1,
    account: accountCol >= 0 ? String(cells[accountCol] ?? '').trim() : '',
    displayName: nameCol >= 0 ? String(cells[nameCol] ?? '').trim() : '',
    classCodesText: classCol >= 0 ? String(cells[classCol] ?? '').trim() : '',
  }))

  return {
    rows: validateImportRows(extracted),
    hasHeader,
  }
}
