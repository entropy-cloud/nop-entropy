package io.nop.code.cli;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.core.lang.json.JsonTool;
import io.nop.autotest.junit.JunitAutoTestCase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static io.nop.code.cli.CodeCliTestSupport.execute;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N12.2 (plan 43): focused tests for the {@code validate} command — a valid fixture against a real
 * platform xdef ({@code /nop/schema/validator.xdef}), an unknown-child violation, a missing
 * {@code x:schema} attribute and mixed-batch exit semantics, all driven through the real picocli
 * root command via {@link CodeCliTestSupport#execute}.
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestValidateCommand extends JunitAutoTestCase {
    static final String XNS = "xmlns:x=\"/nop/schema/xdsl.xdef\"";
    static final String SCHEMA = "x:schema=\"/nop/schema/validator.xdef\"";

    @TempDir
    Path tempDir;

    @Override
    public File getCasesDir() {
        return new File(getTargetDir(), "_cases");
    }

    private Path writeFixture(String name, String xml) throws Exception {
        Path file = tempDir.resolve(name);
        Files.writeString(file, xml);
        return file;
    }

    private String validXml() {
        return "<validator " + SCHEMA + " " + XNS + "/>";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> resultOf(String json, String file) {
        List<Map<String, Object>> results = (List<Map<String, Object>>) JsonTool.parse(json);
        for (Map<String, Object> result : results) {
            if (file.equals(result.get("file"))) {
                return result;
            }
        }
        throw new AssertionError("no result for file " + file);
    }

    @Test
    void testValidFixturePasses() throws Exception {
        Path file = writeFixture("ok.xml", validXml());
        CodeCliTestSupport.Result r = execute(tempDir, "validate", "--files", file.toString());
        assertEquals(0, r.exit(), r.stderr());
        Map<String, Object> result = resultOf(r.stdout(), file.toString());
        assertEquals(Boolean.TRUE, result.get("valid"));
        assertTrue(((List<?>) result.get("violations")).isEmpty());
    }

    @Test
    void testUnknownChildViolationFails() throws Exception {
        Path file = writeFixture("bad.xml",
                "<validator " + SCHEMA + " " + XNS + "><bogus/></validator>");
        CodeCliTestSupport.Result r = execute(tempDir, "validate", "--files", file.toString());
        assertEquals(1, r.exit(), "any violation must exit 1");
        Map<String, Object> result = resultOf(r.stdout(), file.toString());
        assertEquals(Boolean.FALSE, result.get("valid"));
        List<Map<String, Object>> violations =
                (List<Map<String, Object>>) result.get("violations");
        assertEquals(1, violations.size());
        String message = String.valueOf(violations.get(0).get("message"));
        assertFalse(message.isEmpty());
        assertTrue(violations.get(0).get("location") != null);
    }

    @Test
    void testMissingSchemaAttributeFailsExplicitly() throws Exception {
        Path file = writeFixture("noschema.xml", "<validator/>");
        CodeCliTestSupport.Result r = execute(tempDir, "validate", "--files", file.toString());
        assertEquals(1, r.exit(), "missing x:schema must be an explicit failure, not silent success");
        assertTrue(r.stderr().contains("x:schema") || r.stderr().contains("no-schema"),
                r.stderr());
    }

    @Test
    void testMissingFileFailsExplicitly() throws Exception {
        Path missing = tempDir.resolve("no-such-file.xml");
        CodeCliTestSupport.Result r = execute(tempDir, "validate", "--files", missing.toString());
        assertEquals(1, r.exit());
        assertTrue(!r.stderr().isEmpty());
    }

    @Test
    void testMixedBatchExitSemantics() throws Exception {
        Path ok = writeFixture("mixed-ok.xml", validXml());
        Path bad = writeFixture("mixed-bad.xml",
                "<validator " + SCHEMA + " " + XNS + "><bogus/></validator>");

        CodeCliTestSupport.Result allValid = execute(tempDir,
                "validate", "--files", ok.toString() + "," + writeFixture("mixed-ok2.xml", validXml()));
        assertEquals(0, allValid.exit(), allValid.stderr());

        CodeCliTestSupport.Result mixed = execute(tempDir,
                "validate", "--files", ok.toString() + "," + bad.toString());
        assertEquals(1, mixed.exit(), "one invalid file in a batch must exit 1");
        assertEquals(Boolean.TRUE, resultOf(mixed.stdout(), ok.toString()).get("valid"));
        assertEquals(Boolean.FALSE, resultOf(mixed.stdout(), bad.toString()).get("valid"));
    }

    @Test
    void testTextFormat() throws Exception {
        Path bad = writeFixture("text-bad.xml",
                "<validator " + SCHEMA + " " + XNS + "><bogus/></validator>");
        CodeCliTestSupport.Result r = execute(tempDir, "validate", "--files", bad.toString(),
                "--format", "text");
        assertEquals(1, r.exit());
        assertTrue(r.stdout().contains("false"), r.stdout());
        assertTrue(r.stdout().contains("text-bad.xml"), r.stdout());
    }
}
