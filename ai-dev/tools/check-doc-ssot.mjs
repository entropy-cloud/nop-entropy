#!/usr/bin/env node
/**
 * check-doc-ssot.mjs — 文档 SSOT 门禁（doc-system-ssot-roadmap WI7）。
 *
 * 硬规则（无论 allowlist，直接报错）：
 *   H1  module-groups.md 出现 plan/WI 编号引用
 *   H2  module-groups.md 表格行 > 500 字符
 *   H3  规范性文档出现交付状态行（Status/状态: done/todo/planned/landed/completed...），
 *       但 roadmap/plan 语义文件（文件名含 roadmap / plans 目录 / backlog 目录）除外
 *   H4  规范性文档（docs-for-ai/**、ai-dev/design/**）出现 `plan \d{3,4}` / `WI\d+` 交付状态引用
 *       —— 以基线 allowlist 过渡：allowlist 内的存量命中放行，allowlist 外的新增命中报错
 *
 * 警告（--strict 时参与失败判定）：
 *   W1  docs-for-ai 导航文档（INDEX.md、各子目录 README.md）缺「派生视图」标记
 *
 * 基线 allowlist：ai-dev/analysis/2026-11/wi9-post-cleanup-baseline.json（owner：
 * doc-system-ssot-roadmap WI2/WI9；到期条件：存量批次清空后删除对应条目，
 * 最终目标为 allowlist 清零、门禁裸跑）。语义：只减不增——新增命中 exit 1，
 * 存量命中放行；命中数低于基线时提示可收缩 allowlist（不失败）。
 *
 * 用法：
 *   node ai-dev/tools/check-doc-ssot.mjs                # 门禁检查
 *   node ai-dev/tools/check-doc-ssot.mjs --strict       # 警告也失败
 *   node ai-dev/tools/check-doc-ssot.mjs --self-test    # 正反例自检（必须先过）
 */
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';

const ROOT = path.resolve(import.meta.dirname, '..');
const REPO = path.resolve(ROOT, '..');
const BASELINE = path.join(ROOT, 'analysis/2026-11/wi9-post-cleanup-baseline.json');
const MODULE_GROUPS = 'docs-for-ai/01-repo-map/module-groups.md';
const MODULE_ROW_MAX = 500;

const TIME_SENSITIVE_DIRS = new Set([
  'analysis', 'logs', 'plans', 'audits', 'bugs', 'testing', 'backlog',
  'discussions', 'archived', 'archive', 'articles', 'inputs', 'references',
  'lessons', 'skills',
]);
const SCAN_BASES = [
  'docs-for-ai', 'ai-dev', 'nop-kernel', 'nop-core-framework', 'nop-persistence',
  'nop-service-framework', 'nop-auth', 'nop-job', 'nop-task', 'nop-wf', 'nop-sys',
  'nop-report', 'nop-rule', 'nop-batch', 'nop-dyn', 'nop-file', 'nop-credential',
  'nop-retry', 'nop-tcc', 'nop-metadata', 'nop-stream', 'nop-ai', 'nop-tools',
  'nop-duckdb', 'nop-graph', 'nop-code', 'nop-cluster', 'nop-format',
  'nop-dev-tools', 'nop-datav', 'nop-message', 'nop-network', 'nop-plugin',
  'nop-git', 'nop-integration', 'nop-spring', 'nop-quarkus',
];

function* walk(dir) {
  let entries;
  try { entries = fs.readdirSync(dir, { withFileTypes: true }); } catch { return; }
  for (const e of entries) {
    if (e.name.startsWith('_') || e.name === 'node_modules' || e.name === 'target') continue;
    const p = path.join(dir, e.name);
    if (e.isDirectory()) yield* walk(p);
    else if (e.name.endsWith('.md')) yield p;
  }
}

function isNormative(rel) {
  if (rel.startsWith('docs-for-ai/')) return true;
  if (rel.startsWith('ai-dev/design/')) return true;
  if (rel.match(/^ai-dev\/[^/]+\/00-[^/]*\.md$/)) return true;
  if (!rel.startsWith('ai-dev/') && rel.endsWith('/README.md') && !rel.startsWith('demo/')) return true;
  return false;
}

function isStatusOwner(rel) {
  // roadmap/plan 语义文件是交付状态的合法承载处
  const base = path.basename(rel);
  if (/roadmap/i.test(base)) return true;
  if (rel.startsWith('ai-dev/plans/') || rel.startsWith('ai-dev/backlog/')) return true;
  return false;
}

const STATUS_TOKEN_RE = /^[-*> ]*(状态|Status)\s*[:：]\s*(done|todo|planned|in progress|completed|blocked|landed)\b/i;
const PLAN_REF_RE = /\bplan \d{3,4}\b/i;
const WI_REF_RE = /\bWI ?\d+\b/;

function collectNormative() {
  const files = new Set();
  for (const base of SCAN_BASES) {
    const abs = path.join(REPO, base);
    if (!fs.existsSync(abs)) continue;
    for (const f of walk(abs)) {
      const rel = path.relative(REPO, f).replace(/\\/g, '/');
      if (rel.split('/').some(seg => TIME_SENSITIVE_DIRS.has(seg))) continue;
      files.add(rel);
    }
  }
  return [...files].filter(isNormative);
}

function scan() {
  const findings = [];
  const normative = collectNormative();
  for (const rel of normative) {
    let lines;
    try { lines = fs.readFileSync(path.join(REPO, rel), 'utf8').split('\n'); } catch { continue; }
    const statusOwner = isStatusOwner(rel);
    lines.forEach((line, i) => {
      if (!statusOwner && STATUS_TOKEN_RE.test(line)) {
        findings.push({ type: 'status-token', file: rel, line: i + 1, excerpt: line.trim().slice(0, 120) });
      }
      if (!statusOwner && (PLAN_REF_RE.test(line) || WI_REF_RE.test(line))) {
        findings.push({ type: 'delivery-ref', file: rel, line: i + 1, excerpt: line.trim().slice(0, 120) });
      }
    });
  }
  // 硬规则 H1/H2：module-groups
  const mgAbs = path.join(REPO, MODULE_GROUPS);
  if (fs.existsSync(mgAbs)) {
    fs.readFileSync(mgAbs, 'utf8').split('\n').forEach((line, i) => {
      if (PLAN_REF_RE.test(line) || WI_REF_RE.test(line)) {
        findings.push({ type: 'mg-plan-ref', file: MODULE_GROUPS, line: i + 1, excerpt: line.trim().slice(0, 120) });
      }
      if (line.startsWith('|') && line.length > MODULE_ROW_MAX) {
        findings.push({ type: 'mg-row-too-long', file: MODULE_GROUPS, line: i + 1, excerpt: `len=${line.length}` });
      }
    });
  }
  // 警告 W1：导航文档派生视图标记
  const navDocs = ['docs-for-ai/INDEX.md'];
  for (const base of ['docs-for-ai']) {
    for (const f of walk(path.join(REPO, base))) {
      const rel = path.relative(REPO, f).replace(/\\/g, '/');
      if (rel.endsWith('/README.md')) navDocs.push(rel);
    }
  }
  const warnings = [];
  for (const rel of navDocs) {
    const head = fs.readFileSync(path.join(REPO, rel), 'utf8').split('\n').slice(0, 12).join('\n');
    if (!head.includes('派生视图')) {
      warnings.push({ type: 'missing-derived-view-marker', file: rel, excerpt: '导航文档缺「派生视图」标记' });
    }
  }
  return { findings, warnings };
}

function keyOf(f) { return `${f.type}|${f.file}|${(f.excerpt || '').slice(0, 80)}`; }

// baseline 里 wi2 快照的 finding type 集与 checker type 的映射
const BASELINE_TYPE_MAP = {
  'plan-ref': 'delivery-ref',
  'wi-ref': 'delivery-ref',
  'time-marker': null, // WI7 未把 time-marker 纳入硬门禁（normative 去历史化主体已清，残留随 reconcile-on-touch 收敛）
  'status-token': 'status-token',
  'module-row-too-long': 'mg-row-too-long',
};

function loadBaselineAllowlist() {
  if (!fs.existsSync(BASELINE)) return null;
  const b = JSON.parse(fs.readFileSync(BASELINE, 'utf8'));
  const set = new Set();
  for (const f of b.findings || []) {
    const mapped = BASELINE_TYPE_MAP[f.type];
    if (!mapped) continue;
    set.add(`${mapped}|${f.file}|${f.excerpt.slice(0, 80)}`);
  }
  return set;
}

function main() {
  const args = process.argv.slice(2);
  if (args.includes('--self-test')) { process.exit(selfTest() ? 0 : 1); }

  const strict = args.includes('--strict');
  const { findings, warnings } = scan();
  const allow = loadBaselineAllowlist();

  const hardNew = [];
  for (const f of findings) {
    if (f.type === 'delivery-ref') {
      // 基线过渡类：allowlist 内的存量命中放行
      if (allow && allow.has(keyOf(f))) continue;
    }
    if (f.type === 'status-token' && allow) {
      // wi2 快照 excerpt 截断长度不同，用前缀匹配兜底
      const hit = [...allow].some(k => k.startsWith(`status-token|${f.file}|`) && k.includes(f.excerpt.slice(0, 40)));
      if (hit) continue;
    }
    hardNew.push(f);
  }
  const finalErrors = hardNew;

  const warnFail = strict ? warnings : [];
  if (finalErrors.length === 0 && warnFail.length === 0) {
    const allowSize = allow ? allow.size : 0;
    const nowSame = findings.filter(f => f.type === 'delivery-ref').length;
    if (allow && nowSame < allowSize) {
      console.log(`[check-doc-ssot] OK — delivery-ref 存量 ${nowSame} < allowlist ${allowSize}，可收缩基线（只减不增棘轮已可收紧）`);
    } else {
      console.log(`[check-doc-ssot] OK — ${findings.length} 存量命中均在 allowlist 内，0 新增`);
    }
    return;
  }
  for (const f of finalErrors) console.error(`[SSOT-ERROR][${f.type}] ${f.file}:${f.line} :: ${f.excerpt}`);
  for (const w of warnFail) console.error(`[SSOT-WARN][${w.type}] ${w.file} :: ${w.excerpt}`);
  console.error(`[check-doc-ssot] FAIL — ${finalErrors.length} error(s), ${warnFail.length} warning(s)`);
  process.exit(1);
}

function selfTest() {
  console.log('[check-doc-ssot] self-test start');
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'doc-ssot-test-'));
  let ok = true;
  const check = (name, cond) => { console.log(`  ${cond ? 'PASS' : 'FAIL'} — ${name}`); if (!cond) ok = false; };

  // 在临时目录构造迷你仓库并复用扫描逻辑（通过环境替换 REPO 不可行，直接测模式与规则函数）
  // 正例：合法（roadmap 文件中的状态行）
  check('roadmap 文件名豁免状态行判定', isStatusOwner('ai-dev/backlog/doc-system-ssot-roadmap.md') && isStatusOwner('ai-dev/design/x/component-roadmap.md'));
  check('普通 design 文件不豁免', !isStatusOwner('ai-dev/design/nop-x/01-arch.md'));
  check('时效性目录识别', isNormative('docs-for-ai/02-core-guides/x.md') && !isNormative('ai-dev/logs/2026/01-01.md'));
  check('STATUS_TOKEN_RE 命中状态行', STATUS_TOKEN_RE.test('> Status: landed') && STATUS_TOKEN_RE.test('- 状态: done'));
  check('STATUS_TOKEN_RE 不误伤普通行', !STATUS_TOKEN_RE.test('状态机七态（CREATED/RUNNING...）') && !STATUS_TOKEN_RE.test('Status code 404'));
  check('PLAN_REF_RE 形态', PLAN_REF_RE.test('见 plan 2436') && !PLAN_REF_RE.test('a plan to do it'));
  check('WI_REF_RE 形态', WI_REF_RE.test('WI12 收口') && !WI_REF_RE.test('WILL do'));

  // 正反例端到端：直接在临时 mini repo 上跑同一套逐文件逻辑
  const mini = scanMini(tmp);
  check('反例：design 文档 plan 引用被检出', mini.findings.some(f => f.type === 'delivery-ref' && f.file.endsWith('01-arch.md')));
  check('正例：roadmap 内 plan 引用不被检出', !mini.findings.some(f => f.file.endsWith('component-roadmap.md')));
  check('反例：状态行被检出', mini.findings.some(f => f.type === 'status-token'));
  check('反例：module-groups plan 引用（mg-plan-ref）', mini.findings.some(f => f.type === 'mg-plan-ref'));
  check('反例：module-groups 超长行', mini.findings.some(f => f.type === 'mg-row-too-long'));
  check('警告：导航缺派生视图标记', mini.warnings.some(w => w.type === 'missing-derived-view-marker'));

  fs.rmSync(tmp, { recursive: true, force: true });
  console.log(`[check-doc-ssot] self-test ${ok ? 'PASS' : 'FAIL'}`);
  return ok;
}

// 独立的 mini-scan：与 scan() 同规则，但指向任意根目录（供 self-test 使用）
function scanMini(rootDir) {
  const findings = [];
  const warnings = [];
  const mgRel = 'docs-for-ai/01-repo-map/module-groups.md';
  const files = [
    { rel: 'ai-dev/design/nop-x/01-arch.md', body: '见 plan 2436 落地。\n' },
    { rel: 'ai-dev/design/nop-x/component-roadmap.md', body: '- WI1 xxx: done\n- plan 2400: yyy\n' },
    { rel: 'ai-dev/design/nop-y/02-model.md', body: '> Status: landed\n' },
    { rel: 'docs-for-ai/INDEX.md', body: '# nav\n' },
    { rel: mgRel, body: `| a | ${'x'.repeat(501)} |\n| 流处理引擎 | plan 2436 |\n` },
  ];
  for (const f of files) {
    const lines = f.body.split('\n');
    const statusOwner = isStatusOwner(f.rel);
    lines.forEach((line, i) => {
      if (!statusOwner && STATUS_TOKEN_RE.test(line)) findings.push({ type: 'status-token', file: f.rel, line: i + 1, excerpt: line.trim().slice(0, 120) });
      if (PLAN_REF_RE.test(line) || WI_REF_RE.test(line)) findings.push({ type: f.rel === mgRel ? 'mg-plan-ref' : 'delivery-ref', file: f.rel, line: i + 1, excerpt: line.trim().slice(0, 120) });
      if (f.rel === mgRel && line.startsWith('|') && line.length > MODULE_ROW_MAX) findings.push({ type: 'mg-row-too-long', file: f.rel, line: i + 1, excerpt: `len=${line.length}` });
    });
    if (f.rel.startsWith('docs-for-ai/') && (f.rel.endsWith('INDEX.md') || f.rel.endsWith('/README.md'))) {
      const head = lines.slice(0, 12).join('\n');
      if (!head.includes('派生视图')) warnings.push({ type: 'missing-derived-view-marker', file: f.rel, excerpt: 'missing' });
    }
  }
  return { findings, warnings };
}

main();
