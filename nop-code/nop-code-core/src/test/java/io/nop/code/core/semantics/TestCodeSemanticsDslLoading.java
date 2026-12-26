package io.nop.code.core.semantics;

import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.component.ResourceComponentManager;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 1 loading proofs for the {@code code-semantics} DSL (plan 37):
 * register-model discovery maps fileType {@code code-semantics.xml} to the
 * xdsl-loader, the model is validated against
 * {@code /nop/code/schema/code-semantics.xdef} (including x:extends delta
 * merge), and {@link CodeSemanticsParser} converts the validated
 * DynamicObject into the typed {@link CodeSemanticsModel}. Structural
 * violations fail closed.
 */
public class TestCodeSemanticsDslLoading {

    @BeforeAll
    static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    @Test
    void testLoadAllFourRuleFamilies() {
        CodeSemanticsModel model = CodeSemanticsParser.load("/test/code-semantics/demo/base-only.code-semantics.xml");

        assertEquals("test-fixture", model.getName());

        // propertyMapping: accessors + excludes fully loaded
        assertEquals(1, model.getPropertyMappings().size());
        PropertyMappingRule pm = model.getPropertyMappings().get(0);
        assertEquals("fixture-bean", pm.id());
        assertEquals("java", pm.language());
        assertEquals(3, pm.accessors().size());
        assertEquals("get{name}", pm.accessors().get(0).pattern());
        assertEquals("camelLower", pm.accessors().get(0).propStyle());
        assertEquals("read", pm.accessors().get(0).kind());
        assertEquals("boolean", pm.accessors().get(2).appliesTo());
        assertEquals(1, pm.excludes().size());
        assertEquals("getId", pm.excludes().get(0).pattern());
        assertEquals("io.nop.dao.api.IOrmEntity", pm.excludes().get(0).owner());

        // stringPropPath: fileGlob context + call context with argIndex
        assertEquals(1, model.getStringPropPaths().size());
        StringPropPathRule spp = model.getStringPropPaths().get(0);
        assertEquals("fixture-prop-usage", spp.id());
        assertEquals(2, spp.contexts().size());
        assertEquals("**/*.xmeta", spp.contexts().get(0).fileGlob());
        assertEquals("schema-prop-ref", spp.contexts().get(0).role());
        assertNull(spp.contexts().get(0).call());
        assertEquals("io.nop.core.reflect.BeanTool#getComplexProperty", spp.contexts().get(1).call());
        assertEquals(0, spp.contexts().get(1).argIndex());

        // classFold: guard/fold/ownerModel/visibility defaults applied
        assertEquals(1, model.getClassFolds().size());
        ClassFoldRule cf = model.getClassFolds().get(0);
        assertEquals("fixture-gen-split", cf.id());
        assertEquals("{base}", cf.subclassPattern());
        assertEquals("_{base}", cf.baseNamePattern());
        assertTrue(cf.guard().baseInGenDir());
        assertTrue(cf.guard().sourceModelExists());
        assertEquals("redirect-to-base", cf.fold().generatedMembers());
        assertEquals("**/model/*.orm.xml", cf.ownerModel().glob());
        assertEquals("entityName", cf.ownerModel().linkBy());
        assertEquals("implementation-detail", cf.visibility().generatedClass());

        // refactorPolicy: renames + forbiddenEdits
        assertEquals(1, model.getRefactorPolicies().size());
        RefactorPolicyRule rp = model.getRefactorPolicies().get(0);
        assertEquals("fixture-refactor", rp.id());
        assertEquals(1, rp.renames().size());
        assertEquals("property", rp.renames().get(0).target());
        assertEquals("accessors,ownerModelColumn,stringPropPaths", rp.renames().get(0).propagate());
        assertEquals(1, rp.forbiddenEdits().size());
        assertEquals("**/_gen/**,_*.java", rp.forbiddenEdits().get(0).pathGlob());
        assertEquals("redirect-to-model", rp.forbiddenEdits().get(0).action());
        assertEquals("regenerate", rp.forbiddenEdits().get(0).hint());
    }

    @Test
    void testDeltaOverrideReplacesBaseModel() {
        // The _delta/test/code-semantics/demo copy overrides the base resource:
        // propertyMappings replaced with the kotlin variant, other families dropped.
        CodeSemanticsModel model = CodeSemanticsParser.load("/test/code-semantics/demo/facet.code-semantics.xml");

        assertEquals("test-fixture", model.getName());
        assertEquals(1, model.getPropertyMappings().size());
        assertEquals("kotlin", model.getPropertyMappings().get(0).language(),
                "delta override must win over the base model for scalar attributes");
        // x:extends=super 合并语义：按 key（pattern）覆盖同名 accessor，未在 delta 中
        // 声明的 set/is accessor 保持基线
        assertEquals(3, model.getPropertyMappings().get(0).accessors().size());
        assertEquals("kotlin-language", model.getPropertyMappings().get(0).accessors().get(0).propStyle(),
                "delta accessor must win over the base accessor with the same key");
    }

    @Test
    void testMissingIdFailsClosed() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> CodeSemanticsParser.load("/test/code-semantics/broken/missing-id.code-semantics.xml"));
        assertTrue(e.getMessage().contains("missing-id")
                        || e.getMessage().contains("id"),
                "failure must name the structural violation: " + e.getMessage());
    }

    @Test
    void testParseRejectsUnsupportedModelType() {
        assertThrows(IllegalArgumentException.class, () -> CodeSemanticsParser.parse(null));
        assertThrows(IllegalArgumentException.class, () -> CodeSemanticsParser.parse("not-a-model"));
    }

    @Test
    void testXdefResourceIsDiscoverable() {
        assertNotNull(ResourceComponentManager.instance().loadComponentModel(
                        CodeSemanticsParser.CODE_SEMANTICS_XDEF_PATH),
                "the code-semantics xdef must be loadable through the VFS");
    }
}
