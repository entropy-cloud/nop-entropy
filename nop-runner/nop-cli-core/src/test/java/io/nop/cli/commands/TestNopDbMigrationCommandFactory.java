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
import io.nop.db.migration.api.ISchemaDiffProvider;
import io.nop.db.migration.api.ISchemaMetaProvider;
import io.nop.db.migration.core.MigrationContextFactory;
import io.nop.orm.IOrmTemplate;
import io.nop.api.core.ioc.IBeanContainer;
import io.nop.ioc.api.IBeanContainerImplementor;
import io.nop.ioc.loader.AppBeanContainerLoader;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.lang.reflect.Proxy;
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
    void testOrmTemplateIsInjectedFromTheContainer() throws Exception {
        IOrmTemplate ormTemplate = (IOrmTemplate) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{IOrmTemplate.class},
                (proxy, method, args) -> null);
        IBeanContainer container = (IBeanContainer) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{IBeanContainer.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "containsBeanType":
                            return args[0] == IOrmTemplate.class;
                        case "getBeanByType":
                            if (args[0] == IOrmTemplate.class) {
                                return ormTemplate;
                            }
                            if (args[0] == MigrationContextFactory.class) {
                                return new MigrationContextFactory();
                            }
                            if (args[0] == IMigrationEngine.class) {
                                return new io.nop.db.migration.core.MigrationEngine();
                            }
                            throw new UnsupportedOperationException(String.valueOf(args[0]));
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });

        NopDbMigrationCommandFactory factory = new NopDbMigrationCommandFactory(
                CommandLine.defaultFactory(), container);
        CliDbMigrationMigrateCommand command = factory.create(CliDbMigrationMigrateCommand.class);

        assertSame(ormTemplate, command.getOrmTemplate(),
                "the container ORM template reaches the command and then the shared context factory");
    }

    @Test
    void testInfoCommandIsAssembledFromTheContainer() throws Exception {
        NopDbMigrationCommandFactory factory = new NopDbMigrationCommandFactory(
                CommandLine.defaultFactory(), container);

        CliDbMigrationInfoCommand command = factory.create(CliDbMigrationInfoCommand.class);

        assertSame(container.getBeanByType(IMigrationEngine.class), command.getMigrationEngine(),
                "the info command gets the container's facade bean, not a new engine");
        assertSame(container.getBeanByType(MigrationContextFactory.class), command.getContextFactory(),
                "the info command gets the container's shared context factory");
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

    /**
     * Plan 2681 Phase 3: the SPI assembly seam. The container-provided
     * {@code ISchemaDiffProvider}/{@code ISchemaMetaProvider} reach the command; a
     * container without them leaves the command with the "not injected" default
     * (D5: the default assembly never invents a meta provider).
     */
    @Test
    void testSchemaSpiBeansAreInjectedWhenPresent() throws Exception {
        ISchemaDiffProvider diffProvider = (ISchemaDiffProvider) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ISchemaDiffProvider.class},
                (proxy, method, args) -> null);
        ISchemaMetaProvider metaProvider = (ISchemaMetaProvider) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ISchemaMetaProvider.class},
                (proxy, method, args) -> null);
        IBeanContainer container = (IBeanContainer) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{IBeanContainer.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "containsBeanType":
                            return args[0] == ISchemaDiffProvider.class
                                    || args[0] == ISchemaMetaProvider.class;
                        case "getBeanByType":
                            if (args[0] == ISchemaDiffProvider.class) {
                                return diffProvider;
                            }
                            if (args[0] == ISchemaMetaProvider.class) {
                                return metaProvider;
                            }
                            if (args[0] == MigrationContextFactory.class) {
                                return new MigrationContextFactory();
                            }
                            if (args[0] == IMigrationEngine.class) {
                                return new io.nop.db.migration.core.MigrationEngine();
                            }
                            throw new UnsupportedOperationException(String.valueOf(args[0]));
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });

        NopDbMigrationCommandFactory factory = new NopDbMigrationCommandFactory(
                CommandLine.defaultFactory(), container);
        CliDbMigrationGenerateCommand command = factory.create(CliDbMigrationGenerateCommand.class);

        assertSame(diffProvider, command.getSchemaDiffProvider());
        assertSame(metaProvider, command.getSchemaMetaProvider());
    }

    @Test
    void testSchemaSpiBeansAreAbsentByDefault() throws Exception {
        IBeanContainer emptyContainer = (IBeanContainer) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{IBeanContainer.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "containsBeanType":
                            return false;
                        case "getBeanByType":
                            if (args[0] == MigrationContextFactory.class) {
                                return new MigrationContextFactory();
                            }
                            if (args[0] == IMigrationEngine.class) {
                                return new io.nop.db.migration.core.MigrationEngine();
                            }
                            throw new UnsupportedOperationException(String.valueOf(args[0]));
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });

        NopDbMigrationCommandFactory factory = new NopDbMigrationCommandFactory(
                CommandLine.defaultFactory(), emptyContainer);
        CliDbMigrationGenerateCommand command = factory.create(CliDbMigrationGenerateCommand.class);

        assertTrue(command.getSchemaDiffProvider() == null,
                "no diff provider bean means not injected (the command falls back to the default)");
        assertTrue(command.getSchemaMetaProvider() == null,
                "no meta provider bean means not injected (D5 default-not-injected semantics)");
    }
}
