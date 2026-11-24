#!/usr/bin/env bash
# XLang 类型检查报错基线扫描（roadmap T1 / plan 2590）
#
# 用途：在显式开启 nop.xlang.type-inference.enabled=true 的状态下跑全仓测试，
#       收集所有 `nop_xlang_type_inference_error` WARN，产出逐条清单 + 聚合表。
#
# 用法：bash ai-dev/tools/type-inference-baseline/run-scan.sh [scan-name]
#   scan-name 默认 scan-$(date +%Y%m%d-%H%M%S)；产物落 _tmp/type-inference-baseline/<scan-name>/
#
# 设计要点（plan 2590）：
# - 扫描自身显式置开关（CLI -D），不依赖环境配置
# - -fae：失败模块不中断 reactor（root pom 显式 <testFailureIgnore>false</testFailureIgnore>
#   压制 CLI -Dmaven.test.failure.ignore，2026-11-24 实测裁定；-fae 为 reactor 级继续，够用）
# - -Dsurefire.redirectTestOutputToFile=true：测试 JVM stdout 落各模块
#   target/surefire-reports/*-output.txt，消除 -T 1C 多 fork 行交错；
#   WARN 模块归属来自报告文件路径
# - 软失败语义：类型推导 WARN 不中断编译，扫描不改变测试成败；
#   测试失败集单独收集（collect-warns.sh）
# - 收集须在 target 目录被清理前执行
set -u

NAME="${1:-scan-$(date +%Y%m%d-%H%M%S)}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
OUT="$ROOT/_tmp/type-inference-baseline/$NAME"
mkdir -p "$OUT"

cd "$ROOT"
echo "[run-scan] commit=$(git rev-parse HEAD)" | tee "$OUT/meta.txt"
echo "[run-scan] start=$(date '+%F %T')" | tee -a "$OUT/meta.txt"

# 预清理陈旧 surefire 报告（surefire 不删除上次运行残留的 XML，防旧 WARN 混入）
find "$ROOT" -type d -name surefire-reports -path "*/target/*" -prune -exec rm -rf {} + 2>/dev/null

# 外层超时防挂死（root pom 曾有单 fork 挂 1h20m 事件；全仓 6h 上限）
timeout 21600 ./mvnw test -T 1C -fae \
  -Dnop.xlang.type-inference.enabled=true \
  -Dmaven.test.failure.ignore=true \
  -Dsurefire.redirectTestOutputToFile=true \
  > "$OUT/mvn-stdout.log" 2>&1
MVN_EXIT=$?
echo "[run-scan] mvn exit=$MVN_EXIT end=$(date '+%F %T')" | tee -a "$OUT/meta.txt"

bash "$(dirname "${BASH_SOURCE[0]}")/collect-warns.sh" "$NAME"
echo "[run-scan] done: $OUT"
