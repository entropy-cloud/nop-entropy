package io.nop.ai.gateway.models;

import io.nop.ai.core.model.ModelClassConfig;
import io.nop.ai.core.model.ModelClassModel;
import io.nop.ai.gateway.routing.IUserModelEntitlement;
import io.nop.ai.gateway.error.NopAiGatewayErrors;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.component.ResourceComponentManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@code /v1/models} 聚合组件（plan 2671 WI3 Decision D4）：产出 OpenAI models 列表 wire
 * {@code {"object":"list","data":[{"id","object":"model","owned_by"}...]}}。
 *
 * <p><b>聚合范围</b> = model-class 配置（{@code LlmConfigHelper.MODEL_CLASS_CONFIG_PATH}，
 * 可经 {@code nop.ai.llm.model-class-config-path} 覆盖）的 modelClasses members 并集——
 * 模型目录只反映显式配置，provider 默认可达面不纳入。声明顺序保留、跨类重复成员去重。</p>
 *
 * <p><b>空态语义（D4，显式）</b>：配置文件不存在 / VFS 未初始化 / 配置为空 → HTTP 200 +
 * {@code {"object":"list","data":[]}}（合法空目录，非错误）。<b>解析失败路径显式失败</b>
 * （Minimum Rules #24）：文件存在但加载结果不是 {@link ModelClassConfig} →
 * {@code ERR_AI_GATEWAY_MODEL_CLASS_CONFIG_INVALID}。</p>
 *
 * <p><b>entitlement 边界（WI5 预留调用点）</b>：WI5 未实现——无 per-user entitlement
 * 过滤，聚合结果对所有通过 auth 的调用者一致（AllowAll 缺省语义）。WI5 接入
 * {@code IUserModelEntitlement} 时在 {@link #listModels()} 出口按用户收缩列表，本类
 * 不预留接口签名（避免空 SPI 面），仅在调用点收敛。</p>
 */
public class OpenAiModelsAggregator {

    private static final Logger LOG = LoggerFactory.getLogger(OpenAiModelsAggregator.class);

    /**
     * 测试/部署显式覆盖（null = 走 AppConfig 配置键 + 内建缺省路径）。deployments 通过
     * {@code nop.ai.llm.model-class-config-path} 配置键覆盖即可，本属性主要服务测试 fixture。
     */
    private String configPath;
    private IUserModelEntitlement entitlement;

    public void setConfigPath(String configPath) {
        this.configPath = configPath;
    }

    public String getConfigPath() {
        return configPath;
    }

    /**
     * user 维度授权过滤（plan 2673 WI5 Phase 2，消费本类 WI5 预留调用点）；
     * null = AllowAll 形态（行为与 WI5 之前一致）。
     */
    public void setEntitlement(IUserModelEntitlement entitlement) {
        this.entitlement = entitlement;
    }

    public IUserModelEntitlement getEntitlement() {
        return entitlement;
    }

    /**
     * 聚合 models 列表 wire。永不返回 null；空态 = {@code {"object":"list","data":[]}}。
     */
    public Map<String, Object> listModels() {
        return listModels(null);
    }

    /**
     * 聚合 models 列表 wire（按用户收缩形态，plan 2673 WI5 Phase 2）：userId null =
     * 无用户形态（不过滤，零回归）；非 null 且装配了 entitlement → 按授权面收缩成员。
     * 过滤语义：成员的 model-class 声明了候选且候选全部被授权源排除 → 该成员被收缩；
     * 未被候选声明覆盖的成员（无授权信号）保留。
     */
    public Map<String, Object> listModels(String userId) {
        List<Map<String, Object>> data = new ArrayList<>();
        ModelClassConfig config = loadConfig();
        if (config != null) {
            Set<String> seen = new LinkedHashSet<>();
            List<ModelClassModel> classes = config.getModelClasses();
            if (classes != null) {
                for (ModelClassModel modelClass : classes) {
                    if (modelClass == null || modelClass.getMembers() == null) {
                        continue;
                    }
                    for (String member : modelClass.getMembers()) {
                        if (member == null || !seen.add(member)) {
                            continue;
                        }
                        data.add(modelEntry(member, modelClass.getId()));
                    }
                }
            }
        }
        if (userId != null && entitlement != null && !data.isEmpty()) {
            data = filterByEntitlement(userId, config, data);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("object", "list");
        result.put("data", data);
        return result;
    }

    /**
     * 按授权面收缩成员（/v1/models 出口，plan 2673 WI5 Phase 2 Exit Criteria）：
     * 授权判定载体 = 各 model-class 声明候选展开出的候选集（provider+model）；候选展开失败
     * （provider 无 llm 配置等解析期错误）→ WARN + 该类成员保留（授权源不可用 ≠ 静默收缩，
     * 与聚合空态语义一致），per-request 鉴权 fail-closed 由 chat 路由预检承担。
     */
    private List<Map<String, Object>> filterByEntitlement(String userId, ModelClassConfig config,
                                                          List<Map<String, Object>> data) {
        Set<String> authorizedModels = new LinkedHashSet<>();
        boolean anyCandidateDeclared = false;
        List<ModelClassModel> classes = config != null ? config.getModelClasses() : null;
        if (classes != null) {
            for (ModelClassModel modelClass : classes) {
                if (modelClass == null) {
                    continue;
                }
                try {
                    List<io.nop.ai.core.model.ModelClassCandidate> candidates =
                            io.nop.ai.core.service.LlmConfigHelper.resolveModelClassCandidates(modelClass);
                    if (candidates == null || candidates.isEmpty()) {
                        continue;
                    }
                    anyCandidateDeclared = true;
                    for (io.nop.ai.core.model.ModelClassCandidate allowed : entitlement.filter(userId, candidates)) {
                        authorizedModels.add(allowed.getModel());
                    }
                } catch (Exception e) {
                    LOG.warn("nop.ai.gateway.models.entitlement-candidates-unavailable:modelClass={},"
                            + "members-kept-unfiltered", modelClass.getId(), e);
                }
            }
        }
        if (!anyCandidateDeclared) {
            // 无任何候选声明 → 无授权信号可判定 → 保持聚合结果不变（非静默收缩）。
            return data;
        }
        List<Map<String, Object>> filtered = new ArrayList<>();
        for (Map<String, Object> entry : data) {
            String model = entry != null ? String.valueOf(entry.get("id")) : null;
            if (model == null || authorizedModels.contains(model)) {
                filtered.add(entry);
            }
        }
        return filtered;
    }

    /**
     * 加载 model-class 配置；文件不存在返回 null（显式空态，非静默吞错——无文件是合法
     * 部署形态，与 {@code LlmConfigHelper.resolveModelClass} 的 opt-in 语义一致）。
     */
    private ModelClassConfig loadConfig() {
        String path = configPath != null && !configPath.isEmpty()
                ? configPath : modelClassConfigPath();
        if (!VirtualFileSystem.isInitialized()
                || !VirtualFileSystem.instance().getResource(path).exists()) {
            return null;
        }
        Object model = ResourceComponentManager.instance().loadComponentModel(path);
        if (!(model instanceof ModelClassConfig)) {
            // 解析失败路径显式失败（Minimum Rules #24），不静默降级为空列表。
            throw new NopException(NopAiGatewayErrors.ERR_AI_GATEWAY_MODEL_CLASS_CONFIG_INVALID)
                    .param(NopAiGatewayErrors.ARG_PATH, path);
        }
        return (ModelClassConfig) model;
    }

    private static String modelClassConfigPath() {
        return AppConfig.getConfigProvider().getConfigValue(
                "nop.ai.llm.model-class-config-path",
                io.nop.ai.core.service.LlmConfigHelper.MODEL_CLASS_CONFIG_PATH);
    }

    private static Map<String, Object> modelEntry(String model, String ownedBy) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", model);
        entry.put("object", "model");
        entry.put("owned_by", ownedBy != null ? ownedBy : "system");
        return entry;
    }
}
