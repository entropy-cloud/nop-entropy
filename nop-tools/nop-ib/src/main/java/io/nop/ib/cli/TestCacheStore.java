package io.nop.ib.cli;

import io.nop.ib.compile.ClasspathMaterializer;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.index.UnitIndex;
import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.util.AtomicFiles;
import io.nop.ib.util.FastHash;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Opt-in test result cache (roadmap Wave 9): when {@code --cache} is set, a
 * module whose input fingerprint is unchanged AND whose last recorded run was
 * GREEN skips JUnit execution and reports {@code cached-up-to-date}. Zero
 * fake-green guards:
 *
 * <ul>
 *   <li>cached results are EXPLICIT ({@code kind=cached-up-to-date}, JSON
 *       {@code cached:true}) — a cache hit never masquerades as an execution;</li>
 *   <li>only GREEN results are recorded — a preexisting-red module re-runs
 *       every time (fail-safe direction);</li>
 *   <li>missing/stale model, missing unit index, or missing fingerprint
 *       components → no hit (fail-safe);</li>
 *   <li>{@code --force} bypasses hits entirely.</li>
 * </ul>
 *
 * <p>Fingerprint inputs: the module unit index's per-class content hashes and
 * ABI digests, the ABI digests of every (transitively) reached reactor module,
 * external artifacts, and ALL surefire facts (argLine / tags / includes /
 * excludes / system properties / environment variables). NOT in the
 * fingerprint (disclosed limitation, design 05): external test environments —
 * databases, containers, host state. A cached green whose environment changed
 * is the residual risk the opt-in flag accepts; {@code --force} re-executes.
 */
public final class TestCacheStore {
    public static final String CACHE_FILE = "test-cache.json";

    /**
     * plan 2583: runtime dimensions folded into every fingerprint — nop-ib
     * version and JDK version. A cache entry recorded under a different ib
     * build or JVM must never serve a hit (behavioral changes in the runner or
     * bytecode shape are invisible to the source-level inputs). Package-private
     * mutable seam so pins can simulate a version change (mutation probe).
     */
    static java.util.function.Supplier<String> RUNTIME_DIMS =
            // audit m7 (plan 2602): full version string — same-feature JDK updates can change bytecode/behavior
            () -> "ib=" + io.nop.ib.NopIbMain.VERSION + ",jdk=" + Runtime.version();

    private record CachedJarHash(long size, long mtimeMs, String hash) {
    }

    /**
     * Process-wide (path, size, mtimeMs) -> XXH64 cache for mutable SNAPSHOT /
     * test-jar files. Access-order LRU capped at 4096 entries: a long-running
     * shared serve process visits many repos/SNAPSHOT versions, and an unbounded
     * map would grow linearly with every re-installed artifact
     * (review F-nop-ib-part1-11).
     */
    private static final Map<Path, CachedJarHash> JAR_HASH_CACHE =
            java.util.Collections.synchronizedMap(
                    new java.util.LinkedHashMap<>(64, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(java.util.Map.Entry<Path, CachedJarHash> eldest) {
                            return size() > 4096;
                        }
                    });

    private final Path file;
    private final Map<String, Map<String, Object>> entries = new LinkedHashMap<>();

    public TestCacheStore(IbEngine engine) {
        this.file = engine.getRepoRoot().resolve(".nop-ib").resolve(CACHE_FILE);
        load();
    }

    private void load() {
        if (!Files.isRegularFile(file))
            return;
        try {
            Object parsed = JsonIn.silentParse(Files.readString(file, StandardCharsets.UTF_8));
            Map<String, Object> root = JsonIn.asMapOrEmpty(parsed);
            for (Map.Entry<String, Object> e : root.entrySet())
                if (e.getValue() instanceof Map<?, ?> m)
                    entries.put(e.getKey(), JsonIn.asMapOrEmpty(m));
        } catch (Exception e) {
            // unreadable cache = empty cache (fail-safe: never serve a hit we
            // cannot fully validate)
            entries.clear();
        }
    }

    public synchronized void save() {
        try {
            AtomicFiles.writeString(file, JsonOut.write(entries));
        } catch (IOException e) {
            // best-effort persistence: a failed write disables future hits, it
            // cannot corrupt a verdict
            entries.clear();
        }
    }

    /** cached green entry for the module, or null (no hit). */
    // synchronized: the plan-scope module sweep reads hits from several
    // module-slot threads while other threads record their own results.
    public synchronized Map<String, Object> hit(String artifactId, String fingerprint) {
        if (fingerprint == null)
            return null;
        Map<String, Object> e = entries.get(artifactId);
        if (e == null || !fingerprint.equals(e.get("fingerprint")))
            return null;
        Integer exit = e.get("exitCode") instanceof Number n ? n.intValue() : null;
        if (exit == null || exit != 0)
            return null; // only greens are served
        return e;
    }

    /**
     * Cache entry key for a module run: full-module runs ({@code classes == null})
     * use the bare {@code artifactId}; explicit class selections get their own
     * selection-hashed bucket so a subset green can neither poison nor impersonate
     * a full-module run (DF-01).
     */
    public static String cacheKey(String artifactId, List<String> classes) {
        if (classes == null)
            return artifactId;
        List<String> sorted = new ArrayList<>(classes);
        Collections.sort(sorted);
        return artifactId + "#sel:" + FastHash.hexOfString(String.join("\n", sorted));
    }

    /** wave 11 clean: drop all cache buckets (full + selection) for cleaned modules. */
    public synchronized int dropModules(List<String> artifactIds) {
        if (artifactIds == null || artifactIds.isEmpty())
            return 0;
        Set<String> targets = new HashSet<>(artifactIds);
        int n = 0;
        for (Iterator<String> it = entries.keySet().iterator(); it.hasNext(); ) {
            String key = it.next();
            int sep = key.indexOf('#');
            String modId = sep >= 0 ? key.substring(0, sep) : key;
            if (targets.contains(modId)) {
                it.remove();
                n++;
            }
        }
        return n;
    }

    /** record a run; only GREEN results are stored (red → previous entry dropped). */
    public synchronized void record(String artifactId, String fingerprint, int exitCode,
                                    int tests, int failed, int errors, int skipped) {
        if (fingerprint == null)
            return;
        if (exitCode != 0) {
            // a red run means the module is not green in ANY scope — drop the
            // full-module bucket and every selection bucket for it
            int sep = artifactId.indexOf('#');
            String modId = sep >= 0 ? artifactId.substring(0, sep) : artifactId;
            entries.keySet().removeIf(k -> k.equals(modId) || k.startsWith(modId + "#"));
            return;
        }
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("fingerprint", fingerprint);
        e.put("exitCode", exitCode);
        e.put("tests", tests);
        e.put("failed", failed);
        e.put("errors", errors);
        e.put("skipped", skipped);
        e.put("cachedAt", System.currentTimeMillis());
        entries.put(artifactId, e);
    }

    /**
     * Input fingerprint for a full-module run, or null when any component is
     * unavailable (missing unit index / model / unindexed reactor dependency) —
     * null never hits.
     */
    public String fingerprint(IbEngine engine, IbModule module) {
        return fingerprint(engine, module, null);
    }

    /**
     * Input fingerprint for a full-module ({@code classes == null}) or explicit
     * class-subset test run. Returns null when any required input is missing or
     * unreadable (fail-safe: never serves a hit).
     */
    public String fingerprint(IbEngine engine, IbModule module, List<String> classes) {
        UnitIndex index = engine.index(module.getArtifactId());
        if (index == null)
            return null;
        IbModel model = engine.model();
        StringBuilder sb = new StringBuilder(128);
        // 0. runtime dimensions (ib version, JDK version) — plan 2583
        sb.append("#dims:").append(RUNTIME_DIMS.get()).append('\n');
        // 0a. selection scope (DF-01): full-module vs sorted subset
        if (classes == null) {
            sb.append("#sel:ALL\n");
        } else {
            List<String> sorted = new ArrayList<>(classes);
            Collections.sort(sorted);
            sb.append("#sel:");
            for (String c : sorted)
                sb.append(c).append(',');
            sb.append('\n');
        }
        // 0b. output products must exist on disk (2026-11-22 defect pair): an
        // externally deleted target/classes must invalidate the cached green —
        // the unit index alone cannot see a disk deletion. Fail-safe: null never
        // serves a hit; the pre-compile rebuilds the products before re-dispatch.
        Path repoRoot = engine.getRepoRoot();
        if (module.getOutputDir() != null && repoRoot != null
                && !Files.isDirectory(repoRoot.resolve(module.getOutputDir())))
            return null;
        // 1. own classes: precomputed module behavior class digest (contentHash + abiDigest)
        String ownDigest = index.classesDigest();
        if (ownDigest == null)
            return null;
        sb.append("#own:").append(ownDigest).append('\n');
        // 2. reached reactor modules (design 05 IB-D4 / §8): tests depend on
        // upstream behavior (module behavior class digest + resources), not just ABI.
        // An unindexed reactor dependency fails safe (returns null).
        for (String depId : reachedModules(model, module.getArtifactId())) {
            IbModule dep = model.module(depId);
            if (dep != null && dep.getOutputDir() != null && repoRoot != null
                    && !Files.isDirectory(repoRoot.resolve(dep.getOutputDir())))
                return null;
            UnitIndex depIndex = engine.index(depId);
            if (depIndex == null)
                return null;
            String depDigest = depIndex.classesDigest();
            if (depDigest == null)
                return null;
            sb.append("#dep:").append(depId).append('=').append(depDigest).append('\n');
            if (dep != null && repoRoot != null) {
                if (!appendResourceHashes(sb, repoRoot, "#depres:" + depId + ":", dep.getResourceDirs()))
                    return null;
            }
        }
        // 3. external artifacts & test-jar dependencies:
        //    - intra non-test-jar: already covered by reachedModules above (do not require installed jar)
        //    - intra test-jar: hash packaged -tests.jar when present (ClasspathMaterializer prefers it)
        //      and hash upstream dep.getTestResourceDirs()
        //    - external non-system jar/test-jar: coordinate always folded; mutable -SNAPSHOT and
        //      external test-jar also fold cached content hash (missing jar -> fail-safe null)
        Set<String> intraTestJarDepIds = new TreeSet<>();
        for (IbModule.DepEdge edge : module.getDependencies()) {
            if ("test-jar".equals(edge.getType())) {
                for (IbModule dep : model.modulesByGa(edge.getGa()))
                    intraTestJarDepIds.add(dep.getArtifactId());
            }
        }
        ClasspathMaterializer materializer = new ClasspathMaterializer(model);
        for (String ea : module.getExternalArtifacts()) {
            sb.append("#ea:").append(ea).append('\n');
            String[] parts = ea.split(":");
            if (parts.length < 4)
                continue;
            String ga = parts[0] + ":" + parts[1];
            String type = parts[2];
            String version = parts[parts.length - 2];
            String scope = parts[parts.length - 1];
            String classifier = parts.length == 6 ? parts[3] : ("test-jar".equals(type) ? "tests" : null);
            IbModule intraMod = model.module(parts[1]);
            boolean intra = intraMod != null && intraMod.getGa().equals(ga);
            if (intra) {
                if ("test-jar".equals(type)) {
                    intraTestJarDepIds.add(intraMod.getArtifactId());
                    Path testsJar = materializer.resolveExternalJar(parts[0], parts[1], version, classifier);
                    if (testsJar != null && Files.isRegularFile(testsJar)) {
                        String jh = cachedJarHash(testsJar);
                        if (jh == null)
                            return null;
                        sb.append("#itjar:").append(ea).append('=').append(jh).append('\n');
                    }
                }
                continue;
            }
            if ("system".equals(scope) || (!"jar".equals(type) && !"test-jar".equals(type)))
                continue;
            if (version.endsWith("-SNAPSHOT") || "test-jar".equals(type)) {
                Path jar = materializer.resolveExternalJar(parts[0], parts[1], version, classifier);
                String jh = cachedJarHash(jar);
                if (jh == null)
                    return null;
                sb.append("#eajar:").append(ea).append('=').append(jh).append('\n');
            }
        }
        for (String testJarDepId : intraTestJarDepIds) {
            IbModule dep = model.module(testJarDepId);
            if (dep != null && repoRoot != null) {
                if (!appendResourceHashes(sb, repoRoot, "#deptres:" + testJarDepId + ":",
                        dep.getTestResourceDirs()))
                    return null;
            }
        }
        // 3b. own resource files (main + test)
        if (repoRoot != null) {
            if (!appendResourceHashes(sb, repoRoot, "#res:",
                    concat(module.getResourceDirs(), module.getTestResourceDirs())))
                return null;
        }
        // 4. surefire facts (argLine, tags, includes/excludes, sysprops, env)
        sb.append("#argLine:").append(module.getSurefireArgLine()).append('\n');
        sb.append("#skipTests:").append(module.getSurefireSkipTests()).append('\n');
        sb.append("#groups:").append(module.getSurefireGroups()).append('\n');
        sb.append("#excludedGroups:").append(module.getSurefireExcludedGroups()).append('\n');
        module.getSurefireIncludes().forEach(i -> sb.append("#inc:").append(i).append('\n'));
        module.getSurefireExcludes().forEach(x -> sb.append("#exc:").append(x).append('\n'));
        module.getSurefireSystemProperties()
                .forEach((k, v) -> sb.append("#sys:").append(k).append('=').append(v).append('\n'));
        module.getSurefireEnvironmentVariables()
                .forEach((k, v) -> sb.append("#env:").append(k).append('=').append(v).append('\n'));
        // 4a. surefire additionalClasspathElements (audit IB-A-006): the fork appends
        // them to the runtime classpath (TestCommand), so a pom change here must
        // invalidate the cached green
        module.getSurefireAdditionalClasspathElements()
                .forEach(a -> sb.append("#acle:").append(a).append('\n'));
        // 4b. per-project nop-ib.config.json test.* facts (audit IB-A-007): resetters /
        // workerMaxClasses / useSingleFork / moduleRerunMode change worker reset
        // strength and execution shape — folded here (NOT into the process-level
        // RUNTIME_DIMS, which cannot see a repoRoot in a multi-project service)
        if (repoRoot != null) {
            String testCfgHash = projectTestConfigHash(repoRoot);
            if (testCfgHash == null)
                return null; // unreadable config file: fail-safe miss
            sb.append("#testCfg:").append(testCfgHash).append('\n');
        }
        return FastHash.hexOfString(sb.toString());
    }

    /**
     * Content hash of the {@code test} sub-object of {@code <repoRoot>/nop-ib.config.json}
     * ("" when the file is absent — its absence is itself a fingerprint fact), or
     * null when present but unreadable (fail-safe miss).
     */
    static String projectTestConfigHash(Path repoRoot) {
        Path cfg = repoRoot.resolve("nop-ib.config.json");
        if (!Files.isRegularFile(cfg))
            return "";
        try {
            String text = Files.readString(cfg, StandardCharsets.UTF_8);
            int i = text.indexOf("\"test\"");
            String testPart = i >= 0 ? text.substring(i) : "";
            return FastHash.hexOfString(testPart.isEmpty() ? "no-test-section" : testPart);
        } catch (IOException e) {
            return null;
        }
    }

    private static String cachedJarHash(Path jar) {
        if (jar == null || !Files.isRegularFile(jar))
            return null;
        try {
            Path norm = jar.toAbsolutePath().normalize();
            BasicFileAttributes attrs = Files.readAttributes(norm, BasicFileAttributes.class);
            long size = attrs.size();
            long mtime = attrs.lastModifiedTime().toMillis();
            CachedJarHash cached = JAR_HASH_CACHE.get(norm);
            if (cached != null && cached.size() == size && cached.mtimeMs() == mtime)
                return cached.hash();
            String hash = FastHash.hexOf(norm);
            JAR_HASH_CACHE.put(norm, new CachedJarHash(size, mtime, hash));
            return hash;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static boolean appendResourceHashes(StringBuilder sb, Path repoRoot, String prefix,
                                                List<String> dirs) {
        if (dirs == null || dirs.isEmpty())
            return true;
        try {
            for (String dir : dirs) {
                Path resRoot = repoRoot.resolve(dir);
                if (!Files.isDirectory(resRoot))
                    continue;
                try (java.util.stream.Stream<Path> stream = Files.walk(resRoot)) {
                    for (Path f : stream.filter(Files::isRegularFile).sorted().toList()) {
                        sb.append(prefix).append(dir).append('/')
                                .append(resRoot.relativize(f).toString().replace('\\', '/'))
                                .append('=').append(FastHash.hexOf(f)).append('\n');
                    }
                }
            }
            return true;
        } catch (IOException | RuntimeException e) {
            return false; // fail-safe: unreadable resource tree never serves a hit
        }
    }

    /** transitive reactor dependency artifactIds (forward closure, deterministic order). */
    static List<String> reachedModules(IbModel model, String rootArtifactId) {
        TreeSet<String> out = new TreeSet<>();
        Set<String> seen = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        seen.add(rootArtifactId);
        IbModule root = model.module(rootArtifactId);
        if (root != null) {
            for (IbModule.DepEdge d : root.getDependencies()) {
                for (IbModule m : model.modulesByGa(d.getGa())) {
                    if (seen.add(m.getArtifactId()))
                        queue.addLast(m.getArtifactId());
                }
            }
        }
        while (!queue.isEmpty()) {
            String id = queue.removeFirst();
            out.add(id);
            IbModule m = model.module(id);
            if (m == null)
                continue;
            for (IbModule.DepEdge d : m.getDependencies()) {
                for (IbModule dm : model.modulesByGa(d.getGa())) {
                    if (seen.add(dm.getArtifactId()))
                        queue.addLast(dm.getArtifactId());
                }
            }
        }
        return new ArrayList<>(out);
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> out = new ArrayList<>(a == null ? List.of() : a);
        if (b != null)
            out.addAll(b);
        return out;
    }

    static String sha256Hex(String text) {
        return FastHash.hexOfString(text);
    }
}
