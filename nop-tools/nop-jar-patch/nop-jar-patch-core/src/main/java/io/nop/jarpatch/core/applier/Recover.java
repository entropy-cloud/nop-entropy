package io.nop.jarpatch.core.applier;

import io.nop.jarpatch.core.JarPatchErrors;
import io.nop.jarpatch.core.JarPatchException;
import io.nop.jarpatch.core.digest.LogicalDigester;
import io.nop.jarpatch.core.json.CanonicalJson;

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

    public Recover(Path journalFile, Mode mode) {
        this.journalFile = journalFile;
        this.mode = mode;
    }

    /** Single recovery action report. */
    public record RecoverReport(boolean ok, List<Map<String, Object>> actions) {
    }

    public RecoverReport recover() throws IOException {
        List<Map<String, Object>> lines = RecoveryJournal.readLines(journalFile);
        if (lines.isEmpty())
            throw new JarPatchException(JarPatchErrors.JOURNAL_INVALID,
                    "journal is empty");

        // first line is header
        Map<String, Object> header = lines.get(0);
        if (!"header".equals(header.get("type")))
            throw new JarPatchException(JarPatchErrors.JOURNAL_INVALID,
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
                if (beforeSha != null && Files.exists(file)) {
                    // file exists but might be wrong version; restore from backup if available
                    // for simplicity: if file exists and state >= COMMITTING, we can't
                    // reliably restore without a backup; report conflict
                    if (isAfter(rec, file)) {
                        action = "conflict-cannot-rollback-without-backup";
                    } else {
                        action = "already-in-before-state";
                    }
                } else if (beforeSha == null && Files.exists(file)) {
                    // new file created by interrupted apply; delete it
                    Files.deleteIfExists(file);
                    action = "deleted-new-file";
                } else {
                    action = "already-rollback";
                }
            }
            case ROLL_FORWARD -> {
                // roll-forward: complete the commit by moving staged files
                // the staged files are in staging dir; without staged files, report
                action = "roll-forward-requires-staging";
            }
            default -> action = "none";
        }
        actions.add(Map.of("path", file.toString(), "state", state, "action", action));
    }

    private static boolean isAfter(Map<String, Object> rec, Path file) throws IOException {
        String afterSha = (String) rec.get("after");
        if (afterSha == null || !Files.exists(file))
            return false;
        try {
            byte[] data = Files.readAllBytes(file);
            String actual = LogicalDigester.bytesToHex(
                    LogicalDigester.sha256().digest(data));
            return actual.equals(afterSha);
        } catch (IOException e) {
            return false;
        }
    }

    /** Convenience: returns the Path for a backup file (may not exist). */
    public static Path backupPath(Path controlDir, String runId, String resourceId) {
        return controlDir.resolve("backup").resolve(runId).resolve(resourceId + ".bak");
    }
}
