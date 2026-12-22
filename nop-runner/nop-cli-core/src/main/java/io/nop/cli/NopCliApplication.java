/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.convert.ConvertHelper;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.boot.NopApplication;
import io.nop.cli.commands.DbMigrationOptions;
import io.nop.cli.commands.MainCommand;
import io.nop.cli.commands.NopDbMigrationCommandFactory;
import io.nop.cli.exception.NopExitCodeExceptionMapper;
import io.nop.core.initialize.CoreInitialization;
import io.nop.db.migration.core.MigrationEntryConfig;
import io.nop.db.migration.core.MigrationLockConfig;
import io.nop.quarkus.core.QuarkusIntegration;
import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.QuarkusApplication;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.annotations.QuarkusMain;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;

import java.util.function.Consumer;
import java.util.function.Function;

@QuarkusMain
public class NopCliApplication implements QuarkusApplication {

    private static final Logger LOG = LoggerFactory.getLogger(NopCliApplication.class);

    private CommandLine.IFactory factory;

    @Inject
    public void setFactory(CommandLine.IFactory factory) {
        this.factory = factory;
    }

    @Override
    public int run(String... args) {
        if (args.length == 0) {
            new CommandLine(new MainCommand()).usage(System.out);
            return 0;
        }

        if (factory == null) {
            CommandLine cmd = new CommandLine(new MainCommand());
            cmd.setExitCodeExceptionMapper(new NopExitCodeExceptionMapper());

            int ret = new NopApplication().run(args, () -> cmd.execute(args));
            CoreInitialization.destroy();
            return ret;
        }

        QuarkusIntegration.start();
        // The command line is built inside the Nop application run: the db-migration
        // command factory assembles its commands from the Nop IoC container, which only
        // exists after CoreInitialization. Every other command keeps using the Quarkus
        // factory unchanged.
        int ret = new NopApplication().run(args, () -> {
            CommandLine cmd = new CommandLine(new MainCommand(),
                    new NopDbMigrationCommandFactory(factory, BeanContainer.instance()));
            cmd.setExitCodeExceptionMapper(new NopExitCodeExceptionMapper());
            return cmd.execute(args);
        });
        CoreInitialization.destroy();
        return ret;
    }

    public void stop(@Observes ShutdownEvent event) {
        CoreInitialization.destroy();
    }

    @FunctionalInterface
    interface ConfigAssignment {
        void assign(String name, Object value);
    }

    /**
     * Applies the CLI-only configuration of the db-migration command before the Quarkus
     * container starts (D14):
     *
     * <ol>
     *   <li>{@code nop.db.migration.startup.enabled} is forced to {@code false}: a CLI
     *   process never runs the startup migration bean. A value the user explicitly set to
     *   true is reported with a WARN before it is overridden.</li>
     *   <li>{@code --lock-provider} is written to the global configuration, so it is
     *   visible before the migration engine is first resolved. The option is never passed
     *   through the migration context, and a carrier that is already frozen rejects a
     *   different request with a typed failure instead of ignoring it.</li>
     * </ol>
     */
    static void preprocessArgs(String[] args) {
        preprocessArgs(args,
                key -> AppConfig.getConfigProvider().getConfigValue(key, null),
                AppConfig.getConfigProvider()::assignConfigValue,
                message -> LOG.warn(message));
    }

    static void preprocessArgs(String[] args, Function<String, Object> configReader,
                               ConfigAssignment configAssignment, Consumer<String> warn) {
        Object startupEnabled = configReader.apply(MigrationEntryConfig.CONFIG_STARTUP_ENABLED);
        if (isExactTrue(startupEnabled)) {
            warn.accept("nop-cli forces " + MigrationEntryConfig.CONFIG_STARTUP_ENABLED + "=false: a CLI "
                    + "process never runs the startup migration bean; use the db-migration command instead");
        }
        configAssignment.assign(MigrationEntryConfig.CONFIG_STARTUP_ENABLED, false);

        String lockProvider = findOptionValue(args, DbMigrationOptions.OPTION_LOCK_PROVIDER);
        if (lockProvider != null) {
            configAssignment.assign(MigrationLockConfig.CONFIG_LOCK_PROVIDER, lockProvider);
        }
    }

    /**
     * The value of a long option in either {@code --name value} or {@code --name=value}
     * form; the last occurrence wins, like picocli's single-valued option.
     */
    static String findOptionValue(String[] args, String optionName) {
        if (args == null) {
            return null;
        }
        String value = null;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (optionName.equals(arg)) {
                if (i + 1 < args.length) {
                    value = args[++i];
                }
            } else if (arg != null && arg.startsWith(optionName + "=")) {
                value = arg.substring(optionName.length() + 1);
            }
        }
        return value;
    }

    /**
     * Exact {@code if-property} semantics: only the final value {@code "true"} counts.
     */
    static boolean isExactTrue(Object value) {
        return "true".equals(ConvertHelper.toString(value));
    }

    public static void main(String[] args) {
        //System.out.println(System.getProperty("file.encoding"));
        preprocessArgs(args);
        Quarkus.run(NopCliApplication.class, args);
        // System.exit(0);
    }
}
