package io.nop.ib.scope;

import io.nop.ib.index.ClassInfo;
import io.nop.ib.index.UnitIndex;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * Scope computation over Maven's coarse filter plus the bytecode class graph
 * (design 05 §6.3/§6.4/§6.5). Every fallback signal is explicit and carries a
 * reason; no pruning happens when the model or the index for a module is missing
 * (I6: recall has no upper bound on missing data — full scope, never partial).
 *
 * <p>Wave 1 is read-only prediction: the ABI question for changed sources cannot
 * be answered before compilation, so cross-module candidates are reported as a
 * safe superset ({@code abiPredictionPrecise=false}). The compile executor
 * (Wave 2) recomputes precise ABI diffusion after recompiling.
 */
public final class ScopePlanner {
    /** beyond this many selected test classes a plan is flagged wideImpact (report-only) */
    private static final int WIDE_IMPACT_TEST_THRESHOLD = 2000;

    private final IbModel model;
    private final ModuleGraph graph;
    private final Function<String, UnitIndex> indexLoader;
    /** wave 12 (design 08 IB-T5): per-module declared task set; null in legacy direct construction */
    private final Function<String, java.util.List<io.nop.ib.tasks.TaskConfig>> taskLoader;
    /**
     * plan-35 owner scan caches: the scan runs per GEN_OR_MODEL-changed module
     * over every owner × task × glob; walkBase resolution is pure (owner dir +
     * glob → base path) so caching it keeps the whole scan at one walkBase per
     * distinct (owner, glob) instead of one per (changed path × owner × glob).
     */
    private final Map<String, Path> walkBaseCache = new HashMap<>();
    private io.nop.ib.tasks.TaskRunner taskRunner;

    public ScopePlanner(IbModel model, ModuleGraph graph, Function<String, UnitIndex> indexLoader) {
        this(model, graph, indexLoader, null);
    }

    public ScopePlanner(IbModel model, ModuleGraph graph, Function<String, UnitIndex> indexLoader,
                        Function<String, java.util.List<io.nop.ib.tasks.TaskConfig>> taskLoader) {
        this.model = model;
        this.graph = graph;
        this.indexLoader = indexLoader;
        this.taskLoader = taskLoader;
    }

    /** the module declares a before-compile task (wave 12 fallback suppression gate) */
    private boolean ownsBeforeCompileTask(String moduleId) {
        if (taskLoader == null)
            return false;
        for (io.nop.ib.tasks.TaskConfig t : taskLoader.apply(moduleId))
            if ("before-compile".equals(t.trigger))
                return true;
        return false;
    }

    /**
     * plan 35: finds a module whose before-compile task input globs cover any
     * GEN_OR_MODEL changed path of {@code moduleId} (paths may live outside the
     * owner basedir — e.g. an aggregator's model dir). Returns the owner's
     * artifactId, or null when no declared task covers the change.
     */
    private java.util.List<String> taskOwnersCovering(String moduleId, ModuleChanges changes) {
        java.util.List<String> owners = new ArrayList<>();
        if (taskLoader == null)
            return owners;
        List<String> modelPaths = changes.pathsOf(moduleId, ChangeClassifier.Kind.GEN_OR_MODEL);
        if (modelPaths.isEmpty())
            return owners;
        io.nop.ib.tasks.TaskRunner runnerHelper = taskRunner;
        if (runnerHelper == null) {
            runnerHelper = new io.nop.ib.tasks.TaskRunner(model, repoRoot());
            taskRunner = runnerHelper;
        }
        Path repo = java.nio.file.Path.of(model.getRepoRoot()).toAbsolutePath().normalize();
        // resolve each changed path once, up front — it is invariant across owners
        java.util.List<Path> changedAbsPaths = new java.util.ArrayList<>(modelPaths.size());
        for (String changed : modelPaths)
            changedAbsPaths.add(repo.resolve(changed).normalize());
        for (IbModule owner : model.getModules()) {
            java.nio.file.Path ownerDir = repo.resolve(owner.getBasedir() == null ? "" : owner.getBasedir())
                    .normalize();
            boolean ownerMatched = false;
            for (io.nop.ib.tasks.TaskConfig t : taskLoader.apply(owner.getArtifactId())) {
                if (!"before-compile".equals(t.trigger))
                    continue;
                for (Path changedAbs : changedAbsPaths) {
                    for (String glob : t.inputs) {
                        String cacheKey = owner.getArtifactId() + '\u0000' + glob;
                        Path base;
                        if (walkBaseCache.containsKey(cacheKey)) {
                            base = walkBaseCache.get(cacheKey); // may be null: escaping glob
                        } else {
                            try {
                                base = runnerHelper.walkBase(ownerDir, glob).toAbsolutePath().normalize();
                            } catch (Exception e) {
                                base = null; // escaping glob: not a covering input
                            }
                            walkBaseCache.put(cacheKey, base);
                        }
                        if (base != null && changedAbs.startsWith(base)) {
                            if (!owners.contains(owner.getArtifactId())) {
                                owners.add(owner.getArtifactId());
                            }
                            ownerMatched = true;
                            break;
                        }
                    }
                    if (ownerMatched)
                        break;
                }
                if (ownerMatched)
                    break;
            }
        }
        return owners;
    }

    private java.nio.file.Path repoRoot() {
        return java.nio.file.Path.of(model.getRepoRoot());
    }

    private boolean ownsDeclaredTasks(IbModule module) {
        if (taskLoader == null || module == null)
            return false;
        return !taskLoader.apply(module.getArtifactId()).isEmpty();
    }

    public ModuleChanges classifyAll(List<String> changedPaths) {
        ModuleChanges changes = new ModuleChanges();
        for (String relPath : changedPaths) {
            // canonical '/' form: Windows callers leak '\' via Path.toString and
            // BOTH module attribution and the startsWith dir classifiers below
            // are '/'-based (plan 2609 follow-up: backslash paths misrouted a
            // whole module to "outside reactor" → forced Maven fallback)
            String norm = relPath.replace('\\', '/');
            IbModule module = model.moduleForPath(norm);
            ChangeClassifier.Kind kind;
            if (module == null) {
                kind = ChangeClassifier.Kind.OTHER;
            } else {
                kind = classifyWithin(norm, module);
            }
            changes.add(module != null ? module.getArtifactId() : null, kind, relPath);
        }
        return changes;
    }

    private ChangeClassifier.Kind classifyWithin(String relPath, IbModule module) {
        boolean inTestSrc = inAny(relPath, module.getTestSourceDir() == null
                ? List.of() : List.of(module.getTestSourceDir()))
                || inAny(relPath, module.getAdditionalTestSourceDirs());
        boolean inMainSrc = inAny(relPath, module.getSourceDir() == null
                ? List.of() : List.of(module.getSourceDir()))
                || inAny(relPath, module.getAdditionalSourceDirs());
        boolean inTestRes = inAny(relPath, module.getTestResourceDirs());
        boolean inMainRes = inAny(relPath, module.getResourceDirs());
        // plan 2602 companion: task ownership routes the module's _gen java to
        // GEN_OR_MODEL (task rerun + Maven parity) instead of treating it as a
        // plain source (TestGenProductFastPath pin)
        return new ChangeClassifier().classify(relPath, inMainSrc, inTestSrc, inMainRes, inTestRes,
                ownsBeforeCompileTask(module.getArtifactId()));
    }

    private boolean inAny(String relPath, List<String> dirs) {
        if (dirs == null)
            return false;
        for (String dir : dirs) {
            if (relPath.startsWith(dir + "/"))
                return true;
        }
        return false;
    }

    /**
     * Full plan. Enforces the fallback matrix (§6.5) before any narrowing, and the
     * "no model = no pruning" rule via {@code requireModelFresh} (null = fresh).
     */
    public PlanResult plan(List<String> changedPaths, String staleModelReason, boolean allowPartial) {
        PlanResult plan = new PlanResult();
        plan.setChanged(changedPaths);

        if (staleModelReason != null) {
            plan.setFallbackReason("model-stale: " + staleModelReason);
            plan.warn("模型过期，全部快路径结论无效（硬约束 2：模型过期即全量）");
            return plan;
        }

        ModuleChanges changes = classifyAll(changedPaths);
        // wave6 audit F5 (revised): a source change OUTSIDE any reactor module
        // means the model cannot see that code (brand-new module, or non-reactor
        // tree). Warn-only let a new module's tests silently drop out of the
        // selection — the exact fake-green shape. Java/aspect sources force the
        // Maven fallback (mvn's reactor is the only authority for unseen code);
        // non-source files (docs, scripts) stay warn-only.
        for (String outside : changes.outsideModules()) {
            if (outside.endsWith(".java")) {
                plan.setFallbackReason("source change outside reactor modules: " + outside
                        + " (possible new module — model has no facts for it)");
                plan.warn("change outside reactor modules: " + outside);
            }
        }

        Set<String> changedModuleIds = new TreeSet<>();
        for (Map.Entry<String, List<String>> e : changes.all().entrySet()) {
            String moduleId = e.getKey().substring(0, e.getKey().indexOf('#'));
            changedModuleIds.add(moduleId);
        }

        // ---- fallback matrix (§6.5), evaluated per changed module
        boolean anyPomChange = false;
        // Snapshot: the loop seeds task-owning modules into changedModuleIds
        // (model-file coverage, plan 35), which must not mutate the live TreeSet
        // being iterated (ConcurrentModificationException on nop-code.orm.xml).
        for (String moduleId : new ArrayList<>(changedModuleIds)) {
            IbModule module = model.module(moduleId);
            if (module == null)
                continue;
            String level = capabilityLevel(module);

            if (changes.hasAny(moduleId, ChangeClassifier.Kind.POM)) {
                anyPomChange = true;
                continue;
            }
            if (changes.hasAny(moduleId, ChangeClassifier.Kind.GEN_OR_MODEL)
                    && !"L0".equals(level)
                    && !ownsBeforeCompileTask(moduleId)) {
                // plan 35: a model file may live in an aggregator-less owner (e.g.
                // nop-code/model/nop-code.orm.xml maps to the packaging-pom module)
                // while the codegen task that consumes it is declared on another
                // module. If some module's before-compile task INPUT covers the
                // changed path, that module owns the generation — suppress the
                // whole-build Maven fallback and seed the owner into the change set
                // so its tasks run and the compile closure includes it.
                java.util.List<String> coveringOwners = taskOwnersCovering(moduleId, changes);
                if (!coveringOwners.isEmpty()) {
                    // seed every covering owner so ALL their tasks run and the
                    // compile closure includes their downstream generated modules
                    changedModuleIds.addAll(coveringOwners);
                } else {
                    // L1 generated-product/model change, L2/L3 any model change -> Maven.
                    // wave 12 (design 08): a module that declares a before-compile task
                    // owns its generation — the change is handled by the task execution
                    // path in compile, NOT by a whole-build Maven fallback.
                    plan.setFallbackReason("fallback-maven module " + moduleId
                            + ": xlang model/template change in " + level + " module (design 01 §七)");
                }
            }
            if (changes.hasAny(moduleId, ChangeClassifier.Kind.MAIN_JAVA)) {
                switch (level) {
                    case "L2" -> plan.setFallbackReason("fallback-maven module " + moduleId
                            + ": L2 annotation processor module (§6.5)");
                    case "L3" -> plan.setFallbackReason("fallback-maven module " + moduleId
                            + ": L3 AOP/special module (§6.5)");
                    default -> {
                        // L0/L1 handwritten source: fast path eligible
                    }
                }
            }
        }

        // ---- coarse module sets (§6.1)
        List<String> compileModules;
        List<String> testModules;
        if (anyPomChange) {
            compileModules = graph.pomPropagation(changedModuleIds);
            testModules = new ArrayList<>(compileModules);
            if (plan.getFallbackReason() == null)
                plan.setFallbackReason("pom-change: cold path re-export + affected modules delegated to Maven");
        } else {
            compileModules = graph.reverseClosure(changedModuleIds);
            testModules = new ArrayList<>(compileModules);
        }
        plan.setCompileModules(compileModules);

        // ---- wave 11 item 8: modules with unresolved dependency facts never
        // take the fast path (fail-safe: their dependency closure is not
        // trustworthy) — Maven fallback with a reason naming each such module.
        // A changed degraded module is in its own closure, so this covers both
        // "changed degraded module" and "degraded module pulled into scope".
        //
        // 2026-11-25 (nop-stream graph-ir work): only a module that will itself
        // be COMPILED needs trustworthy dependency facts. An upstream module
        // that is merely carried in the -am closure (unchanged, its classes come
        // from target/ or the reactor install) does not: its own dependency
        // closure never feeds this plan's classpath. Falling back for such a
        // module turned one test request into a full-reactor Maven run.
        for (String moduleId : compileModules) {
            IbModule module = model.module(moduleId);
            // compileFiles are populated later (see the per-module pass below),
            // so this test relies on changedModuleIds only: a module is compiled
            // precisely when its own sources changed.
            boolean inCompileScope = changedModuleIds.contains(moduleId);
            if (module != null && !hasStandardSourceRoots(module))
                plan.setFallbackReason("fallback-maven module " + moduleId
                        + ": custom source roots require Maven until index and test discovery support them");
            if (module != null && module.isDepsUnresolved() && inCompileScope)
                plan.setFallbackReason("fallback-maven module " + moduleId
                        + ": dependency facts unresolved at refresh (depsUnresolved)"
                        + " — dependency closure not trustworthy, Maven fallback");
            if (module != null && module.isDepsUnresolved() && !inCompileScope)
                plan.warn("depsUnresolved module " + moduleId
                        + " is upstream-only in this plan (not compiled) — fast path kept");
            // 2026-11-20 (nop-rg-vector defect): compilerArgs the fast path cannot
            // mirror (--add-modules jdk.incubator.vector etc.) — silently omitting
            // them makes packages invisible and the compile goes red; fail-safe to
            // Maven instead, reason names the module.
            if (module != null && module.hasUnsupportedCompilerArgs() && inCompileScope)
                plan.setFallbackReason("fallback-maven module " + moduleId
                        + ": compilerArgs not mirrorable by fast path (--add-modules etc.)"
                        + " — Maven fallback");
            if (module != null && module.isResourceFilteringUnsupported() && inCompileScope
                    && hasChangedResourceInModule(changedPaths, module))
                plan.setFallbackReason("fallback-maven module " + moduleId
                        + ": Maven resource <filtering>true</filtering> not replicated by raw ResourceSync"
                        + " — Maven fallback");
        }

        // ---- per-module compile files (changed handwritten sources)
        for (String moduleId : changedModuleIds) {
            IbModule module = model.module(moduleId);
            if (module == null)
                continue;
            List<String> files = new ArrayList<>(changes.pathsOf(moduleId, ChangeClassifier.Kind.MAIN_JAVA));
            files.addAll(changes.pathsOf(moduleId, ChangeClassifier.Kind.TEST_JAVA));
            if (!files.isEmpty())
                plan.getCompileFiles().put(moduleId, files);
        }

        // ---- changed classes used by the test-selection pass
        Set<String> changedClasses = new HashSet<>();
        for (Map.Entry<String, List<String>> e : plan.getCompileFiles().entrySet()) {
            UnitIndex index = indexLoader.apply(e.getKey());
            if (index == null) {
                plan.warn("indexMissing module " + e.getKey()
                        + " — downstream prediction degraded to coarse closure");
                continue;
            }
            for (String source : e.getValue()) {
                String rel = moduleRelativeSource(e.getKey(), source);
                changedClasses.addAll(index.classesOfSource(rel));
            }
        }
        Set<String> downstream = new TreeSet<>();
        if (!plan.getCompileFiles().isEmpty()) {
            // Before compilation the changed ABI and transitive class impacts
            // are unknown. Direct references alone miss indirect dependents and
            // classes absent from an old index, so expose the module closure as
            // the conservative prediction.
            for (String moduleId : compileModules) {
                if (!changedModuleIds.contains(moduleId))
                    downstream.add(moduleId);
            }
            plan.setDownstreamCandidates(new ArrayList<>(downstream));
        }

        // ---- test selection (§6.4) + widening (§6.5)
        for (String moduleId : testModules) {
            IbModule module = model.module(moduleId);
            if (module == null)
                continue;
            if (isWidenedModule(moduleId, changes, changedModuleIds, testModules)) {
                plan.addFullTestModule(moduleId);
                continue;
            }
            UnitIndex index = indexLoader.apply(moduleId);
            if (index == null) {
                plan.addFullTestModule(moduleId);
                plan.warn("indexMissing module " + moduleId + " — full module tests (I6)");
                continue;
            }
            // surefire include-pattern parity (defect 14): the selection seed is
            // the dispatch surface — classes Maven would not execute must not
            // enter the selected set (they fail standalone and poison modules)
            List<String> selected = io.nop.ib.junit.SurefireClassFilter.filter(
                    selectTests(moduleId, index, changedClasses), module);
            if (!selected.isEmpty())
                plan.addSelectedTests(moduleId, selected);
        }

        int totalSelected = 0;
        for (List<String> l : plan.getSelectedTests().values())
            totalSelected += l.size();
        if (totalSelected > WIDE_IMPACT_TEST_THRESHOLD) {
            plan.setWideImpact(true);
            plan.warn("wideImpact: " + totalSelected + " test classes selected (report-only)");
        }
        plan.setPartial(allowPartial && plan.requiresMavenFallback());
        if (plan.requiresMavenFallback() && !allowPartial) {
            plan.warn("fallback required; default policy is full Maven delegation "
                    + "(--allow-partial overrides, exit code 6)");
        }
        return plan;
    }

    /** The current class index infers origins only for Maven's conventional roots. */
    public static boolean hasStandardSourceRoots(IbModule module) {
        String base = normalizeSourceRoot(module.getBasedir());
        String prefix = base.isEmpty() ? "" : base + "/";
        String main = normalizeSourceRoot(module.getSourceDir());
        String test = normalizeSourceRoot(module.getTestSourceDir());
        return (main.isEmpty() || main.equals(prefix + "src/main/java"))
                && (test.isEmpty() || test.equals(prefix + "src/test/java"));
    }

    private static String normalizeSourceRoot(String path) {
        if (path == null)
            return "";
        String normalized = path.replace('\\', '/');
        while (normalized.startsWith("./"))
            normalized = normalized.substring(2);
        while (normalized.endsWith("/"))
            normalized = normalized.substring(0, normalized.length() - 1);
        return ".".equals(normalized) ? "" : normalized;
    }

    /** §6.5 widening: config resources, test data, model/template, test-source changes. */
    private boolean isWidenedModule(String moduleId, ModuleChanges changes,
                                    Set<String> changedModuleIds, List<String> testModules) {
        if (changes.hasAny(moduleId, ChangeClassifier.Kind.CONFIG_RESOURCE)
                || changes.hasAny(moduleId, ChangeClassifier.Kind.TEST_DATA)
                || changes.hasAny(moduleId, ChangeClassifier.Kind.TEST_JAVA)
                || changes.hasAny(moduleId, ChangeClassifier.Kind.MAIN_RESOURCE)
                || changes.hasAny(moduleId, ChangeClassifier.Kind.TEST_RESOURCE))
            return true;
        // cross-module widening (DF-02): model/test-data change anywhere in the
        // coarse set widens every candidate module; upstream main source or
        // main/config resource changes conservatively widen downstream consumer
        // modules because bytecode refs cannot observe reflection/SPI/IoC dynamic
        // dependencies or transitive cross-module call chains.
        for (String changedModule : changedModuleIds) {
            if (changes.hasAny(changedModule, ChangeClassifier.Kind.GEN_OR_MODEL)
                    || changes.hasAny(changedModule, ChangeClassifier.Kind.TEST_DATA)) {
                // audit IB-A-005 cleanup (plan 2602): the sole caller iterates
                // testModules, so the contains() check is always true — removed
                return true;
            }
            if (!changedModule.equals(moduleId)
                    && (changes.hasAny(changedModule, ChangeClassifier.Kind.MAIN_JAVA)
                    || changes.hasAny(changedModule, ChangeClassifier.Kind.MAIN_RESOURCE)
                    || changes.hasAny(changedModule, ChangeClassifier.Kind.CONFIG_RESOURCE))) {
                return true;
            }
        }
        return false;
    }

    private boolean hasChangedResourceInModule(List<String> changedPaths, IbModule module) {
        if (changedPaths == null || changedPaths.isEmpty())
            return false;
        for (String raw : changedPaths) {
            if (raw == null)
                continue;
            String norm = raw.replace('\\', '/');
            if (inAny(norm, module.getResourceDirs()) || inAny(norm, module.getTestResourceDirs()))
                return true;
        }
        return false;
    }

    /** forward closure from test classes over the module's class graph. */
    List<String> selectTests(UnitIndex index, Set<String> changedClasses) {
        return selectTests(index.getModuleArtifactId(), index, changedClasses);
    }

    /**
     * Test selection over the module's class graph, augmented with polymorphic
     * reactor supertype/interface edges (design 05 §6.4, test selection ONLY —
     * never used for compile propagation). Covers IoC/DI tests that reference an
     * interface or abstract base class while the implementation body changed.
     */
    List<String> selectTests(String moduleId, UnitIndex index, Set<String> changedClasses) {
        if (changedClasses.isEmpty())
            return List.of();
        Set<String> effectiveChanged = expandPolymorphicTriggers(moduleId, index, changedClasses);
        List<String> selected = new ArrayList<>();
        for (ClassInfo test : index.testClasses()) {
            if (forwardClosureHits(index, test, effectiveChanged))
                selected.add(test.getClassName());
        }
        return selected;
    }

    /**
     * Expands changed classes upward along {@code superName} and {@code interfaces}
     * across the module and its transitive upstream reactor indexes (cycle-safe
     * multi-hop BFS). Non-reactor JDK/third-party marker types (e.g. Serializable)
     * are filtered out automatically; when an upstream reactor module lacks a unit
     * index, non-JDK supertypes are conservatively included (fail-safe).
     */
    private Set<String> expandPolymorphicTriggers(String moduleId, UnitIndex ownIndex,
                                                  Set<String> changedClasses) {
        Map<String, ClassInfo> reactorTypes = new HashMap<>(ownIndex.getClasses());
        boolean anyUpstreamIndexMissing = false;
        if (moduleId != null && model != null) {
            Set<String> visitedMods = new HashSet<>();
            java.util.ArrayDeque<String> modQueue = new java.util.ArrayDeque<>();
            visitedMods.add(moduleId);
            modQueue.add(moduleId);
            while (!modQueue.isEmpty()) {
                IbModule cur = model.module(modQueue.removeFirst());
                if (cur == null)
                    continue;
                for (IbModule.DepEdge edge : cur.getDependencies()) {
                    for (IbModule up : model.modulesByGa(edge.getGa())) {
                        String upId = up.getArtifactId();
                        if (!visitedMods.add(upId))
                            continue;
                        modQueue.addLast(upId);
                        UnitIndex upIndex = indexLoader.apply(upId);
                        if (upIndex == null) {
                            anyUpstreamIndexMissing = true;
                        } else {
                            upIndex.getClasses().forEach(reactorTypes::putIfAbsent);
                        }
                    }
                }
            }
        }
        Set<String> expanded = new HashSet<>(changedClasses);
        Set<String> visitedTypes = new HashSet<>(changedClasses);
        java.util.ArrayDeque<String> typeQueue = new java.util.ArrayDeque<>(changedClasses);
        while (!typeQueue.isEmpty()) {
            String cur = typeQueue.removeFirst();
            ClassInfo info = reactorTypes.get(cur);
            if (info == null)
                continue;
            List<String> supertypes = new ArrayList<>();
            if (info.getSuperName() != null && !"java.lang.Object".equals(info.getSuperName()))
                supertypes.add(info.getSuperName());
            if (info.getInterfaces() != null)
                supertypes.addAll(info.getInterfaces());
            for (String sup : supertypes) {
                if (sup == null || "java.lang.Object".equals(sup))
                    continue;
                if (reactorTypes.containsKey(sup)) {
                    expanded.add(sup);
                    if (visitedTypes.add(sup))
                        typeQueue.addLast(sup);
                } else if (anyUpstreamIndexMissing && !isStandardLibraryType(sup)) {
                    expanded.add(sup);
                }
            }
        }
        return expanded;
    }

    private static boolean isStandardLibraryType(String className) {
        return className.startsWith("java.")
                || className.startsWith("javax.")
                || className.startsWith("jakarta.")
                || className.startsWith("jdk.")
                || className.startsWith("sun.");
    }

    private boolean forwardClosureHits(UnitIndex index, ClassInfo start, Set<String> changedClasses) {
        Set<String> visited = new HashSet<>();
        LinkedHashSet<String> queue = new LinkedHashSet<>();
        queue.add(start.getClassName());
        while (!queue.isEmpty()) {
            var it = queue.iterator();
            String current = it.next();
            it.remove();
            if (!visited.add(current))
                continue;
            ClassInfo info = index.classInfo(current);
            if (info == null)
                continue;
            for (String ref : info.getRefs()) {
                if (changedClasses.contains(ref))
                    return true;
                if (index.classInfo(ref) != null && !visited.contains(ref))
                    queue.add(ref);
            }
        }
        return false;
    }

    /** per-planner capability verdicts (audit IB-A-019, plan 2602): disk walks
     *  cached per instance; callers in propagation loops hoist one planner
     *  instead of rebuilding both planner and graph per affected module. */
    private final Map<String, String> capabilityCache = new HashMap<>();

    /** Evidence-based capability level (Wave 0 adjudication): AOP products and templates. */
    public String capabilityLevel(IbModule module) {
        return capabilityCache.computeIfAbsent(module.getArtifactId(), ignored -> {
            boolean hasAopArtifacts = module.getOutputDir() != null
                    && Files.isDirectory(model.resolve(module.getOutputDir()).toPath())
                    && hasAopProducts(model.resolve(module.getOutputDir()).toPath());
            boolean ownsTemplates = module.getBasedir() != null
                    && Files.isDirectory(model.resolve(module.getBasedir()).toPath())
                    && hasXgenTemplates(model.resolve(module.getBasedir()).toPath())
                    // wave 12 (design 08 IB-T5): a declared task set is authoritative
                    // codegen ownership — declaration beats the file-scan heuristic
                    || ownsDeclaredTasks(module);
            // Check-only / test-scaffolding / metadata-only processors are not L2
            // (see IbModule.isProcessorModule). A genuine main-code generator
            // (Truffle DSL) is also fast-path eligible once its generated sources
            // are already present under target/generated-sources: incremental
            // javac consumes them exactly like handwritten sources and only the
            // missing-generation case needs Maven.
            String level = module.capabilityLevel(hasAopArtifacts, ownsTemplates);
            if ("L2".equals(level) && hasGeneratedMainSources(module))
                level = ownsTemplates ? "L1" : "L0";
            return level;
        });
    }

    /** true when target/generated-sources already contains generated .java files. */
    private boolean hasGeneratedMainSources(IbModule module) {
        if (module.getBasedir() == null)
            return false;
        Path gen = model.resolve(module.getBasedir()).toPath().resolve("target/generated-sources");
        if (!Files.isDirectory(gen))
            return false;
        try (var stream = Files.walk(gen)) {
            return stream.anyMatch(p -> p.toString().endsWith(".java"));
        } catch (Exception e) {
            return false;
        }
    }

    private boolean hasAopProducts(Path outputDir) {
        try (var stream = Files.walk(outputDir, 8)) {
            return stream.anyMatch(p -> p.getFileName().toString().endsWith("__aop.class"));
        } catch (Exception e) {
            return false;
        }
    }

    private boolean hasXgenTemplates(Path basedir) {
        // audit IB-A-019: walkFileTree + SKIP_SUBTREE so the scan cannot descend
        // into target/ (products of a previous build) or .git/
        boolean[] found = {false};
        try {
            java.nio.file.Files.walkFileTree(basedir, new java.nio.file.SimpleFileVisitor<>() {
                @Override
                public java.nio.file.FileVisitResult preVisitDirectory(java.nio.file.Path dir,
                                                                       java.nio.file.attribute.BasicFileAttributes attrs) {
                    String name = dir.getFileName() != null ? dir.getFileName().toString() : "";
                    if ("target".equals(name) || ".git".equals(name))
                        return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFile(java.nio.file.Path file,
                                                               java.nio.file.attribute.BasicFileAttributes attrs) {
                    String name = file.getFileName().toString();
                    if (name.startsWith("gen-") && name.endsWith(".xgen")) {
                        found[0] = true;
                        return java.nio.file.FileVisitResult.TERMINATE;
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFileFailed(java.nio.file.Path file,
                                                                     java.io.IOException exc) {
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
        } catch (Exception e) {
            return false;
        }
        return found[0];
    }

    private String moduleRelativeSource(String moduleId, String repoRelPath) {
        IbModule module = model.module(moduleId);
        String basedir = module != null ? module.getBasedir() : null;
        if (basedir != null && repoRelPath.startsWith(basedir + "/"))
            return repoRelPath.substring(basedir.length() + 1);
        return repoRelPath;
    }

    private String fileNameOf(String relSourcePath) {
        return relSourcePath.substring(relSourcePath.lastIndexOf('/') + 1);
    }
}
