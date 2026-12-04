package io.nop.ib.compile;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * A {@code .java} fixture inside {@code src/<set>/resources} (e.g. two same-named
 * test stubs in sibling resource dirs) is NOT a compilable source and must never
 * enter a single javac invocation.
 */
class TestResourceJavaNotSource {

    @Test
    void testResourceJavaIsNotSourceRoot() {
        assertTrue(IncrementalCompileExecutor.isUnderSourceRootResources(
                "cobol-runtime-deltaloader/src/test/resources/delta-examples/_delta_test1/stubs/MyStub.java"));
        assertTrue(IncrementalCompileExecutor.isUnderSourceRootResources(
                "cobol-runtime-deltaloader/src/test/resources/delta-examples/_delta_test2/stubs/MyStub.java"));
        assertTrue(IncrementalCompileExecutor.isUnderSourceRootResources("src/test/resources/x/Foo.java"));
        assertTrue(IncrementalCompileExecutor.isUnderSourceRootResources("src/main/resources/META-INF/Foo.java"));
        // module-relative form (no leading module prefix)
        assertTrue(IncrementalCompileExecutor.isUnderSourceRootResources("src/test/resources/Foo.java"));
    }

    @Test
    void sourceRootJavaIsNotExcluded() {
        assertFalse(IncrementalCompileExecutor.isUnderSourceRootResources("src/main/java/example/Api.java"));
        assertFalse(IncrementalCompileExecutor.isUnderSourceRootResources("m/src/main/java/example/Api.java"));
        assertFalse(IncrementalCompileExecutor.isUnderSourceRootResources("m/src/test/java/example/ATest.java"));
        assertFalse(IncrementalCompileExecutor.isUnderSourceRootResources("m/src/test/java/example/Selected.java"));
        // a package literally named `resources` under a source root is NOT a resource root
        assertFalse(IncrementalCompileExecutor.isUnderSourceRootResources("src/main/java/com/foo/resources/Foo.java"));
        assertFalse(IncrementalCompileExecutor.isUnderSourceRootResources(null));
    }
}
