package io.nop.code.service.graph;

import io.nop.api.core.annotations.directive.Auth;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.ioc.InjectValue;
import io.nop.api.core.exceptions.NopException;
import io.nop.code.api.dto.ResourceDependencyEdgeDto;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.code.service.NopCodeErrors;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.api.core.beans.query.QueryBean;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.List;

import static io.nop.code.service.NopCodeErrors.ARG_INDEX_ID;
import static io.nop.code.service.NopCodeErrors.ARG_LIMIT;
import static io.nop.code.service.NopCodeErrors.ERR_CODE_QUERY_LIMIT_EXCEEDED;

/**
 * 资源依赖图查询面（WI3，roadmap deep-analysis；设计 deep-nop-analysis-design.md §2 L3 / §5 包络约束）。
 *
 * 复用 BizModel 机制但不复用 exportGraph 的 50000 边截断通道：独立有界出口——
 * limit 缺省 100、硬上限可配置，超限 fail-fast 抛错而非静默截断。
 */
@BizModel("NopCodeResourceGraph")
public class NopCodeResourceGraphBizModel {

    static final int DEFAULT_LIMIT = 100;

    /** 有界出口硬上限（fail-fast 不截断），可用配置覆盖 */
    @InjectValue("@cfg:nop.code.resource-index.query-limit|1000")
    protected int maxLimit;

    @Inject
    protected IDaoProvider daoProvider;

    @BizQuery
    @Auth(roles = "admin")
    public List<ResourceDependencyEdgeDto> getResourceDeps(@io.nop.api.core.annotations.core.Name("indexId") String indexId,
                                                           @io.nop.api.core.annotations.core.Name("path") String path,
                                                           @io.nop.api.core.annotations.core.Name("limit") Integer limit) {
        QueryBean query = baseQuery(indexId, path, limit);
        query.addFilter(io.nop.api.core.beans.FilterBeans.eq("fromPath", path));
        query.addOrderField("toPath", false);
        return map(daoProvider.daoFor(NopResourceDependency.class).findAllByQuery(query));
    }

    @BizQuery
    @Auth(roles = "admin")
    public List<ResourceDependencyEdgeDto> getReverseResourceDeps(@io.nop.api.core.annotations.core.Name("indexId") String indexId,
                                                                  @io.nop.api.core.annotations.core.Name("path") String path,
                                                                  @io.nop.api.core.annotations.core.Name("limit") Integer limit) {
        QueryBean query = baseQuery(indexId, path, limit);
        query.addFilter(io.nop.api.core.beans.FilterBeans.eq("toPath", path));
        query.addOrderField("fromPath", false);
        return map(daoProvider.daoFor(NopResourceDependency.class).findAllByQuery(query));
    }

    @BizQuery
    @Auth(roles = "admin")
    public List<ResourceDependencyEdgeDto> getDeltaOverrides(@io.nop.api.core.annotations.core.Name("indexId") String indexId,
                                                             @io.nop.api.core.annotations.core.Name("path") String path,
                                                             @io.nop.api.core.annotations.core.Name("limit") Integer limit) {
        QueryBean query = baseQuery(indexId, path, limit);
        query.addFilter(io.nop.api.core.beans.FilterBeans.eq("edgeType", "DELTA_OVERRIDE"));
        query.addFilter(io.nop.api.core.beans.FilterBeans.or(
                io.nop.api.core.beans.FilterBeans.eq("fromPath", path),
                io.nop.api.core.beans.FilterBeans.eq("toPath", path)));
        query.addOrderField("layerPriority", false);
        return map(daoProvider.daoFor(NopResourceDependency.class).findAllByQuery(query));
    }

    private QueryBean baseQuery(String indexId, String path, Integer limit) {
        if (indexId == null || indexId.isEmpty())
            throw new NopException(NopCodeErrors.ERR_CODE_INDEX_NOT_FOUND).param(ARG_INDEX_ID, indexId);
        if (path == null || path.isEmpty())
            throw new NopException(NopCodeErrors.ERR_CODE_INVALID_PATH)
                    .param(NopCodeErrors.ARG_PATH, path);
        int effective = limit == null ? DEFAULT_LIMIT : limit;
        if (effective > maxLimit) {
            throw new NopException(ERR_CODE_QUERY_LIMIT_EXCEEDED)
                    .param(ARG_LIMIT, effective)
                    .param("maxLimit", maxLimit);
        }
        QueryBean query = new QueryBean();
        query.addFilter(io.nop.api.core.beans.FilterBeans.eq("indexId", indexId));
        query.setLimit(effective);
        return query;
    }

    private List<ResourceDependencyEdgeDto> map(List<NopResourceDependency> rows) {
        List<ResourceDependencyEdgeDto> out = new ArrayList<>(rows.size());
        for (NopResourceDependency row : rows) {
            ResourceDependencyEdgeDto dto = new ResourceDependencyEdgeDto();
            dto.setFromPath(row.getFromPath());
            dto.setToPath(row.getToPath());
            dto.setEdgeType(row.getEdgeType());
            dto.setDeltaLayer(row.getDeltaLayer());
            dto.setLayerPriority(row.getLayerPriority());
            dto.setResolved(row.getResolved());
            dto.setHeuristic(row.getHeuristic());
            dto.setExtractorId(row.getExtractorId());
            out.add(dto);
        }
        return out;
    }
}
