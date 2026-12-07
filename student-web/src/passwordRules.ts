export const passwordHint = '密码须为 8 至 25 位，只能含数字、大小写字母和 ! ? - + * / . ^'
const allowed = /^[0-9A-Za-z!?+\-*/.^]{8,25}$/

export function invalidRegisterPassword(value: string) {
  if (!value) return '请输入密码。'
  if (value === '12345678') return '新密码不能与默认密码 12345678 相同'
  if (!allowed.test(value)) return passwordHint
  return ''
}
