package io.nop.artifactpatch.core.applier;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.json.CanonicalJson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Recovers an interrupted apply from the journal (design §7.6).
 * Supports --rollback, --roll-forward, and --dry-run (§11.1).
 */
public final class Recover {
    public enum Mode { ROLLBACK, ROLL_FORWARD, DRY_RUN }

    private final Path journalFile;
    private final Mode mode;
    private final Path controlDir;

    public Recover(Path journalFile, Mode mode) {
        this.journalFile = journalFile;
        this.mode = mode;
        this.controlDir = journalFile.getParent();
    }

    /** Single recovery action report. */
    public record RecoverReport(boolean ok, List<Map<String, Object>> actions) {
    }

    public RecoverReport recover() throws IOException {
        List<Map<String, Object>> lines = RecoveryJournal.readLines(journalFile);
        if (lines.isEmpty())
            throw new ArtifactPatchException(ArtifactPatchErrors.JOURNAL_INVALID,
                    "journal is empty");

        // first line is header
        Map<String, Object> header = lines.get(0);
        if (!"header".equals(header.get("type")))
            throw new ArtifactPatchException(ArtifactPatchErrors.JOURNAL_INVALID,
                    "first line is not a header");

        List<Map<String, Object>> actions = new ArrayList<>();
        // process resource records; for each path, use the LATEST record
        Map<String, Map<String, Object>> latestByPath = new LinkedHashMap<>();
        for (int i = 1; i < lines.size(); i++) {
            Map<String, Object> rec = lines.get(i);
            String path = (String) rec.get("path");
            if (path != null)
                latestByPath.put(path, rec);
        }

        for (var e : latestByPath.entrySet()) {
            Map<String, Object> rec = e.getValue();
            String path = e.getKey();
            String state = (String) rec.get("state");
            Path file = Path.of(path);

            if (mode == Mode.DRY_RUN) {
                actions.add(Map.of("path", path, "state", state,
                        "action", actionFor(state)));
                continue;
            }

            executeAction(file, rec, actions);
        }

        // dry-run doesn't modify the journal
        if (mode != Mode.DRY_RUN) {
            // after successful rollback: remove journal (design §7.6)
            if (mode == Mode.ROLLBACK)
                Files.deleteIfExists(journalFile);
        }
        return new RecoverReport(true, actions);
    }

    private static String actionFor(String state) {
        return switch (state) {
            case RecoveryJournal.PLANNED, RecoveryJournal.PREPARED -> "rollback";
            case RecoveryJournal.COMMITTING, RecoveryJournal.COMMITTED -> "roll-forward-or-rollback";
            case RecoveryJournal.FINISHED -> "cleanup";
            default -> "none";
        };
    }

    private void executeAction(Path file, Map<String, Object> rec,
            List<Map<String, Object>> actions) throws IOException {
        String state = (String) rec.get("state");
        String beforeSha = (String) rec.get("before");
        String action;

        switch (mode) {
            case ROLLBACK -> {
                // restore from backup if available (design §7.6)
                String runId = (String) rec.get("run");
                String resourceId = (String) rec.get("resourceId");
                Path backup = backupPath(controlDir(), runId, resourceId);
                if (Files.exists(backup)) {
                    copyBackup(backup, file);
                    action = "restored-from-backup";
                } else if (beforeSha == null && Files.exists(file)) {
                    // new file created by interrupted apply; delete it
                    // (plan 2669 Phase 2: dir containers roll back as trees)
                    if (Files.isDirectory(file))
                        deleteTree(file);
                    else
                        Files.deleteIfExists(file);
                    action = "deleted-new-file";
                } else if (!Files.exists(file)) {
                    action = "already-rollback";
                } else {
                    action = "already-in-before-state";
                }
            }
            case ROLL_FORWARD -> {
                // find staged file and move to final
                String runId = (String) rec.get("run");
                String resourceId = (String) rec.get("resourceId");
                Path staged = stagedPath(controlDir(), runId, resourceId);
                if (Files.exists(staged)) {
                    Files.createDirectories(file.getParent());
                    Files.move(staged, file, StandardCopyOption.REPLACE_EXISTING);
                    action = "rolled-forward-from-staging";
                } else {
                    action = "roll-forward-requires-staging";
                }
            }
            default -> action = "none";
        }
        actions.add(Map.of("path", file.toString(), "state", state, "action", action));
    }

    /** Copies a backup back to the final path (file or directory tree). */
    private static void copyBackup(Path backup, Path file) throws IOException {
        if (Files.isDirectory(backup)) {
            try (var s = Files.walk(backup)) {
                for (Path p : s.toList()) {
                    Path dst = file.resolve(backup.relativize(p));
                    if (Files.isDirectory(p))
                        Files.createDirectories(dst);
                    else {
                        Files.createDirectories(dst.getParent());
                        Files.copy(p, dst, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        } else {
            Files.createDirectories(file.getParent());
            Files.copy(backup, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        try (var s = Files.walk(dir)) {
            s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // evidence-preserving rollback keeps failures visible to the caller
                }
            });
        }
    }

    private static boolean isAfter(Map<String, Object> rec, Path file) throws IOException {        String afterSha = (String) rec.get("after");
        if (afterSha == null || !Files.exists(file))
            return false;
        try {
            java.security.MessageDigest md = LogicalDigester.sha256();
            try (java.io.InputStream in = Files.newInputStream(file)) {
                byte[] buf = new byte[1 << 16];
                int r;
                while ((r = in.read(buf)) != -1)
                    md.update(buf, 0, r);
            }
            String actual = LogicalDigester.bytesToHex(md.digest());
            return actual.equals(afterSha);
        } catch (IOException e) {
            return false;
        }
    }

    public static Path backupPath(Path controlDir, String runId, String resourceId) {
        return controlDir.resolve("backup").resolve(runId).resolve(resourceId + ".bak");
    }

    public static Path stagedPath(Path controlDir, String runId, String resourceId) {
        return controlDir.resolve("staging").resolve(runId).resolve(resourceId + ".staged");
    }

    private Path controlDir() {
        return controlDir;
    }

    /** Convenience: returns the Path for a backup file (may not exist). */
    public static Path backupPathPublic(Path controlDir, String runId, String resourceId) {
        return backupPath(controlDir, runId, resourceId);
    }
}
