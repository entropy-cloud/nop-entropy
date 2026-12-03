package io.nop.ib.cli;

import io.nop.ib.NopIbException;
import io.nop.ib.compile.ClasspathMaterializer;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.json.JsonOut;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;

import java.io.File;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Read-only classpath export for debugger/dev launchers (dev-launcher design
 * §3.2). Reuses the ordered fast-path materialization: reactor output dirs
 * first, external jars resolved read-only. Never mutates build state and never
 * enters the build job lane.
 */
public final class ClasspathCommand {

    private ClasspathCommand() {
    }

    public static int classpath(IbEngine engine, String moduleId, String scope, String format,
                                Path argFile, boolean json, PrintStream out, PrintStream err) {
        if (moduleId == null || moduleId.isBlank())
            throw new NopIbException("usage error: classpath requires --module <artifactId|basedir>");
        if (!"main".equals(scope) && !"test".equals(scope) && !"runtime".equals(scope))
            throw new NopIbException("usage error: --scope must be main|test|runtime, got: " + scope);
        if (!"raw".equals(format) && !"argfile".equals(format))
            throw new NopIbException("usage error: --format must be raw|argfile, got: " + format);

        IbModel model = engine.model();
        IbModule module = model.module(moduleId);
        if (module == null)
            module = model.moduleByBasedir(moduleId);
        if (module == null)
            throw new NopIbException("unknown module '" + moduleId + "' — use artifactId or basedir");

        ClasspathMaterializer materializer = new ClasspathMaterializer(model);
        ClasspathMaterializer.Materialized cp = switch (scope) {
            case "test" -> materializer.testClasspath(module);
            case "runtime" -> materializer.runtimeClasspath(module);
            default -> materializer.mainClasspath(module);
        };
        if (!cp.complete())
            throw new NopIbException("incomplete classpath for module " + module.getArtifactId()
                    + ": missing external artifacts " + cp.missing());

        // Reactor output dirs are relative to the repo root in the model.
        // Resolve them before export: the dev launcher runs from a clean cwd,
        // where relative classpath entries would not resolve at all.
        java.util.List<String> entries = new java.util.ArrayList<>();
        for (String entry : cp.entries()) {
            Path p = Path.of(entry);
            entries.add(p.isAbsolute() ? entry : engine.getRepoRoot().resolve(p).toString());
        }

        String separator = File.pathSeparator;
        String joined = String.join(separator, entries);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("module", module.getArtifactId());
        result.put("scope", scope);
        result.put("format", format);
        result.put("entries", entries);
        result.put("classpath", joined);

        if ("argfile".equals(format)) {
            Path repoNorm = engine.getRepoRoot().toAbsolutePath().normalize();
            Path target = argFile != null ? argFile : Path.of("target", "nop-ib", module.getArtifactId() + ".args");
            if (!target.isAbsolute())
                target = repoNorm.resolve(target);
            target = target.toAbsolutePath().normalize();
            if (!target.startsWith(repoNorm))
                throw new NopIbException("usage error: --out path escapes repo root: " + argFile);
            writeArgFile(target, joined);
            result.put("argFile", target.toString());
            if (json) {
                out.println(JsonOut.write(result));
            } else {
                out.println(target);
            }
        } else {
            if (json) {
                out.println(JsonOut.write(result));
            } else {
                out.println(joined);
            }
        }
        return 0;
    }

    /**
     * JEP 293 argfile: one quoted -cp argument. Rejects embedded CR/LF (which
     * would break out of the quoted argument in an argfile) and escapes every
     * backslash and double quote so trailing backslashes cannot escape the
     * closing quote. Written with the platform charset.
     */
    static void writeArgFile(Path target, String classpath) {
        if (classpath.indexOf('\n') >= 0 || classpath.indexOf('\r') >= 0)
            throw new NopIbException("usage error: classpath contains illegal newline character");
        StringBuilder sb = new StringBuilder("-cp \"");
        for (int i = 0; i < classpath.length(); i++) {
            char c = classpath.charAt(i);
            if (c == '\\') {
                sb.append("\\\\");
            } else if (c == '"') {
                sb.append("\\\"");
            } else {
                sb.append(c);
            }
        }
        sb.append("\"\n");
        try {
            Path parent = target.toAbsolutePath().getParent();
            if (parent != null)
                Files.createDirectories(parent);
            Files.writeString(target, sb.toString(), Charset.defaultCharset());
        } catch (java.io.IOException e) {
            throw new NopIbException("failed to write classpath argfile " + target + ": " + e.getMessage());
        }
    }
}
