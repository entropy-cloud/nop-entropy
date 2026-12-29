#!/usr/bin/env node
// Validator for ai-dev/audits/evidence/fullstack-trace-recorder/<evidenceId>/manifest.json.
// Zero dependencies: validates the documented contract and re-hashes repo-stored artifacts.

import fs from 'node:fs';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { pathToFileURL } from 'node:url';

const ID_RE = /^[a-z0-9][a-z0-9-]+$/;
const SHA256_RE = /^[0-9a-f]{64}$/;
const COMMIT_RE = /^[0-9a-f]{40,64}$/;
const TIMESTAMP_RE = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})$/;
const CAPTURE_STATUS = new Set(['recorded', 'notCaptured', 'notApplicable']);
const GAP_KINDS = new Set(['missing-artifact', 'stale-locator', 'not-captured', 'other']);
const MUTABLE_REF_TOKENS = new Set(['latest', 'main', 'master', 'develop', 'development', 'trunk', 'head']);
const VERSION_QUERY_KEYS = new Set([
  'versionid', 'version', 'sha256', 'sha1', 'digest', 'checksum', 'commit', 'revision', 'generation', 'x-amz-version-id'
]);

const ROOT_REQUIRED = [
  'schemaVersion', 'evidenceId', 'title', 'profile', 'capturedAt', 'archivedAt',
  'repositories', 'environment', 'invocation', 'testSummary', 'flux', 'artifacts',
  'knownCaptureGaps'
];
const ROOT_ALLOWED = new Set([...ROOT_REQUIRED, 'supersedes', 'notes']);

function isObject(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

function isInteger(value) {
  return typeof value === 'number' && Number.isInteger(value);
}

function isNonEmptyString(value) {
  return typeof value === 'string' && value.length > 0;
}

function validTimestamp(value) {
  return typeof value === 'string' && TIMESTAMP_RE.test(value) && Number.isFinite(Date.parse(value));
}

function checkObject(errors, value, field, required, allowed) {
  if (!isObject(value)) {
    errors.push(`${field}: must be an object`);
    return false;
  }
  for (const key of required) {
    if (!Object.prototype.hasOwnProperty.call(value, key)) {
      errors.push(`${field}.${key}: missing required field`);
    }
  }
  for (const key of Object.keys(value)) {
    if (!allowed.has(key)) {
      errors.push(`${field}.${key}: unexpected field`);
    }
  }
  return true;
}

function checkString(errors, value, field, { nullable = false, pattern = null, minLength = 1 } = {}) {
  if (value === null && nullable) return true;
  if (typeof value !== 'string') {
    errors.push(`${field}: must be a ${nullable ? 'string or null' : 'string'}`);
    return false;
  }
  if (value.length < minLength) {
    errors.push(`${field}: must be non-empty`);
    return false;
  }
  if (pattern && !pattern.test(value)) {
    errors.push(`${field}: invalid format`);
    return false;
  }
  return true;
}

function checkId(errors, value, field) {
  return checkString(errors, value, field, { pattern: ID_RE });
}

function checkTimestamp(errors, value, field) {
  if (!validTimestamp(value)) {
    errors.push(`${field}: must be an ISO-8601 timestamp with timezone offset`);
    return false;
  }
  return true;
}

function checkKeyset(errors, value, field, expected) {
  if (!isObject(value)) {
    errors.push(`${field}: must be an object`);
    return false;
  }
  for (const key of expected.required ?? []) {
    if (!Object.prototype.hasOwnProperty.call(value, key)) {
      errors.push(`${field}.${key}: missing required field`);
    }
  }
  for (const key of Object.keys(value)) {
    if (!expected.allowed.has(key)) errors.push(`${field}.${key}: unexpected field`);
  }
  return true;
}

function checkRelativePathSyntax(errors, value, field) {
  if (!isNonEmptyString(value)) {
    errors.push(`${field}: must be a non-empty relative POSIX path`);
    return false;
  }
  const segments = value.split('/');
  if (value.startsWith('/') || value.includes('\\') || value.includes('\0')
      || segments.some((s) => s === '' || s === '.' || s === '..')) {
    errors.push(`${field}: must be a normalized relative POSIX path without '..' or backslashes`);
    return false;
  }
  return true;
}

function validateCaptureStatus(errors, value, field, kind) {
  const fields = kind === 'frontend'
    ? ['status', 'reason', 'repo', 'commit']
    : ['status', 'reason', 'runId', 'testCaseId'];
  const allowed = new Set(fields);
  if (!checkKeyset(errors, value, field, { required: fields, allowed })) return;
  if (!CAPTURE_STATUS.has(value.status)) {
    errors.push(`${field}.status: must be recorded, notCaptured or notApplicable`);
    return;
  }
  const recorded = value.status === 'recorded';
  const reasonIsString = isNonEmptyString(value.reason);
  if (recorded && value.reason !== null) {
    errors.push(`${field}.reason: must be null when status=recorded`);
  }
  if (!recorded && !reasonIsString) {
    errors.push(`${field}.reason: must be a non-empty string when status=${value.status}`);
  }
  if (kind === 'frontend') {
    if (recorded) {
      checkString(errors, value.repo, `${field}.repo`);
      checkString(errors, value.commit, `${field}.commit`, { pattern: COMMIT_RE });
    } else {
      if (value.repo !== null) errors.push(`${field}.repo: must be null when status=${value.status}`);
      if (value.commit !== null) errors.push(`${field}.commit: must be null when status=${value.status}`);
    }
  } else if (recorded) {
    checkString(errors, value.runId, `${field}.runId`);
    checkString(errors, value.testCaseId, `${field}.testCaseId`);
  } else {
    if (value.runId !== null) errors.push(`${field}.runId: must be null when status=${value.status}`);
    if (value.testCaseId !== null) errors.push(`${field}.testCaseId: must be null when status=${value.status}`);
  }
}

function validateRepoState(errors, repo, field) {
  const required = ['repo', 'commit', 'dirty', 'dirtyPaths', 'dirtyPathsComplete', 'dirtyDiffSha256', 'provenanceNote'];
  if (!checkKeyset(errors, repo, field, { required, allowed: new Set(required) })) return;
  checkString(errors, repo.repo, `${field}.repo`);
  checkString(errors, repo.commit, `${field}.commit`, { pattern: COMMIT_RE });
  if (typeof repo.dirty !== 'boolean') errors.push(`${field}.dirty: must be a boolean`);
  if (typeof repo.dirtyPathsComplete !== 'boolean') {
    errors.push(`${field}.dirtyPathsComplete: must be a boolean`);
  }
  checkString(errors, repo.provenanceNote, `${field}.provenanceNote`);
  if (repo.dirtyDiffSha256 !== null) {
    checkString(errors, repo.dirtyDiffSha256, `${field}.dirtyDiffSha256`, { pattern: SHA256_RE });
  }
  if (!Array.isArray(repo.dirtyPaths)) {
    errors.push(`${field}.dirtyPaths: must be an array`);
  } else {
    const seen = new Set();
    repo.dirtyPaths.forEach((p, i) => {
      const pathField = `${field}.dirtyPaths[${i}]`;
      if (!checkRelativePathSyntax(errors, p, pathField)) return;
      if (seen.has(p)) errors.push(`${pathField}: duplicate path ${p}`);
      seen.add(p);
    });
  }
}

function validateBackend(errors, backend) {
  validateRepoState(errors, backend, 'manifest.repositories.backend');
}

function validateEnvironment(errors, env) {
  const required = ['os', 'arch', 'jdk', 'nopIbVersion', 'nopIbJobId'];
  if (!checkKeyset(errors, env, 'manifest.environment', { required, allowed: new Set(required) })) return;
  checkString(errors, env.os, 'manifest.environment.os');
  checkString(errors, env.arch, 'manifest.environment.arch');
  checkString(errors, env.jdk, 'manifest.environment.jdk');
  checkString(errors, env.nopIbVersion, 'manifest.environment.nopIbVersion', { nullable: true });
  checkString(errors, env.nopIbJobId, 'manifest.environment.nopIbJobId', { nullable: true });
}

function validateInvocation(errors, invocation) {
  const required = ['cwd', 'command', 'shell', 'exitCode', 'startedAt', 'finishedAt'];
  if (!checkKeyset(errors, invocation, 'manifest.invocation', { required, allowed: new Set(required) })) return;
  checkString(errors, invocation.cwd, 'manifest.invocation.cwd');
  checkString(errors, invocation.command, 'manifest.invocation.command');
  checkString(errors, invocation.shell, 'manifest.invocation.shell');
  if (!isInteger(invocation.exitCode)) errors.push('manifest.invocation.exitCode: must be an integer');
  const started = checkTimestamp(errors, invocation.startedAt, 'manifest.invocation.startedAt');
  const finished = checkTimestamp(errors, invocation.finishedAt, 'manifest.invocation.finishedAt');
  if (started && finished && Date.parse(invocation.startedAt) > Date.parse(invocation.finishedAt)) {
    errors.push('manifest.invocation: startedAt must not be after finishedAt');
  }
}

function validateTestSummary(errors, rows) {
  if (!Array.isArray(rows) || rows.length === 0) {
    errors.push('manifest.testSummary: must be a non-empty array');
    return;
  }
  const fields = ['module', 'run', 'failed', 'errors', 'skipped'];
  rows.forEach((row, i) => {
    const field = `manifest.testSummary[${i}]`;
    if (!checkKeyset(errors, row, field, { required: fields, allowed: new Set(fields) })) return;
    checkString(errors, row.module, `${field}.module`);
    for (const key of ['run', 'failed', 'errors', 'skipped']) {
      if (!isInteger(row[key]) || row[key] < 0) {
        errors.push(`${field}.${key}: must be a non-negative integer`);
      }
    }
    if (isInteger(row.failed) && isInteger(row.errors) && isInteger(row.run) && row.failed + row.errors > row.run) {
      errors.push(`${field}: failed + errors must not exceed run`);
    }
  });
}

function checkExternalLocator(errors, locator, field) {
  if (!checkString(errors, locator, field)) return;
  let parsed;
  try {
    parsed = new URL(locator);
  } catch {
    errors.push(`${field}: must be an absolute URL/URI`);
    return;
  }
  if (!parsed.protocol || !locator.includes('://')) {
    errors.push(`${field}: must include a URI scheme`);
    return;
  }
  const pieces = parsed.pathname.split('/').filter(Boolean);
  if (pieces.length === 0) {
    errors.push(`${field}: must include a path and an immutable version anchor, not only a host/latest alias`);
  }
  let decodedPath = parsed.pathname;
  try {
    decodedPath = decodeURIComponent(parsed.pathname);
  } catch {
    // A malformed percent escape is not an immutable anchor; the normal checks below reject it.
  }
  const pathTokens = decodedPath.split('/').filter(Boolean).map((piece) => piece.toLowerCase());
  if (pathTokens.some((piece) => MUTABLE_REF_TOKENS.has(piece)) || /(^|\/)refs\/heads(\/|$)/i.test(decodedPath)) {
    errors.push(`${field}: mutable branch alias is not allowed; pin an immutable version`);
  }
  for (const [key, value] of parsed.searchParams) {
    const lowerKey = key.toLowerCase();
    const lowerValue = value.toLowerCase();
    if (MUTABLE_REF_TOKENS.has(lowerValue)) {
      errors.push(`${field}: mutable query value '${value}' is not allowed; pin an immutable version`);
    }
    if ((lowerKey === 'ref' || lowerKey === 'branch' || lowerKey === 'tag')
        && !/^(?:[0-9a-f]{7,64}|v?\d+\.\d+\.\d+(?:[-+][0-9a-z.-]+)?)$/i.test(value)) {
      errors.push(`${field}: '${key}' query must be a commit hash or SemVer-like release, not a mutable ref`);
    }
  }
  const hexAnchor = pathTokens.some((piece) => /^[0-9a-f]{7,64}$/.test(piece));
  const semverAnchor = pathTokens.some((piece) => /^@?v?\d+\.\d+\.\d+(?:[-+][0-9a-z.-]+)?$/.test(piece));
  const queryAnchor = [...parsed.searchParams].some(([key, value]) => {
    const lowerKey = key.toLowerCase();
    if (!VERSION_QUERY_KEYS.has(lowerKey) || value.length === 0 || MUTABLE_REF_TOKENS.has(value.toLowerCase())) {
      return false;
    }
    if (lowerKey === 'version') return /^v?\d+(?:[._-]\d+)*(?:[-+][a-z0-9.-]+)?$/i.test(value);
    if (['sha256', 'sha1', 'digest', 'checksum'].includes(lowerKey)) return /^[0-9a-f]{7,128}$/i.test(value);
    if (['commit', 'revision'].includes(lowerKey)) return /^[0-9a-f]{7,64}$/i.test(value);
    return /^[A-Za-z0-9][A-Za-z0-9._+:-]{0,255}$/.test(value);
  });
  if (!hexAnchor && !semverAnchor && !queryAnchor && pieces.length > 0) {
    errors.push(`${field}: must contain an immutable version anchor: a 7-64 hex commit/digest path segment, a SemVer-like path segment, or a versionId/version/sha256/digest/commit query parameter`);
  }
}

function validateArtifacts(errors, artifacts, evidenceRoot) {
  if (!Array.isArray(artifacts) || artifacts.length === 0) {
    errors.push('manifest.artifacts: must be a non-empty array');
    return new Set();
  }
  const ids = new Set();
  artifacts.forEach((artifact, i) => {
    const field = `manifest.artifacts[${i}]`;
    if (!isObject(artifact)) {
      errors.push(`${field}: must be an object`);
      return;
    }
    if (!checkId(errors, artifact.id, `${field}.id`)) return;
    if (ids.has(artifact.id)) errors.push(`${field}.id: duplicate artifact id '${artifact.id}'`);
    ids.add(artifact.id);
    if (artifact.storage === 'repo') {
      const required = ['id', 'storage', 'path', 'mediaType', 'bytes', 'sha256'];
      if (!checkKeyset(errors, artifact, field, { required, allowed: new Set(required) })) return;
      checkString(errors, artifact.mediaType, `${field}.mediaType`);
      if (!isInteger(artifact.bytes) || artifact.bytes < 0) errors.push(`${field}.bytes: must be a non-negative integer`);
      checkString(errors, artifact.sha256, `${field}.sha256`, { pattern: SHA256_RE });
      if (!checkRelativePathSyntax(errors, artifact.path, `${field}.path`)) return;
      const candidate = path.resolve(evidenceRoot, artifact.path);
      const lexical = path.relative(evidenceRoot, candidate);
      if (lexical === '' || lexical === '..' || lexical.startsWith(`..${path.sep}`) || path.isAbsolute(lexical)) {
        errors.push(`${field}.path: escapes the evidence directory`);
        return;
      }
      let realCandidate;
      try {
        realCandidate = fs.realpathSync(candidate);
      } catch {
        errors.push(`${field}.path: artifact does not exist: ${artifact.path}`);
        return;
      }
      const realRelative = path.relative(evidenceRoot, realCandidate);
      if (realRelative === '..' || realRelative.startsWith(`..${path.sep}`) || path.isAbsolute(realRelative)) {
        errors.push(`${field}.path: symlink escapes the evidence directory: ${artifact.path}`);
        return;
      }
      let stat;
      try {
        stat = fs.statSync(realCandidate);
      } catch {
        errors.push(`${field}.path: cannot stat artifact: ${artifact.path}`);
        return;
      }
      if (!stat.isFile()) {
        errors.push(`${field}.path: artifact is not a regular file: ${artifact.path}`);
        return;
      }
      if (isInteger(artifact.bytes) && stat.size !== artifact.bytes) {
        errors.push(`${field}.bytes: expected ${artifact.bytes}, actual ${stat.size} for ${artifact.path}`);
      }
      if (typeof artifact.sha256 === 'string' && SHA256_RE.test(artifact.sha256)) {
        const actual = createHash('sha256').update(fs.readFileSync(realCandidate)).digest('hex');
        if (actual !== artifact.sha256) {
          errors.push(`${field}.sha256: expected ${artifact.sha256}, actual ${actual} for ${artifact.path}`);
        }
      }
      // R2.4（plan 2718）：归档纪律——redaction 断言工件必须携带完整 redactionProof
      //（ruleSetVersion + sensitiveColumnsFailClosed=true + maskHits>0），否则该证据包
      // 拒绝通过（无脱敏证明的 Bundle 不得归档）
      if (artifact.id === 'redaction-assertions' || artifact.id === 'redaction-assertions-json') {
        try {
          const parsed = JSON.parse(fs.readFileSync(realCandidate, 'utf8'));
          const r = parsed.redaction || {};
          if (!r.ruleSetVersion)
            errors.push(`${field}: redaction-assertions redactionProof missing ruleSetVersion (bundle must not be archived without proof)`);
          if (r.sensitiveColumnsFailClosed !== true && r.sensitiveColumnsFailClosed !== 'true')
            errors.push(`${field}: redaction-assertions redactionProof.sensitiveColumnsFailClosed must be true`);
          if (!Number.isInteger(parsed.maskHits) || parsed.maskHits <= 0)
            errors.push(`${field}: redaction-assertions maskHits must be > 0 (forward masking not evidenced)`);
          if (Array.isArray(parsed.leaks) && parsed.leaks.length > 0)
            errors.push(`${field}: redaction-assertions leaks must be empty`);
        } catch (e) {
          errors.push(`${field}: redaction-assertions artifact unreadable: ${e.message}`);
        }
      }
    } else if (artifact.storage === 'external') {
      const required = ['id', 'storage', 'locator', 'mediaType', 'bytes', 'sha256', 'retrieval', 'verification'];
      if (!checkKeyset(errors, artifact, field, { required, allowed: new Set(required) })) return;
      checkExternalLocator(errors, artifact.locator, `${field}.locator`);
      checkString(errors, artifact.mediaType, `${field}.mediaType`);
      if (!isInteger(artifact.bytes) || artifact.bytes < 0) errors.push(`${field}.bytes: must be a non-negative integer`);
      checkString(errors, artifact.sha256, `${field}.sha256`, { pattern: SHA256_RE });
      checkString(errors, artifact.retrieval, `${field}.retrieval`);
      const verification = artifact.verification;
      if (checkKeyset(errors, verification, `${field}.verification`, {
        required: ['checkedAt', 'method', 'outcome'], allowed: new Set(['checkedAt', 'method', 'outcome'])
      })) {
        checkTimestamp(errors, verification.checkedAt, `${field}.verification.checkedAt`);
        checkString(errors, verification.method, `${field}.verification.method`);
        if (verification.outcome !== 'match') {
          errors.push(`${field}.verification.outcome: must be 'match'`);
        }
      }
    } else {
      errors.push(`${field}.storage: must be repo or external`);
    }
  });
  return ids;
}

function validateGaps(errors, gaps, artifactIds) {
  if (!Array.isArray(gaps)) {
    errors.push('manifest.knownCaptureGaps: must be an array');
    return;
  }
  const gapIds = new Set();
  gaps.forEach((gap, i) => {
    const field = `manifest.knownCaptureGaps[${i}]`;
    const required = ['id', 'kind', 'description', 'artifactIds'];
    if (!checkKeyset(errors, gap, field, { required, allowed: new Set(required) })) return;
    if (checkId(errors, gap.id, `${field}.id`)) {
      if (gapIds.has(gap.id)) errors.push(`${field}.id: duplicate gap id '${gap.id}'`);
      gapIds.add(gap.id);
    }
    if (!GAP_KINDS.has(gap.kind)) {
      errors.push(`${field}.kind: must be missing-artifact, stale-locator, not-captured or other`);
    }
    checkString(errors, gap.description, `${field}.description`);
    if (!Array.isArray(gap.artifactIds)) {
      errors.push(`${field}.artifactIds: must be an array`);
      return;
    }
    const seen = new Set();
    gap.artifactIds.forEach((id, j) => {
      if (seen.has(id)) errors.push(`${field}.artifactIds[${j}]: duplicate artifact id '${id}'`);
      seen.add(id);
      if (!artifactIds.has(id)) errors.push(`${field}.artifactIds[${j}]: unknown artifact id '${id}'`);
    });
  });
}

function validateSupersedes(errors, supersedes, evidenceRoot, evidenceId) {
  const field = 'manifest.supersedes';
  if (!checkKeyset(errors, supersedes, field, {
    required: ['evidenceId', 'manifestSha256'], allowed: new Set(['evidenceId', 'manifestSha256'])
  })) return;
  if (!checkId(errors, supersedes.evidenceId, `${field}.evidenceId`)) return;
  checkString(errors, supersedes.manifestSha256, `${field}.manifestSha256`, { pattern: SHA256_RE });
  if (supersedes.evidenceId === evidenceId) {
    errors.push(`${field}.evidenceId: must name a different, older evidence packet`);
    return;
  }
  const oldManifest = path.resolve(path.dirname(evidenceRoot), supersedes.evidenceId, 'manifest.json');
  let bytes;
  try {
    bytes = fs.readFileSync(oldManifest);
  } catch {
    errors.push(`${field}: superseded manifest not found: ${supersedes.evidenceId}/manifest.json`);
    return;
  }
  if (SHA256_RE.test(supersedes.manifestSha256 ?? '')) {
    const actual = createHash('sha256').update(bytes).digest('hex');
    if (actual !== supersedes.manifestSha256) {
      errors.push(`${field}.manifestSha256: does not match ${supersedes.evidenceId}/manifest.json`);
    }
  }
  try {
    const old = JSON.parse(bytes.toString('utf8'));
    if (old.evidenceId !== supersedes.evidenceId) {
      errors.push(`${field}.evidenceId: target manifest declares evidenceId '${old.evidenceId}'`);
    }
  } catch {
    errors.push(`${field}: superseded manifest is not valid JSON`);
  }
}

export function validateEvidenceDir(evidenceDir) {
  const errors = [];
  const declaredRoot = path.resolve(evidenceDir);
  let root;
  try {
    root = fs.realpathSync(declaredRoot);
  } catch {
    return { errors: [`evidence directory does not exist: ${declaredRoot}`], checks: null };
  }
  if (!fs.statSync(root).isDirectory()) {
    return { errors: [`evidence path is not a directory: ${declaredRoot}`], checks: null };
  }
  const manifestFile = path.join(root, 'manifest.json');
  let manifest;
  let manifestBytes;
  try {
    manifestBytes = fs.readFileSync(manifestFile);
    manifest = JSON.parse(manifestBytes.toString('utf8'));
  } catch (e) {
    return { errors: [`manifest.json: cannot read/parse: ${e.message}`], checks: null };
  }
  if (!checkObject(errors, manifest, 'manifest', ROOT_REQUIRED, ROOT_ALLOWED)) {
    return { errors, checks: null };
  }
  if (manifest.schemaVersion !== 1) errors.push('manifest.schemaVersion: must be 1');
  if (checkId(errors, manifest.evidenceId, 'manifest.evidenceId')) {
    const directoryName = path.basename(declaredRoot);
    if (manifest.evidenceId !== directoryName) {
      errors.push(`manifest.evidenceId: '${manifest.evidenceId}' must equal directory name '${directoryName}'`);
    }
  }
  checkString(errors, manifest.title, 'manifest.title');
  checkString(errors, manifest.profile, 'manifest.profile', { pattern: ID_RE });
  checkTimestamp(errors, manifest.capturedAt, 'manifest.capturedAt');
  checkTimestamp(errors, manifest.archivedAt, 'manifest.archivedAt');
  if (manifest.supersedes !== undefined) validateSupersedes(errors, manifest.supersedes, root, manifest.evidenceId);
  if (manifest.notes !== undefined && typeof manifest.notes !== 'string') errors.push('manifest.notes: must be a string');

  if (checkObject(errors, manifest.repositories, 'manifest.repositories', ['backend', 'frontend'],
      new Set(['backend', 'frontend', 'app']))) {
    validateBackend(errors, manifest.repositories.backend);
    if (manifest.repositories.app !== undefined) {
      validateRepoState(errors, manifest.repositories.app, 'manifest.repositories.app');
    }
    validateCaptureStatus(errors, manifest.repositories.frontend, 'manifest.repositories.frontend', 'frontend');
  }
  validateEnvironment(errors, manifest.environment);
  validateInvocation(errors, manifest.invocation);
  validateTestSummary(errors, manifest.testSummary);
  validateCaptureStatus(errors, manifest.flux, 'manifest.flux', 'flux');
  const artifactIds = validateArtifacts(errors, manifest.artifacts, root);
  validateGaps(errors, manifest.knownCaptureGaps, artifactIds);
  if (typeof manifest.profile === 'string' && manifest.profile.includes('fullstack')) {
    if (manifest.repositories?.frontend?.status !== 'recorded') {
      errors.push('manifest.profile: a fullstack profile requires repositories.frontend.status=recorded');
    }
    if (manifest.flux?.status !== 'recorded') {
      errors.push('manifest.profile: a fullstack profile requires flux.status=recorded');
    }
  }
  return {
    errors,
    checks: {
      manifestPath: manifestFile,
      manifestSha256: createHash('sha256').update(manifestBytes).digest('hex'),
      repoArtifacts: Array.isArray(manifest.artifacts)
        ? manifest.artifacts.filter((a) => a.storage === 'repo').length : 0,
      externalArtifacts: Array.isArray(manifest.artifacts)
        ? manifest.artifacts.filter((a) => a.storage === 'external').length : 0
    }
  };
}

function main() {
  const args = process.argv.slice(2);
  if (args.length !== 1 || args[0] === '--help' || args[0] === '-h') {
    console.error('usage: node ai-dev/tools/check-fullstack-evidence.mjs <evidence-dir>');
    process.exitCode = 1;
    return;
  }
  const result = validateEvidenceDir(args[0]);
  if (result.errors.length > 0) {
    for (const error of result.errors) console.error(`ERROR ${error}`);
    console.error(`FAILED: ${result.errors.length} validation error(s)`);
    process.exitCode = 1;
    return;
  }
  const checks = result.checks;
  console.log(`OK ${path.basename(path.resolve(args[0]))}`);
  console.log(`manifestSha256=${checks.manifestSha256}`);
  console.log(`repoArtifacts=${checks.repoArtifacts} externalArtifacts=${checks.externalArtifacts} (external metadata only; not locally verified)`);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main();
}
