package io.nop.code.service;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.code.dao.entity.NopCodeDependency;
import io.nop.code.service.api.ICodeIndexService;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static io.nop.api.core.beans.FilterBeans.eq;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestLongImportStatementPersistence extends JunitAutoTestCase {

    @Inject
    ICodeIndexService codeIndexService;

    @Inject
    IDaoProvider daoProvider;

    @Test
    void longDestructuredImportDoesNotBreakDependencyPersistence(@TempDir Path root) throws Exception {
        Path target = root.resolve("target.ts");
        Files.writeString(target, "export const a = 1;\n", StandardCharsets.UTF_8);

        StringBuilder names = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            if (i > 0) names.append(", ");
            names.append("someVeryLongImportedSymbolNameForDependencyTest").append(i);
        }
        String longImport = "import { " + names + " } from './target';\n";
        assertTrue(longImport.length() > 4000, "fixture should exceed column precision");

        Path source = root.resolve("source.ts");
        Files.writeString(source, longImport + "export const b = 1;\n", StandardCharsets.UTF_8);

        String indexId = "test-long-import-statement";
        try {
            int count = codeIndexService.indexDirectory(indexId, root.toString(), "**/*.ts");
            assertEquals(2, count);

            IEntityDao<NopCodeDependency> depDao = daoProvider.daoFor(NopCodeDependency.class);
            QueryBean query = new QueryBean();
            query.addFilter(eq("indexId", indexId));
            List<NopCodeDependency> deps = depDao.findAllByQuery(query);
            assertEquals(1, deps.size());
            assertEquals(longImport.substring(0, 4000), deps.get(0).getImportStatement());
        } finally {
            codeIndexService.deleteIndex(indexId);
        }
    }
}
