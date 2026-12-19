#!/usr/bin/env node

/**
 * scan-otel-imports.mjs
 *
 * Zero-dependency gate for observability-trace-roadmap WI1 (Plan 2616 Phase 2):
 * core modules must NOT import OpenTelemetry directly — they may only depend on the
 * internal trace facade in io.nop.api.core.trace (nop-api-core).
 *
 * Guarded modules (design §3.2 / roadmap "零依赖原则"):
 *   nop-core, nop-xlang, nop-orm, nop-biz, nop-graphql, nop-api-core
 * OTel allow-zone (NOT guarded): nop-observability (the adapter module) and the
 * runtime starters (nop-spring-*-starter / nop-quarkus-*-starter) that wire the
 * OTel runtime — WI2/Plan 2620 adjudication.
 *
 * Usage:
 *   node ai-dev/tools/scan-otel-imports.mjs             # exit 0 = clean, 1 = violations
 *   node ai-dev/tools/scan-otel-imports.mjs --json      # machine-readable output
 *   node ai-dev/tools/scan-otel-imports.mjs --fixture <file> --expect-violation
 *       # negative-sample self-test: file must be flagged (exit 0 if flagged)
 */

import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, relative, sep } from 'node:path';
import process from 'node:process';

const REPO_ROOT = join(import.meta.dirname, '..', '..');

const GUARDED_MODULES = [
  'nop-kernel/nop-core',
  'nop-kernel/nop-xlang',
  'nop-persistence/nop-orm',
  'nop-biz',
  'nop-graphql',
  'nop-kernel/nop-api-core',
];

const OTEL_IMPORT_RE = /import\s+(static\s+)?io\.opentelemetry\./;

function listJavaFiles(dir, out = []) {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    const st = statSync(p);
    if (st.isDirectory()) listJavaFiles(p, out);
    else if (name.endsWith('.java')) out.push(p);
  }
  return out;
}

function scan() {
  const violations = [];
  for (const mod of GUARDED_MODULES) {
    const srcMain = join(REPO_ROOT, mod, 'src', 'main', 'java');
    let files = [];
    try {
      files = listJavaFiles(srcMain);
    } catch {
      continue; // module dir not present in this worktree
    }
    for (const f of files) {
      const content = readFileSync(f, 'utf8');
      const lines = content.split('\n');
      for (let i = 0; i < lines.length; i++) {
        if (OTEL_IMPORT_RE.test(lines[i])) {
          violations.push({
            module: mod,
            file: relative(REPO_ROOT, f),
            line: i + 1,
            text: lines[i].trim(),
          });
        }
      }
    }
  }
  return violations;
}

function selfTest(fixture, expectViolation) {
  const content = readFileSync(fixture, 'utf8');
  const flagged = content
    .split('\n')
    .some((l) => OTEL_IMPORT_RE.test(l));
  if (expectViolation && !flagged) {
    console.error(`fixture ${fixture} was NOT flagged — scanner is broken`);
    process.exit(1);
  }
  if (expectViolation) {
    console.log(`PASS: fixture ${fixture} correctly flagged as violation`);
    process.exit(0);
  }
}

const args = process.argv.slice(2);
const json = args.includes('--json');
const fixtureIdx = args.indexOf('--fixture');
if (fixtureIdx !== -1) {
  selfTest(args[fixtureIdx + 1], args.includes('--expect-violation'));
}

const violations = scan();
if (json) {
  console.log(JSON.stringify({ ok: violations.length === 0, violations }, null, 2));
} else if (violations.length === 0) {
  console.log(
    `PASS: no io.opentelemetry imports in guarded modules (${GUARDED_MODULES.join(', ')})`
  );
} else {
  console.error(`FAIL: ${violations.length} OTel import(s) found in guarded modules:`);
  for (const v of violations)
    console.error(`  ${v.file}:${v.line}  ${v.text}`);
}
process.exit(violations.length === 0 ? 0 : 1);
