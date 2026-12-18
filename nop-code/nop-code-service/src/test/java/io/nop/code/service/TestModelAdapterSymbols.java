package io.nop.code.service;

import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.dao.entity.NopCodeFile;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopCodeSymbol;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI4 模型适配 SPI 集成测试（plan 2613）：
 * (a) 模型资源经适配器落 NopCodeSymbol（XDSL_META/XDSL_BIZ/ORM_ENTITY kind 行）；
 * (b) parentId 树正确；(c) 二次全量索引幂等；(d) deleteIndex 后无 MODEL 残留。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestModelAdapterSymbols extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-model-adapter-symbols";

    @Inject
    IResourceDependencyIndexService resourceDependencyIndexService;

    @Inject
    IDaoProvider daoProvider;

    @Inject
    io.nop.code.service.api.ICodeIndexService codeIndexService;

    private String fixtureDir() {
        return Path.of("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();
    }

    private List<NopCodeSymbol> modelSymbols() {
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", INDEX_ID));
        query.addFilter(FilterBeans.eq("language", "MODEL"));
        return daoProvider.daoFor(NopCodeSymbol.class).findAllByQuery(query);
    }

    @Test
    public void testModelSymbolsPersisted() {
        ensureIndexEntity();
        resourceDependencyIndexService.indexResourceDependencies(INDEX_ID, fixtureDir());

        List<NopCodeSymbol> symbols = modelSymbols();
        assertTrue(symbols.stream().anyMatch(s ->
                        CodeSymbolKind.XDSL_META.name().equals(s.getKind())
                                && s.getFilePath().endsWith("meta.xmeta")),
                "应存在 XDSL_META 行，实际 kinds: " + kinds(symbols));
        QueryBean mfq = new QueryBean();
        mfq.addFilter(FilterBeans.eq("indexId", INDEX_ID));
        mfq.addFilter(FilterBeans.eq("language", "MODEL"));
        String modelFiles = daoProvider.daoFor(NopCodeFile.class).findAllByQuery(mfq)
                .stream().map(NopCodeFile::getFilePath).toList().toString();
        assertTrue(symbols.stream().anyMatch(s ->
                        CodeSymbolKind.XDSL_BIZ.name().equals(s.getKind())
                                && s.getFilePath().endsWith("demo.xbiz")),
                "应存在 XDSL_BIZ 行（xbiz 走适配器自加载），MODEL 文件: " + modelFiles + "，符号: " + kinds(symbols));
        assertTrue(symbols.stream().anyMatch(s ->
                        CodeSymbolKind.BIZ_METHOD.name().equals(s.getKind())
                                && "demoAction".equals(s.getName())),
                "xbiz action 应为 BIZ_METHOD 子节点");
        assertTrue(symbols.stream().anyMatch(s ->
                        CodeSymbolKind.ORM_ENTITY.name().equals(s.getKind())
                                && "io.nop.code.test.DemoEntity".equals(s.getQualifiedName())),
                "应存在 ORM_ENTITY 行");
        assertTrue(symbols.stream().anyMatch(s ->
                        CodeSymbolKind.ORM_FIELD.name().equals(s.getKind())
                                && "ID".equals(s.getName())),
                "orm 列应为 ORM_FIELD 子节点");

        // (b) parentId 树：子节点 parentId = 父符号 id
        for (NopCodeSymbol child : symbols) {
            if (child.getParentId() != null) {
                assertTrue(symbols.stream().anyMatch(p -> p.getId().equals(child.getParentId())),
                        "parentId 应可解析到父符号: " + child.getName());
            }
        }
        // 根符号 parentId 为空
        assertTrue(symbols.stream()
                        .filter(s -> CodeSymbolKind.XDSL_META.name().equals(s.getKind()))
                        .allMatch(s -> s.getParentId() == null),
                "XDSL_META 根的 parentId 应为空");

        // (c) 二次全量索引幂等
        int count1 = symbols.size();
        resourceDependencyIndexService.indexResourceDependencies(INDEX_ID, fixtureDir());
        assertEquals(count1, modelSymbols().size(), "二次索引不应产生重复行");

        // 合成 NopCodeFile 行存在且 language=MODEL
        QueryBean fq = new QueryBean();
        fq.addFilter(FilterBeans.eq("indexId", INDEX_ID));
        fq.addFilter(FilterBeans.eq("language", "MODEL"));
        List<NopCodeFile> files = daoProvider.daoFor(NopCodeFile.class).findAllByQuery(fq);
        assertTrue(files.size() >= 3, "至少 3 个模型文件行（xmeta/xbiz/orm），实际: " + files.size());

        // (d) deleteIndex 清理
        codeIndexService.deleteIndex(INDEX_ID);
        assertTrue(modelSymbols().isEmpty(), "deleteIndex 后无 MODEL 符号残留");
        assertTrue(daoProvider.daoFor(NopCodeFile.class).findAllByQuery(fq).isEmpty(),
                "deleteIndex 后无 MODEL 文件行残留");
    }

    private List<String> kinds(List<NopCodeSymbol> symbols) {
        return symbols.stream().map(s -> s.getKind() + ":" + s.getName()).toList();
    }

    private void ensureIndexEntity() {
        IEntityDao<NopCodeIndex> dao = daoProvider.daoFor(NopCodeIndex.class);
        if (dao.getEntityById(INDEX_ID) == null) {
            NopCodeIndex index = new NopCodeIndex();
            index.setId(INDEX_ID);
            index.setName(INDEX_ID);
            index.setRootPath(fixtureDir());
            index.setLanguage("MIXED");
            index.setStatus("COMPLETED");
            dao.saveEntity(index);
        }
    }
}
