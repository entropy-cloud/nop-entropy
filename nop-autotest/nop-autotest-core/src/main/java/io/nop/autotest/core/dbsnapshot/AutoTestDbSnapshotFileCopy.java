package io.nop.autotest.core.dbsnapshot;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.ioc.IBeanProvider;
import io.nop.commons.util.ClassHelper;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.datasource.SimpleDataSource;
import io.nop.dao.jdbc.impl.JdbcDialectProvider;
import io.nop.dao.jdbc.impl.JdbcTemplateImpl;
import io.nop.dao.jdbc.txn.JdbcTransactionFactory;
import io.nop.dao.seq.UuidSequenceGenerator;
import io.nop.dao.shard.ConfigShardSelector;
import io.nop.dao.txn.impl.DefaultTransactionManager;
import io.nop.dao.txn.impl.TransactionTemplateImpl;
import io.nop.ioc.api.IBeanContainerImplementor;
import io.nop.ioc.loader.BeanContainerBuilder;
import io.nop.orm.IOrmSessionFactory;
import io.nop.orm.factory.OrmSessionFactoryBean;
import io.nop.orm.initialize.AddTenantColInitializer;
import io.nop.orm.initialize.DataBaseSchemaInitializer;
import io.nop.orm.initialize.DataInitInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * plan 2722 D2/D3/D4/D5: FILE_COPY 模式实现。
 *
 * <p>独立 builder 建库：用独占单连接的 {@link SimpleDataSource} + 最小隔离 IoC 容器，
 * <b>直接复用</b> {@link DataBaseSchemaInitializer}（及配置启用时的
 * {@link AddTenantColInitializer} / {@link DataInitInitializer} @PostConstruct），
 * 完整继承 isTableView / querySpace dialect / ShardDdlHelper / 普通与分片两条 &lt;index&gt;
 * 物化路径、租户列与种子数据语义；绝不另写等价 DDL 推导。builder 完成后以 SQL
 * {@code SHUTDOWN} 干净关闭，原子固化 {@code <key>.mv.db}，每方法 {@code Files.copy} 成
 * 随机路径副本，URL base 不带 {@code .mv.db}。
 *
 * <p>绝不对当前方法活库 SHUTDOWN 或直接拷贝活库 {@code .mv.db}（H2 未落盘 / 90121）。
 */
public final class AutoTestDbSnapshotFileCopy {
    static final Logger LOG = LoggerFactory.getLogger(AutoTestDbSnapshotFileCopy.class);

    public static final String JDBC_URL_SETTINGS = ";CASE_INSENSITIVE_IDENTIFIERS=TRUE";

    static AutoTestDbSnapshotStore createStore() {
        return new AutoTestDbSnapshotStore(AutoTestDbSnapshotConfigs.snapshotDir(),
                AutoTestDbSnapshotConfigs.Mode.FILE_COPY, AutoTestDbSnapshotConfigs.maxAgeMillis(),
                AutoTestDbSnapshotConfigs.maxTotalBytes(), AutoTestDbSnapshotConfigs.graceMillis());
    }

    private static volatile AutoTestDbSnapshotStore STORE = createStore();
    private static final AtomicBoolean CLEANED = new AtomicBoolean();
    private static volatile String KEY;

    /** 事件轨迹（供平台单测断言时序与三层删除）。 */
    public static final List<String> EVENTS = new java.util.concurrent.CopyOnWriteArrayList<>();

    private AutoTestDbSnapshotFileCopy() {
    }

    public static AutoTestDbSnapshotStore store() {
        return STORE;
    }

    public static String key() {
        String k = KEY;
        if (k == null) {
            k = AutoTestDbSnapshotKeyBuilder.buildKey();
            KEY = k;
            LOG.info("nop.autotest.snapshot.file-copy.key:key={}", k);
        }
        return k;
    }

    public static void resetForTest() {
        KEY = null;
        EVENTS.clear();
        STORE = createStore();
    }

    public static String jdbcUrl(Path copyBase) {
        return "jdbc:h2:file:" + copyBase.toAbsolutePath().toString().replace('\\', '/') + JDBC_URL_SETTINGS;
    }

    /**
     * 每方法入口（在 configExecutionMode() 之后、initBeans() 之前调用）。
     *
     * <p>返回本方法副本 JDBC URL，并设置到测试配置；若快照不存在先以独立 builder 建库固化，
     * 若快照损坏/复制失败/首次连接失败则删坏快照并自愈回退原生建库路径（D5，不静默吞异常）。
     */
    public static String prepareCopyUrl() {
        if (AutoTestDbSnapshotConfigs.mode() != AutoTestDbSnapshotConfigs.Mode.FILE_COPY)
            return null;

        if (CLEANED.compareAndSet(false, true)) {
            try {
                STORE.cleanup();
                AutoTestDbSnapshotCopyLifecycle.sweepOrphans(AutoTestDbSnapshotConfigs.copyDir(),
                        java.time.Instant.now(), AutoTestDbSnapshotCopyLifecycle.ORPHAN_AGE_MILLIS);
            } catch (Throwable e) {
                LOG.warn("nop.autotest.snapshot.file-copy.cleanup-fail", e);
            }
        }

        String key = key();
        Path copyDir = AutoTestDbSnapshotConfigs.copyDir();
        try {
            Files.createDirectories(copyDir);
        } catch (IOException e) {
            LOG.warn("nop.autotest.snapshot.file-copy.copy-dir-fail:dir={}", copyDir, e);
            return null; // 自愈回退原生建库
        }

        // 未命中或快照无效：独立 builder 建库并原子固化 <key>.mv.db
        if (!STORE.isValid(key)) {
            if (STORE.isPresent(key)) {
                LOG.warn("nop.autotest.snapshot.file-copy.bad-snapshot:key={}", key);
                STORE.deleteSnapshot(key);
                EVENTS.add("bad-snapshot:" + key);
            }
            try {
                buildAndCommitSnapshot(key);
            } catch (Throwable e) {
                LOG.warn("nop.autotest.snapshot.file-copy.builder-fail:key={}", key, e);
                STORE.deleteSnapshot(key);
                EVENTS.add("builder-fail:" + key);
                return null; // 自愈回退原生建库
            }
        }

        Path base = AutoTestDbSnapshotCopyLifecycle.newCopyBase(copyDir);
        Path snapshot = STORE.snapshotFile(key);
        try {
            Files.copy(snapshot, Path.of(base + ".mv.db"));
        } catch (IOException e) {
            LOG.warn("nop.autotest.snapshot.file-copy.copy-fail:key={},base={}", key, base, e);
            STORE.deleteSnapshot(key);
            EVENTS.add("copy-fail:" + key);
            return null; // 自愈回退原生建库
        }

        // 首次连接校验：确认副本可读且 schema 加载正常（不执行 SHUTDOWN，不修改活库文件）
        String url = jdbcUrl(base);
        try (Connection conn = DriverManager.getConnection(url, "sa", "")) {
            if (conn.isClosed())
                throw new SQLException("H2 copy connection closed immediately: " + base);
        } catch (SQLException e) {
            LOG.warn("nop.autotest.snapshot.file-copy.first-connect-fail:key={},base={}", key, base, e);
            AutoTestDbSnapshotCopyLifecycle.deleteCopy(base);
            STORE.deleteSnapshot(key);
            EVENTS.add("first-connect-fail:" + key);
            return null; // 自愈回退原生建库
        }

        AutoTestDbSnapshotCopyLifecycle.register(base);
        EVENTS.add("copy-ready:" + base.getFileName());
        return url;
    }

    /**
     * 独立 builder 建库时序（D2）：独占单连接 IoC → 复用 DataBaseSchemaInitializer 完成 DDL
     * → 可选 @PostConstruct 初始化器 → SQL SHUTDOWN 干净关闭 → Files.move(..., ATOMIC_MOVE,
     * REPLACE_EXISTING) 固化 &lt;key&gt;.mv.db。
     */
    public static void buildAndCommitSnapshot(String key) {
        Path tempDir;
        try {
            Path snapDir = STORE.shardDir(key);
            Files.createDirectories(snapDir);
            tempDir = Files.createTempDirectory(snapDir, key + "-builder-");
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot prepare builder directory for key " + key, e);
        }
        Path builderBase = tempDir.resolve("builder");
        String builderUrl = jdbcUrl(builderBase);
        SimpleDataSource ds = new SimpleDataSource();
        ds.setDriverClassName("org.h2.Driver");
        ds.setUrl(builderUrl);
        ds.setUsername("sa");
        ds.setPassword("");

        IBeanContainerImplementor container = null;
        try {
            container = buildBuilderContainer(ds);
            // 直接触发 DataBaseSchemaInitializer.init()（与原生容器完全同一套 DDL 逻辑）
            DataBaseSchemaInitializer schemaInitializer = container.getBeanByType(DataBaseSchemaInitializer.class);
            schemaInitializer.init();

            // @PostConstruct 独立 bean：仅当 live AppConfig 启用了对应条件时才执行，保持语义等价
            if (isPropertyTrue("nop.orm.auto-add-tenant-col")) {
                container.getBeanByType(AddTenantColInitializer.class).init();
            }
            if (isPropertyTrue("nop.orm.init-database-data")) {
                container.getBeanByType(DataInitInitializer.class).init();
            }

            // 关闭所有 builder 连接后执行 SQL SHUTDOWN，确保 MVStore 干净落盘
            ds.close();
            try (Connection conn = DriverManager.getConnection(builderUrl, "sa", "");
                 Statement st = conn.createStatement()) {
                st.execute("SHUTDOWN");
            }
        } catch (Throwable e) {
            throw new IllegalStateException("Failed to build H2 file snapshot for key " + key, e);
        } finally {
            if (container != null) {
                try {
                    container.stop();
                } catch (Throwable e) {
                    LOG.debug("nop.autotest.snapshot.file-copy.builder-container-stop-fail:key={}", key, e);
                }
            }
            try {
                ds.close();
            } catch (Throwable e) {
                LOG.debug("nop.autotest.snapshot.file-copy.builder-ds-close-fail:key={}", key, e);
            }
        }

        Path mvDb = Path.of(builderBase + ".mv.db");
        if (!Files.isRegularFile(mvDb)) {
            throw new IllegalStateException("H2 builder produced no mv.db file: " + mvDb);
        }
        try {
            STORE.commitBuilderFile(mvDb, key);
            EVENTS.add("builder-commit:" + key);
        } finally {
            // 若 commit 失败则 mvDb 尚在，清掉 builder 临时目录；commit 成功时 mvDb 已 move 走
            deleteRecursively(tempDir);
        }
    }

    private static boolean isPropertyTrue(String name) {
        Object v = AppConfig.var(name);
        return v != null && Boolean.parseBoolean(v.toString());
    }

    /**
     * 最小隔离 IoC 容器：注入与 dao-defaults / orm-defaults 同源的 IJdbcTemplate、
     * IOrmSessionFactory、IShardSelector、IBeanProvider、ISequenceGenerator，
     * 直接注册 DataBaseSchemaInitializer 实例供 @Inject setter 注入。
     */
    private static IBeanContainerImplementor buildBuilderContainer(SimpleDataSource ds) {
        DefaultTransactionManager txnManager = new DefaultTransactionManager();
        // H2 固定 dialect：避免依赖 DaoDialectInitializer 已注册 JDBC productName→dialect 映射
        //（独立 builder 可能在 CoreInitialization 之前/纯 core 单测上下文运行）
        txnManager.setDefaultFactory(new JdbcTransactionFactory(ds, "h2"));
        txnManager.setTxnGroupMapConfig(AppConfig.var("nop.dao.config.txn-group-map") == null
                ? null : AppConfig.var("nop.dao.config.txn-group-map").toString());

        TransactionTemplateImpl txnTemplate = new TransactionTemplateImpl();
        txnTemplate.setTransactionManager(txnManager);

        JdbcDialectProvider dialectProvider = new JdbcDialectProvider(txnTemplate);
        String querySpaceDialect = configString("nop.dao.dialect.query-space-map");
        if (querySpaceDialect != null)
            dialectProvider.setQuerySpaceToDialectConfig(querySpaceDialect);

        JdbcTemplateImpl jdbcTemplate = new JdbcTemplateImpl();
        jdbcTemplate.setTransactionTemplate(txnTemplate);
        jdbcTemplate.setDialectProvider(dialectProvider);

        ConfigShardSelector shardSelector = new ConfigShardSelector();
        shardSelector.init();

        OrmSessionFactoryBean sessionFactoryBean = new OrmSessionFactoryBean();
        sessionFactoryBean.setName("autotest-file-copy-builder");
        sessionFactoryBean.setJdbcTemplate(jdbcTemplate);
        sessionFactoryBean.setBeanProvider(new IBeanProvider() {
            @Override
            public boolean containsBean(String name) {
                return false;
            }

            @Override
            public <T> T getBeanByType(Class<T> clazz) {
                throw new UnsupportedOperationException("builder bean lookup: " + clazz.getName());
            }

            @Override
            public Object getBean(String name) {
                throw new UnsupportedOperationException("builder bean lookup: " + name);
            }

            @Override
            public String getBeanScope(String name) {
                return null;
            }
        });
        sessionFactoryBean.setShardSelector(shardSelector);
        sessionFactoryBean.setSequenceGenerator(new UuidSequenceGenerator());
        sessionFactoryBean.setDialectProvider(dialectProvider);
        sessionFactoryBean.init();
        IOrmSessionFactory ormSessionFactory = sessionFactoryBean.getObject();

        io.nop.dao.txn.ITransactionManager txnManagerIface = txnManager;
        io.nop.dao.txn.ITransactionTemplate txnTemplateIface = txnTemplate;
        io.nop.dao.dialect.IDialectProvider dialectProviderIface = dialectProvider;
        io.nop.dao.shard.IShardSelector shardSelectorIface = shardSelector;
        UuidSequenceGenerator sequenceGenerator = new UuidSequenceGenerator();
        IBeanProvider beanProvider = new BuilderBeanProvider();

        BeanContainerBuilder builder = new BeanContainerBuilder(ClassHelper.getSafeClassLoader(), null);
        // 用带 className 的自定义注册，避免全局 AOP pointcut 对无 class 属性的注册 bean 误报
        reg(builder, "nopDataSource", SimpleDataSource.class, ds);
        reg(builder, "nopTransactionManager", DefaultTransactionManager.class, txnManager);
        reg(builder, "nopTransactionTemplate", TransactionTemplateImpl.class, txnTemplate);
        reg(builder, "nopDialectProvider", JdbcDialectProvider.class, dialectProvider);
        reg(builder, "nopJdbcTemplate", JdbcTemplateImpl.class, jdbcTemplate);
        reg(builder, "nopShardSelector", ConfigShardSelector.class, shardSelector);
        reg(builder, "nopSequenceGenerator", UuidSequenceGenerator.class, sequenceGenerator);
        reg(builder, "nopBeanProvider", BuilderBeanProvider.class, (BuilderBeanProvider) beanProvider);
        reg(builder, "nopOrmSessionFactory", OrmSessionFactoryBean.class, sessionFactoryBean);
        // 直接复用 DataBaseSchemaInitializer：显式注入 @Inject 依赖并调用其 init()（同一套 DDL 逻辑）
        DataBaseSchemaInitializer schemaInitializer = new DataBaseSchemaInitializer();
        schemaInitializer.setJdbcTemplate(jdbcTemplate);
        schemaInitializer.setOrmSessionFactory(ormSessionFactory);
        String specifySpaces = configString("nop.orm.db-differ.auto-upgrade-database-specify-query-spaces");
        if (specifySpaces != null && !specifySpaces.isBlank())
            schemaInitializer.setSpecifyQuerySpaces(specifySpaces.split(","));
        reg(builder, DataBaseSchemaInitializer.class.getName(), DataBaseSchemaInitializer.class,
                schemaInitializer);
        if (isPropertyTrue("nop.orm.auto-add-tenant-col")) {
            AddTenantColInitializer tenantInitializer = new AddTenantColInitializer();
            tenantInitializer.setJdbcTemplate(jdbcTemplate);
            tenantInitializer.setOrmSessionFactory(ormSessionFactory);
            reg(builder, AddTenantColInitializer.class.getName(), AddTenantColInitializer.class,
                    tenantInitializer);
        }
        if (isPropertyTrue("nop.orm.init-database-data")) {
            io.nop.orm.impl.OrmTemplateImpl ormTemplate = new io.nop.orm.impl.OrmTemplateImpl(ormSessionFactory);
            io.nop.orm.dao.OrmDaoProvider daoProvider = new io.nop.orm.dao.OrmDaoProvider();
            daoProvider.setOrmTemplate(ormTemplate);
            DataInitInitializer dataInitializer = new DataInitInitializer();
            dataInitializer.setOrmSessionFactory(ormSessionFactory);
            dataInitializer.setDaoProvider(daoProvider);
            dataInitializer.setOrmTemplate(ormTemplate);
            dataInitializer.setJdbcTemplate(jdbcTemplate);
            reg(builder, "nopOrmTemplate", io.nop.orm.impl.OrmTemplateImpl.class, ormTemplate);
            reg(builder, "nopDaoProvider", io.nop.orm.dao.OrmDaoProvider.class, daoProvider);
            reg(builder, DataInitInitializer.class.getName(), DataInitInitializer.class,
                    dataInitializer);
        }
        IBeanContainerImplementor container = builder.build("autotest-file-copy-builder");
        // autowire=no + supplier 构造；start 仅翻转容器 started 门控，不触发其他 bean 初始化
        container.start();
        return container;
    }

    /** 显式抛错的 builder bean provider：禁止静默返回 null/false（plan guide #24）。 */
    public static final class BuilderBeanProvider implements IBeanProvider {
        @Override
        public boolean containsBean(String name) {
            return false;
        }

        @Override
        public <T> T getBeanByType(Class<T> clazz) {
            throw new UnsupportedOperationException("builder bean lookup: " + clazz.getName());
        }

        @Override
        public Object getBean(String name) {
            throw new UnsupportedOperationException("builder bean lookup: " + name);
        }

        @Override
        public String getBeanScope(String name) {
            return null;
        }
    }

    private static <T> void reg(BeanContainerBuilder builder, String name, Class<T> clazz, T instance) {
        // 所有 bean 实例均由 builder 显式构造并经 supplier 提供，禁用 IoC by-type autowiring
        // （避免全局 AOP pointcut 与无关 @Inject 属性把最小 builder 容器拉成完整应用容器）
        builder.registerBean(name, clazz, c -> instance,
                m -> {
                    m.setClassName(clazz.getName());
                    m.setAutowire(io.nop.ioc.model.AutowireType.no);
                });
    }

    private static String configString(String name) {
        Object v = AppConfig.var(name);
        return v == null ? null : v.toString();
    }

    private static void deleteRecursively(Path dir) {
        if (!Files.isDirectory(dir))
            return;
        try (var walk = Files.walk(dir)) {
            List<Path> paths = walk.sorted(java.util.Comparator.reverseOrder()).toList();
            for (Path p : paths) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            LOG.warn("nop.autotest.snapshot.file-copy.builder-cleanup-fail:dir={}", dir, e);
        }
    }

    /**
     * D4 ① teardown：显式关闭当前方法数据源后再删副本。
     *
     * <p>优先关闭容器 singletonScope 中 {@code nopDataSource}（HikariDataSource.close()），
     * 确认连接释放；若显式关闭失败，告警并按回退路径保留登记（下一方法 initBeans() 前 +
     * shutdown hook 兜底），绝不静默吞异常。
     */
    public static void releaseAndDeleteCopy(Path copyBase, boolean containerStillUsable) {
        if (copyBase == null)
            return;
        if (containerStillUsable) {
            try {
                closeCurrentMethodDataSource();
            } catch (Throwable e) {
                LOG.warn("nop.autotest.snapshot.file-copy.datasource-close-fail:base={}", copyBase, e);
                EVENTS.add("datasource-close-fail:" + copyBase.getFileName());
                // 显式关闭失败：不删活库副本，保留登记由下一方法 initBeans() 前 + shutdown hook 兜底
                AutoTestDbSnapshotCopyLifecycle.register(copyBase);
                return;
            }
        } else {
            EVENTS.add("datasource-close-deferred:" + copyBase.getFileName());
            AutoTestDbSnapshotCopyLifecycle.register(copyBase);
            return;
        }
        boolean deleted = AutoTestDbSnapshotCopyLifecycle.deleteCopy(copyBase);
        EVENTS.add(deleted ? "copy-deleted:" + copyBase.getFileName()
                : "copy-delete-fail:" + copyBase.getFileName());
        if (!deleted) {
            LOG.warn("nop.autotest.snapshot.file-copy.copy-delete-fail-retained:base={}", copyBase);
        }
    }

    private static void closeCurrentMethodDataSource() {
        if (!io.nop.api.core.ioc.BeanContainer.isInitialized())
            return;
        Object ds = io.nop.api.core.ioc.BeanContainer.tryGetBean("nopDataSource");
        if (ds instanceof com.zaxxer.hikari.HikariDataSource hikari) {
            if (!hikari.isClosed())
                hikari.close();
            return;
        }
        if (ds instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                throw new IllegalStateException("Failed to close current method DataSource", e);
            }
        }
    }

    /**
     * D4 ① 回退路径：下一方法容器 restart()->stop() 后清理上一方法未删的活跃副本。
     */
    public static void cleanupDeferredCopies() {
        for (Path base : new ArrayList<>(AutoTestDbSnapshotCopyLifecycle.activeCopies().keySet())) {
            releaseAndDeleteCopy(base, true);
        }
    }

    /** 仅测试可见：读取当前测试配置的副本 base。 */
    public static Path copyBaseFromUrl(String jdbcUrl) {
        if (jdbcUrl == null || !jdbcUrl.startsWith("jdbc:h2:file:"))
            return null;
        String body = jdbcUrl.substring("jdbc:h2:file:".length());
        int semi = body.indexOf(';');
        String base = semi >= 0 ? body.substring(0, semi) : body;
        String name = Path.of(base).getFileName().toString();
        if (!name.startsWith(AutoTestDbSnapshotCopyLifecycle.COPY_PREFIX))
            return null;
        return Path.of(base);
    }
}
