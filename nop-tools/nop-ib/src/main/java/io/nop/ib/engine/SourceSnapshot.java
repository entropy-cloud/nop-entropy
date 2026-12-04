package io.nop.ib.engine;

import io.nop.ib.NopIbException;
import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.util.AtomicFiles;
import io.nop.ib.util.FastHash;


import java.io.IOException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * design 12 §2.1: ib's own dirty-state tracking for Java sources — a persisted
 * per-file snapshot (length, mtimeMs, FastHash) consulted instead of git.
 *
 * <p>Detection is a three-stage filter:
 * <ol>
 *   <li><b>stat prefilter</b> — length and mtimeMs both match the snapshot →
 *       clean, zero content IO;</li>
 *   <li><b>content confirm</b> — stat drift reads the file and hashes it
 *       (FastHash, xxHash family): identical hash = mtime-only drift (touch),
 *       snapshot stat refreshed, still clean; different hash = dirty;</li>
 *   <li><b>deletion</b> — snapshotted but absent on disk = deleted (feeds the
 *       existing I4 deletion sweep).</li>
 * </ol>
 *
 * <p>First run (no snapshot) hashes everything once and persists — honest
 * bootstrap. A corrupt snapshot is treated as absent (full rescan) rather than
 * an error: the snapshot is a cache, never a correctness authority.
 *
 * <p>Residual risk (watch-only, same class as Gradle/Bazel): a content change
 * that leaves BOTH length and mtimeMs untouched escapes one detection window.
 */
public final class SourceSnapshot {

    private static final String FILE = "source-snapshot.json";
    private static final String FORMAT = "1";
    /**
     * System property controlling periodic content re-verification of stat-unchanged
     * files (milliseconds). Default {@link Long#MAX_VALUE} disables periodic full
     * re-hashing unless explicitly configured; {@code <= 0} forces content hashing on
     * every scan of the targeted modules (DF-05).
     */
    public static final String VERIFY_INTERVAL_PROP = "nop.ib.snapshot.verifyIntervalMs";

    /** path (repo-relative) -> stat+hash record. */
    private final Map<String, Entry> entries = new HashMap<>();
    // review F4: deletions detected by scan must converge — they are removed from
    // entries at the successful save point, otherwise the deleted path would be
    // re-reported forever (no git-style self-healing exists anymore)
    private final java.util.Set<String> pendingDeleted = new java.util.HashSet<>();
    private final Path storeFile;
    private boolean loaded;
    private boolean dirty;

    public static final class Entry {
        public long length;
        public long mtimeMs;
        public String hash; // FastHash as hex
        /** wall-clock ms when this file's content hash was last verified (per-file, never cross-module). */
        public long verifiedAtMs;
    }

    public SourceSnapshot(IbEngine engine) {
        this.storeFile = engine.getRepoRoot().resolve(".nop-ib").resolve(FILE);
    }

    private synchronized void ensureLoaded() {
        if (loaded)
            return;
        loaded = true;
        if (!Files.isRegularFile(storeFile))
            return;
        try {
            Map<String, Object> root = JsonIn.asMapOrEmpty(JsonIn.parse(Files.readString(storeFile)));
            if (!FORMAT.equals(String.valueOf(root.get("formatVersion"))))
                return; // foreign format: full rescan
            Map<String, Object> map = (Map<String, Object>) root.get("entries");
            if (map == null)
                return;
            for (Map.Entry<String, Object> e : map.entrySet()) {
                Map<String, Object> rec = (Map<String, Object>) e.getValue();
                Entry entry = new Entry();
                entry.length = ((Number) rec.get("length")).longValue();
                entry.mtimeMs = ((Number) rec.get("mtimeMs")).longValue();
                entry.hash = String.valueOf(rec.get("hash"));
                Object ver = rec.get("verifiedAtMs");
                entry.verifiedAtMs = ver instanceof Number n ? n.longValue() : 0L;
                entries.put(e.getKey(), entry);
            }
        } catch (Exception e) {
            // corrupt snapshot = absent (design 12 §2.1): honest full rescan
            entries.clear();
        }
    }

    /** True when a snapshot file has been persisted for this repo. */
    public synchronized boolean exists() {
        return Files.isRegularFile(storeFile);
    }

    /**
     * Scans the given modules' main+test source roots ({@code .java}) and
     * main+test resource roots (all regular files), returning dirty (modified or
     * new) repo-relative paths sorted. Deletions are tracked internally and
     * converged on {@link #save()}.
     */
    public synchronized Result scan(IbModel model, java.util.Collection<String> moduleIds) {
        return scan(model, moduleIds, true);
    }

    /**
     * Source-only scan for the {@code --paths} compile-coverage expansion
     * (design 12 §2.2: the expansion is {@code *.java} under declared source
     * roots). Resource roots are deliberately skipped here: they are neither
     * compilation units nor part of this run's resource-sync scope, so advancing
     * their snapshot entries would silently mark them handled while their target
     * copies stayed stale. Bare/unspecified commands keep using {@link #scan}.
     */
    public synchronized Result scanSources(IbModel model, java.util.Collection<String> moduleIds) {
        return scan(model, moduleIds, false);
    }

    private synchronized Result scan(IbModel model, java.util.Collection<String> moduleIds,
                                     boolean includeResources) {
        ensureLoaded();
        long nowMs = System.currentTimeMillis();
        long verifyIntervalMs = verifyIntervalMs();
        TreeSet<String> seen = new TreeSet<>();
        TreeSet<String> dirty = new TreeSet<>();
        List<String> scannedRootPrefixes = new java.util.ArrayList<>();
        Path repoRoot = Path.of(model.getRepoRoot());
        for (String moduleId : moduleIds) {
            IbModule module = model.module(moduleId);
            if (module == null)
                continue;
            List<String> javaRoots = new java.util.ArrayList<>();
            if (module.getSourceDir() != null)
                javaRoots.add(module.getSourceDir());
            if (module.getTestSourceDir() != null)
                javaRoots.add(module.getTestSourceDir());
            // build-helper additional roots are source roots too (design 05 §2:
            // additionalSourceDirectories); without them a dirty .java there was
            // invisible to the working-tree expansion.
            javaRoots.addAll(module.getAdditionalSourceDirs());
            javaRoots.addAll(module.getAdditionalTestSourceDirs());
            for (String root : javaRoots) {
                addRootPrefix(scannedRootPrefixes, root);
                Path dir = model.resolve(root).toPath();
                if (!Files.isDirectory(dir))
                    continue;
                try (var stream = Files.walk(dir)) {
                    stream.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".java")).forEach(p -> {
                        String rel = repoRoot.relativize(p).toString().replace('\\', '/');
                        seen.add(rel);
                        if (isDirty(p, rel, nowMs, verifyIntervalMs))
                            dirty.add(rel);
                    });
                } catch (IOException e) {
                    throw new NopIbException("snapshot IO failure: " + e.getMessage(), e);
                }
            }
            if (includeResources) {
                List<String> resRoots = new java.util.ArrayList<>();
                if (module.getResourceDirs() != null)
                    resRoots.addAll(module.getResourceDirs());
                if (module.getTestResourceDirs() != null)
                    resRoots.addAll(module.getTestResourceDirs());
                for (String root : resRoots) {
                    addRootPrefix(scannedRootPrefixes, root);
                    Path dir = model.resolve(root).toPath();
                    if (!Files.isDirectory(dir))
                        continue;
                    try (var stream = Files.walk(dir)) {
                        stream.filter(Files::isRegularFile).forEach(p -> {
                            String rel = repoRoot.relativize(p).toString().replace('\\', '/');
                            seen.add(rel);
                            if (isDirty(p, rel, nowMs, verifyIntervalMs))
                                dirty.add(rel);
                        });
                    } catch (IOException e) {
                        throw new NopIbException("snapshot IO failure: " + e.getMessage(), e);
                    }
                }
            }
        }
        // deletions: snapshotted under any scanned module's declared source/resource
        // roots (compatible with empty basedir single-module repos and resource files)
        // but gone on disk.
        TreeSet<String> deleted = new TreeSet<>();
        for (String known : entries.keySet()) {
            if (seen.contains(known))
                continue;
            if (matchesAnyPrefix(known, scannedRootPrefixes)) {
                deleted.add(known);
            }
        }
        pendingDeleted.addAll(deleted);
        return new Result(dirty, deleted);
    }

    private static long verifyIntervalMs() {
        String raw = System.getProperty(VERIFY_INTERVAL_PROP);
        if (raw == null || raw.isBlank())
            return Long.MAX_VALUE;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return Long.MAX_VALUE;
        }
    }

    private static void addRootPrefix(List<String> prefixes, String root) {
        if (root == null)
            return;
        String norm = root.replace('\\', '/');
        while (norm.startsWith("./"))
            norm = norm.substring(2);
        while (norm.endsWith("/"))
            norm = norm.substring(0, norm.length() - 1);
        prefixes.add(norm.isEmpty() ? "" : norm + "/");
    }

    private static boolean matchesAnyPrefix(String rel, List<String> prefixes) {
        for (String prefix : prefixes) {
            if (prefix.isEmpty() || rel.startsWith(prefix))
                return true;
        }
        return false;
    }

    private boolean isDirty(Path file, String rel, long nowMs, long verifyIntervalMs) {
        try {
            var attrs = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class);
            Entry old = entries.get(rel);
            boolean statMatches = old != null
                    && old.length == attrs.size()
                    && old.mtimeMs == attrs.lastModifiedTime().toMillis();
            boolean forceVerify = old != null
                    && (verifyIntervalMs <= 0L
                    || (verifyIntervalMs < Long.MAX_VALUE && nowMs - old.verifiedAtMs >= verifyIntervalMs));
            if (statMatches && !forceVerify)
                return false; // stat prefilter hit: clean, zero content IO
            byte[] content = Files.readAllBytes(file);
            String hash = Long.toHexString(FastHash.hash(content));
            if (old != null && old.hash.equals(hash)) {
                // mtime-only drift (touch) or periodic verify confirmed clean
                old.length = attrs.size();
                old.mtimeMs = attrs.lastModifiedTime().toMillis();
                old.verifiedAtMs = nowMs;
                dirty = true;
                return false;
            }
            Entry next = old != null ? old : new Entry();
            next.length = attrs.size();
            next.mtimeMs = attrs.lastModifiedTime().toMillis();
            next.hash = hash;
            next.verifiedAtMs = nowMs;
            entries.put(rel, next);
            dirty = true;
            return true;
        } catch (IOException e) {
            throw new NopIbException("snapshot IO failure: " + e.getMessage(), e);
        }
    }

    /**
     * Persist the refreshed snapshot. design 12 §2.4: called only from success
     * paths. review F4: confirmed deletions are removed here so the change set
     * converges. review F6: atomic write (temp + ATOMIC_MOVE) and quiet
     * degradation — a snapshot write failure must never turn a successful
     * compile into a failed return; the next run simply rescans.
     *
     * @return false when persistence failed (degraded, non-fatal)
     */
    public synchronized boolean save() {
        if (!dirty && pendingDeleted.isEmpty())
            return true;
        try {
            entries.keySet().removeAll(pendingDeleted);
            pendingDeleted.clear();
            Files.createDirectories(storeFile.getParent());
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("formatVersion", FORMAT);
            Map<String, Object> map = new TreeMap<>();
            for (Map.Entry<String, Entry> e : new TreeMap<>(entries).entrySet()) {
                Map<String, Object> rec = new LinkedHashMap<>();
                rec.put("length", e.getValue().length);
                rec.put("mtimeMs", e.getValue().mtimeMs);
                rec.put("hash", e.getValue().hash);
                rec.put("verifiedAtMs", e.getValue().verifiedAtMs);
                map.put(e.getKey(), rec);
            }
            root.put("entries", map);
            AtomicFiles.writeString(storeFile, JsonOut.write(root));
            dirty = false;
            return true;
        } catch (IOException e) {
            // review F6: degrade quietly — snapshot is a cache, never a
            // correctness authority; the next run rescans
            pendingDeleted.clear();
            dirty = false;
            return false;
        }
    }

    public record Result(java.util.Set<String> dirtyFiles, java.util.Set<String> deletedFiles) {
    }
}
