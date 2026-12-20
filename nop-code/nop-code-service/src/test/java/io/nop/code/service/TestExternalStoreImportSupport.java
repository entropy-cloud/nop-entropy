package io.nop.code.service;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.FutureHelper;
import io.nop.api.core.auth.IUserContext;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.code.dao.entity.NopCodeFile;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopCodeSymbol;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.code.service.impl.ExternalAnalysisStoreImporter;
import io.nop.core.lang.json.JsonTool;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import io.nop.orm.IOrmTemplate;

import jakarta.inject.Inject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * WI16 外部 store 导入测试基座（plan 2641）：索引/夹具/行查询/反射上限设置等公共工具。
 * 具体测试类一律以 {@code TestExternalStoreImport} 前缀命名（Allowed Write Set）。
 */
public abstract class TestExternalStoreImportSupport extends JunitAutoTestCase {

    protected static final String EXTERNAL_FILE_PATH = "external-store://analysis";
    protected static final String EXTRACTOR_ID = "external-import-v1";

    private static final AtomicInteger TEMP_SEQ = new AtomicInteger();

    @Inject
    protected ExternalAnalysisStoreImporter importer;

    @Inject
    protected IGraphQLEngine graphQLEngine;

    @Inject
    protected IDaoProvider daoProvider;

    @Inject
    protected IOrmTemplate ormTemplate;

    protected String fixtureDir() {
        return Path.of("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();
    }

    protected String samplePath(String name) {
        return Path.of("src/test/resources/external-sample", name).toAbsolutePath().normalize().toString();
    }

    /** 运行时生成夹具（plan 2641：坏样例/机器路径不写进 checked-in JSON）。 */
    protected String writeJson(String json) {
        try {
            Path dir = Path.of("target", "external-sample-generated").toAbsolutePath();
            Files.createDirectories(dir);
            Path file = dir.resolve("generated-" + TEMP_SEQ.incrementAndGet() + "-"
                    + UUID.randomUUID().toString().substring(0, 8) + ".json");
            Files.writeString(file, json, StandardCharsets.UTF_8);
            return file.toString();
        } catch (IOException e) {
            throw new IllegalStateException("failed to write test fixture", e);
        }
    }

    protected String newIndexId(String tag) {
        return "test-ext-" + tag + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    protected NopCodeIndex ensureIndex(String indexId) {
        IEntityDao<NopCodeIndex> dao = daoProvider.daoFor(NopCodeIndex.class);
        NopCodeIndex index = dao.getEntityById(indexId);
        if (index == null) {
            index = new NopCodeIndex();
            index.setId(indexId);
            index.setName(indexId);
            index.setRootPath(fixtureDir());
            index.setLanguage("MIXED");
            index.setStatus("COMPLETED");
            dao.saveEntity(index);
        }
        return index;
    }

    protected String newIndex(String tag) {
        String indexId = newIndexId(tag);
        ensureIndex(indexId);
        return indexId;
    }

    protected NopCodeIndex index(String indexId) {
        NopCodeIndex index = daoProvider.daoFor(NopCodeIndex.class).getEntityById(indexId);
        assertNotNull(index, "index must exist: " + indexId);
        return index;
    }

    protected List<NopResourceDependency> rowsOf(String indexId) {
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        return daoProvider.daoFor(NopResourceDependency.class).findAllByQuery(query);
    }

    protected List<NopResourceDependency> externalRowsOf(String indexId) {
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        query.addFilter(FilterBeans.eq("extractorId", EXTRACTOR_ID));
        return daoProvider.daoFor(NopResourceDependency.class).findAllByQuery(query);
    }

    protected NopResourceDependency row(String indexId, String fromPath, String toPath) {
        for (NopResourceDependency row : rowsOf(indexId)) {
            if (fromPath.equals(row.getFromPath()) && toPath.equals(row.getToPath()))
                return row;
        }
        throw new AssertionError("row not found: " + fromPath + " -> " + toPath);
    }

    @SuppressWarnings("unchecked")
    protected Map<String, Object> extDataOf(NopResourceDependency row) {
        assertNotNull(row.getExtData(), "extData must be present");
        return (Map<String, Object>) JsonTool.parse(row.getExtData());
    }

    protected NopCodeFile externalFile(String indexId) {
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        query.addFilter(FilterBeans.eq("filePath", EXTERNAL_FILE_PATH));
        List<NopCodeFile> files = daoProvider.daoFor(NopCodeFile.class).findAllByQuery(query);
        assertEquals(1, files.size(), "exactly one synthetic external store file");
        return files.get(0);
    }

    protected List<NopCodeSymbol> symbolsOfFile(String fileId) {
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("fileId", fileId));
        return daoProvider.daoFor(NopCodeSymbol.class).findAllByQuery(query);
    }

    protected NopCodeSymbol symbolOfFile(String fileId, String qualifiedName) {
        for (NopCodeSymbol symbol : symbolsOfFile(fileId)) {
            if (qualifiedName.equals(symbol.getQualifiedName()))
                return symbol;
        }
        throw new AssertionError("symbol not found: " + qualifiedName);
    }

    /** 平台事实行（非外部导入），用于桥接/混合 index 场景。 */
    protected void savePlatformRow(String indexId, String fromPath, String toPath, String edgeType,
                                   boolean resolved) {
        ormTemplate.runInSession(session -> {
            NopResourceDependency row = (NopResourceDependency)
                    ormTemplate.newEntity(NopResourceDependency.class.getName());
            row.setIndexId(indexId);
            row.setFromPath(fromPath);
            row.setToPath(toPath);
            row.setEdgeType(edgeType);
            row.setDeltaLayer("base");
            row.setLayerPriority(1);
            row.setModuleId("platform");
            row.setResolved(resolved);
            row.setHeuristic(false);
            row.setExtractorId("resource-dep-index-v1");
            row.setVersion(1);
            daoProvider.daoFor(NopResourceDependency.class).saveEntity(row);
            session.flush();
            return null;
        });
    }

    /** 平台符号（非外部导入），用于桥接 platformKinds 场景。 */
    protected void savePlatformSymbol(String indexId, String symbolId, String filePath, String qualifiedName,
                                      String kind) {
        ormTemplate.runInSession(session -> {
            String fileId = "platform-file-" + symbolId;
            NopCodeFile file = daoProvider.daoFor(NopCodeFile.class).getEntityById(fileId);
            if (file == null) {
                file = (NopCodeFile) ormTemplate.newEntity(NopCodeFile.class.getName());
                file.setId(fileId);
                file.setIndexId(indexId);
                file.setFilePath(filePath);
                file.setLanguage("JAVA");
                daoProvider.daoFor(NopCodeFile.class).saveEntity(file);
            }
            NopCodeSymbol symbol = (NopCodeSymbol) ormTemplate.newEntity(NopCodeSymbol.class.getName());
            symbol.setId(symbolId);
            symbol.setIndexId(indexId);
            symbol.setFileId(fileId);
            symbol.setFilePath(filePath);
            symbol.setQualifiedName(qualifiedName);
            symbol.setName(qualifiedName);
            symbol.setKind(kind);
            symbol.setLanguage("JAVA");
            daoProvider.daoFor(NopCodeSymbol.class).saveEntity(symbol);
            session.flush();
            return null;
        });
    }

    protected void setMaxEdges(int value) {
        try {
            java.lang.reflect.Field field = ExternalAnalysisStoreImporter.class.getDeclaredField("maxEdges");
            field.setAccessible(true);
            field.setInt(importer, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot set maxEdges", e);
        }
    }

    protected int getMaxEdges() {
        try {
            java.lang.reflect.Field field = ExternalAnalysisStoreImporter.class.getDeclaredField("maxEdges");
            field.setAccessible(true);
            return field.getInt(importer);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot read maxEdges", e);
        }
    }

    protected ApiResponse<?> rpc(GraphQLOperationType type, String operation, Map<String, Object> args) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(args);
        IGraphQLExecutionContext ctx = graphQLEngine.newRpcContext(type, operation, request);
        return FutureHelper.syncGet(graphQLEngine.executeRpcAsync(ctx));
    }

    /**
     * 最小 IUserContext（JDK 动态代理；测试 classpath 不引入 auth-core 实现）。
     * 与平台语义一致：任何已认证用户都视为拥有 "user" 角色。
     */
    @SuppressWarnings("unchecked")
    protected IUserContext userContext(String userId, String... roles) {
        Set<String> roleSet = new LinkedHashSet<>(List.of(roles));
        return (IUserContext) java.lang.reflect.Proxy.newProxyInstance(
                IUserContext.class.getClassLoader(), new Class[]{IUserContext.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getUserId":
                        case "getUserName":
                            return userId;
                        case "getRoles":
                            return roleSet;
                        case "isUserInRole":
                            return roleSet.contains((String) args[0]) || "user".equals(args[0]);
                        case "isUserInAnyRole":
                            for (String role : (Collection<String>) args[0]) {
                                if (roleSet.contains(role) || "user".equals(role))
                                    return true;
                            }
                            return false;
                        case "getAttrs":
                            return new java.util.HashMap<String, Object>();
                        case "getAttr":
                        case "setAttr":
                        case "addRole":
                        case "removeRole":
                        case "setLastAccessTime":
                        case "setAccessToken":
                        case "setRefreshToken":
                            return null;
                        case "isMfaRestricted":
                        case "dirty":
                            return false;
                        case "getLastAccessTime":
                            return 0L;
                        case "toString":
                            return "TestUserContext[" + userId + "]";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            Class<?> returnType = method.getReturnType();
                            if (returnType == boolean.class)
                                return false;
                            if (returnType == long.class)
                                return 0L;
                            if (returnType == int.class)
                                return 0;
                            if (Set.class.isAssignableFrom(returnType))
                                return roleSet;
                            return null;
                    }
                });
    }

    protected NopException importFails(String indexId, String jsonPath) {
        try {
            importer.importStore(indexId, jsonPath);
        } catch (NopException e) {
            return e;
        }
        throw new AssertionError("import should fail: " + jsonPath);
    }

    /** 断言格式错误：错误码 + 参数 + 零写入 + 旧行/旧指纹不变。 */
    protected void assertFormatCase(String indexId, String json, String expectedField, String expectedReason) {
        int rowsBefore = rowsOf(indexId).size();
        int symbolsBefore = symbolsOfFile(externalFile(indexId).getId()).size();
        String fingerprintBefore = index(indexId).getGraphFingerprint();

        NopException e = importFails(indexId, writeJson(json));
        assertEquals(NopCodeErrors.ERR_CODE_IMPORT_FORMAT.getErrorCode(), e.getErrorCode(),
                "error code for field=" + expectedField + ": " + e);
        assertEquals(expectedField, e.getParam(NopCodeErrors.ARG_FIELD), "field param: " + e);
        assertEquals(expectedReason, e.getParam(NopCodeErrors.ARG_REASON), "reason param: " + e);

        assertEquals(rowsBefore, rowsOf(indexId).size(), "zero writes on failure");
        assertEquals(symbolsBefore, symbolsOfFile(externalFile(indexId).getId()).size(),
                "no symbol writes on failure");
        assertEquals(fingerprintBefore, index(indexId).getGraphFingerprint(), "old fingerprint unchanged");
    }

    protected String minimalGraph(String nodesJson, String edgesJson) {
        return graph(nodesJson, edgesJson, null);
    }

    protected String graph(String nodesJson, String edgesJson, String gapsJson) {
        return "{\"sourceSystem\":\"analysis-store\",\"nodes\":" + nodesJson
                + ",\"edges\":" + edgesJson
                + (gapsJson == null ? "" : ",\"gaps\":" + gapsJson) + "}";
    }

}
