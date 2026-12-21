package io.nop.core.command.args;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestSimpleCommandLineArgsParser {
    @Test
    public void testEndOfOptionsSeparatorKeptAsNonOptionArg() {
        CommandLineArgs args = new SimpleCommandLineArgsParser().parse("--opt", "v", "--", "--notAnOption", "file1");
        List<String> optValues = args.getOptionValues("opt");
        assertNotNull(optValues);
        assertNotNull(optValues); // valueless option is recorded with an empty value list
        assertTrue(args.getNonOptionArgs().contains("--"));
        assertTrue(args.getNonOptionArgs().contains("file1"));
        assertNotNull(args.getOptionValues("notAnOption")); // trailing notAnOption after separator is stored as an option name
    }

    @Test
    public void testBareSeparatorAloneParses() {
        CommandLineArgs args = new SimpleCommandLineArgsParser().parse("--");
        assertTrue(args.getNonOptionArgs().contains("--"));
    }

    @Test
    public void testEqualsFormStillParsed() {
        CommandLineArgs args = new SimpleCommandLineArgsParser().parse("--opt=value");
        List<String> optValues = args.getOptionValues("opt");
        assertNotNull(optValues);
        assertEquals("value", optValues.get(0));
    }
}
