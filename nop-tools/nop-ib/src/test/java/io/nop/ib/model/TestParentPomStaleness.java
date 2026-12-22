package io.nop.ib.model;

import io.nop.ib.NopIbException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DEF-1141 anchored regression (toolkit-contract:1.4.7 cross-repo bump
 * precedent): the repo-root parent pom is skipped as a refresh module
 * (aggregator dump shape) but carries inherited properties
 * ({@code <toolkit.version>}) that pin every child's effective dependencies.
 * {@code collectPomHashes} used to derive its key set ONLY from recorded
 * modules, so the root pom never entered {@code pomHashes} and
 * {@link ModelStore#stalenessReason} could not see a parent-pom version bump —
 * the fast path kept serving the pre-bump externalArtifacts classpath and ib
 * test compile-red on missing new-version symbols while mvn resolved green.
 */
class TestParentPomStaleness {

    private record Env(Path repo, ModelStore store, IbModel model, ModelRefresher refresher) {
    }

    /** multi-module shape: root aggregator module is skipped by refresh. */
    private Env setup() throws Exception {
        Path repo = Files.createTempDirectory("ib-def1141");
        // mirror the refresh skip: modules recorded for a/ only, no basedir=""
        // entry — the shape that left pom.xml unhashed before the fix
        Path childPom = repo.resolve("a/pom.xml");
        Files.createDirectories(childPom.getParent());
        Files.writeString(childPom, "<project><artifactId>a</artifactId></project>",
                StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("pom.xml"),
                "<project><properties><toolkit.version>1.4.6</toolkit.version></properties></project>",
                StandardCharsets.UTF_8);
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.setJdkVersion(System.getProperty("java.version") + ", vendor: test");
        IbModule mod = new IbModule();
        mod.setGroupId("g");
        mod.setArtifactId("a");
        mod.setVersion("1");
        mod.setBasedir("a");
        mod.setPomHash(ModelStore.contentHash(childPom));
        model.addModule(mod);
        model.getPomHashes().putAll(new ModelRefresher(repo).collectPomHashes(model));
        return new Env(repo, new ModelStore(repo), model, new ModelRefresher(repo));
    }

    /** the fix's core pin: the root pom IS in the staleness set. */
    @Test
    void rootPomHashPresentEvenWhenRootModuleSkipped() throws Exception {
        Env env = setup();
        assertTrue(env.model().getPomHashes().containsKey("pom.xml"),
                "repo-root parent pom must be hashed (DEF-1141)");
        assertEquals(ModelStore.contentHash(env.repo().resolve("pom.xml")),
                env.model().getPomHashes().get("pom.xml"));
    }

    /** end-to-end pin: editing ONLY the parent pom property trips staleness. */
    @Test
    void parentPomPropertyBumpIsStale() throws Exception {
        Env env = setup();
        Files.writeString(env.repo().resolve("pom.xml"),
                "<project><properties><toolkit.version>1.4.7</toolkit.version></properties></project>",
                StandardCharsets.UTF_8);
        String reason = env.store().stalenessReason(env.model());
        assertNotNull(reason, "parent-pom property bump must invalidate the model");
        assertTrue(reason.contains("pom changed: pom.xml"), reason);
    }

    /** DEF-1141 rollout guard: pre-fix ("1") models carry no root pom hash and
     *  must be rejected at load with recovery guidance — never silently served. */
    @Test
    void preFixModelFormatIsRejectedAtLoad() {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("formatVersion", "1"); // literal pre-fix version: must be rejected
        m.put("repoRoot", "/tmp/whatever");
        m.put("pomHashes", new java.util.LinkedHashMap<>());
        m.put("modules", new java.util.LinkedHashMap<>());
        NopIbException e = org.junit.jupiter.api.Assertions.assertThrows(NopIbException.class,
                () -> IbModel.fromMap(m));
        assertTrue(e.getMessage().contains("model refresh"), e.getMessage());
    }

    /** a model WITH the recorded root hash stays fresh while the pom is untouched. */
    @Test
    void recordedRootPomUntouchedStaysFresh() throws Exception {
        Env env = setup();
        assertEquals(null, env.store().stalenessReason(env.model()));
    }

    /** single-module repo shape: root pom already hashed via basedir="" — no drift. */
    @Test
    void singleModuleRootModuleShapeStillFresh() throws Exception {
        Path repo = Files.createTempDirectory("ib-def1141-single");
        Files.writeString(repo.resolve("pom.xml"), "<project><artifactId>root</artifactId></project>",
                StandardCharsets.UTF_8);
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.setJdkVersion(System.getProperty("java.version") + ", vendor: test");
        IbModule mod = new IbModule();
        mod.setGroupId("g");
        mod.setArtifactId("root");
        mod.setVersion("1");
        mod.setBasedir("");
        mod.setPomHash(ModelStore.contentHash(repo.resolve("pom.xml")));
        model.addModule(mod);
        var hashes = new ModelRefresher(repo).collectPomHashes(model);
        assertEquals(1, hashes.size());
        assertEquals(ModelStore.contentHash(repo.resolve("pom.xml")), hashes.get("pom.xml"));
        var store = new ModelStore(repo);
        model.getPomHashes().putAll(hashes);
        store.save(model);
        assertEquals(null, store.stalenessReason(model));
    }
}
