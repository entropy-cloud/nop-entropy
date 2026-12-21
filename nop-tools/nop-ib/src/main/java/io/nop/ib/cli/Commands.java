package io.nop.ib.cli;

import io.nop.ib.NopIbException;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.index.UnitIndexer;
import io.nop.ib.json.JsonOut;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.model.ModelRefresher;
import io.nop.ib.model.ModelStore;
import io.nop.ib.scope.PlanResult;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Wave 1 read-only command surface (design 05 §九): model refresh/show, status,
 * plan, explain, cache size. `model refresh` writes .nop-ib state only — never
 * build products — read-only by nature.
 */
public final class Commands {
    private Commands() {
    }

    public static final int EXIT_OK = io.nop.ib.runtime.IbRuntimeConstants.EXIT_OK;
    public static final int EXIT_FAILED = io.nop.ib.runtime.IbRuntimeConstants.EXIT_FAILED;
    public static final int EXIT_FALLBACK_REJECTED = io.nop.ib.runtime.IbRuntimeConstants.EXIT_FALLBACK_REJECTED;
    public static final int EXIT_USAGE = io.nop.ib.runtime.IbRuntimeConstants.EXIT_USAGE;
    public static final int EXIT_PARTIAL = io.nop.ib.runtime.IbRuntimeConstants.EXIT_PARTIAL;
    public static final int EXIT_MAVEN_TIMEOUT = io.nop.ib.runtime.IbRuntimeConstants.EXIT_MAVEN_TIMEOUT;
    /** @deprecated Use {@link #EXIT_MAVEN_TIMEOUT}. */
    @Deprecated
    public static final int EXIT_LOCK_TIMEOUT = EXIT_MAVEN_TIMEOUT;

    public static int model(IbEngine engine, List<String> args, PrintStream out,
                            PrintStream err, boolean json) {
        String sub = args.isEmpty() ? "show" : args.get(0);
        switch (sub) {
            case "index": {
                IbModel model = engine.model();
                int indexed = refreshUnitIndexes(engine, model);
                // IB-FIX-10 (2026-12-06): a fresh index invalidates any pending
                // compile-impact intent — a stale marker (crashed prior run) must
                // not keep forcing conservative full-rebuild propagation with no
                // escape; `model index` is the documented reset.
                io.nop.ib.compile.IncrementalCompileExecutor.clearPendingCompileImpact(
                        engine.getRepoRoot());
                out.println("unit indexes rebuilt: " + indexed + " modules");
                return EXIT_OK;
            }
            case "refresh": {
                IbModel model = new ModelRefresher(engine.getRepoRoot()).refresh();
                // save BEFORE indexing: the model facts are the expensive part
                // (minutes of Maven subprocess passes) — a unit-index failure
                // must degrade to a warning (planner widens on indexMissing),
                // never discard the refresh (live audit: a transient index write
                // failure turned a 20-minute refresh into a total loss and left
                // the project permanently stale)
                engine.getModelStore().save(model);
                // serve mode: drop the cached pre-refresh model — otherwise the
                // engine keeps judging staleness against outdated pom hashes
                // (perpetual "pom changed" fallback) and planning against
                // pre-refresh module facts
                engine.reloadModel();
                try {
                    refreshUnitIndexes(engine, model);
                } catch (Exception indexError) {
                    // full stack trace required (nop/no-log-getmessage): the index
                    // failure must stay diagnosable — model is already saved, the
                    // warning only degrades the refresh to a planner-widened state
                    java.io.StringWriter sw = new java.io.StringWriter();
                    indexError.printStackTrace(new java.io.PrintWriter(sw));
                    // serve mode: System.err bypasses the job buffer — route the
                    // warning through the caller's err stream so it lands in
                    // /v1/job stderr (review F-nop-ib-part1-10)
                    err.println("[nop-ib] warning: model saved but unit indexing failed"
                            + " — run 'nop-ib model index' to retry\n" + sw);
                }
                Map<String, Object> m = refreshReport(model);
                if (json) {
                    out.println(JsonOut.write(m));
                } else {
                    out.println("model refreshed: " + model.getModules().size() + " modules, maven "
                            + model.getMavenVersion() + ", dump " + model.getDumpSha256());
                    for (Object w : (List<?>) m.get("warnings"))
                        out.println("warning: " + w);
                }
                return EXIT_OK;
            }
            case "show": {
                IbModel model = engine.model();
                if (json) {
                    out.println(JsonOut.write(model.toMap()));
                } else {
                    out.println("modules: " + model.getModules().size());
                    out.println("maven: " + model.getMavenVersion() + "  jdk: " + model.getJdkVersion());
                    out.println("localRepo: " + model.getLocalRepo());
                    String stale = engine.stalenessReason();
                    out.println("stale: " + (stale == null ? "no" : "yes (" + stale + ")"));
                }
                return EXIT_OK;
            }
            default:
                throw new NopIbException("usage error: unknown 'model' subcommand '" + sub
                        + "' (refresh|show)");
        }
    }

    /**
     * wave 11 item 8: the refresh result contract. Refresh exits 0 even when
     * some modules' {@code dependency:list} failed — those are listed in
     * {@code unresolvedModules} and paired with explicit warnings (both JSON
     * and human output); the planner routes plans touching them to Maven.
     */
    public static Map<String, Object> refreshReport(IbModel model) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", true);
        m.put("modules", model.getModules().size());
        m.put("mavenVersion", model.getMavenVersion());
        m.put("dumpSha256", model.getDumpSha256());
        List<String> unresolved = model.getUnresolvedModules();
        m.put("unresolvedModules", unresolved);
        List<String> warnings = new ArrayList<>();
        if (!unresolved.isEmpty()) {
            warnings.add("dependency resolution failed for " + unresolved.size()
                    + " module(s): " + unresolved + " — plans touching them fall back to Maven");
            for (String artifactId : unresolved)
                warnings.add("module " + artifactId
                        + " marked depsUnresolved: dependency facts unresolved at refresh");
        }
        m.put("warnings", warnings);
        return m;
    }

    /** (Re)build unit indexes for every module whose products exist. */
    public static int refreshUnitIndexes(IbEngine engine, IbModel model) {
        UnitIndexer indexer = new UnitIndexer();
        int indexed = 0;
        for (IbModule module : model.getModules()) {
            List<Path> outputs = new ArrayList<>();
            Path main = module.getOutputDir() != null
                    ? engine.getRepoRoot().resolve(module.getOutputDir()) : null;
            Path testOut = module.getTestOutputDir() != null
                    ? engine.getRepoRoot().resolve(module.getTestOutputDir()) : null;
            if (testOut != null && Files.isDirectory(testOut))
                outputs.add(testOut);
            if (main != null && Files.isDirectory(main))
                outputs.add(main);
            // modules with neither main nor test products (never built) have no index —
            // the planner reports indexMissing and widens, never prunes
            if (outputs.isEmpty())
                continue;
            engine.getUnitStore().save(indexer.scan(module.getArtifactId(), outputs,
                    engine.getRepoRoot().resolve(module.getBasedir())));
            indexed++;
        }
        return indexed;
    }

    public static int status(IbEngine engine, PrintStream out, boolean json) {
        Map<String, Object> m = new LinkedHashMap<>();
        boolean hasModel = engine.getModelStore().exists();
        m.put("ok", true);
        m.put("repoRoot", engine.getRepoRoot().toString());
        String stale = hasModel ? engine.stalenessReason() : "model missing";
        Map<String, Object> modelInfo = new LinkedHashMap<>();
        modelInfo.put("present", hasModel);
        modelInfo.put("stale", stale != null);
        modelInfo.put("staleReason", stale);
        m.put("model", modelInfo);
        // review m1: align with check/compile — the bare change set is the snapshot
        // dirty set, not git's view. Watch-only: first scan after snapshot loss
        // hashes the whole tree (accepted bootstrap cost); touch-drift stat
        // refreshes are not persisted here, so a repeated status re-hashes them.
        io.nop.ib.engine.SourceSnapshot statusSnapshot = new io.nop.ib.engine.SourceSnapshot(engine);
        java.util.List<String> statusChanged = new ArrayList<>();
        if (hasModel) {
            // 2026-11-30 defect: status used to load the model unconditionally,
            // so a repo without model.json made the plain status probe throw
            // ("model.json not found") instead of reporting present=false.
            java.util.List<String> moduleIds = new ArrayList<>();
            for (IbModule mod : engine.model().getModules())
                moduleIds.add(mod.getArtifactId());
            io.nop.ib.engine.SourceSnapshot.Result scan = statusSnapshot.scan(engine.model(), moduleIds);
            statusChanged.addAll(scan.dirtyFiles());
            statusChanged.addAll(scan.deletedFiles());
        }
        m.put("changed", statusChanged);
        if (json) {
            out.println(JsonOut.write(m));
        } else {
            out.println("repo: " + engine.getRepoRoot());
            out.println("model: " + (hasModel ? (stale == null ? "ok" : "STALE: " + stale) : "missing (run 'nop-ib model refresh')"));
            out.println("changed files: " + ((List<?>) m.get("changed")).size());
        }
        return EXIT_OK;
    }

    public static int plan(IbEngine engine, List<String> paths, boolean allowPartial,
                           PrintStream out, boolean json) {
        ModelStore store = engine.getModelStore();
        if (!store.exists()) {
            out.println(json ? JsonOut.write(Map.of("ok", false,
                    "fallback", Map.of("required", true, "reason", "model missing: run 'nop-ib model refresh'")))
                    : "model missing: run 'nop-ib model refresh'");
            return EXIT_FALLBACK_REJECTED;
        }
        List<String> changed;
        if (paths != null && !paths.isEmpty()) {
            changed = paths;
        } else {
            // review m1: plan is the dry-run of check/compile — same snapshot source
            io.nop.ib.engine.SourceSnapshot planSnapshot = new io.nop.ib.engine.SourceSnapshot(engine);
            java.util.List<String> moduleIds = new ArrayList<>();
            for (IbModule mod : engine.model().getModules())
                moduleIds.add(mod.getArtifactId());
            io.nop.ib.engine.SourceSnapshot.Result scan = planSnapshot.scan(engine.model(), moduleIds);
            changed = new ArrayList<>();
            changed.addAll(scan.dirtyFiles());
            changed.addAll(scan.deletedFiles());
        }
        PlanResult plan = engine.planner().plan(changed, engine.stalenessReason(), allowPartial);
        if (json) {
            out.println(JsonOut.write(plan.toMap()));
        } else {
            out.println("changed: " + plan.getChanged().size() + " file(s)");
            out.println("compile modules: " + plan.getCompileModules());
            out.println("downstream candidates: " + plan.getDownstreamCandidates()
                    + (plan.isAbiPredictionPrecise() ? "" : " (abi prediction: superset)"));
            out.println("full-test modules: " + plan.getFullTestModules());
            out.println("selected tests: " + plan.getSelectedTests());
            if (!plan.getWarnings().isEmpty())
                plan.getWarnings().forEach(w -> out.println("warning: " + w));
            if (plan.requiresMavenFallback())
                out.println("fallback: " + plan.getFallbackReason());
        }
        if (plan.requiresMavenFallback() && !allowPartial)
            return EXIT_FALLBACK_REJECTED;
        if (plan.isPartial())
            return EXIT_PARTIAL;
        return EXIT_OK;
    }

    public static int explain(IbEngine engine, String target, PrintStream out, boolean json) {
        IbModel model = engine.model();
        IbModule module = model.moduleForPath(target);
        if (module == null)
            module = model.module(target);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("target", target);
        if (module == null) {
            m.put("ok", false);
            m.put("error", "target is neither a file inside a reactor module nor a module artifactId");
            out.println(json ? JsonOut.write(m) : m.get("error").toString());
            return EXIT_USAGE;
        }
        m.put("ok", true);
        m.put("module", module.getArtifactId());
        m.put("basedir", module.getBasedir());
        m.put("capability", engine.planner().capabilityLevel(module));
        var index = engine.index(module.getArtifactId());
        if (index != null) {
            java.util.Set<String> classes = target.endsWith(".java")
                    ? index.classesOfSource(moduleRelative(engine, module, target))
                    : java.util.Set.of();
            m.put("declaredClasses", classes);
            List<String> dependents = new ArrayList<>();
            for (var e : index.dependents().entrySet()) {
                if (classes.contains(e.getKey()))
                    dependents.addAll(e.getValue());
            }
            m.put("moduleDependents", dependents);
        } else {
            m.put("indexMissing", true);
        }
        out.println(json ? JsonOut.write(m) : JsonOut.write(m));
        return EXIT_OK;
    }

    private static String moduleRelative(IbEngine engine, IbModule module, String target) {
        String basedir = module.getBasedir();
        if (basedir == null || basedir.isEmpty())
            return target; // repo-root module: targets are already module-relative
        String prefix = basedir + "/";
        return target.startsWith(prefix) ? target.substring(prefix.length()) : target;
    }

    public static int cache(IbEngine engine, List<String> args, PrintStream out, boolean json) {
        String sub = args.isEmpty() ? "size" : args.get(0);
        switch (sub) {
            case "size": {
                long bytes = engine.getUnitStore().cacheSizeBytes();
                if (json)
                    out.println(JsonOut.write(Map.of("ok", true, "bytes", bytes)));
                else
                    out.println("unit index cache: " + bytes + " bytes");
                return EXIT_OK;
            }
            default:
                throw new NopIbException("usage error: unknown 'cache' subcommand '" + sub
                        + "' (size|verify|prune — verify/prune land with Wave 2 对拍)");
        }
    }
}

