package io.nop.ib.model;

import io.nop.ib.NopIbException;
import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;
import io.nop.ib.util.AtomicFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;

/**
 * Load/save {@code .nop-ib/model.json} plus staleness detection by pom re-hash
 * (design 05 §5.3: any pom change invalidates the model; a stale model makes
 * every fast-path conclusion invalid).
 */
public final class ModelStore {
    public static final String STATE_DIR = ".nop-ib";
    public static final String MODEL_FILE = "model.json";

    private final Path repoRoot;

    public ModelStore(Path repoRoot) {
        this.repoRoot = repoRoot;
    }

    public Path modelFile() {
        return repoRoot.resolve(STATE_DIR).resolve(MODEL_FILE);
    }

    public boolean exists() {
        return Files.isRegularFile(modelFile());
    }

    public IbModel load() {
        Path file = modelFile();
        if (!Files.isRegularFile(file))
            throw new NopIbException("model.json not found; run 'nop-ib model refresh' first");
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            return IbModel.fromMap(JsonIn.asMapOrEmpty(JsonIn.parse(text)));
        } catch (IOException e) {
            throw new NopIbException("failed to read " + file, e);
        } catch (RuntimeException e) {
            // audit IB-A-044 (plan 2602): a corrupted/unparseable model.json must
            // tell the operator how to recover, not surface a bare parser error
            throw new NopIbException("model.json is corrupt or unreadable ("
                    + e.getClass().getSimpleName() + ": " + e.getMessage()
                    + "); run 'nop-ib model refresh' to regenerate", e);
        }
    }

    @SuppressWarnings("unchecked")
    public void save(IbModel model) {
        Path file = modelFile();
        try {
            AtomicFiles.writeString(file, JsonOut.write(model.toMap()));
        } catch (IOException e) {
            throw new NopIbException("failed to write " + file, e);
        }
    }

    /**
     * Staleness check: re-hash every recorded pom, detect poms ADDED after the
     * and detect a JDK toolchain change (wave6 audit F8 — recorded but never
     * compared). New-module coverage is enforced at PLAN time instead (wave6
     * revision: a pom on disk outside the recorded reactor is NOT staleness —
     * profile-gated/aggregator poms are legitimately unrecorded and plain mvn
     * does not build them either; ScopePlanner routes changed sources outside
     * reactor modules to the Maven fallback, which covers the new-module case
     * without false positives). Returns null when fresh, else a
     * reason string. Also stale when the recorded repo root differs from this
     * one. Maven-version and dumpSha256 revalidation stay at explicit
     * {@code model refresh} / {@code cache verify} only: an {@code mvn -v}
     * subprocess per command would triple the noop cost (design 05 §5.3 note).
     */
    public String stalenessReason(IbModel model) {
        if (!repoRoot.toString().equals(model.getRepoRoot())
                && !sameRealRoot(model.getRepoRoot()))
            return "model was built for a different repo root: " + model.getRepoRoot();
        // DF-16 (CORE-14): compare current JVM against recorded ibRuntimeJdk when present
        // (avoids permanent false staleness when Maven runs on a different JDK toolchain
        // than the ib service JVM); fall back to model.jdkVersion for legacy model.json files.
        String expectedJdk = model.getIbRuntimeJdk() != null && !model.getIbRuntimeJdk().isBlank()
                ? model.getIbRuntimeJdk() : model.getJdkVersion();
        if (expectedJdk != null && !expectedJdk.isBlank()) {
            String modelJdkVersion = expectedJdk.split(",")[0].trim();
            String nowJdk = System.getProperty("java.version");
            if (nowJdk != null && !nowJdk.equals(modelJdkVersion))
                return "jdk changed since refresh: model=" + modelJdkVersion + " now=" + nowJdk;
        }
        for (Map.Entry<String, String> e : model.getPomHashes().entrySet()) {
            Path pom = repoRoot.resolve(e.getKey());
            if (!Files.isRegularFile(pom))
                return "pom missing: " + e.getKey();
            String now = contentHash(pom);
            if (!now.equals(e.getValue()))
                return "pom changed: " + e.getKey();
        }
        return null;
    }


    /**
     * wave 11 fix (alias staleness): a symlinked submission path (e.g.
     * ~/sources/x vs /Volumes/data/sources/x) used to string-compare unequal
     * and force a permanent Maven fallback even though the model was built for
     * the very same worktree. Compare the real (resolved) paths instead —
     * falls back to plain string compare when either side cannot be resolved.
     */
    private boolean sameRealRoot(String modelRoot) {
        try {
            return repoRoot.toRealPath().equals(Path.of(modelRoot).toRealPath());
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Change-detection hash of a file (XXH64, 16-char hex, DF-17/ARCH-07).
     */
    public static String contentHash(Path file) {
        return io.nop.ib.util.FastHash.hexOf(file);
    }

    public static String contentHash(byte[] bytes) {
        return io.nop.ib.util.FastHash.hex(bytes);
    }

    /** @deprecated Use {@link #contentHash(Path)} — returns XXH64, not SHA-256. */
    @Deprecated
    public static String sha256(Path file) {
        return contentHash(file);
    }

    /** @deprecated Use {@link #contentHash(byte[])} — returns XXH64, not SHA-256. */
    @Deprecated
    public static String sha256(byte[] bytes) {
        return contentHash(bytes);
    }

    public static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
