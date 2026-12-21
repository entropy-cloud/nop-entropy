package io.nop.refactor.core.cli;

import io.nop.refactor.core.NopRefactorException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rename subcommand's fail-closed argument matrix (plan 2655/WI-R1,
 * adjudication 4): every illegal shape throws with the usage line attached
 * (the CLI maps it to exit code 2), never a guessed default. Pure parsing —
 * no adapter, no registry, no reactor-cycle dependency on nop-refactor-java
 * (the approver-2 module-cycle constraint).
 */
public class TestRenameCliOptions {

    private static final String USAGE_FRAGMENT = "usage: nop-refactor rename";

    private NopRefactorException parseError(String... args) {
        NopRefactorException e = assertThrows(NopRefactorException.class,
                () -> RenameCliOptions.parse(args));
        assertTrue(e.getMessage().contains(USAGE_FRAGMENT),
                "every fail-closed rejection carries the usage line: " + e.getMessage());
        return e;
    }

    @Test
    void symbolFormParses() {
        RenameCliOptions options = RenameCliOptions.parse("rename", "preview",
                "--symbol", "a.b.Service", "--new-name", "Svc", "--json", "src");
        assertEquals(RefactorOptions.Mode.PREVIEW, options.mode());
        assertEquals("a.b.Service", options.fqn());
        assertEquals("Svc", options.newName());
        assertTrue(options.json());
        assertEquals(List.of("src"), options.targets());
        assertFalse(options.isOffsetForm());
    }

    @Test
    void offsetFormParses() {
        RenameCliOptions options = RenameCliOptions.parse("rename", "apply",
                "--file", "src/A.java", "--offset", "42", "--new-name", "other", "src");
        assertEquals(RefactorOptions.Mode.APPLY, options.mode());
        assertEquals("src/A.java", options.file());
        assertEquals(42L, options.offset());
        assertTrue(options.isOffsetForm());
    }

    @Test
    void missingModeExitsTwo() {
        NopRefactorException e = parseError("rename", "--symbol", "a.B",
                "--new-name", "x", "src");
        assertTrue(e.getMessage().contains("mode token"), e.getMessage());
    }

    @Test
    void unknownModeExitsTwo() {
        parseError("rename", "frobnicate", "--symbol", "a.B", "--new-name", "x", "src");
    }

    @Test
    void neitherLocatorExitsTwo() {
        NopRefactorException e = parseError("rename", "preview", "--new-name", "x", "src");
        assertTrue(e.getMessage().contains("exactly one"), e.getMessage());
        assertTrue(e.getMessage().contains("neither"), e.getMessage());
    }

    @Test
    void bothLocatorsExitTwo() {
        NopRefactorException e = parseError("rename", "preview", "--symbol", "a.B",
                "--file", "src/A.java", "--offset", "1", "--new-name", "x", "src");
        assertTrue(e.getMessage().contains("exactly one"), e.getMessage());
        assertTrue(e.getMessage().contains("both"), e.getMessage());
    }

    @Test
    void fileWithoutOffsetExitsTwo() {
        NopRefactorException e = parseError("rename", "preview", "--file", "src/A.java",
                "--new-name", "x", "src");
        assertTrue(e.getMessage().contains("'--file <p>' and"), e.getMessage());
    }

    @Test
    void offsetWithoutFileExitsTwo() {
        NopRefactorException e = parseError("rename", "preview", "--offset", "1",
                "--new-name", "x", "src");
        assertTrue(e.getMessage().contains("only --offset"), e.getMessage());
    }

    @Test
    void missingOffsetValueExitsTwo() {
        // approver-1 C3 sub-case: the flag at the end of the argv has no
        // value to consume
        NopRefactorException e = parseError("rename", "preview", "--file", "src/A.java",
                "--offset", "--new-name", "x", "src");
        assertTrue(e.getMessage().contains("--offset"), e.getMessage());
    }

    @Test
    void nonNumericOffsetExitsTwo() {
        // approver-1 C3 sub-case: a non-numeric offset is a usage error, not
        // a later engine abort
        NopRefactorException e = parseError("rename", "preview", "--file", "src/A.java",
                "--offset", "abc", "--new-name", "x", "src");
        assertTrue(e.getMessage().contains("numeric byte offset"), e.getMessage());
    }

    @Test
    void missingNewNameExitsTwo() {
        NopRefactorException e = parseError("rename", "preview", "--symbol", "a.B", "src");
        assertTrue(e.getMessage().contains("--new-name"), e.getMessage());
    }

    @Test
    void nonIdentifierNewNameExitsTwo() {
        parseError("rename", "preview", "--symbol", "a.B", "--new-name", "1abc", "src");
    }

    @Test
    void emptyTargetsExitTwo() {
        NopRefactorException e = parseError("rename", "preview", "--symbol", "a.B",
                "--new-name", "x");
        assertTrue(e.getMessage().contains("at least one target"), e.getMessage());
    }

    @Test
    void unknownFlagExitsTwo() {
        parseError("rename", "preview", "--symbol", "a.B", "--new-name", "x",
                "--frobnicate", "src");
    }

    @Test
    void rulesFlagIsNotApplicableOnTheRenameFace() {
        // --rules is the rewrite face's grammar: on the rename face it is an
        // unknown option (the rename has no ruleset, plan 12 isomorphism)
        parseError("rename", "preview", "--rules", "/demo/rules", "--symbol", "a.B",
                "--new-name", "x", "src");
    }
}
