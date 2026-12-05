#!/usr/bin/env node
// FT6.2（plan 2607）：跨仓协议符合性双向对账 runner
// 1) 协议文件 md5 双端对账（gateway main resources vs flux 上游 canonical）
// 2) 双端符合性测试各自跑（Java: TestProtocolConformance；flux: protocol-conformance.test.ts）
// 用法：node ai-dev/tools/protocol-conformance-diff.mjs [--flux <flux-repo-path>]
import { execSync, spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const repoRoot = resolve(dirname(fileURLToPath(import.meta.url)), "../..");
const fluxIdx = process.argv.indexOf('--flux');
const fluxRoot = fluxIdx >= 0 ? process.argv[fluxIdx + 1] : '/Users/abc/app/nop-chaos-flux';
const files = ['methods.schema.json', 'fixtures.json', 'rpc-envelope.schema.json'];
const javaDir = join(repoRoot, 'nop-dev-tools/nop-devtools-gateway/src/main/resources/protocol');
const fluxDir = join(fluxRoot, 'packages/nop-debugger/protocol');

let failed = false;
for (const f of files) {
  const a = join(javaDir, f), b = join(fluxDir, f);
  if (!existsSync(a) || !existsSync(b)) { console.log(`MISSING ${f}`); failed = true; continue; }
  const ha = createHash('md5').update(readFileSync(a)).digest('hex');
  const hb = createHash('md5').update(readFileSync(b)).digest('hex');
  console.log(`${ha === hb ? 'MD5-OK ' : 'MD5-DIFF'} ${f} ${ha}`);
  if (ha !== hb) failed = true;
}

if (process.argv.includes('--skip-tests')) process.exit(failed ? 1 : 0);

console.log('--- Java conformance (nop-ib 降级说明见 12-05 日志，直接 mvnw 模块级) ---');
const java = spawnSync('./mvnw', ['-o', 'test', '-pl', 'nop-dev-tools/nop-devtools-gateway',
  '-Dtest=TestProtocolConformance'], { cwd: repoRoot, encoding: 'utf8' });
const javaTail = (java.stdout ?? '').split('\n').filter(l => l.includes('Tests run:')).pop();
console.log(javaTail ?? `java exit=${java.status}`);
if (java.status !== 0) failed = true;

console.log('--- flux conformance (vitest 单文件) ---');
const flux = spawnSync('pnpm', ['vitest', 'run', 'src/protocol/protocol-conformance.test.ts'],
  { cwd: join(fluxRoot, 'packages/nop-debugger'), encoding: 'utf8' });
const fluxTail = (flux.stdout ?? '').split('\n').filter(l => /Test Files|Tests /.test(l)).join(' | ');
console.log(fluxTail || `flux exit=${flux.status}`);
if (flux.status !== 0) failed = true;

console.log(failed ? 'CONFORMANCE-DIFF: FAILED' : 'CONFORMANCE-DIFF: ALL-AGREE');
process.exit(failed ? 1 : 0);
