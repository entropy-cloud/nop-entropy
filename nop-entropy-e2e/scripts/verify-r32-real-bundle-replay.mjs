#!/usr/bin/env node
/**
 * R3.2 exit drill (plan 2720): real-business-bundle deterministic replay.
 *   login → (optional) ReplayDriver__clearEntity for recorded entities →
 *   ReplayDriver__replay(bundleDir) → assertions:
 *   allMatched=true, stepCount>=1, no blocking-severity captureGaps.
 *
 * Usage:
 *   node verify-r32-real-bundle-replay.mjs --base-url http://127.0.0.1:18119 \
 *     --bundle-dir <absolute path to recorded bundle> [--out <dir>]
 */
import { mkdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';

const args = process.argv.slice(2);
function arg(name, fallback) {
  const i = args.indexOf(`--${name}`);
  return i >= 0 ? args[i + 1] : fallback;
}
const baseUrl = arg('base-url', 'http://127.0.0.1:18119').replace(/\/$/, '');
const bundleDir = arg('bundle-dir');
const outDir = path.resolve(arg('out', '_tmp/r32-artifacts'));
mkdirSync(outDir, { recursive: true });

function fail(message) {
  console.error(`[r32] FAIL: ${message}`);
  process.exit(1);
}
function assert(condition, message) {
  if (!condition) fail(message);
}

assert(bundleDir, '--bundle-dir is required (absolute path to a recorded bundle)');

const login = await fetch(`${baseUrl}/r/LoginApi__login`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' }),
});
assert(login.ok, `login failed: HTTP ${login.status}`);
const token = (await login.json()).data.accessToken;
assert(token, 'login returned no accessToken');

const gql = async (query) => {
  const response = await fetch(`${baseUrl}/graphql`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
    body: JSON.stringify({ query }),
  });
  const json = await response.json();
  assert(!json.errors, `graphql error: ${JSON.stringify(json.errors ?? json).slice(0, 300)}`);
  return json.data;
};

const replayRaw = await gql(
  `{ ReplayDriver__replay(bundleDir: "${bundleDir.replaceAll('"', '\\"')}") }`);
const replay = JSON.parse(replayRaw.ReplayDriver__replay);

assert(replay.allMatched === true, `allMatched !== true: ${JSON.stringify(replay).slice(0, 400)}`);
assert(replay.stepCount >= 1, `stepCount ${replay.stepCount} < 1`);
const blocking = (replay.captureGaps || []).filter((g) => g.severity === 'blocking' || g.severity === 'blocking-for-h2');
assert(blocking.length === 0, `blocking captureGaps present: ${JSON.stringify(blocking).slice(0, 300)}`);

writeFileSync(path.join(outDir, 'replay-result.json'), JSON.stringify(replay, null, 2));
console.log(`[r32] OK allMatched=${replay.allMatched} stepCount=${replay.stepCount} captureGaps=${(replay.captureGaps || []).length}`);
