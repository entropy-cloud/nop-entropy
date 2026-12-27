/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import io.nop.api.core.ioc.IBeanContainer;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.api.ISchemaDiffProvider;
import io.nop.db.migration.api.ISchemaMetaProvider;
import io.nop.db.migration.core.MigrationContextFactory;
import io.nop.orm.IOrmTemplate;
import picocli.CommandLine;

/**
 * Production picocli factory of the {@code db-migration} command family.
 *
 * <p>It is the single assembly point that connects the commands to the Nop IoC container:
 * the commands themselves have no container reference. The delegate factory keeps
 * creating every other command (and the CDI-backed ones), so the CLI behaviour outside
 * this command family is unchanged.</p>
 *
 * <p>The {@code IJdbcTemplate} is injected when the container provides one; the command
 * fails typed (never with a null pointer) when it is missing.</p>
 */
public class NopDbMigrationCommandFactory implements CommandLine.IFactory {

    private final CommandLine.IFactory delegate;
    private final IBeanContainer container;

    public NopDbMigrationCommandFactory(CommandLine.IFactory delegate, IBeanContainer container) {
        this.delegate = delegate == null ? CommandLine.defaultFactory() : delegate;
        this.container = container;
    }

    @Override
    public <K> K create(Class<K> cls) throws Exception {
        if (AbstractDbMigrationCommand.class.isAssignableFrom(cls)) {
            K command = CommandLine.defaultFactory().create(cls);
            inject((AbstractDbMigrationCommand) command);
            return command;
        }
        return delegate.create(cls);
    }

    protected void inject(AbstractDbMigrationCommand command) {
        command.setContextFactory(container.getBeanByType(MigrationContextFactory.class));
        command.setMigrationEngine(container.getBeanByType(IMigrationEngine.class));
        if (container.containsBeanType(ISchemaDiffProvider.class)) {
            command.setSchemaDiffProvider(container.getBeanByType(ISchemaDiffProvider.class));
        }
        if (container.containsBeanType(ISchemaMetaProvider.class)) {
            command.setSchemaMetaProvider(container.getBeanByType(ISchemaMetaProvider.class));
        }
        if (container.containsBeanType(IJdbcTemplate.class)) {
            command.setJdbcTemplate(container.getBeanByType(IJdbcTemplate.class));
        }
        if (container.containsBeanType(IOrmTemplate.class)) {
            command.setOrmTemplate(container.getBeanByType(IOrmTemplate.class));
        }
    }
}
