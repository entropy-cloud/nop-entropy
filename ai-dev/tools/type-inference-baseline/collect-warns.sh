#!/usr/bin/env bash
# WARN 收集与聚合（roadmap T1 / plan 2590）
#
# 输入通道：一次 run-scan.sh 运行后的各模块 target/surefire-reports/TEST-*.xml
#   （测试 JVM stdout 由 surefire 写入每个测试类的 <system-out> CDATA；
#    实测 -Dsurefire.redirectTestOutputToFile=true 与 -DredirectTestOutputToFile=true
#    在本仓 surefire 3.2.2 下均不落 -output.txt，2026-11-24 探针裁定——XML 为定案通道）
#
# 输出（落 _tmp/type-inference-baseline/<scan-name>/）：
#   warns-all.tsv     逐条原始行（模块、测试类、原始 WARN 行，已反转义）
#   warns-dedup.tsv   去重条目（模块、errorCode、完整 WARN 行）
#   agg-module-code.tsv  模块 × 错误码聚合（去重口径）
#   summary.md        总数（出现次数 / 去重条目双口径）+ 聚合表 + 失败集
#   test-failures.txt 扫描期间失败用例
#
# 解析纪律（plan 2590）：WARN 行实锚格式为
#   [SourceLocation]: NopException[seq=N,...,errorCode=nop.err.xlang.type-infer.*,params={...},desc=...]
# 只解析 errorCode= 与行首定位；不依赖 desc 模板渲染内容。
set -u

NAME="${1:-scan}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
OUT="$ROOT/_tmp/type-inference-baseline/$NAME"
mkdir -p "$OUT"

MARKER="nop_xlang_type_inference_error: "

unescape() { sed -E -e 's/^.*<system-out><!\[CDATA\[//' -e 's/&lt;/</g' -e 's/&gt;/>/g' -e 's/&quot;/"/g' -e 's/&apos;/'"'"'/g' -e 's/&amp;/\&/g'; }

: > "$OUT/warns-all.tsv"
find "$ROOT" -path "*/target/surefire-reports/TEST-*.xml" -type f -print0 2>/dev/null |
while IFS= read -r -d '' f; do
  # 模块归属：报告路径 <repo>/<module-path>/target/...；测试类：文件名 TEST-<class>.xml
  mod=$(printf '%s' "${f#$ROOT/}" | sed 's|/target/surefire-reports/.*||')
  cls=$(basename "$f" .xml); cls=${cls#TEST-}
  # 提取 system-out 段中的 WARN 标记行（CDATA 内，需反转义）
  awk "/$MARKER/{print}" "$f" | unescape |
    awk -v m="$mod" -v c="$cls" -v OFS='\t' '{print m, c, $0}'
done >> "$OUT/warns-all.tsv"

TOTAL=$(wc -l < "$OUT/warns-all.tsv" | tr -d ' ')

# 去重条目：模块 + errorCode + 规范化行（剥时间戳/logger 前缀与 seq 参数，避免同错误因时间戳不同而分裂）
awk -F'\t' '{print $1"\t"$3}' "$OUT/warns-all.tsv" |
  sed -E "s/$MARKER//" |
  sed -E -e 's/[0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]{3} \[[^]]*\] WARN [^ ]+ -- //' -e 's/seq=[0-9]+,?//' |
  awk -F'\t' -v OFS='\t' '{
    line=$2; err="";
    if (match(line, /errorCode=[^,}]*/)) err=substr(line, RSTART+10, RLENGTH-10);
    print $1, err, line
  }' | sort -u > "$OUT/warns-dedup.tsv"
DEDUP=$(wc -l < "$OUT/warns-dedup.tsv" | tr -d ' ')

awk -F'\t' '{print $1"\t"$2}' "$OUT/warns-dedup.tsv" | sort | uniq -c | sort -k2 > "$OUT/agg-module-code.tsv"

# 失败集：surefire XML 的 <testsuite> 行属性（audit Minor-① 修复：按行 grep 而非 head -2，
# 规避 <?xml 声明占行与属性跨行折行漏检；极端折行时仍以 mvn-stdout.log Reactor Summary 为准）
: > "$OUT/test-failures.txt"
find "$ROOT" -path "*/target/surefire-reports/TEST-*.xml" -type f 2>/dev/null | while read -r x; do
  grep -h -m1 "<testsuite " "$x" 2>/dev/null |
  grep -oE '(failures|errors)="[0-9]+"' |
  awk -v x="${x#$ROOT/}" -F'"' '{
    if ($2+0 > 0) { print x; exit } }'
done | sort -u > "$OUT/test-failures.txt"

{
  echo "# XLang type-inference WARN baseline — $NAME"
  echo "- total occurrences: $TOTAL"
  echo "- unique entries: $DEDUP"
  echo "- modules affected: $(cut -f1 "$OUT/warns-dedup.tsv" | sort -u | wc -l | tr -d ' ')"
  echo "- distinct errorCodes: $(cut -f2 "$OUT/warns-dedup.tsv" | sort -u | wc -l | tr -d ' ')"
  echo ""
  echo "## module x errorCode (unique entries)"
  echo '```'
  cat "$OUT/agg-module-code.tsv"
  echo '```'
  echo ""
  echo "## test failures seen during scan"
  echo '```'
  cat "$OUT/test-failures.txt"
  echo '```'
} > "$OUT/summary.md"

echo "[collect-warns] total=$TOTAL dedup=$DEDUP out=$OUT"
