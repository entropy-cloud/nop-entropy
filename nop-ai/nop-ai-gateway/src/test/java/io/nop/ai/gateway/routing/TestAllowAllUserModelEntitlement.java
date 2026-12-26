package io.nop.ai.gateway.routing;

import io.nop.ai.core.model.ModelClassCandidate;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * plan 2673 WI5 Phase 2：AllowAll 缺省实现零回归语义（rule #25）——任意 userId
 * （含 null = 本地适配器形态）原样放行候选集。
 */
public class TestAllowAllUserModelEntitlement {

    @Test
    void allowAll_returnsCandidatesUnchanged() {
        AllowAllUserModelEntitlement entitlement = new AllowAllUserModelEntitlement();
        List<ModelClassCandidate> candidates = List.of(
                new ModelClassCandidate("p", "m", null, null, null));
        assertSame(candidates, entitlement.filter("u1", candidates));
        assertSame(candidates, entitlement.filter(null, candidates), "userId null 同样放行（零回归）");
    }

    @Test
    void nullCandidates_safeEmpty() {
        AllowAllUserModelEntitlement entitlement = new AllowAllUserModelEntitlement();
        assertEquals(List.of(), entitlement.filter("u1", null));
    }
}
