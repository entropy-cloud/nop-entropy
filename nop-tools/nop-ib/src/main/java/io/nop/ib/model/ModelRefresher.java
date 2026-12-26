package io.nop.ib.model;

import io.nop.ib.NopIbException;
import io.nop.ib.util.BoundedTailBuffer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rebuilds model.json from Maven's own output (IB-G2 adjudication: effective-pom
 * batch dump + per-module dependency:list + localRepository discovery). Before
 * facts collection, a reactor-wide {@code mvn package -DskipTests} builds every
 * artifact so the subsequent dependency resolution runs OFFLINE; Maven location:
 * {@code nop.ib.maven} > project mvnw > PATH mvn (no mvnq). Refresh executes
 * {@code mvn package} and therefore writes build products (target/): it MUST be
 * serialized through the project lane and MUST NOT run concurrently with
 * compilation.
 */
public final class ModelRefresher {
    /** [INFO] --- maven-dependency-plugin:...:list ... @ <artifactId> --- */
    private static final Pattern MODULE_ANCHOR =
            Pattern.compile("@\\s+(\\S+)\\s*---");
    /**
     * g:a:type:version:scope or g:a:type:classifier:version:scope; Maven appends
     * " (optional)" before the " -- module ..." note — optional is a transitive
     * cutoff, not a classpath exclusion (surefire still sees such deps), so the
     * line must parse and the artifact must stay on the fast-path classpath.
     */
    private static final Pattern ARTIFACT_LINE =
            Pattern.compile("^\\[INFO\\]\\s+([^:\\s]+):([^:\\s]+):([^:\\s]+):([^:\\s]+)(?::([^:\\s]+))?(?::([^:\\s]+))?(?:\\s+\\(optional\\))?(?:\\s+--.*)?$");

    private final Path repoRoot;
    private final Duration timeout;

    /** modules per chunked `dependency:list -pl` invocation (one Maven JVM each). */
    static final int RESOLVE_CHUNK = 16;

    /** chunk size for chunked offline re-resolution; nop.ib.refreshResolveChunk overrides. */
    static int resolveChunk() {
        int n = Integer.getInteger("nop.ib.refreshResolveChunk", RESOLVE_CHUNK);
        return Math.max(1, n);
    }

    /**
     * Publishes the refresh phase into the service progress registry so a long
     * refresh is OBSERVABLE over GET /v1/job/{id} and the long-poll API — a
     * multi-minute Maven subprocess that reports nothing is indistinguishable
     * from a hang (the defect that motivated this). Publishing is best-effort:
     * the registry lives in the service package and is a no-op map write in
     * plain-CLI runs.
     */
    private void phase(String phase) {
        try {
            io.nop.ib.runtime.ProgressRegistry.update(repoRoot, java.util.Map.of(
                    "phase", phase,
                    "elapsedMs", System.currentTimeMillis() - refreshStart));
        } catch (Throwable ignored) {
            // plain CLI run without the service layer — never fail a refresh on progress
        }
    }
    private long refreshStart;

    public ModelRefresher(Path repoRoot) {
        // 2026-11-26 defect: 15 minutes was calibrated for the reactor-wide
        // dependency:list on an idle host. Under real load (concurrent AI
        // sessions building the same reactor) a single reactor pass exceeds it,
        // the pass times out, ALL modules degrade to depsUnresolved, and every
        // chunk retry times out too — refresh "succeeds" with ~175 poisoned
        // modules and the whole reactor drops to Maven fallback. Configurable
        // and raised: nop.ib.refreshMavenTimeoutMinutes (default 30).
        this(repoRoot, io.nop.ib.runtime.IbTimeouts.refreshMavenTimeout());
    }

    public ModelRefresher(Path repoRoot, Duration timeout) {
        this.repoRoot = repoRoot;
        this.timeout = timeout;
    }

    public IbModel refresh() {
        refreshStart = System.currentTimeMillis();
        phase("refresh: starting");
        Path tmp = repoRoot.resolve(ModelStore.STATE_DIR).resolve("tmp");
        try {
            Files.createDirectories(tmp);
        } catch (IOException e) {
            throw new NopIbException("cannot create state dir " + tmp, e);
        }

        // 1. toolchain facts
        phase("refresh: maven --version");
        String versionOut = runMaven("--version");
        String mavenVersion = null;
        String jdkVersion = null;
        for (String line : versionOut.split("\n")) {
            if (mavenVersion == null && line.startsWith("Apache Maven"))
                mavenVersion = line.substring("Apache Maven".length()).trim();
            if (line.startsWith("Java version:"))
                jdkVersion = line.substring("Java version:".length()).trim();
        }
        if (mavenVersion == null || jdkVersion == null)
            throw new NopIbException("cannot parse './mvnw --version' output: " + versionOut);

        // 2. local repository path (worktree repo when a custom local repo is configured).
        // NOTE: must stay a standalone invocation — Maven 4 drops the
        // help:evaluate forceStdout output when another goal follows in the
        // same command (verified 2026-11-21), so goal-chaining here silently
        // breaks the localRepository fact.
        phase("refresh: resolve localRepository");
        String localRepo = stripMavenEchoes(runMaven("-q", "help:evaluate",
                "-Dexpression=settings.localRepository", "-DforceStdout")).trim();
        if (localRepo.isEmpty())
            throw new NopIbException("empty settings.localRepository output");

        // 2.5 build every artifact (skip tests) so the following dependency
        // resolution can run OFFLINE: reactor siblings are then built/packaged
        // and resolvable, instead of a missing uninstalled SNAPSHOT poisoning
        // the whole pass and forcing a slow per-module crawl. A failing module
        // must not sink facts collection — chunked resolution below degrades.
        phase("refresh: package -DskipTests");
        try {
            runMaven("package", "-DskipTests", "-Dmaven.test.skip=true",
                    "-Denforcer.skip=true", "-Dmaven.javadoc.skip=true",
                    "-Dmaven.source.skip=true", "-DfailAtEnd=true");
        } catch (NopIbException e) {
            phase("refresh: package FAILED — proceeding to offline facts collection: "
                    + shortDiag(e));
        }

        // 3. effective-pom batch dump (one reactor invocation, design 05 §5.1)
        phase("refresh: effective-pom dump");
        Path dump = tmp.resolve("ib-effective.xml");
        runMaven("-o", "-q", "help:effective-pom", "-Doutput=" + dump.toAbsolutePath());

        // 4. per-module resolved artifacts (one reactor invocation).
        // wave 11 item 8: a reactor-wide resolution failure (e.g. an uninstalled
        // reactor SNAPSHOT sibling, observed on nop-spring-gateway → demo-service)
        // no longer hard-fails the whole refresh — the reactor pass degrades to
        // chunked per-module resolution below. Resolution runs OFFLINE after the
        // packaging step above.
        phase("refresh: dependency:list (reactor, offline)");
        Map<String, List<String>> artifactsByModule;
        // wave 11 item 8: artifactIds whose dependency facts could not be
        // resolved — refresh still exits 0, the planner must fall back for them
        List<String> unresolved = new ArrayList<>();
        try {
            // audit IB-A-014 (plan 2602): stream lines straight into the parser —
            // a 461-module dependency:list is tens of MB and must never buffer whole
            artifactsByModule = parseDependencyListStreaming(new String[]{
                    "-o", "dependency:list", "-DincludeScope=test", "-Dsort=false"});
        } catch (NopIbException e) {
            // diagnostics must not be swallowed: the degraded path poisons the
            // whole reactor downstream — the maven stderr names the real cause
            // (missing artifact / parse break / lock contention).
            String diag = String.valueOf(e).replace('\n', ' ');
            phase("refresh: reactor dependency:list FAILED — "
                    + diag.substring(0, Math.min(400, diag.length())));
            artifactsByModule = new LinkedHashMap<>();
        }

        // 5. parse dump into modules
        EffectivePomParser parser = new EffectivePomParser(repoRoot.toString());
        List<IbModule> modules = parser.parse(dump.toFile());
        applyPomScanFallbacks(modules);

        // 4b. coverage self-check: Maven 3.9's reactor dependency:list buffers the
        // per-module resolved blocks and can print them OUT OF ORDER relative to
        // their anchors (observed on OpenPDF), so index-paired attribution can be
        // wrong. Verify each module's EA contains at least one of its own pom
        // direct deps; on mismatch, re-resolve. Re-resolution used to be one
        // `dependency:list -pl :artifactId` Maven run PER suspect module — on a
        // 100-module reactor that is up to 100 serial JVM startups (minutes to
        // HOURS on the 1/10-performance hosts this service targets, and it
        // looked like a hang because nothing reported progress). Chunks of
        // `-pl :a,:b,...` keep one JVM per 16 modules; only modules that still
        // fail the coverage check after chunking get their own invocation.
        Set<String> suspect = coverageSuspects(modules, artifactsByModule);
        if (!suspect.isEmpty()) {
            phase("refresh: re-resolve " + suspect.size() + " suspect modules (chunked)");
            List<String> suspectFailures = new ArrayList<>();
            artifactsByModule = resolveModules(suspect, artifactsByModule, suspectFailures);
            for (String f : suspectFailures)
                if (!unresolved.contains(f))
                    unresolved.add(f);
        }

        // 4c. wave 11 item 8: every module still without resolved artifacts gets
        // one attempt (chunked — covers both the degraded reactor pass and
        // reactor passes that skipped anchors). Modules that STILL fail are
        // marked depsUnresolved — refresh exits 0, but the planner must route
        // any plan touching them to the Maven fallback (fail-safe: the closure
        // is not trustworthy).
        Set<String> missing = new LinkedHashSet<>();
        for (IbModule mod : modules)
            if (mod.getBasedir() != null && !artifactsByModule.containsKey(mod.getArtifactId())
                    && !isAggregatorPom(mod))
                missing.add(mod.getArtifactId());
        if (!missing.isEmpty()) {
            phase("refresh: resolve " + missing.size() + " missing modules (chunked)");
            List<String> missingFailures = new ArrayList<>();
            artifactsByModule = resolveModules(missing, artifactsByModule, missingFailures);
            for (String f : missingFailures)
                if (!unresolved.contains(f))
                    unresolved.add(f);
        }
        // aggregator poms (packaging=pom without sources) produce no dependency
        // tree at all: they never need resolved artifacts, and treating them as
        // "unresolved" poisoned every plan whose -am closure passed through one
        // (nop-stream / nop-tools / nop-spring …) into a full Maven fallback.
        // Drop them from the unresolved list: their facts are not needed.
        for (IbModule mod : modules)
            if (isAggregatorPom(mod))
                unresolved.remove(mod.getArtifactId());

        IbModel model = new IbModel();
        phase("refresh: assembling model");
        model.setRepoRoot(repoRoot.toString());
        model.setMavenVersion(mavenVersion);
        model.setJdkVersion(jdkVersion);
        model.setIbRuntimeJdk(System.getProperty("java.version"));
        model.setLocalRepo(localRepo);
        model.setDumpSha256(ModelStore.contentHash(dump));
        model.setRefreshedAt(System.currentTimeMillis());
        model.setUnresolvedModules(unresolved);

        for (IbModule mod : modules) {
            // root aggregator has no own source tree facts — skip it, but ONLY in
            // the multi-module dump shape. A single-module dump (bare <project>
            // root, hasProjectsWrapper()==false) describes the repo-root module
            // itself: its repo-relative outputDir is "target/classes" so basedir
            // is "" and skipping it here yielded a 0-module model (defect).
            if (mod.getBasedir() == null
                    || (mod.getBasedir().isEmpty() && parser.hasProjectsWrapper()))
                continue;
            List<String> ext = artifactsByModule.get(mod.getArtifactId());
            if (ext != null)
                mod.setExternalArtifacts(ext);
            if (unresolved.contains(mod.getArtifactId()))
                mod.setDepsUnresolved(true);
            Path pom = repoRoot.resolve(mod.getBasedir()).resolve("pom.xml");
            mod.setPomHash(Files.isRegularFile(pom) ? ModelStore.sha256(pom) : null);
            model.addModule(mod);
        }
        model.getPomHashes().putAll(collectPomHashes(model));
        phase("refresh: done (" + model.getModules().size() + " modules, "
                + (System.currentTimeMillis() - refreshStart) + "ms)");
        return model;
    }

    private static String shortDiag(Throwable t) {
        String diag = String.valueOf(t).replace("\n", " ");
        return diag.substring(0, Math.min(400, diag.length()));
    }

    /**
     * An aggregator pom (packaging=pom and no source roots) has no dependency
     * tree to resolve: {@code dependency:list} legitimately prints nothing for
     * it. Retrying it is pure waste, and marking it {@code depsUnresolved}
     * would force the Maven fallback for every plan whose {@code -am} closure
     * merely passes through it.
     */
    static boolean isAggregatorPom(IbModule mod) {
        // Maven's effective pom fills a synthetic sourceDirectory even for
        // packaging=pom aggregators, so checking sourceDir.isEmpty() never
        // matched and poisoned dependency resolution (nop-demo/nop-runner
        // aggregators became "unresolved", shifting anchor/block pairing for
        // every later module in the same reactor output). packaging=pom is the
        // authoritative aggregator predicate: Maven never compiles it in the
        // default lifecycle and dependency:list emits no classpath block.
        return "pom".equals(mod.getPackaging());
    }

    /** modules whose reactor-attributed EA misses any of their pom direct deps.
     *  A shared parent dep (e.g. the reactor artifact itself) appearing in a
     *  misattributed block is NOT enough — every direct dep must be present. */
    private Set<String> coverageSuspects(List<IbModule> modules,
                                         Map<String, List<String>> artifactsByModule) {
        Set<String> suspects = new LinkedHashSet<>();
        for (IbModule mod : modules) {
            if (isAggregatorPom(mod))
                continue; // no dependency tree exists — never a coverage suspect
            List<String> ext = artifactsByModule.get(mod.getArtifactId());
            Set<String> direct = new LinkedHashSet<>();
            for (IbModule.DepEdge d : mod.getDependencies())
                direct.add(d.ga);
            if (direct.isEmpty() || ext == null)
                continue; // nothing to contradict (empty EA is legal for dep-free modules)
            Set<String> eas = new LinkedHashSet<>();
            for (String ea : ext) {
                int secondColon = ea.indexOf(':', ea.indexOf(':') + 1);
                eas.add(ea.substring(0, secondColon));
            }
            if (!eas.containsAll(direct))
                suspects.add(mod.getArtifactId());
        }
        return suspects;
    }

    /**
     * Re-resolve the given modules with chunked `-pl :a,:b,...` invocations —
     * one Maven JVM per {@link #RESOLVE_CHUNK} modules instead of one per
     * module. A failing chunk is subdivided to isolate its actual failures:
     * Maven may skip healthy modules after an unrelated member fails. A module
     * with missing output or a failed single-module invocation is recorded in
     * {@code failures} so the caller marks it {@code depsUnresolved}.
     */
    private Map<String, List<String>> resolveModules(Set<String> moduleIds,
                                                     Map<String, List<String>> artifactsByModule,
                                                     List<String> failures) {
        Map<String, List<String>> fixed = new LinkedHashMap<>(artifactsByModule);
        moduleIds.forEach(fixed::remove); // force re-resolution, not stale reuse
        List<String> todo = new ArrayList<>(moduleIds);
        int chunk = resolveChunk();
        for (int from = 0; from < todo.size(); from += chunk) {
            List<String> part = todo.subList(from, Math.min(todo.size(), from + chunk));
            resolveChunk(part, fixed, failures, ids -> parseDependencyListStreaming(new String[]{
                    // offline after the packaging step; same reactor scope
                    "-o", "dependency:list", "-DincludeScope=test", "-Dsort=false",
                    "-pl", ":" + String.join(",:", ids)}));
        }
        return fixed;
    }

    /** audit IB-A-014: streams Maven stdout line-by-line into {@link #parseDependencyList}. */
    Map<String, List<String>> parseDependencyListStreaming(String[] args) {
        DependencyListAccumulator acc = new DependencyListAccumulator();
        runMavenStreaming(args, acc::line);
        return acc.result();
    }

/**
     * plan-2602-fix-preview-facts (2026-12-04): some modules request
     * {@code --enable-preview} in a shape the effective-pom dump does not
     * surface (nop-rg-core FFM precedent: recorded source/target only). The
     * fast path then replayed the WRONG args and javac rejected the preview
     * APIs. Scan the raw pom as the authoritative fallback (same pattern as
     * IncrementalCompileExecutor.moduleDeclaresCodegen's legacy pom scan) —
     * a module whose pom requests preview but whose facts lack it gets the
     * flag recorded, so the replay compiles faithfully.
     */
    void applyPomScanFallbacks(List<IbModule> modules) {
        for (IbModule mod : modules) {
            if (mod.getCompileEnablePreview())
                continue;
            String basedir = mod.getBasedir();
            if (basedir == null)
                continue;
            Path pom = repoRoot.resolve(basedir).resolve("pom.xml");
            if (!Files.isRegularFile(pom))
                continue;
            try {
                String text = Files.readString(pom, StandardCharsets.UTF_8);
                if (text.contains("--enable-preview")) {
                    List<IbModule.CompilerExec> execs =
                            new ArrayList<>(mod.getCompilerExecs());
                    for (IbModule.CompilerExec e : execs)
                        e.enablePreview = true;
                    mod.setCompilerExecs(execs);
                }
            } catch (IOException ignored) {
                // unreadable pom: facts stay as parsed (conservative)
            }
        }
    }

    static void resolveChunk(List<String> chunk, Map<String, List<String>> resolved,
                             List<String> failures,
                             java.util.function.Function<List<String>, Map<String, List<String>>> resolver) {
        try {
            Map<String, List<String>> got = resolver.apply(chunk);
            for (String id : chunk) {
                if (got.containsKey(id))
                    resolved.put(id, got.get(id));
                else
                    failures.add(id);
            }
        } catch (NopIbException e) {
            if (chunk.size() == 1) {
                failures.add(chunk.get(0));
                return;
            }
            int middle = chunk.size() / 2;
            resolveChunk(chunk.subList(0, middle), resolved, failures, resolver);
            resolveChunk(chunk.subList(middle, chunk.size()), resolved, failures, resolver);
        }
    }

    /** package-private for the DEF-1141 anchored regression test. */
    Map<String, String> collectPomHashes(IbModel model) {
        Map<String, String> hashes = new LinkedHashMap<>();
        for (IbModule mod : model.getModules()) {
            Path pom = repoRoot.resolve(mod.getBasedir()).resolve("pom.xml");
            if (Files.isRegularFile(pom)) {
                // empty basedir (repo-root module): key must stay repo-relative
                // without a leading slash — "/pom.xml" resolves as an absolute
                // path in ModelStore.stalenessReason and always reads "missing"
                String basedir = mod.getBasedir();
                hashes.put(basedir.isEmpty() ? "pom.xml" : basedir + "/pom.xml", mod.getPomHash());
            }
        }
        // DEF-1141 (toolkit-contract:1.4.7 precedent): the repo-root parent pom
        // is usually skipped as a module in the refresh dump loop (aggregator
        // shape, packaging=pom without sources) yet it carries the inherited
        // properties (e.g. <toolkit.version>) that pin every child's effective
        // dependencies. Omitting it from the staleness set let a parent-pom
        // version bump keep the pre-bump externalArtifacts classpath on the
        // fast path — ib test compile-red on missing new-version symbols while
        // mvn resolved green. Always hash the root pom when it exists.
        if (!hashes.containsKey("pom.xml")) {
            Path rootPom = repoRoot.resolve("pom.xml");
            if (Files.isRegularFile(rootPom))
                hashes.put("pom.xml", ModelStore.contentHash(rootPom));
        }
        // plus any pom recorded from a previous model for modules that disappeared:
        // not applicable — pom set is derived from the fresh reactor.
        return hashes;
    }

    /**
     * strip echoed child output noise (e.g. "[INFO] [stdout] ") wherever we
     * expect clean tool output.
     */
    static String stripMavenEchoes(String text) {
        String out = text.replace("[INFO] [stdout] ", "");
        StringBuilder kept = new StringBuilder();
        for (String line : out.split("\n")) {
            String t = line.trim();
            // mvn.cmd echoes `C:\dir>set JAVA_HOME=...`; JAVA_TOOL_OPTIONS banners
            // likewise pollute forceStdout facts (e.g. settings.localRepository).
            if (t.isEmpty() || t.contains(">set ") || t.startsWith("Picked up "))
                continue;
            kept.append(line).append('\n');
        }
        return kept.toString().trim();
    }

    Map<String, List<String>> parseDependencyList(String output) {
        DependencyListAccumulator acc = new DependencyListAccumulator();
        for (String line : output.split("\n"))
            acc.line(line);
        return acc.result();
    }

    /**
     * audit IB-A-014 (plan 2602): line-oriented parser core, shared by the
     * buffered variant above and the streaming path — anchors/blocks pairing
     * semantics unchanged (index-paired; see the streaming caller).
     */
    static final class DependencyListAccumulator {
        private final Map<String, List<String>> byModule = new LinkedHashMap<>();
        private final List<String> anchors = new ArrayList<>();
        private final List<List<String>> blocks = new ArrayList<>();
        private List<String> currentBlock = null;

        void line(String line) {
            Matcher anchor = MODULE_ANCHOR.matcher(line);
            if (anchor.find() && line.contains(":list (default-cli)")) {
                anchors.add(anchor.group(1));
                return;
            }
            if (line.contains("The following files have been resolved")) {
                // each execution emits exactly one resolved block; blocks and
                // anchors both appear in reactor order — Maven 3.9 buffers the
                // list output so it can lag its own anchor header (observed on
                // OpenPDF: anchor html followed by toolbox's block), so blocks
                // are paired with anchors BY INDEX, not adjacency
                currentBlock = new ArrayList<>();
                blocks.add(currentBlock);
                return;
            }
            if (currentBlock == null)
                return;
            Matcher artifact = ARTIFACT_LINE.matcher(line);
            if (artifact.matches()) {
                String group = artifact.group(1);
                String name = artifact.group(2);
                String type = artifact.group(3);
                String classifier = null;
                String version;
                String scope;
                if (artifact.group(6) != null) {
                    classifier = artifact.group(4);
                    version = artifact.group(5);
                    scope = artifact.group(6);
                } else {
                    version = artifact.group(4);
                    scope = artifact.group(5);
                }
                // pom-packaged aggregators (e.g. org.graalvm.js:js) are dependency
                // descriptors, not classpath entries — Maven's own classpath carries
                // only a .pom reference for them
                if ("pom".equals(type))
                    return;
                currentBlock.add(group + ":" + name + ":" + type
                        + (classifier != null ? ":" + classifier : "")
                        + ":" + version + ":" + scope);
            }
        }

        Map<String, List<String>> result() {
            Map<String, List<String>> out = new LinkedHashMap<>(byModule);
            if (anchors.size() == blocks.size()) {
                for (int i = 0; i < anchors.size(); i++)
                    out.put(anchors.get(i), blocks.get(i));
            } else {
                // anchor/block counts diverge (aggregator with no deps, plugin
                // failure): fall back to adjacency, empty lists for the rest
                for (String a : anchors)
                    out.put(a, new ArrayList<>());
                int idx = 0;
                for (List<String> block : blocks) {
                    if (idx < anchors.size())
                        out.put(anchors.get(idx), block);
                    idx++;
                }
            }
            return out;
        }
    }

    /** Normalize a path to '/' — Windows Maven emits '\' which breaks '/target/' basedir logic. */
    static String slashPath(String path) {
        return path == null ? null : path.replace('\\', '/');
    }

    /** bare mvn on PATH: the last fallback for plain Maven projects. */
    static String mvnOnPath() {
        // Windows PATH uses ';', Unix ':'; accept both (nop-ib's contract is
        // platform-neutral). Also accept mvn.cmd so no native shim is needed.
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null)
            return null; // audit Watch (04 report): getenv("PATH") can be null
        String[] dirs = pathEnv.split("[:;]");
        for (String dir : dirs) {
            if (dir.isBlank())
                continue;
            for (String name : new String[]{"mvn", "mvn.cmd"}) {
                Path mvn = Path.of(slashPath(dir), name);
                if (Files.isRegularFile(mvn))
                    return mvn.toString();
            }
        }
        return null;
    }

    /** bounded full-capture variant for small outputs (--version, help:evaluate). */
    private String runMaven(String... args) {
        // audit IB-A-014 (plan 2602): buffered captures now go through the bounded
        // tail buffer — a runaway Maven stdout can no longer OOM the service JVM.
        // Large-output callers (dependency:list) must use runMavenStreaming.
        BoundedTailBuffer out = new BoundedTailBuffer(2 * 1024 * 1024);
        runMavenCore(args, line -> {
            // concrete-type calls: Appendable's checked IOException is not thrown
            // by BoundedTailBuffer, but the interface type still forces handling
            out.append(line);
            out.append("\n");
        });
        return out.toString();
    }

    /**
     * audit IB-A-014 (plan 2602): streaming variant for large outputs — stdout is
     * fed line-by-line to {@code lineSink} (dependency:list tens of MB are parsed
     * incrementally, never buffered whole); stderr stays bounded in a tail buffer.
     */
    private void runMavenStreaming(String[] args, java.util.function.Consumer<String> lineSink) {
        runMavenCore(args, lineSink);
    }

    private void runMavenCore(String[] args, java.util.function.Consumer<String> lineSink) {
        Path mvnw = repoRoot.resolve("mvnw");
        List<String> cmd = new ArrayList<>();
        String configured = System.getProperty("nop.ib.maven");
        if (configured != null && !configured.isBlank()) {
            cmd.add(slashPath(configured.trim()));
        } else if (Files.isRegularFile(mvnw)) {
            cmd.add(mvnw.toAbsolutePath().toString());
        } else if (mvnOnPath() != null) {
            cmd.add(mvnOnPath());
        } else {
            // no mvnq: concurrency is controlled in-process, Maven location is
            // nop.ib.maven > project mvnw > PATH mvn.
            throw new NopIbException("no mvnw/mvn available under " + repoRoot);
        }
        for (String arg : args)
            cmd.add(arg);

        Process process = null;
        try {
            String joined = String.join(" ", args);
            phase("maven subprocess: "
                    + (joined.length() > 120 ? joined.substring(0, 120) + "..." : joined));
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(repoRoot.toFile());
            pb.redirectErrorStream(false);
            process = io.nop.ib.runtime.ChildProc.startWithEofStdin(pb);
            // audit IB-A-015 (plan 2602): register with the ProcessTracker so a
            // service-level cancel reaches this Maven JVM and its children; the
            // timeout path kills the whole tree, not just the direct child
            io.nop.ib.runtime.ProcessTracker.register(repoRoot, process);
            BoundedTailBuffer err = new BoundedTailBuffer(1024 * 1024);
            Thread errThread = drain(process.errorReader(StandardCharsets.UTF_8), err);
            Thread outThread = drain(process.inputReader(StandardCharsets.UTF_8), lineSink);
            boolean finished = process.waitFor(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!finished) {
                io.nop.ib.runtime.ProcessTracker.killProcessTree(process);
                throw new NopIbException("maven invocation timed out after " + timeout
                        + ": " + args[0]);
            }
            outThread.join(5000);
            errThread.join(5000);
            if (process.exitValue() != 0)
                throw new NopIbException("maven invocation failed (exit " + process.exitValue()
                        + "): " + String.join(" ", args) + "\n" + err);
        } catch (IOException e) {
            throw new NopIbException("failed to launch maven: " + String.join(" ", args), e);
        } catch (InterruptedException e) {
            // audit IB-A-015: an interrupt (service cancel) must also kill the
            // whole Maven process tree, not orphan it
            if (process != null)
                io.nop.ib.runtime.ProcessTracker.killProcessTree(process);
            Thread.currentThread().interrupt();
            throw new NopIbException("interrupted while running maven");
        } finally {
            if (process != null)
                io.nop.ib.runtime.ProcessTracker.unregister(repoRoot, process);
        }
    }

    private Thread drain(BufferedReader reader, StringBuilder sink) {
        return drain(reader, (java.util.function.Consumer<String>) line -> sink.append(line).append('\n'));
    }

    private Thread drain(BufferedReader reader, BoundedTailBuffer sink) {
        return drain(reader, (java.util.function.Consumer<String>) sink::append);
    }

    private Thread drain(BufferedReader reader, java.util.function.Consumer<String> lineSink) {
        Thread t = new Thread(() -> {
            try (BufferedReader r = reader) {
                io.nop.ib.util.BoundedLines lines =
                        io.nop.ib.util.BoundedLines.truncating(r, 64 * 1024);
                String line;
                while ((line = lines.readLine()) != null)
                    lineSink.accept(line);
            } catch (IOException ignored) {
                // stream closed by process teardown
            }
        }, "nop-ib-mvn-drain");
        t.setDaemon(true);
        t.start();
        return t;
    }
}
