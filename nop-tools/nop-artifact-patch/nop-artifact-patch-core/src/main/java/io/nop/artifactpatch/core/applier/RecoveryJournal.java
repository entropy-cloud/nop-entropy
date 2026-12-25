package io.nop.artifactpatch.core.applier;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.digest.LogicalDigester;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Resource-level recovery journal (design §7.5): JSONL append-only file under
 * {@code <dest>/.nop-artifact-patch/journal-<run-id>.jsonl}. First line is the
 * header (run, preSnapshot digest); each later line is one full resource
 * state record with a checksum over the canonical record body. Tail lines
 * with a broken checksum are dropped at recovery time.
 */
public final class RecoveryJournal {
    public static final String PLANNED = "PLANNED";
    public static final String PREPARED = "PREPARED";
    public static final String COMMITTING = "COMMITTING";
    public static final String COMMITTED = "COMMITTED";
    public static final String FINISHED = "FINISHED";

    private final Path journalFile;
    private boolean headerWritten;

    public RecoveryJournal(Path journalFile) {
        this.journalFile = journalFile;
    }

    public Path file() {
        return journalFile;
    }

    /** Writes (or overwrites) the header line. Called once per run. */
    public synchronized void writeHeader(Map<String, Object> header) throws IOException {
        if (headerWritten)
            return;
        Files.createDirectories(journalFile.getParent());
        String line = canonicalLine(header);
        Files.writeString(journalFile, line + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        fsync(journalFile);
        headerWritten = true;
    }

    /** Appends one resource state record and fsyncs (design §7.5 discipline). */
    public synchronized void appendRecord(Map<String, Object> record) throws IOException {
        String line = canonicalLine(record);
        Files.writeString(journalFile, line + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        fsync(journalFile);
    }

    /** Reads all parseable lines; tail lines with invalid checksum are dropped. */
    public static List<Map<String, Object>> readLines(Path journalFile) throws IOException {
        if (!Files.exists(journalFile))
            throw new ArtifactPatchException(ArtifactPatchErrors.JOURNAL_INVALID,
                    "journal file missing").param("path", journalFile.toString());
        List<Map<String, Object>> out = new ArrayList<>();
        for (String line : Files.readAllLines(journalFile, StandardCharsets.UTF_8)) {
            if (line.isBlank())
                continue;
            Map<String, Object> rec = parseLine(line);
            if (rec != null)
                out.add(rec);
        }
        return out;
    }

    /**
     * Parses one JSONL line; returns null when the checksum or JSON is broken
     * (tail corruption tolerance, design §7.5).
     */
    static Map<String, Object> parseLine(String line) {
        try {
            var obj = io.nop.artifactpatch.core.json.CanonicalJson.parse(line.getBytes(StandardCharsets.UTF_8));
            if (!(obj instanceof Map<?, ?> m))
                return null;
            Object checksum = m.get("checksum");
            if (!(checksum instanceof String cs))
                return null;
            Map<String, Object> body = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet())
                if (!"checksum".equals(e.getKey()))
                    body.put((String) e.getKey(), e.getValue());
            byte[] canonical = io.nop.artifactpatch.core.json.CanonicalJson.write(body);
            String expected = LogicalDigester.bytesToHex(
                    LogicalDigester.sha256().digest(canonical));
            return expected.equals(cs) ? body : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Canonical JSONL line: sorted-key canonical body + checksum field. */
    static String canonicalLine(Map<String, Object> record) {
        Map<String, Object> sorted = new java.util.TreeMap<>(record);
        byte[] body = io.nop.artifactpatch.core.json.CanonicalJson.write(sorted);
        String checksum = LogicalDigester.bytesToHex(
                LogicalDigester.sha256().digest(body));
        Map<String, Object> withChecksum = new java.util.TreeMap<>(record);
        withChecksum.put("checksum", checksum);
        return new String(io.nop.artifactpatch.core.json.CanonicalJson.write(withChecksum),
                StandardCharsets.UTF_8);
    }

    private static void fsync(Path p) throws IOException {
        try (FileChannel ch = FileChannel.open(p, java.nio.file.StandardOpenOption.READ)) {
            ch.force(true);
        }
    }

    /** Header key helpers shared with the applier. */
    public static Map<String, Object> header(String run, String baseSetDigest,
            String targetSetDigest, String preSnapshotDigest) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "header");
        m.put("run", run);
        m.put("baseSet", baseSetDigest);
        m.put("targetSet", targetSetDigest);
        m.put("preSnapshotDigest", preSnapshotDigest);
        return m;
    }

    public static Map<String, Object> record(String run, String type, String state,
            String resourceType, String resourceId, String path,
            String beforeSha, String afterSha) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "resource");
        m.put("run", run);
        m.put("state", state);
        m.put("resourceType", resourceType);
        m.put("resourceId", resourceId);
        m.put("path", path);
        m.put("before", beforeSha);
        m.put("after", afterSha);
        return m;
    }
}
