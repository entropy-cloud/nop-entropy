/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.core.MigrationContextFactory;
import io.nop.ioc.api.IBeanContainerImplementor;
import io.nop.ioc.loader.AppBeanContainerLoader;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 5 wiring evidence: the production beans assembled by a manual NopIoC container are
 * injected into the {@code db-migration} commands by {@link NopDbMigrationCommandFactory}.
 * No global {@code BeanContainer} singleton is involved: the container is a constructor
 * parameter of the factory.
 */
class TestNopDbMigrationCommandFactory {

    private static final String TEST_BEANS = "/nop/cli/test/beans/cli-migration-test.beans.xml";

    private IBeanContainerImplementor container;

    @BeforeAll
    static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    @BeforeEach
    void setUp() {
        container = new AppBeanContainerLoader()
                .loadFromResource("test", VirtualFileSystem.instance().getResource(TEST_BEANS));
        container.start();
    }

    @AfterEach
    void tearDown() {
        if (container != null) {
            container.stop();
        }
    }

    @Test
    void testCommandsAreAssembledFromTheContainer() throws Exception {
        NopDbMigrationCommandFactory factory = new NopDbMigrationCommandFactory(
                CommandLine.defaultFactory(), container);

        CliDbMigrationMigrateCommand command = factory.create(CliDbMigrationMigrateCommand.class);

        assertSame(container.getBeanByType(IMigrationEngine.class), command.getMigrationEngine(),
                "the command gets the container's facade bean, not a new engine");
        assertSame(container.getBeanByType(MigrationContextFactory.class), command.getContextFactory(),
                "the command gets the container's shared context factory");
    }

    @Test
    void testNonMigrationCommandsAreDelegated() throws Exception {
        List<Class<?>> delegated = new ArrayList<>();
        CommandLine.IFactory delegate = new CommandLine.IFactory() {
            @Override
            public <K> K create(Class<K> cls) throws Exception {
                delegated.add(cls);
                return CommandLine.defaultFactory().create(cls);
            }
        };
        NopDbMigrationCommandFactory factory = new NopDbMigrationCommandFactory(delegate, container);

        CliGenMigrationCommand command = factory.create(CliGenMigrationCommand.class);

        assertTrue(command != null);
        assertTrue(delegated.contains(CliGenMigrationCommand.class),
                "the factory only assembles its own command family");
    }
}
