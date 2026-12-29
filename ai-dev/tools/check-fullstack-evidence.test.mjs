import test, { after } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { fileURLToPath } from 'node:url';

const repoRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const validator = path.join(repoRoot, 'ai-dev', 'tools', 'check-fullstack-evidence.mjs');
const tempBase = path.join(repoRoot, '_tmp', `check-fullstack-evidence-test-${process.pid}`);
const fixedTime = '2026-12-29T12:00:00+08:00';
const rawBody = '{"ok":true}\n';
const rawSha = createHash('sha256').update(rawBody).digest('hex');

after(() => {
  fs.rmSync(tempBase, { recursive: true, force: true });
});

function baseManifest(evidenceId) {
  return {
    schemaVersion: 1,
    evidenceId,
    title: 'validator self-test fixture',
    profile: 'backend-module-test',
    capturedAt: fixedTime,
    archivedAt: fixedTime,
    repositories: {
      backend: {
        repo: 'fixture-repo',
        commit: 'a'.repeat(40),
        dirty: false,
        dirtyPaths: [],
        dirtyPathsComplete: true,
        dirtyDiffSha256: null,
        provenanceNote: 'clean fixture tree'
      },
      frontend: {
        status: 'notCaptured',
        reason: 'backend-only validator fixture',
        repo: null,
        commit: null
      }
    },
    environment: {
      os: 'test-os',
      arch: 'test-arch',
      jdk: 'test-jdk',
      nopIbVersion: '0.1.0',
      nopIbJobId: 'job-fixture'
    },
    invocation: {
      cwd: '.',
      command: 'node --test fixture',
      shell: 'sh',
      exitCode: 0,
      startedAt: fixedTime,
      finishedAt: fixedTime
    },
    testSummary: [{ module: 'fixture-module', run: 1, failed: 0, errors: 0, skipped: 0 }],
    flux: {
      status: 'notCaptured',
      reason: 'backend-only validator fixture',
      runId: null,
      testCaseId: null
    },
    artifacts: [{
      id: 'raw-json',
      storage: 'repo',
      path: 'raw/result.json',
      mediaType: 'application/json',
      bytes: Buffer.byteLength(rawBody),
      sha256: rawSha
    }],
    knownCaptureGaps: []
  };
}

function writeCase(name, mutate) {
  const evidenceId = `validator-${name}`;
  const dir = path.join(tempBase, evidenceId);
  fs.mkdirSync(path.join(dir, 'raw'), { recursive: true });
  fs.writeFileSync(path.join(dir, 'raw', 'result.json'), rawBody);
  const manifest = baseManifest(evidenceId);
  if (mutate) mutate(manifest, dir);
  fs.writeFileSync(path.join(dir, 'manifest.json'), JSON.stringify(manifest, null, 2));
  return dir;
}

function runValidator(dir) {
  return spawnSync(process.execPath, [validator, dir], { encoding: 'utf8' });
}

function assertInvalid(result, pattern) {
  assert.notEqual(result.status, 0, `expected non-zero exit, stdout=${result.stdout} stderr=${result.stderr}`);
  assert.match(result.stderr, pattern);
}

function externalArtifact() {
  return {
    id: 'remote-json',
    storage: 'external',
    locator: 'https://example.org/objects/abc?versionId=deadbeef',
    mediaType: 'application/json',
    bytes: 12,
    sha256: 'b'.repeat(64),
    retrieval: 'download the exact versionId object',
    verification: {
      checkedAt: fixedTime,
      method: 'sha256 of downloaded object',
      outcome: 'match'
    }
  };
}

test('valid repo-stored evidence exits 0', () => {
  const dir = writeCase('valid');
  const result = runValidator(dir);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /^OK validator-valid$/m);
  assert.match(result.stdout, /repoArtifacts=1 externalArtifacts=0/);
});

test('a valid external artifact is metadata-only and does not fail local presence checks', () => {
  const dir = writeCase('valid-external', (m) => {
    m.artifacts.push(externalArtifact());
  });
  const result = runValidator(dir);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /repoArtifacts=1 externalArtifacts=1 \(external metadata only; not locally verified\)/);
});

test('optional app repository provenance uses the structured repo contract', () => {
  const dir = writeCase('valid-app-repo', (m) => {
    m.repositories.app = {
      repo: 'erp-app',
      commit: 'c'.repeat(40),
      dirty: true,
      dirtyPaths: ['src/main/java/app/Example.java'],
      dirtyPathsComplete: true,
      dirtyDiffSha256: 'd'.repeat(64),
      provenanceNote: 'app proof runs against this explicit local snapshot'
    };
  });
  const result = runValidator(dir);
  assert.equal(result.status, 0, result.stderr);
});

test('invalid optional app repository fields are rejected with their path', () => {
  const dir = writeCase('invalid-app-repo', (m) => {
    m.repositories.app = {
      repo: 'erp-app',
      commit: 'not-a-commit',
      dirty: 'yes',
      dirtyPaths: ['../outside'],
      dirtyPathsComplete: true,
      dirtyDiffSha256: null
    };
    m.repositories.app.unexpected = true;
  });
  const result = runValidator(dir);
  assertInvalid(result, /repositories\.app\.provenanceNote: missing required field/);
  assert.match(result.stderr, /repositories\.app\.commit: invalid format/);
  assert.match(result.stderr, /repositories\.app\.dirty: must be a boolean/);
  assert.match(result.stderr, /repositories\.app\.unexpected: unexpected field/);
});

test('missing required field is rejected with its field name', () => {
  const dir = writeCase('missing-title', (m) => { delete m.title; });
  assertInvalid(runValidator(dir), /manifest\.title: missing required field/);
});

test('wrong field type is rejected', () => {
  const dir = writeCase('wrong-type', (m) => { m.testSummary[0].run = '1'; });
  assertInvalid(runValidator(dir), /testSummary\[0\]\.run: must be a non-negative integer/);
});

test('wrong enum value is rejected', () => {
  const dir = writeCase('wrong-enum', (m) => { m.flux.status = 'unknown'; });
  assertInvalid(runValidator(dir), /manifest\.flux\.status: must be recorded, notCaptured or notApplicable/);
});

test('wrong artifact byte count is rejected', () => {
  const dir = writeCase('bad-bytes', (m) => { m.artifacts[0].bytes += 1; });
  assertInvalid(runValidator(dir), /artifacts\[0\]\.bytes: expected \d+, actual \d+/);
});

test('wrong artifact SHA-256 is rejected', () => {
  const dir = writeCase('bad-sha', (m) => { m.artifacts[0].sha256 = '0'.repeat(64); });
  assertInvalid(runValidator(dir), /artifacts\[0\]\.sha256: expected 0{64}, actual [0-9a-f]{64}/);
});

test('parent-directory path traversal is rejected', () => {
  const dir = writeCase('traversal', (m) => { m.artifacts[0].path = '../outside.json'; });
  assertInvalid(runValidator(dir), /artifacts\[0\]\.path: must be a normalized relative POSIX path/);
});

test('symlink escaping the evidence directory is rejected', () => {
  const outside = path.join(tempBase, 'outside-dir');
  fs.mkdirSync(outside, { recursive: true });
  fs.writeFileSync(path.join(outside, 'result.json'), rawBody);
  const dir = writeCase('symlink', (_m, evidenceDir) => {
    fs.rmSync(path.join(evidenceDir, 'raw'), { recursive: true, force: true });
    fs.symlinkSync(outside, path.join(evidenceDir, 'raw'), 'dir');
  });
  assertInvalid(runValidator(dir), /artifacts\[0\]\.path: symlink escapes the evidence directory/);
});

test('incomplete external artifact metadata is rejected', () => {
  const dir = writeCase('bad-external', (m) => {
    const a = externalArtifact();
    a.verification.outcome = 'mismatch';
    delete a.retrieval;
    m.artifacts.push(a);
  });
  const result = runValidator(dir);
  assertInvalid(result, /artifacts\[1\]\.retrieval: missing required field/);
  assert.match(result.stderr, /artifacts\[1\]\.verification\.outcome: must be 'match'/);
});

test('external latest alias is rejected', () => {
  const dir = writeCase('external-latest', (m) => {
    const a = externalArtifact();
    a.locator = 'https://example.org/objects/latest';
    m.artifacts.push(a);
  });
  assertInvalid(runValidator(dir), /locator: mutable branch alias is not allowed/);
});

test('external raw main-branch URL is rejected', () => {
  const dir = writeCase('external-main-branch', (m) => {
    const a = externalArtifact();
    a.locator = 'https://raw.githubusercontent.com/org/repo/main/bundle.zip';
    m.artifacts.push(a);
  });
  assertInvalid(runValidator(dir), /locator: mutable branch alias is not allowed/);
});

test('external URL with no version anchor is rejected', () => {
  const dir = writeCase('external-no-version', (m) => {
    const a = externalArtifact();
    a.locator = 'https://example.org/objects/bundle.zip';
    m.artifacts.push(a);
  });
  assertInvalid(runValidator(dir), /locator: must contain an immutable version anchor/);
});

test('external feature-branch URL is rejected', () => {
  const dir = writeCase('external-feature-branch', (m) => {
    const a = externalArtifact();
    a.locator = 'https://github.com/org/repo/blob/feature/x/bundle.zip';
    m.artifacts.push(a);
  });
  assertInvalid(runValidator(dir), /locator: must contain an immutable version anchor/);
});

test('external URL pinned to a 40-hex commit is accepted', () => {
  const dir = writeCase('external-commit-pin', (m) => {
    const a = externalArtifact();
    a.locator = `https://raw.githubusercontent.com/org/repo/${'d'.repeat(40)}/bundle.zip`;
    m.artifacts.push(a);
  });
  const result = runValidator(dir);
  assert.equal(result.status, 0, result.stderr);
});

test('unresolvable supersedes reference is rejected', () => {
  const dir = writeCase('bad-supersedes', (m) => {
    m.supersedes = { evidenceId: 'missing-packet', manifestSha256: 'c'.repeat(64) };
  });
  assertInvalid(runValidator(dir), /manifest\.supersedes: superseded manifest not found/);
});
