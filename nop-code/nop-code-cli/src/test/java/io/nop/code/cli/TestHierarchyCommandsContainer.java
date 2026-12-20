package io.nop.code.cli;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.code.service.api.ICodeIndexService;
import io.nop.core.lang.json.JsonTool;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static io.nop.code.cli.CodeCliTestSupport.execute;
import static io.nop.code.cli.CodeCliTestSupport.parse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Container test for the {@code symbol} hierarchy subcommands with the real service bean on a
 * temporary H2 database, driven through the root command at argv level. The payload is compared
 * with a direct {@link ICodeIndexService} call after canonicalizing child-list order.
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestHierarchyCommandsContainer extends JunitAutoTestCase {
    @TempDir
    Path tempDir;

    @Inject
    ICodeIndexService codeIndexService;

    @Override
    public File getCasesDir() {
        return new File(getTargetDir(), "_cases");
    }

    @Test
    void typeAndCallHierarchyThroughArgvMatchDirectService() throws IOException {
        String indexId = "hier-1";
        Path dataDir = index(CodeCliTestSupport.createInheritanceProject(tempDir.resolve("project")),
                indexId);
        String derived = "com.example.Derived";
        String derivedMethod = "com.example.Derived.derived";
        String caller = "com.example.Derived.caller";

        // ===== type-hierarchy: super =====
        CodeCliTestSupport.Result superResult = execute(dataDir,
                "symbol", "type-hierarchy", "--index-id", indexId,
                "--qualified-name", derived, "--direction", "super");
        assertEquals(0, superResult.exit(), superResult.stderr());
        assertEquals(canonical(parse(JsonTool.stringify(
                        codeIndexService.getTypeHierarchy(indexId, derived, "super", 5)))),
                canonical(parse(superResult.stdout())));
        Map<String, Object> superRoot = parse(superResult.stdout());
        assertEquals(derived, symbolQualifiedName(superRoot));
        List<Map<String, Object>> superTypes = children(superRoot, "superTypes");
        assertNotNull(superTypes, "super direction must set superTypes");
        assertFalse(superTypes.isEmpty(), "Derived extends Base");
        assertTrue(superTypes.stream().anyMatch(node -> "Base".equals(symbolName(node))),
                superResult.stdout());

        // ===== type-hierarchy: sub from Base =====
        CodeCliTestSupport.Result subResult = execute(dataDir,
                "symbol", "type-hierarchy", "--index-id", indexId,
                "--qualified-name", "com.example.Base", "--direction", "sub");
        assertEquals(0, subResult.exit(), subResult.stderr());
        assertEquals(canonical(parse(JsonTool.stringify(
                        codeIndexService.getTypeHierarchy(indexId, "com.example.Base", "sub", 5)))),
                canonical(parse(subResult.stdout())));
        List<Map<String, Object>> subTypes = children(parse(subResult.stdout()), "subTypes");
        if (subTypes != null && !subTypes.isEmpty()) {
            assertTrue(subTypes.stream().anyMatch(node -> "Derived".equals(symbolName(node))),
                    "when the analyzer resolves the edge, Base's subTypes must contain Derived");
        }

        // ===== type-hierarchy: both sets both keys =====
        CodeCliTestSupport.Result bothTypes = execute(dataDir,
                "symbol", "type-hierarchy", "--index-id", indexId, "--qualified-name", derived);
        assertEquals(0, bothTypes.exit(), bothTypes.stderr());
        Map<String, Object> bothTypesRoot = parse(bothTypes.stdout());
        assertTrue(bothTypesRoot.containsKey("superTypes"), bothTypes.stdout());
        assertTrue(bothTypesRoot.containsKey("subTypes"), bothTypes.stdout());

        // ===== call-hierarchy: outgoing =====
        CodeCliTestSupport.Result outgoing = execute(dataDir,
                "symbol", "call-hierarchy", "--index-id", indexId,
                "--qualified-name", caller, "--direction", "outgoing");
        assertEquals(0, outgoing.exit(), outgoing.stderr());
        assertEquals(canonical(parse(JsonTool.stringify(
                        codeIndexService.getCallHierarchy(indexId, caller, "outgoing", 3)))),
                canonical(parse(outgoing.stdout())));
        List<Map<String, Object>> callees = children(parse(outgoing.stdout()), "callees");
        assertNotNull(callees, "outgoing must set callees");
        assertTrue(callees.stream().anyMatch(node -> "derived".equals(symbolName(node))),
                outgoing.stdout());

        // ===== call-hierarchy: incoming =====
        CodeCliTestSupport.Result incoming = execute(dataDir,
                "symbol", "call-hierarchy", "--index-id", indexId,
                "--qualified-name", derivedMethod, "--direction", "incoming");
        assertEquals(0, incoming.exit(), incoming.stderr());
        assertEquals(canonical(parse(JsonTool.stringify(
                        codeIndexService.getCallHierarchy(indexId, derivedMethod, "incoming", 3)))),
                canonical(parse(incoming.stdout())));
        List<Map<String, Object>> callers = children(parse(incoming.stdout()), "callers");
        assertNotNull(callers, "incoming must set callers");
        assertTrue(callers.stream().anyMatch(node -> "caller".equals(symbolName(node))),
                incoming.stdout());

        // ===== call-hierarchy: both sets both keys =====
        CodeCliTestSupport.Result bothCalls = execute(dataDir,
                "symbol", "call-hierarchy", "--index-id", indexId, "--qualified-name", derivedMethod);
        assertEquals(0, bothCalls.exit(), bothCalls.stderr());
        Map<String, Object> bothCallsRoot = parse(bothCalls.stdout());
        assertTrue(bothCallsRoot.containsKey("callees"), bothCalls.stdout());
        assertTrue(bothCallsRoot.containsKey("callers"), bothCalls.stdout());

        // ===== unknown qualified name: the service asymmetry is passed through =====
        CodeCliTestSupport.Result unknownType = execute(dataDir,
                "symbol", "type-hierarchy", "--index-id", indexId,
                "--qualified-name", "com.example.NoSuch");
        assertEquals(0, unknownType.exit(), unknownType.stderr());
        assertEquals("null\n", unknownType.stdout());

        CodeCliTestSupport.Result unknownCall = execute(dataDir,
                "symbol", "call-hierarchy", "--index-id", indexId,
                "--qualified-name", "com.example.NoSuch");
        assertEquals(0, unknownCall.exit(), unknownCall.stderr());
        assertEquals(canonical(parse(JsonTool.stringify(
                        codeIndexService.getCallHierarchy(indexId, "com.example.NoSuch", "both", 3)))),
                canonical(parse(unknownCall.stdout())),
                "the CLI must not add its own symbol-existence check");
    }

    // ===== helpers =====

    private Path index(Path project, String indexId) {
        Path dataDir = tempDir.resolve("data");
        CodeCliTestSupport.Result indexed = execute(dataDir,
                "index", "--project", project.toString(), "--index-id", indexId);
        assertEquals(0, indexed.exit(), indexed.stderr());
        return dataDir;
    }

    private static String symbolQualifiedName(Map<String, Object> node) {
        Map<String, Object> symbol = asMap(node.get("symbol"));
        return symbol == null ? null : (String) symbol.get("qualifiedName");
    }

    private static String symbolName(Map<String, Object> node) {
        Map<String, Object> symbol = asMap(node.get("symbol"));
        return symbol == null ? null : (String) symbol.get("name");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> children(Map<String, Object> node, String key) {
        Object value = node.get(key);
        return value instanceof List ? (List<Map<String, Object>>) value : null;
    }

    /**
     * Recursively sorts map keys and the hierarchy child lists by symbol qualified name, so the
     * comparison does not depend on the unspecified traversal order of the service.
     */
    private static Object canonical(Object node) {
        if (node instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                sorted.put(String.valueOf(entry.getKey()), canonical(entry.getValue()));
            }
            sortChildList(sorted, "superTypes");
            sortChildList(sorted, "subTypes");
            sortChildList(sorted, "callees");
            sortChildList(sorted, "callers");
            return sorted;
        }
        if (node instanceof List<?> list) {
            List<Object> result = new ArrayList<>();
            for (Object item : list) {
                result.add(canonical(item));
            }
            return result;
        }
        return node;
    }

    @SuppressWarnings("unchecked")
    private static void sortChildList(Map<String, Object> node, String key) {
        Object value = node.get(key);
        if (!(value instanceof List<?> list)) {
            return;
        }
        List<Object> children = new ArrayList<>((List<Object>) list);
        children.sort(Comparator.comparing(TestHierarchyCommandsContainer::symbolSortKey));
        node.put(key, children);
    }

    private static String symbolSortKey(Object child) {
        if (child instanceof Map<?, ?> map && map.get("symbol") instanceof Map<?, ?> symbol) {
            return String.valueOf(symbol.get("qualifiedName"));
        }
        return String.valueOf(child);
    }
}
