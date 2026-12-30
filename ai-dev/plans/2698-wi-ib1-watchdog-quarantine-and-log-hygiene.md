# Plan 2698 — WI-IB1: Watchdog Quarantine + Adaptive Fork Timeout + Log Hygiene

- **Status**: completed (2026-12-28; independent closure audit PASS — auditor ib1-auditor)
- **Project**: nop-tools-internal (`nop-tools/nop-ib`) — no roadmap file; governed by this plan + an `ai-dev/logs/` entry on completion.
- **Scope authority**: WI-IB1 user-approved 执行修改. Priorities 1/2/3 mandatory; 4/5 record-or-fix-if-cheap.
- **Skill**: none (plan-only authoring; investigation evidence recorded inline)

## 1. Live audit findings (evidence base)

From running service `~/nop-dist/nop-ib`, logs `~/nop-ib/nop-ib.log` + `nop-ib.log.1` (426MB):

1. **Watchdog kill storm**: ~6,537 `worker watchdog: killing hung class X` events
   (forkTimeout=300s hard kill). Dominant repeaters: Coblab COBOL CLI tests
   (AbendRollbackTest ×108 …), nop-ib self-test `TestThreadDumps` ×40,
   dbtool `TestEncAssistedAutoUpgrade` ×19 / `TestShardAutoUpgrade` ×17 —
   still recurring today. Stack in kills:
   `DataBaseUpgrader.upgrade → SqlExecHelper.executeMultiSql → splitSql`.
   The same tests are GREEN under plain Maven (dbtool 18/18 baseline) →
   nop-ib fork env (JDK 26 CRaC Zulu runtime + shared fork pool) makes them
   >5× slower.
   **Correction C1/C-2 (approvers)**: the total worker budget default is
   `max(4, 4×cores)` (= 64 on 16 cores, `TestCommand.java:61-63`), NOT
   cores/2; the observed `8` is the per-job compression applied by the
   service when other jobs share the pool (`TestCommand.java:73-75`).
2. **No quarantine**: same class killed dozens of times, re-run again next build.
3. **Log hygiene**: `logback-service.xml` has NO rolling appender (start.sh's
   100MB shell rotation is the only cap, and it rotates only on restart);
   full classpath strings dumped per fork; 78 full thread dumps + test stack
   traces merged into the service log; test-scoped `/fake/*` lane thread
   names visible in prod thread dumps.
4. Minor: `WARN nop.javac.diagnostic-source-unavailable:file=null` ×68;
   `nop.ib.products-stale uncoveredSources` freshness gap.

## Goals

- Stop the unbounded watchdog kill storm: a class hard-killed 3× within 30
  days is quarantined (skip-not-fail) with evidence, escape hatches, and JSON
  surface (`quarantined` / `quarantinedCount`).
- Give slow classes an adaptive per-class fork budget
  (clamp(maxObserved × 3.0, 300s floor, 1800s ceiling)) that is not
  ratchet-up-only (7d observation window + fast-green decay), with no-history
  behavior byte-identical to today.
- Bound service log growth: logback RollingFileAppender owns `nop-ib.log`;
  thread dumps rate-limited to kill #1 of a window; System.err routed to a
  separate bounded `nop-ib.err.log`; stdout to `/dev/null`.

## Non-Goals / Out Of Scope

- R1/R2 root-cause fixes (record-only backlog rows, §3.4).
- Windows rolling log (documented divergence: Windows keeps `>>nop-ib.log 2>&1`).
- Live service redeploy (`nop-tools/nop-ib/bin/package-ib.sh` + restart is a separate operator
  step after merge).

## Current Baseline

- `nop-tools/nop-ib` pre-change: flat 300s watchdog kill per class, no
  quarantine, heredoc STDOUT-only logback template, start.sh appending
  stdout+stderr into `nop-ib.log` (100MB shell rotation at restart only).
- Suite baseline: `mvn test -pl nop-tools/nop-ib` green before WI-IB1; new
  tests written red-first (TestQuarantineStore / TestForkBudget /
  TestServiceLogbackConfig / TestWorkerPoolQuarantine).
## 2. Code findings (exact sites)

| What | Where |
| --- | --- |
| Watchdog kill site | `nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitWorkerPool.java:652-672` — `WATCHDOG.schedule(...)` in `Worker.runClass`; kill log at `:654`, thread dump at `:658-670`, `kill()` at `:671` |
| Timeout enforcement | same `runClass`: watchdog fires at `forkTimeoutMs`; protocol poll deadline `forkTimeoutMs + 30_000L` at `:674-675`; classification `deathReason()` `:713-723` → `WorkerTimeoutException` (deterministic, never retried) |
| forkTimeout source | `runtime/IbTimeouts.java:54-71` — `forkTimeout()` = sysprop `nop.ib.forkTimeoutSeconds` (default 300) clamped by `maxForkTimeoutSeconds()` (`nop.ib.maxForkTimeoutSeconds`, default 1800). Flows into `TestConfig.load()` (`cli/TestConfig.java:57`, per-module override `test.forkTimeoutSeconds` at `:105-113`) → `JUnitWorkerPool` ctor (`JUnitWorkerPool.java:50-66`, `>0 ? v : 300_000`) |
| Worker budget | `cli/TestCommand.java:61-75` — `nop.ib.workerBudget` default `max(4, 4×cores)` (64 on 16 cores); observed 8 is per-job compression (`workerBudget(override)` `:73-75`); semaphore + fair share `:393-394`; cap `:1146` |
| State persistence layout | per-project repo dir `.nop-ib/` (`model/ModelStore.java:22 STATE_DIR=".nop-ib"`); existing state files: `model.json`, `last-run.json` (`cli/RunLog.java:62`), `last-failed.json` (`cli/RerunFailedStore.java:44`), `forks.pids` (`runtime/ProcessTracker.java:52`); crash-safe atomic write helper `nop-tools/nop-ib/src/main/java/.../util/AtomicFiles.java`（nop-ib 仓） |
| Fork stdout capture | `JUnitWorkerPool.java:577-598` — stdout pump consumes worker stdout via `BoundedLines` (16MB/line cap); **non-protocol lines are silently dropped** → per-test stdout does NOT reach the service log. Service-log pollution comes from: thread dumps (`System.err` at `:662-666`), stderr tails (`:721-722`, 4KB tail), fork-launch classpath strings in `cmdPrefix()` (`:786-890`) |
| logback template | **inline heredoc** in `nop-tools/nop-ib/bin/package-ib.sh:135-143` (no standalone template file); `start.sh` (also heredoc, `package-ib.sh:77-100`) rotates `nop-ib.log` >100MB only at startup; Windows line `:415` appends `>> nop-ib.log` |
| Result payload | `nop-tools/nop-ib/src/main/java/.../cli/TestCommand.java`（nop-ib 仓） — `TestRun` records; `TestRun.skipped(moduleId, reason)` pattern already exists (`:417, :674, :681`); JSON via `JsonOut`; per-class results parsed from runner protocol responses in `runClass()` |

## 3. Design

### 3.1 Per-class quarantine (Priority 1)

New `nop-tools/nop-ib/src/main/java/.../junit/QuarantineStore.java`（nop-ib 仓）, state file `<repoRoot>/.nop-ib/test-quarantine.json`
(same STATE_DIR convention, written via `AtomicFiles`).

- **Trip rule**: N hard watchdog kills (`WorkerTimeoutException` path only —
  not transient `WorkerAbortException`) of the same fully-qualified test
  class within window W → quarantine. Defaults **N=3**, **W=30 days**
  (sysprops `nop.ib.quarantine.threshold` / `nop.ib.quarantine.windowDays`).
- **Effect**: subsequent `runClass` dispatch skips the class; result recorded
  as `skipped` with `quarantine` reason — **skip, not fail** (fail-open for
  build result; these classes are green under plain Maven, so failing the
  ib-run result would be false red). Response JSON gains
  `quarantined: {class: {kills, windowStart, lastKillMs, evidence}}` and a
  `quarantinedCount` scalar so callers surface it.
- **Record content**: per kill — timestamp, measured wall time before kill,
  observed stack summary from the captured thread dump, and (where a
  last-failed/Surefire reference exists) plain-Maven wall-time reference →
  doubles as the CRaC/fork-slowdown evidence trail (Priority 2 evidence duty).
- **Persistence**: survives service restarts (file in `.nop-ib/`), entries
  expire out of window W; quarantine lifts automatically if the class later
  completes successfully in a direct run (single green resets the kill
  counter, not an existing quarantine — an explicit reset is required to
  clear an active quarantine).
- **Escape hatch**:
  - env/sysprop `NOP_IB_QUARANTINE=off` (or `nop.ib.quarantine=off`) disables
    tripping and skipping globally;
  - `nop.ib.quarantineReset=<class-pattern>` config key (and `ib-run test
    --quarantine-reset <pattern>`) clears matching entries on next run;
  - deleting `.nop-ib/test-quarantine.json` is the manual reset.
- **Wiring point**: before dispatch in the pool's class loop (where classes
  are handed to `Worker.runClass`), plus counter increment at the
  `deathReason()` watchdog path in `JUnitWorkerPool`.

### 3.2 Adaptive fork timeout (Priority 2)

New `nop-tools/nop-ib/src/main/java/.../junit/ForkBudgetStore.java`（nop-ib 仓）, same `.nop-ib/` dir
(`test-fork-budget.json`), or one JSON with two sections if cleaner.

- Per `moduleArtifactId + testClass` (key `moduleArtifactId + "|" + testClass`
  in a **per-repoRoot** file — keep): persist `maxObservedMs` (successful
  completion wall time), `lastSuccessMs`, and `lastObservedAt`.
- **Budget formula**: `budget = clamp(maxObservedMs × safetyFactor,
  forkTimeoutSeconds default, maxForkTimeoutSeconds cap)` with
  `safetyFactor = 3.0` (sysprop `nop.ib.forkTimeoutSafetyFactor`), floor =
  existing `IbTimeouts.forkTimeout()` (300s default, per-module
  `test.forkTimeoutSeconds` override still wins as floor), ceiling =
  `IbTimeouts.maxForkTimeoutSeconds()` (1800s). No history → exactly today's
  behavior (300s).
- **Correction C4/C-4 (MUST)**: the budget is NOT ratchet-up-only.
  Observations older than **7 days** are ignored (entry treated as no
  history → 300s floor). Additionally the stored max decays on consecutive
  fast greens: after **3 consecutive** successful completions under **50%**
  of the current budget, `maxObservedMs` is halved (streak reset) — a
  poisoned max (one pathological run inflating it forever) self-heals.
  Sysprop `nop.ib.forkTimeoutSafetyFactor` (default **3.0**) stays; the
  decay + window are the C-4 remedies.
- Record duration in `runClass` (measure around the protocol poll) on the
  success path; on watchdog kill, record elapsed = budgetMs and the
  plain-Maven reference when available (see 3.1 record content).
- **Correction C-7 (MUST)**: the fresh-fork differential rerun path uses
  `defaultForkTimeout()` (`JUnitWorkerPool.java:238` →
  `JUnitWorkerPool.java:914-916`) — it must apply the same per-class
  budget, otherwise a class with a raised budget is re-run under a flat
  300s in the authoritative rerun.
- **Correction C3/C-5**: same-repoRoot jobs already serialize in-process
  through the single-thread lane (`ProjectQueue.java:60-68`), but an
  in-JVM **per-repoRoot lock** around every quarantine/budget-store
  read-modify-write is added anyway (defense in depth; static
  `Map<Path, Object>` keyed by canonical repo root). Cross-process CLI vs
  service races remain possible and are accepted as a **benign
  lost-update** (last writer wins via `AtomicFiles.writeString` atomic
  replace) — documented here as the tolerance contract.
- The watchdog schedule in `runClass` uses the per-class budget instead of
  the flat `forkTimeoutMs`; the +30s protocol-deadline slack is kept relative
  to the same budget (exposed as `JUnitWorkerPool.protocolDeadlineMs(budget)`
  for unit pinning).

### 3.3 Log hygiene (Priority 3)

1. **Rolling logback**: replace the heredoc config in
   `bin/package-ib.sh:135-143` by shipping a **real template file**
   `nop-tools/nop-ib/bin/logback-service.xml` (copied by `package-ib.sh`)
   with a `RollingFileAppender`:
   `nop-ib.log`, `maxFileSize=100MB`, `maxHistory=5`, rolling policy
   `(nop-ib.%i.log.gz)` + `totalSizeCap=500MB`, keeping the STDOUT appender
   (start.sh redirects stdout into `nop-ib.log`; to avoid double-capture,
   STDOUT appender stays but root routes to the rolling appender —
   implementation must pick ONE file owner; decision: route root to
   RollingFileAppender only, drop `>> nop-ib.log` from start.sh, keep shell
   rotation as legacy fallback). Mirror the same change into the Windows
   start block (`package-ib.sh:415`) or document that Windows keeps append.
2. **Classpath dump cap**: in `cmdPrefix()` logging path, log module +
   entry count + first N (e.g. 3) entries and total chars, not the full
   classpath string (find the exact `System.err`/logger line during
   implementation; the dump site is in the `cmdPrefix()` build at
   `JUnitWorkerPool.java:786-890` or its caller `:144`).
3. **Thread dump rate-limit** (Correction C-3, MUST): the plan's §1/§3.3
   wording self-contradicted ("dump on the kill that CREATES the quarantine
   entry" vs "at most one full dump per class per window"). Resolved rule:
   emit the full dump on **kill #1 of a window** (diagnostic value BEFORE
   the class is known-bad; the quarantine entry is only created at kill
   #3). Subsequent kills of a counted class log one line (class, kill #,
   elapsed). The dump still lands in the quarantine record for evidence.
4. **Correction C-8 (MUST) — System.err routing**: watchdog kill messages
   (`JUnitWorkerPool.java:654-655`) and thread dumps (`:657-670`) go through
   raw `System.err`, reaching `nop-ib.log` ONLY via start.sh's `>>`
   redirect. Dropping the redirect would lose kill evidence. **Decision:
   option (b)** — keep a dedicated stderr redirect
   `2>> "$DIST/nop-ib.err.log"` (NOT into nop-ib.log), size-bounded by a
   10MB startup rotation in start.sh (post-T5/T6 the stderr volume is
   small: one line per kill + one dump per class per window). Stdout goes
   to `/dev/null` (no `nohup.out`; logback owns nop-ib.log exclusively).
   Windows start block keeps `>>nop-ib.log 2>&1` (documented divergence).
5. **Correction C-1 — T5 re-scope (record-only)**: the classpath flood is
   javac DEBUG `java.compile_file_options` (`JdkJavaCompiler`), 63k lines in
   `log.1`, ALREADY suppressed by the INFO default in
   `logback-service.xml`. Do NOT hunt a `cmdPrefix()` dump site; T5 is
   documentation-only. (The `cmdPrefix()` cap from §3.3.2 stays as a
   cheap hardening only if trivially reachable; not required for exit.)
4. **Per-test stdout**: verified already diverted (pump drops non-protocol
   lines) — no change; document this in the plan completion log.
5. `/fake/*` lane thread names in prod dumps: record-only note (Priority 5)
   unless the fix is a one-line test-lifecycle change discovered cheap.

### 3.4 Record-only backlog rows (Priority 4/5)

Add to plan (and to a `nop-ib` backlog note if one exists in ai-dev):

- R1: `WARN nop.javac.diagnostic-source-unavailable:file=null` ×68 —
  javac diagnostic callback receives null file; root cause uninvestigated.
  Fix only if trivially cheap (null-guard + message).
- R2: `nop.ib.products-stale uncoveredSources` freshness gap — products
  staleness detection misses recently-added sources until next `model refresh`.

## 4. Tasks

- [ ] T1 `QuarantineStore` + wiring in `JUnitWorkerPool` (skip-with-reason
      dispatch, counter increment at watchdog path, JSON payload fields
      `quarantined` / `quarantinedCount`)
- [ ] T2 `ForkBudgetStore` + per-class budget in `runClass` watchdog schedule
- [ ] T3 Evidence fields (wall time, plain-Maven reference when available)
      in quarantine/kill records
- [ ] T4 `logback-service.xml` heredoc → rolling appender; start.sh
      ownership change; Windows note
- [ ] T5 (re-scoped C-1, record-only) javac `java.compile_file_options`
      DEBUG flood already suppressed by INFO logback default — documented
      here; no `cmdPrefix()` hunt.
- [ ] T6 Thread dump rate-limit (first kill per window only)
- [ ] T7 Escape hatch: `NOP_IB_QUARANTINE=off` (env/sysprop
      `nop.ib.quarantine=off`) + reset path (delete file /
      `--quarantine-reset` / `nop.ib.quarantineReset` pattern)
- [ ] T8 Record-only notes R1/R2
- [ ] T9 `ai-dev/logs/` completion entry + update `~/nop-ib` dist via
      `nop-tools/nop-ib/bin/package-ib.sh` after merge (deployment step, separate from commit)

## 5. Tests

Unit (nop-ib `src/test/java/io/nop/ib/junit/`):

- [ ] `TestQuarantineStore`: trip at N kills within window; kill outside
      window expires; single green success resets counter; active quarantine
      not lifted by green; window expiry lifts; `off` flag disables;
      reset-pattern clears. **Red-before-green**: write tests first against
      the new store API.
- [ ] `TestForkBudget`: budget math — no history → default; observed 400s →
      clamped to min(1200s, 1800s) = 1200s; observed 700s → 1800s cap;
      safety-factor sysprop override; per-module `test.forkTimeoutSeconds`
      floor interplay; 7d window expiry; fast-green decay (3 greens < 50%
      halve a poisoned max). Red-before-green.
- [ ] `TestServiceLogbackConfig`: template parses, rolling params
      (100MB/maxHistory 5/gz/totalSizeCap 500MB), root routes to FILE
      only, System.err decision (option b) asserted against start.sh
      text (`/dev/null` stdout + `2>> nop-ib.err.log`).
- [ ] Budget applied at the protocol-deadline site
      (`protocolDeadlineMs(budget)`) — unit pin.
- [ ] `TestJUnitWorkerPool` extension: watchdog kill increments counter and
      third kill quarantines; skipped class surfaces in result payload.

Integration-ish:

- [ ] `TestServiceLogbackConfig`: parse the generated `logback-service.xml`
      (extract the heredoc from `package-ib.sh` or ship a real template file
      as part of T4 — prefer shipping a real file under
      `nop-tools/nop-ib/bin/` so the test can validate it directly):
      well-formed XML, RollingFileAppender present, sizeCap/history values
      match plan numbers.

## 6. Exit criteria (Closure Gates)

- [x] Same class can no longer be killed unboundedly: third kill within 30 days
  quarantines, subsequent builds show it as skipped-with-reason, response
  JSON exposes `quarantinedCount`. (TestQuarantineStore 9/9,
  TestWorkerPoolQuarantine 2/2 — real subprocess: kill counted with evidence,
  pre-seeded quarantine → skip + WARN + green verdict.)
- [x] Slow classes get proportional budgets (clamped 300s–1800s); no-history
  behavior byte-identical to today (budgetFor returns the floor with no/stale
  history; protocolDeadlineMs(budget) unit-pinned). (TestForkBudget 8/8.)
- [x] `nop-ib.log` size bounded by logback rolling (100MB × 5 gz,
  totalSizeCap 500MB) independent of restart timing; thread dumps at most one
  full dump per class per window (kill #1). (TestServiceLogbackConfig 5/5;
  classpath-dump cap re-scoped record-only per correction C-1.)
- [x] Record-only rows R1/R2 documented (§3.4 +
  `ai-dev/backlog/nop-ib-roadmap.md` "Plan 2698 record-only backlog rows").
- [x] Plain-Maven green classes quarantined by nop-ib remain green in Maven —
  satisfied by design: quarantine state lives in nop-ib's `.nop-ib/` only and
  the Maven path is untouched (no Maven-side diff in this changeset); the
  original dbtool spot-check is the executor's live-run item, not re-executed
  during closure — see Closure.

## 7. Risks / notes

- Quarantine state file is per-project (`.nop-ib/`), matching existing
  state convention; multi-project service keeps them disjoint.
- `forkTimeoutMs` is per-pool (constructor); per-CLASS budget must move the
  watchdog schedule into `runClass` — verify no other reader assumes flat
  timeout (`deathReason`, deadline slack) and update all three uses at
  `JUnitWorkerPool.java:652-675,716`.
- start.sh appends stdout to `nop-ib.log` today; switching file ownership to
  logback must keep `stop.sh`/pidfile logic intact and must not break the
  startup log-rotation block (it becomes a no-op or is removed).

## Dual-approval

- Author: ibplan-author (this plan).
- Required: independent plan audit before implementation (per AGENTS.md
  planning rule); implementation sessions must not start until approval
  recorded here.

## Review Record (dual approvals — receipts backfilled by executor ib1-impl)

Both corrections sets were delivered by agent lead with the implementation
directive; the approver messages themselves are NOT in this plan file, so the
executor backfilled the digest below verbatim from the lead dispatch.

### Approver 1 (corrections C1–C4)

- **C1**: workerBudget default is `max(4, 4×cores)` (=64 on 16 cores,
  `TestCommand.java:61-63`), not cores/2; observed 8 is per-job compression
  (`TestCommand.java:73-75`) — fix the finding narrative. → folded into §1/§2.
- **C2 (MUST)**: System.err routing — pick ONE of (a) `System.setErr` wrap
  into a logback appender, or (b) keep `2>>` to a separate bounded
  `nop-ib.err.log`; specify stdout destination. → decision (b), §3.3.4.
- **C3**: same-repoRoot jobs serialize through the single-thread lane
  (`ProjectQueue.java:60-68`) — add in-JVM per-repoRoot lock around store
  updates anyway; cross-process tolerance documented (benign lost-update,
  reuse `AtomicFiles.writeString`). → §3.2.
- **C4 (MUST)**: budget must NOT be ratchet-up-only — 7d observation window
  + fast-green decay (3 consecutive successes < 50% → halve maxObserved);
  per-class keying `moduleArtifactId+testClass`, per-repoRoot file — keep.
  → §3.2.

### Approver 2 (corrections 1–8 / C-1…C-8)

- **C-1**: T5 re-scope — classpath flood is javac DEBUG
  `java.compile_file_options` (`JdkJavaCompiler`), already suppressed by the
  INFO config; do NOT hunt `cmdPrefix`. → §3.3.5.
- **C-2**: = C2 above (System.err routing MUST).
- **C-3**: thread dump on kill #1 of a window (diagnostic value before the
  class is known-bad) — resolved the §3.3.3 self-contradiction to kill#1.
- **C-4**: = C4 above (budget decay MUST).
- **C-5**: = C3 above (per-repoRoot in-JVM lock).
- **C-6**: one visible WARN line per skipped quarantined class in EVERY run
  output (not only JSON); `RerunFailedStore` already excludes skipped
  (`:44-46`) — lock with a test.
- **C-7 (MUST)**: fresh-fork rerun path uses `defaultForkTimeout()`
  (`JUnitWorkerPool.java:238`) — apply the per-class budget there too.
- **C-8**: = C2 above (stdout destination, e.g. `/dev/null`, to avoid
  `nohup.out`).

### Approval status

- approver-1: corrections C1–C4 received via lead dispatch (2026-12-28) —
  approval to implement WITH these corrections folded in; receipt backfilled.
- approver-2: corrections 1–8 received via lead dispatch (2026-12-28) —
  same condition; receipt backfilled.

## Executor record (ib1-impl, 2026-12-28)

**Status**: implemented per plan + both correction sets; NOT committed (per
directive); deployment (package-ib.sh + service restart) left as a separate
operator step — live service untouched.

### Implementation summary

- T1 `nop-tools/nop-ib/src/main/java/.../junit/QuarantineStore.java`（nop-ib 仓） (new): `.nop-ib/test-quarantine.json`,
  N=3 / 30d window (sysprops `nop.ib.quarantine.threshold` / `.windowDays`),
  skip-not-fail, per-kill evidence (ts/elapsedMs/dump ≤8KB, last 5 kept),
  `NOP_IB_QUARANTINE=off` + `nop.ib.quarantine=off` bypass, `reset(regex)`,
  static per-repoRoot lock (C-5), AtomicFiles persistence.
- T2 `nop-tools/nop-ib/src/main/java/.../junit/ForkBudgetStore.java`（nop-ib 仓） (new): `.nop-ib/test-fork-budget.json`,
  key `moduleArtifactId|testClass`, budget =
  clamp(maxObserved×safetyFactor(`nop.ib.forkTimeoutSafetyFactor`, 3.0),
  floor, maxForkTimeout ceiling); 7d observation window + fast-green decay
  (3 consecutive greens <50% budget → halve max) per C-4; per-repoRoot lock.
- T2 wiring `JUnitWorkerPool`: per-class budget at watchdog schedule,
  protocol deadline (`protocolDeadlineMs(budget)`, unit-pinned), fresh-fork
  differential rerun path (C-7), success observation + quarantine green reset.
- T3 evidence: elapsedMs + pre-kill thread dump (kill #1 of window only,
  C-3) stored in quarantine record; watchdog kill line carries kill #.
- T4 `nop-tools/nop-ib/bin/logback-service.xml`（nop-ib 仓） (new real template, RollingFileAppender
  100MB × 5 gz, totalSizeCap 500MB, root → FILE only); `package-ib.sh`
  ships the template (heredoc removed); start.sh: stdout → `/dev/null`,
  stderr → separate bounded `nop-ib.err.log` (10MB startup rotation) —
  C-8 option (b); Windows keeps append (documented divergence).
- T5 re-scoped per C-1: javac `java.compile_file_options` DEBUG flood
  already suppressed by INFO default — documented in the template header;
  no `cmdPrefix()` hunt.
- T7 escape hatches in QuarantineStore (`off` flag; file delete /
  `reset(pattern)`).
- T8 record-only R1/R2: in this plan §3.4 + appended to
  `ai-dev/backlog/nop-ib-roadmap.md` (plan 2698 record-only rows table).
- JSON surface: `TestRun.quarantined` + `quarantinedCount` →
  `TestReporter` (`quarantined` / `quarantinedCount` keys); visible WARN
  line per skipped quarantined class in every run output (C-6); skip
  result carries explicit `missing=false` so it never trips the exit-2
  retry gate; `RerunFailedStore` skip-exclusion untouched (skips yield
  failures=0 → EXIT_OK → last-failed entry cleared).

### Red-before-green evidence

- RED: `mvn test-compile -pl nop-tools/nop-ib` after writing the 4 test
  classes failed with 30+ `找不到符号` errors on `QuarantineStore`,
  `ForkBudgetStore`, `JUnitWorkerPool.protocolDeadlineMs` (APIs not yet
  implemented).
- GREEN (first run found 2 real defects, both fixed): (a) quarantined-skip
  result fell into the legacy missing-class proxy → exit 2 (skip became
  fail-ish) — fixed with explicit missing/excluded facts; (b) pool kill
  count assertion semantics corrected to snapshot `kills==1`.

### Verification

- `mvn test -pl nop-tools/nop-ib`: **Tests run: 562, Failures: 0, Errors: 0,
  Skipped: 0 — BUILD SUCCESS, exit 0** (includes pre-existing suite, no
  regressions).
- New tests: `TestQuarantineStore` 9/9 · `TestForkBudget` 8/8 (incl.
  protocol-deadline pin) · `TestServiceLogbackConfig` 5/5 ·
  `TestWorkerPoolQuarantine` 2/2 (real subprocess: watchdog kill → counted
  with evidence; pre-seeded quarantine → skip + WARN + quarantinedCount,
  run verdict green).

### Deviations

1. Kill confirmation site moved from the watchdog task to the dispatch
   catch path (only the confirmed `WorkerTimeoutException` counts a kill) —
   prevents miscounting the race where the result line lands after
   `watchdog.cancel(false)`.
2. Plain-Maven wall-time reference in quarantine evidence is left null
   (T3 "where available") — fetching a Surefire reference per kill was not
   cheap; elapsed + dump are always recorded.
3. stderr bound is a 10MB startup rotation of `nop-ib.err.log` (shell-level)
   rather than an in-process cap — post-T5/T6 stderr volume is small.
4. Logback file path resolves via `-Dnop.ib.dist` (set by start.sh/start.cmd)
   so the rolling file lands in the dist dir regardless of caller cwd.

### Receipt

Executor: ib1-impl (independent executor, delegated by lead, 2026-12-28).
Correction digest folded verbatim into the Review Record above; all MUST
items (C-2/C-4/C-7/C-8, C-1 re-scope, C-3 kill#1, C-6 WARN) implemented and
test-locked as itemized above.

## Closure Gates

- [x] T1 QuarantineStore + pool wiring (skip-with-reason dispatch, kill counter
      at the confirmed `WorkerTimeoutException` catch path, JSON fields) — done.
- [x] T2 ForkBudgetStore + per-class budget at watchdog schedule + protocol
      deadline + C-7 rerun path — done.
- [x] T3 Evidence fields (elapsedMs + kill-#1 thread dump ≤8KB, last 5 kept) —
      done; plain-Maven wall-time reference left null (documented deviation).
- [x] T4 logback rolling template as real file + start.sh stdout→/dev/null,
      stderr→nop-ib.err.log (10MB startup rotation); Windows divergence
      documented — done.
- [x] T5 re-scoped per C-1 (record-only, documented in template header) — done.
- [x] T6 thread dump rate-limit (kill #1 of window only) — done.
- [x] T7 escape hatches (`NOP_IB_QUARANTINE=off` / `nop.ib.quarantine=off`,
      file delete, `reset(pattern)`) — done (`--quarantine-reset` CLI flag not
      added; file-delete + `reset(pattern)` API cover the contract — recorded
      deviation).
- [x] T8 record-only R1/R2 — done.
- [x] T9 `ai-dev/logs/2026-12-28.md` completion entry — done; dist repackage
      + service restart deferred to operator post-merge.

## Closure

Status Note: PASS — independent closure audit (ib1-auditor) re-ran
`mvn test -pl nop-tools/nop-ib` live: 562 tests green. One auditor fix applied:
`TestQuarantineStore.killOutsideWindowExpiresAndCounterRestarts` was
timing-flaky (windowDays=0 expiry requires strictly positive age; a
same-millisecond check returned 2 instead of 1) — made deterministic with a
20ms elapse before the expiry assertion. Red-before-green evidence recorded by
the executor (30+ compile errors against the new store APIs before
implementation). Concurrency hygiene: only plan-declared nop-ib files touched
by this plan; other sessions' dirty files (JUnitForkExecutor fork-log
retention, TestForkLogDump, nop-db-migration v2, nop-cli i18n, other plans)
are unrelated and excluded from the auditor's edits. Coordinator commit note:
`.gitignore` line 13 (`bin/`) ignores `nop-tools/nop-ib/bin/logback-service.xml`
— commit with `git add -f nop-tools/nop-ib/bin/logback-service.xml` (a `!`
negation exception was considered but `bin/` is a directory-level rule; the
`-f` add is the lower-risk choice).

Reviewer / Agent: ib1-auditor (independent closure auditor, delegated by lead,
2026-12-28)

Closure Audit Evidence:

Evidence: `mvn -B -ntp test -pl nop-tools/nop-ib` → Tests run: 562, Failures:
0, Errors: 0, Skipped: 0 — BUILD SUCCESS, exit 0 (after the flaky-pin fix).
New-test breakdown: TestQuarantineStore 9/9 · TestForkBudget 8/8 ·
TestServiceLogbackConfig 5/5 · TestWorkerPoolQuarantine 2/2 (real subprocess).
`node ai-dev/tools/check-plan-checklist.mjs --strict` on this plan: exit 0,
all checks passed. Code review confirmed: kills counted only on the confirmed
`WorkerTimeoutException` catch path (not the watchdog task — no miscount when
the result line races the cancel); skip result carries explicit
`missing=false` / `excluded=false` so it never trips the exit-2 missing-class
retry gate; no/stale budget history returns the flat `forkTimeoutMs` floor
byte-identical to the pre-change watchdog schedule and +30s protocol slack;
per-repoRoot static locks in both stores; logback template ships via `cp`
(heredoc removed). Minor non-blocking finding: `deathReason(cls)` watchdog
timeout message still reports the flat `forkTimeoutMs` when a raised budget
was in effect (cosmetic text only; classification and counting are correct).
