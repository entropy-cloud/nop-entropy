package io.nop.code.service.impl;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import jakarta.inject.Inject;

import org.junit.jupiter.api.Test;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.code.dao.entity.NopCodeAnnotationUsage;
import io.nop.code.dao.entity.NopCodeCall;
import io.nop.code.dao.entity.NopCodeDataFlow;
import io.nop.code.dao.entity.NopCodeInheritance;
import io.nop.code.dao.entity.NopCodeSymbol;
import io.nop.code.dao.entity.NopCodeUnresolvedRef;
import io.nop.code.dao.entity.NopCodeUsage;
import io.nop.code.service.api.ICodeIndexService;
import io.nop.dao.api.IDaoProvider;
import io.nop.orm.IOrmEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Phase-3 proof at the service entry point: a second full rebuild of the same project produces
 * exactly the same id set in every entity table (symbols and the derived entities normalized
 * from their edge keys).
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestDerivedEntityIdDeterminism extends JunitAutoTestCase {

    @Inject
    ICodeIndexService codeIndexService;

    @Inject
    IDaoProvider daoProvider;

    private static String absoluteVfsPath(String relPath) {
        String abs = new java.io.File(relPath).getAbsolutePath().replace('\\', '/');
        if (abs.length() >= 2 && abs.charAt(1) == ':') {
            abs = "/" + abs;
        }
        return abs;
    }

    private Set<String> idsOf(Class<? extends IOrmEntity> type, String indexId) {
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        query.setLimit(10000);
        List<? extends IOrmEntity> rows = daoProvider.daoFor(type).findAllByQuery(query);
        Set<String> ids = new TreeSet<>();
        for (IOrmEntity row : rows) ids.add(String.valueOf(row.orm_id()));
        return ids;
    }

    private Map<String, Set<String>> snapshot(String indexId) {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        out.put("symbol", idsOf(NopCodeSymbol.class, indexId));
        out.put("call", idsOf(NopCodeCall.class, indexId));
        out.put("usage", idsOf(NopCodeUsage.class, indexId));
        out.put("inheritance", idsOf(NopCodeInheritance.class, indexId));
        out.put("annotation", idsOf(NopCodeAnnotationUsage.class, indexId));
        out.put("flow", idsOf(NopCodeDataFlow.class, indexId));
        out.put("unresolved", idsOf(NopCodeUnresolvedRef.class, indexId));
        return out;
    }

    @Test
    void twoFullRebuildsProduceIdenticalEntityIdSets() {
        String indexId = "derived-idempotent";
        String projectPath = "file:" + absoluteVfsPath("src/test/resources/test-project/src/main/java");

        codeIndexService.indexDirectory(indexId, projectPath, "**/*.java");
        Map<String, Set<String>> first = snapshot(indexId);
        codeIndexService.indexDirectory(indexId, projectPath, "**/*.java");
        Map<String, Set<String>> second = snapshot(indexId);

        assertEquals(first, second, "a rebuild must not change any entity id");
        assertFalse(first.get("symbol").isEmpty(), "fixture project must produce symbols");
        assertFalse(first.get("call").isEmpty(), "fixture project must produce calls");
        assertFalse(first.get("usage").isEmpty(), "fixture project must produce usages");
        assertFalse(first.get("inheritance").isEmpty(), "fixture project must produce inheritance edges");
    }
}
