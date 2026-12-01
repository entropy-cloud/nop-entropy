#!/usr/bin/env node
/**
 * GraphIR 纯度门禁（graph-ir-and-builder-design.md §3.2 不变量 1；roadmap WI2/WI10）。
 *
 * 检查 io.nop.stream.core.model.graph 包对以下类型零编译依赖：
 *   - io.nop.stream.**.operators（算子实现）
 *   - 函数接口 / bean 类型（除 IR 包自身与声明的允许面外，任何 io.nop.stream.* 依赖）
 *
 * 判据与 Java 侧 TestGraphIRPurity 一致（CI 内强制执行点）；本脚本供本地/CI 命令行使用。
 *
 * 用法：node ai-dev/tools/check-stream-ir-purity.mjs [--ir-dir <dir>]
 * 退出码：0 = 通过；1 = 有违规或包目录缺失。
 */
import fs from 'node:fs';
import path from 'node:path';

const defaultIrDir = 'nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/model/graph';
const args = process.argv.slice(2);
let irDir = defaultIrDir;
const dirIdx = args.indexOf('--ir-dir');
if (dirIdx >= 0 && args[dirIdx + 1]) irDir = args[dirIdx + 1];

const IR_PACKAGE = 'io.nop.stream.core.model.graph.';
const FORBIDDEN_PREFIX = 'io.nop.stream.';
const importRe = /^\s*import\s+(?:static\s+)?([\w.]+)\s*;/;

if (!fs.existsSync(irDir) || !fs.statSync(irDir).isDirectory()) {
  console.error(`[stream-ir-purity] FAIL: IR package dir not found: ${irDir}`);
  process.exit(1);
}

const violations = [];
for (const file of fs.readdirSync(irDir)) {
  if (!file.endsWith('.java')) continue;
  const content = fs.readFileSync(path.join(irDir, file), 'utf8');
  for (const line of content.split('\n')) {
    const m = importRe.exec(line);
    if (!m) continue;
    const imported = m[1];
    if (imported.startsWith(FORBIDDEN_PREFIX) && !imported.startsWith(IR_PACKAGE)) {
      violations.push(`${file}: import ${imported}`);
    }
  }
}

if (violations.length > 0) {
  console.error('[stream-ir-purity] FAIL — GraphIR must not depend on executable stream types:');
  for (const v of violations) console.error('  ' + v);
  process.exit(1);
}

const fileCount = fs.readdirSync(irDir).filter((f) => f.endsWith('.java')).length;
console.log(`[stream-ir-purity] OK — ${fileCount} IR source files scanned, zero forbidden imports`);
