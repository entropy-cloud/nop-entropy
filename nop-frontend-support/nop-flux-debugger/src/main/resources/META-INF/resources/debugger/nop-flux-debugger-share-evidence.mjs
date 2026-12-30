import * as __req_react from 'react';
import * as __req_react_dom from 'react-dom';
import * as __req_jsx from 'react/jsx-runtime';
import * as __req_lucide from 'lucide-react';
const require = (m) => ({
  react: __req_react,
  'react-dom': __req_react_dom,
  'react/jsx-runtime': __req_jsx,
  'react/jsx-dev-runtime': __req_jsx,
  'lucide-react': __req_lucide,
})[m];

// ../../../../nop-chaos-flux-wt/nop-chaos-flux-master/packages/nop-debugger/dist/share-evidence.js
var SHARE_FORMAT = "flux-share-evidence";
var SHARE_PROVENANCE_EXTENSION = "execution-provenance/v1";
var SHARE_LIMITS = {
  runner: { events: 128, bytes: 24576 },
  gateway: { events: 64, bytes: 8192 },
  ai: { events: 24, bytes: 4096 }
};
var kinds = [
  "assertion",
  "compile:start",
  "compile:end",
  "render:start",
  "render:end",
  "action:start",
  "action:end",
  "api:start",
  "api:end",
  "api:abort",
  "state:snapshot",
  "notify",
  "intercept",
  "error"
];
var levels = ["info", "success", "warning", "error"];
var provenanceScopes = ["step", "composed"];
var provenanceStatuses = ["queued", "running", "success", "failed", "skipped", "cancelled", "timed-out"];
var provenanceReasons = [
  "guard-skipped",
  "debounce-superseded",
  "runtime-disposed",
  "abort-signal",
  "timeout",
  "recovered-by-onError",
  "error"
];
var provenanceOwnerKinds = ["scope", "form"];
var provenanceOrigins = ["action", "native-edit", "resource", "host-sync", "unknown"];
var provenanceAttributions = ["attributed", "unattributed", "mixed"];
var uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
var encoder = new TextEncoder();
var MAX_COUNT = 4294967295;
var MAX_MS = 36e5;
function isUuid(value) {
  return typeof value === "string" && value.length === 36 && uuid.test(value);
}
var ShareEvidenceError = class extends Error {
  code;
  constructor(code) {
    super(code);
    this.code = code;
  }
};
function member(values, value) {
  return typeof value === "string" && values.some((entry) => entry === value);
}
function eventCode(kind, level) {
  if (kind === "api:abort")
    return "request-aborted";
  if (level !== "error")
    return null;
  if (kind === "error")
    return "runtime-error";
  if (kind === "assertion")
    return "assertion-failed";
  return kind.startsWith("api:") ? "request-failed" : "event-failed";
}
function summarize(events, omitted) {
  const errors = events.filter((event) => event.level === "error");
  return {
    eventCount: events.length,
    errorCount: errors.length,
    latestError: errors[0]?.id ?? null,
    earliestError: errors.at(-1)?.id ?? null,
    omitted
  };
}
function projectShareEvidence(input, options = {}) {
  const limits = SHARE_LIMITS[options.destination ?? "runner"];
  const requested = options.eventLimit ?? limits.events;
  const cap = Number.isSafeInteger(requested) ? Math.min(limits.events, Math.max(0, requested)) : 0;
  const selected = [];
  for (const entry of input) {
    if (selected.length === cap)
      break;
    if (member(kinds, entry.kind) && member(levels, entry.level))
      selected.push(entry);
  }
  if (!globalThis.crypto?.randomUUID)
    throw new ShareEvidenceError("share-unavailable");
  const packageId = globalThis.crypto.randomUUID();
  const sources = selected.map((entry) => {
    const source = options.sources?.locate(entry);
    return source ? { reference: globalThis.crypto.randomUUID(), source } : void 0;
  });
  const provExecs = options.provenance ? options.provenance.executions.slice(0, limits.events) : [];
  const provCommits = options.provenance ? options.provenance.commits.slice(0, limits.events) : [];
  const baseEvictedExecs = (options.provenance?.evictedExecutions ?? 0) + Math.max(0, (options.provenance?.executions.length ?? 0) - provExecs.length);
  const baseEvictedCommits = (options.provenance?.evictedCommits ?? 0) + Math.max(0, (options.provenance?.commits.length ?? 0) - provCommits.length);
  const provSources = provExecs.map((entry) => ({
    source: entry.source ? { reference: globalThis.crypto.randomUUID(), source: entry.source } : void 0,
    definitionSource: entry.definitionSource ? { reference: globalThis.crypto.randomUUID(), source: entry.definitionSource } : void 0
  }));
  let droppedProvExecs = 0;
  let droppedProvCommits = 0;
  const build = () => {
    const ids = new Map(selected.flatMap((entry, index) => entry.id === void 0 ? [] : [[entry.id, index + 1]]));
    const events = selected.map((entry, index) => {
      const { kind, level, parentEventId } = entry;
      if (!member(kinds, kind) || !member(levels, level))
        throw new ShareEvidenceError("share-invalid");
      const duration = entry.durationMs;
      return {
        id: index + 1,
        kind,
        level,
        code: eventCode(kind, level),
        durationMs: typeof duration === "number" && Number.isFinite(duration) && duration >= 0 ? Math.min(MAX_MS, Math.round(duration)) : null,
        parent: parentEventId === void 0 ? null : ids.get(parentEventId) ?? "omitted",
        source: sources[index]?.reference ?? null
      };
    });
    const base = {
      format: SHARE_FORMAT,
      version: 1,
      packageId,
      events,
      summary: summarize(events, input.length - events.length)
    };
    if (options.provenance) {
      const execIds = new Map(provExecs.map((entry, index) => [entry.executionId, index + 1]));
      const executions = provExecs.map((entry, index) => {
        if (!member(provenanceScopes, entry.scope) || !member(provenanceStatuses, entry.status)) {
          throw new ShareEvidenceError("share-invalid");
        }
        if (entry.reason !== void 0 && !member(provenanceReasons, entry.reason)) {
          throw new ShareEvidenceError("share-invalid");
        }
        return {
          id: index + 1,
          parent: entry.parentExecutionId === void 0 ? null : execIds.get(entry.parentExecutionId) ?? "omitted",
          event: entry.eventId === void 0 ? null : ids.get(entry.eventId) ?? "omitted",
          attempt: integer(entry.attempt, MAX_COUNT) ? entry.attempt : 0,
          scope: entry.scope,
          status: entry.status,
          reason: entry.reason ?? null,
          transportAttempts: entry.transportAttempts !== void 0 && integer(entry.transportAttempts, MAX_COUNT) ? entry.transportAttempts : null,
          lateResult: entry.lateResult === true,
          source: provSources[index]?.source?.reference ?? null,
          definitionSource: provSources[index]?.definitionSource?.reference ?? null
        };
      });
      const commits = provCommits.map((entry, index) => {
        if (!member(provenanceOwnerKinds, entry.ownerKind) || !member(provenanceOrigins, entry.origin) || !member(provenanceAttributions, entry.attribution)) {
          throw new ShareEvidenceError("share-invalid");
        }
        return {
          id: index + 1,
          execution: entry.executionId === void 0 ? null : execIds.get(entry.executionId) ?? "omitted",
          attempt: entry.attempt !== void 0 && integer(entry.attempt, MAX_COUNT) ? entry.attempt : null,
          ownerKind: entry.ownerKind,
          origin: entry.origin,
          attribution: entry.attribution,
          pathCount: integer(entry.pathCount, MAX_COUNT) ? entry.pathCount : 0,
          lateWrite: entry.lateWrite === true
        };
      });
      base.extensions = {
        [SHARE_PROVENANCE_EXTENSION]: {
          executions,
          commits,
          evictedExecutions: Math.min(MAX_COUNT, Math.max(0, baseEvictedExecs + droppedProvExecs)),
          evictedCommits: Math.min(MAX_COUNT, Math.max(0, baseEvictedCommits + droppedProvCommits))
        }
      };
    }
    return base;
  };
  let result = build();
  while (encoder.encode(JSON.stringify(result)).length > limits.bytes) {
    if (provCommits.length > 0) {
      provCommits.pop();
      droppedProvCommits += 1;
    } else if (provExecs.length > 0) {
      provExecs.pop();
      droppedProvExecs += 1;
    } else if (selected.length > 0) {
      selected.pop();
    } else {
      throw new ShareEvidenceError("share-budget");
    }
    result = build();
  }
  sources.slice(0, selected.length).forEach((entry) => {
    if (entry)
      options.sources?.store.put(packageId, entry.reference, entry.source);
  });
  provSources.slice(0, provExecs.length).forEach((entry) => {
    if (entry.source)
      options.sources?.store.put(packageId, entry.source.reference, entry.source.source);
    if (entry.definitionSource) {
      options.sources?.store.put(packageId, entry.definitionSource.reference, entry.definitionSource.source);
    }
  });
  return result;
}
function exact(value, fields) {
  return value !== null && typeof value === "object" && !Array.isArray(value) && Object.keys(value).length === fields.length && fields.every((key) => Object.hasOwn(value, key));
}
function integer(value, max) {
  return typeof value === "number" && Number.isSafeInteger(value) && value >= 0 && value <= max;
}
function validateProvenanceExtension(extensions, eventCount, maxItems) {
  if (!exact(extensions, [SHARE_PROVENANCE_EXTENSION])) {
    throw new ShareEvidenceError("share-invalid");
  }
  const prov = extensions[SHARE_PROVENANCE_EXTENSION];
  if (!exact(prov, ["executions", "commits", "evictedExecutions", "evictedCommits"]) || !Array.isArray(prov.executions) || !Array.isArray(prov.commits) || !integer(prov.evictedExecutions, MAX_COUNT) || !integer(prov.evictedCommits, MAX_COUNT)) {
    throw new ShareEvidenceError("share-invalid");
  }
  if (prov.executions.length > maxItems || prov.commits.length > maxItems) {
    throw new ShareEvidenceError("share-budget");
  }
  const execCount = prov.executions.length;
  for (const [index, exec] of prov.executions.entries()) {
    if (!exact(exec, [
      "id",
      "parent",
      "event",
      "attempt",
      "scope",
      "status",
      "reason",
      "transportAttempts",
      "lateResult",
      "source",
      "definitionSource"
    ]) || exec.id !== index + 1 || !(exec.parent === null || exec.parent === "omitted" || integer(exec.parent, execCount) && exec.parent > 0) || !(exec.event === null || exec.event === "omitted" || integer(exec.event, eventCount) && exec.event > 0) || !integer(exec.attempt, MAX_COUNT) || !member(provenanceScopes, exec.scope) || !member(provenanceStatuses, exec.status) || !(exec.reason === null || member(provenanceReasons, exec.reason)) || !(exec.transportAttempts === null || integer(exec.transportAttempts, MAX_COUNT)) || typeof exec.lateResult !== "boolean" || !(exec.source === null || isUuid(exec.source)) || !(exec.definitionSource === null || isUuid(exec.definitionSource))) {
      throw new ShareEvidenceError("share-invalid");
    }
  }
  for (const [index, commit] of prov.commits.entries()) {
    if (!exact(commit, [
      "id",
      "execution",
      "attempt",
      "ownerKind",
      "origin",
      "attribution",
      "pathCount",
      "lateWrite"
    ]) || commit.id !== index + 1 || !(commit.execution === null || commit.execution === "omitted" || integer(commit.execution, execCount) && commit.execution > 0) || !(commit.attempt === null || integer(commit.attempt, MAX_COUNT)) || !member(provenanceOwnerKinds, commit.ownerKind) || !member(provenanceOrigins, commit.origin) || !member(provenanceAttributions, commit.attribution) || !integer(commit.pathCount, MAX_COUNT) || typeof commit.lateWrite !== "boolean") {
      throw new ShareEvidenceError("share-invalid");
    }
  }
}
function readShareEvidence(text, destination = "runner") {
  const limits = SHARE_LIMITS[destination];
  if (typeof text !== "string")
    throw new ShareEvidenceError("share-invalid");
  if (text.length > limits.bytes || encoder.encode(text).length > limits.bytes)
    throw new ShareEvidenceError("share-budget");
  let value;
  try {
    value = JSON.parse(text);
  } catch {
    throw new ShareEvidenceError("share-invalid");
  }
  const hasExtensions = value !== null && typeof value === "object" && !Array.isArray(value) && Object.hasOwn(value, "extensions");
  const expectedKeys = hasExtensions ? ["format", "version", "packageId", "events", "summary", "extensions"] : ["format", "version", "packageId", "events", "summary"];
  if (!exact(value, expectedKeys) || value.format !== SHARE_FORMAT || value.version !== 1 || !isUuid(value.packageId) || !Array.isArray(value.events))
    throw new ShareEvidenceError("share-invalid");
  const count = value.events.length;
  if (count > limits.events)
    throw new ShareEvidenceError("share-budget");
  for (const [index, event] of value.events.entries()) {
    if (!exact(event, ["id", "kind", "level", "code", "durationMs", "parent", "source"]) || event.id !== index + 1 || !member(kinds, event.kind) || !member(levels, event.level) || event.code !== eventCode(event.kind, event.level) || !(event.durationMs === null || integer(event.durationMs, MAX_MS)) || !(event.parent === null || event.parent === "omitted" || integer(event.parent, count) && event.parent > 0) || !(event.source === null || isUuid(event.source)))
      throw new ShareEvidenceError("share-invalid");
  }
  const summary = value.summary;
  if (!exact(summary, ["eventCount", "errorCount", "latestError", "earliestError", "omitted"]) || !integer(summary.omitted, MAX_COUNT)) {
    throw new ShareEvidenceError("share-invalid");
  }
  const expected = summarize(value.events, summary.omitted);
  if (Object.entries(expected).some(([key, field]) => summary[key] !== field))
    throw new ShareEvidenceError("share-invalid");
  if (hasExtensions) {
    validateProvenanceExtension(value.extensions, count, limits.events);
  }
  if (text !== JSON.stringify(value))
    throw new ShareEvidenceError("share-invalid");
  return value;
}
function resolveShareSource(text, reference, revision, store) {
  if (typeof store?.authorize !== "function")
    return void 0;
  const evidence = readShareEvidence(text);
  const inEvents = evidence.events.some((event) => event.source === reference);
  const inProvenance = evidence.extensions?.[SHARE_PROVENANCE_EXTENSION]?.executions.some((exec) => exec.source === reference || exec.definitionSource === reference) ?? false;
  if (!inEvents && !inProvenance || store.authorize({ packageId: evidence.packageId, reference, revision }) !== true)
    return void 0;
  const found = store.get(evidence.packageId, reference);
  return found?.revision === revision ? found : void 0;
}
export {
  SHARE_FORMAT,
  SHARE_LIMITS,
  SHARE_PROVENANCE_EXTENSION,
  ShareEvidenceError,
  projectShareEvidence,
  readShareEvidence,
  resolveShareSource
};
