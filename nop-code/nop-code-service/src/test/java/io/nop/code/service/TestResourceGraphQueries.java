package io.nop.code.service;

import io.nop.api.core.beans.ApiRequest;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.api.core.exceptions.NopException;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.code.service.graph.ResourceDependencyEdgeDto;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.code.service.graph.NopCodeResourceGraphBizModel;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.graphql.core.engine.IGraphQLEngine;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.api.core.util.FutureHelper;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * WI3 资源依赖图查询面测试（plan 2612）：经 GraphQL rpc 形态验证
 * getResourceDeps / getReverseResourceDeps / getDeltaOverrides 三查询 +
 * limit 硬上限 fail-fast。测试数据复用 WI2 夹具 resdep-models（含 _delta 覆盖资源）。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestResourceGraphQueries extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-res-graph-queries";

    @Inject
    IGraphQLEngine graphQLEngine;

    @Inject
    IResourceDependencyIndexService resourceDependencyIndexService;

    @Inject
    NopCodeResourceGraphBizModel resourceGraphBizModel;

    @Inject
    IDaoProvider daoProvider;

    private String fixtureDir() {
        return Path.of("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();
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

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> rpcQuery(String operation, Map<String, Object> data) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(data);
        IGraphQLExecutionContext ctx = graphQLEngine.newRpcContext(GraphQLOperationType.query, operation, request);
        io.nop.api.core.beans.ApiResponse<?> resp = FutureHelper.syncGet(graphQLEngine.executeRpcAsync(ctx));
        assertTrue(resp.isOk(), "rpc 失败: op=" + operation + " msg=" + resp.getMsg() + " code=" + resp.getCode());
        return (List<Map<String, Object>>) resp.getData();
    }

    /** rpc 形态要求显式传全参数（缺参报 field-null-arg） */
    private Map<String, Object> baseArgs(String path) {
        Map<String, Object> args = new HashMap<>();
        args.put("indexId", INDEX_ID);
        args.put("path", path);
        args.put("limit", 100);
        return args;
    }

    /** 索引中记录的资源路径带 file: 前缀（normalizeVfsPath 语义） */
    private String childPath() {
        return "file:" + fixtureDir() + "/child.xmeta";
    }

    private String basePath() {
        return "file:" + fixtureDir() + "/base.xmeta";
    }

    @Test
    public void testResourceGraphQueries() {
        ensureIndexEntity();
        int edgeCount = resourceDependencyIndexService.indexResourceDependencies(INDEX_ID, fixtureDir());
        assertTrue(edgeCount > 0);

        Map<String, Object> args = baseArgs(childPath());

        // (a) getResourceDeps：child 的 LOADER_REF 出边（child→base）
        List<Map<String, Object>> deps = rpcQuery("NopCodeResourceGraph__getResourceDeps", args);
        assertFalse(deps.isEmpty(), "getResourceDeps 应返回 child 的出边");
        assertTrue(deps.stream().anyMatch(r ->
                "LOADER_REF".equals(r.get("edgeType"))
                        && String.valueOf(r.get("toPath")).endsWith("base.xmeta")
                        && Boolean.TRUE.equals(r.get("resolved"))),
                "应含 child→base LOADER_REF 边，实际: " + deps);

        // (b) getReverseResourceDeps：base 的入边（含 DELTA_OVERRIDE 来源）
        Map<String, Object> revArgs = baseArgs(basePath());
        List<Map<String, Object>> reverse = rpcQuery("NopCodeResourceGraph__getReverseResourceDeps", revArgs);
        assertTrue(reverse.stream().anyMatch(r ->
                        String.valueOf(r.get("fromPath")).endsWith("/resdep-models/child.xmeta")
                                && "LOADER_REF".equals(r.get("edgeType"))),
                "base 的反向入边应含 child 的 LOADER_REF，实际: " + reverse);
        // delta 覆盖边作用对象是 child（_delta/L00x/child.xmeta → child.xmeta），反向查 child
        List<Map<String, Object>> childReverse = rpcQuery("NopCodeResourceGraph__getReverseResourceDeps",
                baseArgs(childPath()));
        assertTrue(childReverse.stream().anyMatch(r ->
                        "DELTA_OVERRIDE".equals(r.get("edgeType"))
                                && String.valueOf(r.get("fromPath")).contains("_delta/")
                                && Boolean.TRUE.equals(r.get("resolved"))),
                "child 的反向入边应含 delta 覆盖边，实际: " + childReverse);

        // (c) getDeltaOverrides：L001/L002 覆盖边按 layerPriority 排序
        Map<String, Object> deltaArgs = baseArgs(childPath());
        List<Map<String, Object>> overrides = rpcQuery("NopCodeResourceGraph__getDeltaOverrides", deltaArgs);
        assertEquals(2, overrides.stream().filter(r ->
                        "DELTA_OVERRIDE".equals(r.get("edgeType"))
                                && Boolean.TRUE.equals(r.get("resolved"))).count(),
                "child 的 Delta 覆盖边应有 L001/L002 两条，实际: " + overrides);
        List<Object> priorities = overrides.stream()
                .filter(r -> Boolean.TRUE.equals(r.get("resolved")))
                .map(r -> r.get("layerPriority")).toList();
        assertEquals(List.of(1, 2), priorities, "覆盖边应按 layerPriority 升序");

        // (e) 孤儿 delta 覆盖边 resolved=false 可查
        Map<String, Object> orphanArgs = baseArgs("file:" + fixtureDir() + "/_delta/L001/orphan.xmeta");
        List<Map<String, Object>> orphan = rpcQuery("NopCodeResourceGraph__getDeltaOverrides", orphanArgs);
        assertTrue(orphan.stream().anyMatch(r ->
                        Boolean.FALSE.equals(r.get("resolved")) && "DELTA_OVERRIDE".equals(r.get("edgeType"))),
                "孤儿 delta 的覆盖边应可查且 resolved=false，实际: " + orphan);
    }

    @Test
    public void testQueryLimitFailFast() {
        // (d) limit 超硬上限 → fail-fast 抛错（直接 BizModel 调用验证错误路径）
        try {
            resourceGraphBizModel.getResourceDeps(INDEX_ID, childPath(), 100_000);
            fail("超硬上限应抛 ERR_CODE_QUERY_LIMIT_EXCEEDED");
        } catch (NopException e) {
            assertEquals("nop.err.code.query-limit-exceeded", e.getErrorCode());
        }
    }
}
