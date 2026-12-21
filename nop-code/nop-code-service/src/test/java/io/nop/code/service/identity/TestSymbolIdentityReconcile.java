package io.nop.code.service.identity;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import jakarta.inject.Inject;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.code.dao.entity.NopCodeFile;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopCodeSymbol;
import io.nop.code.dao.entity.NopCodeSymbolAlias;
import io.nop.code.core.util.ExtDataHelper;
import io.nop.code.service.identity.SymbolIdentityMigration.Report;
import io.nop.code.service.identity.SymbolIdentityMigration.Snapshot;
import io.nop.dao.api.IDaoProvider;
import io.nop.orm.IOrmTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end reconcile over the ORM: a snapshot is rewritten into rename, merge, split and
 * delete alias/tombstone rows, with the legacy UUID backfilled onto the surviving symbol.
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE, enableActionAuth = OptionalBoolean.FALSE)
public class TestSymbolIdentityReconcile extends JunitBaseTestCase {

    private static final String INDEX = "code-reconcile-0000000001";
    private static final String FILE_ID = "file-" + "0".repeat(31);

    @Inject
    IDaoProvider daoProvider;

    @Inject
    IOrmTemplate ormTemplate;

    private SymbolIdentityRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new SymbolIdentityRegistry(daoProvider, ormTemplate);
        ormTemplate.runInSession(session -> {
            NopCodeIndex index = (NopCodeIndex) ormTemplate.newEntity(NopCodeIndex.class.getName());
            index.setId(INDEX);
            index.setName(INDEX);
            index.setRootPath("/tmp/" + INDEX);
            daoProvider.daoFor(NopCodeIndex.class).saveEntity(index);

            NopCodeFile file = (NopCodeFile) ormTemplate.newEntity(NopCodeFile.class.getName());
            file.setId(FILE_ID);
            file.setIndexId(INDEX);
            file.setFilePath("A.java");
            file.setLanguage("JAVA");
            daoProvider.daoFor(NopCodeFile.class).saveEntity(file);
            session.flush();
            return null;
        });
    }

    private void seed(String id, String key, String qn, String name, String kind, String signature,
                      String fingerprint) {
        ormTemplate.runInSession(session -> {
            NopCodeSymbol symbol = (NopCodeSymbol) ormTemplate.newEntity(NopCodeSymbol.class.getName());
            symbol.setId(id);
            symbol.setIndexId(INDEX);
            symbol.setFileId(FILE_ID);
            symbol.setFilePath("A.java");
            symbol.setKind(kind);
            symbol.setName(name);
            symbol.setQualifiedName(qn);
            symbol.setSignature(signature);
            symbol.setSymbolKey(key);
            symbol.setSymbolKeyVersion(1);
            if (fingerprint != null) symbol.setExtData(ExtDataHelper.setBodyFingerprint(null, fingerprint));
            daoProvider.daoFor(NopCodeSymbol.class).saveEntity(symbol);
            session.flush();
            return null;
        });
    }

    private void clearSymbols() {
        ormTemplate.runInSession(session -> {
            QueryBean query = new QueryBean();
            query.addFilter(FilterBeans.eq("indexId", INDEX));
            daoProvider.daoFor(NopCodeSymbol.class).deleteByQuery(query);
            session.flush();
            return null;
        });
    }

    private Map<String, List<NopCodeSymbolAlias>> aliasesByOldKey() {
        return registry.loadAliases(INDEX).stream()
                .collect(Collectors.groupingBy(NopCodeSymbolAlias::getOldKey));
    }

    @Test
    void reconcileRecordsRenameMergeSplitAndDelete() {
        seed("old-a", "kA", "a.A.run", "run", "METHOD", "run()", "fpA");
        seed("old-b", "kB", "a.A.run", "run", "METHOD", "run(int)", "fpB");
        seed("old-c", "kC", "a.C.x", "x", "METHOD", null, null);
        seed("old-d", "kD", "a.D.gone", "gone", "METHOD", null, null);
        long now = System.currentTimeMillis();

        Snapshot snapshot = SymbolIdentityMigration.snapshot(registry, INDEX, now);
        assertEquals(4, snapshot.symbols().size());
        clearSymbols();

        seed("new-a", "kA2", "a.A.renamed", "run", "METHOD", "run()", "fpA");
        seed("new-c1", "kC1", "a.C.x", "x", "METHOD", "x()", null);
        seed("new-c2", "kC2", "a.C.x", "x", "METHOD", "x(int)", null);

        Report[] holder = new Report[1];
        ormTemplate.runInSession(session -> {
            holder[0] = SymbolIdentityMigration.reconcile(registry, session, snapshot, now);
            return null;
        });
        Report report = holder[0];

        assertTrue(report.conserved());
        assertEquals(1, report.matched(), "A matched by body fingerprint");
        assertEquals(0, report.proposed());
        assertEquals(1, report.merged(), "B shares B's declaration with the claimed A");
        assertEquals(1, report.tombstoned(), "D vanished");
        assertEquals(1, report.ambiguous(), "C is claimed by two declarations");

        Map<String, List<NopCodeSymbolAlias>> aliases = aliasesByOldKey();
        NopCodeSymbolAlias rename = aliases.get("kA").get(0);
        assertEquals("kA2", rename.getNewKey());
        assertEquals(SymbolAliasGraph.REASON_RENAME, rename.getReason());
        assertEquals(SymbolAliasGraph.STATUS_ACTIVE, rename.getStatus());

        NopCodeSymbolAlias merge = aliases.get("kB").get(0);
        assertEquals("kA2", merge.getNewKey());
        assertEquals(SymbolAliasGraph.REASON_MERGE, merge.getReason());

        List<NopCodeSymbolAlias> split = aliases.get("kC");
        assertEquals(2, split.size());
        for (NopCodeSymbolAlias alias : split) {
            assertEquals(SymbolAliasGraph.REASON_SPLIT, alias.getReason());
            assertEquals(SymbolAliasGraph.STATUS_CONFLICT, alias.getStatus());
        }

        NopCodeSymbolAlias deleted = aliases.get("kD").get(0);
        assertNull(deleted.getNewKey());
        assertEquals(SymbolAliasGraph.REASON_DELETE, deleted.getReason());
        assertNotNull(deleted.getDeletedAt());

        NopCodeSymbol surviving = daoProvider.daoFor(NopCodeSymbol.class).getEntityById("new-a");
        assertEquals("old-a", surviving.getLegacyId(), "legacy UUID backfilled onto the surviving symbol");
    }
}
