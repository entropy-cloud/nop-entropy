package io.nop.code.core.semantics;

import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.component.ResourceComponentManager;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 45 Phase 1: {@code usagePolicies} 规则族装载证明——xdef 校验、Delta 合并、
 * 值域 fail-closed（设计 ai-dev/design/nop-code/usage-analysis-design.md §3.1/§3.4）。
 */
public class TestUsagePolicyDslLoading {

    @BeforeAll
    static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    @Test
    void testParseAllUsagePolicySections() {
        CodeSemanticsModel model = CodeSemanticsParser.load(
                "/test/code-semantics/demo/usage-base.code-semantics.xml");

        assertEquals("usage-base-fixture", model.getName());
        assertEquals(1, model.getUsagePolicies().size());

        UsagePolicyRule rule = model.getUsagePolicies().get(0);
        assertEquals("fixture-usage", rule.id());

        assertEquals(2, rule.channels().size());
        assertEquals("**/*.view.xml", rule.channels().get(0).fileGlob());
        assertEquals("FRONTEND", rule.channels().get(0).channel());
        assertEquals("BACKEND", rule.channels().get(1).channel());

        assertEquals(2, rule.generatedGlobs().size());
        assertEquals("**/_gen/**", rule.generatedGlobs().get(0).glob());

        assertEquals(2, rule.standardActions().size());
        assertEquals("__findPage", rule.standardActions().get(0).pattern());
        assertTrue(rule.standardActions().get(0).matchBases());
        assertFalse(rule.standardActions().get(1).matchBases());

        assertEquals(2, rule.observationExcludes().size());
        assertEquals("OBSERVABILITY", rule.observationExcludes().get(0).role());
        assertEquals("org.slf4j.Logger*", rule.observationExcludes().get(0).call());
        assertEquals("TEST", rule.observationExcludes().get(1).role());
        assertEquals("**/src/test/**/*.java", rule.observationExcludes().get(1).fileGlob());

        assertEquals(2, rule.readDegrees().size());
        assertEquals("io.nop.api.core.config.AppConfig#var", rule.readDegrees().get(0).call());
        assertEquals("VALUE", rule.readDegrees().get(0).degree());
        assertEquals("DECISION", rule.readDegrees().get(1).degree());
    }

    @Test
    void testDeltaMergeOverridesChannelAndAppends() {
        CodeSemanticsModel model = CodeSemanticsParser.load(
                "/test/code-semantics/demo/usage.code-semantics.xml");

        assertEquals(1, model.getUsagePolicies().size());
        UsagePolicyRule rule = model.getUsagePolicies().get(0);
        assertEquals("fixture-usage", rule.id());

        // 同 fileGlob 覆盖：view.xml 由基线 FRONTEND 改为 BACKEND
        assertTrue(rule.channels().stream().anyMatch(c ->
                        "**/*.view.xml".equals(c.fileGlob()) && "BACKEND".equals(c.channel())),
                "delta must override the channel for the same fileGlob key");
        // 基线未覆盖的 java 通道保留
        assertTrue(rule.channels().stream().anyMatch(c ->
                        "**/*.java".equals(c.fileGlob()) && "BACKEND".equals(c.channel())));
        // 新 fileGlob 追加
        assertTrue(rule.channels().stream().anyMatch(c ->
                        "**/*.xpl".equals(c.fileGlob()) && "BACKEND".equals(c.channel())));
        // 其余子节继承基线
        assertEquals(2, rule.generatedGlobs().size());
        assertEquals(2, rule.standardActions().size());
        assertEquals(2, rule.observationExcludes().size());
        assertEquals(2, rule.readDegrees().size());
    }

    @Test
    void testXdefResourceIsDiscoverable() {
        assertNotNull(ResourceComponentManager.instance().loadComponentModel(
                CodeSemanticsParser.CODE_SEMANTICS_XDEF_PATH));
    }

    @Test
    void testUnsupportedChannelNameFailsClosed() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> CodeSemanticsParser.load("/test/code-semantics/broken/usage-bad-channel.code-semantics.xml"));
        assertTrue(e.getMessage().contains("channel.name"), e.getMessage());
    }

    @Test
    void testUnsupportedObservationRoleFailsClosed() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> CodeSemanticsParser.load("/test/code-semantics/broken/usage-bad-role.code-semantics.xml"));
        assertTrue(e.getMessage().contains("observationExclude.role"), e.getMessage());
    }

    @Test
    void testObservationExcludeWithoutContextFailsClosed() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> CodeSemanticsParser.load("/test/code-semantics/broken/usage-exclude-no-context.code-semantics.xml"));
        assertTrue(e.getMessage().contains("neither fileGlob nor call"), e.getMessage());
    }

    @Test
    void testUnsupportedReadDegreeFailsClosed() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> CodeSemanticsParser.load("/test/code-semantics/broken/usage-bad-degree.code-semantics.xml"));
        assertTrue(e.getMessage().contains("readDegree.degree"), e.getMessage());
    }

    @Test
    void testLegacyFiveArgConstructorYieldsEmptyUsagePolicies() {
        CodeSemanticsModel model = new CodeSemanticsModel("legacy", List.of(), List.of(),
                List.of(), List.of());
        assertTrue(model.getUsagePolicies().isEmpty());
    }
}
