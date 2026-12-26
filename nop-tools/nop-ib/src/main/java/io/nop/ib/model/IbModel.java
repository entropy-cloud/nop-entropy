package io.nop.ib.model;

import io.nop.ib.NopIbException;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Build-facts model exported from Maven itself (design 05 §五). One document per
 * worktree at {@code .nop-ib/model.json}. Authority rule: nop-ib never parses raw
 * pom.xml; staleness is detected by re-hashing each module's pom.xml against the
 * hashes recorded at refresh time.
 */
public class IbModel {
    /**
     * "2" (DEF-1141): refresh now records the repo-root parent pom hash in
     * {@code pomHashes} — pre-DEF-1141 ("1") models never carry that key, so a
     * parent-pom property bump (toolkit-contract:1.4.7 precedent) was invisible
     * to staleness detection and the fast path kept serving the stale
     * externalArtifacts classpath. Version bump forces one explicit
     * {@code model refresh} per repo after deploy (the IB-A-010 recovery
     * message) instead of a silent fake-green window.
     */
    // v3: compilerExecutions records mainCodeGeneratingProcessors (JMH
    // benchmark / picocli metadata-only processors are excluded from L2).
    public static final String FORMAT_VERSION = "3";

    private String repoRoot;
    private String mavenVersion;
    private String jdkVersion;
    /** JDK version of the nop-ib JVM itself at refresh time (DF-16: avoids dual-JDK false staleness). */
    private String ibRuntimeJdk;
    private String localRepo;
    /** sha256 of the effective-pom dump the model was built from */
    private String dumpSha256;
    /** unix millis of refresh */
    private long refreshedAt;
    /** module basedir (repo-relative) -> raw pom sha256 at refresh time */
    private Map<String, String> pomHashes = new LinkedHashMap<>();
    private Map<String, IbModule> modulesByArtifactId = new LinkedHashMap<>();
    /** ga (group:artifact) -> modules with that coordinate; maintained by addModule (DF-01: O(1) dependency-edge resolution) */
    private final Map<String, List<IbModule>> modulesByGa = new HashMap<>();
    /** reactor order preserved */
    private List<IbModule> modules = new ArrayList<>();
    /**
     * wave 11 item 8: artifactIds whose {@code dependency:list} failed at
     * refresh time (marked {@code depsUnresolved}) — refresh still succeeds,
     * but plans touching these modules must fall back to Maven (fail-safe).
     */
    private List<String> unresolvedModules = new ArrayList<>();

    public String getRepoRoot() {
        return repoRoot;
    }

    public void setRepoRoot(String repoRoot) {
        this.repoRoot = repoRoot;
    }

    public String getMavenVersion() {
        return mavenVersion;
    }

    public void setMavenVersion(String mavenVersion) {
        this.mavenVersion = mavenVersion;
    }

    public String getJdkVersion() {
        return jdkVersion;
    }

    public void setJdkVersion(String jdkVersion) {
        this.jdkVersion = jdkVersion;
    }

    public String getIbRuntimeJdk() {
        return ibRuntimeJdk;
    }

    public void setIbRuntimeJdk(String ibRuntimeJdk) {
        this.ibRuntimeJdk = ibRuntimeJdk;
    }

    public String getLocalRepo() {
        return localRepo;
    }

    public void setLocalRepo(String localRepo) {
        this.localRepo = localRepo;
    }

    public String getDumpSha256() {
        return dumpSha256;
    }

    public void setDumpSha256(String dumpSha256) {
        this.dumpSha256 = dumpSha256;
    }

    public long getRefreshedAt() {
        return refreshedAt;
    }

    public void setRefreshedAt(long refreshedAt) {
        this.refreshedAt = refreshedAt;
    }

    public Map<String, String> getPomHashes() {
        return pomHashes;
    }

    /** wave 11 item 8: artifactIds with unresolved dependency facts. */
    public List<String> getUnresolvedModules() {
        return unresolvedModules;
    }

    public void setUnresolvedModules(List<String> unresolvedModules) {
        this.unresolvedModules = unresolvedModules == null
                ? new ArrayList<>() : new ArrayList<>(unresolvedModules);
    }

    private static List<String> fromStringList(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof Iterable<?> iter) {
            for (Object o : iter)
                out.add(String.valueOf(o));
        }
        return out;
    }

    public List<IbModule> getModules() {
        return modules;
    }

    public IbModule module(String artifactId) {
        return modulesByArtifactId.get(artifactId);
    }

    public IbModule moduleByBasedir(String basedirRel) {
        for (IbModule m : modules) {
            if (m.getBasedir() != null && m.getBasedir().equals(basedirRel))
                return m;
        }
        return null;
    }

    public void addModule(IbModule module) {
        if (modulesByArtifactId.put(module.getArtifactId(), module) != null)
            throw new IllegalArgumentException("duplicate reactor artifactId: " + module.getArtifactId());
        modules.add(module);
        modulesByGa.computeIfAbsent(module.getGa(), k -> new ArrayList<>()).add(module);
    }

    /** All reactor modules with the given group:artifact coordinate (usually one). */
    public List<IbModule> modulesByGa(String ga) {
        return modulesByGa.getOrDefault(ga, List.of());
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("formatVersion", IbModel.FORMAT_VERSION);
        m.put("repoRoot", repoRoot);
        m.put("mavenVersion", mavenVersion);
        m.put("jdkVersion", jdkVersion);
        if (ibRuntimeJdk != null)
            m.put("ibRuntimeJdk", ibRuntimeJdk);
        m.put("localRepo", localRepo);
        m.put("dumpSha256", dumpSha256);
        m.put("refreshedAt", refreshedAt);
        m.put("pomHashes", pomHashes);
        if (!unresolvedModules.isEmpty())
            m.put("unresolvedModules", new ArrayList<>(unresolvedModules));
        List<Object> mods = new ArrayList<>();
        for (IbModule mod : modules)
            mods.add(mod.toMap());
        m.put("modules", mods);
        return m;
    }

    @SuppressWarnings("unchecked")
    public static IbModel fromMap(Map<String, Object> m) {
        // audit IB-A-010 (plan 2602): formatVersion was written but never checked —
        // an older or corrupted model was silently accepted (compare UnitIndexStore,
        // which guards its format). Fail loud with the recovery action.
        Object version = m.get("formatVersion");
        if (!FORMAT_VERSION.equals(String.valueOf(version)))
            throw new NopIbException("model.json formatVersion mismatch: expected "
                    + FORMAT_VERSION + " got " + version + "; run 'nop-ib model refresh' to regenerate");
        IbModel model = new IbModel();
        model.repoRoot = (String) m.get("repoRoot");
        model.mavenVersion = (String) m.get("mavenVersion");
        model.jdkVersion = (String) m.get("jdkVersion");
        model.ibRuntimeJdk = (String) m.get("ibRuntimeJdk");
        model.localRepo = (String) m.get("localRepo");
        model.dumpSha256 = (String) m.get("dumpSha256");
        Object at = m.get("refreshedAt");
        model.refreshedAt = at instanceof Number n ? n.longValue() : 0L;
        Object hashes = m.get("pomHashes");
        if (hashes instanceof Map<?, ?> hm) {
            for (Map.Entry<?, ?> e : hm.entrySet())
                model.pomHashes.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
        }
        model.unresolvedModules = fromStringList(m.get("unresolvedModules"));
        Object mods = m.get("modules");
        if (mods instanceof Iterable<?> iter) {
            for (Object o : iter) {
                Map<String, Object> mm = (Map<String, Object>) o;
                model.addModule(IbModule.fromMap(mm));
            }
        }
        return model;
    }

    /** Same-module lookup by repo-relative file path (any file inside the module).
     *  An empty basedir (single-module repo-root project) matches any path; the
     *  longest-prefix rule still prefers a deeper nested module fact. */
    public IbModule moduleForPath(String relPath) {
        // Windows callers (git/working-tree enumeration via Path.toString) leak
        // backslashes into "repo-relative" paths; model facts always use '/'.
        // Normalize here — single choke point so attribution cannot silently miss
        // and misroute a whole module to "outside reactor" (live defect found by
        // plan 2609 verification: nop-tools\nop-ib\... never matched nop-tools/nop-ib).
        String norm = relPath.replace('\\', '/');
        IbModule best = null;
        for (IbModule m : modules) {
            String b = m.getBasedir();
            if (b == null)
                continue;
            if (b.isEmpty() || norm.equals(b) || norm.startsWith(b + "/")) {
                if (best == null || b.length() > best.getBasedir().length())
                    best = m;
            }
        }
        return best;
    }

    public File resolve(String repoRelativePath) {
        return new File(repoRoot, repoRelativePath);
    }

    public Map<String, IbModule> getModulesByArtifactId() {
        return modulesByArtifactId;
    }
}
