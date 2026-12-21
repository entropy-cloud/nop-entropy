package io.nop.refactor.core.cli;

import io.nop.lint.core.cli.RuleSetLoader;
import io.nop.lint.core.cli.TargetScanner;
import io.nop.lint.core.engine.LanguageRegistry;
import io.nop.lint.core.engine.LintEngine;
import io.nop.lint.core.engine.LintProfile;
import io.nop.lint.core.suppress.ExemptionFilter;
import io.nop.refactor.core.NonApply;
import io.nop.refactor.core.NopRefactorException;
import io.nop.refactor.core.RefactorResult;
import io.nop.refactor.core.operation.PreparedTarget;
import io.nop.refactor.core.operation.RenameOperation;
import io.nop.refactor.core.operation.RefactorOperationRunner;
import io.nop.refactor.core.operation.RenameRequest;
import io.nop.refactor.core.operation.RenameScope;
import io.nop.refactor.core.operation.RewriteOperation;
import io.nop.refactor.core.operation.RewriteRequest;
import io.nop.refactor.core.symbol.SymbolResolverAdapter;
import io.nop.refactor.core.symbol.SymbolResolverAdapter.SourceFile;
import io.nop.refactor.core.symbol.SymbolResolverAdapter.SymbolTarget;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/**
 * The refactor CLI (nop-refactor WI7): the batch-processing form of the same
 * engine the GraphQL face (WI6) serves — preview computes the edit plan and
 * renders the unified diff without writing, apply re-computes the same plan
 * (stateless re-execution, baseline §三) and lands it. The CLI adds
 * only argument parsing, target orchestration, rendering, and the exit-code
 * mapping — no engine logic, no second payload, no second assembly: since
 * WI9 the execution chain itself is the operation framework's (RewriteOperation
 * through {@link RefactorOperationRunner}), the same path the GraphQL face
 * and the rename operations run on.
 *
 * <p>Exit codes (plan 07's pinned three-state boundary): {@link #EXIT_OK} =
 * the run completed with an empty nonApplied list; {@link #EXIT_NONAPPLIED} =
 * the run completed with nonApplied entries (conflict / out-of-scope /
 * unresolved-target slot / guard rollback); {@link #EXIT_INTERNAL} = the run
 * aborted (argument parsing, ruleset load or load-gate failure, unreadable
 * target, IO failure, or a degraded transform generation — a lost edit on
 * the rewrite face is an abort, never a silent skip). Fail-closed throughout:
 * nothing is guessed, nothing is swallowed.</p>
 */
public final class NopRefactorCli {

    public static final int EXIT_OK = 0;
    public static final int EXIT_NONAPPLIED = 1;
    public static final int EXIT_INTERNAL = 2;

    /** Single-file source cap (read gate), mirroring the Lint CLI's default. */
    public static final int DEFAULT_MAX_SOURCE_BYTES = 1024 * 1024;

    /** Target-count cap: bulk rewrite's added risk dimension (plan 07 pins 512). */
    public static final int DEFAULT_MAX_TARGET_FILES = 512;

    private NopRefactorCli() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    /**
     * The production in-process entry: default language registry, STANDARD
     * profile (the transform channel is open only outside FAST — FAST closes
     * the generation surface entirely, so it can never serve a rewrite CLI).
     */
    public static int run(String[] args, PrintStream out, PrintStream err) {
        LanguageRegistry registry = LanguageRegistry.discoverDefaults();
        return runFull(args, registry, LintProfile.STANDARD, out, err);
    }

    /**
     * The test/injection entry (the NopLintCli runFull precedent): registry
     * and profile ride the arguments so e2e harnesses can wire fixture
     * bindings and profiles without touching the production path. The load
     * gate always judges against STANDARD regardless of the injected profile.
     */
    public static int runFull(String[] args, LanguageRegistry registry, LintProfile profile,
                              PrintStream out, PrintStream err) {
        Objects.requireNonNull(registry, "registry must not be null");
        Objects.requireNonNull(profile, "profile must not be null");
        try {
            if (args != null && args.length > 0 && "rename".equals(args[0])) {
                // the rename branch dispatches before any ruleset load: the
                // rename face has no ruleset (plan 12 isomorphism, WI-R1
                // adjudication 3) — its grammar is RenameCliOptions'
                RenameCliOptions options = RenameCliOptions.parse(args);
                RefactorResult result = executeRename(options, registry, profile);
                render(options.json(), options.mode(), result, out);
                return exitFor(0, result);
            } else {
                RefactorOptions options = RefactorOptions.parse(args);
                RefactorResult result = execute(options, registry, profile);
                render(options.json(), options.mode(), result, out);
                return exitFor(0, result);
            }
        } catch (Exception e) {
            // String.valueOf keeps the exception class name on the error line
            // (structured enough for tooling); the full trace follows — an
            // aborted run is never a bare message
            err.println("nop-refactor: error: " + String.valueOf(e));
            e.printStackTrace(err);
            return EXIT_INTERNAL;
        }
    }

    private static void render(boolean json, RefactorOptions.Mode mode, RefactorResult result,
                               PrintStream out) throws Exception {
        if (json) {
            RefactorRenderers.renderJson(result, out);
        } else {
            RefactorRenderers.renderConsole(mode, result, out);
        }
    }

    /**
     * The single execution chain both modes share: load ruleset, scan
     * targets, read them behind the source cap, then hand the prepared
     * target set to the WI9 operation framework — the same
     * plan/apply/verify path every refactor consumer runs on.
     */
    static RefactorResult execute(RefactorOptions options, LanguageRegistry registry,
                                  LintProfile profile) throws Exception {
        RuleSetLoader.LoadedRuleSet loaded = new RuleSetLoader().loadRuleSet(options.rulesetPrefix());
        ExemptionFilter exemptions = ExemptionFilter.of(loaded.exemptions());

        boolean dryRun = options.mode() == RefactorOptions.Mode.PREVIEW;
        List<NonApply> nonApplies = new ArrayList<>();

        TargetScanner.ScanResult scan = scanTargets(options.targets(), registry, nonApplies);
        if (scan.lintable().size() > DEFAULT_MAX_TARGET_FILES) {
            throw new NopRefactorException("target set has " + scan.lintable().size()
                    + " files, over the nop.refactor.graphql.max-target-files-equivalent cap "
                    + DEFAULT_MAX_TARGET_FILES + " (rejected before any read; fail-closed)");
        }

        LintEngine engine = new LintEngine(registry, profile);
        List<PreparedTarget> prepared = new ArrayList<>(scan.lintable().size());
        for (TargetScanner.LintableFile lintable : scan.lintable()) {
            byte[] original = readBehindCaps(lintable.path());
            prepared.add(new PreparedTarget(lintable.path(), lintable.languageId(), original));
        }

        RewriteRequest request = new RewriteRequest(loaded, exemptions, engine, registry,
                prepared, nonApplies, options.rulesetPrefix());
        return RefactorOperationRunner.INSTANCE.run(RewriteOperation.INSTANCE, request, dryRun);
    }

    /**
     * Target collection shared by both subcommands (the WI-R1 pure-equivalence
     * extraction): scan through {@link TargetScanner} and surface the
     * unsupported-extension skip counts as one structured out-of-scope entry —
     * never a silent drop (plan 06 adjudication 6).
     */
    private static TargetScanner.ScanResult scanTargets(List<String> targets,
                                                        LanguageRegistry registry,
                                                        List<NonApply> nonApplies) {
        TargetScanner.ScanResult scan = TargetScanner.scan(targets, registry);
        if (scan.skipped().total() > 0) {
            nonApplies.add(new NonApply(NonApply.Reason.OUT_OF_SCOPE, "(skipped targets)",
                    "unsupported extensions: " + scan.skipped().describe()));
        }
        return scan;
    }

    /**
     * The per-file read shared by both subcommands (the same extraction):
     * an unreadable target or an over-cap source aborts the run
     * fail-closed — never a silent skip.
     */
    private static byte[] readBehindCaps(Path path) {
        byte[] original;
        try {
            original = Files.readAllBytes(path);
        } catch (Exception e) {
            throw new NopRefactorException("target '" + path
                    + "' is not readable (fail-closed, the run aborts rather than "
                    + "silently skipping a target): " + e.getMessage(), e);
        }
        if (original.length > DEFAULT_MAX_SOURCE_BYTES) {
            throw new NopRefactorException("target '" + path + "' is " + original.length
                    + " bytes, over the " + DEFAULT_MAX_SOURCE_BYTES
                    + "-byte source cap (rejected before rendering; fail-closed)");
        }
        return original;
    }

    /**
     * The rename subcommand's execution chain (WI-R1, adjudication 5, evolved
     * language-driven by plan 2658/WI-R2 adjudications 1/3): the face-level
     * preparation sequence mirrors the GraphQL
     * {@code NopRefactorBizModel.rename()} — resolver resolution (the
     * id-filtered exactly-one rule over the SPI {@code --language} id,
     * default {@code java}), the mapped-lint-language search domain behind
     * the same caps, the
     * real-path dedup, the normalized locator, then the WI9 framework's
     * single path through {@link RenameOperation} — the same chain the
     * rename GraphQL actions run on, zero second engine logic.
     */
    static RefactorResult executeRename(RenameCliOptions options, LanguageRegistry registry,
                                        LintProfile profile) throws Exception {
        String spiLanguageId = options.language();
        String lintLanguageId = RenameCliSupport.lintLanguageIdFor(spiLanguageId);
        if (lintLanguageId == null) {
            throw new NopRefactorException("unknown --language '" + spiLanguageId
                    + "' — the known ids are java, orm (fail-closed, never a guessed "
                    + "language)\n" + RenameCliOptions.usage());
        }
        SymbolResolverAdapter resolver = RenameCliSupport.resolveResolver(spiLanguageId);

        List<NonApply> nonApplies = new ArrayList<>();
        TargetScanner.ScanResult scan = scanTargets(options.targets(), registry, nonApplies);
        // the rename face's language filter rides the mapped lint id (plan
        // 2658 adjudication 3): TargetScanner has no per-language filter, so
        // the CLI narrows the lintable set here — a file outside the mapped
        // lint language is definitionally outside the rename's symbol domain
        List<TargetScanner.LintableFile> moduleSet = new ArrayList<>();
        for (TargetScanner.LintableFile lintable : scan.lintable()) {
            if (lintLanguageId.equals(lintable.languageId())) {
                moduleSet.add(lintable);
            }
        }
        if (moduleSet.size() > DEFAULT_MAX_TARGET_FILES) {
            throw new NopRefactorException("the rename search domain has " + moduleSet.size()
                    + " files, over the target-count cap " + DEFAULT_MAX_TARGET_FILES
                    + " (rejected before any read; fail-closed)");
        }

        // duplicate or overlapping path entries deduplicate by real path —
        // a double-indexed file would drift the symbol index (plan 12
        // adjudication 5)
        LinkedHashMap<String, Path> byRealPath = new LinkedHashMap<>();
        for (TargetScanner.LintableFile lintable : moduleSet) {
            Path real;
            try {
                real = lintable.path().toRealPath();
            } catch (Exception e) {
                throw new NopRefactorException("rename target '" + lintable.path()
                        + "' cannot be resolved to a real path (fail-closed): "
                        + e.getMessage(), e);
            }
            byRealPath.putIfAbsent(real.toString(), real);
        }

        SymbolTarget target = resolveLocator(options, byRealPath);

        List<SourceFile> files = new ArrayList<>(byRealPath.size());
        for (Path real : byRealPath.values()) {
            byte[] original = readBehindCaps(real);
            files.add(new SourceFile(real.toString(),
                    new String(original, StandardCharsets.UTF_8)));
        }

        LintEngine engine = new LintEngine(registry, profile);
        RenameRequest request = new RenameRequest(target, options.newName(),
                RenameScope.MODULE, files, resolver, registry.resolve(lintLanguageId),
                engine);
        return RefactorOperationRunner.INSTANCE.run(RenameOperation.INSTANCE, request,
                options.mode() == RefactorOptions.Mode.PREVIEW);
    }

    /**
     * The exactly-one locator (plan 12 adjudication 2 isomorphism): the FQN
     * form resolves through the index; the offset locator's file rides the
     * same real-path normalization as the collected module set, and a
     * normalized path outside that set is a structured abort — never a
     * guessed match.
     */
    private static SymbolTarget resolveLocator(RenameCliOptions options,
                                               LinkedHashMap<String, Path> byRealPath) {
        if (options.fqn() != null && !options.fqn().isBlank()) {
            return SymbolTarget.ofFqn(options.fqn());
        }
        Path normalized = Path.of(options.file()).toAbsolutePath().normalize();
        if (!Files.exists(normalized)) {
            throw new NopRefactorException("rename target does not exist: "
                    + options.file() + " (fail-closed)");
        }
        Path real;
        try {
            real = normalized.toRealPath();
        } catch (Exception e) {
            throw new NopRefactorException("rename target '" + options.file()
                    + "' cannot be resolved to a real path (fail-closed): " + e.getMessage(),
                    e);
        }
        if (!byRealPath.containsKey(real.toString())) {
            throw new NopRefactorException("the rename target '" + options.file()
                    + "' (normalized '" + real + "') is not part of the module file set "
                    + "(the CLI targets are the rename's search domain; fail-closed)");
        }
        return SymbolTarget.ofOffset(real.toString(), options.offset());
    }

    /**
     * The exit-code mapping (plan 07's three-state boundary): a degraded
     * transform generation is an abort (2), an empty nonApplied list is a
     * full success (0), and any nonApplied entry is a structured partial (1).
     * Package-private so the mapping grid is component-testable with a
     * constructed sample (public incTransformDegraded builder) — the
     * production path reaches state 2 through execute's fail-closed throw.
     */
    static int exitFor(int transformDegraded, RefactorResult result) {
        if (transformDegraded > 0) {
            return EXIT_INTERNAL;
        }
        return result.nonApplied().isEmpty() ? EXIT_OK : EXIT_NONAPPLIED;
    }
}
