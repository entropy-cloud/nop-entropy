package io.nop.code.cli;

import io.nop.api.core.ioc.BeanContainer;
import io.nop.code.service.api.ICodeIndexService;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

import java.util.Locale;
import java.util.concurrent.Callable;

/**
 * Shared adapter contract of the {@code symbol} query subcommands (design §3.3/§3.4/§3.5): the
 * indexId format/existence checks, payload stdout discipline and exit-code mapping live here; each
 * subclass only maps its options onto one {@link ICodeIndexService} query method.
 */
public abstract class AbstractSymbolCommand implements Callable<Integer> {
    @Spec
    CommandSpec spec;

    @Option(names = "--index-id", required = true, paramLabel = "<id>",
            description = "Index id to query.")
    String indexId;

    private ICodeIndexService codeIndexService;

    /**
     * Production resolution is from the container; unit tests inject a fake through
     * {@link #setCodeIndexService(ICodeIndexService)}.
     */
    ICodeIndexService codeIndexService() {
        if (codeIndexService == null) {
            codeIndexService = BeanContainer.instance().getBeanByType(ICodeIndexService.class);
            if (codeIndexService == null) {
                throw new IllegalStateException("ICodeIndexService bean is not available");
            }
        }
        return codeIndexService;
    }

    void setCodeIndexService(ICodeIndexService codeIndexService) {
        this.codeIndexService = codeIndexService;
    }

    @Override
    public final Integer call() {
        String id = CliCommandSupport.requireValidIndexId(spec, indexId);
        CliCommandSupport.requireIndexExists(codeIndexService(), id);
        CliCommandSupport.writePayload(spec, query(codeIndexService(), id));
        return NopCodeCliMain.EXIT_SUCCESS;
    }

    /** Runs exactly one service query; the returned value is the payload document (may be null). */
    abstract Object query(ICodeIndexService service, String indexId);

    /** Case-insensitive enum-like option: trimmed and lower-cased before validation. */
    String normalizeDirection(String option, String raw, String... allowed) {
        String value = raw == null ? null : raw.trim().toLowerCase(Locale.ROOT);
        for (String candidate : allowed) {
            if (candidate.equals(value)) {
                return value;
            }
        }
        throw CliCommandSupport.usage(spec,
                "Invalid " + option + " value: '" + raw + "' (expected " + String.join("|", allowed) + ")");
    }

    int requirePositive(String option, int value) {
        if (value <= 0) {
            throw CliCommandSupport.usage(spec, option + " must be > 0");
        }
        return value;
    }
}
