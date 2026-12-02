#!/usr/bin/env bash
# 按 doc/开发规格/界面去AI味准则.md 找出能机械识别的“AI 味”写法。
# 用法：scripts/slop-check.sh [web|app]（默认两端都查）。有命中时退出码为 1。
# 确属例外的行，在同一行写 slop-ok 并说明原因（CSS 用 /* slop-ok: … */，XML 用 <!-- slop-ok: … -->）。
set -uo pipefail
cd "$(git rev-parse --show-toplevel)"
which=${1:-all}
out=$(mktemp)
trap 'rm -f "$out"' EXIT

# 规则 说明：从标准输入读 grep -Hn 的结果，去掉 slop-ok 行和注释行后记下来
report() {
  grep -v 'slop-ok' | grep -vE '^[^:]+:[0-9]+: *(//|<!--|/?\*)' \
    | awk -v tag="  [$1] $2" '{ print $0 tag }' >>"$out" || true
}
# 表情与装饰符号（macOS 的 grep 没有 -P，用 perl）
emoji() { perl -CSD -ne 'print "$ARGV:$.:$_" if /[\x{2705}\x{2713}\x{2714}\x{2728}\x{1F300}-\x{1FAFF}]/; close ARGV if eof' "$@"; }

if [ "$which" = all ] || [ "$which" = web ]; then
  W=web/src
  css=$(find "$W" -name '*.vue' -o -name '*.css')
  src=$(find "$W" -name '*.vue' -o -name '*.ts')
  grep -HnE 'inset +-?[0-9.]+px +0 +0|border-left *:|border-inline-start *:' $css | report V1 '色条或内阴影假边框'
  grep -HnE '::?(before|after) *\{[^}]*border-radius: *50%' $css | grep -v 'switch' | report V3 '文字前的装饰圆点'
  grep -HnE 'gradient\(' $css | report V4 '渐变'
  grep -HnoE 'border-radius: *[0-9.]+px' $css | grep -vE 'border-radius: *(8|12|999)px' | report V5 '圆角不在两档（8px / 12px）之内'
  grep -HnE 'content: *"[^"]*[^" -~][^"]*"' $css | report V6 'CSS 塞进来的文字'
  emoji $src | report V7 '表情或装饰符号'
  grep -HnE '请先|您|哦|啦|～|！|温馨' $src | report C2/C4 '请先、客套或语气词'
fi

if [ "$which" = all ] || [ "$which" = app ]; then
  R=android/app/src/main/res
  S=$R/values/strings.xml
  grep -HnE '<gradient' "$R"/drawable/*.xml | report V4 '渐变'
  grep -HnoE '(android:[a-zA-Z]*[rR]adius|cornerRadius)="[0-9.]+dp"' "$R"/drawable/*.xml "$R"/layout/*.xml \
    | grep -vE '"(8|16|999)dp"' | report V5 '圆角不在两档（8dp / 16dp）之内，应引用 radius_small / radius_large'
  grep -HnE '<dimen name="[^"]*(radius|corner)[^"]*">[0-9.]+dp' "$R"/values/dimens.xml \
    | grep -vE '>(8|16|999)dp<' | report V5 '圆角令牌不在两档之内'
  emoji "$S" | report V7 '表情或装饰符号'
  grep -HnE '·[^<]*·' "$S" | report C1 '一行里两个以上“·”'
  grep -HnE '>请' "$S" | report C2 '“请”开头'
  grep -HnE '请先|您|哦|啦|～|！|温馨' "$S" | report C4 '请先、客套或语气词'
fi

cat "$out"
n=$(wc -l <"$out" | tr -d ' ')
echo "共 $n 处"
[ "$n" -eq 0 ]
