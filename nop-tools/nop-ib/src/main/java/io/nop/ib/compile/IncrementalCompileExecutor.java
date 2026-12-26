package io.nop.ib.compile;

import io.nop.ib.NopIbException;
import io.nop.ib.index.ClassInfo;
import io.nop.ib.index.UnitIndex;
import io.nop.ib.index.UnitIndexer;
import io.nop.ib.index.UnitIndexStore;
import io.nop.ib.javac.JavaCompilerFacade;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.scope.PlanResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Compiles the planned source sets with nop-javac file compilation against
 * materialized reactor-directory classpaths (design 05 §7.1, IB-D5/IB-D7), then
 * recomputes precise ABI diffusion: modules whose classes reference ABI-changed
 * classes get their referencing sources recompiled. Deleted sources are handled
 * from the old unit index (I4: never from the current snapshot alone).
 *
 * <p>Caller responsibilities: build lock held (product writes), model fresh,
 * plan without a Maven fallback requirement.
 */
public final class IncrementalCompileExecutor {
    private static final Logger LOG = LoggerFactory.getLogger(IncrementalCompileExecutor.class);
    private final IbModel model;
    private final UnitIndexStore unitStore;
    private final boolean allowMavenFallback;
    private final UnitIndexer indexer = new UnitIndexer();
    private final Map<String, UnitIndex> loadedIndexes = new HashMap<>();
    private final Map<String, List<String>> diagnostics = new TreeMap<>();
    /** modules whose products were (re)built during this run — cycle/重复 build guard */
    private final Set<String> builtThisRun = new HashSet<>();
    /** Reactor modules whose outputs were refreshed after a Maven -am rebuild. */
    private final Set<String> mavenRefreshedThisRun = new HashSet<>();
    private boolean propagating;
    private final Set<String> lateMavenAbiChanges = new HashSet<>();
    private boolean lateMavenAbiUnknown;
    private final Set<String> pendingModules = new HashSet<>();

    // audit IB-A-017 (plan 2602): per-run freshness/capability caches — the
    // propagation loop re-asked the same owner module's freshness (full source
    // tree walk + pom re-read + gen-root walk) once per downstream compile. The
    // executor is reused across runs, so every cache is cleared at compile()
    // entry and invalidated for a module when that module is rebuilt.
    private final Map<String, Boolean> productsFreshThisRun = new HashMap<>();
    private final Map<String, Boolean> codegenDeclaredThisRun = new HashMap<>();
    private final Map<String, List<Path>> generatedJavaFilesCache = new HashMap<>();
    /**
     * 2026-12-14 codegen gate seam: how the stale-generator regeneration is
     * delegated. Default = real Maven {@code generate-sources} for the module
     * (the generator plugin's classpath is Maven's to resolve — ib never
     * assembles generator toolchains itself).
     */
    interface MavenRunner {
        int run(List<String> args, Appendable out, Appendable err);
    }

    private MavenRunner mavenRunner;

    /** test seam: intercept regeneration delegation. */
    void setMavenRunnerForTest(MavenRunner runner) {
        this.mavenRunner = runner;
    }

    /** test seam: intercept tool-jar resolution for the in-ib antlr channel. */
    void setCodegenToolResolverForTest(CodegenRegenerator.ToolJarResolver resolver) {
        this.codegenToolResolver = resolver;
    }

    private CodegenRegenerator.ToolJarResolver codegenToolResolver =
            CodegenRegenerator.LOCAL_REPO_RESOLVER;

    /** per-run record of which regeneration channel a module used. */
    private final Map<String, String> codegenChannelThisRun = new HashMap<>();

    private void recordCodegenIntent(IbModule m, String channel) {
        codegenChannelThisRun.put(m.getArtifactId(), channel);
    }

    /** channel used for the latest regeneration of the module this run (test/receipt). */
    String codegenChannelOf(String artifactId) {
        return codegenChannelThisRun.get(artifactId);
    }
    /** artifactId → module declares a before-compile task (null = legacy: all do). */
    private final java.util.function.Predicate<String> ownsBeforeCompileTask;

    public IncrementalCompileExecutor(IbModel model, UnitIndexStore unitStore) {
        this(model, unitStore, true);
    }

    public IncrementalCompileExecutor(IbModel model, UnitIndexStore unitStore, boolean allowMavenFallback) {
        this(model, unitStore, allowMavenFallback, null);
    }

    /**
     * 2026-12-04: modules WITHOUT a before-compile task have no generator in
     * their Maven build — their {@code _gen} java is a checked-in product that
     * participates in the fast path exactly like handwritten sources. Legacy
     * constructors pass {@code null} = every module is treated as task-owning
     * (historical skip-_gen behavior preserved for existing callers/tests).
     */
    public IncrementalCompileExecutor(IbModel model, UnitIndexStore unitStore,
                                      boolean allowMavenFallback,
                                      java.util.function.Predicate<String> ownsBeforeCompileTask) {
        this.model = model;
        this.unitStore = unitStore;
        this.allowMavenFallback = allowMavenFallback;
        this.ownsBeforeCompileTask = ownsBeforeCompileTask;
        this.mavenRunner = (args, out, err) ->
                new MavenFallback(Path.of(model.getRepoRoot())).delegate(args, out, err);
    }

    /** true = legacy behavior: _gen java is never on the fast path (task owns it). */
    private boolean keepsGenOutOfFastPath(IbModule m) {
        return ownsBeforeCompileTask == null || ownsBeforeCompileTask.test(m.getArtifactId());
    }

    public Map<String, List<String>> getDiagnostics() {
        return diagnostics;
    }

    public CompileOutcome compile(PlanResult plan) {
        // The executor may be reused; prior invocations must not suppress work
        // or supply stale indexes for a new build.
        propagating = false;
        lateMavenAbiChanges.clear();
        lateMavenAbiUnknown = false;
        builtThisRun.clear();
        mavenRefreshedThisRun.clear();
        loadedIndexes.clear();
        diagnostics.clear();
        // audit IB-A-017 (plan 2602): per-run caches must not leak across runs
        productsFreshThisRun.clear();
        codegenDeclaredThisRun.clear();
        generatedJavaFilesCache.clear();
        generatedSourceRootsCache.clear();
        codegenChannelThisRun.clear();
        Set<String> recoverySeeds = readPendingModules();
        pendingModules.clear();
        pendingModules.addAll(recoverySeeds);
        Set<String> bootstrapScope = bootstrapScope(plan, recoverySeeds);
        if (bootstrapScope == null) {
            for (IbModule module : model.getModules())
                pendingModules.add(module.getArtifactId());
        } else {
            pendingModules.addAll(bootstrapScope);
        }
        // Persist intent before any product/index writes. A crash or red compile
        // must not allow the next invocation to mistake partial indexes for a
        // complete propagation.
        writePendingModules();
        CompileOutcome outcome = new CompileOutcome();
        Map<String, Set<String>> abiChangedByModule = new HashMap<>();
        // DF-11 (AR-08): capture pre-build unit indexes lazily for touched/rebuilt
        // modules only instead of eagerly loading all 343+ reactor module indexes.
        Map<String, UnitIndex> before = new HashMap<>();
        Set<String> beforeLoaded = new HashSet<>();
        java.util.function.Function<String, UnitIndex> lazyBefore = moduleId -> {
            if (beforeLoaded.add(moduleId)) {
                UnitIndex idx = loadIndex(moduleId);
                if (idx != null)
                    before.put(moduleId, idx);
            }
            return before.get(moduleId);
        };
        // Snapshot the directly planned modules before integrity rebuilds mutate disk state.
        for (String plannedId : plan.getCompileModules())
            lazyBefore.apply(plannedId);
        // Maven -am rebuilds the whole upstream closure of a planned module, so
        // those facts must be captured before the delegation rewrites their
        // indexes — otherwise a rebuilt upstream's ABI change is invisible.
        if (bootstrapScope != null)
            for (String scopedId : bootstrapScope)
                lazyBefore.apply(scopedId);

        // A scoped request needs its own modules and their upstream products,
        // not every unrelated missing module in the reactor. A bare no-scope
        // request retains the reactor-wide integrity sweep.
        buildMissingProducts(outcome, bootstrapScope);
        if (!outcome.isSuccess())
            return outcome;
        Set<String> bootstrapMavenRebuilt = new HashSet<>(outcome.getMavenRebuilt());

        // DF-11 (AR-08): scope resource reconciliation to touched modules + their
        // transitive upstream dependencies (plus any bootstrapped modules); only a
        // bare reactor-wide compile (empty plan) walks the entire reactor.
        io.nop.ib.compile.ResourceSync reconciler = new io.nop.ib.compile.ResourceSync(model);
        int reconciled = 0;
        int reconcileFailed = 0;
        String requiredResourceFailure = null;
        Set<String> requiredResourceModules = bootstrapScope == null ? null : new HashSet<>(bootstrapScope);
        if (requiredResourceModules != null) {
            requiredResourceModules.addAll(plan.getCompileModules());
            requiredResourceModules.addAll(new io.nop.ib.scope.ModuleGraph(model).reverseClosure(recoverySeeds));
            addUpstreamClosure(requiredResourceModules);
        }
        // Reconcile every module so an out-of-scope copy failure stays visible in
        // the reported counts; only the requested/required scope is allowed to
        // fail the build (module resource honesty, plan 42).
        for (IbModule m : model.getModules()) {
            if (m.getOutputDir() == null || m.isResourceFilteringUnsupported())
                continue;
            int[] rc = reconciler.reconcileModule(m);
            reconciled += rc[0];
            reconcileFailed += rc[1];
            if (rc[1] > 0 && (requiredResourceModules == null
                    || requiredResourceModules.contains(m.getArtifactId()))) {
                diagnostics.put(m.getArtifactId(), List.of("resource reconciliation failed for module "
                        + m.getArtifactId() + ": " + rc[1] + " resource(s)"));
                if (requiredResourceFailure == null)
                    requiredResourceFailure = m.getArtifactId();
            }
        }
        outcome.setResourceReconciled(reconciled);
        if (reconcileFailed > 0)
            outcome.setResourceReconcileFailed(reconcileFailed);
        if (requiredResourceFailure != null) {
            outcome.failModule(requiredResourceFailure);
            return outcome;
        }

        // The model preserves reactor order; the planner's closure is sorted by
        // artifactId and is not itself a dependency-topological ordering.
        Set<String> plannedModules = new HashSet<>(plan.getCompileModules());
        for (IbModule module : model.getModules()) {
            String moduleId = module.getArtifactId();
            if (!plannedModules.contains(moduleId) || module.getOutputDir() == null)
                continue;
            List<String> sources = plan.getCompileFiles().get(moduleId);
            if (sources == null || sources.isEmpty())
                continue;
            if (outcome.getRebuildFailed().contains(moduleId)) {
                outcome.failModule(moduleId);
                diagnostics.put(moduleId, diagnostics.getOrDefault(moduleId + " #sweep-failed",
                        List.of("required module bootstrap failed")));
                return outcome;
            }
            // Whole-module bootstrap compiles main sources only. A changed test
            // source must still be compiled into test-classes afterwards.
            if (builtThisRun.contains(moduleId))
                sources = splitBySourceRoot(sources).testSources();
            if (sources.isEmpty())
                continue;
            compileModule(module, sources, outcome, abiChangedByModule);
            if (!outcome.isSuccess())
                return outcome;
        }

        Set<String> seeds = new HashSet<>(plan.getCompileFiles().keySet());
        seeds.addAll(builtThisRun);
        seeds.addAll(mavenRefreshedThisRun);
        seeds.addAll(recoverySeeds);
        Set<String> affectedModules = new HashSet<>(plan.getCompileModules());
        affectedModules.addAll(new io.nop.ib.scope.ModuleGraph(model).reverseClosure(seeds));
        Set<String> abiChanged = new HashSet<>();
        // The bytecode index does not fingerprint module directives. A changed
        // descriptor can affect compilation even when its class ABI is unchanged.
        boolean conservative = !recoverySeeds.isEmpty() || plan.getCompileFiles().values().stream().flatMap(List::stream)
                .map(path -> path.replace('\\', '/'))
                .anyMatch(path -> path.equals("module-info.java") || path.endsWith("/module-info.java"));
        for (String id : seeds) {
            UnitIndex old = lazyBefore.apply(id);
            UnitIndex current = loadIndex(id);
            if (old == null || current == null) {
                conservative = true;
                continue;
            }
            Set<String> names = new HashSet<>(old.getClasses().keySet());
            names.addAll(current.getClasses().keySet());
            for (String name : names) {
                ClassInfo previous = old.classInfo(name);
                ClassInfo next = current.classInfo(name);
                Map<String, String> prevConsts = previous == null ? Map.of() : previous.getInlineConstants();
                Map<String, String> nextConsts = next == null ? Map.of() : next.getInlineConstants();
                boolean constsChanged = !prevConsts.equals(nextConsts);
                if (previous == null || next == null
                        || !java.util.Objects.equals(previous.getAbiDigest(), next.getAbiDigest())
                        || constsChanged) {
                    abiChanged.add(name);
                    if (constsChanged)
                        conservative = true;
                }
            }
        }
        if (abiChanged.isEmpty() && !conservative) {
            clearPendingModules();
            return outcome;
        }

        // The reverse class closure is computed on both the old and new graph.
        // Propagate through a referenced class even when its own digest stays
        // unchanged: an inherited API change can affect an indirect subclass.
        Set<String> affectedClasses = new HashSet<>(abiChanged);
        boolean grew;
        do {
            grew = false;
            for (String id : affectedModules) {
                UnitIndex old = lazyBefore.apply(id);
                UnitIndex current = loadIndex(id);
                if (old == null || current == null) {
                    IbModule module = model.module(id);
                    if (module != null && module.getSourceDir() != null
                            && Files.isDirectory(model.resolve(module.getSourceDir()).toPath()))
                        conservative = true;
                }
                for (UnitIndex index : new UnitIndex[]{old, current}) {
                    if (index == null)
                        continue;
                    for (ClassInfo info : index.getClasses().values()) {
                        if (!java.util.Collections.disjoint(info.getRefs(), affectedClasses)
                                && affectedClasses.add(info.getClassName()))
                            grew = true;
                    }
                }
            }
        } while (grew);

        if (conservative)
            outcome.addConservativeReason("pending recovery, module descriptor, missing index or inlined constant: "
                    + "rebuild affected sources");
        Set<String> propagatedModules = new HashSet<>();
        propagating = true;
        lateMavenAbiChanges.clear();
        lateMavenAbiUnknown = false;
        // audit IB-A-019 (plan 2602): hoist planner+graph out of the loop — they
        // are immutable views over the model; building both per affected module
        // was O(V) allocations plus repeated disk walks (now cached in-planner)
        io.nop.ib.scope.ScopePlanner capabilityPlanner = null;
        for (IbModule module : model.getModules()) {
            String id = module.getArtifactId();
            if (!affectedModules.contains(id) || module.getOutputDir() == null)
                continue;
            Set<String> sources = new LinkedHashSet<>();
            if (conservative) {
                sources.addAll(allSources(module));
            } else {
                for (UnitIndex index : new UnitIndex[]{lazyBefore.apply(id), loadIndex(id)}) {
                    if (index == null)
                        continue;
                    for (ClassInfo info : index.getClasses().values()) {
                        if (!java.util.Collections.disjoint(info.getRefs(), affectedClasses)) {
                            if (info.getSourceFile() == null) {
                                outcome.failModule(id);
                                diagnostics.put(id, List.of("cannot resolve affected class to source: "
                                        + info.getClassName()));
                                return outcome;
                            }
                            String basedir = module.getBasedir();
                            sources.add(basedir == null || basedir.isEmpty() ? info.getSourceFile()
                                    : basedir + "/" + info.getSourceFile());
                        }
                    }
                }
            }
            if (sources.isEmpty())
                continue;
            // A Maven rebuild in pass 1 already compiled this module's complete
            // main and test source sets. It remains reusable only if no upstream
            // module has been recompiled since that rebuild; bootstrap builds
            // happen before changed sources and are never assumed fresh here.
            if (outcome.getMavenRebuilt().contains(id) && !bootstrapMavenRebuilt.contains(id)
                    && !hasRecompiledDependency(module, propagatedModules))
                continue;
            if (capabilityPlanner == null)
                capabilityPlanner = new io.nop.ib.scope.ScopePlanner(model,
                        new io.nop.ib.scope.ModuleGraph(model), this::loadIndex);
            if (!fastPathEligible(module)
                    || "L3".equals(capabilityPlanner.capabilityLevel(module))) {
                // plan 2602 (plan-2602-fix-cold-abi-l3): an ABI change in an upstream
                // (e.g. nop-commons glob fix) can affect an L3/L2 downstream (nop-jpath
                // precedent) during propagation. The old hard fail dead-ended the
                // whole build — buildWholeModule already routes ineligible modules
                // straight to Maven, so delegate instead of failing.
                if (!buildWholeModule(module, outcome, true))
                    return outcome;
                propagatedModules.add(id);
                continue;
            }
            // An integrity rebuild before the upstream change does not make this
            // recompilation redundant: its dependency state has since changed.
            compileModule(module, new ArrayList<>(sources), outcome, abiChangedByModule);
            if (!outcome.isSuccess())
                return outcome; // fail-loud: 2600 ABI-trust pins require this
            if (lateMavenAbiUnknown || !lateMavenAbiChanges.isEmpty()) {
                outcome.failModule(id);
                diagnostics.put(id, List.of("Maven -am changed upstream ABI during propagation; "
                        + "the previously computed impact closure is no longer trustworthy: "
                        + (lateMavenAbiUnknown ? "missing prior index" : lateMavenAbiChanges)));
                return outcome;
            }
            propagatedModules.add(id);
        }
        clearPendingModules();
        return outcome;
    }

    private boolean hasRecompiledDependency(IbModule module, Set<String> recompiled) {
        if (recompiled.isEmpty())
            return false;
        java.util.ArrayDeque<IbModule> queue = new java.util.ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        queue.add(module);
        visited.add(module.getArtifactId());
        while (!queue.isEmpty()) {
            IbModule current = queue.removeFirst();
            for (IbModule.DepEdge edge : current.getDependencies()) {
                for (IbModule dependency : model.getModules()) {
                    if (!dependency.getGa().equals(edge.getGa()) || !visited.add(dependency.getArtifactId()))
                        continue;
                    if (recompiled.contains(dependency.getArtifactId()))
                        return true;
                    queue.addLast(dependency);
                }
            }
        }
        return false;
    }

    /** audit IB-A-043: source dir fact → index sourceFile prefix, made
     *  module-relative against the module basedir (facts are repo-relative;
     *  sourceFile keys are basedir-relative, matching moduleRelativeSource). */
    static String sourcePrefixOf(String sourceDir, String basedir, String fallback) {
        if (sourceDir == null || sourceDir.isBlank())
            return fallback;
        String p = sourceDir.replace('\\', '/');
        if (basedir != null && !basedir.isBlank()) {
            String b = basedir.replace('\\', '/');
            if (!b.endsWith("/"))
                b = b + "/";
            if (p.startsWith(b))
                p = p.substring(b.length());
        }
        return p.endsWith("/") ? p : p + "/";
    }

    private String moduleRelPath(Path basedir, String repoRelPath) {
        try {
            return basedir.relativize(Path.of(model.getRepoRoot()).resolve(repoRelPath)).toString().replace('\\', '/');
        } catch (IllegalArgumentException e) {
            return repoRelPath;
        }
    }

    /**
     * 主/测试源根分区（plan 2575 follow-up）。repo 相对路径以 {@code /src/test/} 判定测试源；
     * 其余（含 {@code /src/main/} 与非标准布局）视为主源。供 compileModule 分两路编译——
     * 各路以自己的输出目录与 classpath 编译，杜绝主源写入 test-classes 的影子类。
     */
    /**
     * True when {@code source} lives under a Maven resource root
     * {@code src/<set>/resources} (e.g. {@code src/test/resources}). A {@code .java}
     * fixture there is not a compilable source; it must never enter javac, or two
     * same-named stubs in sibling resource dirs collide. Detected by segment
     * layout, so a package literally named {@code resources} under a source root
     * ({@code src/main/java/.../resources/}) is NOT excluded.
     */
    static boolean isUnderSourceRootResources(String source) {
        if (source == null)
            return false;
        String[] seg = source.replace('\\', '/').split("/");
        for (int i = 0; i + 2 < seg.length; i++) {
            if (seg[i].equals("src") && seg[i + 2].equals("resources"))
                return true;
        }
        return false;
    }

    static SourceSplit splitBySourceRoot(List<String> repoRelSources) {
        List<String> main = new ArrayList<>();
        List<String> test = new ArrayList<>();
        for (String source : repoRelSources) {
            // "/src/test/" covers nested modules; "src/test/" covers the repo-root
            // module (empty basedir, no leading slash — misrouting its test sources
            // to the main pass compiled them with the main classpath (no junit)
            // into target/classes: shadow classes + spurious errors)
            if (source != null && (source.contains("/src/test/") || source.startsWith("src/test/")))
                test.add(source);
            else
                main.add(source);
        }
        return new SourceSplit(List.copyOf(main), List.copyOf(test));
    }

    /** 主/测试源分区结果（不可变；调用方按 main → test 顺序消费）。 */
    record SourceSplit(List<String> mainSources, List<String> testSources) {
        boolean hasBoth() {
            return !mainSources.isEmpty() && !testSources.isEmpty();
        }

        boolean hasTest() {
            return !testSources.isEmpty();
        }
    }

    private void compileModule(IbModule module, List<String> moduleRelSources,
                               CompileOutcome outcome, Map<String, Set<String>> abiChangedByModule) {
        if (!io.nop.ib.scope.ScopePlanner.hasStandardSourceRoots(module)) {
            outcome.failModule(module.getArtifactId());
            diagnostics.put(module.getArtifactId(), List.of("custom source roots require Maven fallback"));
            return;
        }
        // 主/测试源分离（plan 2575 follow-up，影子类缺陷修复）：混合集合曾以
        // anyMatch("/src/test/") 整集合选择 testCompile=true——同一变更同时改主源+测试源时
        // （最常见形态），主源被以 -d target/test-classes 编译出影子类；下游 ABI 扩散同样
        // 会产出混合集合（模块索引含 main+test 源）。测试 fork 的 classpath 以 test-classes
        // 优先，影子类遮蔽 target/classes 的正确字节码（实测造成"改了不生效"与探针假绿）。
        SourceSplit split = splitBySourceRoot(moduleRelSources);
        if (split.hasBoth()) {
            // 先主后测试：测试编译的 classpath（testClasspath 含主输出目录）依赖主产物新鲜
            int previousMavenRebuilds = outcome.getMavenRebuilt().size();
            compileModule(module, split.mainSources(), outcome, abiChangedByModule);
            if (!outcome.isSuccess())
                return;
            // Maven fallback already runs both compile and test-compile.
            if (outcome.getMavenRebuilt().subList(previousMavenRebuilds,
                    outcome.getMavenRebuilt().size()).contains(module.getArtifactId()))
                return;
            compileModule(module, split.testSources(), outcome, abiChangedByModule);
            return;
        }
        boolean testCompile = split.hasTest();
        Path basedir = model.resolve(module.getBasedir()).toPath();
        List<File> files = new ArrayList<>();
        Set<String> deletedSources = new HashSet<>();
        for (String source : moduleRelSources) {
            // plan output is repo-relative; module index facts are module-relative
            Path abs = model.getRepoRoot() != null
                    ? Path.of(model.getRepoRoot()).resolve(source)
                    : basedir.resolve(source);
            // Resource-root .java fixtures are not compilable sources (Maven
            // never javacs src/<set>/resources); skip them so a duplicate
            // top-level class cannot enter the same javac invocation.
            if (isUnderSourceRootResources(source))
                continue;
            if (Files.isRegularFile(abs))
                files.add(abs.toFile());
            else
                deletedSources.add(moduleRelPath(basedir, source));
        }
        if (files.isEmpty() && deletedSources.isEmpty())
            return;

        ClasspathMaterializer materializer = new ClasspathMaterializer(model);
        ClasspathMaterializer.Materialized cp = testCompile
                ? materializer.testClasspath(module)
                : materializer.mainClasspath(module);
        cp.assertNoIntraProjectJars(model);
        if (!cp.complete()) {
            throw new NopIbException("classpath incomplete for module " + module.getArtifactId()
                    + "; missing: " + cp.missing());
        }

        // 2026-11-22 defect pair fix: an upstream reactor dir on this classpath
        // must exist on disk AND be fingerprint-fresh BEFORE javac runs — a
        // missing dir used to surface as javac 非法选项/找不到符号 (clean worktree),
        // an empty/partial dir as silent 找不到符号. Build the upstream chain first,
        // topologically, inside this lane — never report invalid-option.
        if (!ensureReactorDeps(module, cp, outcome))
            return;

        // IB-FIX-7 (cobol-simulator toolkit-contract, 2026-12-06): an upstream
        // reactor dir can still be MISSING after the freshness gate — e.g. the
        // sibling is main-fresh (dir exists, index covers sources) while its
        // test-jar fallback target/test-classes was never created because no
        // test compile ran in this worktree yet. javac itself silently ignores
        // missing classpath dirs, but nop-javac pre-validation is the honest
        // guard and hard-fails with invalid-option-value (displayed as
        // 非法的编译选项取值:-classpath=<dir>). Maven semantics for a reactor dir
        // that has no products yet is an EMPTY classpath segment, so mirror the
        // self-output-dir treatment above: materialize every reactor output-dir
        // entry before javac runs. Non-reactor dirs are left untouched.
        Path cpRepoRoot = Path.of(model.getRepoRoot());
        for (String entry : cp.entries()) {
            Path p = Path.of(entry);
            if (!p.isAbsolute())
                p = cpRepoRoot.resolve(entry);
            if (p.toString().endsWith(".jar"))
                continue;
            if (moduleForDir(p) == null)
                continue;
            try {
                Files.createDirectories(p);
            } catch (IOException e) {
                throw new NopIbException("cannot create reactor classpath dir " + p, e);
            }
        }

        // 2026-12-14 codegen-input freshness gate: a declared antlr4 generator
        // whose products EXIST but whose inputs (grammars / plugin configuration /
        // generator coordinates) changed since the fingerprint was saved must
        // regenerate BEFORE the fast path compiles the stale products. The
        // legacy paths below only cover "products missing entirely"; the stale
        // middle state compiled old contexts and failed 找不到符号 on new
        // grammar rules (coblab cobol-parser STOP-RUN-GIVING merge precedent).
        //
        // Owner adjudication (2026-12-14): regeneration runs on IB'S OWN
        // mechanism — the antlr Tool CLI replicated from the mojo bytecode —
        // NOT through Maven. The Maven generate-sources delegation survives
        // ONLY as the fail-closed fallback for configurations the replicator
        // cannot guarantee (unsupported config keys, undeclared plugin
        // version, missing tool jar); every fallback records its channel.
        if (!testCompile && !generatedSourceRoots(module).isEmpty()
                && moduleDeclaresCodegen(module)) {
            String stale = CodegenFreshness.staleReason(module, model,
                    generatedJavaFiles(generatedSourceRoots(module)));
            if (stale != null) {
                String reason = "codegen inputs stale for " + module.getArtifactId()
                        + ": " + stale;
                if (!allowMavenFallback) {
                    outcome.rejectFallback(module.getArtifactId(), reason);
                    return;
                }
                CodegenFreshness.Spec spec = CodegenFreshness.extractAntlr4(module, model);
                String channel;
                int code;
                String detail;
                if (spec != null) {
                    long timeout = Long.getLong("nop.ib.codegen.timeout", 120_000L);
                    CodegenRegenerator.Result r;
                    try {
                        r = CodegenRegenerator.regenerate(
                                module, model, spec, spec.pluginVersion(),
                                codegenToolResolver, timeout);
                    } catch (IOException e) {
                        r = CodegenRegenerator.Result.fail(-1,
                                "antlr-tool regeneration I/O failure: " + e);
                    }
                    if (r.fallback()) {
                        // refusal (undeclared version / missing tool jar):
                        // degrade to the Maven-owned generator, recorded
                        recordCodegenIntent(module, "maven-fallback");
                        outcome.recordFallback(reason + " [channel=antlr-tool→maven: "
                                + r.detail() + "]");
                        io.nop.ib.util.BoundedTailBuffer gout2 = new io.nop.ib.util.BoundedTailBuffer(512 * 1024);
                        io.nop.ib.util.BoundedTailBuffer gerr2 = new io.nop.ib.util.BoundedTailBuffer(256 * 1024);
                        code = mavenRunner.run(List.of("-q", "-pl", ":" + module.getArtifactId(),
                                "generate-sources"), gout2, gerr2);
                        detail = (!gerr2.toString().isEmpty() ? gerr2.toString() : gout2.toString());
                        channel = "maven-generate-sources";
                    } else {
                        recordCodegenIntent(module, "antlr-tool");
                        outcome.recordFallback(reason + " [channel=antlr-tool]");
                        code = r.exit();
                        detail = r.detail();
                        channel = "antlr-tool";
                    }
                } else {
                    recordCodegenIntent(module, "maven");
                    outcome.recordFallback(reason + " [channel=maven-generate-sources]");
                    io.nop.ib.util.BoundedTailBuffer gout = new io.nop.ib.util.BoundedTailBuffer(512 * 1024);
                    io.nop.ib.util.BoundedTailBuffer gerr = new io.nop.ib.util.BoundedTailBuffer(256 * 1024);
                    code = mavenRunner.run(List.of("-q", "-pl", ":" + module.getArtifactId(),
                            "generate-sources"), gout, gerr);
                    detail = (!gerr.toString().isEmpty() ? gerr.toString() : gout.toString());
                    channel = "maven-generate-sources";
                }
                if (code == 0) {
                    // regeneration may have produced different/new generated
                    // files: drop the per-run source-root and file caches so
                    // the product scan below sees the fresh set
                    generatedSourceRootsCache.remove(module.getArtifactId());
                    generatedJavaFilesCache.clear();
                    CodegenFreshness.saveFingerprint(module, model,
                            generatedJavaFiles(generatedSourceRoots(module)));
                } else {
                    String tail = detail == null ? "" : detail;
                    tail = tail.length() > 4000 ? tail.substring(tail.length() - 4000) : tail;
                    outcome.failModule(module.getArtifactId());
                    diagnostics.put(module.getArtifactId(), List.of(
                            "codegen regeneration failed (channel=" + channel + ", exit " + code
                                    + "):\n" + tail));
                    return;
                }
            }
        }

        // 2026-11-22 defect 3: Maven codegen source roots (antlr4 et al under
        // target/generated-sources) are source roots with mvn add-source-root
        // semantics. Generated .java on disk join the compile source set (their
        // missing products are compiled here); generated sources MISSING
        // entirely (codegen never ran) -> delegate the module to Maven first —
        // only Maven owns the generator plugin.
        List<Path> genRoots = generatedSourceRoots(module);
        boolean wholeModuleBuild = moduleRelSources.stream()
                .anyMatch(s -> s.contains("/target/generated-sources/"));
        if (!genRoots.isEmpty() && !wholeModuleBuild) {
            for (Path genJava : generatedJavaFiles(genRoots)) {
                if (!generatedProductPresent(module, genJava))
                    files.add(genJava.toFile());
            }
        } else if (genRoots.isEmpty() && moduleDeclaresCodegen(module)) {
            String reason = "generated sources missing for module " + module.getArtifactId();
            if (!allowMavenFallback) {
                outcome.rejectFallback(module.getArtifactId(), reason);
                return;
            }
            recordMavenIntent(module);
            outcome.recordFallback(reason);
            io.nop.ib.util.BoundedTailBuffer mout = new io.nop.ib.util.BoundedTailBuffer(512 * 1024); // IB-FIX-8: bounded, not an unbounded StringBuilder
            io.nop.ib.util.BoundedTailBuffer merr = new io.nop.ib.util.BoundedTailBuffer(256 * 1024);
            int code = new MavenFallback(Path.of(model.getRepoRoot()))
                    .compileModules(List.of(module.getArtifactId()), mout, merr);
            if (code == 0) {
                diagnostics.remove(module.getArtifactId());
                outcome.clearFailure();
                outcome.addMavenRebuilt(module.getArtifactId());
                refreshMavenReactorOutputs(module);
                return;
            }
            String tail = (!merr.toString().isEmpty() ? merr.toString() : mout.toString()); // IB-FIX-8: BoundedTailBuffer
            tail = tail.length() > 4000 ? tail.substring(tail.length() - 4000) : tail;
            outcome.failModule(module.getArtifactId());
            diagnostics.put(module.getArtifactId(), List.of(
                    "module declares a codegen plugin but target/generated-sources has no "
                            + "sources and the Maven rebuild failed (exit " + code + "):\n" + tail));
            return;
        }

        UnitIndex oldIndex = loadIndex(module.getArtifactId());

        // self output dir sits on the classpath and is the write target: ensure it
        // exists so javac prevalidation and incremental writes work after a clean
        try {
            Files.createDirectories(model.resolve(module.getOutputDir()).toPath());
            if (module.getTestOutputDir() != null && testCompile)
                Files.createDirectories(model.resolve(module.getTestOutputDir()).toPath());
        } catch (IOException e) {
            throw new NopIbException("cannot create output dir for " + module.getArtifactId(), e);
        }

        // I4 deletion sweep from the OLD index (never the current snapshot);
        // wave9 fix: sweep the tree the compile actually writes (test deletions
        // live in target/test-classes, not target/classes)
        Path sweepDir = testCompile && module.getTestOutputDir() != null
                ? model.resolve(module.getTestOutputDir()).toPath()
                : model.resolve(module.getOutputDir()).toPath();
        for (String deleted : deletedSources) {
            if (oldIndex != null) {
                for (String className : oldIndex.classesOfSource(deleted))
                    deleteClassProducts(sweepDir, className, outcome);
            }
        }

        // 2026-11-27 orphan sweep (coblab mq MqParameterLayout precedent): the
        // index-based sweep above only covers sources the OLD INDEX recorded —
        // classes compiled before indexing existed, or whose deletion arrived via
        // a cross-worktree merge while this lane's index was stale, stay behind as
        // phantom .class products. Downstream tooling that reads the output tree
        // (jacoco reports, classpath scans) then counts lines from sources that no
        // longer exist, inflating coverage until `mvn clean`. Sweep the whole
        // output tree for class files whose top-level source is gone from every
        // declared source root of this module. Nested classes follow their
        // top-level source (strip at the first '$').
        // audit IB-A-018 (plan 2602 Decision): the full-tree orphan sweep costs a
        // walk + per-class source stat on EVERY incremental compile (thousands of
        // classes on big modules, JFR-visible). Narrow its triggers to the shapes
        // that can actually produce an orphan invisible to the index sweep:
        //  (a) this compile had deletion events (merge-arrived deletions), or
        //  (b) no old index at all (pre-indexing products, externally emptied dir).
        // A plain incremental compile with an intact old index cannot create an
        // orphan the index-based sweep above missed: every previously compiled
        // class of this module is recorded in the old index, so deletions (a) or
        // index absence (b) are the only shapes that can leave a phantom behind.
        if (!deletedSources.isEmpty() || oldIndex == null) {
            deleteOrphanClassProducts(sweepDir, module, testCompile, outcome);
        }

        // wave9 fix (found by the --cache invalidation probe): test sources must
        // compile into target/test-classes — the unconditional main outputDir
        // polluted target/classes and left target/test-classes stale, so the
        // dispatch classpath (test-classes first) kept serving the OLD bytecode.
        Path compileOutputDir = testCompile && module.getTestOutputDir() != null
                ? model.resolve(module.getTestOutputDir()).toPath()
                : model.resolve(module.getOutputDir()).toPath();
        List<File> sourcePath = new ArrayList<>();
        // wave6 6B-1 finding: effective-pom ALWAYS declares the default
        // sourceDirectory/testSourceDirectory even when the directory does not
        // exist on disk; nop-javac validates -sourcepath entries for existence
        // and hard-fails (javac itself ignores missing paths silently, returning
        // success with zero output — validator is the honest guard). Only pass
        // directories that actually exist so modules without a test tree
        // (liteflow-core precedent) compile on the fast path.
        if (module.getSourceDir() != null
                && Files.isDirectory(model.resolve(module.getSourceDir()).toPath()))
            sourcePath.add(model.resolve(module.getSourceDir()));
        if (module.getTestSourceDir() != null
                && Files.isDirectory(model.resolve(module.getTestSourceDir()).toPath()))
            sourcePath.add(model.resolve(module.getTestSourceDir()));
        // defect 3: generated-sources roots are source roots too (mvn parity)
        for (Path genRoot : generatedSourceRoots(module))
            sourcePath.add(genRoot.toFile());

        // reactor-directory classpath entries are repo-root-relative; nop-javac's
        // pre-validation (validateClassPaths) checks File.exists() against the
        // SERVICE process cwd, so relative entries must be absolutized here —
        // otherwise the first test pre-compile after a clean fails validation
        // with invalid-option-value diagnostics (coblab-rpg rm6-WI6 observation).
        Path repoRoot = Path.of(model.getRepoRoot());
        List<String> classpathEntries = new ArrayList<>(cp.entries().size());
        for (String entry : cp.entries()) {
            Path entryPath = Path.of(entry);
            classpathEntries.add(entryPath.isAbsolute() ? entry
                    : repoRoot.resolve(entry).toString());
        }
        // A deletion-only batch has no source for javac. The product sweep has
        // already run; rescan the index below so deleted ABI still propagates.
        JavaCompilerFacade.CompileResult result = files.isEmpty()
                ? new JavaCompilerFacade.CompileResult(true, List.of())
                : JavaCompilerFacade.compile(files, compileOutputDir,
                        classpathEntries, module.getCompileRelease(), module.getCompileSource(),
                        module.getCompileProc(), sourcePath, module.getCompileParameters(),
                        module.getCompileAddModules(), module.getCompileEnablePreview());

        // DF-11 (AR-09): merge diagnostics across main/test/ABI rounds per module
        // instead of overwriting earlier diagnostics.
        if (!result.diagnostics().isEmpty()) {
            diagnostics.computeIfAbsent(module.getArtifactId(), k -> new ArrayList<>())
                    .addAll(result.diagnostics());
        } else {
            diagnostics.putIfAbsent(module.getArtifactId(), new ArrayList<>());
        }
        if (!result.success()) {
            outcome.failModule(module.getArtifactId());
            return;
        }

        // javac writes package-info.class only for ANNOTATED package-info sources;
        // Maven (error-prone rounds) also writes the unannotated ones — emit the
        // missing synthetic form ourselves so fast-path products match Maven's
        // set exactly (spring-batch parity observation)
        int release = parseRelease(module.getCompileRelease());
        PackageInfoEmitter.emitMissing(basedir.resolve("src/main/java"),
                model.resolve(module.getOutputDir()).toPath(), release);

        // rescan products, diff ABI, persist the refreshed unit index
        List<Path> outputs = new ArrayList<>();
        outputs.add(model.resolve(module.getOutputDir()).toPath());
        if (module.getTestOutputDir() != null)
            outputs.add(model.resolve(module.getTestOutputDir()).toPath());
        // audit IB-A-043: module's own source dirs, not the hardcoded default guess
        UnitIndex newIndex = indexer.scan(module.getArtifactId(), outputs, null, basedir,
                sourcePrefixOf(module.getSourceDir(), module.getBasedir(), "src/main/java/"),
                sourcePrefixOf(module.getTestSourceDir(), module.getBasedir(), "src/test/java/"));
        Set<String> abiChanged = new HashSet<>();
        if (oldIndex != null) {
            for (ClassInfo info : newIndex.getClasses().values()) {
                ClassInfo old = oldIndex.classInfo(info.getClassName());
                if (old == null || !old.getAbiDigest().equals(info.getAbiDigest())
                        || !old.getInlineConstants().equals(info.getInlineConstants()))
                    abiChanged.add(info.getClassName());
            }
            for (String name : oldIndex.getClasses().keySet()) {
                if (newIndex.classInfo(name) == null)
                    abiChanged.add(name);
            }
        } else {
            abiChanged.addAll(newIndex.getClasses().keySet());
        }
        abiChangedByModule.computeIfAbsent(module.getArtifactId(), ignored -> new HashSet<>()).addAll(abiChanged);
        outcome.addCompiledFiles(module.getArtifactId(), files, abiChangedByModule.get(module.getArtifactId()).size());
        unitStore.save(newIndex);
        loadedIndexes.put(module.getArtifactId(), newIndex);
        // audit IB-A-017: the module just rebuilt its products — a FALSE freshness
        // verdict cached earlier in the run (pre-build scan) must not survive
        invalidateFreshnessCaches(module);
    }

    // ------------------------------------------------------------------
    // 2026-11-22 defect 3: Maven codegen source roots (antlr4 et al)
    // ------------------------------------------------------------------

    private final Map<String, List<Path>> generatedSourceRootsCache = new HashMap<>();

    /**
     * Source roots under {@code <basedir>/target/generated-sources} (cached per
     * compile). 2026-12-04 defect fix: this used to return each .java's direct
     * parent (the leaf PACKAGE directory) while every consumer treats the value
     * as a source ROOT and appends the package path again ({@code -sourcepath}
     * entries, orphan-sweep {@code sourcePresent}) — the doubled path never
     * resolved, so the orphan sweep classified every generated class (Cobol85*
     * precedent) as orphaned and deleted its products. The root is derived by
     * stripping the file's package segments off its parent directory; files
     * whose layout does not match their package declaration are skipped (the
     * DF-11 guard then keeps the sweep conservative).
     */
    List<Path> generatedSourceRoots(IbModule m) {
        if (m.getBasedir() == null)
            return List.of();
        return generatedSourceRootsCache.computeIfAbsent(m.getArtifactId(), ignored -> {
            Path gen = model.resolve(m.getBasedir()).toPath().resolve("target/generated-sources");
            if (!Files.isDirectory(gen))
                return List.of();
            Map<Path, Boolean> roots = new LinkedHashMap<>();
            try (Stream<Path> stream = Files.walk(gen)) {
                stream.filter(p -> p.toString().endsWith(".java")).forEach(p -> {
                    Path root = generatedSourceRootOf(p);
                    if (root != null && root.startsWith(gen) && !roots.containsKey(root))
                        roots.put(root, Boolean.TRUE);
                });
            } catch (IOException e) {
                return List.of();
            }
            return new ArrayList<>(roots.keySet());
        });
    }

    /** source root of a generated .java: its parent dir minus the package segments. */
    static Path generatedSourceRootOf(Path javaFile) {
        Path dir = javaFile.getParent();
        if (dir == null)
            return null;
        String pkg = packageOf(javaFile);
        if (pkg.isEmpty())
            return dir;
        String[] segments = pkg.split("\\.");
        for (int i = segments.length - 1; i >= 0; i--) {
            if (dir == null || !dir.getFileName().toString().equals(segments[i]))
                return null; // layout does not match the package declaration
            dir = dir.getParent();
        }
        return dir;
    }

    List<Path> generatedJavaFiles(List<Path> genRoots) {
        if (genRoots.isEmpty())
            return List.of();
        // audit IB-A-017 (plan 2602): walk result cached per run (same roots →
        // same file set within one build)
        return generatedJavaFilesCache.computeIfAbsent(genRoots.toString(), ignored -> {
            List<Path> out = new ArrayList<>();
            for (Path root : genRoots) {
                try (Stream<Path> stream = Files.walk(root)) {
                    stream.filter(p -> p.toString().endsWith(".java")).forEach(out::add);
                } catch (IOException e) {
                    // skip unreadable root
                }
            }
            return out;
        });
    }

    /**
     * True when the generated source's expected product exists in the module
     * output dir: {@code <outputDir>/<package path>/<SimpleName>.class}.
     */
    boolean generatedProductPresent(IbModule m, Path generatedJava) {
        Path outDir = m.getOutputDir() == null ? null
                : model.resolve(m.getOutputDir()).toPath();
        if (outDir == null)
            return false;
        String pkg = packageOf(generatedJava);
        String simple = generatedJava.getFileName().toString();
        simple = simple.substring(0, simple.length() - ".java".length());
        Path classFile = (pkg.isEmpty() ? outDir : outDir.resolve(pkg.replace('.', '/')))
                .resolve(simple + ".class");
        return Files.isRegularFile(classFile);
    }

    /**
     * Top-level binary names ({@code pkg.SimpleName}) of every .java under the
     * module's {@code target/generated-sources}, package-layout-agnostic.
     */
    private Set<String> generatedTopLevelNames(IbModule m) {
        if (m.getBasedir() == null)
            return Set.of();
        Path gen = model.resolve(m.getBasedir()).toPath().resolve("target/generated-sources");
        if (!Files.isDirectory(gen))
            return Set.of();
        Set<String> names = new HashSet<>();
        try (Stream<Path> stream = Files.walk(gen)) {
            stream.filter(p -> p.toString().endsWith(".java")).forEach(p -> {
                String simple = p.getFileName().toString();
                simple = simple.substring(0, simple.length() - ".java".length());
                String pkg = packageOf(p);
                names.add(pkg.isEmpty() ? simple : pkg + "." + simple);
            });
        } catch (IOException e) {
            return Set.of(); // unreadable tree: the sweep stays conservative via sourceRoots
        }
        return names;
    }

    /** package declaration of a java source, or "" when none/default. */
    static String packageOf(Path javaFile) {
        try {
            for (String line : Files.readAllLines(javaFile, StandardCharsets.UTF_8)) {
                String t = line.trim();
                if (t.startsWith("package "))
                    return t.substring("package ".length()).split(";")[0].trim();
                if (!t.isEmpty() && !t.startsWith("/*") && !t.startsWith("*") && !t.startsWith("//"))
                    break; // package decl must precede other statements
            }
        } catch (IOException e) {
            System.err.println("[nop-ib] warn: failed to read package declaration of "
                    + javaFile + ": " + e);
        }
        return "";
    }

    /**
     * Does the module declare a codegen plugin (from model facts first, with
     * legacy pom scan fallback for older model.json files)?
     */
    boolean moduleDeclaresCodegen(IbModule m) {
        // Old model facts (refresh before this fix) marked maven-plugin-plugin
        // modules declaresCodegenPlugin=true; that plugin emits only the plugin
        // descriptor resource, no Java sources, so do not honor the stale flag
        // for packaging=maven-plugin and let the pom scan below decide from
        // real source-generating plugins.
        if (m.isDeclaresCodegenPlugin() && !"maven-plugin".equals(m.getPackaging()))
            return true;
        if (m.getBasedir() == null)
            return false;
        // audit IB-A-017 (plan 2602): pom re-read + scan cached per run
        return codegenDeclaredThisRun.computeIfAbsent(m.getArtifactId(), ignored -> {
            Path pom = model.resolve(m.getBasedir()).toPath().resolve("pom.xml");
            if (!Files.isRegularFile(pom))
                return false;
            try {
                // plan 35: strip XML comments first — a COMMENTED-OUT plugin
                // declaration (e.g. nop-antlr4-tool) must not count as codegen
                String text = Files.readString(pom, StandardCharsets.UTF_8)
                        .replaceAll("<!--[\\s\\S]*?-->", " ")
                        .toLowerCase();
                return text.contains("generated-sources")
                        || text.contains("antlr4-maven-plugin")
                        || text.contains("jaxb2-maven-plugin")
                        || text.contains("build-helper-maven-plugin")
                        || text.contains("protobuf-maven-plugin")
                        || text.contains("javacc-maven-plugin");
            } catch (IOException e) {
                return false;
            }
        });
    }

    // ------------------------------------------------------------------
    // 2026-11-22 defect pair: upstream product freshness + auto bootstrap
    // ------------------------------------------------------------------

    /**
     * Ensures every intra-project reactor directory on {@code cp} exists and is
     * fresh; missing/stale owners are built first (recursion yields the
     * dependency-topological order). Returns false when an upstream build failed
     * (outcome carries the failure + diagnostics).
     */
    private boolean ensureReactorDeps(IbModule module, ClasspathMaterializer.Materialized cp,
                                      CompileOutcome outcome) {
        Path repoRoot = Path.of(model.getRepoRoot());
        for (String entry : cp.entries()) {
            Path p = Path.of(entry);
            if (!p.isAbsolute())
                p = repoRoot.resolve(entry);
            if (p.toString().endsWith(".jar"))
                continue;
            IbModule owner = moduleForDir(p);
            if (owner == null || owner.getArtifactId().equals(module.getArtifactId()))
                continue;
            if (builtThisRun.contains(owner.getArtifactId())
                    && outcome.getRebuildFailed().contains(owner.getArtifactId())) {
                outcome.failModule(owner.getArtifactId());
                // audit IB-A-033 (plan 2602): take AND remove the pseudo-key so it
                // cannot leak into the module-keyed diagnostics contract
                List<String> sweepDiag = diagnostics.remove(owner.getArtifactId() + " #sweep-failed");
                diagnostics.put(owner.getArtifactId(),
                        sweepDiag != null ? sweepDiag : List.of("required dependency bootstrap failed"));
                return false;
            }
            if (builtThisRun.contains(owner.getArtifactId()))
                continue;
            if (productsFresh(owner))
                continue;
            // buildWholeModule routes ineligible modules (processors, generated
            // sources) straight to Maven; a genuine failure fails this compile
            if (!buildWholeModule(owner, outcome, true))
                return false;
        }
        return outcome.isSuccess();
    }

    /** module whose main/test output directory equals {@code dir} (normalized), or null. */
    private IbModule moduleForDir(Path dir) {
        Path norm = dir.toAbsolutePath().normalize();
        Path repoRoot = Path.of(model.getRepoRoot()).toAbsolutePath().normalize();
        for (IbModule m : model.getModules()) {
            if (m.getOutputDir() != null
                    && repoRoot.resolve(m.getOutputDir()).toAbsolutePath().normalize().equals(norm))
                return m;
            if (m.getTestOutputDir() != null
                    && repoRoot.resolve(m.getTestOutputDir()).toAbsolutePath().normalize().equals(norm))
                return m;
        }
        return null;
    }

    /**
     * Fingerprint freshness: products exist on disk AND the unit index covers
     * every handwritten main source (each source maps to at least one indexed
     * class). A missing output dir, a missing index, or a source with no indexed
     * class (partial build, externally emptied dir) means stale — fail-safe
     * direction: we rebuild, never assume fresh.
     */
    boolean productsFresh(IbModule m) {
        // audit IB-A-017 (plan 2602): per-run verdict cache — FALSE verdicts only.
        // A TRUE verdict must NEVER be cached: an external product deletion
        // between two calls in the same run is exactly what freshness exists to
        // detect (TestGeneratedSourceModule pin), and the expensive repeat this
        // cache targets is the pre-build FALSE scan of not-yet-built owners.
        Boolean cached = productsFreshThisRun.get(m.getArtifactId());
        if (Boolean.FALSE.equals(cached))
            return false;
        boolean fresh = computeProductsFresh(m);
        if (!fresh)
            productsFreshThisRun.put(m.getArtifactId(), Boolean.FALSE);
        return fresh;
    }

    private boolean computeProductsFresh(IbModule m) {
        if (m.getOutputDir() == null)
            return true;
        Path out = model.resolve(m.getOutputDir()).toPath();
        if (!Files.isDirectory(out)) {
            LOG.info("nop.ib.products-stale:module={}, cause=output-dir-missing", m.getArtifactId());
            return false;
        }
        if (m.getSourceDir() == null)
            return true; // no sources: dir existence is the whole contract
        Path srcRoot = model.resolve(m.getSourceDir()).toPath();
        if (!Files.isDirectory(srcRoot))
            return true;
        UnitIndex idx = loadIndex(m.getArtifactId());
        if (idx == null) {
            LOG.info("nop.ib.products-stale:module={}, cause=index-null", m.getArtifactId());
            return false;
        }
        Path basedir = model.resolve(m.getBasedir() == null ? "" : m.getBasedir()).toPath();
        Path outAbs = out.toAbsolutePath().normalize();
        try (Stream<Path> stream = Files.walk(srcRoot)) {
            List<String> uncovered = new ArrayList<>(5);
            for (Path f : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                String rel = basedir.toAbsolutePath().normalize()
                        .relativize(f.toAbsolutePath().normalize()).toString()
                        .replace(File.separatorChar, '/');
                // task-owning modules: _gen is the task's product, regenerated
                // before compile — never on the freshness fast path. Non-task
                // modules: checked-in product, counts like any source.
                if (keepsGenOutOfFastPath(m)
                        && (rel.contains("/_gen/") || rel.startsWith("_gen/")))
                    continue;
                if (idx.classesOfSource(rel).isEmpty()) {
                    // plan 35: a fully inert source (e.g. entirely commented out,
                    // like nop-xlang ConditionalExpression.java) produces no class
                    // and never did — its absence from the index is not staleness
                    // evidence. Drift probe at the PACKAGE path derived from the
                    // source relative path (src-root segment stripped, .java ->
                    // .class): a product there means the source DOES compile to a
                    // class the index missed — real drift, keep stale. No product
                    // at the package path means javac never emitted anything from
                    // this source (inert) — skip.
                    String relSrc = srcRoot.toAbsolutePath().normalize()
                            .relativize(f.toAbsolutePath().normalize()).toString()
                            .replace(File.separatorChar, '/');
                    Path expected = expectedProductForSource(relSrc, srcRoot, outAbs);
                    if (!Files.exists(expected))
                        continue;
                    if (uncovered.size() < 5)
                        uncovered.add(rel);
                }
            }
            if (!uncovered.isEmpty()) {
                LOG.info("nop.ib.products-stale:module={}, uncoveredSources={}",
                        m.getArtifactId(), uncovered);
                return false;
            }
        } catch (IOException e) {
            return false; // unreadable tree: fail safe, rebuild
        }
        // defect 3: generated sources are part of the module's source contract —
        // declared codegen with missing generated .java (or missing products for
        // them) means stale, so the bootstrap rebuilds/compiles the full set
        List<Path> genRoots = generatedSourceRoots(m);
        if (!genRoots.isEmpty()) {
            for (Path genJava : generatedJavaFiles(genRoots)) {
                if (!generatedProductPresent(m, genJava)) {
                    LOG.info("nop.ib.products-stale:module={}, cause=generated-product-missing, gen={}",
                            m.getArtifactId(), genJava);
                    return false;
                }
            }
        } else if (moduleDeclaresCodegen(m)) {
            return false; // codegen declared but no generated sources on disk
        }
        return true;
    }

    /** audit IB-A-017: invalidate per-run freshness/capability caches after a rebuild. */
    private void invalidateFreshnessCaches(IbModule m) {
        productsFreshThisRun.remove(m.getArtifactId());
        codegenDeclaredThisRun.remove(m.getArtifactId());
        generatedSourceRootsCache.remove(m.getArtifactId());
        generatedJavaFilesCache.remove(m.getArtifactId());
    }

    /** fast-path whole-module build eligibility (mirrors the planner §6.5 gates). */
    private boolean fastPathEligible(IbModule m) {
        // Main-code annotation processors (Truffle DSL) are eligible when their
        // generated sources already exist: mainSources() feeds those generated
        // files into incremental javac, so only the missing-generation state
        // needs a Maven delegate. Test-scaffolding/metadata processors never
        // escalate here at all (isProcessorModule is false for them).
        return !m.hasUnsupportedCompilerArgs()
                && !m.isDepsUnresolved()
                && (!m.isProcessorModule() || !generatedSourceRoots(m).isEmpty());
    }

    /**
     * Builds a module's FULL main source set (mvn compile semantics for one
     * module), its own upstream chain guaranteed first via compileModule's
     * ensureReactorDeps hook. {@code builtThisRun} guards cycles/repeats.
     * When {@code critical} is false (integrity sweep) a failure is recorded on
     * the outcome (rebuildFailed + diagnostics) without aborting the caller —
     * only a plan that genuinely needs the module fails via the critical path.
     */
    private boolean buildWholeModule(IbModule dep, CompileOutcome outcome, boolean critical) {
        String id = dep.getArtifactId();
        builtThisRun.add(id);
        // audit IB-A-017: disk state just changed — drop per-run disk verdicts
        invalidateFreshnessCaches(dep);
        List<String> sources = mainSources(dep);
        if (sources.isEmpty()) {
            // no main sources: the contract is just an existing output dir
            try {
                Files.createDirectories(model.resolve(dep.getOutputDir()).toPath());
            } catch (IOException e) {
                throw new NopIbException("cannot create output dir for " + id, e);
            }
            return true;
        }
        if (fastPathEligible(dep)) {
            compileModule(dep, sources, outcome, new HashMap<>());
            if (outcome.isSuccess())
                return true;
            if (outcome.isFallbackRejected())
                return false;
        }

        // Fast path cannot own every module: generated-source modules (antlr4,
        // xlang codegen without a declared task) produce incomplete javac sets
        // and fail here. mvn parity requires the products regardless — delegate
        // THIS module (mvn -pl :id -am compile, upstreams included) and refresh
        // its unit index from the real products.
        String reason = "whole-module rebuild requires Maven for " + id;
        if (!allowMavenFallback) {
            outcome.rejectFallback(id, reason);
            return false;
        }
        recordMavenIntent(dep);
        outcome.recordFallback(reason);
        io.nop.ib.util.BoundedTailBuffer mout = new io.nop.ib.util.BoundedTailBuffer(512 * 1024); // IB-FIX-8: bounded, not an unbounded StringBuilder
        io.nop.ib.util.BoundedTailBuffer merr = new io.nop.ib.util.BoundedTailBuffer(256 * 1024);
        int code = new MavenFallback(Path.of(model.getRepoRoot()))
                .compileModules(List.of(id), mout, merr);
        if (code == 0) {
            diagnostics.remove(id);
            outcome.clearFailure();
            outcome.addMavenRebuilt(id);
            refreshMavenReactorOutputs(dep);
            return true;
        }
        String tail = (!merr.toString().isEmpty() ? merr.toString() : mout.toString()); // IB-FIX-8: BoundedTailBuffer
        tail = tail.length() > 4000 ? tail.substring(tail.length() - 4000) : tail;
        List<String> diags = new ArrayList<>(diagnostics.getOrDefault(id, List.of()));
        diags.add("fast-path and Maven rebuild both failed (mvn exit " + code + "):\n" + tail);
        diagnostics.put(id, diags);
        if (!critical) {
            outcome.rebuildFailed(id);
            outcome.clearFailure();
            diagnostics.remove(id);
            diagnostics.put(id + " #sweep-failed", diags);
        }
        return outcome.isSuccess();
    }

    /**
     * plan 35: expected compiled product path for a source file — source-root
     * segment stripped from the basedir-relative path, .java replaced by .class,
     * resolved under the module output dir. Null when the rel path does not live
     * under the known source root (caller decides).
     */
    static Path expectedProductForSource(String rel, Path srcRoot, Path outputDir) {
        Path srcRootAbs = srcRoot.toAbsolutePath().normalize();
        Path srcAbs = srcRootAbs.resolve(rel);
        if (!srcAbs.normalize().startsWith(srcRootAbs))
            return null;
        String pkgRel = srcRootAbs.relativize(srcAbs.normalize()).toString()
                .replace(File.separatorChar, '/');
        if (!pkgRel.endsWith(".java"))
            return null;
        String cls = pkgRel.substring(0, pkgRel.length() - ".java".length()) + ".class";
        return outputDir.toAbsolutePath().normalize().resolve(cls);
    }

    /** Maven -am also rebuilds reactor prerequisites, not only the selected module. */
    private void refreshMavenReactorOutputs(IbModule target) {
        Set<String> closure = mavenReactorClosure(target);
        for (IbModule module : model.getModules()) {
            if (!closure.contains(module.getArtifactId()) || module.getOutputDir() == null)
                continue;
            Path output = model.resolve(module.getOutputDir()).toPath();
            if (!Files.isDirectory(output)) {
                Path source = module.getSourceDir() == null ? null : model.resolve(module.getSourceDir()).toPath();
                if (source != null && Files.isDirectory(source))
                    throw new NopIbException("Maven rebuilt module without output directory: " + module.getArtifactId());
                continue;
            }
            UnitIndex previous = propagating ? loadIndex(module.getArtifactId()) : null;
            refreshIndexAfterMaven(module);
            if (propagating) {
                UnitIndex current = loadIndex(module.getArtifactId());
                if (previous == null || current == null) {
                    lateMavenAbiUnknown = true;
                } else {
                    Set<String> names = new HashSet<>(previous.getClasses().keySet());
                    names.addAll(current.getClasses().keySet());
                    for (String name : names) {
                        ClassInfo old = previous.classInfo(name);
                        ClassInfo next = current.classInfo(name);
                        if (old == null || next == null
                                || !java.util.Objects.equals(old.getAbiDigest(), next.getAbiDigest())
                                || !old.getInlineConstants().equals(next.getInlineConstants()))
                            lateMavenAbiChanges.add(name);
                    }
                }
            }
            mavenRefreshedThisRun.add(module.getArtifactId());
            builtThisRun.add(module.getArtifactId());
            invalidateFreshnessCaches(module);
        }
    }

    /** audit IB-A-037 (plan 2602): ga → modules map, built once per executor run
     *  lifecycle (model is immutable per engine) — the BFS closures used to scan
     *  the whole module list per edge (O(V²)). */
    private Map<String, List<IbModule>> modulesByGa() {
        if (modulesByGaCache == null) {
            Map<String, List<IbModule>> built = new HashMap<>();
            for (IbModule m : model.getModules())
                built.computeIfAbsent(m.getGa(), k -> new ArrayList<>()).add(m);
            modulesByGaCache = built;
        }
        return modulesByGaCache;
    }

    private Map<String, List<IbModule>> modulesByGaCache;

    private Set<String> mavenReactorClosure(IbModule target) {
        Set<String> closure = new HashSet<>();
        java.util.ArrayDeque<IbModule> queue = new java.util.ArrayDeque<>();
        closure.add(target.getArtifactId());
        queue.add(target);
        while (!queue.isEmpty()) {
            IbModule current = queue.removeFirst();
            Set<String> upstream = new HashSet<>();
            for (IbModule.DepEdge edge : current.getDependencies())
                upstream.add(edge.getGa());
            if (current.getParentGa() != null)
                upstream.add(current.getParentGa());
            for (String ga : upstream) {
                for (IbModule candidate : modulesByGa().getOrDefault(ga, List.of())) {
                    if (closure.add(candidate.getArtifactId()))
                        queue.addLast(candidate);
                }
            }
        }
        return closure;
    }

    private void recordMavenIntent(IbModule target) {
        // Maven -am may change prerequisites outside the original change set.
        // Record them before starting Maven, so a crash cannot lose their impact.
        pendingModules.addAll(mavenReactorClosure(target));
        writePendingModules();
    }

    /** after a Maven rebuild, rescan products so freshness facts match disk. */
    private void refreshIndexAfterMaven(IbModule dep) {
        try {
            List<Path> outputs = new ArrayList<>();
            outputs.add(model.resolve(dep.getOutputDir()).toPath());
            if (dep.getTestOutputDir() != null
                    && Files.isDirectory(model.resolve(dep.getTestOutputDir()).toPath()))
                outputs.add(model.resolve(dep.getTestOutputDir()).toPath());
            UnitIndex idx = indexer.scan(dep.getArtifactId(), outputs, null,
                    model.resolve(dep.getBasedir() == null ? "" : dep.getBasedir()).toPath(),
                    sourcePrefixOf(dep.getSourceDir(), dep.getBasedir(), "src/main/java/"),
                    sourcePrefixOf(dep.getTestSourceDir(), dep.getBasedir(), "src/test/java/"));
            unitStore.save(idx);
            loadedIndexes.put(dep.getArtifactId(), idx);
        } catch (Exception e) {
            loadedIndexes.remove(dep.getArtifactId());
            try {
                unitStore.delete(dep.getArtifactId());
            } catch (NopIbException deletionFailure) {
                e.addSuppressed(deletionFailure);
            }
            throw new NopIbException("post-maven unit index refresh failed for " + dep.getArtifactId(), e);
        }
    }

    /** all handwritten main sources of a module, repo-relative (mvn-compile set). */
    private List<String> mainSources(IbModule m) {
        if (m.getSourceDir() == null)
            return List.of();
        Path srcRoot = model.resolve(m.getSourceDir()).toPath();
        if (!Files.isDirectory(srcRoot))
            return List.of();
        Path repoRoot = Path.of(model.getRepoRoot()).toAbsolutePath().normalize();
        List<String> out = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(srcRoot)) {
            for (Path f : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                String rel = repoRoot.relativize(f.toAbsolutePath().normalize()).toString()
                        .replace(File.separatorChar, '/');
                // see keepsGenOutOfFastPath: task-owning modules exclude _gen
                // from the whole-module rebuild set; non-task modules include it
                if (keepsGenOutOfFastPath(m) && rel.contains("/_gen/"))
                    continue;
                out.add(rel);
            }
        } catch (IOException e) {
            throw new NopIbException("cannot enumerate sources of " + m.getArtifactId(), e);
        }
        // defect 3: Maven codegen source roots (antlr4 et al) belong to the
        // module's compile source set exactly like src/main/java (mvn
        // add-source-root parity) — without them the whole-module fast-path
        // rebuild cannot satisfy generated-symbol references
        for (Path genJava : generatedJavaFiles(generatedSourceRoots(m))) {
            String rel = Path.of(model.getRepoRoot()).toAbsolutePath().normalize()
                    .relativize(genJava.toAbsolutePath().normalize()).toString()
                    .replace(File.separatorChar, '/');
            if (!out.contains(rel))
                out.add(rel);
        }
        return out;
    }

    private List<String> allSources(IbModule module) {
        List<String> sources = new ArrayList<>(mainSources(module));
        if (module.getTestSourceDir() == null)
            return sources;
        Path root = model.resolve(module.getTestSourceDir()).toPath();
        if (!Files.isDirectory(root))
            return sources;
        Path repoRoot = Path.of(model.getRepoRoot()).toAbsolutePath().normalize();
        try (Stream<Path> stream = Files.walk(root)) {
            for (Path file : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                String rel = repoRoot.relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/');
                if (keepsGenOutOfFastPath(module) && rel.contains("/_gen/"))
                    continue;
                // A .java fixture inside src/<set>/resources is not a compilable
                // source root (Maven never javacs it); including it can inject a
                // duplicate top-level class into the same compilation unit.
                if (isUnderSourceRootResources(rel))
                    continue;
                sources.add(rel);
            }
        } catch (IOException e) {
            throw new NopIbException("cannot enumerate test sources of " + module.getArtifactId(), e);
        }
        return sources;
    }

    /** Rebuild missing products in the requested scope, or the whole reactor. */
    public CompileOutcome buildMissingProducts(CompileOutcome outcome) {
        return buildMissingProducts(outcome, null);
    }

    private CompileOutcome buildMissingProducts(CompileOutcome outcome, Set<String> scope) {
        for (IbModule m : model.getModules()) {
            if (scope != null && !scope.contains(m.getArtifactId()))
                continue;
            if (m.getOutputDir() == null || m.getSourceDir() == null)
                continue;
            if (!Files.isDirectory(model.resolve(m.getSourceDir()).toPath()))
                continue;
            if (Files.isDirectory(model.resolve(m.getOutputDir()).toPath()))
                continue; // sweep criterion: products missing entirely
            if (builtThisRun.contains(m.getArtifactId()))
                continue;
            // ineligible modules (annotation processors etc.) are handled inside
            // buildWholeModule: they skip javac and delegate to Maven directly
            buildWholeModule(m, outcome, false);
            if (outcome.isFallbackRejected())
                return outcome;
        }
        return outcome;
    }

    /** Requested modules plus their reactor dependency closure; null means all. */
    private Set<String> bootstrapScope(PlanResult plan, Set<String> recoverySeeds) {
        Set<String> scope = new HashSet<>(plan.getCompileFiles().keySet());
        if (scope.isEmpty())
            scope.addAll(plan.getCompileModules());
        scope.addAll(recoverySeeds);
        if (scope.isEmpty())
            return null;
        addUpstreamClosure(scope);
        return scope;
    }

    private void addUpstreamClosure(Set<String> scope) {
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>(scope);
        while (!queue.isEmpty()) {
            IbModule module = model.module(queue.removeFirst());
            if (module == null)
                continue;
            for (IbModule.DepEdge edge : module.getDependencies()) {
                for (IbModule candidate : modulesByGa().getOrDefault(edge.getGa(), List.of())) {
                    if (scope.add(candidate.getArtifactId()))
                        queue.addLast(candidate.getArtifactId());
                }
            }
        }
    }

    /**
     * 2026-12-05 缺陷修复（defect ①，loop-killer）：全生命周期 Maven 委派成功即满足
     * pending intent——计划级 fallback（CompileCommand/TestCommand）不走执行器的
     * {@code clearPendingModules()} 成功路径，委托成功后必须显式清除，否则
     * {@code pendingRecovery} 恒真、后续所有 test 命令卡死在
     * "pending compile recovery remains incomplete"（12-05 现场实录：一次
     * pom-change 全 reactor 冷路径委派成功后，88 模块 pending 文件永不消退）。
     */
    public static void clearPendingCompileImpact(Path repoRoot) {
        try {
            Files.deleteIfExists(repoRoot.resolve(".nop-ib").resolve("pending-compile-impact.json"));
        } catch (IOException e) {
            throw new NopIbException("cannot clear pending compile impact after Maven delegation", e);
        }
    }

    private Path pendingFile() {
        return Path.of(model.getRepoRoot()).resolve(".nop-ib").resolve("pending-compile-impact.json");
    }

    /**
     * IB-FIX-10 (2026-12-06): a pending-impact file older than this TTL is stale —
     * discarded (clean recompute) instead of seeding a conservative propagation.
     * Default 24h; overridable with {@code nop.ib.pendingImpactTtlMillis}.
     */
    static final long DEFAULT_PENDING_IMPACT_TTL_MILLIS = 24 * 60 * 60 * 1000L;

    static long pendingImpactTtlMillis() {
        long v = Long.getLong("nop.ib.pendingImpactTtlMillis", DEFAULT_PENDING_IMPACT_TTL_MILLIS);
        return v > 0 ? v : DEFAULT_PENDING_IMPACT_TTL_MILLIS;
    }

    private Set<String> readPendingModules() {
        Path file = pendingFile();
        if (Files.notExists(file))
            return Set.of();
        if (!Files.isRegularFile(file))
            throw new NopIbException("pending compile impact is not a readable file: " + file);
        try {
            Map<String, Object> data = io.nop.ib.json.JsonIn.readAsMap(Files.readString(file, StandardCharsets.UTF_8));
            Object value = data.get("modules");
            if (!"1".equals(String.valueOf(data.get("formatVersion"))) || !(value instanceof List<?> list))
                throw new IllegalArgumentException("invalid pending impact format");
            // IB-FIX-10: TTL — one crashed run used to poison all successors: the
            // file was only cleared on success, so a stale (or even untimestamped,
            // i.e. pre-TTL-format) entry forced conservative full-rebuild propagation
            // forever and any propagation failure re-trusted the poisoned closure.
            // Entries older than nop.ib.pendingImpactTtlMillis (default 24h) are
            // DISCARDED — the next build recomputes impact from actual changes
            // instead of inheriting a day-old intent.
            Object ts = data.get("writtenAt");
            long writtenAt = ts instanceof Number n ? n.longValue()
                    : parseEpochMillis(String.valueOf(ts));
            // writtenAt <= 0 = legacy pre-TTL format: age is unknowable, so the
            // entry stays honored (existing pins write this shape); it is cleared
            // on the next success and `model index`/`clean` are explicit resets.
            if (writtenAt > 0L) {
                long age = System.currentTimeMillis() - writtenAt;
                if (age > pendingImpactTtlMillis()) {
                    discardPendingFile(file, "age "
                            + TimeUnit.MILLISECONDS.toHours(Math.max(0, age)) + "h exceeds TTL");
                    return Set.of();
                }
            }
            Set<String> modules = new HashSet<>();
            for (Object item : list) {
                if (!(item instanceof String id) || model.module(id) == null)
                    throw new IllegalArgumentException("unknown pending module: " + item);
                modules.add(id);
            }
            if (modules.isEmpty())
                throw new IllegalArgumentException("empty pending impact");
            return modules;
        } catch (IOException e) {
            throw new NopIbException("cannot read pending compile impact", e);
        } catch (RuntimeException e) {
            // Corrupt or obsolete state cannot justify narrowing. Rebuild the
            // complete reactor on recovery rather than trusting partial facts.
            Set<String> all = new HashSet<>();
            for (IbModule module : model.getModules())
                all.add(module.getArtifactId());
            return all;
        }
    }

    /** Legacy formats carried no {@code writtenAt}; accept bare epoch-millis strings. */
    private static long parseEpochMillis(String raw) {
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** IB-FIX-10: best-effort removal of a stale pending file so it cannot re-poison. */
    private static void discardPendingFile(Path file, String reason) {
        try {
            Files.deleteIfExists(file);
            System.err.println("[nop-ib] discarded stale pending-compile-impact.json ("
                    + reason + ") — clean impact recompute");
        } catch (IOException ignored) {
            // unreadable/unremovable: the TTL check fires again on the next run
        }
    }

    private void writePendingModules() {
        if (pendingModules.isEmpty())
            return;
        Path file = pendingFile();
        try {
            Map<String, Object> data = new java.util.LinkedHashMap<>();
            data.put("formatVersion", "1");
            // IB-FIX-10: the TTL consumer — a crash here can no longer leave a
            // half-trusted marker forever (write is atomic via AtomicFiles; the
            // timestamp bounds how long any state survives a poisoned run)
            data.put("writtenAt", System.currentTimeMillis());
            data.put("modules", new ArrayList<>(new java.util.TreeSet<>(pendingModules)));
            io.nop.ib.util.AtomicFiles.writeString(file, io.nop.ib.json.JsonOut.write(data));
        } catch (IOException e) {
            throw new NopIbException("cannot persist pending compile impact before building", e);
        }
    }

    private void clearPendingModules() {
        try {
            Files.deleteIfExists(pendingFile());
            pendingModules.clear();
        } catch (IOException e) {
            throw new NopIbException("cannot clear pending compile impact after successful build", e);
        }
    }

    private static int parseRelease(String release) {
        if (release != null && !release.isBlank()) {
            try {
                return Integer.parseInt(release.trim());
            } catch (NumberFormatException ignored) {
                // non-numeric release (e.g. a version range): fall through
            }
        }
        return Runtime.version().feature();
    }

    /** Top-level name + prefix sweep: nested Foo$* classes and synthesized products (I4). */
    /**
     * 2026-11-27 orphan sweep: delete .class products in the output tree whose
     * top-level source no longer exists in any declared source root of the
     * module. Conservative: a class is kept whenever its top-level source
     * resolves (nested classes strip at the first '$'; module-info skipped;
     * only .class files are considered — resources are never touched).
     */
    private void deleteOrphanClassProducts(Path outputDir, IbModule module,
                                           boolean testCompile, CompileOutcome outcome) {
        if (!Files.isDirectory(outputDir))
            return;
        List<Path> sourceRoots = new ArrayList<>();
        if (module.getSourceDir() != null) {
            Path root = model.resolve(module.getSourceDir()).toPath();
            if (Files.isDirectory(root))
                sourceRoots.add(root);
        }
        for (String extra : module.getAdditionalSourceDirs()) {
            Path root = model.resolve(extra).toPath();
            if (Files.isDirectory(root))
                sourceRoots.add(root);
        }
        if (testCompile) {
            if (module.getTestSourceDir() != null) {
                Path root = model.resolve(module.getTestSourceDir()).toPath();
                if (Files.isDirectory(root))
                    sourceRoots.add(root);
            }
            for (String extra : module.getAdditionalTestSourceDirs()) {
                Path root = model.resolve(extra).toPath();
                if (Files.isDirectory(root))
                    sourceRoots.add(root);
            }
        }
        List<Path> genRoots = generatedSourceRoots(module);
        for (Path genRoot : genRoots) {
            if (Files.isDirectory(genRoot))
                sourceRoots.add(genRoot);
        }
        // DF-11 (CORE-02): if a module declares build-helper/codegen plugins but
        // no extra or generated roots were discovered, skip orphan deletion
        // conservatively rather than deleting classes from unknown source roots.
        if (moduleDeclaresCodegen(module)
                && genRoots.isEmpty()
                && module.getAdditionalSourceDirs().isEmpty()
                && module.getAdditionalTestSourceDirs().isEmpty()) {
            return;
        }
        if (sourceRoots.isEmpty())
            return; // no roots to resolve against — nothing provably orphaned
        // 2026-12-04 belt-and-suspenders (Cobol85* deletion defect): generated
        // products are owned by the codegen plugin, never by this sweep — skip
        // any top-level class whose source exists under target/generated-sources,
        // independent of source-root resolution above.
        Set<String> generatedTopLevels = moduleDeclaresCodegen(module)
                ? generatedTopLevelNames(module)
                : Set.of();
        try (Stream<Path> stream = Files.walk(outputDir)) {
            for (Path classFile : stream.filter(p -> p.getFileName().toString()
                    .endsWith(".class")).toList()) {
                String name = classFile.getFileName().toString();
                if (name.equals("module-info.class") || name.equals("package-info.class")
                        && !isOrphanPackageInfo(classFile, outputDir, sourceRoots))
                    continue;
                String rel = outputDir.relativize(classFile).toString().replace('\\', '/');
                String binary = rel.substring(0, rel.length() - ".class".length())
                        .replace('/', '.');
                String topLevel = binary.contains("$")
                        ? binary.substring(0, binary.indexOf('$')) : binary;
                if (sourcePresent(sourceRoots, topLevel))
                    continue;
                if (generatedTopLevels.contains(topLevel)
                        || generatedTopLevels.contains(binary))
                    continue;
                try {
                    if (Files.deleteIfExists(classFile))
                        outcome.addDeleted(classFile.toString());
                } catch (IOException e) {
                    throw new NopIbException("failed to delete orphan class " + classFile, e);
                }
            }
        } catch (IOException e) {
            throw new NopIbException("failed to sweep orphan classes under " + outputDir, e);
        }
    }

    /** package-info.class is orphaned only when its package directory has no source at all. */
    private boolean isOrphanPackageInfo(Path classFile, Path outputDir, List<Path> sourceRoots) {
        String rel = outputDir.relativize(classFile).toString().replace('\\', '/');
        String pkgPath = rel.substring(0, rel.length() - "/package-info.class".length());
        for (Path root : sourceRoots) {
            if (Files.isDirectory(root.resolve(pkgPath)))
                return false;
        }
        return true;
    }

    private boolean sourcePresent(List<Path> sourceRoots, String topLevelBinary) {
        String rel = topLevelBinary.replace('.', '/') + ".java";
        for (Path root : sourceRoots) {
            if (Files.isRegularFile(root.resolve(rel)))
                return true;
        }
        return false;
    }

    private void deleteClassProducts(Path outputDir, String className, CompileOutcome outcome) {
        String rel = className.replace('.', '/') + ".class";
        Path classFile = outputDir.resolve(rel);
        try {
            if (Files.deleteIfExists(classFile))
                outcome.addDeleted(classFile.toString());
        } catch (IOException e) {
            throw new NopIbException("failed to delete stale class " + classFile, e);
        }
        Path dir = classFile.getParent();
        if (dir != null && Files.isDirectory(dir)) {
            String base = className.substring(className.lastIndexOf('.') + 1);
            String prefix = base + "$";
            try (Stream<Path> stream = Files.list(dir)) {
                for (Path p : stream.toList()) {
                    String name = p.getFileName().toString();
                    if (name.startsWith(prefix) && name.endsWith(".class")
                            && Files.deleteIfExists(p))
                        outcome.addDeleted(p.toString());
                }
            } catch (IOException e) {
                throw new NopIbException("failed to sweep stale classes under " + dir, e);
            }
        }
    }

    private UnitIndex loadIndex(String moduleId) {
        if (loadedIndexes.containsKey(moduleId))
            return loadedIndexes.get(moduleId);
        UnitIndex idx = unitStore.loadOrNullOnFormatMismatch(moduleId);
        if (idx != null)
            loadedIndexes.put(moduleId, idx);
        return idx;
    }

    public static final class CompileOutcome {
        private boolean success = true;
        private String failedModule;
        private final List<String> compiledModules = new ArrayList<>();
        private final Map<String, int[]> stats = new TreeMap<>();
        private final List<String> deletedFiles = new ArrayList<>();
        /** stale modules not rebuilt because not fast-path eligible (report-only) */
        private List<String> staleNotRebuilt = List.of();
        /** integrity-sweep modules whose rebuild FAILED (report-only; non-fatal) */
        private final List<String> rebuildFailed = new ArrayList<>();
        /** modules rebuilt via Maven delegation (fast path cannot own them) */
        private final List<String> mavenRebuilt = new ArrayList<>();
        /** resources copied by the out-of-sync reconcile pass (report-only) */
        private int resourceReconciled = 0;
        /** reconcile copy failures (report-only, non-fatal) */
        private int resourceReconcileFailed = 0;
        private final List<String> conservativeReasons = new ArrayList<>();
        private final Map<String, Set<String>> compiledFiles = new HashMap<>();
        private String fallbackReason;
        private boolean fallbackRejected;

        public boolean isSuccess() {
            return success;
        }

        public String getFallbackReason() {
            return fallbackReason;
        }

        public boolean isFallbackRejected() {
            return fallbackRejected;
        }

        private void recordFallback(String reason) {
            if (fallbackReason == null)
                fallbackReason = reason;
        }

        private void rejectFallback(String module, String reason) {
            recordFallback(reason);
            fallbackRejected = true;
            failModule(module);
        }

        public java.util.Optional<String> getFailedModule() {
            return java.util.Optional.ofNullable(failedModule);
        }

        public void failModule(String module) {
            this.success = false;
            this.failedModule = module;
        }

        public void addCompiledModule(String module, int files, int abiChanged) {
            if (!compiledModules.contains(module))
                compiledModules.add(module);
            stats.put(module, new int[]{files, abiChanged});
        }

        private void addCompiledFiles(String module, List<File> files, int abiChanged) {
            Set<String> unique = compiledFiles.computeIfAbsent(module, ignored -> new HashSet<>());
            for (File file : files)
                unique.add(file.toPath().toAbsolutePath().normalize().toString());
            addCompiledModule(module, unique.size(), abiChanged);
        }

        public void addDeleted(String file) {
            deletedFiles.add(file);
        }

        public void markStaleNotRebuilt(List<String> modules) {
            this.staleNotRebuilt = List.copyOf(modules);
        }

        /** records a non-fatal sweep rebuild failure; keeps success untouched. */
        public void rebuildFailed(String module) {
            rebuildFailed.add(module);
        }

        /** clears the failure flag after a non-fatal (sweep) failure was recorded. */
        public void clearFailure() {
            this.success = true;
            this.failedModule = null;
        }

        public List<String> getRebuildFailed() {
            return rebuildFailed;
        }

        public void addMavenRebuilt(String module) {
            mavenRebuilt.add(module);
        }

        public List<String> getMavenRebuilt() {
            return mavenRebuilt;
        }

        public List<String> getCompiledModules() {
            return compiledModules;
        }

        public Map<String, int[]> getStats() {
            return stats;
        }

        public List<String> getDeletedFiles() {
            return deletedFiles;
        }

        public void setResourceReconciled(int n) {
            this.resourceReconciled = n;
        }

        public void setResourceReconcileFailed(int n) {
            this.resourceReconcileFailed = n;
        }

        public int getResourceReconcileFailed() {
            return resourceReconcileFailed;
        }

        public void addConservativeReason(String reason) {
            conservativeReasons.add(reason);
        }

        public List<String> getConservativeReasons() {
            return List.copyOf(conservativeReasons);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new TreeMap<>();
            m.put("success", success);
            m.put("failedModule", failedModule);
            m.put("compiledModules", compiledModules);
            Map<String, Object> st = new TreeMap<>();
            stats.forEach((k, v) -> st.put(k, Map.of("files", v[0], "abiChanged", v[1])));
            m.put("stats", st);
            m.put("deleted", deletedFiles);
            if (resourceReconciled > 0 || resourceReconcileFailed > 0) {
                m.put("resourcesReconciled", java.util.Map.of("copied", resourceReconciled,
                        "failed", resourceReconcileFailed));
            }
            if (!staleNotRebuilt.isEmpty())
                m.put("staleNotRebuilt", staleNotRebuilt);
            if (!rebuildFailed.isEmpty())
                m.put("rebuildFailed", rebuildFailed);
            if (!mavenRebuilt.isEmpty())
                m.put("mavenRebuilt", mavenRebuilt);
            if (!conservativeReasons.isEmpty())
                m.put("conservativeReasons", conservativeReasons);
            return m;
        }
    }
}
