# nop-ib — incremental build/test service

## Fork sizing & machine headroom (plan 2699, WI-IB2)

### Worker budget

- Default total worker budget (concurrent test forks across modules):
  `max(2, ceil(cores / 2))` — half the machine is reserved for your other
  programs. On a 16-core host: 8 forks (was `4 × cores` = 64, which caused the
  plan 2698 false-kill storm).
- Override: `-Dnop.ib.workerBudget=N`. Explicit values always win; raising the
  budget above `cores / 2` is **operator responsibility** — the watchdog +
  quarantine from plan 2698 remain the only safety net.
- Module slots: `max(4, budget / 4)` (independent knob
  `nop.ib.moduleSlots`). Fair share: each module takes
  `min(classCount, budget / slots)` workers, so live forks never exceed the
  budget.

### Service compression

- HTTP service mode caps concurrent jobs at
  `max(2, ceil(cores / 2))` (`nop.ib.serviceWorkerBudget` overrides; same ceil
  formula as the worker budget since plan 2699 — odd-core hosts agree).
- Per-job budget is compressed to `max(1, permits / activeJobs)` — compression
  can only **lower** a job's budget, never raise it above the default. A
  single active job keeps the full permit count.
- **CLI/stdio bypass (recorded limitation)**: `ib-run test` processes and the
  stdio JSONL mode do NOT share the service `JobBudget` semaphore — running a
  CLI invocation next to a busy service can reach ~2× the default fork count.
  No cross-process cap exists by design (record-only). Mitigation: run routine
  work through the service; for unavoidable CLI runs set
  `nop.ib.workerBudget` deliberately. `/v1/health` exposes
  `workerBudget` / `workerBudgetDefault` / `workerPermitsInUse` /
  `workerPermitsFree` so the cap is verifiable without reading code.

### Per-fork heap guard

- Each fork JVM gets `-Xmx` from `nop.ib.forkMaxHeap` (**default `1g`**) only
  when the module's surefire `argLine` does not already declare `-Xmx`
  (checked over post-tokenization arguments, so a resolved `${...}` token
  carrying `-Xmx` also suppresses the default).
- This is a **heap cap only** — it does not cap RSS or native/off-heap memory.
- Scope note: the nop-entropy root pom declares `argLine -Xmx8G …` inherited
  by most modules; for those modules the guard never applies (their own 8G
  `-Xmx` wins). Only modules whose effective argLine lacks `-Xmx` (nop-kernel
  subtree, `nop-rg-vector`, `nop-rg-cli`) receive the 1g default.

### Watchdog death reasons

Watchdog-timeout messages report the **actual adaptive per-class budget** in
effect, not the flat `forkTimeoutMs` (plan 2699 D5).
