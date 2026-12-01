package io.nop.ib.compile;

import io.nop.ib.NopIbException;
import io.nop.ib.index.UnitIndex;
import io.nop.ib.index.UnitIndexStore;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TestPostMavenIndexFailure {
    @Test
    void corruptRebuiltProductCannotLeaveOldIndexTrusted(@TempDir Path repo) throws Exception {
        Path output = repo.resolve("module/target/classes/example");
        Files.createDirectories(output);
        Files.write(output.resolve("Bad.class"), new byte[]{1, 2, 3});
        IbModule module = new IbModule();
        module.setGroupId("example");
        module.setArtifactId("module");
        module.setBasedir("module");
        module.setOutputDir("module/target/classes");
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.addModule(module);
        UnitIndexStore store = new UnitIndexStore(repo);
        store.save(UnitIndex.empty("module"));
        IncrementalCompileExecutor executor = new IncrementalCompileExecutor(model, store);
        var refresh = IncrementalCompileExecutor.class.getDeclaredMethod("refreshIndexAfterMaven", IbModule.class);
        refresh.setAccessible(true);

        InvocationTargetException failure = assertThrows(InvocationTargetException.class,
                () -> refresh.invoke(executor, module));
        assertInstanceOf(NopIbException.class, failure.getCause(),
                "an unreadable rebuilt product must not leave the old index trusted");
        assertFalse(store.exists("module"), "an unusable post-build index must not remain on disk");
    }
}
