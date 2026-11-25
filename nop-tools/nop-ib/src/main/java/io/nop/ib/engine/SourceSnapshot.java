package io.nop.ib.engine;

import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.util.FastHash;

import java.io.IOException;
import java.io.UncheckedIOException;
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

    /** path (repo-relative) -> stat+hash record. */
    private final Map<String, Entry> entries = new HashMap<>();
    private final Path storeFile;
    private boolean loaded;
    private boolean dirty;

    public static final class Entry {
        public long length;
        public long mtimeMs;
        public String hash; // FastHash as hex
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
                entries.put(e.getKey(), entry);
            }
        } catch (Exception e) {
            // corrupt snapshot = absent (design 12 §2.1): honest full rescan
            entries.clear();
        }
    }

    /** True when at least one save() has persisted entries for this repo. */
    public synchronized boolean exists() {
        ensureLoaded();
        return !entries.isEmpty();
    }

    /**
     * Scans the given modules' main+test source roots and returns the dirty
     * (modified or new) {@code .java} paths, repo-relative, sorted. Deletions
     * are tracked internally (feed {@link #deletedFiles()}).
     */
    public synchronized Result scan(IbModel model, java.util.Collection<String> moduleIds) {
        ensureLoaded();
        TreeSet<String> seen = new TreeSet<>();
        TreeSet<String> dirty = new TreeSet<>();
        for (String moduleId : moduleIds) {
            IbModule module = model.module(moduleId);
            if (module == null)
                continue;
            List<String> roots = new java.util.ArrayList<>();
            if (module.getSourceDir() != null)
                roots.add(module.getSourceDir());
            if (module.getTestSourceDir() != null)
                roots.add(module.getTestSourceDir());
            for (String root : roots) {
                Path dir = model.resolve(root).toPath();
                if (!Files.isDirectory(dir))
                    continue;
                try (var stream = Files.walk(dir)) {
                    stream.filter(p -> p.toString().endsWith(".java")).forEach(p -> {
                        String rel = Path.of(model.getRepoRoot()).relativize(p).toString();
                        seen.add(rel);
                        if (isDirty(p, rel))
                            dirty.add(rel);
                    });
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }
        // deletions: snapshotted in these modules' source dirs but gone on disk.
        // Conservative: report snapshot entries that were not seen and live under
        // a scanned module (path prefix check avoids a full module map walk).
        TreeSet<String> deleted = new TreeSet<>();
        for (String known : entries.keySet()) {
            if (seen.contains(known))
                continue;
            for (String moduleId : moduleIds) {
                IbModule module = model.module(moduleId);
                if (module != null && !module.getBasedir().isEmpty()
                        && known.startsWith(module.getBasedir() + "/")
                        && known.endsWith(".java")) {
                    deleted.add(known);
                    break;
                }
            }
        }
        Result result = new Result(dirty, deleted);
        return result;
    }

    private boolean isDirty(Path file, String rel) {
        try {
            var attrs = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class);
            Entry old = entries.get(rel);
            if (old != null && old.length == attrs.size() && old.mtimeMs == attrs.lastModifiedTime().toMillis())
                return false; // stat prefilter hit: clean, zero content IO
            byte[] content = Files.readAllBytes(file);
            String hash = Long.toHexString(FastHash.hash(content));
            if (old != null && old.hash.equals(hash)) {
                // mtime-only drift (touch): refresh stat, still clean
                old.length = attrs.size();
                old.mtimeMs = attrs.lastModifiedTime().toMillis();
                dirty = true;
                return false;
            }
            Entry next = old != null ? old : new Entry();
            next.length = attrs.size();
            next.mtimeMs = attrs.lastModifiedTime().toMillis();
            next.hash = hash;
            entries.put(rel, next);
            dirty = true;
            return true;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Persist the refreshed snapshot after a successful compile. */
    public synchronized void save() {
        if (!dirty)
            return;
        try {
            Files.createDirectories(storeFile.getParent());
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("formatVersion", FORMAT);
            Map<String, Object> map = new TreeMap<>();
            for (Map.Entry<String, Entry> e : new TreeMap<>(entries).entrySet()) {
                Map<String, Object> rec = new LinkedHashMap<>();
                rec.put("length", e.getValue().length);
                rec.put("mtimeMs", e.getValue().mtimeMs);
                rec.put("hash", e.getValue().hash);
                map.put(e.getKey(), rec);
            }
            root.put("entries", map);
            Files.writeString(storeFile, JsonOut.write(root),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            dirty = false;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public record Result(java.util.Set<String> dirtyFiles, java.util.Set<String> deletedFiles) {
    }
}
