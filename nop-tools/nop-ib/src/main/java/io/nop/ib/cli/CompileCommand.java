package io.nop.ib.cli;

import io.nop.ib.compile.IncrementalCompileExecutor;
import io.nop.ib.compile.MavenFallback;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.json.JsonOut;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.scope.PlanResult;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code nop-ib compile}: selective compilation over the planned scope.
 * Semantics (design 05 §九/§7.3, roadmap item 16):
 * <ul>
 *   <li>plan first; a required fallback delegates to Maven when
 *       {@code --on-fallback=maven} (default), refuses with exit 2 when
 *       {@code --on-fallback=fail};</li>
 *   <li>concurrency is controlled in-process (service lane / CLI single
 *       exit 75;</li>
 *   <li>never writes ~/.m2, never enters package phases.</li>
 * </ul>
 */
public final class CompileCommand {
    private static final int TASK_FALLBACK_SUCCEEDED = -1;
    static final int MAX_INLINE_DIAGNOSTICS_PER_MODULE = 30;

    public static int compile(IbEngine engine, List<String> paths, String plModules,
                              String onFallback, boolean allowPartial, boolean json,
                              PrintWriter out, PrintWriter err) {
        return compile(engine, paths, plModules, onFallback, allowPartial, json, out, err, List.of());
    }

    /** CLI entry that also records the invocation args in the telemetry record. */
    public static int compile(IbEngine engine, List<String> paths, String plModules,
                              String onFallback, boolean allowPartial, boolean json,
                              PrintWriter out, PrintWriter err, List<String> invocationArgs) {
        RunLog log = RunLog.start(engine.getRepoRoot(), "compile");
        try {
            int code = runCompile(engine, paths, plModules, onFallback, allowPartial, json,
                    out, err, log);
            log.exitCode(code);
            return code;
        } finally {
            log.close();
            RunTelemetryBridge.append(engine.getRepoRoot(), log, invocationArgs);
            RunLog.announce(out, log);
        }
    }

    /** {@code group:artifactId} -> artifactId (null when the form is unexpected). */
    static String artifactIdOfGa(String ga) {
        if (ga == null)
            return null;
        int colon = ga.indexOf(':');
        return colon >= 0 ? ga.substring(colon + 1) : ga;
    }

    static String canonicalSourcePath(String path) {
        return path.replace('\\', '/');
    }

    /**
     * design 12 §2.1: expand an explicit {@code --paths} scope to the union of the
     * named files and every uncommitted working-tree {@code .java} inside their
     * owning modules. {@code --paths} narrows test dispatch selection, never the
     * compile coverage — the correctness premise "tests run on products of the
     * current sources" must not be breakable by an explicit narrow scope.
     *
     * <p>Graceful degradation: outside a git repo (test fixtures) {@code git}
     * fails and the scope stays exactly the caller's paths — documented behavior,
     * the caller owns range responsibility there.
     *
     * @return sorted union of the original paths and the working-tree additions
     */
    static List<String> expandScopeToWorkingTree(IbEngine engine, IbModel model,
                                                 List<String> paths,
                                                 io.nop.ib.engine.SourceSnapshot snapshot,
                                                 io.nop.ib.cli.RunLog log) {
        java.util.LinkedHashSet<String> modules = new java.util.LinkedHashSet<>();
        for (String raw : paths) {
            String rel = raw;
            try {
                java.nio.file.Path abs = engine.getRepoRoot().resolve(raw).normalize();
                // canonical '/' form — Path.relativize().toString() leaks '\' on
                // Windows and moduleForPath would miss (plan 2609 follow-up fix)
                rel = canonicalSourcePath(engine.getRepoRoot().relativize(abs).toString());
            } catch (Exception e) {
                // keep the raw form; moduleForPath will miss and skip it
            }
            IbModule owner = model.moduleForPath(rel);
            if (owner != null)
                modules.add(owner.getArtifactId());
        }
        if (modules.isEmpty())
            return paths;
        // review F5: include direct dependencies of the owner modules in the scan
        // scope — a dirty upstream silently served stale bytecode to the named
        // downstream. One level (non-recursive): the planner's reactor closure
        // handles deeper chains once the upstream module enters the compile set.
        for (String id : new java.util.ArrayList<>(modules)) {
            IbModule ownerModule = model.module(id);
            if (ownerModule == null)
                continue;
            for (IbModule.DepEdge dep : ownerModule.getDependencies()) {
                String depArtifact = artifactIdOfGa(dep.getGa());
                if (depArtifact != null && model.module(depArtifact) != null)
                    modules.add(depArtifact);
            }
        }

        java.util.TreeSet<String> union = new java.util.TreeSet<>(paths);
        int added = 0;
        // design 12 §2.1: dirty detection is ib's own stat-prefilter + FastHash
        // snapshot — no git dependency; works identically in non-git directories
        // design 12 §2.2: the expansion is dirty/deleted *.java under declared
        // source roots. Resource roots are intentionally out of this scan: they
        // are neither compilation units nor this run's sync scope, and advancing
        // their snapshot entries would hide them from a later bare build.
        io.nop.ib.engine.SourceSnapshot.Result result =
                snapshot.scanSources(model, modules);
        // review F3: deleted sources must ride the scope too — their orphaned
        // .class products would otherwise survive in target and serve stale types
        // to compiled dependents (silent fake green when ABI-compatible).
        // Red probe 2026-11-25: disabling this loop made
        // deletedSiblingClassIsSweptWithPathsScope fail (orphan B.class survived).
        for (String deleted : result.deletedFiles()) {
            if (union.add(deleted))
                added++;
        }
        for (String changed : result.dirtyFiles()) {
            if (union.contains(changed))
                continue;
            union.add(changed);
            added++;
        }
        if (added > 0 && log != null)
            log.line("[nop-ib] scope expanded: +" + added + " working-tree file(s) beyond --paths");
        return new ArrayList<>(union);
    }

    /**
     * A {@code .java} path is a compilation unit only under a declared source
     * root (main/test/additional) or a Maven generated-sources root. Resource
     * fixtures keep the extension but are not sources; they must not trip the
     * "existing Java source planned to nothing" fake-green guard.
     */
    static boolean isCompilationSource(IbModel model, String repoRelPath) {
        if (repoRelPath == null)
            return false;
        String rel = repoRelPath.replace('\\', '/');
        if (!rel.endsWith(".java"))
            return false;
        IbModule owner = model.moduleForPath(rel);
        if (owner == null)
            return true;
        return underRoot(rel, owner.getSourceDir())
                || underRoot(rel, owner.getTestSourceDir())
                || underAnyRoot(rel, owner.getAdditionalSourceDirs())
                || underAnyRoot(rel, owner.getAdditionalTestSourceDirs())
                || rel.contains("/target/generated-sources/")
                || rel.startsWith("target/generated-sources/");
    }

    private static boolean underAnyRoot(String rel, List<String> roots) {
        if (roots == null)
            return false;
        for (String root : roots) {
            if (underRoot(rel, root))
                return true;
        }
        return false;
    }

    private static boolean underRoot(String rel, String root) {
        if (root == null || root.isBlank())
            return false;
        String norm = root.replace('\\', '/');
        while (norm.endsWith("/"))
            norm = norm.substring(0, norm.length() - 1);
        return !norm.isEmpty() && rel.startsWith(norm + "/");
    }

    /** shared body; when invoked from {@code check} the caller's run log receives
     *  the compile section (one durable record per CLI invocation). */
    static int runCompile(IbEngine engine, List<String> paths, String plModules,
                          String onFallback, boolean allowPartial, boolean json,
                          PrintWriter out, PrintWriter err, RunLog log) {
        IbModel model = engine.model();
        List<String> changed;
        io.nop.ib.engine.SourceSnapshot snapshotRef = null;
        if (paths != null && !paths.isEmpty()) {
            // design 12 §2.1: --paths narrows test DISPATCH selection, never the
            // compile COVERAGE. Working-tree modifications inside the named paths'
            // modules must compile too, or tests run on stale bytecode (silent
            // fake green when ABI-compatible; NoSuchMethodError red otherwise —
            // both observed live on 2026-11-25).
            snapshotRef = new io.nop.ib.engine.SourceSnapshot(engine);
            changed = expandScopeToWorkingTree(engine, model, paths, snapshotRef, log);
        } else if (plModules != null) {
            // -pl <artifactIds>: compile every changed+existing main source of the
            // modules (v1 semantics: explicit module scope = module-compile request)
            changed = new ArrayList<>();
            for (String artifactId : plModules.split(",")) {
                // `-pl :artifactId` coordinate form (wave6 6C-4)
                String id = artifactId.trim();
                if (id.startsWith(":"))
                    id = id.substring(1);
                IbModule module = model.module(id);
                if (module == null) {
                    err.println("usage error: -pl module not in reactor: " + artifactId);
                    return Commands.EXIT_USAGE;
                }
                List<Path> sourceDirs = new ArrayList<>();
                // aggregator/packaging=pom modules may declare no source roots at
                // all — skip silently, they simply contribute no fast-path files
                if (module.getSourceDir() != null)
                    sourceDirs.add(engine.getRepoRoot().resolve(module.getSourceDir()));
                // wave 11 audit fix: test sources must be in scope too — a stale
                // target/test-classes silently served old bytecode (fake green)
                if (module.getTestSourceDir() != null)
                    sourceDirs.add(engine.getRepoRoot().resolve(module.getTestSourceDir()));
                boolean taskOwnsGen = engine.tasksFor(artifactId).stream()
                        .anyMatch(t -> "before-compile".equals(t.trigger));
                for (Path src : sourceDirs) {
                    if (Files.isDirectory(src)) {
                        try (var stream = Files.walk(src)) {
                            stream.filter(p -> p.toString().endsWith(".java"))
                                    .forEach(p -> {
                                        String rel = canonicalSourcePath(engine.getRepoRoot().relativize(p).toString());
                                        // task-owning modules: _gen is the task's product (design 01
                                        // §七 L1); non-task modules: checked-in product, fast-path source
                                        if (!taskOwnsGen || !rel.contains("/_gen/"))
                                            changed.add(rel);
                                    });
                        } catch (Exception e) {
                            err.println("failed to enumerate sources of " + artifactId + ": " + e);
                            return Commands.EXIT_FAILED;
                        }
                    }
                }
            }
            // plan 2583: module-with-no-sources must NOT short-circuit the whole
            // -pl enumeration — the old in-loop early exit made
            // `-pl <no-source-parent>,<has-source-child>` return OK having
            // silently skipped the child's compile (fake green). Judge once,
            // after the full enumeration.
            if (changed.isEmpty()) {
                // no module in scope has main/test sources: nothing to fast-path compile
                return Commands.EXIT_OK;
            }
        } else {
            // design 12 §2.2: bare command change set = snapshot dirty set over the
            // whole reactor (owner directive: no git dependency). Deleted paths are
            // included: they drive the I4 product sweep in the executor.
            io.nop.ib.engine.SourceSnapshot snapshot = new io.nop.ib.engine.SourceSnapshot(engine);
            List<String> moduleIds = new ArrayList<>();
            for (IbModule m : model.getModules())
                moduleIds.add(m.getArtifactId());
            io.nop.ib.engine.SourceSnapshot.Result scan = snapshot.scan(model, moduleIds);
            changed = new ArrayList<>();
            changed.addAll(scan.dirtyFiles());
            changed.addAll(scan.deletedFiles());
            snapshotRef = snapshot;
        }

        PlanResult plan = engine.planner().plan(changed, engine.stalenessReason(), allowPartial);
        // plan 2588: publish the compile selection size for job progress polls
        io.nop.ib.runtime.ProgressRegistry.update(engine.getRepoRoot(), Map.of(
                "stage", "compile",
                "compileFilesTotal", plan.getCompileFiles().size(),
                "compileModulesTotal", plan.getCompileModules().size()));
        Map<String, Object> feedback = new LinkedHashMap<>();
        feedback.put("ok", true);
        if (paths != null && !paths.isEmpty() && changed.size() > paths.size())
            // design 12 §2.2: scope expansion must be visible to programmatic callers
            feedback.put("scopeExpanded", changed.size() - paths.size());

        if (plan.requiresMavenFallback()) {
            // telemetry: the whole run lost the fast path; record the reason so the
            // efficiency audit can count it as a fallback, not an ib fast path
            log.fallback(plan.getFallbackReason());
            if ("fail".equals(onFallback)) {
                feedback.put("ok", false);
                feedback.put("fallback", Map.of("required", true, "reason", plan.getFallbackReason()));
                String line = json ? JsonOut.write(feedback)
                        : "fallback required but --on-fallback=fail: " + plan.getFallbackReason();
                out.println(line);
                log.line(line);
                return Commands.EXIT_FALLBACK_REJECTED;
            }
            MavenFallback fallback = new MavenFallback(engine.getRepoRoot());
            // IB-FIX-8 (2026-12-06): bounded tail buffers instead of unbounded
            // StringBuilders — same exposure IB-FIX-2 closed in TestCommand: a chatty
            // or hung delegation pumped by the daemon pump thread grew the buffer
            // without limit and could OOM the lane thread mid-append.
            io.nop.ib.util.BoundedTailBuffer mout = new io.nop.ib.util.BoundedTailBuffer(512 * 1024);
            io.nop.ib.util.BoundedTailBuffer merr = new io.nop.ib.util.BoundedTailBuffer(256 * 1024);
            // 2026-11-22: an unchanged-source fallback (e.g. model-stale) with only
            // non-source paths in scope has no owning module — the old
            // owningModuleOf(changed.get(0)) crashed with exit 3; delegate a plain
            // repo-root compile instead (mvn's own scope decision)
            List<String> delegateModules = plan.getCompileModules();
            if (delegateModules.isEmpty()) {
                delegateModules = changed.stream()
                        .filter(p -> p.endsWith(".java"))
                        .map(p -> {
                            IbModule m = model.moduleForPath(p);
                            return m == null ? null : m.getArtifactId();
                        })
                        .filter(java.util.Objects::nonNull)
                        .distinct()
                        .toList();
            }
            int code;
            if (delegateModules.isEmpty()) {
                code = fallback.delegate("compile -q", mout, merr);
            } else {
                code = fallback.compileModules(delegateModules, mout, merr);
            }
            Map<String, Object> fb = new java.util.LinkedHashMap<>();
            fb.put("required", true);
            fb.put("reason", plan.getFallbackReason() + tailStaleHint(plan.getFallbackReason()));
            fb.put("delegated", true);
            fb.put("exit", code);
            // 2026-11-22 live audit: in --json mode the Maven delegation output
            // was discarded entirely — an AI seeing exit 1 with no output could
            // not self-correct (its compile error only surfaced via the mvn
            // passthrough). Always carry a tail; stderr gets priority.
            fb.put("mvnOutputTail", outputTail(!merr.toString().isEmpty() ? merr.toString() : mout.toString()));
            feedback.put("fallback", fb);
            feedback.put("ok", code == 0);
            feedback.put("timings", Map.of("totalMs", 0));
            String line = json ? JsonOut.write(feedback)
                    : "delegated to Maven: exit " + code + "\n" + mout;
            out.println(line);
            log.line(line);
            if (!merr.toString().isEmpty())
                log.line("[mvn stderr] " + merr);
            if (code == 0)
                afterDelegationSuccess(engine, model, delegateModules, snapshotRef);
            if (code == MavenFallback.EXIT_LOCK_TIMEOUT)
                return Commands.EXIT_LOCK_TIMEOUT;
            return code == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED;
        }

        // 2026-11-22 defect pair: even with zero source changes the executor's
        // product-integrity sweep runs (missing/stale target/classes are rebuilt,
        // mvn parity) — "nothing changed" alone never ends the command anymore.
        // resources-sync (coblab 2026-11-23 defect): resource changes on the fast
        // path used to reach target/classes never — the planner classified them
        // and widened tests, but no copy ever happened, so consumers kept reading
        // the OLD resource (fake red / fake green). Maven fallback paths keep
        // full mvn parity (mvn copies resources itself).
        io.nop.ib.compile.ResourceSync resources = null;
        if (!plan.requiresMavenFallback()) {
            resources = new io.nop.ib.compile.ResourceSync(model);
            if (!changed.isEmpty())
                resources.sync(changed);
            // wi30 2026-11-29 defect: resources never in the changed set since ib
            // adoption were never staged (target/classes missing e.g.
            // /rules/rpg-lint-rules.yaml -> forked tests fake red). Existence-parity
            // pass closes the first-run gap; deletions stay owned by sync(changed).
            resources.syncMissing();
            if (!resources.getCopied().isEmpty() || !resources.getDeleted().isEmpty())
                feedback.put("resources", resources.toMap());
        }
        if (plan.getCompileFiles().isEmpty() && plan.getDownstreamCandidates().isEmpty()
                && plan.getCompileModules().isEmpty()) {
            IncrementalCompileExecutor executor = new IncrementalCompileExecutor(
                    model, engine.getUnitStore(), !"fail".equals(onFallback),
                    moduleId -> engine.tasksFor(moduleId).stream()
                            .anyMatch(t -> "before-compile".equals(t.trigger)));
            IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(plan);
            engine.refreshIndexesIfModelChanged();
            if (outcome.isSuccess() && !outcome.getRebuildFailed().isEmpty())
                outcome.failModule(outcome.getRebuildFailed().get(0));
            Map<String, Object> fb = new LinkedHashMap<>();
            fb.put("required", outcome.getFallbackReason() != null);
            fb.put("reason", outcome.getFallbackReason());
            if (outcome.getFallbackReason() != null)
                fb.put("delegated", !outcome.isFallbackRejected());
            feedback.put("fallback", fb);
            feedback.put("ok", outcome.isSuccess());
            feedback.put("compile", outcome.toMap());
            putBoundedDiagnostics(feedback, executor.getDiagnostics(), log);
            if (!outcome.isSuccess()) {
                String red = json ? JsonOut.write(feedback)
                        : humanCompileLine(outcome);
                out.println(red);
                log.line(red);
                emitDiagnostics(executor, json, err, log);
                return outcome.isFallbackRejected() ? Commands.EXIT_FALLBACK_REJECTED : Commands.EXIT_FAILED;
            }
            if (outcome.getCompiledModules().isEmpty() && outcome.getMavenRebuilt().isEmpty()) {
                warnWhenPlannedToNothing(engine, changed, feedback, json, out, err, log);
                boolean missing = feedback.containsKey("warning");
                if (missing)
                    feedback.put("ok", false);
                String line = json ? JsonOut.write(feedback)
                        : (missing ? "compile FAILED: existing Java sources were not compiled"
                                : "nothing to compile") + resourceLine(resources)
                                + (outcome.getResourceReconcileFailed() > 0
                                        ? " | resource reconciliation failures: " + outcome.getResourceReconcileFailed()
                                        : "");
                out.println(line);
                log.line(line);
                if (snapshotRef != null)
                    snapshotRef.save();
                return missing ? Commands.EXIT_FAILED : Commands.EXIT_OK;
            }
            String green = json ? JsonOut.write(feedback)
                    : humanCompileLine(outcome) + resourceLine(resources);
            out.println(green);
            log.line(green);
            emitDiagnostics(executor, json, err, log);
            // rebuild-sweep failures were converted into a failed module right
            // after compile(), so outcome.isSuccess() already carries them.
            if (snapshotRef != null)
                snapshotRef.save();
            return Commands.EXIT_OK;
        }
        // the executor silently no-ops (compiled: []) when no planned module has
        // compile files — an existing java path that planned to nothing is the
        // fake-green shape, surface it before the quiet outcome line
        if (plan.getCompileFiles().isEmpty())
            warnWhenPlannedToNothing(engine, changed, feedback, json, out, err, log);

        // wave 12 (design 08): declared codegen tasks run in the fast path —
        // before-compile before javac, after-compile after; any failure delegates
        // the whole build to Maven with the task failure as the explicit reason.
        io.nop.ib.tasks.TaskRunner taskRunner =
                new io.nop.ib.tasks.TaskRunner(model, engine.getRepoRoot());
        List<String> generatedOutputs = new ArrayList<>();
        int taskExit = runTriggerTasks(engine, model, plan.getCompileModules(), snapshotRef,
                "before-compile", taskRunner, generatedOutputs, feedback, onFallback, json, out, err);
        if (taskExit == TASK_FALLBACK_SUCCEEDED)
            return Commands.EXIT_OK;
        if (taskExit != Commands.EXIT_OK)
            return taskExit;
        // plan 35: codegen tasks wrote generated sources into OTHER modules —
        // feed them back as compile files and extend the compile scope with the
        // downstream closure, so the fast path recompiles dao/api/service without
        // a whole-build Maven fallback.
        if (!generatedOutputs.isEmpty()) {
            java.util.List<String> seeds = new ArrayList<>();
            for (String repoRel : generatedOutputs) {
                io.nop.ib.model.IbModule owner = model.moduleForPath(repoRel);
                if (owner == null)
                    continue;
                seeds.add(owner.getArtifactId());
                plan.getCompileFiles().computeIfAbsent(owner.getArtifactId(),
                        k -> new ArrayList<>()).add(repoRel);
            }
            if (!seeds.isEmpty()) {
                io.nop.ib.scope.ModuleGraph closureGraph = new io.nop.ib.scope.ModuleGraph(model);
                for (String m : closureGraph.reverseClosure(seeds)) {
                    if (!plan.getCompileModules().contains(m)) {
                        plan.getCompileModules().add(m);
                    }
                }
            }
        }

        IncrementalCompileExecutor executor = new IncrementalCompileExecutor(
                model, engine.getUnitStore(), !"fail".equals(onFallback),
                moduleId -> engine.tasksFor(moduleId).stream()
                        .anyMatch(t -> "before-compile".equals(t.trigger)));
        IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(plan);
        // plan 2583 (audit B3 fix): the executor persisted refreshed unit indexes
        // for every compiled module — drop the engine's in-process index cache so
        // the SAME invocation's later stages (test selection, --cache fingerprints)
        // and any follow-up request read the fresh indexes, never the pre-compile
        // snapshot (new test classes were invisible to the selection set).
        engine.refreshIndexesIfModelChanged();
        Map<String, Object> fallbackInfo = new LinkedHashMap<>();
        fallbackInfo.put("required", outcome.getFallbackReason() != null);
        fallbackInfo.put("reason", outcome.getFallbackReason());
        if (outcome.getFallbackReason() != null) {
            fallbackInfo.put("delegated", !outcome.isFallbackRejected());
            // telemetry: the executor itself needed Maven (L2/L3/codegen rebuilds)
            // — a per-stage delegation even when the plan did not require it
            if (!outcome.isFallbackRejected())
                log.fallback(outcome.getFallbackReason());
        }
        feedback.put("fallback", fallbackInfo);
        feedback.put("ok", outcome.isSuccess());
        feedback.put("compile", outcome.toMap());
        putBoundedDiagnostics(feedback, executor.getDiagnostics(), log);
        // a green compile with zero compiled modules (every planned source vanished
        // between plan and executor) is indistinguishable from fake green — surface it
        if (outcome.isSuccess() && outcome.getCompiledModules().isEmpty() && outcome.getMavenRebuilt().isEmpty())
            warnWhenPlannedToNothing(engine, changed, feedback, json, out, err, log);
        boolean missing = outcome.getCompiledModules().isEmpty() && outcome.getMavenRebuilt().isEmpty()
                && feedback.containsKey("warning");
        if (missing)
            feedback.put("ok", false);
        String human = json ? JsonOut.write(feedback)
                : (missing ? "compile FAILED: existing Java sources were not compiled"
                        : humanCompileLine(outcome)) + resourceLine(resources);
        if (!outcome.isSuccess() || missing) {
            // after-compile tasks are pointless on a red compile; report and fail.
            // diagnostics must be emitted on the failure path too — the success-path
            // block below is behind this early return, and a red compile without its
            // javac diagnostics reads as a silent exit 1 (coblab-rpg 2026-11-22 defect).
            feedback.put("tasks", taskRunner.getRecord());
            out.println(human);
            log.line(human);
            emitDiagnostics(executor, json, err, log);
            return outcome.isFallbackRejected() ? Commands.EXIT_FALLBACK_REJECTED : Commands.EXIT_FAILED;
        }
        taskExit = runTriggerTasks(engine, model, plan.getCompileModules(), snapshotRef,
                "after-compile", taskRunner, new ArrayList<>(), feedback, onFallback, json, out, err);
        if (taskExit == TASK_FALLBACK_SUCCEEDED)
            return Commands.EXIT_OK;
        if (taskExit != Commands.EXIT_OK)
            return taskExit;
        feedback.put("tasks", taskRunner.getRecord());
        out.println(human);
        if (!json && !outcome.getMavenRebuilt().isEmpty())
            out.println("maven-rebuilt (generated-source/processor modules): "
                    + outcome.getMavenRebuilt());
        if (!json && !outcome.getDeletedFiles().isEmpty())
            out.println("deleted stale products: " + outcome.getDeletedFiles().size());
        // javac diagnostics + the run summary go to the run log in BOTH modes:
        // a compile failure must be fully readable after the process is gone
        log.line(human);
        emitDiagnostics(executor, json, err, log);
        // design 12 §2.4: persist dirty-state only after a successful compile —
        // dirty state must survive to the next successful compile
        if (snapshotRef != null && outcome.isSuccess())
            snapshotRef.save();
        return outcome.isSuccess() ? Commands.EXIT_OK : Commands.EXIT_FAILED;
    }

    /**
     * Human-mode summary line. A RED compile must never print the green-shaped
     * {@code compiled: []} (an AI reading only the summary line cannot tell a
     * failure from a no-op); the failing module is named explicitly and the
     * javac diagnostics follow in the {@code --- module ---} block.
     */
    static String humanCompileLine(IncrementalCompileExecutor.CompileOutcome outcome) {
        String scope = outcome.getConservativeReasons().isEmpty() ? ""
                : " | conservative: " + String.join("; ", outcome.getConservativeReasons());
        if (outcome.getFallbackReason() != null)
            scope += " | Maven fallback: " + outcome.getFallbackReason()
                    + (outcome.isFallbackRejected() ? " (rejected)" : " (delegated)");
        if (outcome.getResourceReconcileFailed() > 0)
            scope += " | resource reconciliation failures: " + outcome.getResourceReconcileFailed();
        if (outcome.isSuccess())
            return "compiled: " + outcome.getCompiledModules() + scope;
        String failed = outcome.getFailedModule().orElse("unknown");
        return "compile FAILED (failing module: " + failed
                + ") — javac diagnostics follow; exit will be 1" + scope;
    }

    /** human-mode suffix reporting the resource sync performed on this run. */
    private static String resourceLine(io.nop.ib.compile.ResourceSync resources) {
        if (resources == null || (resources.getCopied().isEmpty() && resources.getDeleted().isEmpty()))
            return "";
        return " | resources synced: copied=" + resources.getCopied().size()
                + " deleted=" + resources.getDeleted().size();
    }

    /**
     * Populates {@code feedback.diagnostics} with at most
     * {@link #MAX_INLINE_DIAGNOSTICS_PER_MODULE} entries per module so cascading
     * javac errors never blow up inline JSON payloads; full diagnostics are always
     * persisted to {@link RunLog} and emitted to stderr.
     */
    static void putBoundedDiagnostics(Map<String, Object> feedback,
                                      Map<String, List<String>> raw, RunLog log) {
        Map<String, Object> diags = new LinkedHashMap<>();
        boolean truncated = false;
        int total = 0;
        for (Map.Entry<String, List<String>> e : raw.entrySet()) {
            List<String> list = e.getValue() == null ? List.of() : e.getValue();
            total += list.size();
            if (list.size() > MAX_INLINE_DIAGNOSTICS_PER_MODULE) {
                truncated = true;
                diags.put(e.getKey(), new ArrayList<>(list.subList(0, MAX_INLINE_DIAGNOSTICS_PER_MODULE)));
            } else {
                diags.put(e.getKey(), list);
            }
        }
        feedback.put("diagnostics", diags);
        if (truncated) {
            feedback.put("diagnosticsTruncated", true);
            feedback.put("diagnosticsTotal", total);
            if (log != null && log.getLogFile() != null)
                feedback.put("logFile", log.getLogFile().toString());
        }
    }

    /** javac diagnostics to stderr (human mode) and the run log (both modes). */
    private static void emitDiagnostics(IncrementalCompileExecutor executor, boolean json,
                                        PrintWriter err, RunLog log) {
        executor.getDiagnostics().forEach((m, d) -> {
            if (!d.isEmpty()) {
                String block = "--- " + m + " ---\n" + String.join("\n", d);
                if (!json)
                    err.println(block);
                log.line(block);
            }
        });
    }

    /**
     * Silent-empty plan diagnostic: when the given paths all exist on disk but the
     * plan produced nothing to compile (no compile files / modules / downstream),
     * the most likely cause is missing or stale model/module facts (e.g. the
     * daemon cached a model that predates the module). A caller that cannot
     * account for these files must fail rather than report a green empty plan.
     */
    private static void warnWhenPlannedToNothing(IbEngine engine, List<String> changed,
                                                 Map<String, Object> feedback, boolean json,
                                                 PrintWriter out, PrintWriter err, RunLog log) {
        List<String> existingJava = changed.stream()
                .filter(p -> isCompilationSource(engine.model(), p))
                .filter(p -> Files.isRegularFile(engine.getRepoRoot().resolve(p)))
                .toList();
        if (existingJava.isEmpty())
            return;
        String warn = "paths exist but nothing to compile — model/module facts missing? "
                + existingJava;
        feedback.put("warning", warn);
        String line = json ? JsonOut.write(Map.of("warning", warn)) : "[nop-ib] warning: " + warn;
        out.println(line);
        log.line(line);
    }

    /**
     * plan 2583: explicit owner resolution for the Maven delegation of an
     * out-of-scope changed path — {@code moduleForPath} returning null used to
     * surface as a bare NPE; fail loudly with a named-path message instead.
     */
    static String owningModuleOf(IbEngine engine, IbModel model, String repoRelPath) {
        IbModule module = model.moduleForPath(repoRelPath);
        if (module == null)
            throw new io.nop.ib.NopIbException(
                    "cannot map changed path to a reactor module: " + repoRelPath
                            + " (repo root " + engine.getRepoRoot() + ")");
        return module.getArtifactId();
    }

    /**
     * Runs the declared tasks of {@code trigger} for the modules in scope
     * (design 08 §三). First failure delegates the whole build to Maven with the
     * task failure as the explicit reason (IB-T6) — the record
     * (executed/skipped/failed entries) stays visible in the feedback JSON
     * either way.
     */
    private static int runTriggerTasks(IbEngine engine, IbModel model, List<String> moduleIds,
                                       io.nop.ib.engine.SourceSnapshot snapshotRef,
                                       String trigger, io.nop.ib.tasks.TaskRunner runner,
                                       List<String> collectedOutputs,
                                       Map<String, Object> feedback, String onFallback, boolean json,
                                       PrintWriter out, PrintWriter err) {
        boolean any = false;
        java.nio.file.Path repoRoot = java.nio.file.Path.of(model.getRepoRoot())
                .toAbsolutePath().normalize();
        for (String moduleId : moduleIds) {
            IbModule ownerModule = model.module(moduleId);
            java.nio.file.Path ownerDir = repoRoot
                    .resolve(ownerModule == null || ownerModule.getBasedir() == null ? ""
                            : ownerModule.getBasedir())
                    .toAbsolutePath().normalize();
            for (io.nop.ib.tasks.TaskConfig task : engine.tasksFor(moduleId)) {
                if (!trigger.equals(task.trigger))
                    continue;
                any = true;
                IbModule module = model.module(moduleId);
                io.nop.ib.tasks.TaskRunner.TaskRunOutcome outcome = runner.runWithOutputs(module, task);
                io.nop.ib.tasks.TaskRunner.TaskResult result = outcome.result();
                if (outcome.ok() && outcome.outputFiles() != null) {
                    // outputs may live OUTSIDE the owner module ("../" globs) —
                    // normalize to repo-relative before module mapping (plan 35)
                    for (String rel : outcome.outputFiles()) {
                        java.nio.file.Path abs = ownerDir.resolve(rel).toAbsolutePath().normalize();
                        collectedOutputs.add(repoRoot.relativize(abs).toString().replace('\\', '/'));
                    }
                }
                if (!result.ok()) {
                    err.println("task failed: " + result.reason()
                            + (result.stderrTail() != null ? "\n" + result.stderrTail() : ""));
                    if ("fail".equals(onFallback)) {
                        Map<String, Object> fallback = new LinkedHashMap<>();
                        fallback.put("required", true);
                        fallback.put("reason", result.reason());
                        fallback.put("delegated", false);
                        feedback.put("ok", false);
                        feedback.put("fallback", fallback);
                        feedback.put("tasks", runner.getRecord());
                        out.println(json ? JsonOut.write(feedback)
                                : "fallback required but --on-fallback=fail: " + result.reason());
                        return Commands.EXIT_FALLBACK_REJECTED;
                    }
                    feedback.put("tasks", runner.getRecord());
                    logTaskFallback(feedback, result.reason());
                    int code = delegateToMaven(engine, model, moduleIds, snapshotRef,
                            feedback, json, out, err, result.reason());
                    return code == Commands.EXIT_OK ? TASK_FALLBACK_SUCCEEDED : code;
                }
            }
        }
        if (any || !runner.getRecord().isEmpty())
            feedback.put("tasks", runner.getRecord());
        return Commands.EXIT_OK;
    }

    private static void logTaskFallback(Map<String, Object> feedback, String reason) {
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("required", true);
        fallback.put("reason", reason + tailStaleHint(reason));
        fallback.put("delegated", true);
        feedback.put("fallback", fallback);
    }

    /** self-correction hint appended to model-stale fallback reasons (live audit:
     * agents kept hitting "pom changed" without knowing the escape hatch). */
    static String tailStaleHint(String reason) {
        return reason != null && reason.startsWith("model-stale")
                ? " — fix: run 'nop-ib model refresh' (large projects take minutes)"
                : "";
    }

    static void refreshDelegatedIndexes(IbEngine engine, IbModel model, List<String> delegateModules) {
        io.nop.ib.index.UnitIndexer indexer = new io.nop.ib.index.UnitIndexer();
        for (String modId : delegateModules) {
            IbModule mod = model.module(modId);
            if (mod == null || mod.getOutputDir() == null || mod.getBasedir() == null)
                continue;
            List<Path> outputs = new ArrayList<>();
            Path mainOut = model.resolve(mod.getOutputDir()).toPath();
            if (Files.isDirectory(mainOut))
                outputs.add(mainOut);
            if (mod.getTestOutputDir() != null) {
                Path testOut = model.resolve(mod.getTestOutputDir()).toPath();
                if (Files.isDirectory(testOut))
                    outputs.add(testOut);
            }
            if (!outputs.isEmpty()) {
                try {
                    engine.getUnitStore().save(indexer.scan(modId, outputs,
                            model.resolve(mod.getBasedir()).toPath()));
                } catch (Exception ignored) {
                    engine.getUnitStore().delete(modId);
                }
            }
        }
        engine.refreshIndexesIfModelChanged();
    }

    /** last lines of Maven delegation output for JSON feedback (≤4000 chars). */
    static String outputTail(String text) {
        if (text == null)
            return "";
        String t = text.trim();
        if (t.isEmpty())
            return "(maven produced no output)";
        return t.length() > 4000 ? t.substring(t.length() - 4000) : t;
    }

    /**
     * design 12 §2.4: post-success bookkeeping shared by BOTH Maven delegation
     * paths (plan-level fallback and codegen task-failure delegation). A
     * successful delegation made every dirty file in scope clean and rewrote
     * target/classes: persist the scan-refreshed snapshot, satisfy the pending
     * compile-impact intent (leaving the file made every later test run fail
     * "pending compile recovery remains incomplete"), and refresh the delegated
     * modules' unit indexes so test selection never consumes stale bytecode
     * facts.
     */
    static void afterDelegationSuccess(IbEngine engine, IbModel model,
                                       List<String> delegateModules,
                                       io.nop.ib.engine.SourceSnapshot snapshotRef) {
        if (snapshotRef != null)
            snapshotRef.save();
        io.nop.ib.compile.IncrementalCompileExecutor
                .clearPendingCompileImpact(engine.getRepoRoot());
        if (!delegateModules.isEmpty())
            refreshDelegatedIndexes(engine, model, delegateModules);
    }

    /** shared Maven delegation used by the task-failure path (mirrors the plan fallback block) */
    private static int delegateToMaven(IbEngine engine, IbModel model, List<String> moduleIds,
                                       io.nop.ib.engine.SourceSnapshot snapshotRef,
                                       Map<String, Object> feedback, boolean json, PrintWriter out,
                                       PrintWriter err, String reason) {
        MavenFallback fallback = new MavenFallback(engine.getRepoRoot());
        // IB-FIX-8 (2026-12-06): bounded tail buffers (see the plan-fallback block)
        io.nop.ib.util.BoundedTailBuffer mout = new io.nop.ib.util.BoundedTailBuffer(512 * 1024);
        io.nop.ib.util.BoundedTailBuffer merr = new io.nop.ib.util.BoundedTailBuffer(256 * 1024);
        int code = fallback.compileModules(moduleIds, mout, merr);
        logTaskFallback(feedback, reason);
        feedback.put("ok", code == 0);
        feedback.put("timings", Map.of("totalMs", 0));
        String line = json ? JsonOut.write(feedback)
                : "delegated to Maven after task failure: " + reason + "\n" + mout;
        out.println(line);
        if (code == 0)
            afterDelegationSuccess(engine, model, moduleIds, snapshotRef);
        return code == MavenFallback.EXIT_LOCK_TIMEOUT ? Commands.EXIT_LOCK_TIMEOUT
                : code == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED;
    }
}
