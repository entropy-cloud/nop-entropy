package io.nop.ib.tasks;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 35: 跨模块 glob 语义与匹配器共享口径。
 */
class TestCrossModuleGlobAndFeedback {

    @Test
    void globMatchesSegmentSemantics() {
        assertTrue(TaskRunner.globMatches("model/*.x", "model/gen.x"));
        assertFalse(TaskRunner.globMatches("model/*.x", "model/sub/gen.x"), "* must not cross segments");
        assertTrue(TaskRunner.globMatches("src/**/_gen/**", "src/main/java/io/x/entity/_gen/A.java"));
        assertFalse(TaskRunner.globMatches("src/**/_gen/**", "src/main/java/io/x/entity/A.java"));
    }

    @Test
    void taskOwnerRoutingUsesSameMatcher() {
        // planner 侧与 runner 侧共用 globMatches，保证豁免判定与指纹展开口径一致
        String glob = "../model/nop-code.orm.xml";
        assertTrue(TaskRunner.globMatches(glob, "../model/nop-code.orm.xml"));
        assertFalse(TaskRunner.globMatches(glob, "../model/other.xml"));
    }
}
