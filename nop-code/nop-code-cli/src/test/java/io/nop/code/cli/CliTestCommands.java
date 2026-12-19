package io.nop.code.cli;

import io.nop.api.core.exceptions.ErrorCode;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.code.service.api.ICodeIndexService;
import io.nop.code.service.graph.ICodeIndexExporter;
import io.nop.dao.api.IDaoProvider;
import io.nop.http.api.client.IHttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;

import java.util.concurrent.Callable;

/**
 * Test-only commands. They are registered by the tests on their own {@link CommandLine}; the
 * production {@link NopCodeRootCommand} must never know them.
 */
final class CliTestCommands {
    static final ErrorCode ERR_TEST_FAILURE =
            ErrorCode.define("nop.err.code.cli.test-failure", "Test fixture failure");

    private CliTestCommands() {
    }

    static CommandLine commandLine() {
        CommandLine cmd = new CommandLine(new NopCodeRootCommand());
        cmd.addSubcommand("ok", new OkCommand());
        cmd.addSubcommand("fail", new FailCommand());
        cmd.addSubcommand("count", new CountCommand());
        cmd.addSubcommand("smoke", new SmokeCommand());
        cmd.addSubcommand("warn", new WarnCommand());
        cmd.addSubcommand("containerfail", new ContainerFailCommand());
        return cmd;
    }

    @CommandLine.Command(name = "ok", description = "Test fixture: succeeds and prints one JSON document.")
    static class OkCommand implements Callable<Integer> {
        @Override
        public Integer call() {
            System.out.println("{\"command\":\"ok\"}");
            return 0;
        }
    }

    @CommandLine.Command(name = "fail", description = "Test fixture: throws a NopException.")
    static class FailCommand implements Callable<Integer> {
        @Override
        public Integer call() {
            throw new NopException(ERR_TEST_FAILURE);
        }
    }

    @CommandLine.Command(name = "count", description = "Test fixture: typed option for parameter errors.")
    static class CountCommand implements Callable<Integer> {
        @CommandLine.Option(names = "--count", required = true)
        int count;

        @Override
        public Integer call() {
            System.out.println("{\"command\":\"count\",\"count\":" + count + "}");
            return 0;
        }
    }

    @CommandLine.Command(name = "smoke", description = "Test fixture: resolves capability beans.")
    static class SmokeCommand implements Callable<Integer> {
        @Override
        public Integer call() {
            ICodeIndexService codeIndexService = BeanContainer.instance().getBeanByType(ICodeIndexService.class);
            ICodeIndexExporter exporter = BeanContainer.instance().getBeanByType(ICodeIndexExporter.class);
            IHttpClient httpClient = BeanContainer.instance().getBeanByType(IHttpClient.class);
            IDaoProvider daoProvider = BeanContainer.instance().getBeanByType(IDaoProvider.class);
            if (codeIndexService == null || exporter == null || httpClient == null || daoProvider == null) {
                throw new IllegalStateException("missing capability bean");
            }
            System.out.println("{\"command\":\"smoke\",\"codeIndexService\":\"present\","
                    + "\"exporter\":\"present\",\"httpClient\":\"present\",\"dao\":\"present\"}");
            return 0;
        }
    }

    @CommandLine.Command(name = "warn", description = "Test fixture: emits one WARN log.")
    static class WarnCommand implements Callable<Integer> {
        private static final Logger LOG = LoggerFactory.getLogger(WarnCommand.class);

        @Override
        public Integer call() {
            LOG.warn("nop-code-cli test warning");
            System.out.println("{\"command\":\"warn\"}");
            return 0;
        }
    }

    @CommandLine.Command(name = "containerfail", description = "Test fixture: fails after container start.")
    static class ContainerFailCommand implements Callable<Integer> {
        @Override
        public Integer call() {
            throw new NopException(ERR_TEST_FAILURE);
        }
    }
}
