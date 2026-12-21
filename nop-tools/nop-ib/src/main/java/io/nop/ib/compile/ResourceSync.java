package io.nop.ib.compile;

import io.nop.ib.NopIbException;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Incremental resource sync (mvn resources:resources parity for the fast path).
 * The planner classifies MAIN_RESOURCE/TEST_RESOURCE changes and widens test
 * selection, but nothing used to copy the changed files into target/classes /
 * target/test-classes — downstream consumers (contract tests reading resources
 * from the output dir) kept seeing the OLD file: fake red / fake green.
 *
 * <p>Scope: only files the caller already knows changed (explicit --paths or
 * the git working-tree change set). A full out-of-sync copy is NOT attempted —
 * the Maven fallback path owns full parity. Deletions are mirrored (source gone
 * → stale product deleted), matching mvn's stale-resource purge behavior.
 */
public final class ResourceSync {
    private static final Logger LOG = LoggerFactory.getLogger(ResourceSync.class);

    private final IbModel model;
    private final List<String> copied = new ArrayList<>();
    private final List<String> deleted = new ArrayList<>();
    /** per-module summary: artifactId -> [copied, deleted] */
    private final Map<String, int[]> byModule = new TreeMap<>();

    public ResourceSync(IbModel model) {
        this.model = model;
    }

    /**
     * Syncs every changed path that lives inside one of the owning module's
     * declared resource dirs; other paths are ignored (they belong to the
     * compile/test classifiers). A copy/delete failure aborts with a
     * {@link NopIbException} naming the file — never silently out of sync.
     */
    public void sync(Collection<String> changedRepoRelPaths) {
        for (String rel : changedRepoRelPaths) {
            IbModule module = model.moduleForPath(rel);
            if (module == null)
                continue;
            Path repoRoot = Path.of(model.getRepoRoot());
            String outDir = outputDirFor(rel, module);
            if (outDir == null)
                continue;
            Path target = repoRoot.resolve(outDir).resolve(subPath(rel, module, outDir));
            Path source = repoRoot.resolve(rel);
            try {
                if (Files.isRegularFile(source)) {
                    Files.createDirectories(target.getParent());
                    Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                    copied.add(rel);
                    count(module, 0);
                } else {
                    Files.deleteIfExists(target);
                    deleted.add(rel);
                    count(module, 1);
                }
            } catch (IOException e) {
                throw new NopIbException("resource sync failed for " + rel + " -> " + target, e);
            }
        }
    }

    /**
     * Out-of-sync reconcile (2026-12-01 coblab rm56 defect): {@link #sync(Collection)}
     * only fires on a non-empty change set and covers only changed files — a
     * freshly checked-out worktree whose target/classes was produced by the fast
     * path alone never receives its resources at all, so consumers reading
     * schema/dialect resources from the output dir hit class-init failures that
     * masquerade as product reds (the Maven fallback that owns full parity never
     * runs because the fast path reports success). This pass copies every
     * declared resource whose counterpart in the output dir is missing or older
     * than the source — the mvn-parity complement. Raw copy (no filtering),
     * same as sync; never deletes (stale purge stays with the change-set path).
     *
     * @return {copied, failed}; the caller decides whether a failure belongs to
     *         the requested scope and must fail the build.
     */
    public int[] reconcileModule(IbModule module) {
        int copiedCount = 0;
        int failed = 0;
        Path repoRoot = Path.of(model.getRepoRoot());
        for (String dir : concat(module.getResourceDirs(), module.getTestResourceDirs())) {
            Path root = repoRoot.resolve(dir);
            if (!Files.isDirectory(root))
                continue;
            boolean testSide = module.getResourceDirs() == null
                    || !module.getResourceDirs().contains(dir);
            String outDir = testSide && module.getTestOutputDir() != null
                    ? module.getTestOutputDir() : module.getOutputDir();
            if (outDir == null)
                continue;
            try (java.util.stream.Stream<Path> stream = Files.walk(root)) {
                for (Path source : stream.filter(Files::isRegularFile).toList()) {
                    String rel = root.relativize(source).toString().replace('\\', '/');
                    Path target = repoRoot.resolve(outDir).resolve(rel);
                    try {
                        if (Files.isRegularFile(target) && !isStale(source, target))
                            continue;
                        Files.createDirectories(target.getParent());
                        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                        copiedCount++;
                    } catch (IOException e) {
                        failed++;
                        // The caller decides whether the failure is in scope; naming
                        // the file here keeps the diagnosis actionable either way.
                        LOG.warn("resource copy failed: {} -> {}: {}", source, target, e.toString());
                    }
                }
            } catch (IOException e) {
                failed++;
                LOG.warn("resource sync walk failed for {}: {}", root, e.toString());
            }
        }
        return new int[]{copiedCount, failed};
    }

    private static boolean isStale(Path source, Path target) throws IOException {
        return Files.getLastModifiedTime(source).toMillis()
                > Files.getLastModifiedTime(target).toMillis();
    }

    /**
     * Existence-parity pass (coblab-rpg wi30 2026-11-29 defect): resources that
     * predate ib adoption (or were last staged by a Maven fallback run) are never
     * in the changed set, so {@link #sync(Collection)} alone leaves them unstaged
     * forever — forked tests then fail with "resource missing" (fake red).
     * Copies every declared main/test resource whose product is absent in the
     * output dir. Never deletes: deletions stay owned by sync(changed).
     */
    public void syncMissing() {
        Path repoRoot = Path.of(model.getRepoRoot());
        for (IbModule module : model.getModules()) {
            syncMissingIn(repoRoot, module, module.getResourceDirs(), module.getOutputDir());
            String testOut = module.getTestOutputDir() != null
                    ? module.getTestOutputDir() : module.getOutputDir();
            syncMissingIn(repoRoot, module, module.getTestResourceDirs(), testOut);
        }
    }

    private void syncMissingIn(Path repoRoot, IbModule module, List<String> dirs, String outDir) {
        if (dirs == null || outDir == null)
            return;
        for (String dir : dirs) {
            Path srcRoot = repoRoot.resolve(dir);
            if (!Files.isDirectory(srcRoot))
                continue;
            try (var stream = Files.walk(srcRoot)) {
                for (Path src : stream.filter(Files::isRegularFile).toList()) {
                    String rel = srcRoot.relativize(src).toString();
                    Path target = repoRoot.resolve(outDir).resolve(rel);
                    if (Files.exists(target))
                        continue;
                    Files.createDirectories(target.getParent());
                    Files.copy(src, target);
                    copied.add(dir + "/" + rel);
                    count(module, 0);
                }
            } catch (IOException e) {
                throw new NopIbException("resource sync (missing) failed for " + dir, e);
            }
        }
    }

    public List<String> getCopied() {
        return copied;
    }

    public List<String> getDeleted() {
        return deleted;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("copied", copied.size());
        m.put("deleted", deleted.size());
        if (!copied.isEmpty())
            m.put("copiedFiles", copied);
        if (!deleted.isEmpty())
            m.put("deletedFiles", deleted);
        return m;
    }

    private void count(IbModule module, int deletedFlag) {
        byModule.computeIfAbsent(module.getArtifactId(), k -> new int[2])[deletedFlag]++;
    }

    /** output dir (repo-relative) the resource belongs to, or null when not a declared resource. */
    private String outputDirFor(String rel, IbModule module) {
        if (inAny(rel, module.getResourceDirs()))
            return module.getOutputDir();
        if (inAny(rel, module.getTestResourceDirs()))
            return module.getTestOutputDir() != null ? module.getTestOutputDir() : module.getOutputDir();
        return null;
    }

    /** the resource path relative to its resource dir (keeps the in-jar layout). */
    private String subPath(String rel, IbModule module, String outDir) {
        for (String dir : concat(module.getResourceDirs(), module.getTestResourceDirs())) {
            if (rel.startsWith(dir + "/"))
                return rel.substring(dir.length() + 1);
        }
        // not under any dir (defensive): fall back to the module-relative path
        String basedir = module.getBasedir() == null ? "" : module.getBasedir();
        String moduleRel = !basedir.isEmpty() && rel.startsWith(basedir + "/")
                ? rel.substring(basedir.length() + 1) : rel;
        return moduleRel.contains("/") ? moduleRel.substring(moduleRel.lastIndexOf('/') + 1) : moduleRel;
    }

    private static boolean inAny(String rel, List<String> dirs) {
        if (dirs == null)
            return false;
        for (String dir : dirs)
            if (rel.startsWith(dir + "/"))
                return true;
        return false;
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> out = new ArrayList<>(a == null ? List.of() : a);
        if (b != null)
            out.addAll(b);
        return out;
    }
}
