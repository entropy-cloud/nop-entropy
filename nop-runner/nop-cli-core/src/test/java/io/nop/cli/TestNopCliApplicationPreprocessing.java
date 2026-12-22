/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli;

import io.nop.cli.commands.DbMigrationOptions;
import io.nop.cli.commands.MainCommand;
import io.nop.db.migration.core.MigrationEntryConfig;
import io.nop.db.migration.core.MigrationLockConfig;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D14 preprocessing of {@code NopCliApplication}: the startup migration switch is forced
 * off before the Quarkus container starts (with a WARN when the user explicitly enabled
 * it) and {@code --lock-provider} is written to the global configuration before the
 * migration engine is first resolved.
 */
class TestNopCliApplicationPreprocessing {

    private final Map<String, Object> config = new HashMap<>();
    private final List<String> assignments = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();

    private void preprocess(String... args) {
        NopCliApplication.preprocessArgs(args, config::get,
                (key, value) -> {
                    assignments.add(key + "=" + value);
                    config.put(key, value);
                },
                warnings::add);
    }

    @Test
    void testStartupSwitchIsForcedOffAndExplicitTrueWarns() {
        config.put(MigrationEntryConfig.CONFIG_STARTUP_ENABLED, "true");

        preprocess("db-migration", "migrate");

        assertEquals(Boolean.FALSE, config.get(MigrationEntryConfig.CONFIG_STARTUP_ENABLED));
        assertEquals(List.of(MigrationEntryConfig.CONFIG_STARTUP_ENABLED + "=false"), assignments);
        assertEquals(1, warnings.size(), "an explicit true is reported before being overridden");
        assertTrue(warnings.get(0).contains(MigrationEntryConfig.CONFIG_STARTUP_ENABLED), warnings.get(0));
    }

    @Test
    void testNoWarningWhenStartupWasNotExplicitlyEnabled() {
        preprocess("db-migration", "migrate");

        assertTrue(warnings.isEmpty());
        assertEquals(Boolean.FALSE, config.get(MigrationEntryConfig.CONFIG_STARTUP_ENABLED));
    }

    @Test
    void testLockProviderIsWrittenBeforeTheEngineCouldResolve() {
        preprocess("db-migration", "migrate", "--lock-provider", "guard-table");

        assertEquals(List.of(
                MigrationEntryConfig.CONFIG_STARTUP_ENABLED + "=false",
                MigrationLockConfig.CONFIG_LOCK_PROVIDER + "=guard-table"), assignments,
                "the switch override comes first, then the lock carrier");
        assertEquals("guard-table", config.get(MigrationLockConfig.CONFIG_LOCK_PROVIDER));
    }

    @Test
    void testLockProviderEqualsFormAndLastOccurrenceWins() {
        preprocess("db-migration", "migrate", "--lock-provider=resource-lock",
                "--lock-provider", "guard-table");

        assertEquals("guard-table", config.get(MigrationLockConfig.CONFIG_LOCK_PROVIDER));
    }

    @Test
    void testNoLockProviderOptionWritesNoLockConfiguration() {
        preprocess("db-migration", "migrate");

        assertFalse(config.containsKey(MigrationLockConfig.CONFIG_LOCK_PROVIDER));
    }

    @Test
    void testPreprocessingRunsBeforeQuarkusStarts() throws Exception {
        String source = Files.readString(
                Path.of("src/main/java/io/nop/cli/NopCliApplication.java"), StandardCharsets.UTF_8);

        int preprocess = source.indexOf("preprocessArgs(args)");
        int quarkusRun = source.indexOf("Quarkus.run(");
        assertTrue(preprocess >= 0, "main must preprocess the arguments");
        assertTrue(quarkusRun >= 0, "main must start Quarkus");
        assertTrue(preprocess < quarkusRun,
                "the startup switch override and --lock-provider must be visible before the container starts");
    }

    @Test
    void testDefaultCliConfigurationKeepsStartupMigrationOff() throws Exception {
        String yaml = Files.readString(
                Path.of("src/main/resources/application.yaml"), StandardCharsets.UTF_8);

        assertFalse(yaml.contains("startup"), "nop-cli does not enable the startup migration bean: " + yaml);
        assertFalse(yaml.contains("migration"), "nop-cli does not enable the migration path: " + yaml);
    }

    @Test
    void testDbMigrationCommandsStayRegisteredInMainCommand() {
        CommandLine commandLine = new CommandLine(new MainCommand());

        assertTrue(commandLine.getSubcommands().containsKey("db-migration"));
    }

    @Test
    void testLockProviderOptionNameMatchesTheConfigurationKey() {
        assertEquals(DbMigrationOptions.OPTION_LOCK_PROVIDER,
                "--" + MigrationLockConfig.CONFIG_LOCK_PROVIDER.substring(
                        MigrationLockConfig.CONFIG_LOCK_PROVIDER.lastIndexOf('.') + 1));
    }
}
