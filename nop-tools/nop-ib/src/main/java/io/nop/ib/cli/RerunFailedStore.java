package io.nop.ib.cli;

import io.nop.ib.engine.IbEngine;
import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;
import io.nop.ib.model.IbModule;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Synchronized, atomic persistence for {@code .nop-ib/last-failed.json}
 * supporting {@code --rerun-failed} (DF-10 / ARCH-11 / CONC-07).
 */
final class RerunFailedStore {

    private static final Pattern FAILED_CLASS_LINE = Pattern.compile("\\{class=([^,}]+)");
    private static final Object WRITE_LOCK = new Object();

    private RerunFailedStore() {
    }

    static void recordLastFailed(IbEngine engine, String moduleId, TestCommand.TestRun run) {
        recordLastFailed(engine, moduleId, run, null);
    }

    static void recordLastFailed(IbEngine engine, String moduleId, TestCommand.TestRun run, PrintWriter err) {
        if (engine == null || moduleId == null || run == null || "skipped".equals(run.kind))
            return;
        Path stateFile = engine.getRepoRoot().resolve(".nop-ib").resolve("last-failed.json");
        synchronized (WRITE_LOCK) {
            if (run.exitCode == Commands.EXIT_OK) {
                try {
                    Map<String, Object> all = readMap(stateFile);
                    if (all.remove(moduleId) != null)
                        writeMapAtomic(stateFile, all);
                } catch (Exception ignored) {
                    // best-effort bookkeeping; never affects run verdict
                }
                return;
            }
            if (run.exitCode == Commands.EXIT_LOCK_TIMEOUT || run.summary.isEmpty())
                return;
            try {
                List<String> failedClasses;
                if ("junit-fork".equals(run.kind)) {
                    Set<String> set = new LinkedHashSet<>();
                    for (String line : run.output.split("\n")) {
                        Matcher fm = FAILED_CLASS_LINE.matcher(line);
                        if (fm.find())
                            set.add(fm.group(1));
                    }
                    failedClasses = new ArrayList<>(set);
                } else {
                    IbModule module = engine.model().module(moduleId);
                    Path reports = engine.getRepoRoot().resolve(module != null && module.getTestOutputDir() != null
                            ? module.getTestOutputDir().replace("test-classes", "surefire-reports")
                            : (module != null && module.getBasedir() != null && !module.getBasedir().isEmpty()
                                    ? module.getBasedir() + "/target/surefire-reports"
                                    : "target/surefire-reports"));
                    failedClasses = SurefireReportParser.failedClassesFromReports(reports, err);
                }
                if (failedClasses.isEmpty())
                    return;
                Map<String, Object> all = readMap(stateFile);
                all.put(moduleId, failedClasses);
                writeMapAtomic(stateFile, all);
            } catch (Exception ignored) {
                // best-effort bookkeeping; never affects run verdict
            }
        }
    }

    static Map<String, List<String>> readLastFailed(IbEngine engine) {
        Path stateFile = engine.getRepoRoot().resolve(".nop-ib").resolve("last-failed.json");
        synchronized (WRITE_LOCK) {
            if (!Files.isRegularFile(stateFile))
                return Map.of();
            try {
                Map<String, Object> all = readMap(stateFile);
                Map<String, List<String>> out = new LinkedHashMap<>();
                for (Map.Entry<String, Object> e : all.entrySet()) {
                    if (e.getValue() instanceof Iterable<?> iter) {
                        List<String> classes = new ArrayList<>();
                        for (Object o : iter)
                            classes.add(String.valueOf(o));
                        if (!classes.isEmpty())
                            out.put(e.getKey(), classes);
                    }
                }
                return out;
            } catch (Exception e) {
                return Map.of();
            }
        }
    }

    private static Map<String, Object> readMap(Path stateFile) throws IOException {
        if (!Files.isRegularFile(stateFile))
            return new LinkedHashMap<>();
        Object parsed = JsonIn.silentParse(Files.readString(stateFile, StandardCharsets.UTF_8));
        return JsonIn.asMapOrEmpty(parsed);
    }

    private static void writeMapAtomic(Path stateFile, Map<String, Object> all) throws IOException {
        Files.createDirectories(stateFile.getParent());
        Path tmp = stateFile.resolveSibling(stateFile.getFileName() + ".tmp");
        Files.writeString(tmp, JsonOut.write(all), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        try {
            Files.move(tmp, stateFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException atomicUnsupported) {
            Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
