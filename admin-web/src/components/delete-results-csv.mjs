const cell = value => {
  let text = String(value ?? '')
  if (/^[\s]*[=+@\-\t\r]/.test(text)) text = "'" + text
  return '"' + text.replaceAll('"', '""') + '"'
}

export function buildDeleteResultsCsv(items) {
  const rows = items.map(item => [item.id, item.title, item.className, item.classCode, item.success ? '成功' : '失败', item.message].map(cell).join(','))
  return '\ufeff' + ['材料ID,材料标题,班级名称,班级编号,结果,原因', ...rows].join('\r\n')
}
