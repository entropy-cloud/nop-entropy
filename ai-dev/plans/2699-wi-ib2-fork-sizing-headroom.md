# Plan 2699 — WI-IB2: nop-ib Fork Sizing / Machine Headroom

> **Plan Status**: completed

- **Status**: approved (dual-approval receipts below, appr-1/appr-2 corrections folded in) — implemented by independent executor ib2-impl; closed by independent closure auditor ib2-auditor 2026-12-28.
- **Project**: nop-tools-internal (`nop-tools/nop-ib`) — protected area; per `docs/context/ai-autonomy-policy.md` external-repo code rules.
- **Requirement source (user directive, verbatim intent)**: nop-ib fork concurrency must not starve the local machine — right-size worker concurrency and fix the root cause of the 6.5k watchdog-kill storm documented in plan 2698 (default `workerBudget = max(4, 4×cores)` = 64 on 16 cores → 4× CPU oversubscription → each class's execution window diluted ~4× → false 300s kills of Maven-green tests).
- **Skill**: none (plan-only authoring; live-code investigation evidence recorded inline)

## 1. Live-code findings (evidence, master worktree 2026-12-28)

All paths relative to `nop-tools/nop-ib/src/main/java/io/nop/ib/`.

| # | Finding | Exact location |
|---|---|---|
| F1 | `WORKER_BUDGET` default `max(4, 4 × availableProcessors())`; sysprop `nop.ib.workerBudget` overrides | `cli/TestCommand.java:63-64` (javadoc :54-62 still endorses 4× oversubscription — must be rewritten) |
| F2 | `workerBudget(override)` seam: per-job override (service) or the static default; CLI passes 0 → full default | `cli/TestCommand.java:75-77` |
| F3 | `MODULE_SLOTS = max(4, WORKER_BUDGET / 4)` — derived from the SAME budget; lowering the default keeps module slots at the floor 4 | `cli/TestCommand.java:107-113` |
| F4 | Budget → live fork JVMs: a fair-share semaphore; each module acquires `want = min(classCount, budget/slots)` permits and spawns exactly `want` resident workers ⇒ live forks per invocation ≤ budget | `cli/TestCommand.java:393-394, 450, 478` (`-pl`) and `:847-851, 859, 869, 893` (plan scope) |
| F5 | Pool pre-spawns `min(workers, classes)` workers in parallel; dispatch pool fixed at `workers` threads; `idle.poll(5s)` then cold-spawn on demand | `junit/JUnitWorkerPool.java:184-204, 226-231, 290-294` |
| F6 | Service layer `JobBudget.fromSystem`: job-count semaphore `max(2, cores/2)` (sysprop `nop.ib.serviceWorkerBudget`), per-job compression `max(1, permits / activeJobs)` — NOTE: floor is **1**, not 2 as quoted in the directive | `service/JobBudget.java:24-30, 36-39` |
| F7 | One `ServiceCore` per serve process (`new ServiceCore(cores, …)` in `--http` mode) with `JobBudget` as a single instance ⇒ the service-level permit budget IS global across all project lanes (health `workerPermitsInUse/Free` reads it); stdio JSONL mode has NO budget | `cli/ServeCommand.java:37-38`, `service/ServiceCore.java:70, 146, 1002-1003` |
| F8 | NO `-Xmx`/`-Xms` anywhere in fork spawn code; the only JVM args are `-Dsurefire.test.class.path`, module `surefireArgLine` tokens (may itself carry `-Xmx`), `-D` flags, JFR opt-in, `-cp` | `junit/JUnitWorkerPool.java:902-1006` (`cmdPrefix()`; argLine token loop :959-978); repo-wide grep for `Xmx` hits only a comment in `JUnitForkExecutor.java:723` |
| F9 | Cosmetic (IB1 closure): the poll-loop death paths call the 1-arg `deathReason(cls)` which reports the **flat `forkTimeoutMs`**, even when an adaptive per-class budget (`budgetMsFor(cls)`) was in effect; a correct 2-arg overload already exists | `junit/JUnitWorkerPool.java:296` (`runClass(cls, budgetMs)`), `:796, 800` (`throw deathReason(cls)`), `:825-839` (`deathReason(cls, budgetMs)` exists, unused by the loop) |
| F10 | Windows/macOS parity: `cmdPrefix()` uses `java.home/bin/java`, `ProcessBuilder`, `descendants()` teardown — no platform-specific branch; behavior identical. Plan 2698 already established the storm reproduces on this macOS host. | `JUnitWorkerPool.java:655-731, 841-899, 1063-1066` |

### Root cause confirmation (2698 linkage)

On the 16-core host: budget 64 ⇒ full-module sweep runs up to 64 concurrent fork JVMs (F4) ⇒ ~4× CPU oversubscription ⇒ wall-clock per class stretched ~4× ⇒ the 300s flat watchdog fired on tests that are Maven-green, 6,537 kills (plan 2698 §1). The service compression (F6) masked the problem only while ≥4 jobs were concurrently active.

## 2. Pinned design (adjudicated numbers)

### D1 — Default effective worker budget: `max(2, ceil(cores / 2))`

- Replace F1 with `max(2, (cores + 1) / 2)`; cores from an **injectable supplier** (test seam), not a live `availableProcessors()` read inside the constant. On 16 cores: **64 → 8**.
- Semantics unchanged for `nop.ib.workerBudget` sysprop: explicit value still wins, documented as **operator responsibility** (an operator raising it above cores/2 accepts starvation risk; the watchdog + quarantine from 2698 remain the safety net).
- `MODULE_SLOTS` (F3) stays `max(4, budget / 4)` — floor 4 preserved, so a full sweep still gets surefire-forkCount parity per module while total live forks stay ≤ 8.
- Rewrite the F1 javadoc: the old "matching mvn's oversubscription profile is empirically safe" rationale is superseded by plan 2698's kill-storm evidence; half the machine is reserved for the user's other programs.
- **Known trade-off (accepted by directive)**: full-repo sweeps get ~2-4× less fork parallelism → wall-clock regression vs the 4× budget. Mitigations kept in place: LPT dispatch order (TestCommand :432-437, :856), fair-share floors, test cache, and the override knob. The -pl sweep of small slices is barely affected (slice of ≤4 modules: `budget/slots` per module = 2 with the new default vs 4+ before — pinned in tests).

### D2 — Compression interaction: floor stays `max(1, permits/activeJobs)`, never raises

- The directive quoted `max(2, permits/activeJobs)`; live code (F6) pins `max(1, …)`. **Adjudication: keep `max(1, …)`** — raising the floor to 2 would let 8 concurrent jobs demand 16 forks against a service permit cap of 8, reintroducing 2× oversubscription exactly where the budget is meant to bind.
- Approver-2 note: `TestCommand.java:68-69` javadoc still claims compression `max(2, permits/activeJobs)` — contradicts live `JobBudget.acquire()` `max(1, …)`; T2 must correct that javadoc too, not only `JobBudget`'s. Also `JobBudget.fromSystem` uses `max(2, cores/2)` (floor division) which equals the D1 default only on even-core hosts (odd cores: 4 vs ceil→5); either state the divergence in D6 or align `fromSystem` to the same D1 formula.
- Combined semantics made explicit (pinned by test): service per-job budget = `JobBudget.acquire()` value ≤ `JobBudget.permits` (default = new D1 default); `TestCommand.workerBudget(override)` applies `Math.max(1, override)` — compression can only **lower**, never raise above the default. Single-job service period keeps the full `permits` (= new default), so single-project behavior is unchanged in ceiling.

### D3 — Service-wide fork cap: already global; make it visible, not new

- F7: the `JobBudget` semaphore is one instance per service process shared across all `queue.laneRoots()` lanes ⇒ two concurrent projects cannot exceed `permits` forks **via the HTTP service** — the directive's "two projects double-starve" scenario is already structurally prevented there.
- Gap that remains: **CLI invocations** (`ib-run` processes, stdio mode) bypass `JobBudget` entirely and each takes the full default. A cross-process fork cap is out of scope (record-only): no cheap, correct mechanism exists (file-lock accounting is a new failure mode). Mitigation (documented in README + health surface): run routine work through the service; if a CLI run is unavoidable, set `nop.ib.workerBudget` deliberately.
- Plan action: surface `workerBudgetInUse/Free` is already in `/v1/health` (F7); add the effective default value + the D2 combined rule to the health/README text so an operator can verify the cap without reading code.

### D4 — Memory guard: conservative per-fork heap cap (cheap, in `cmdPrefix()`)

- F8 shows forks inherit the JVM default max heap (often 25% of physical RAM ⇒ up to 4 GB per fork on this host × 8 forks = potential 32 GB). Spawn code already builds the arg list (F8) — adding tokens is cheap.
- Pin: in `cmdPrefix()`, after the POST-TOKENIZATION argLine tokens are added to the built cmd (appr-1(c)), scan the built cmd for any token starting `-Xmx`; append `-Xmx` from sysprop `nop.ib.forkMaxHeap` (default **`1g`**) **only when none is present** (module-declared heap wins, including heap arriving via a resolved `${...}` token — appr-1(d)/T5g; avoid duplicate-flag conflicts). No `-Xms`, no other flags. Heap-only: this caps the fork's Java heap, not RSS/native memory.
- Hazards guarded: a genuinely memory-hungry suite can still declare its own heap via surefire argLine or raise the sysprop. **Scope is narrow (appr-1(b), §8)**: ~25 of 45 nop-entropy modules inherit `-Xmx8G` from the root pom and are NOT covered by this guard — for them D4 never applies. Guard applicability quantified in §8 before first run; no "-Xmx ≤1g typical" claim is made.

### D5 — Cosmetic death-reason fix (one line × 2 call sites)

- `JUnitWorkerPool.java:796, 800`: change `deathReason(cls)` → `deathReason(cls, budgetMs)` so the watchdog-timeout message reports the **actual adaptive budget** that was in effect, matching the watchdog's own stderr line (:759-761) and quarantine evidence. No behavior change beyond message text; pinned by unit test (T5).

### D6 — Documentation

- `nop-tools/nop-ib/docs` (or README where one lives) + config sample comment: new default formula, override semantics and operator responsibility, D2 combined rule, D3 service-vs-CLI note (CLI/stdio bypass is **record-only**), D4 heap knob. One short section, not prose drift. `-Xmx` must be described as **heap-only** (not an RSS/memory cap — appr-1(e)). Note the odd-core alignment: `JobBudget.fromSystem` now uses the same ceil formula as the D1 default (appr-2 C3).

## 3. Tasks

| # | Task | Files | Red-before-green? |
|---|---|---|---|
| T1 | Default-sizing: injectable cores supplier; default `max(2, ceil(cores/2))`; rewrite F1 javadoc | `cli/TestCommand.java` (+ test) | Yes — T5a first |
| T2 | D2: pin compression never-raises + `max(1,…)` floor in javadoc/test (code already correct; test only) | `service/JobBudget.java` javadoc, test | Test-only |
| T3 | D4: `-Xmx` default in `cmdPrefix()` with argLine-contains check + sysprop override | `junit/JUnitWorkerPool.java`, test | Yes — command-line unit test first |
| T4 | D5: `deathReason(cls, budgetMs)` at :796/:800 | `junit/JUnitWorkerPool.java` | Yes — message-content test first |
| T5 | Unit tests (below) | nop-ib test sources | — |
| T6 | D6 docs + health text wording | nop-ib docs/README, `service/ServiceCore.java` (health map wording only) | No |
| T7 | Verification: `mvn -pl nop-tools/nop-ib test` green; live service restart; one real `check` + one `-pl 2-module` sweep on this 16-core host; confirm live forks ≤ 8 (jcmd process count) and no new watchdog kills vs 2698 baseline | — | Gate |

## 4. Test plan (pinned)

Inject cores via a package-private seam (`TestCommand.defaultBudget(IntSupplier)` or constructor/static field settable in tests); never assert against live `availableProcessors()`.

- **T5a**: 16-core supplier → default budget == 8; 4-core supplier → 2; 1-core supplier → 2 (`max(2, …)` floor).
- **T5b**: explicit `nop.ib.workerBudget` (and the per-job override param) still wins over the computed default.
- **T5c**: compression property: for all n in 1..permits, `JobBudget.acquire()` result ≤ default budget and `Σ per-job` ≤ permits; floor stays 1 (n = permits ⇒ each 1).
- **T5d**: fair-share math under the new default: 8-module -pl sweep → per-module want == 2; 2-module slice → want == 4 (`budget/slots`), total ≤ 8.
- **T5e**: `deathReason` with watchdog fired shows the adaptive budget value, not the flat `forkTimeoutMs`, when they differ.
- **T5f**: `cmdPrefix()` tokenized view (C4) — no `-Xmx` in post-tokenization tokens ⇒ appended `-Xmx1g` (or sysprop value); tokens already containing `-Xmx512m` ⇒ no duplicate appended.
- **T5g** (appr-1(d)): argLine that is only a `${...}` token resolving to `-Xmx2g` ⇒ resolved token present, no duplicate appended.
- **T5h** (appr-2 C3): `JobBudget.fromSystem(cores)` uses `max(2, ceil(cores/2))` — odd cores pinned (5 cores ⇒ 3, 7 cores ⇒ 4); sysprop `nop.ib.serviceWorkerBudget` still wins.

## 5. Hazards

1. **Latency regression for IO-bound / wide sweeps** (D1): the 4× budget was chosen for wall-clock; halving to cores/2 slows full-repo sweeps. Accepted by user directive; mitigations: LPT order, cache, override knob; T7 records before/after wall clock so the regression is quantified, not silent.
2. **`-Xmx1g` too tight for an exotic suite** (D4): failure mode is OOM in fork → differential rerun / surefire fallback still classifies it honestly; escape = surefire argLine or sysprop. Documented in D6.
3. **CLI/service mix** (D3): simultaneous CLI + service jobs can still reach 2× default forks. Record-only + operator guidance; not silently accepted as fixed.
4. **Test seam drift**: the budget constant is static; tests must not mutate global state on other tests — use the supplier seam, not `System.setProperty` ordering tricks.

## 6. Out of scope (recorded)

- Cross-process fork accounting (D3 gap) — needs a design of its own (file-lock ledger vs cgroup); not attempted here.
- Changes to watchdog/quarantine mechanics (plan 2698, shipped).
- stdio-mode (design-05) budgeting parity beyond the shared default constant.

## 7. Review Record (approver corrections, folded 2026-12-28)

### appr-1 (independent plan auditor, round 2)

- **(a) T1 scope widened**: the injectable cores supplier must also be consulted inside `moduleSlots()` and the `moduleTestPool` sizing — both are static-final/static-init today and would freeze the old 4× budget at class-load. Resolution: `WORKER_BUDGET` static constant converted to a computed method (`workerBudgetDefault()`) over the injectable supplier; `moduleTestPool` converted to lazy init after the seam so T5d sees injected cores.
- **(b) D4 fact rewrite**: ~10+ nop-entropy modules declare `argLine -Xmx8G -Xms512m -XX:MaxMetaspaceSize=2g` (root `pom.xml:182-184`, inherited by every module that does not override) — for those modules **D4 never applies** (argLine already carries `-Xmx`; forks stay 8G, uncapped by this guard). The original "-Xmx ≤1g typical" claim is retracted. T3 must quantify how many modules fall under the 1g default before the first run (recorded in §8).
- **(c) D4 presence check scope**: the `-Xmx` presence check must run over the **POST-TOKENIZATION cmd tokens** — after `${...}`/`@{...}` resolution (tokenizer `JUnitForkExecutor.java:684-711`, quote-aware; `@{` tokens dropped at `cmdPrefix` :963-965). Scan the built cmd list for any token starting `-Xmx`; append `-Xmx<nop.ib.forkMaxHeap, default 1g>` only if absent.
- **(d) T5g added**: argLine that is only a `${...}` token resolving to `-Xmx2g` ⇒ no duplicate appended (resolution-then-scan order pinned).
- **(e) D6 wording constraint**: docs must **NOT** claim `-Xmx` caps RSS/memory — it caps heap only.

### appr-2 (lead adjudication, round 2)

- **C1 line refs refreshed**: ServiceCore health keys at `ServiceCore.java:1002-1003`; `cmdPrefix` spans :902-1006 with the argLine token loop at :959-978 (supersedes F7/F8 line citations).
- **C2 (must)**: `TestCommand.java:68-69` javadoc claims compression floor `max(2, permits/activeJobs)` contradicting the live `max(1, …)` (`JobBudget.acquire()`). Fix that javadoc in T2, not only `JobBudget`'s.
- **C3 (adjudicated: ALIGN)**: `JobBudget.fromSystem` floor division `max(2, cores/2)` diverges from the D1 ceil default on odd-core hosts. Resolution: align `fromSystem` to the same ceil formula `max(2, ceil(cores/2))` (own sysprop `nop.ib.serviceWorkerBudget` retained), pinned by test.
- **C4**: T5f pins the **tokenized** view (post-tokenization/post-resolution tokens), not the raw argLine string.

### Approval receipts

- [x] Independent plan auditor: PASS (round-2 corrections appr-1(a)-(e) folded above).
- [x] Lead adjudication receipt (C1-C4 folded above).

## 8. T3 quantification (pre-first-run, 2026-12-28, master worktree)

Root `pom.xml:180-186` sets surefire `argLine` = `${jacocoArgLine} -Xmx8G -Xms512m -XX:MaxMetaspaceSize=2g -XX:+UseG1GC -XX:+UseStringDeduplication`, inherited by every module that does not override. Repo-wide pom scan (45 modules):

- argLine declared at root only (inherited `-Xmx8G` ⇒ **D4 inapplicable, uncapped 8G forks**): the majority of modules — every pom except the six below that touch argLine.
- argLine overridden **with own `-Xmx`** (D4 inapplicable, own heap wins): `nop-metadata/nop-metadata-service` (-Xmx3g), `nop-message/nop-message-debezium` (-Xmx2g), `nop-datav/nop-datav-service` (-Xmx2g).
- argLine overridden **without `-Xmx`** (1g default APPLIES): `nop-tools/nop-rg/nop-rg-vector`, `nop-tools/nop-rg/nop-rg-cli` (`--add-modules jdk.incubator.vector`), and the `nop-kernel/pom.xml` subtree (`${jacocoArgLine}` only, 18 child modules, none re-declaring argLine).

**Net: 20 of 45 modules fall under the `nop.ib.forkMaxHeap=1g` default; 25 modules carry their own (root-inherited 8G or 2g/3g) `-Xmx` and are untouched by D4.** Corollary (appr-1(b)): D4 is a narrow guard, not a repo-wide memory cap; the 8G inherited forks are unchanged by this plan (recorded, out of scope).

## 9. Execution Record (executor ib2-impl, 2026-12-28)

Implementation (all in `nop-tools/nop-ib`):

- **D1/T1**: `TestCommand.WORKER_BUDGET` static constant removed → `workerBudgetDefault()` = `max(2, Integer.getInteger("nop.ib.workerBudget", (cores+1)/2))`; injectable `IntSupplier` seam (`setCoresSupplier`, `cores()`); `moduleSlots()` consults it; `moduleTestPool` converted from static-final fixed pool to lazy double-checked init (appr-1a) so the pool width reflects the injected cores; `-pl`/plan-scope fair-share sites now call `moduleSlots()` per dispatch instead of the frozen constant. Old 4×-oversubscription javadoc rewritten per plan 2698 evidence; compression javadoc `max(2,…)` → `max(1,…)` (appr-2 C2, TestCommand :68-69).
- **D2/T2**: code already `max(1, permits/activeJobs)`; floor + never-raise pinned by T5c (per-acquire ≤ permits, monotone non-increasing, floor 1 at full occupancy). NOTE (recorded): jobs granted an earlier/larger compressed budget keep it — staggered acquires can transiently exceed `permits` in SUM; existing JobBudget semantics, unchanged by this plan (plan §4 T5c's "Σ≤permits" phrasing only holds for simultaneous occupancy; test pins the simultaneous case).
- **C3/T5h**: `JobBudget.fromSystem` aligned to `max(2, ceil(cores/2))` (own sysprop `nop.ib.serviceWorkerBudget` retained), pinned by odd-core tests.
- **D4/T3**: `cmdPrefix()` now calls `appendMaxHeapIfAbsent(cmd)` immediately after the argLine tokens are merged — scans the BUILT cmd for any token starting `-Xmx` (post-tokenization/post-`${}` resolution, `@{}` already dropped) and appends `-Xmx$nop.ib.forkMaxHeap` (default `1g`) only if absent. Helper is public-static for the tokenized-view pins (T5f/T5g). Heap-only; no RSS claim.
- **D5/T4**: poll-loop death paths (`runClass`) now throw `deathReason(cls, budgetMs)`; 1-arg overload removed (was the only remaining caller pattern); message text factored into `watchdogTimeoutMessage(budgetMs, cls)` pinned by T5e.
- **D6/T6**: `nop-tools/nop-ib/README.md` created (sizing/compression/CLI-bypass/heap/watchdog sections; heap-only wording; ceil-alignment note); `/v1/health` now also exposes `workerBudgetDefault` + `forkMaxHeap` (ServiceCore health map, wording only).
- Tests: `TestForkSizingHeadroom` (10: T5a×2, T5b, T5d, T5f×3, T5g, T5h, T5c), `TestWatchdogBudgetMessage` (2: T5e). Existing `TestWave7ExperimentKnobs` updated for the removed static constant (no behavior pin lost). Existing service/health tests use even cores (2/4/8) so ceil alignment leaves them byte-identical.

### Verification

- **Full gate (§9.1)**: `mvn -pl nop-tools/nop-ib test` → **Tests run: 574, Failures: 0, Errors: 0, Skipped: 0 — BUILD SUCCESS, MVN_EXIT=0** (2026-12-28 22:24, host under background load ~30-38 from other projects' lanes; no restarts, no commits).

- New pins: `TestForkSizingHeadroom` 10/10 green + `TestWatchdogBudgetMessage` 2/2 green — `mvn -pl nop-tools/nop-ib test -Dtest='TestForkSizingHeadroom,TestWatchdogBudgetMessage'` → `Tests run: 12, Failures: 0, Errors: 0` / BUILD SUCCESS / exit 0.
- Full gate: see §9.1 below.
- T7 deviations: **live service restart NOT performed** — executor directive explicitly forbids service restart ("No service restart"); the live `/v1/health` was read (16 cores, `workerBudget:8` = the service permit cap, unchanged by this plan's code until the deployed jar is refreshed). The real `check` + `-pl 2-module` live sweep with jcmd fork-count confirmation is likewise deferred: during execution the shared host ran another project's nop-ib sweep (load average 20-59, 8-16 fork JVMs from `coblab`/other lanes) — running a live sweep into that contention would both skew wall-clock measurements and add load to another session's work. Recorded as follow-up for the operator once the machine is quiet and the rebuilt nop-ib jar is deployed to `nop-dist`.
- Environment notes (recorded): (1) root pom's surefire `argLine` uses `${jacocoArgLine}` from the activeByDefault `coverage` profile — invoking `surefire:test` directly (skipping the lifecycle) leaves it literal and the fork crashes with "Error occurred in starting fork"; verification must use the `test` lifecycle. (2) A first version of T5c deadlocked (9th `JobBudget.acquire()` while all 8 permits held) — rewritten to pin the floor on the n-th concurrent acquire instead of a post-hoc batch.

### Files touched (plan-declared only)

- `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java`
- `nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitWorkerPool.java`
- `nop-tools/nop-ib/src/main/java/io/nop/ib/service/JobBudget.java`
- `nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java` (health map wording/keys only)
- `nop-tools/nop-ib/README.md` (new)
- `nop-tools/nop-ib/src/test/java/io/nop/ib/cli/TestForkSizingHeadroom.java` (new)
- `nop-tools/nop-ib/src/test/java/io/nop/ib/junit/TestWatchdogBudgetMessage.java` (new)
- `nop-tools/nop-ib/src/test/java/io/nop/ib/cli/TestWave7ExperimentKnobs.java` (removed static-constant reference only)
- `ai-dev/plans/2699-wi-ib2-fork-sizing-headroom.md` (this file)

Other sessions' dirty files (`JUnitForkExecutor.java`, `TestForkLogDump.java`, nop-db-migration v2, `MainCommand.java`, `nop-cli-errors.i18n.yaml`) were NOT touched. No git commit performed.

### Red-before-green evidence

- **T1/T3/T4 red**: first run of the new test classes failed at testCompile — `找不到符号: setCoresSupplier / workerBudgetDefault / appendMaxHeapIfAbsent / watchdogTimeoutMessage` (seams did not exist); second intermediate run showed behavioral red (`workerBudgetDefault` still-computed values: `expected:<8> but was:<12>` on the sysprop path; compression pin iterations) before final green.

## Goals

- D1: default worker budget `max(2, ceil(cores/2))` via an injectable cores seam consulted by `workerBudgetDefault()`, `moduleSlots()` and the lazy `moduleTestPool` (no stale static).
- D2: service compression floor stays `max(1, permits/activeJobs)`, never raises; `JobBudget.fromSystem` aligned to the same ceil formula (C3).
- D3: service-wide fork cap already global — surface the effective default + forkMaxHeap in `/v1/health`; CLI/stdio bypass recorded, not "fixed".
- D4: post-tokenization `-Xmx` guard in `cmdPrefix()` (heap-only, `nop.ib.forkMaxHeap` default 1g, append-only when absent).
- D5: watchdog death reason reports the actual adaptive `budgetMs` at both poll-loop sites.
- D6: README + health wording (heap-only, no RSS claim; ceil alignment noted).

## Non-Goals

See §6 Out of scope (recorded): cross-process fork accounting, watchdog/quarantine mechanics (plan 2698), stdio-mode budgeting parity.

## Current Baseline

- Before this plan: `WORKER_BUDGET = max(4, 4×cores)` (= 64 forks on this 16-core host), static constants frozen at class-load, no per-fork heap guard, watchdog messages reporting the flat `forkTimeoutMs` (plan 2698 documented 6,537 false 300s kills).

## Phase 1 — Implement D1-D6 + test pins

Status: done

Exit Criteria: all tasks T1-T7 complete; `mvn -pl nop-tools/nop-ib test` green including T5a-T5h pins; closure audit PASS.

- [x] T1 default sizing + injectable seam (TestCommand)
- [x] T2 compression floor/never-raise pinned (JobBudget javadoc + T5c)
- [x] T3 `-Xmx` guard in cmdPrefix (JUnitWorkerPool)
- [x] T4 deathReason(cls, budgetMs) at both poll-loop sites
- [x] T5 unit tests T5a-T5h
- [x] T6 docs/README + health keys
- [x] T7 full gate green (deviations recorded in §9)

## Closure Gates

- [x] Full gate `mvn -pl nop-tools/nop-ib test` → Tests run: 574, Failures: 0, Errors: 0 (re-run by auditor 2026-12-28 after the D4 wiring fix below).
- [x] New pins green: TestForkSizingHeadroom 10/10, TestWatchdogBudgetMessage 2/2.
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2699-wi-ib2-fork-sizing-headroom.md --strict` → PASS.
- [x] Scoped diff reviewed; other sessions' dirty files excluded from the commit list.

## Closure

Status Note: PASS with one auditor-caught defect fixed during closure — the D4 guard helper `appendMaxHeapIfAbsent(cmd)` returns a new list but `cmdPrefix()` discarded the return value, so the `-Xmx` default never reached the real fork command in production (tests passed because they consume the return value). Fixed in-place at the call site (`cmd.clear(); cmd.addAll(appendMaxHeapIfAbsent(cmd))` — `cmd` is captured by a lambda below and must stay effectively final); first attempt (`cmd = appendMaxHeapIfAbsent(cmd)`) failed compile (lambda finality, line 1019) and was corrected; full gate re-run green. Everything else reviewed matches the pinned design D1-D6.

Reviewer / Agent: ib2-auditor (independent closure auditor, 2026-12-28)

Closure Audit Evidence:

Evidence:
- `mvn -pl nop-tools/nop-ib test` (auditor re-run after the fix): **Tests run: 574, Failures: 0, Errors: 0, Skipped: 0 — BUILD SUCCESS, exit 0** (2026-12-28 22:25+08:00), incl. TestForkSizingHeadroom 10/10 + TestWatchdogBudgetMessage 2/2.
- `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2699-wi-ib2-fork-sizing-headroom.md --strict` → PASS, exit 0 (after closure sections added).
- Code review verified: D1 seam consulted by `workerBudgetDefault()`/`moduleSlots()`/lazy `moduleTestPool()`, no stale `WORKER_BUDGET`/`MODULE_SLOTS` references (repo grep clean); D4 guard runs over the post-tokenization cmd (`@{}` dropped, `${}` resolved before the scan; no duplicate when `-Xmx` present); D2 floor `max(1,…)` never-raise (T5c); C3 ceil alignment in both `TestCommand.workerBudgetDefault()` and `JobBudget.fromSystem` (odd cores pinned); D5 both poll-loop sites use `deathReason(cls, budgetMs)`; health keys `workerBudgetDefault` + `forkMaxHeap` added; README says heap-only, no RSS claim.
- Semantics spot-checks: no-history budget floor unchanged (`forkTimeoutMs` default 300_000, `budgetMsFor` floor untouched — IB1 byte-identical 300s invariant preserved); `workerBudgetDefault()` used by BOTH the default path (`workerBudget(0)`) and the compression cap (`JobBudget.fromSystem` same ceil formula) — never-raise holds; single active job keeps full `permits` (T5c pins per=permits at n=1).
- Scope exclusion confirmed via `git diff`/`git status`: `JUnitForkExecutor.java` and `TestForkLogDump.java` carry another session's fork-log-prune changeset (duplicated `dumpForkLog` javadoc in their diff) — NOT part of plan 2699's changeset, excluded from the commit list along with nop-db-migration v2 / `nop-cli-errors.i18n.yaml` dirty files.
- Known limitation recorded: T7's live sweep/restart remains an operator follow-up (§9 deviations), and T5g pins the simulated post-resolution token list rather than an end-to-end `${}` resolution test (acceptable: resolution order is structurally guaranteed by the cmdPrefix token loop, verified by review).
