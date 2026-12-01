#!/usr/bin/env node
/**
 * WI2 冗余基线扫描（机械命中，无推断）。
 *
 * 对 docs-for-ai/、ai-dev/design/、各模块 README 做模式扫描，产出：
 *   1. 规范性文档中的状态 token 行（done/todo/planned 状态行，SSOT 规则只允许 roadmap/plan 状态块）
 *   2. 规范性文档中的时间演化标记（Last updated / 更新于 / Created / 变更记录 / 历史）
 *   3. 规范性文档中的 plan/WI 编号引用（交付状态泄漏）
 *   4. module-groups.md 超长模块行（默认阈值 500 字符）
 *   5. 跨文档完全重复的长行（≥180 字符出现于 ≥2 个文档 —— 潜在 full-form 副本）
 *
 * 规范性文档范围（Document Classes，见 docs-for-ai/00-start-here/truth-and-precedence.md）：
 *   docs-for-ai 全目录、ai-dev/design 全目录、ai-dev 各子目录 00-guide、各模块目录 README.md
 * 排除：_gen/、_ 前缀文件、node_modules、ai-dev/{analysis,logs,plans,audits,bugs,testing,backlog,discussions,archived,lessons,skills}
 *
 * 用法：
 *   node ai-dev/tools/scan-doc-redundancy.mjs                # 人类可读报告
 *   node ai-dev/tools/scan-doc-redundancy.mjs --json         # JSON 输出（供门禁消费）
 *   node ai-dev/tools/scan-doc-redundancy.mjs --baseline <allowlist.json> --strict
 *       # 与基线比对：不允许出现基线之外的新命中；--strict 时命中数超过基线即退出码 1
 */
import fs from 'node:fs';
import path from 'node:path';

const ROOT = path.resolve(import.meta.dirname, '..');
const REPO = path.resolve(ROOT, '..');
const LINE_DUP_MIN_LEN = 180;
const MODULE_ROW_MAX = 500;

const TIME_SENSITIVE_DIRS = new Set([
  'analysis', 'logs', 'plans', 'audits', 'bugs', 'testing', 'backlog',
  'discussions', 'archived', 'archive', 'articles', 'inputs', 'references', 'lessons', 'skills',
]);

function* walk(dir) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    if (e.name.startsWith('_') || e.name === 'node_modules' || e.name === 'target') continue;
    const p = path.join(dir, e.name);
    if (e.isDirectory()) yield* walk(p);
    else if (e.name.endsWith('.md')) yield p;
  }
}

function isNormative(rel) {
  // docs-for-ai 全目录
  if (rel.startsWith('docs-for-ai/')) return true;
  // ai-dev/design 与各子目录 00-*-guide
  if (rel.startsWith('ai-dev/design/')) return true;
  if (rel.match(/^ai-dev\/[^/]+\/00-[^/]*\.md$/)) return true;
  // 仓库内模块目录 README.md（模块子目录任意层级 README）
  if (!rel.startsWith('ai-dev/') && rel.endsWith('/README.md') && !rel.startsWith('demo/')) return true;
  return false;
}

function collectNormative() {
  const files = [];
  for (const base of ['docs-for-ai', 'ai-dev', 'nop-kernel', 'nop-core-framework', 'nop-persistence',
    'nop-service-framework', 'nop-auth', 'nop-job', 'nop-task', 'nop-wf', 'nop-sys', 'nop-report',
    'nop-rule', 'nop-batch', 'nop-dyn', 'nop-file', 'nop-credential', 'nop-retry', 'nop-tcc',
    'nop-metadata', 'nop-stream', 'nop-ai', 'nop-tools', 'nop-duckdb', 'nop-graph', 'nop-code',
    'nop-cluster', 'nop-format', 'nop-dev-tools', 'nop-datav', 'nop-message', 'nop-network',
    'nop-plugin', 'nop-git', 'nop-integration', 'nop-spring', 'nop-quarkus']) {
    const abs = path.join(REPO, base);
    if (!fs.existsSync(abs)) continue;
    for (const f of walk(abs)) files.push(path.relative(REPO, f));
  }
  // docs-for-ai / ai-dev 根散件
  for (const f of walk(path.join(REPO, 'docs-for-ai'))) {
    const rel = path.relative(REPO, f);
    if (!files.includes(rel)) files.push(rel);
  }
  for (const f of walk(path.join(REPO, 'ai-dev', 'design'))) {
    const rel = path.relative(REPO, f);
    if (!files.includes(rel)) files.push(rel);
  }
  return files.filter(f => !f.split('/').some(seg => TIME_SENSITIVE_DIRS.has(seg)));
}

const PATTERNS = [
  { id: 'status-token', re: /^[-*> ]*(状态|Status)\s*[:：]\s*(done|todo|planned|in progress|completed|blocked|done\b|landed)/i },
  { id: 'time-marker', re: /(Last updated|更新于|Created:|Created on|创建于|变更记录|更新记录|Change ?log|历史版本)/i },
  { id: 'plan-ref', re: /\bplan \d{3,4}\b/i },
  { id: 'wi-ref', re: /\bWI ?\d+\b/ },
];

function scan() {
  const findings = [];
  const longLines = new Map(); // line -> Set(file)
  const normative = collectNormative();

  for (const rel of normative) {
    const abs = path.join(REPO, rel);
    let lines;
    try { lines = fs.readFileSync(abs, 'utf8').split('\n'); } catch { continue; }
    lines.forEach((line, i) => {
      for (const p of PATTERNS) {
        if (p.re.test(line)) {
          findings.push({ type: p.id, file: rel, line: i + 1, excerpt: line.trim().slice(0, 160) });
        }
      }
      const t = line.trim();
      if (t.length >= LINE_DUP_MIN_LEN) {
        if (!longLines.has(t)) longLines.set(t, new Set());
        longLines.get(t).add(rel);
      }
    });
  }

  // module-groups 超长行
  const mg = path.join(REPO, 'docs-for-ai/01-repo-map/module-groups.md');
  if (fs.existsSync(mg)) {
    fs.readFileSync(mg, 'utf8').split('\n').forEach((line, i) => {
      if (line.startsWith('|') && line.length > MODULE_ROW_MAX) {
        findings.push({ type: 'module-row-too-long', file: 'docs-for-ai/01-repo-map/module-groups.md', line: i + 1, excerpt: `len=${line.length} :: ${line.slice(0, 100)}...` });
      }
    });
  }

  // 跨文档重复长行
  const dups = [];
  for (const [line, files] of longLines) {
    if (files.size >= 2) {
      dups.push({ excerpt: line.slice(0, 160), files: [...files] });
    }
  }

  return { generatedAt: new Date().toISOString(), findings, duplicateLongLines: dups, normativeDocCount: normative.length };
}

function main() {
  const args = process.argv.slice(2);
  const jsonOut = args.includes('--json');
  const baselineIdx = args.indexOf('--baseline');
  const strict = args.includes('--strict');
  const result = scan();

  if (baselineIdx >= 0) {
    const baseline = JSON.parse(fs.readFileSync(args[baselineIdx + 1], 'utf8'));
    const baseCount = baseline.totalFindings;
    const now = result.findings.length;
    const newHits = countNewHits(baseline, result);
    if (strict && now > baseCount) {
      console.error(`FAIL: findings ${now} > baseline ${baseCount} (new hits: ${newHits})`);
      printNewHits(baseline, result);
      process.exit(1);
    }
    console.log(jsonOut
      ? JSON.stringify({ ok: now <= baseCount, now, baseline: baseCount, newHits })
      : `findings now=${now}, baseline=${baseCount}, new=${newHits} -> ${now <= baseCount ? 'OK' : 'REGRESSED'}`);
    return;
  }

  if (jsonOut) { console.log(JSON.stringify(result, null, 2)); return; }

  const byType = {};
  for (const f of result.findings) byType[f.type] = (byType[f.type] || 0) + 1;
  console.log(`# redundancy scan (normative docs: ${result.normativeDocCount})`);
  console.log(`by type:`, byType);
  for (const f of result.findings.slice(0, 200)) {
    console.log(`[${f.type}] ${f.file}:${f.line} :: ${f.excerpt}`);
  }
  if (result.findings.length > 200) console.log(`... ${result.findings.length - 200} more`);
  console.log(`\n# duplicate long lines (>=${LINE_DUP_MIN_LEN} chars in >=2 docs): ${result.duplicateLongLines.length}`);
  for (const d of result.duplicateLongLines.slice(0, 100)) {
    console.log(`[dup] ${d.files.join(' | ')}\n      :: ${d.excerpt}`);
  }
}

function keyOf(f) { return `${f.type}|${f.file}|${f.excerpt.slice(0, 80)}`; }
function countNewHits(baseline, result) {
  const base = new Set((baseline.findings || []).map(keyOf));
  return result.findings.filter(f => !base.has(keyOf(f))).length;
}
function printNewHits(baseline, result) {
  const base = new Set((baseline.findings || []).map(keyOf));
  for (const f of result.findings.filter(f => !base.has(keyOf(f)))) {
    console.error(`  [${f.type}] ${f.file}:${f.line} :: ${f.excerpt}`);
  }
}

main();
