export const passwordHint = '密码至少 8 个字符、UTF-8 最多 72 字节，只能含数字、大小写字母和 ! ? - + * / . ^'
export const defaultPassword = '12345678'
const allowed = /^[0-9A-Za-z!?+\-*/.^]+$/

/** 新密码（注册或改密）的前端校验；返回空字符串表示通过。服务端仍会再次校验。 */
export function invalidNewPassword(value: string) {
  if (!value) return '请输入密码。'
  if (value.length < 8) return '密码至少 8 个字符。'
  if (new TextEncoder().encode(value).length > 72) return '密码 UTF-8 编码最多 72 字节。'
  if (!allowed.test(value)) return '密码只能包含数字、大小写字母和 ! ? - + * / . ^。'
  if (value === defaultPassword) return '新密码不能与默认密码 12345678 相同。'
  return ''
}

export const invalidRegisterPassword = invalidNewPassword
