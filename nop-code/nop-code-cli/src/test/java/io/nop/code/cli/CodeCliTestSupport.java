package io.nop.code.cli;

import io.nop.code.service.graph.ICodeIndexExporter;
import io.nop.code.service.impl.graph.CodeIndexExporter;
import io.nop.core.lang.json.JsonTool;
import picocli.CommandLine;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Shared helpers for the container tests: argv execution through the real root command and a
 * minimal Java project fixture. No container lifecycle lives here (JunitAutoTestCase owns it).
 */
final class CodeCliTestSupport {
    private CodeCliTestSupport() {
    }

    static Result execute(Path dataDir, String... argv) {
        CommandLine commandLine = new CommandLine(new NopCodeRootCommand());
        commandLine.setExecutionExceptionHandler(new NopCodeCliExceptionHandler(false));
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        commandLine.setOut(new PrintWriter(out, true));
        commandLine.setErr(new PrintWriter(err, true));

        List<String> args = new ArrayList<>();
        args.add("--data-dir");
        args.add(dataDir.toString());
        args.addAll(Arrays.asList(argv));
        int exit = commandLine.execute(args.toArray(new String[0]));
        return new Result(exit, out.toString(), err.toString());
    }

    static Path createJavaProject(Path root) throws IOException {
        Path src = root.resolve("src/main/java/com/example");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Hello.java"), """
                package com.example;

                public class Hello {
                    public int add(int a, int b) {
                        return a + b;
                    }
                }
                """);
        Files.writeString(src.resolve("Greeter.java"), """
                package com.example;

                public class Greeter {
                    private final Hello hello = new Hello();

                    public int greet() {
                        return hello.add(1, 2);
                    }
                }
                """);
        return root;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> parse(String json) {
        return (Map<String, Object>) JsonTool.parse(json);
    }

    /**
     * Sets a protected exporter field for one action and restores the original value afterwards.
     * Test-only reflection: the bean is a container singleton, so leaking the change would affect
     * other test methods.
     */
    static <T> T withExporterField(ICodeIndexExporter exporter, String fieldName, Object value,
                                   Supplier<T> action) {
        CodeIndexExporter bean = (CodeIndexExporter) exporter;
        try {
            Field field = CodeIndexExporter.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            Object original = field.get(bean);
            field.set(bean, value);
            try {
                return action.get();
            } finally {
                field.set(bean, original);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot set the exporter field " + fieldName, e);
        }
    }

    record Result(int exit, String stdout, String stderr) {
    }
}
