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
 * (DF-13a / TEST-04): surefire {@code groups} is forwarded as
 * {@code -Dnop.ib.includeTags} and executes ONLY the tagged subset.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class TestIncludedTagFilter {

    public static class Probe {
        @Test
        void plain() {
            throw new AssertionError("untagged test must NOT run when groups=fast");
        }

        @Tag("fast")
        @Test
        void fastOne() {
        }
    }

    @Test
    void includeTagsKeepsOnlyTaggedTestsThroughForkRunner(@TempDir Path repo) {
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        IbModule mod = new IbModule();
        mod.setArtifactId("probe");
        mod.setBasedir("");
        mod.setSurefireGroups("fast");
        model.addModule(mod);

        List<String> cpEntries = List.of(System.getProperty("java.class.path").split(
                java.util.regex.Pattern.quote(File.pathSeparator)));
        ClasspathMaterializer.Materialized cp = new ClasspathMaterializer.Materialized(cpEntries, List.of());

        JUnitForkExecutor.ForkResult res = new JUnitForkExecutor(model)
                .execute(mod, cp, List.of(Probe.class.getName()), Duration.ofSeconds(20));
        assertEquals(0, res.exitCode(), "untagged failing test must be filtered out: " + res.summary());
        assertEquals(1, ((Number) res.summary().get("tests")).intValue(),
                "only the @Tag(fast) test should execute: " + res.summary());
    }
}
