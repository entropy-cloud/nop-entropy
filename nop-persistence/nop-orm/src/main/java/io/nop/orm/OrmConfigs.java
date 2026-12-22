/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.orm;

import io.nop.api.core.annotations.core.Description;
import io.nop.api.core.annotations.core.Locale;
import io.nop.api.core.config.IConfigReference;
import io.nop.api.core.util.SourceLocation;

import java.time.Duration;
import java.time.temporal.ChronoUnit;

import static io.nop.api.core.config.AppConfig.varRef;

@Locale("zh-CN")
public interface OrmConfigs {
    SourceLocation s_loc = SourceLocation.fromClass(OrmConfigs.class);
    @Description("保存实体的时候检查所有必填字段都非空")
    IConfigReference<Boolean> CFG_ORM_CHECK_MANDATORY_WHEN_SAVE = varRef(s_loc, "nop.orm.check-mandatory-when-save",
            Boolean.class, true);

    @Description("更新实体的时候检查所有必填字段都非空")
    IConfigReference<Boolean> CFG_ORM_CHECK_MANDATORY_WHEN_UPDATE = varRef(s_loc, "nop.orm.check-mandatory-when-update",
            Boolean.class, true);

    @Description("批量加载时一次性最多加载多少条记录")
    IConfigReference<Integer> CFG_ORM_DEFAULT_ENTITY_BATCH_LOAD_SIZE = varRef(s_loc, "nop.orm.default-entity-batch-load-size",
            Integer.class, 1000);

    @Description("EQL语句编译的缓存大小")
    IConfigReference<Integer> CFG_QUERY_PLAN_CACHE_SIZE = varRef(s_loc, "nop.orm.query-plan-cache-size", Integer.class, 1000);

    @Description("针对每个实体的全局缓存的大小")
    IConfigReference<Integer> CFG_ENTITY_GLOBAL_CACHE_SIZE = varRef(s_loc, "nop.orm.entity-global-cache.size", Integer.class,
            10000);

    @Description("ORM全局缓存的超时时间")
    IConfigReference<Duration> CFG_ENTITY_GLOBAL_CACHE_TIMEOUT = varRef(s_loc, "nop.orm.entity-global-cache.timeout",
            Duration.class, Duration.of(10, ChronoUnit.MINUTES));

    @Description("控制是否开启全局缓存的开关。只有打开全局开关，具体orm文件的useGlobalCache配置才起作用")
    IConfigReference<Boolean> CFG_ENTITY_GLOBAL_CACHE_ENABLED = varRef(s_loc, "nop.orm.entity.global-cache.enabled",
            Boolean.class, true);

    @Description("根据ORM模型初始化数据库")
    IConfigReference<Boolean> CFG_INIT_DATABASE_SCHEMA = varRef(s_loc, "nop.orm.init-database-schema",
            Boolean.class, false);

    /**
     * schema 演进路径的唯一 owner。未配置（空串）时由已启用的路径开关推导：
     * init / auto-upgrade / migrate 对应各自开关，全关为 none。
     */
    @Description("Schema演进路径的唯一owner：init | auto-upgrade | migrate | none（大小写不敏感）。"
            + "未设置时由已启用的路径开关推导；显式值必须与已启用开关一致，否则启动失败")
    IConfigReference<String> CFG_ORM_SCHEMA_OWNER = varRef(s_loc, "nop.orm.schema-owner", String.class, "");

    /**
     * 迁移路径开关。语义 owner 是 nop-db-migration 模块；nop-orm 的 schema owner
     * 仲裁器只读取该键用于 owner 判定，不定义迁移行为。全仓库只在此声明一次。
     */
    @Description("是否启用nop-db-migration迁移路径。语义owner是nop-db-migration模块，"
            + "nop-orm的schema owner仲裁器只读取该键做共存判定")
    IConfigReference<Boolean> CFG_DB_MIGRATION_ENABLED = varRef(s_loc, "nop.db.migration.enabled",
            Boolean.class, false);

    @Description("启动时从CSV/SQL文件初始化数据库数据")
    IConfigReference<Boolean> CFG_INIT_DATABASE_DATA = varRef(s_loc, "nop.orm.init-database-data",
            Boolean.class, false);

    @Description("启动时初始数据的查找目录，默认为/_init-data/")
    IConfigReference<String> CFG_INIT_DATABASE_DATA_LOCATION = varRef(s_loc, "nop.orm.init-database-data-location",
            String.class, "/_init-data/");

    /**
     * 注意，数据库自动升级由 DataBaseUpgradeInitializer 提供实现，在工程内需引入依赖 io.github.entropy-cloud:nop-dbtool-core
     */
    @Description("根据ORM模型与数据库的差异自动升级数据库。注意，自动升级有风险，请不要在生产环境开启，并注意备份数据")
    IConfigReference<Boolean> CFG_DB_DIFFER_AUTO_UPGRADE_DATABASE = varRef(s_loc, "nop.orm.db-differ.auto-upgrade-database",
            Boolean.class, false);

    @Description("启动的时候自动校验所有sql-lib中管理的SQL格式正确")
    IConfigReference<Boolean> CFG_CHECK_ALL_SQL_LIB_WHEN_INIT =
            varRef(s_loc, "nop.orm.check-all-sql-lib-when-init", Boolean.class, false);

    @Description("dao资源文件检查数据库实体的间隔时间，单位为毫秒")
    IConfigReference<Long> CFG_DAO_RESOURCE_CHECK_INTERVAL =
            varRef(s_loc, "nop.orm.dao-resource-check-interval", Long.class, 5000L);

    @Description("OrmInterceptor模型缓存是否需要支持动态加载")
    IConfigReference<Boolean> CFG_ORM_INTERCEPTOR_CACHE_CHECK_CHANGE =
            varRef(s_loc, "nop.orm.interceptor-cache-check-change", Boolean.class, true);

    @Description("Orm模型缓存是否需要支持动态加载")
    IConfigReference<Boolean> CFG_ORM_MODEL_CACHE_CHECK_CHANGE =
            varRef(s_loc, "nop.orm.model-cache-check-change", Boolean.class, true);

    @Description("在启用tenant定制的情况下，最多允许多少个tenant的ORM缓存在内存中")
    IConfigReference<Integer> CFG_ORM_MODEL_CACHE_TENANT_CACHE_CONTAINER_SIZE = varRef(s_loc,
            "nop.orm.orm-model-cache.tenant-cache-container-size", Integer.class, 100);

    @Description("缺省的系统用户名，当上下文没有用户信息，且需要记录创建者时使用")
    IConfigReference<String> CFG_ORM_SYS_USER_NAME = varRef(s_loc, "nop.orm.sys-user-name", String.class, OrmConstants.USER_NAME_SYS);

    @Description("检查Session绑定的上下文对象。一个OrmSession只允许在一个上下文中执行")
    IConfigReference<Boolean> CFG_ORM_SESSION_CHECK_CONTEXT = varRef(s_loc, "nop.orm.session-check-context",
            Boolean.class, true);

    @Description("如果主动设置了创建人或修改人，则以设置为准，不再自动设置")
    IConfigReference<Boolean> CFG_ORM_USE_ASSIGNED_USER_TIMESTAMP =
            varRef(s_loc, "nop.orm.use-assigned-user-timestamp", Boolean.class, false);

    @Description("可检索加密：等值辅助列（assisted）HMAC 摘要密钥。为空时回落到 nop.crypt.default-enc-key")
    IConfigReference<String> CFG_ORM_ENC_ASSISTED_KEY = varRef(s_loc, "nop.orm.enc-assisted-key", String.class, "");

    @Description("可检索加密：模糊辅助列（like）逐字符摘要的十六进制宽度（4-16，缺省 8）")
    IConfigReference<Integer> CFG_ORM_ENC_LIKE_DIGEST_WIDTH =
            varRef(s_loc, "nop.orm.enc-like-digest-width", Integer.class, 8);

    @Description("可检索加密：辅助列回填工具按主键排序的分批大小（读+更新，缺省 500）")
    IConfigReference<Integer> CFG_ORM_ENC_BACKFILL_BATCH_SIZE =
            varRef(s_loc, "nop.orm.enc-backfill-batch-size", Integer.class, 500);

    @Description("数据搬迁写停止关（WI9）。closed 时 ORM DML 提交入口显式 fail-fast"
            + "（ERR_ORM_MIGRATION_WRITE_GATE_CLOSED，携带实体与操作），读路径不受影响。"
            + "运行期由搬迁编排器经 ConfigProvider 动态翻转；open 为缺省值，零行为变更")
    IConfigReference<String> CFG_ORM_MIGRATION_WRITE_GATE = varRef(s_loc,
            "nop.orm.migration.write-gate", String.class, "open");

    @Description("数据搬迁写停止关租约（plan 2507 裁定⑤）。写门进入 closed 态（本 JVM 首见，"
            + "含配置源刷新观察）起租，经过该秒数自动 fail-open（isClosed 返回 false + WARN 留痕），"
            + "防止单 JVM 开门后集群其余实例写冻结不可自愈。默认 1800s 须覆盖迁移 VERIFY+SWITCH 全程；"
            + "≤0 = 关闭租约档（现行永久关门语义，单机部署/确定性测试缝）")
    IConfigReference<Integer> CFG_ORM_MIGRATION_WRITE_GATE_LEASE_SECONDS = varRef(s_loc,
            "nop.orm.migration.write-gate-lease-seconds", Integer.class, 1800);

}
