#!/usr/bin/env node

/**
 * check-duplicate-error-codes.mjs
 *
 * Build-time duplicate errorCode gate (observability-trace-roadmap WI10, Plan 2617).
 *
 * Scans all `*Errors.java` under nop-* module dirs (src/main) for error code
 * definitions, in four call forms (multiline-tolerant statement extraction):
 *   1. ErrorCode.define("code", desc...)
 *   2. define("code", desc...)                      (static import)
 *   3. ErrorCode.define(<int status>, "code", ...)  (status overload; code = arg 2)
 *   4. define(SIMPLE_CONST + "code", ...)           (prefix concat; simple same-file
 *      String constants folded; chained + "lit" segments supported)
 * A code argument that is not resolvable to a single string literal is an
 * explicit violation (no silent skip).
 *
 * Also scans conf-level "app.errors.yaml" mapping files (main/conf and per-module
 * conf) for duplicate keys within one file.
 *
 * Violations (exit 1):
 *   [duplicate-code]    same code ID defined at 2+ sites
 *   [unresolvable-code] code argument not resolvable to a string literal
 *   [duplicate-yaml-key] duplicate mapping key in one yaml file
 *   [unreadable-file]   file that should be scanned but cannot be read/parsed
 *
 * Usage:
 *   node ai-dev/tools/check-duplicate-error-codes.mjs            # real scan, exit 0 = clean
 *   node ai-dev/tools/check-duplicate-error-codes.mjs --json
 *   node ai-dev/tools/check-duplicate-error-codes.mjs --fixture <file.java> --expect-violation
 *       # negative-sample self-test: fixture must produce >= 1 violation (exit 0 if flagged)
 */

import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, relative } from 'node:path';
import process from 'node:process';

const REPO_ROOT = join(import.meta.dirname, '..', '..');

function listJavaErrorsFiles(dir, out = []) {
  let entries;
  try {
    entries = readdirSync(dir);
  } catch {
    return out;
  }
  for (const name of entries) {
    const p = join(dir, name);
    let st;
    try {
      st = statSync(p);
    } catch {
      continue;
    }
    if (st.isDirectory()) {
      if (name === 'target' || name === '_gen') continue;
      listJavaErrorsFiles(p, out);
    } else if (name.endsWith('Errors.java')) {
      out.push(p);
    }
  }
  return out;
}

function listYamlFiles(dir, out = []) {
  let entries;
  try {
    entries = readdirSync(dir);
  } catch {
    return out;
  }
  for (const name of entries) {
    const p = join(dir, name);
    let st;
    try {
      st = statSync(p);
    } catch {
      continue;
    }
    if (st.isDirectory()) {
      if (name === 'target' || name === '_gen') continue;
      listYamlFiles(p, out);
    } else if (name === 'app.errors.yaml') {
      out.push(p);
    }
  }
  return out;
}

// strip comments but keep string literals intact (naive but sufficient for these files)
function stripComments(src) {
  let out = '';
  let i = 0;
  let inStr = false;
  let inChar = false;
  while (i < src.length) {
    const c = src[i];
    const n = src[i + 1];
    if (inStr) {
      out += c;
      if (c === '\\') {
        out += n ?? '';
        i += 2;
        continue;
      }
      if (c === '"') inStr = false;
      i++;
      continue;
    }
    if (inChar) {
      out += c;
      if (c === '\\') {
        out += n ?? '';
        i += 2;
        continue;
      }
      if (c === "'") inChar = false;
      i++;
      continue;
    }
    if (c === '"') {
      inStr = true;
      out += c;
      i++;
      continue;
    }
    if (c === "'") {
      inChar = true;
      out += c;
      i++;
      continue;
    }
    if (c === '/' && n === '/') {
      while (i < src.length && src[i] !== '\n') i++;
      continue;
    }
    if (c === '/' && n === '*') {
      i += 2;
      while (i < src.length && !(src[i] === '*' && src[i + 1] === '/')) i++;
      i += 2;
      continue;
    }
    out += c;
    i++;
  }
  return out;
}

// collect simple same-file String constants for prefix-concat folding: NAME = "..."
function collectStringConstants(src) {
  const consts = new Map();
  const re = /(?:String|final\s+String)\s+([A-Z][A-Z0-9_]*)\s*=\s*"((?:[^"\\]|\\.)*)"/g;
  let m;
  while ((m = re.exec(src)) !== null) {
    consts.set(m[1], m[2]);
  }
  return consts;
}

// given the argument text of a define() call at index i, return
// { code, form } or { violation } — folding simple CONST + "lit" chains
function extractCodeArg(args, stringConsts) {
  const first = args[0].trim();
  // form 4 / plain literal: starts with a quote, or CONST + "..." chain
  if (first.startsWith('"')) {
    // single literal, or chained literal concatenation "a" + "b" + ...
    const chainRe = /^"(?:[^"\\]|\\.)*"(?:\s*\+\s*"(?:[^"\\]|\\.)*")*$/;
    if (chainRe.test(first)) {
      const parts = first.match(/"(?:[^"\\]|\\.)*"/g) ?? [];
      return { code: parts.map((p) => p.slice(1, -1)).join(''), form: 'literal' };
    }
    return { violation: `malformed string literal code argument: ${first.slice(0, 60)}` };
  }
  const concatRe = /^([A-Z][A-Z0-9_]*)\s*((?:\+\s*(?:"(?:[^"\\]|\\.)*"|[A-Z][A-Z0-9_]*)\s*)+)$/;
  const cm = concatRe.exec(first);
  if (cm) {
    let value = stringConsts.get(cm[1]);
    if (value === undefined) {
      return { violation: `unresolvable prefix constant ${cm[1]} in code argument: ${first.slice(0, 60)}` };
    }
    // fold remaining + segments
    const segRe = /\+\s*(?:"((?:[^"\\]|\\.)*)"|([A-Z][A-Z0-9_]*))/g;
    let sm;
    while ((sm = segRe.exec(cm[2])) !== null) {
      if (sm[1] !== undefined) {
        value += sm[1];
      } else {
        const c = stringConsts.get(sm[2]);
        if (c === undefined) {
          return { violation: `unresolvable constant ${sm[2]} in code argument: ${first.slice(0, 60)}` };
        }
        value += c;
      }
    }
    return { code: value, form: 'prefix-concat' };
  }
  // form 3: status overload — arg 1 is int literal or int-ish constant, code at arg 2
  if (args.length >= 2) {
    if (/^\d+$/.test(first)) {
      const second = args[1].trim();
      if (/^"(?:[^"\\]|\\.)*"$/.test(second)) {
        return { code: second.slice(1, -1), form: 'status-overload' };
      }
      return { violation: `non-literal code argument in status overload: ${second.slice(0, 60)}` };
    }
    // identifier arg1 + literal arg2 → treat as status-overload constant form
    const second = args[1].trim();
    if (/^[A-Z][A-Z0-9_]*$/.test(first) && /^"(?:[^"\\]|\\.)*"$/.test(second)) {
      return { code: second.slice(1, -1), form: 'status-overload-const' };
    }
  }
  return { violation: `unresolvable code argument: ${first.slice(0, 60)}` };
}

// split top-level args of a define(...) call body (balanced, string-aware)
function splitArgs(body) {
  const args = [];
  let depth = 0;
  let cur = '';
  let inStr = false;
  for (let i = 0; i < body.length; i++) {
    const c = body[i];
    if (inStr) {
      cur += c;
      if (c === '\\') {
        cur += body[i + 1] ?? '';
        i++;
        continue;
      }
      if (c === '"') inStr = false;
      continue;
    }
    if (c === '"') {
      inStr = true;
      cur += c;
      continue;
    }
    if (c === '(' || c === '[') depth++;
    if (c === ')' || c === ']') depth--;
    if (c === ',' && depth === 0) {
      args.push(cur);
      cur = '';
      continue;
    }
    cur += c;
  }
  if (cur.trim()) args.push(cur);
  return args;
}

function scanJavaFile(filePath, relPath) {
  const violations = [];
  const defs = [];
  let src;
  try {
    src = stripComments(readFileSync(filePath, 'utf8'));
  } catch (e) {
    violations.push({ kind: 'unreadable-file', file: relPath, line: 0, text: String(e) });
    return { violations, defs };
  }
  const stringConsts = collectStringConstants(src);
  const re = /(?<![\w.])(?:ErrorCode\s*\.\s*)?define\s*\(/g;
  let m;
  while ((m = re.exec(src)) !== null) {
    // balanced-paren extraction of the call body
    let depth = 1;
    let i = m.index + m[0].length;
    let inStr = false;
    const start = i;
    while (i < src.length && depth > 0) {
      const c = src[i];
      if (inStr) {
        if (c === '\\') i++;
        else if (c === '"') inStr = false;
        i++;
        continue;
      }
      if (c === '"') inStr = true;
      else if (c === '(') depth++;
      else if (c === ')') depth--;
      i++;
    }
    if (depth !== 0) {
      violations.push({ kind: 'unresolvable-code', file: relPath, line: lineOf(src, m.index), text: 'unbalanced define( call' });
      continue;
    }
    const body = src.slice(start, i - 1);
    const args = splitArgs(body);
    if (args.length === 0) continue;
    const line = lineOf(src, m.index);
    const res = extractCodeArg(args, stringConsts);
    if (res.violation) {
      violations.push({ kind: 'unresolvable-code', file: relPath, line, text: res.violation });
      continue;
    }
    defs.push({ code: res.code, form: res.form, file: relPath, line });
  }
  return { violations, defs };
}

function lineOf(src, idx) {
  let line = 1;
  for (let i = 0; i < idx; i++) if (src[i] === '\n') line++;
  return line;
}

function scanYamlFile(filePath, relPath) {
  const violations = [];
  let src;
  try {
    src = readFileSync(filePath, 'utf8');
  } catch (e) {
    violations.push({ kind: 'unreadable-file', file: relPath, line: 0, text: String(e) });
    return violations;
  }
  const seen = new Map();
  const lines = src.split('\n');
  for (let i = 0; i < lines.length; i++) {
    const km = /^([^\s#][^:]*?):/.exec(lines[i]);
    if (!km) continue;
    const key = km[1].trim();
    if (seen.has(key)) {
      violations.push({
        kind: 'duplicate-yaml-key',
        file: relPath,
        line: i + 1,
        text: `duplicate key "${key}" (first at line ${seen.get(key)})`,
      });
    } else {
      seen.set(key, i + 1);
    }
  }
  return violations;
}

function scan() {
  const violations = [];
  const allDefs = [];
  const javaFiles = [];
  for (const name of readdirSync(REPO_ROOT)) {
    if (!name.startsWith('nop-')) continue;
    const p = join(REPO_ROOT, name);
    if (!statSync(p).isDirectory()) continue;
    listJavaErrorsFiles(p, javaFiles);
  }
  for (const f of javaFiles) {
    const { violations: v, defs } = scanJavaFile(f, relative(REPO_ROOT, f));
    violations.push(...v);
    allDefs.push(...defs);
  }
  for (const f of listYamlFiles(REPO_ROOT)) {
    violations.push(...scanYamlFile(f, relative(REPO_ROOT, f)));
  }
  // duplicate code IDs across all definitions
  const byCode = new Map();
  for (const d of allDefs) {
    if (!byCode.has(d.code)) byCode.set(d.code, []);
    byCode.get(d.code).push(d);
  }
  for (const [code, sites] of byCode) {
    if (sites.length > 1) {
      for (const s of sites) {
        violations.push({
          kind: 'duplicate-code',
          file: s.file,
          line: s.line,
          text: `code "${code}" defined ${sites.length} times (all sites: ${sites.map((x) => `${x.file}:${x.line}`).join(', ')})`,
        });
      }
    }
  }
  return { violations, totalDefs: allDefs.length, files: javaFiles.length };
}

const args = process.argv.slice(2);
const json = args.includes('--json');
const fixtureIdx = args.indexOf('--fixture');
if (fixtureIdx !== -1) {
  const fixture = args[fixtureIdx + 1];
  const { violations, defs } = scanJavaFile(fixture, fixture);
  // duplicate detection within the fixture's own definitions
  const byCode = new Map();
  for (const d of defs) {
    if (!byCode.has(d.code)) byCode.set(d.code, []);
    byCode.get(d.code).push(d);
  }
  for (const [code, sites] of byCode) {
    if (sites.length > 1) {
      violations.push({
        kind: 'duplicate-code',
        file: fixture,
        line: sites[0].line,
        text: `code "${code}" defined ${sites.length} times`,
      });
    }
  }
  if (violations.length === 0) {
    console.error(`fixture ${fixture} produced NO violation — scanner is broken`);
    process.exit(1);
  }
  console.log(`PASS: fixture ${fixture} flagged ${violations.length} violation(s):`);
  for (const v of violations) console.log(`  [${v.kind}] ${v.text}`);
  process.exit(0);
}

const { violations, totalDefs, files } = scan();
if (json) {
  console.log(JSON.stringify({ ok: violations.length === 0, totalDefs, files, violations }, null, 2));
} else if (violations.length === 0) {
  console.log(`PASS: ${totalDefs} error code definitions across ${files} *Errors.java files, no duplicates`);
} else {
  console.error(`FAIL: ${violations.length} violation(s) across ${totalDefs} definitions / ${files} files:`);
  for (const v of violations) console.error(`  [${v.kind}] ${v.file}:${v.line}  ${v.text}`);
}
process.exit(violations.length === 0 ? 0 : 1);
