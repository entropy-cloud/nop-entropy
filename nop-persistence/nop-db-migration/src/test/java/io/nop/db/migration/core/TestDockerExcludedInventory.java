/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI17 T3（plan 2679 D4，审查发现 4）：构建级 tag 排除的显式登记门禁。
 *
 * <p>surefire 默认通过 {@code excludedGroups=db-migration-docker} 排除 docker 真库矩阵
 * 测试类（本地默认构建零 docker 依赖），CI docker job 以
 * {@code -Dnop.test.docker.groups=db-migration-docker -Dnop.test.docker.excluded-groups=}
 * 补跑。本测试把「默认排除面」登记为显式清单：扫描 {@code src/test/java} 中全部
 * {@code @Tag("db-migration-docker")} 源码注解并与 {@link #REGISTERED_DOCKER_CLASSES} diff，
 * 登记缺失、标注多余或登记了不存在的类，任一不一致即红——排除是显式登记的构建拓扑，
 * 不是静默跳过。不触碰 {@link TestArchitectureGateInventory} 的 11-gate 常量（语义不同）。
 */
class TestDockerExcludedInventory {

    /** @Tag("db-migration-docker") 源码注解的扫描形态（仅测试源码树）。 */
    static final String DOCKER_TAG_ANNOTATION = "@Tag(\"db-migration-docker\")";

    /**
     * mask 后的注解形态：mask 保留长度、把字符串字面量内容替换为空格，因此
     * {@code db-migration-docker}（19 字符）变成 19 个空格——javadoc 提及与字符串常量
     * 不构成注解，只有真实注解留存该形态。
     */
    static final Pattern MASKED_DOCKER_TAG =
            Pattern.compile("@Tag\\(\s*\" {19}\"\\s*\\)");

    /**
     * 默认被 surefire {@code excludedGroups} 排除的测试类登记清单；每个条目由 CI 的
     * {@code db-migration-multi-db-real} docker job（plan 2679 D7）以属性间接口径补跑。
     * docker-enabled 运行内零跳过：容器启动失败 = 测试失败。
     */
    static final List<String> REGISTERED_DOCKER_CLASSES = List.of(
            "io/nop/db/migration/docker/TestMySQLRealDbMatrix.java",
            "io/nop/db/migration/docker/TestPostgreSqlRealDbMatrix.java",
            "io/nop/db/migration/docker/TestOracleFreeRealDbMatrix.java",
            "io/nop/db/migration/docker/TestSqlServerRealDbMatrix.java",
            "io/nop/db/migration/docker/TestPostgreSqlDdlTransactionPath.java",
            "io/nop/db/migration/docker/TestSqlServerDdlTransactionPath.java");

    @Test
    void testDockerTagInventoryMatchesSourceScan() throws IOException {
        Path root = testSourceRoot();
        List<String> annotated = scanDockerTaggedClasses(root);

        List<String> registeredSorted = new ArrayList<>(REGISTERED_DOCKER_CLASSES);
        List<String> annotatedSorted = new ArrayList<>(annotated);
        annotatedSorted.sort(String::compareTo);
        registeredSorted.sort(String::compareTo);

        assertEquals(annotatedSorted, registeredSorted,
                "the @Tag(\"db-migration-docker\") source scan must equal the exclusion inventory: "
                        + "missing registration, unregistered annotation, or a dead entry");

        // 每个登记条目的源码文件真实存在且带注解（dead entry 即红）
        for (String relative : REGISTERED_DOCKER_CLASSES) {
            Path file = root.resolve(relative);
            assertTrue(Files.isRegularFile(file), "registered class source exists: " + relative);
            String text = Files.readString(file, StandardCharsets.UTF_8);
            assertTrue(text.contains(DOCKER_TAG_ANNOTATION),
                    "registered class carries the docker tag: " + relative);
        }
    }

    @Test
    void testInventoryEntryDescribesTheRerunJob() {
        // 排除面必须可解释：谁被排除、由哪个 job 补跑（D4 补偿控制的可见性义务）
        assertFalse(REGISTERED_DOCKER_CLASSES.isEmpty(),
                "the exclusion inventory is non-empty while the docker matrix exists");
        for (String entry : REGISTERED_DOCKER_CLASSES) {
            assertTrue(entry.contains("docker/Test"), "the entry names a docker matrix class: " + entry);
        }
    }

    /** 扫描 src/test/java 中带 @Tag("db-migration-docker") 的源码文件（相对路径）。 */
    static List<String> scanDockerTaggedClasses(Path testRoot) throws IOException {
        List<String> result = new ArrayList<>();
        try (Stream<Path> files = Files.walk(testRoot)) {
            files.filter(p -> p.toString().endsWith(".java")).forEach(p -> {
                try {
                    // mask 先剥注释与字符串字面量：javadoc 提及与字符串常量不构成 @Tag 注解
                    String text = TestZeroBareJdbcSourceScan.mask(
                            Files.readString(p, StandardCharsets.UTF_8));
                    if (MASKED_DOCKER_TAG.matcher(text).find()) {
                        result.add(testRoot.relativize(p).toString().replace('\\', '/'));
                    }
                } catch (IOException e) {
                    throw new IllegalStateException("unreadable test source: " + p, e);
                }
            });
        }
        return result;
    }

    static Path testSourceRoot() {
        return TestZeroBareJdbcSourceScan.moduleRoot().resolve("src/test/java")
                .toAbsolutePath().normalize();
    }
}
