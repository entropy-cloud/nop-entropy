package io.nop.ib.scope;

import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Regression pin for the live defect found during plan 2609 verification:
 * Windows paths with backslashes ({@code Path.toString()} output) never
 * matched the '/'-based model facts, so {@code test --class nop-ib:...} on
 * Windows misattributed an EXISTING module's sources as "outside reactor
 * modules" and forced the Maven fallback (which then times out on the big
 * reactor). The fix normalizes '\' → '/' at the classification choke point
 * (ScopePlanner.classifyAll) and in IbModel.moduleForPath itself.
 */
class TestWindowsPathModuleAttribution {

    private IbModel modelWithNopIb() {
        IbModel model = new IbModel();
        IbModule m = new IbModule();
        m.setArtifactId("nop-ib");
        m.setBasedir("nop-tools/nop-ib");
        m.setSourceDir("nop-tools/nop-ib/src/main/java");
        m.setTestSourceDir("nop-tools/nop-ib/src/test/java");
        model.addModule(m);
        return model;
    }

    /** moduleForPath must accept both separators (model facts are always '/'). */
    @Test
    void moduleForPathAcceptsBackslashPath() {
        IbModel model = modelWithNopIb();
        assertNotNull(model.moduleForPath("nop-tools\\nop-ib\\src\\test\\java\\X.java"),
                "backslash path must attribute to the module");
        assertEquals("nop-ib", model.moduleForPath("nop-tools\\nop-ib\\src\\X.java").getArtifactId());
        assertEquals("nop-ib", model.moduleForPath("nop-tools/nop-ib/src/X.java").getArtifactId());
        assertNull(model.moduleForPath("nop-other\\src\\X.java"), "unrelated path stays null");
    }

    /** ScopePlanner must classify a backslash test source as TEST_JAVA, not OTHER/outside. */
    @Test
    void classifyAllTreatsBackslashTestSourceAsTestNotOther() {
        ScopePlanner planner = new ScopePlanner(modelWithNopIb(), null, null);
        ModuleChanges changes = planner.classifyAll(List.of(
                "nop-tools\\nop-ib\\src\\test\\java\\io\\nop\\ib\\util\\TestFastHashXxh64Vectors.java"));
        // previously: module == null → OTHER → plan() set "outside reactor" fallback
        assertEquals(1, changes.pathsOf("nop-ib", ChangeClassifier.Kind.TEST_JAVA).size(),
                "backslash test source must be TEST_JAVA inside nop-ib");
        assertEquals(0, changes.outsideModules().size(),
                "no path may be reported outside reactor modules");
    }
}
