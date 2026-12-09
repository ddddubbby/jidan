// 账号密码的规则（多租户方案 9.3），磅秤员与租户管理员共用：6 至 20 位，不限字符种类。
// 长度按 UTF-16 计，与后端 @Size 一致。

/** 预填值：与后端生成的一样，6 位数字 100000–999999。只在 900000 的整倍数以内取，免得取模偏向小数。 */
export function newPassword(): string {
  const n = new Uint32Array(1)
  do crypto.getRandomValues(n)
  while (n[0] >= 900000 * 4772)
  return String(100000 + (n[0] % 900000))
}

/** 不合格的原因，写在保存按钮上；合格时为空串。 */
export function passwordProblem(password: string): string {
  if (password.length < 6) return '密码至少 6 位'
  if (password.length > 20) return '密码最多 20 位'
  // 与后端一致：登录按 Java 的 trim() 判空，去掉的是 U+0020 及以下的字符
  if (/^[\x00-\x20]*$/.test(password)) return '密码不能全是空格'
  return ''
}
