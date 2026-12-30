/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.autotest.junit;

import io.nop.api.core.annotations.autotest.EnableSnapshot;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.SnapshotTest;
import io.nop.api.core.exceptions.ErrorCode;
import io.nop.autotest.core.AutoTestCase;
import io.nop.autotest.core.data.AutoTestDataHelper;
import io.nop.autotest.core.dbsnapshot.AutoTestDbSnapshotSupport;
import io.nop.core.unittest.BaseTestCase;
import io.nop.dao.DaoConfigs;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.io.File;
import java.lang.reflect.Method;

import static io.nop.autotest.core.AutoTestConfigs.CFG_AUTOTEST_DISABLE_SNAPSHOT;
import static io.nop.autotest.core.AutoTestConfigs.CFG_AUTOTEST_FORCE_SAVE_OUTPUT;
import static org.junit.jupiter.api.Assertions.assertEquals;

@ExtendWith({NopJunitExtension.class, NopJunitParameterResolver.class})
public abstract class JunitAutoTestCase extends AutoTestCase {

    protected TestInfo testInfo;

    /** plan 2721：本类 arm 的 mem URL（null = 快照未启用/非 localDb） */
    private String snapshotJdbcUrl;

    @BeforeEach
    public void init(TestInfo testInfo) {
        this.testInfo = testInfo;
        this.beginTestCase();
        initVariant(testInfo);
        String path = getCaseDataPath(testInfo);
        File caseDataDir = new File(getCasesDir(), path);
        configExecutionMode(testInfo);
        initCaseDataDir(caseDataDir);
        // plan 2721（D1/D3）：opt-in DB schema 快照复用。命中态在容器 restart / Hikari 首连之前
        // 语句级 RUNSCRIPT 预灌；导出缝钉死在「initBeans()（DDL + DataInitInitializer 种子）完成后、
        // initDao()（per-method fixture 数据装载）前」。关闭态 arm==null，以下两个钩子全部短路零变化。
        snapshotJdbcUrl = snapshotJdbcUrl();
        AutoTestDbSnapshotSupport.restoreBeforeContainerStart(snapshotJdbcUrl);
        initBeans();
        AutoTestDbSnapshotSupport.exportAfterSchemaReady(snapshotJdbcUrl);
        initDao();
        runLazyActions();
    }

    /**
     * plan 2721：本类经 NopTestConfigProcessor localDb 分支 arm 的 mem URL（未 arm 时为 null，
     * 快照钩子全部短路）。
     */
    private String snapshotJdbcUrl() {
        Object url = BaseTestCase.getTestConfigs().get(DaoConfigs.CFG_DATASOURCE_JDBC_URL.getName());
        return url instanceof String ? (String) url : null;
    }

    void initVariant(TestInfo testInfo) {
        String displayName = testInfo.getDisplayName();
        if (displayName.startsWith("[") && displayName.indexOf(']') > 0) {
            int pos = displayName.indexOf(']');
            String variant = displayName.substring(pos + 1).trim();
            // JUnit 5.10+ renders string arguments with quotes in display names, e.g. [1] "_default"
            // Strip surrounding quotes if present
            if (variant.length() >= 2 && variant.startsWith("\"") && variant.endsWith("\"")) {
                variant = variant.substring(1, variant.length() - 1);
            }
            setVariant(variant);
        }
    }

    @Override
    public String getTestMethod() {
        Method method = testInfo.getTestMethod().orElse(null);
        return method == null ? null : method.getName();
    }

    @AfterEach
    public void destroy(ExtensionContext ctx) {
        complete(ctx.getExecutionException().isEmpty());
        afterDestroy();
        // plan 2721（D1-④）：每方法 teardown 显式 SHUTDOWN 释放 DB_CLOSE_DELAY=-1 的 mem 驻留
        //（无 SHUTDOWN 即内存泄漏，AC 硬验收）。未 arm 时短路零变化。
        AutoTestDbSnapshotSupport.releaseAfterMethod(snapshotJdbcUrl());
    }

    protected void afterDestroy() {

    }

    protected void configExecutionMode(TestInfo testInfo) {
        Method method = testInfo.getTestMethod().orElse(null);
        if (method == null)
            return;

        NopTestConfig testConfig = this.getClass().getAnnotation(NopTestConfig.class);
        if (testConfig == null)
            throw new IllegalArgumentException("Classes inheriting from JunitAutoTestCase must be annotated with @NopTestConfig.");

        boolean disable = CFG_AUTOTEST_DISABLE_SNAPSHOT.get();
        if (testConfig.snapshotTest() == SnapshotTest.RECORDING)
            disable = true;

        EnableSnapshot enableSnapshot = method.getAnnotation(EnableSnapshot.class);
        if (enableSnapshot != null && !disable) {
            setUseSnapshot(true);
            setCheckOutput(enableSnapshot.checkOutput());
            setLocalDb(enableSnapshot.localDb());
            setSqlInput(enableSnapshot.sqlInput());
            setSqlInit(enableSnapshot.sqlInit());
            setTableInit(enableSnapshot.tableInit());
            setSaveOutput(enableSnapshot.saveOutput());
            configLocalDb();
        } else {
            if (testConfig.snapshotTest() == SnapshotTest.NOT_USE) {
                setUseSnapshot(false);
                setSaveOutput(false);
                setCheckOutput(false);
                setSqlInit(false);
                setTableInit(false);
                setSqlInput(false);
            } else if (testConfig.snapshotTest() == SnapshotTest.RECORDING) {
                setUseSnapshot(true);
                setCheckOutput(false);
                setLocalDb(testConfig.localDb());
                setSqlInit(true);
                setSqlInput(true);
                setTableInit(false);
                setSaveOutput(true);
            } else {
                // CHECKING
                setUseSnapshot(true);
                setCheckOutput(true);
                setLocalDb(true);
                setSqlInput(true);
                setSqlInit(true);
                setTableInit(true);
                setSaveOutput(false);
            }
        }

        if (CFG_AUTOTEST_FORCE_SAVE_OUTPUT.get()) {
            setSaveOutput(true);
        }
    }

    protected String getCaseDataPath(TestInfo testInfo) {
        Class<?> testClass = testInfo.getTestClass().orElse(null);
        Method testMethod = testInfo.getTestMethod().orElse(null);
        if (testClass == null || testMethod == null)
            throw new IllegalArgumentException("null test info");
        return AutoTestDataHelper.getTestDataPath(testClass, testMethod);
    }

    protected void checkEquals(ErrorCode errorCode, String fileName, Object expected, Object value) {
        assertEquals(expected, value, "fileName=" + fileName);
    }
}