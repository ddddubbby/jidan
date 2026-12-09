// 账号密码的规则（多租户方案 9.3），磅秤员与租户管理员共用：6 至 20 位，字母、数字、英文符号，空格只能在中间。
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
  // 与后端同一条规则（可见 ASCII，空格只能在中间），显示一次的密码才能逐字照念、照输。
  // 按钮上分两句短话，免得窄屏挤出对话框；后端合成一句
  if (/[^\x20-\x7E]/.test(password)) return '只能用字母数字和英文符号'
  if (/^ | $/.test(password)) return '首尾不能有空格'
  return ''
}
