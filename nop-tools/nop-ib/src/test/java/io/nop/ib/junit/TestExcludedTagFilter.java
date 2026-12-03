package io.nop.ib.junit;

import io.nop.ib.compile.ClasspathMaterializer;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * End-to-end pin through {@link JUnitForkExecutor} and {@link IbJUnitRunner}
 * (DF-13a / TEST-04): surefire {@code excludedGroups} is forwarded as
 * {@code -Dnop.ib.excludeTags} and drops tagged tests at discovery/execution.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class TestExcludedTagFilter {

    public static class Probe {
        @Test
        void plain() {
        }

        @Tag("slow")
        @Test
        void slowOne() {
            throw new AssertionError("slow tagged test must be excluded by excludedGroups");
        }
    }

    @Test
    void excludeTagsDropsTaggedTestsThroughForkRunner(@TempDir Path repo) {
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        IbModule mod = new IbModule();
        mod.setArtifactId("probe");
        mod.setBasedir("");
        mod.setSurefireExcludedGroups("slow");
        model.addModule(mod);

        List<String> cpEntries = List.of(System.getProperty("java.class.path").split(
                java.util.regex.Pattern.quote(File.pathSeparator)));
        ClasspathMaterializer.Materialized cp = new ClasspathMaterializer.Materialized(cpEntries, List.of());

        JUnitForkExecutor.ForkResult res = new JUnitForkExecutor(model)
                .execute(mod, cp, List.of(Probe.class.getName()), Duration.ofSeconds(20));
        assertEquals(0, res.exitCode(), "slow failing test must be excluded: " + res.summary());
        assertEquals(1, ((Number) res.summary().get("tests")).intValue(),
                "only the untagged test should execute: " + res.summary());
    }
}
