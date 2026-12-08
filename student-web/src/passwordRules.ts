export const passwordHint = '密码至少 8 个字符、UTF-8 最多 72 字节，只能含数字、大小写字母和 ! ? - + * / . ^'
const allowed = /^[0-9A-Za-z!?+\-*/.^]+$/

export function invalidRegisterPassword(value: string) {
  if (!value) return '请输入密码。'
  if (value === '12345678') return '新密码不能与默认密码 12345678 相同'
  const bytes = new TextEncoder().encode(value).length
  if (value.length < 8 || bytes > 72 || !allowed.test(value)) return passwordHint
  return ''
}
