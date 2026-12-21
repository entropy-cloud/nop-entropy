package io.nop.code.service.impl;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import jakarta.inject.Inject;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
 * Phase-3 proof: after an incremental update, the persisted id set equals a from-scratch full
 * index of the same (modified) project in the same index scope. This is the observable form of
 * "incremental and full converge", including the explicit full-rebuild degradation for
 * non-call cross-file references.
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestIncrementalVsFullIdentity extends JunitAutoTestCase {

    @Inject
    ICodeIndexService codeIndexService;

    @Inject
    IDaoProvider daoProvider;

    @TempDir
    Path tempDir;

    private static final String INDEX_ID = "incremental-vs-full";

    private Path writeProject() throws IOException {
        Path src = tempDir.resolve("src");
        write(src, "app/Alpha.java", """
                package app;

                public class Alpha {
                    public int value() { return 1; }
                }
                """);
        write(src, "java/util/ArrayList.java", """
                package java.util;

                public class ArrayList {
                    public boolean isEmpty() { return true; }
                    public int size() { return 0; }
                }
                """);
        write(src, "app/Beta.java", """
                package app;

                import java.util.ArrayList;

                public class Beta extends Alpha {
                    @Override
                    public int value() { return 3; }
                    public boolean read(ArrayList list) { return list.isEmpty(); }
                }
                """);
        return src;
    }

    private static void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private Set<String> idsOf(Class<? extends IOrmEntity> type) {
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", INDEX_ID));
        query.setLimit(10000);
        List<? extends IOrmEntity> rows = daoProvider.daoFor(type).findAllByQuery(query);
        Set<String> ids = new TreeSet<>();
        for (IOrmEntity row : rows) ids.add(String.valueOf(row.orm_id()));
        return ids;
    }

    private Map<String, Set<String>> snapshot() {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        out.put("symbol", idsOf(NopCodeSymbol.class));
        out.put("call", idsOf(NopCodeCall.class));
        out.put("usage", idsOf(NopCodeUsage.class));
        out.put("inheritance", idsOf(NopCodeInheritance.class));
        out.put("annotation", idsOf(NopCodeAnnotationUsage.class));
        out.put("flow", idsOf(NopCodeDataFlow.class));
        out.put("unresolved", idsOf(NopCodeUnresolvedRef.class));
        return out;
    }

    @Test
    void incrementalResultEqualsFullReindex() throws Exception {
        Path src = writeProject();
        codeIndexService.indexDirectory(INDEX_ID, src.toString(), null);

        // change a class and its caller: cross-file call + usage references are affected
        write(src, "app/Alpha.java", """
                package app;

                public class Alpha {
                    public int value() { return 1; }
                    public int value(int delta) { return delta + 2; }
                }
                """);
        write(src, "java/util/ArrayList.java", """
                package java.util;

                public class ArrayList {
                    public boolean isEmpty() { return true; }
                    public int size() { return 0; }
                }
                """);
        write(src, "app/Beta.java", """
                package app;

                import java.util.ArrayList;

                public class Beta extends Alpha {
                    @Override
                    public int value() { return 4; }
                    public boolean read(ArrayList list) { return list.isEmpty() || list.size() > 0; }
                    public int twice(Alpha a) { return a.value() * 2; }
                }
                """);
        codeIndexService.triggerIncrementalIndex(INDEX_ID, "file:" + src, null);
        Map<String, Set<String>> afterIncremental = snapshot();

        codeIndexService.deleteIndex(INDEX_ID);
        codeIndexService.indexDirectory(INDEX_ID, src.toString(), null);
        Map<String, Set<String>> afterFull = snapshot();

        assertEquals(afterFull, afterIncremental, "incremental must converge to the full index");
        assertFalse(afterFull.get("symbol").isEmpty());
        assertFalse(afterFull.get("call").isEmpty());
        assertFalse(afterFull.get("usage").isEmpty());
        assertFalse(afterFull.get("inheritance").isEmpty(), afterFull.toString());
        assertFalse(afterFull.get("annotation").isEmpty(), afterFull.toString());
        assertFalse(afterFull.get("flow").isEmpty(), afterFull.toString());
        assertFalse(afterFull.get("unresolved").isEmpty(), afterFull.toString());
    }
}
