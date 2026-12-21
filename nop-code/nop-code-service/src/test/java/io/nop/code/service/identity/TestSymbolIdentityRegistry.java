package io.nop.code.service.identity;

import java.util.List;

import jakarta.inject.Inject;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.exceptions.NopException;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.code.core.identity.SymbolKey;
import io.nop.code.core.identity.SymbolKeyBuilder;
import io.nop.code.dao.entity.NopCodeFile;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopCodeSymbol;
import io.nop.code.dao.entity.NopCodeSymbolAlias;
import io.nop.code.service.api.ICodeIndexService;
import io.nop.code.service.identity.SymbolAliasGraph.Revival;
import io.nop.dao.api.IDaoProvider;
import io.nop.orm.IOrmTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ORM-backed identity registry: alias closure and conflicts, tombstone revival inside/outside
 * the retention window, and the legacy UUID mapping export.
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE, enableActionAuth = OptionalBoolean.FALSE)
public class TestSymbolIdentityRegistry extends JunitBaseTestCase {

    private static final String INDEX_A = "code-alias-00000001";
    private static final String INDEX_B = "code-alias-00000002";
    private static final String INDEX_C = "code-alias-00000003";

    @Inject
    IDaoProvider daoProvider;

    @Inject
    IOrmTemplate ormTemplate;

    @Inject
    ICodeIndexService codeIndexService;

    private SymbolIdentityRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new SymbolIdentityRegistry(daoProvider, ormTemplate);
    }

    private static String key(String member) {
        return SymbolKeyBuilder.create().language("JAVA").kind("METHOD")
                .declaringTypeFqn("com.foo.Bar").memberName(member).build().encode();
    }

    @Test
    void aliasWriteIsIdempotentAndResolvesTransitively() {
        long now = System.currentTimeMillis();
        ormTemplate.runInSession(session -> {
            registry.recordAlias(session, INDEX_A, "A", "B", SymbolAliasGraph.REASON_RENAME, "s1", "s2",
                    SymbolAliasGraph.STATUS_ACTIVE, now);
            registry.recordAlias(session, INDEX_A, "A", "B", SymbolAliasGraph.REASON_RENAME, "s1", "s2",
                    SymbolAliasGraph.STATUS_ACTIVE, now);
            registry.recordAlias(session, INDEX_A, "B", "C", SymbolAliasGraph.REASON_MOVE, "s2", "s3",
                    SymbolAliasGraph.STATUS_ACTIVE, now);
            return null;
        });
        assertEquals(2, registry.loadAliases(INDEX_A).size(), "replaying an edge must not duplicate it");
        assertEquals("C", registry.resolve(INDEX_A, List.of("A", "C"), now).get("A"));
        assertEquals("C", registry.resolve(INDEX_A, List.of("A", "C"), now).get("C"));
    }

    @Test
    void oneOldKeyWithTwoTargetsFailsLoudAndLandsInTheConflictQueue() {
        long now = System.currentTimeMillis();
        ormTemplate.runInSession(session -> {
            registry.recordAlias(session, INDEX_B, "A", "B", SymbolAliasGraph.REASON_RENAME, "s1", "s2",
                    SymbolAliasGraph.STATUS_ACTIVE, now);
            registry.recordAlias(session, INDEX_B, "A", "C", SymbolAliasGraph.REASON_MERGE, "s1", "s3",
                    SymbolAliasGraph.STATUS_ACTIVE, now);
            return null;
        });
        NopException error = assertThrows(NopException.class, () -> registry.resolve(INDEX_B, List.of("A"), now));
        assertEquals("nop.err.code.symbol-alias-conflict", error.getErrorCode());
        assertEquals(1, registry.findConflicts(INDEX_B, now).size());
        assertEquals(List.of("B", "C"), registry.findConflicts(INDEX_B, now).get(0).targets());
    }

    @Test
    void tombstoneInsideWindowRevivesTheSameId() {
        long now = System.currentTimeMillis();
        String symbolKey = key("inside");
        ormTemplate.runInSession(session -> {
            registry.recordTombstone(session, INDEX_C, symbolKey, "symbol-1", "deleted by reindex", now);
            Revival revival = registry.resolveRevival(session, INDEX_C, symbolKey, now + 10L * 24 * 3600 * 1000);
            assertEquals(SymbolAliasGraph.OUTCOME_REVIVED, revival.outcome());
            assertEquals(symbolKey, revival.key());
            assertEquals("symbol-1", revival.symbolId());
            return null;
        });
        NopCodeSymbolAlias tombstone = registry.loadAliases(INDEX_C).get(0);
        assertEquals(SymbolAliasGraph.STATUS_REVIVED, tombstone.getStatus());
        assertNotNull(tombstone.getValidTo());
    }

    @Test
    void tombstoneOutsideWindowRenewsWithABumpedOrdinalAndRecordsLineage() {
        long now = System.currentTimeMillis();
        String symbolKey = key("outside");
        ormTemplate.runInSession(session -> {
            registry.recordTombstone(session, "code-alias-00000004", symbolKey, "symbol-1", "deleted", now);
            Revival revival = registry.resolveRevival(session, "code-alias-00000004", symbolKey,
                    now + 31L * 24 * 3600 * 1000);
            assertEquals(SymbolAliasGraph.OUTCOME_RENEWED, revival.outcome());
            assertNull(revival.symbolId());
            assertEquals(1, SymbolKey.parse(revival.key()).getOccurrenceOrdinal());
            return null;
        });
        List<NopCodeSymbolAlias> aliases = registry.loadAliases("code-alias-00000004");
        assertTrue(aliases.stream().anyMatch((alias) -> SymbolAliasGraph.REASON_REVIVE.equals(alias.getReason())
                && alias.getNewKey() != null));
    }

    @Test
    void deleteIndexRemovesAliasAndTombstoneRows() {
        String indexId = "code-alias-00000006";
        long now = System.currentTimeMillis();
        ormTemplate.runInSession(session -> {
            NopCodeIndex index = (NopCodeIndex) ormTemplate.newEntity(NopCodeIndex.class.getName());
            index.setId(indexId);
            index.setName(indexId);
            index.setRootPath("/tmp/" + indexId);
            daoProvider.daoFor(NopCodeIndex.class).saveEntity(index);
            registry.recordAlias(session, indexId, "old-key", "new-key", SymbolAliasGraph.REASON_RENAME,
                    "s1", "s2", SymbolAliasGraph.STATUS_ACTIVE, now);
            registry.recordTombstone(session, indexId, "dead-key", "s3", "deleted", now);
            return null;
        });
        assertEquals(2, registry.loadAliases(indexId).size());
        codeIndexService.deleteIndex(indexId);
        assertEquals(0, registry.loadAliases(indexId).size(),
                "deleteIndex must clean the identity registry (no relation cascade covers it)");
    }

    @Test
    void legacyMappingExportsEveryOldIdOnce() {
        String indexId = "code-alias-00000005";
        ormTemplate.runInSession(session -> {
            NopCodeIndex index = (NopCodeIndex) ormTemplate.newEntity(NopCodeIndex.class.getName());
            index.setId(indexId);
            index.setName(indexId);
            index.setRootPath("/tmp/" + indexId);
            daoProvider.daoFor(NopCodeIndex.class).saveEntity(index);

            NopCodeFile file = (NopCodeFile) ormTemplate.newEntity(NopCodeFile.class.getName());
            file.setId("file-" + "0".repeat(31));
            file.setIndexId(indexId);
            file.setFilePath("A.java");
            file.setLanguage("JAVA");
            daoProvider.daoFor(NopCodeFile.class).saveEntity(file);

            NopCodeSymbol symbol = (NopCodeSymbol) ormTemplate.newEntity(NopCodeSymbol.class.getName());
            symbol.setId("new-symbol-id-0000000000000000000001");
            symbol.setIndexId(indexId);
            symbol.setFileId(file.getId());
            symbol.setKind("METHOD");
            symbol.setName("run");
            symbol.setQualifiedName("com.foo.Bar.run");
            symbol.setFilePath("A.java");
            symbol.setSymbolKey(key("run"));
            symbol.setSymbolKeyVersion(1);
            symbol.setLegacyId("11111111-1111-1111-1111-111111111111");
            daoProvider.daoFor(NopCodeSymbol.class).saveEntity(symbol);
            session.flush();
            return null;
        });
        List<SymbolIdentityRegistry.LegacyMapping> mapping = registry.exportLegacyMapping(indexId);
        assertEquals(1, mapping.size());
        assertEquals("11111111-1111-1111-1111-111111111111", mapping.get(0).legacyId());
        assertEquals("new-symbol-id-0000000000000000000001", mapping.get(0).symbolId());
        assertEquals(key("run"), mapping.get(0).symbolKey());
    }
}
