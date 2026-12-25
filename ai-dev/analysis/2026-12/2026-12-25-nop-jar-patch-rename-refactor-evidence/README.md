# 2670 Phase 1 nop-refactor evidence index (2026-12-25)

Executor: plan2670-executor-p1 (subagent of lead). All operations via `io.nop.refactor.core.cli.NopRefactorCli`
(standalone entry; no `nop-cli` module exists on this host — see capability notes). Launcher harness:
`Refactor2670Launcher.java` (CoreInitialization bootstrap; the CLI itself does not bootstrap VFS; compiled classes were scratch under `_tmp` and are not archived).
Ruleset: `_tmp/refactor2670-rules/_vfs/nop/lint/rules/2670/*.rule.yml` (project-configured rules, not product changes).

## Rename operations (nop-refactor rename, per type; preview -> review -> apply)

| # | symbol -> new name | edits | files | parseOk | symbolIntact | nonApplied |
|---|---|---|---|---|---|---|
| 1 | io.nop.jarpatch.cli.NopJarPatchMain -> NopArtifactPatchMain | 16 | 5 | true | true | 0 |
| 2 | io.nop.jarpatch.cli.NopJarPatchMainTest -> NopArtifactPatchMainTest | 1 | 1 | true | true | 0 |
| 3 | io.nop.jarpatch.core.JarPatchErrors -> ArtifactPatchErrors | 307 | 50 | true | true | 0 |
| 4 | io.nop.jarpatch.core.JarPatchException -> ArtifactPatchException | 384 | 54 | true | true | 0 |
| 5 | io.nop.jarpatch.core.container.JarPatchContainerReader -> ArtifactPatchContainerReader | 90 | 24 | true | true | 0 |
| 6-9 | OwnershipTable nested: JarPatchAbstract/Collision/Reserved/Ownership -> ArtifactPatch* | 4/3/3/4 | 1 each | true | true | 0 |

Evidence: `rename-<n>-<Name>.apply.json` (RefactorResult JSON incl. diff + verification; preview JSONs were scratch under `_tmp` and are not archived).
Preview refusals seen and resolved BEFORE apply: #3 and #5 first refused with CONFLICT
"rename preview is not symmetric" — root cause: qualified FQN.MEMBER mentions
(`io.nop.jarpatch.core.JarPatchErrors.SCHEMA_INVALID` etc.) and nested-type imports
(`import FQN.PatchContainer;`) trigger asymmetric recount in the rename face. Precondition normalization
(manual, justified): 4 files converted to imported-simple-name / outer-import+qualified-member form
(ByteMapBlobStore, StrategyConfig, IndexNormalizer, ContainerView, PatchApplier, DirPatchApplier, PatchMerger,
CreateCommand, Wave9RealMatrixTest). The renames themselves remained tool-driven.

## Rewrite operations (nop-refactor preview/apply --rules /nop/lint/rules/2670/)

- Pass 1 (pkgdecl + import + fqn + string rules): applied=true, editsApplied=446, parseOk=true,
  nonApplied: 12 CONFLICT (benign overlap: shorter-prefix rule rewrote the same bytes with identical
  replacement text — audited line-by-line via planned-diff added/removed jarpatch counts 446/446),
  43 OUT_OF_SCOPE (xml/pom/target artifacts — documented, out of Java scope).
- Subsequent passes (nested-type imports, per-chain call rules with arg captures, arity variants 0/2/3/4,
  next-line-chained calls, constant-site literals) converged in multiple iterations. Successful archived
  apply payloads (per file): `apply2`=4 edits/2 files, `apply3`=54/21 (conflict 4), `apply4`=2/1,
  `apply5`=0 (fixed point), `apply6`=18/7 (conflict 1), `apply7`=1/1, `apply8`=0 (fixed point),
  `apply11`=3/3, `apply12`=0 (fixed point), `apply15`=8/4, `apply17`=3/3. All have `parseOk=true` and
  the same 43 OUT_OF_SCOPE non-Java targets per pass. Numbering gaps (apply9/10/13/14) are unarchived
  scratch/failed attempts; `apply16` is a failed rule-pattern compile attempt retained as log + `.err`
  only (no RefactorResult JSON; closed by `apply17`). `rewrite-ctors.apply.json` is likewise a log-only
  failed attempt (no RefactorResult JSON) closed by the manual constructor-declaration fix below.
- Evidence: `rewrite-package.apply*.json` (apply RefactorResults where present, plus two log-only failed
  attempts noted above; preview JSONs were scratch under `_tmp` and are not archived).

## Capability gaps (nop-refactor, this host) — for coordinator

1. **Qualified-name prefix rewrite is not expressible in general**: rewrite templates substitute whole
   captured nodes only; bare field-access VALUE chains (constants like
   `io.nop.jarpatch.core.Limits.MAX_MANIFEST_BYTES`, `PatchApplier.Mode.LOGICAL`,
   `PatchManifest.FORMAT` references) do not match any pattern shape (probes: literal chain, capture-tail,
   arg-list capture). Fixed via per-site literal rules (9 sites) + statement-literal rule — still
   nop-refactor-driven, but rule-per-site, not a general prefix rule.
2. **Rename face CONFLICT on FQN.MEMBER mentions / nested-type imports** (fail-closed asymmetry) —
   required manual precondition normalization of 9 files before the rename could apply.
3. **rename never moves files** (documented): declaring files + directories git mv'd manually.
4. **Type rename leaves constructor declarations unchanged** (tool refuses "constructor rename IS a class
   rename"): 9 constructor declaration identifiers fixed manually (ArtifactPatchErrors ×1,
   ArtifactPatchException ×4, OwnershipTable nested ×4) + 1 missed bare nested-type use
   (PatchMerger try-with-resources) — minimal, recorded.
5. No `nop-cli` module and no GraphQL service host on this machine: standalone `NopRefactorCli` main used,
   plus a `_tmp` bootstrap launcher (product CLI lacks CoreInitialization bootstrap — ran unmodified).

## Manual steps checklist (nop-refactor 不覆盖面)

- [x] git mv: nop-tools/nop-jar-patch -> nop-tools/nop-artifact-patch; -core/-cli module dirs renamed;
      src/main+test java/io/nop/jarpatch -> java/io/nop/artifactpatch (4 dirs).
- [x] poms: aggregate artifactId/name/modules; core+cli parent refs + artifactIds; cli -> core dependency coord;
      nop-tools/pom.xml module line. (pom comment still references roadmap/design doc paths — valid until Phase 3.)
- [x] check-streaming-gate.ps1: header, roots, allowlist entry -> ArtifactPatchContainerReader; gate exit 0.
- [x] README module-name references only (title + module table rows 55/56); command strings, .njp,
      `.nop-jar-patch/` control dir, design link intentionally left (Phase 2/3 scope).
- [x] fixtures NJP- file names untouched (per 2026-12-25 adjudication).

## Verification

- `git grep -c 'io\.nop\.jarpatch' -- nop-tools/nop-artifact-patch` -> 0 (exit 1).
- `git grep -l 'NopJarPatchMain\|JarPatchErrors\|JarPatchException' -- nop-tools` -> 0 files (exit 1).
- `io.nop.artifactpatch` occurrences in module: 539 (pre-change jarpatch 545; delta audited —
  6 fewer: qualified-mention normalization removed 5 duplicate FQN spellings + string-literal site counted once).
- `mvn -o test-compile -pl ...nop-artifact-patch-core,...nop-artifact-patch-cli` -> exit 0.
- `mvn -o test -pl ...core,...cli` -> BUILD SUCCESS exit 0; cli 9/9 green;
  core 195 run + 2 skipped, 0 failures/0 errors (36 test classes, all executed; pure rename removed no test).
  NOTE for coordinator: roadmap baseline says "core 204"; live count is 195 (+2 skipped). No test was
  deleted by this change (rename-only diff); 204-vs-195 looks like a baseline bookkeeping discrepancy — needs
  coordinator reconciliation, not a Phase 1 regression.
- check-streaming-gate.ps1 -> exit 0.
