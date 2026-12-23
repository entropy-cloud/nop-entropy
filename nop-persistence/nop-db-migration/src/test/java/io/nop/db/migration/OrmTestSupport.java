/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration;

import io.nop.api.core.ioc.IBeanProvider;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.seq.UuidSequenceGenerator;
import io.nop.orm.ILoadedOrmModel;
import io.nop.orm.IOrmSessionFactory;
import io.nop.orm.IOrmTemplate;
import io.nop.orm.factory.DefaultOrmColumnBinderEnhancer;
import io.nop.orm.factory.IOrmModelProvider;
import io.nop.orm.factory.LoadedOrmModel;
import io.nop.orm.factory.OrmSessionFactoryBean;
import io.nop.orm.impl.OrmTemplateImpl;
import io.nop.orm.model.OrmModel;
import io.nop.orm.model.loader.OrmModelLoader;
import io.nop.orm.persister.IPersistEnv;
import jakarta.annotation.Nonnull;

import java.util.Collections;

/**
 * Test harness of a real ORM runtime over the in-memory H2 database: one explicit ORM
 * resource is loaded and injected statically (no module scanning), the session factory
 * shares the test's {@code IJdbcTemplate}/transaction template so the ORM read joins the
 * migration unit transaction (read-your-writes).
 */
public final class OrmTestSupport implements AutoCloseable {

    private final OrmSessionFactoryBean factoryBean;
    private final IOrmTemplate ormTemplate;

    private OrmTestSupport(OrmSessionFactoryBean factoryBean, IOrmTemplate ormTemplate) {
        this.factoryBean = factoryBean;
        this.ormTemplate = ormTemplate;
    }

    public static OrmTestSupport create(IJdbcTemplate jdbcTemplate, String ormResourcePath) {
        OrmModel model = new OrmModelLoader().loadOrmModel(Collections.singletonList(
                VirtualFileSystem.instance().getResource(ormResourcePath)));
        OrmSessionFactoryBean factoryBean = new OrmSessionFactoryBean();
        factoryBean.setJdbcTemplate(jdbcTemplate);
        factoryBean.setBeanProvider(EmptyBeanProvider.INSTANCE);
        factoryBean.setSequenceGenerator(new UuidSequenceGenerator());
        factoryBean.setColumnBinderEnhancer(new DefaultOrmColumnBinderEnhancer());
        factoryBean.setOrmModelHolder(new StaticModelProvider(model));
        factoryBean.init();
        IOrmSessionFactory sessionFactory = factoryBean.getObject();
        return new OrmTestSupport(factoryBean, new OrmTemplateImpl(sessionFactory));
    }

    public IOrmTemplate getOrmTemplate() {
        return ormTemplate;
    }

    @Override
    public void close() {
        factoryBean.destroy();
    }

    private static final class EmptyBeanProvider implements IBeanProvider {
        static final EmptyBeanProvider INSTANCE = new EmptyBeanProvider();

        @Override
        public boolean containsBean(String name) {
            return false;
        }

        @Nonnull
        @Override
        public <T> T getBeanByType(Class<T> clazz) {
            throw new UnsupportedOperationException();
        }

        @Nonnull
        @Override
        public Object getBean(String name) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getBeanScope(String name) {
            return null;
        }
    }

    private static final class StaticModelProvider implements IOrmModelProvider {
        private final OrmModel model;
        private volatile LoadedOrmModel loaded;

        private StaticModelProvider(OrmModel model) {
            this.model = model;
        }

        @Override
        public ILoadedOrmModel getOrmModel(IPersistEnv env) {
            if (loaded == null) {
                loaded = new LoadedOrmModel(env, model);
            }
            return loaded;
        }

        @Override
        public void clearCache() {
            loaded = null;
        }

        @Override
        public void clearCacheForTenant(String tenantId) {
            loaded = null;
        }

        @Override
        public void close() {
        }
    }
}
