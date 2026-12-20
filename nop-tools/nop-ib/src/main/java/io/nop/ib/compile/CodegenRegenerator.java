package io.nop.ib.compile;

import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * 2026-12-14: in-ib ANTLR regeneration (owner adjudication: regeneration must
 * run on ib's own execution mechanism, NOT through Maven — the Maven
 * {@code generate-sources} delegation remains only as a fail-closed fallback
 * for configurations this replicator cannot guarantee).
 *
 * <p>Replicates {@code antlr4-maven-plugin} (Antlr4Mojo 4.13.2, mojo bytecode
 * verified 2026-12-14) semantics on the plain {@code org.antlr.v4.Tool} CLI:</p>
 * <ul>
 *   <li>one Tool invocation per plugin execution — token vocab resolution
 *       between lexer/parser grammars stays in-memory within the run (the
 *       coblab pom comment pins this: lexer before root, same run);</li>
 *   <li>grammar files passed sourceDir-relative, cwd = module basedir; with
 *       {@code -o}, the Tool mirrors each grammar's relative directory under
 *       the output root — the same layout the mojo's CustomTool produces
 *       ({@code target/generated-sources/antlr4/<pkg path>/<Name>.java});</li>
 *   <li>{@code -package} per package group, package = grammar dir relative to
 *       the source dir joined with dots (mojo getPackageName parity);</li>
 *   <li>flag parity: {@code -lib} (absolute), {@code -encoding},
 *       {@code -listener}/{@code -no-listener}, {@code -visitor}/
 *       {@code -no-visitor}; mojo defaults listener=true visitor=false.</li>
 * </ul>
 *
 * <p>Unsupported configurations (config keys outside the replicated set) never
 * reach this class: {@link CodegenFreshness} extraction already returns null
 * for them, so those modules keep the legacy Maven-owned behaviour.</p>
 */
public final class CodegenRegenerator {

    private CodegenRegenerator() {
    }

    public record Result(int exit, String detail, boolean fallback) {
        public boolean ok() {
            return exit == 0;
        }

        /** refusal (unsupported config / unresolved version / missing jar). */
        public static Result refuse(String reason) {
            return new Result(-1, reason, true);
        }

        public static Result fail(int exit, String detail) {
            return new Result(exit, detail, false);
        }
    }

    /**
     * Locates the complete antlr4 tool jar (contains org/antlr/v4/Tool.class).
     * The caller composes the FULL tool classpath via
     * {@link #toolClasspath(Path)} — the Tool also needs the ANTLR3 runtime
     * and ST4 (mojo tool-classpath parity).
     */
    public interface ToolJarResolver {
        Path resolve(String version);
    }

    /**
     * Default resolver: the local repository layout
     * {@code <localRepo>/org/antlr/antlr4/<version>/antlr4-<version>.jar},
     * falling back to the default user repo. The complete {@code antlr4}
     * artifact bundles the Tool; the {@code antlr4-runtime} artifact does not.
     */
    public static final ToolJarResolver LOCAL_REPO_RESOLVER = version -> {
        if (version == null || version.isBlank())
            return null;
        String repo = System.getProperty("nop.ib.localRepo",
                System.getProperty("user.home") + "/.m2/repository");
        Path p = Path.of(repo, "org/antlr/antlr4", version, "antlr4-" + version + ".jar");
        if (Files.isRegularFile(p))
            return p;
        return null;
    };

    /**
     * Regenerates antlr4 products for the module. Version precedence mirrors
     * the mojo: an explicit {@code <version>} on the plugin declaration wins;
     * without it the version is unresolved from pom text alone → the caller
     * falls back to Maven (recorded, never silent).
     */
    public static Result regenerate(IbModule module, IbModel model,
                                    CodegenFreshness.Spec spec,
                                    String pluginVersion,
                                    ToolJarResolver resolver,
                                    long timeoutMillis) throws IOException {
        if (pluginVersion == null || pluginVersion.isBlank())
            return Result.refuse("antlr4 plugin version not resolvable from pom/parents; "
                    + "tool jar unresolvable without Maven — delegating to Maven");
        Path toolJar = resolver.resolve(pluginVersion.trim());
        if (toolJar == null)
            return Result.refuse("antlr4 tool jar not found in local repository for "
                    + "version " + pluginVersion + " — delegating to Maven");

        Path basedir = model.resolve(module.getBasedir()).toPath();
        Path repoRoot = Path.of(model.getRepoRoot()).toAbsolutePath().normalize();
        List<String> javaCmd = new ArrayList<>();
        javaCmd.add(System.getProperty("nop.ib.codegen.java",
                Path.of(System.getProperty("java.home"), "bin", "java").toString()));
        javaCmd.add("-cp");
        javaCmd.add(toolClasspath(toolJar, pluginVersion.trim()));
        javaCmd.add("org.antlr.v4.Tool");

        for (CodegenFreshness.ExecConf exec : spec.executions()) {
            Path outRoot = basedir.resolve(exec.outputDir());
            Files.createDirectories(outRoot);

            // grammar selection: include patterns in DECLARED order (each
            // pattern's matches sorted) — preserves the mojo contract that a
            // lexer include listed first is processed before the parser root
            // (in-memory tokenVocab within one Tool run)
            Path sourceDir = spec.sourceDir();
            List<String> selected = selectGrammars(exec, sourceDir, spec.inputFiles());
            if (selected.isEmpty()) {
                if (!spec.inputFiles().isEmpty())
                    return Result.fail(-1, "antlr4 include patterns " + exec.includes()
                            + " matched none of " + spec.inputFiles().size()
                            + " input files under " + sourceDir);
                continue;
            }

            // group by package dir; one Tool invocation per package with
            // cwd = the package's grammar dir and simple file names — the
            // plain Tool CLI emits FLAT output under -o (the nesting the mojo
            // produces comes from its CustomTool), so the -o target is the
            // output root joined with the package path
            Map<String, List<String>> byPackage = new LinkedHashMap<>();
            for (String rel : selected) {
                String pkg = rel.contains("/")
                        ? rel.substring(0, rel.lastIndexOf('/')).replace('/', '.')
                        : "";
                String simple = rel.substring(rel.lastIndexOf('/') + 1);
                byPackage.computeIfAbsent(pkg, k -> new ArrayList<>()).add(simple);
            }
            for (Map.Entry<String, List<String>> group : byPackage.entrySet()) {
                String pkg = group.getKey();
                Path grammarDir = pkg.isEmpty()
                        ? sourceDir
                        : sourceDir.resolve(pkg.replace('.', '/'));
                Path target = pkg.isEmpty() ? outRoot : outRoot.resolve(pkg.replace('.', '/'));
                Files.createDirectories(target);

                List<String> args = new ArrayList<>(javaCmd);
                args.add("-o");
                args.add(target.toAbsolutePath().toString());
                // -lib: mojo-configured value when present; otherwise the
                // grammar dir itself so the simple-name arguments resolve
                // (and imported fragments/tokenVocabs beside them resolve too)
                args.add("-lib");
                if (exec.libDir() != null && !exec.libDir().isBlank())
                    args.add(basedir.resolve(exec.libDir()).toAbsolutePath().toString());
                else
                    args.add(grammarDir.toAbsolutePath().toString());
                args.add("-encoding");
                args.add("UTF-8");
                args.add(exec.listener() ? "-listener" : "-no-listener");
                args.add(exec.visitor() ? "-visitor" : "-no-visitor");
                if (!pkg.isEmpty()) {
                    args.add("-package");
                    args.add(pkg);
                }
                args.addAll(group.getValue());

                Process proc = new ProcessBuilder(args)
                        .directory(grammarDir.toFile())
                        .redirectErrorStream(true)
                        .start();
                StringBuilder out = new StringBuilder();
                io.nop.ib.runtime.ProcessTracker.register(repoRoot, proc);
                try {
                    Thread pump = new Thread(() -> {
                        byte[] buf = new byte[4096];
                        try (var is = proc.getInputStream()) {
                            int n;
                            while ((n = is.read(buf)) != -1) {
                                if (out.length() < 16_000)
                                    out.append(new String(buf, 0, n,
                                            java.nio.charset.StandardCharsets.UTF_8));
                            }
                        } catch (IOException ignored) {
                            // stream torn down with the process (timeout/cancel destroy)
                        }
                    }, "nop-ib-codegen-pump");
                    pump.setDaemon(true);
                    pump.start();
                    boolean done;
                    try {
                        done = proc.waitFor(timeoutMillis, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        io.nop.ib.runtime.ProcessTracker.killProcessTree(proc);
                        return Result.fail(-1, "antlr-tool regeneration interrupted");
                    }
                    if (!done) {
                        io.nop.ib.runtime.ProcessTracker.killProcessTree(proc);
                        joinPump(pump);
                        return Result.fail(-1, "antlr Tool timed out after " + timeoutMillis + "ms");
                    }
                    joinPump(pump);
                    if (proc.exitValue() != 0) {
                        String detail = out.toString();
                        detail = "[cmd=" + args + "]\n" + detail;
                        if (detail.length() > 4000)
                            detail = detail.substring(detail.length() - 4000);
                        return Result.fail(proc.exitValue(), detail);
                    }
                } finally {
                    io.nop.ib.runtime.ProcessTracker.unregister(repoRoot, proc);
                }
            }
        }
        return new Result(0, "ok", false);
    }

    private static void joinPump(Thread pump) {
        try {
            pump.join(5_000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** include patterns in declared order; a file is selected by the first
     * matching include (deduped), excludes filtered last. */
    static List<String> selectGrammars(CodegenFreshness.ExecConf exec, Path sourceDir,
                                       List<Path> inputFiles) {
        List<String> selected = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<java.util.regex.Pattern> includes = new ArrayList<>();
        for (String pattern : exec.includes())
            includes.add(io.nop.ib.tasks.GlobMatcher.compile(pattern));
        for (java.util.regex.Pattern include : includes) {
            for (Path input : inputFiles) {
                String relToSource = sourceDir.relativize(input).toString().replace('\\', '/');
                if (seen.contains(relToSource) || !io.nop.ib.tasks.GlobMatcher.matches(include, relToSource))
                    continue;
                if (excluded(exec.excludes(), relToSource))
                    continue;
                seen.add(relToSource);
                selected.add(relToSource);
            }
        }
        return selected;
    }

    /**
     * Tool classpath = the complete antlr4 jar + ANTLR3 runtime + ST4 (the
     * org.antlr.v4.Tool needs org/antlr/runtime — ANTLR3 — for tree walkers
     * and ST for codegen templates; the maven plugin resolves the same trio
     * through its own dependencies). Highest installed version per family.
     */
    static String toolClasspath(Path toolJar, String toolVersion) throws IOException {
        StringBuilder cp = new StringBuilder(toolJar.toAbsolutePath().toString());
        String repo = System.getProperty("nop.ib.localRepo",
                System.getProperty("user.home") + "/.m2/repository");
        for (String family : new String[]{"antlr4-runtime", "antlr-runtime", "ST4", "stringtemplate"}) {
            Path dir = Path.of(repo, "org/antlr", family);
            if (!Files.isDirectory(dir))
                continue;
            Path best = null;
            // a runtime matching the tool version wins (4.13.2 Tool on a 4.9.3
            // runtime breaks on ATN format); highest installed version otherwise
            try (Stream<Path> versions = Files.list(dir)) {
                List<Path> versionDirs = versions.filter(Files::isDirectory).sorted().toList();
                for (Path v : versionDirs) {
                    String vn = v.getFileName().toString();
                    Path jar = v.resolve(family + "-" + vn + ".jar");
                    if (Files.isRegularFile(jar))
                        best = jar; // sorted dir listing: last = highest version
                }
                Path versionDir = Path.of(repo, "org/antlr", family, toolVersion).normalize();
                Path pinned = versionDir.resolve(family + "-" + toolVersion + ".jar");
                if (Files.isRegularFile(pinned))
                    best = pinned;
            }
            if (best != null)
                cp.append(java.io.File.pathSeparator)
                        .append(best.toAbsolutePath().toString());
        }
        return cp.toString();
    }

    /** glob parity for the mojo's SimpleScanManager-style ** /* patterns. */
    static boolean matches(String pattern, String rel) {
        return io.nop.ib.tasks.GlobMatcher.matches(io.nop.ib.tasks.GlobMatcher.compile(pattern), rel);
    }

    private static boolean excluded(List<String> excludes, String rel) {
        for (String pattern : excludes)
            if (matches(pattern, rel))
                return true;
        return false;
    }

    /** module-scoped list of generated .java (repo for cache-free re-scan). */
    public static List<Path> generatedJavaFiles(IbModule module, IbModel model)
            throws IOException {
        Path gen = model.resolve(module.getBasedir()).toPath().resolve("target/generated-sources");
        if (!Files.isDirectory(gen))
            return List.of();
        List<Path> out = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(gen)) {
            stream.filter(p -> p.toString().endsWith(".java")).forEach(out::add);
        }
        return out;
    }
}
