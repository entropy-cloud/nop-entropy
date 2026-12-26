package io.nop.ai.gateway.routing;

import io.nop.ai.core.model.ModelClassCandidate;

import java.util.List;

/**
 * 缺省 entitlement 实现（plan 2673 WI5 Phase 2，03-design §3.2）：全部候选放行
 * （AllowAll，零回归语义——无授权面配置的部署行为与 WI5 之前逐字节一致）。
 * userId null 同样原样放行（本地适配器形态直通）。
 *
 * <p>「返回入参列表」是本实现的<b>正常语义</b>（放行全部），不是静默跳过
 * （Minimum Rules #24 的 no-op 禁令针对缺失功能伪装，不适用于恒真授权语义）。
 */
public class AllowAllUserModelEntitlement implements IUserModelEntitlement {

    @Override
    public List<ModelClassCandidate> filter(String userId, List<ModelClassCandidate> candidates) {
        return candidates == null ? List.of() : candidates;
    }
}
